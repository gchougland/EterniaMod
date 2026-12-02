package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/** Authored adventure discoveries. Only a native adapter may construct use evidence. */
public final class DiscoveryService extends DomainSupport {
    public record Reward(String contentId,OwnershipService.Kind kind,long quantity) {
        public Reward {content(contentId);Objects.requireNonNull(kind);positive(quantity);require(quantity<=10000,INVALID_INPUT,"Discovery quantity is too large");require(kind==OwnershipService.Kind.QUANTITY||quantity==1,INVALID_INPUT,"Unlocks and capabilities have quantity one");}
    }
    public record Definition(String id,String world,int x,int y,int z,String markerBlockId,Reward reward) {
        public Definition {text(id,"discovery id",100);require(id.matches("[a-z0-9][a-z0-9_.-]*"),INVALID_INPUT,"Invalid discovery id");text(world,"discovery world",200);text(markerBlockId,"discovery marker block",200);Objects.requireNonNull(reward);}
    }
    public record Evidence(UUID worldId,String world,int x,int y,int z,String nativeBlockId,boolean adventurePlayer,boolean adventureWorld,double distanceSquared) {
        public Evidence {Objects.requireNonNull(worldId);Objects.requireNonNull(world);Objects.requireNonNull(nativeBlockId);}
    }
    public record Result(boolean firstCollection,String discoveryId,Reward reward,String sourceReceipt) {}
    public record Found(String discovery,String world,String content,long quantity,java.time.Instant at) {}

    /** Existing reward definitions include retired caches that have ever been collected. Look up just this player's receipts. */
    public List<Found> history(UUID player) {
        return store.transaction(tx -> {
            var keys = tx.scan("discovery_reward").stream()
                .map(row -> key("discovery:" + row.key() + ":" + player)).toList();
            var found = new ArrayList<Found>();
            for (int start = 0; start < keys.size(); start += 128) {
                var claims = tx.findAll("discovery_claim",keys.subList(start,Math.min(start + 128,keys.size())));
                for (var row : claims.values()) {
                    if (player.toString().equals(row.value("player")))
                        found.add(new Found(row.value("discovery"),row.value("world"),row.value("content"),
                            row.number("quantity"),java.time.Instant.parse(row.value("at"))));
                }
            }
            found.sort(Comparator.comparing(Found::at).reversed().thenComparing(Found::discovery));
            return List.copyOf(found);
        });
    }
    private final OwnershipService ownership;
    DiscoveryService(TransactionalStore store,Clock clock,Supplier<UUID> ids,OwnershipService ownership){super(store,clock,ids);this.ownership=ownership;}
    public Result redeem(UUID actor,Definition definition,Evidence evidence) {
        Objects.requireNonNull(actor);Objects.requireNonNull(definition);Objects.requireNonNull(evidence);
        require(evidence.adventurePlayer&&evidence.adventureWorld,FORBIDDEN,"Discoveries are collected in Adventure worlds while playing Adventure mode");
        require(definition.world.equals(evidence.world)&&definition.x==evidence.x&&definition.y==evidence.y&&definition.z==evidence.z,FORBIDDEN,"This is not the authored discovery location");
        require(definition.markerBlockId.equals(evidence.nativeBlockId),FORBIDDEN,"The discovery marker is missing or changed");
        require(Double.isFinite(evidence.distanceSquared)&&evidence.distanceSquared>=0&&evidence.distanceSquared<=36,FORBIDDEN,"Move closer to the discovery cache");
        return store.transaction(tx->{
            row(tx,"account",actor.toString());String receipt="discovery:"+definition.id+":"+actor;String id=key(receipt);var reward=definition.reward;
            var immutableReward=fields("content",reward.contentId,"kind",reward.kind,"quantity",reward.quantity);
            var authored=tx.find("discovery_reward",definition.id);
            if(authored.isPresent())require(authored.get().fields().equals(immutableReward),CONFLICT,"A discovery with collected rewards cannot change its reward");
            else tx.save("discovery_reward",definition.id,0,immutableReward);
            var previous=tx.find("discovery_claim",id);
            if(previous.isPresent()) {
                var p=previous.get();require(p.value("content").equals(reward.contentId)&&p.value("kind").equals(reward.kind.name())&&p.number("quantity")==reward.quantity,CONFLICT,"An already collected discovery cannot be assigned a different reward");
                return new Result(false,definition.id,reward,receipt);
            }
            ownership.grantIn(tx,new OwnershipService.GrantRequest(receipt,Owner.player(actor),reward.contentId,reward.kind,reward.quantity,null));
            tx.save("discovery_claim",id,0,fields("player",actor,"discovery",definition.id,"content",reward.contentId,"kind",reward.kind,"quantity",reward.quantity,
                "world",evidence.world,"worldUuid",evidence.worldId,"x",evidence.x,"y",evidence.y,"z",evidence.z,"block",evidence.nativeBlockId,"at",clock.instant(),"receipt",receipt));
            return new Result(true,definition.id,reward,receipt);
        });
    }
}

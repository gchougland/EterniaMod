package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import com.hexvane.eterniamod.persistence.BatchedStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/** Persistent world-generation provenance and bounded durable activity outbox. Native adapters alone call it. */
public final class ActivitySourceService extends DomainSupport {
    private final SeasonService seasons;
    private final EconomyService economy;
    private volatile Map<SeasonService.ActivityKind,Map<String,Long>> coinRewards=Map.of();
    private final BatchedStore batched;
    private volatile long lastEmptyOutboxVersion = -1;
    ActivitySourceService(BatchedStore s,Clock c,Supplier<UUID> i,SeasonService seasons,EconomyService economy){super(s,c,i);this.batched=s;this.seasons=seasons;this.economy=economy;}
    /** Server configuration only. Each source snapshots its reward when first accepted; changing
     * this map never changes queued or already delivered rewards. */
    public void configureCoinRewards(Map<SeasonService.ActivityKind,Map<String,Long>> configured) {
        Objects.requireNonNull(configured);var rewards=new EnumMap<SeasonService.ActivityKind,Map<String,Long>>(SeasonService.ActivityKind.class);
        for(var entry:configured.entrySet()) {
            require(Set.of(SeasonService.ActivityKind.KILL,SeasonService.ActivityKind.MINE,SeasonService.ActivityKind.HARVEST).contains(entry.getKey()),INVALID_INPUT,"Only verified kill, mining and harvest activities can award coins");
            var targets=Map.copyOf(entry.getValue());require(targets.size()<=10000,INVALID_INPUT,"Too many activity coin targets");
            targets.forEach((target,coins)->{text(target,"coin activity target",200);require(coins>=0&&coins<=100000,INVALID_INPUT,"Activity coin rewards must be whole numbers from 0 to 100000");});rewards.put(entry.getKey(),targets);
        }
        coinRewards=Map.copyOf(rewards);
    }
    public record Block(UUID world,int x,int y,int z){public Block{Objects.requireNonNull(world);}}
    /** Persist before a placement is allowed. Even a subsequently cancelled placement conservatively disables mining rewards at this position. */
    public void markPlayerPlacement(Block block){store.transaction(tx->{String id=blockKey(block);var old=tx.find("activity_block",id);if(old.isEmpty())tx.save("activity_block",id,0,fields("placed",true,"placedAt",clock.instant()));else if(!old.get().value("placed").equals("true"))save(tx,old.get(),"placed",true,"placedAt",clock.instant());return null;});}
    /** One natural mining award per position in a world UUID; placing and breaking it cannot create a new source. */
    public boolean verifiedNaturalBreak(UUID actor,Block block,String target,long xp){
        return verifiedNaturalBreak(new MinedBlock(actor, block, target, xp, clock.instant()));
    }
    public record MinedBlock(UUID actor, Block block, String target, long xp, java.time.Instant occurredAt) {}
    public boolean verifiedNaturalBreak(MinedBlock mined) {
        return store.transaction(tx -> {
            String id = blockKey(mined.block());
            var placement = tx.find("activity_block", id).filter(row -> row.value("placed").equals("true"));
            if (placement.isPresent()) {
                String placedAt = placement.get().value("placedAt");
                if (placedAt.isEmpty() || !mined.occurredAt().isBefore(java.time.Instant.parse(placedAt))) return false;
            }
            return enqueue(tx, mined.actor(), SeasonService.ActivityKind.MINE, mined.target(), mined.xp(), "mine:" + id, mined.occurredAt());
        });
    }
    public record Death(UUID actor, UUID world, UUID entity, String target, long xp, java.time.Instant occurredAt) {}
    public boolean verifiedDeath(UUID actor,UUID world,UUID entity,String target,long xp){
        return verifiedDeath(new Death(actor,world,entity,target,xp,clock.instant()));
    }
    public boolean verifiedDeath(Death death){
        return store.transaction(tx->enqueue(tx,death.actor,SeasonService.ActivityKind.KILL,death.target,death.xp,
            "death:"+death.world+":"+death.entity,death.occurredAt));
    }
    /** The verified farming generation and original persistent position identify a crop cycle across restarts. */
    public boolean verifiedHarvest(UUID actor,Block block,String target,int nativeGeneration,long xp){
        require(nativeGeneration>=0,INVALID_INPUT,"Invalid farming generation");
        return store.transaction(tx->enqueue(tx,actor,SeasonService.ActivityKind.HARVEST,target,xp,"harvest:"+blockKey(block)+":"+nativeGeneration));
    }
    /** Native successful harvest transition: generation plus saved harvest time survives component recreation and replanting. */
    public boolean verifiedHarvestCycle(UUID actor,Block block,String target,String cycle,long xp){
        return verifiedHarvestCycle(new Harvest(actor, block, target, cycle, xp, clock.instant()));
    }
    public record Harvest(UUID actor, Block block, String target, String cycle, long xp, java.time.Instant occurredAt) {}
    public boolean verifiedHarvestCycle(Harvest harvest) {
        text(harvest.cycle(), "crop cycle", 100);
        return store.transaction(tx -> enqueue(tx, harvest.actor(), SeasonService.ActivityKind.HARVEST,
            harvest.target(), harvest.xp(), "harvest:" + blockKey(harvest.block()) + ":" + harvest.cycle(), harvest.occurredAt()));
    }
    /** Any other verified activity. {@code source} names the one real thing that happened and never repeats, so a retry
     * pays once. Passes with their own XP rates decide what {@code quantity} is worth; others give nothing for it. */
    public record Counted(UUID actor, SeasonService.ActivityKind kind, String target, long quantity, String source, java.time.Instant occurredAt) {
        private static final Set<SeasonService.ActivityKind> KINDS = EnumSet.of(SeasonService.ActivityKind.FISH_TRAP, SeasonService.ActivityKind.PLAYTIME,
            SeasonService.ActivityKind.DISCOVER, SeasonService.ActivityKind.TRAVEL, SeasonService.ActivityKind.ELITE, SeasonService.ActivityKind.BOSS,
            SeasonService.ActivityKind.TAME, SeasonService.ActivityKind.ANIMAL);
        public Counted {
            Objects.requireNonNull(actor); Objects.requireNonNull(occurredAt); text(target, "activity target", 200); text(source, "activity source", 200);
            require(KINDS.contains(kind), INVALID_INPUT, "This activity has its own verified entry point");
            require(quantity > 0 && quantity <= 1_000_000, INVALID_INPUT, "Invalid activity quantity");
        }
    }
    public boolean verifiedCount(Counted counted) {
        return store.transaction(tx -> enqueue(tx, counted.actor(), counted.kind(), counted.target(), counted.quantity(), 1,
            counted.kind() + ":" + counted.source(), counted.occurredAt()));
    }
    private boolean enqueue(TransactionalStore.Transaction tx,UUID actor,SeasonService.ActivityKind kind,String target,long xp,String source){
        return enqueue(tx,actor,kind,target,xp,source,clock.instant());
    }
    private boolean enqueue(TransactionalStore.Transaction tx,UUID actor,SeasonService.ActivityKind kind,String target,long xp,String source,java.time.Instant occurredAt){
        return enqueue(tx,actor,kind,target,1,xp,source,occurredAt);
    }
    private boolean enqueue(TransactionalStore.Transaction tx,UUID actor,SeasonService.ActivityKind kind,String target,long quantity,long xp,String source,java.time.Instant occurredAt){
        Objects.requireNonNull(actor);text(target,"activity target",200);require(xp>=0&&xp<=100000,INVALID_INPUT,"Invalid configured XP");String id=key(source);
        if(tx.find("activity_outbox",id).isPresent())return false;
        if(tx.find("account",actor.toString()).isEmpty())return false;
        UUID event=UUID.nameUUIDFromBytes(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        // Delivered rows leave the outbox. The receipt they left behind still refuses the same source.
        if(tx.find("activity_event",key(event.toString())).isPresent())return false;
        long coins=coinRewards.getOrDefault(kind,Map.of()).getOrDefault(target,0L);
        tx.save("activity_outbox",id,0,fields("event",event,"actor",actor,"kind",kind,"target",target,"quantity",quantity,"xp",xp,"coins",coins,"source",source,"occurredAt",occurredAt,"state","READY"));return true;
    }
    /** XP and coins have independent stable receipts. A retry after XP committed still credits
     * pending coins, and a retry after the ledger committed never pays twice. */
    public boolean hasPending(){return store.transaction(tx->tx.scan("activity_outbox").stream().anyMatch(row->row.value("state").equals("READY")));}
    /** Worker entry point. A committed outbox write wakes the next poll, even during an empty scan. */
    public int pollPending(int limit) {
        require(limit>0 && limit<=500, INVALID_INPUT, "Invalid activity batch");
        long version = batched.committedVersion("activity_outbox");
        if (version == lastEmptyOutboxVersion) return 0;
        int delivered = batched.batch(() -> drain(limit));
        if (delivered == 0) lastEmptyOutboxVersion = version;
        return delivered;
    }
    public int drain(int limit){
        require(limit>0&&limit<=500,INVALID_INPUT,"Invalid activity batch");var batch=store.transaction(tx->tx.scan("activity_outbox").stream().filter(r->r.value("state").equals("READY")).limit(limit).toList());
        clearDelivered(limit);
        for(var row:batch){seasons.recordActivity(new SeasonService.Activity(UUID.fromString(row.value("event")),UUID.fromString(row.value("actor")),SeasonService.ActivityKind.valueOf(row.value("kind")),row.value("target"),row.value("quantity").isEmpty()?1:row.number("quantity"),row.number("xp"),row.value("source"),true,row.value("occurredAt").isEmpty()?null:java.time.Instant.parse(row.value("occurredAt"))));
            // Rows written before coin rewards existed intentionally pay zero, even after reconfiguration.
            long coins=row.value("coins").isEmpty()?0:row.number("coins");
            if(coins>0)economy.credit(Owner.player(UUID.fromString(row.value("actor"))),coins,"activity-coins:"+row.key());
            // Another drain may have finished this row first.
            store.transaction(tx->{tx.find("activity_outbox",row.key()).ifPresent(latest->tx.delete("activity_outbox",latest.key(),latest.revision()));return null;});}
        return batch.size();
    }
    /** Older versions kept every delivered row, and each poll reads the whole outbox. Clear them a few at a time. */
    private void clearDelivered(int limit) {
        store.transaction(tx -> {
            tx.scan("activity_outbox").stream().filter(r -> r.value("state").equals("DELIVERED")).limit(limit).toList().forEach(row -> {
                if (tx.find("activity_event", key(row.value("event"))).isPresent()) tx.delete("activity_outbox", row.key(), row.revision());
            });
            return null;
        });
    }
    private static String blockKey(Block b){return key(b.world.toString(),Integer.toString(b.x),Integer.toString(b.y),Integer.toString(b.z));}
}

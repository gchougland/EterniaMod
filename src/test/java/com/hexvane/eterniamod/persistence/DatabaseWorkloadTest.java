package com.hexvane.eterniamod.persistence;

import com.hexvane.eterniamod.domain.*;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseWorkloadTest {
    private static EterniaServices recordingServices(InMemoryStore db,List<String> calls) {
        return new EterniaServices(new TransactionalStore(){
            public <T>T transaction(Function<Transaction,T> work){return db.transaction(tx->work.apply(new Transaction(){
                public Optional<Row> find(String ns,String key){calls.add("find "+ns);return tx.find(ns,key);}
                public Map<String,Row> findAll(String ns,Collection<String> keys){calls.add("batch "+ns);return tx.findAll(ns,keys);}
                public List<Row> scan(String ns){calls.add("scan "+ns);return tx.scan(ns);}
                public Optional<String> firstKey(String ns){calls.add("first "+ns);return tx.firstKey(ns);}
                public Row save(String ns,String key,long rev,Map<String,String> fields){calls.add("save "+ns);return tx.save(ns,key,rev,fields);}
            }));}
        });
    }
    @Test void paidRankLookupReadsOnlyTheOwnersIndexedGrantsIncludingPreexistingPurchases() {
        var db = new InMemoryStore();
        var before = new EterniaServices(db);
        var buyer = Owner.player(UUID.randomUUID());
        var other = Owner.player(UUID.randomUUID());
        before.ownership().grant(new OwnershipService.GrantRequest("founder",buyer,SupporterRanks.content("founder"),
            OwnershipService.Kind.UNLOCK,1,null));
        before.ownership().grant(new OwnershipService.GrantRequest("expired",buyer,SupporterRanks.content("eternal"),
            OwnershipService.Kind.UNLOCK,1,Instant.EPOCH));
        before.ownership().grant(new OwnershipService.GrantRequest("other",other,SupporterRanks.step("none","cosmic"),
            OwnershipService.Kind.UNLOCK,1,null));
        db.transaction(tx -> tx.clear("owner_rank_grants")); // existing server before the index was installed
        var calls = new ArrayList<String>();
        var live = recordingServices(db,calls);
        calls.clear();
        assertEquals(List.of("founder"),live.ranks().paid(buyer.id()));
        assertEquals(List.of("find owner_rank_grants","batch grant"),calls);
        calls.clear();
        assertTrue(live.ranks().paid(UUID.randomUUID()).isEmpty());
        assertEquals(List.of("find owner_rank_grants"),calls);
        live.ownership().revokeSource("founder");
        assertTrue(live.ranks().paid(buyer.id()).isEmpty());
        assertThrows(IllegalStateException.class, () -> live.batch(() -> {
            live.ownership().grant(new OwnershipService.GrantRequest("trial",buyer,SupporterRanks.content("eternal"),
                OwnershipService.Kind.UNLOCK,1,null));
            assertEquals(List.of("eternal"),live.ranks().paid(buyer.id()));
            throw new IllegalStateException("rollback");
        }));
        assertTrue(new EterniaServices(db).ranks().paid(buyer.id()).isEmpty());
    }
    @Test void returningPlayersCheckStarterFurnitureWithTwoBulkReads() {
        var calls = new ArrayList<String>();
        var services = recordingServices(new InMemoryStore(), calls);
        var owner = Owner.player(UUID.randomUUID());
        var grants = services.starters().free().stream().map(content -> new OwnershipService.GrantRequest(
            "starter-v1:"+owner.key()+":"+content, owner, content,
            content.startsWith("eternia:house/") ? OwnershipService.Kind.UNLOCK : OwnershipService.Kind.QUANTITY, 1, null)).toList();
        services.ownership().grantAll(grants);
        calls.clear();
        services.ownership().grantAll(grants);
        assertEquals(List.of("batch grant_receipt", "batch grant"), calls);
        assertEquals(1, services.ownership().available(owner,"eternia:prop/village_table"));
        var first = grants.getFirst();
        var conflict = new OwnershipService.GrantRequest(first.receipt(),owner,"eternia:prop/other",first.kind(),1,null);
        var fresh = new OwnershipService.GrantRequest("new",owner,"eternia:prop/new",OwnershipService.Kind.QUANTITY,1,null);
        assertThrows(DomainException.class, () -> services.ownership().grantAll(List.of(fresh, conflict)));
        assertEquals(0, services.ownership().available(owner,fresh.contentId()));
        services.ownership().grantAll(List.of(first, fresh));
        assertEquals(1, services.ownership().available(owner,fresh.contentId()));
    }
    @Test void returningPlayersKeepTheirSelectedSeasonWithoutLoadingEveryPassOrCheckingPaidGrants() {
        var calls=new ArrayList<String>();
        var db=new InMemoryStore();
        var services=recordingServices(db,calls);
        UUID actor=UUID.randomUUID();String account=actor.toString();
        services.accounts().recordAuthenticatedLogin(actor,"Traveler");
        services.seasons().ensureSelected(actor);
        assertTrue(db.transaction(tx->tx.find("active_season",account)).isEmpty());
        for(String id:List.of("eternia:zz","eternia:aa"))
            services.seasons().register(new SeasonService.Definition(id,id,List.of(100L),List.of(),List.of()));
        calls.clear();services.seasons().ensureSelected(actor);
        assertTrue(calls.contains("first season_definition"));assertFalse(calls.contains("scan season_definition"));
        assertEquals("eternia:aa",db.transaction(tx->tx.find("active_season",account)).orElseThrow().value("season"));
        services.seasons().select(actor,"eternia:zz");
        var pinned=db.transaction(tx->{var r=tx.find("active_season",account).orElseThrow();
            return tx.save(r.namespace(),account,r.revision(),Map.of("season","eternia:zz","pinQuest","quest"));});
        calls.clear();services.seasons().ensureSelected(actor);
        assertEquals(List.of("find active_season","find season_definition"),calls);
        assertEquals(pinned,db.transaction(tx->tx.find("active_season",account)).orElseThrow());
        // Repair a stale selection without looking at any other player's records.
        db.transaction(tx->{tx.delete("season_definition","eternia:zz",1);return null;});
        services.seasons().ensureSelected(actor);
        var repaired=db.transaction(tx->tx.find("active_season",account)).orElseThrow();
        assertEquals("eternia:aa",repaired.value("season"));assertEquals("",repaired.value("pinQuest"));
    }
    @Test void waygateChecksReadOnlyCommittedGrantsAndInstancesWithoutStorage() {
        var db=new Counted();var services=new EterniaServices(db);var placer=UUID.randomUUID();
        var owner=Owner.guild(UUID.randomUUID());var property=UUID.randomUUID();var id=UUID.randomUUID();
        services.ownership().grant(new OwnershipService.GrantRequest("gate",owner,GuildBenefitService.WAYGATE,OwnershipService.Kind.UNLOCK,1,null));
        var placed=services.provenance().recordVerifiedPlacement(id,owner,placer,property,GuildBenefitService.WAYGATE_PROP,"test",Map.of(),"place");
        // Restart seeds committed records, including portals placed before the server started.
        var live=new EterniaServices(db);
        assertThrows(IllegalStateException.class,()->live.batch(()->{
            live.ownership().revokeSource("gate");
            assertTrue(live.ownership().ownsWaygateNow(owner));
            throw new IllegalStateException("roll back");
        }));
        int before=db.transactions;
        for(int i=0;i<100;i++){
            assertTrue(live.ownership().ownsWaygateNow(owner));
            assertFalse(live.ownership().ownsWaygateNow(Owner.player(placer)));
            assertEquals(placed,live.provenance().waygateNow(id).orElseThrow());
        }
        assertEquals(before,db.transactions);
        live.provenance().acknowledgePacked(id,placed.revision(),"packed");
        live.ownership().revokeSource("gate");
        before=db.transactions;
        assertFalse(live.ownership().ownsWaygateNow(owner));
        assertEquals("PACKED",live.provenance().waygateNow(id).orElseThrow().state());
        assertEquals(before,db.transactions);
    }
    static class Counted implements TransactionalStore {
        final InMemoryStore inner=new InMemoryStore();int transactions;
        public <T>T transaction(Function<Transaction,T> work){transactions++;return inner.transaction(work);}
    }
    @Test void idleActivityPollsReuseEmptyQueueButNewEventsWakeItAndBatchPaysExactlyOnce(){
        var counted=new Counted();var services=new EterniaServices(counted);var actor=UUID.randomUUID();
        services.accounts().recordAuthenticatedLogin(actor,"Miner");
        services.activitySources().configureCoinRewards(Map.of(SeasonService.ActivityKind.KILL,Map.of("Skeleton",2L)));
        java.util.function.Supplier<Boolean> pending=()->services.readView("outbox",Duration.ofSeconds(10),()->services.activitySources().hasPending());
        counted.transactions=0;for(int i=0;i<100;i++)assertFalse(pending.get());assertEquals(1,counted.transactions);
        var world=UUID.randomUUID();for(int i=0;i<20;i++)services.activitySources().verifiedDeath(actor,world,UUID.randomUUID(),"Skeleton",10);
        assertTrue(pending.get());counted.transactions=0;
        assertEquals(20,services.batch(()->services.activitySources().drain(25)));assertEquals(1,counted.transactions);
        assertFalse(pending.get());assertEquals(40,services.economy().balance(Owner.player(actor)).available());
        assertEquals(0,services.batch(()->services.activitySources().drain(25)));assertEquals(40,services.economy().balance(Owner.player(actor)).available());
    }
    @Test void cosmeticProjectionIsReadOnlyAndRevokedGrantsInvalidatePetsAndWardrobe(){
        var counted=new Counted();var services=new EterniaServices(counted);var actor=UUID.randomUUID();var owner=Owner.player(actor);
        services.accounts().recordAuthenticatedLogin(actor,"Collector");
        services.collection().register(new CollectionService.Definition("eternia:shirt/test","Shirt",CollectionService.Kind.WEARABLE,"top","Shirt"));
        services.collection().register(new CollectionService.Definition("eternia:pet/test","Pet",CollectionService.Kind.PET,"","Pet"));
        services.ownership().grant(new OwnershipService.GrantRequest("shirt",owner,"eternia:shirt/test",OwnershipService.Kind.UNLOCK,1,null));
        var grant=services.ownership().grant(new OwnershipService.GrantRequest("pet",owner,"eternia:pet/test",OwnershipService.Kind.QUANTITY,1,null));
        services.collection().equip(actor,"eternia:shirt/test");var pet=services.collection().materializePet(owner,grant.id(),0);services.collection().follow(actor,pet.id());
        java.util.function.Supplier<CollectionService.RenderState> render=()->services.readView("renderer",Duration.ofSeconds(10),()->services.collection().renderState(Set.of(actor)));
        counted.transactions=0;for(int i=0;i<100;i++){var state=render.get();assertEquals(1,state.pets().size());assertEquals("eternia:shirt/test",state.selections().get(actor).wearables().get("top"));}assertEquals(1,counted.transactions);
        services.ownership().revokeSource("shirt");services.ownership().revokeSource("pet");
        var revoked=render.get();assertTrue(revoked.pets().isEmpty());assertTrue(revoked.selections().get(actor).wearables().isEmpty());
        assertThrows(DomainException.class,()->services.collection().follow(actor,pet.id()));
    }
}

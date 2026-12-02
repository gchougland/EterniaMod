package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.ActivitySourceService.Death;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.SeasonService;
import com.hexvane.eterniamod.persistence.LocalFileStore;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DeathInboxTest {
    @Test void busyStoragePreservesEachPlayersQuestAndCoinCredit(@TempDir Path directory) throws Exception {
        try (var store = new LocalFileStore(directory.resolve("activity.data"));
             var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var time = Instant.parse("2026-12-01T20:00:00Z");
            var services = new EterniaServices(store, Clock.fixed(time, ZoneOffset.UTC), UUID::randomUUID);
            String target = "Skeleton_Archer";
            var quest = new SeasonService.Quest("eternia:archers", SeasonService.ActivityKind.KILL,
                SeasonService.ObjectiveKind.COUNT, Set.of(target), 2, 10, 13L, SeasonService.Cadence.DAILY,
                "Archer hunt", "Defeat two archers.");
            var pass = new SeasonService.Definition("eternia:hunt", "Hunt", List.of(1000L), List.of(), List.of(quest));
            services.seasons().register(pass);
            services.activitySources().configureCoinRewards(Map.of(SeasonService.ActivityKind.KILL, Map.of(target, 3L)));
            var actors = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
            for (int i = 0; i < actors.size(); i++) {
                services.accounts().recordAuthenticatedLogin(actors.get(i), "Hunter" + i);
                services.seasons().select(actors.get(i), pass.id());
            }
            var inbox = new DeathInbox(32);
            var world = UUID.randomUUID();
            var entered = new CountDownLatch(1);
            var release = new CompletableFuture<Void>();
            var holder = threads.submit(() -> store.transaction(tx -> {
                entered.countDown();
                release.orTimeout(10, TimeUnit.SECONDS).join();
                return null;
            }));
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                var first = new Death(actors.getFirst(), world, UUID.randomUUID(), target, 1, time);
                inbox.offer(first);
                var writer = threads.submit(() -> inbox.persistBatch(services, 32));
                var producers = new ArrayList<Future<?>>();
                for (UUID actor : actors) {
                    producers.add(threads.submit(() -> {
                        for (int i = 0; i < 2; i++)
                            inbox.offer(new Death(actor, world, UUID.randomUUID(), target, 1, time));
                    }));
                }
                for (var producer : producers) producer.get(2, TimeUnit.SECONDS);
                inbox.offer(first);
                assertFalse(writer.isDone());
                release.complete(null);
                writer.get(5, TimeUnit.SECONDS);
            } finally {
                release.complete(null);
                holder.get(5, TimeUnit.SECONDS);
            }
            inbox.persistBatch(services, 32);
            assertEquals(7, services.batch(() -> services.activitySources().drain(32)).intValue());
            for (UUID actor : actors) {
                int kills = actor.equals(actors.getFirst()) ? 3 : 2;
                assertEquals(kills, services.accounts().stats(actor).orElseThrow().mobsDefeated());
                assertTrue(services.seasons().quests(actor, pass.id()).getFirst().completed());
                assertEquals(13 + 3 * kills, services.economy().balance(Owner.player(actor)).available());
            }
            assertEquals(0, services.activitySources().drain(32));
        }
    }

    private static Death death() {
        return new Death(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"boar",10,Instant.now());
    }

    @Test void slowPersistenceDoesNotHoldProducersAndFailedBatchRemainsForShutdown() throws Exception {
        var inbox=new DeathInbox(2);
        var first=death(); var second=death();
        inbox.offer(first);
        var started=new CountDownLatch(1); var release=new CountDownLatch(1);
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            var flush=threads.submit(()->inbox.flush(2,batch->{
                started.countDown();
                try { release.await(5,TimeUnit.SECONDS); }
                catch(InterruptedException ex){ Thread.currentThread().interrupt(); }
                throw new IllegalStateException("storage unavailable");
            }));
            try{
                assertTrue(started.await(2,TimeUnit.SECONDS));
                threads.submit(()->{inbox.offer(second);inbox.offer(death());}).get(2,TimeUnit.SECONDS);
                assertEquals(1,inbox.takeOverflow());
            }finally{release.countDown();}
            assertThrows(ExecutionException.class,()->flush.get(2,TimeUnit.SECONDS));
        }
        inbox.stopAccepting();
        inbox.offer(death());
        assertEquals(2,inbox.flush(2,batch->assertEquals(List.of(first,second),batch)));
        assertEquals(0,inbox.flush(2,batch->fail()));
    }
}

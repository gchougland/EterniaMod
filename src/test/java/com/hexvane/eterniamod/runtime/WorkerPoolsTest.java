package com.hexvane.eterniamod.runtime;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkerPoolsTest {
    @Test void acceptedWorldJobsCanFinishTheirSavesBeforeStorageCloses() throws Exception {
        var pools = new WorkerPools();
        var world = new WorkerPools.Key<>("terraform", Executors::newSingleThreadExecutor);
        var storage = new WorkerPools.Key<>("saves", WorkerPools.Phase.STORAGE, Executors::newSingleThreadExecutor);
        var timer = WorkerPools.worldTimer("automatic-packing");
        var saved = new CountDownLatch(2);
        var pool = pools.get(world);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var first = pool.submit(() -> {
            started.countDown();
            assertTrue(finish.await(3, TimeUnit.SECONDS));
            pools.get(storage).execute(saved::countDown);
            return true;
        });
        pool.submit(() -> pools.get(storage).execute(saved::countDown));
        var previews = pools.get(timer);
        previews.scheduleAtFixedRate(() -> {}, 10, 10, TimeUnit.SECONDS);
        var retry = previews.schedule(() -> fail("A delayed evacuation retry ran during shutdown"), 1, TimeUnit.HOURS);
        var warnings = new ArrayList<String>();
        assertTrue(started.await(3, TimeUnit.SECONDS));
        var drain = Thread.startVirtualThread(() -> pools.drain(WorkerPools.Phase.WORLD, warnings::add));
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!pool.isShutdown() && System.nanoTime() < deadline) Thread.sleep(1);
            assertTrue(pool.isShutdown());
            assertThrows(RejectedExecutionException.class, () -> pools.get(world));
        } finally {
            finish.countDown();
            drain.join(4000);
        }
        assertFalse(drain.isAlive());
        assertTrue(first.get());
        assertTrue(pool.isTerminated());
        assertTrue(previews.isTerminated());
        assertTrue(retry.isCancelled());
        var writes = pools.get(storage);
        pools.drain(WorkerPools.Phase.STORAGE, warnings::add);
        assertEquals(0, saved.getCount());
        assertTrue(writes.isTerminated());
        assertTrue(warnings.isEmpty());
    }
}

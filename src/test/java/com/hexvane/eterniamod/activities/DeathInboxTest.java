package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.ActivitySourceService.Death;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeathInboxTest {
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

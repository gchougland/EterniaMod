package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.persistence.LocalFileStore;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AdminContentGrantTest {
    @Test void delayedGrantsQueueWithoutBlockingAndDrainOncePerReceipt(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("authority.bin");
        var first = Owner.player(UUID.randomUUID());
        var second = Owner.player(UUID.randomUUID());
        String content = "eternia:prop/cacti";
        var a = new OwnershipService.GrantRequest("admin:first", first, content, OwnershipService.Kind.QUANTITY, 2, null);
        var b = new OwnershipService.GrantRequest("admin:second", second, content, OwnershipService.Kind.QUANTITY, 1, null);
        try (var store = new LocalFileStore(file); var worker = AdminContentGrants.WORKER.factory().get()) {
            var services = new EterniaServices(store);
            services.accounts().recordAuthenticatedLogin(first.id(), "First");
            services.accounts().recordAuthenticatedLogin(second.id(), "Second");
            CompletableFuture<OwnershipService.Grant> pending;
            CompletableFuture<OwnershipService.Grant> queued;
            synchronized (store) {
                pending = AdminContentGrants.submit(worker, services, a);
                queued = AdminContentGrants.submit(worker, services, b);
                while (worker.getQueue().remainingCapacity() > 0)
                    AdminContentGrants.submit(worker, services, a);
                assertThrows(RejectedExecutionException.class, () -> AdminContentGrants.submit(worker, services, b));
                assertFalse(pending.isDone());
                assertFalse(queued.isDone());
                worker.shutdown();
            }
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
            assertEquals(first, pending.join().owner());
            assertEquals(second, queued.join().owner());
        }
        try (var reopened = new LocalFileStore(file)) {
            var services = new EterniaServices(reopened);
            assertEquals(2, services.ownership().available(first, content));
            assertEquals(1, services.ownership().available(second, content));
        }
    }
}

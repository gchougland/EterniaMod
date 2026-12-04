package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.runtime.WorkerPools;
import java.util.concurrent.*;

final class AdminContentGrants {
    private AdminContentGrants() {}

    static final WorkerPools.Key<ThreadPoolExecutor> WORKER = new WorkerPools.Key<>("Content grants", WorkerPools.Phase.STORAGE,
        () -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32),
            Thread.ofPlatform().daemon().name("Eternia-content-grants-", 0).factory()));

    static CompletableFuture<OwnershipService.Grant> submit(Executor worker, EterniaServices services, OwnershipService.GrantRequest request) {
        return CompletableFuture.supplyAsync(() -> services.batch(() -> {
            Owner target = request.owner();
            boolean exists = switch (target.kind()) {
                case PLAYER -> services.accounts().find(target.id()).isPresent();
                case GUILD -> services.guilds().find(target.id()).isPresent();
                case SERVER -> false;
            };
            if (!exists) throw new DomainException(DomainException.Code.NOT_FOUND, "Recipient must be an existing player or guild");
            return services.ownership().grant(request);
        }), worker);
    }
}

package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.prop.VanillaFurniture;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** One pending decoration change per actor and plot. Storage workers may await a world phase. */
public final class PropWork {
    private static final Set<UUID> actors = ConcurrentHashMap.newKeySet();
    private static final Set<UUID> plots = ConcurrentHashMap.newKeySet();
    private static final Set<com.hexvane.eterniamod.domain.Owner> inventories = ConcurrentHashMap.newKeySet();
    private static final WorkerPools.Key<ExecutorService> workers =
        new WorkerPools.Key<>("PropWork", () -> new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(32), Thread.ofPlatform().daemon().name("Eternia-props-", 0).factory()));
    private PropWork() {}

    public static boolean pending(UUID actor) { return actors.contains(actor); }

    public static <T> CompletableFuture<T> submit(UUID actor, UUID plot, Callable<T> action) {
        return submit(actor,plot,null,action);
    }

    public static <T> CompletableFuture<T> submit(UUID actor, UUID plot, com.hexvane.eterniamod.domain.Owner inventory, Callable<T> action) {
        if (!actors.add(actor)) return busy();
        if (!plots.add(plot)) { actors.remove(actor); return busy(); }
        if (inventory != null && !inventories.add(inventory)) { plots.remove(plot); actors.remove(actor); return busy(); }
        try {
            return CompletableFuture.supplyAsync(() -> {
                try { return action.call(); }
                catch (Exception failure) { throw new CompletionException(failure); }
                finally { if (inventory != null) inventories.remove(inventory); plots.remove(plot); actors.remove(actor); }
            }, workers.get());
        } catch (RejectedExecutionException full) {
            if (inventory != null) inventories.remove(inventory);
            plots.remove(plot); actors.remove(actor); return busy();
        }
    }

    /** Automatic recovery shares the plot reservation with manual pickup and placement. A busy plot can retry on open. */
    public static CompletableFuture<Integer> recoverPlot(UUID plot, Supplier<Integer> recover) {
        if (!plots.add(plot)) return CompletableFuture.completedFuture(0);
        try {
            return CompletableFuture.supplyAsync(() -> {
                try { return recover.get(); }
                finally { plots.remove(plot); }
            }, workers.get());
        } catch (RejectedExecutionException busy) {
            plots.remove(plot);
            return CompletableFuture.completedFuture(0);
        }
    }

    /** Advisory stock after a committed placement. Each subsequent click still reserves its own copy. */
    static CompletableFuture<Boolean> hasAnother(EterniaServices services, Owner owner, String prop) {
        if (VanillaFurniture.includes(prop)) return CompletableFuture.completedFuture(true);
        if (owner == null) return CompletableFuture.completedFuture(false);
        String content = "eternia:prop/" + prop;
        try {
            return CompletableFuture.supplyAsync(() -> spareCopy(services,owner,content), workers.get());
        } catch (RejectedExecutionException full) {
            return CompletableFuture.failedFuture(full);
        }
    }

    static boolean spareCopy(EterniaServices services, Owner owner, String content) {
        return services.batch(() -> services.ownership().available(owner,content) > 0 ||
            services.provenance().ownedInstances(owner).stream()
                .anyMatch(item -> item.contentId().equals(content) && item.state().equals("PACKED")));
    }

    /** Hold custody across pickup and replacement when the source inventory is only known on the worker. */
    public static <T> T withInventory(com.hexvane.eterniamod.domain.Owner owner, Callable<T> action) throws Exception {
        if (!inventories.add(owner)) throw new IllegalStateException("A decoration change is in progress. Try again in a moment.");
        try { return action.call(); }
        finally { inventories.remove(owner); }
    }

    static String message(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error.getMessage() == null ? "The decoration change did not finish." : error.getMessage();
    }

    private static <T> CompletableFuture<T> busy() {
        return CompletableFuture.failedFuture(new IllegalStateException("A decoration change is in progress. Try again in a moment."));
    }

    public static <T> T world(World world, Supplier<T> action) {
        if (world.isInThread()) return action.get();
        if (!world.isAlive()) throw new IllegalStateException("The world has closed.");
        return CompletableFuture.supplyAsync(action, world).join();
    }
}

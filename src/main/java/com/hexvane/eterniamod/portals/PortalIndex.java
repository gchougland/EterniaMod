package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.PortalService;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import java.util.*;
import com.hexvane.eterniamod.runtime.WorkerPools;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Each online player's usable portals, kept in memory for the world map, which asks for markers per player many
 * times a second on the world thread. Reads never touch the store: a missing or out of date list is loaded on the
 * portal worker and the map shows the previous list meanwhile. Any portal change bumps one version so every list
 * reloads on its next read (portal changes are rare; a whole-list reload is one row and a batched lookup).
 */
public final class PortalIndex {
    private static final long MAX_AGE_MILLIS = 60_000;
    private static final long RETRY_MILLIS = 5_000;
    private static final WorkerPools.Key<ExecutorService> workers = new WorkerPools.Key<>(
        "PortalMarkers", WorkerPools.Phase.STORAGE, () -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("Eternia-portal-markers-", 0).factory()));

    private static final class Viewer {
        List<PortalService.Portal> portals = List.of();
        long version = -1;
        long loadedAt;
        long retryAt;
        boolean loading;
    }

    private final EterniaServices services;
    private final Function<UUID, CompletableFuture<List<PortalService.Portal>>> lookup;
    private final LongSupplier clock;
    private final Map<UUID, Viewer> lists = new ConcurrentHashMap<>();
    private final AtomicLong version = new AtomicLong();
    /** Who owns each pad, for the break guard. Filled at start and kept as pads come and go. */
    private final Map<String, Optional<UUID>> owners = new ConcurrentHashMap<>();
    private final Set<String> removedEarly = new HashSet<>();
    private volatile boolean ownersReady;
    private volatile long ownersRetryAt;

    PortalIndex(EterniaServices services) {
        this(services, player -> CompletableFuture.supplyAsync(() -> services.portals().known(player), workers.get()),
            System::currentTimeMillis);
    }

    PortalIndex(EterniaServices services, Function<UUID, CompletableFuture<List<PortalService.Portal>>> lookup,
                LongSupplier clock) {
        this.services = services;
        this.lookup = lookup;
        this.clock = clock;
    }

    /** The player's usable portals in {@code world}, as last loaded. Starts a reload when out of date. */
    public List<PortalService.Portal> inWorld(UUID player, String world) {
        Viewer viewer = lists.computeIfAbsent(player, unused -> new Viewer());
        synchronized (viewer) {
            long now = clock.getAsLong();
            long requested = version.get();
            if (!viewer.loading && now >= viewer.retryAt &&
                (viewer.version != requested || now - viewer.loadedAt >= MAX_AGE_MILLIS)) {
                viewer.loading = true;
                try {
                    lookup.apply(player).whenComplete((portals, error) -> {
                        // A reconnect gets a new Viewer. Late results can only update the detached one.
                        synchronized (viewer) {
                            viewer.loading = false;
                            if (error == null) {
                                viewer.portals = portals;
                                viewer.version = requested;
                                viewer.loadedAt = clock.getAsLong();
                            } else {
                                viewer.retryAt = clock.getAsLong() + RETRY_MILLIS;
                            }
                        }
                    });
                } catch (RejectedExecutionException full) {
                    viewer.loading = false;
                    viewer.retryAt = now + RETRY_MILLIS;
                }
            }
            return visible(viewer.portals, world);
        }
    }

    /** Which of a player's portals belong on the map of {@code world}. */
    static List<PortalService.Portal> visible(List<PortalService.Portal> known, String world) {
        return known.stream().filter(p -> p.world().equals(world)).toList();
    }

    /** Something about portals changed: every list reloads when next read. */
    public void changed() { version.incrementAndGet(); }

    /** A pad was adopted, saved or changed hands. */
    public void put(PortalService.Portal portal) { owners.put(portal.id(), Optional.ofNullable(portal.owner())); changed(); }
    /** World thread, as a pad goes down and before it is saved, so two quick placements cannot both pass the limit. */
    void placed(String id, UUID owner) { owners.put(id, Optional.of(owner)); }
    public void removed(String id) {
        synchronized (removedEarly) { if (!ownersReady) removedEarly.add(id); }
        owners.remove(id); changed();
    }

    /** The pad's owner when it has one and it is known here; empty for ownerless and not yet known pads. */
    public Optional<UUID> owner(String id) { return owners.getOrDefault(id, Optional.empty()); }

    /** How many pads this player owns in one world. Memory only; trust it once {@link #ownersReady}. */
    int count(UUID player, String world) {
        int count = 0;
        for (var pad : owners.entrySet())
            if (pad.getValue().filter(player::equals).isPresent() && pad.getKey().substring(0, pad.getKey().lastIndexOf('@')).equals(world)) count++;
        return count;
    }

    /** Whether every saved pad is in memory. Asks for them again, at most every few seconds, when an earlier read failed. */
    boolean ownersReady() {
        if (!ownersReady && clock.getAsLong() >= ownersRetryAt) loadOwners();
        return ownersReady;
    }

    /** Loads every pad's owner, at start. */
    void loadOwners() {
        ownersRetryAt = clock.getAsLong() + RETRY_MILLIS;
        SocialUiBootstrap.supply(services, () -> services.portals().all()).whenComplete((all, error) -> {
            // Until this loads, the break guard knows no owners and lets anyone break a pad, and nobody can place one.
            if (error != null) { com.hexvane.eterniamod.EterniaModPlugin.get().getLogger().atWarning().withCause(error).log("Could not load portal owners; portals are unprotected until they load"); return; }
            loaded(all);
        });
    }

    void loaded(List<PortalService.Portal> all) {
        synchronized (removedEarly) {
            // A pad broken while the list was on its way must not come back.
            for (var p : all) if (!removedEarly.contains(p.id())) owners.putIfAbsent(p.id(), Optional.ofNullable(p.owner()));
            ownersReady = true;
            removedEarly.clear();
        }
    }

    public void forget(UUID player) { lists.remove(player); }
}

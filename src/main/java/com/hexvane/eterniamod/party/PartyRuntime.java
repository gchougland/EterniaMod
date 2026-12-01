package com.hexvane.eterniamod.party;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.PartyService;
import com.hypixel.hytale.server.core.event.events.player.PlayerDisconnectEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerReadyEvent;
import com.hypixel.hytale.server.core.modules.entitystats.EntityStatMap;
import com.hypixel.hytale.server.core.modules.entitystats.asset.DefaultEntityStatTypes;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Keeps who is in which party in memory for online players, reads each party member's health on their own world
 * thread twice a second, and draws the party HUD from that. Store work runs on this class's own thread, never a world
 * thread. One call in plugin setup, one in shutdown.
 */
public final class PartyRuntime implements AutoCloseable {
    // Every party change reloads the rosters straight away (PartyActions); the timed reload is only a backstop for
    // changes made elsewhere, such as an admin reset, so it runs rarely.
    static final long TICK_MILLIS = 500, ROSTER_MILLIS = 60_000, STALE_MILLIS = 3_000;
    private static volatile PartyRuntime active;

    /** A health reading: the real Health stat, the world the player was in, and when it was read. */
    public record Health(float value, float max, UUID world, long at) {
        public float fraction() { return max <= 0 ? 0 : Math.clamp(value / max, 0, 1); }
    }

    /** One online player's party and the names of everyone in it. */
    record Roster(PartyService.Party party, Map<UUID, String> names) {}

    private final EterniaModPlugin plugin;
    private final Map<UUID, Roster> rosters = new ConcurrentHashMap<>();
    private final Map<UUID, Health> health = new ConcurrentHashMap<>();
    private final AtomicBoolean reloadQueued = new AtomicBoolean();
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-party").factory());
    private volatile boolean closed;

    private PartyRuntime(EterniaModPlugin plugin) { this.plugin = plugin; }

    public static PartyRuntime get() { return active; }

    public static PartyRuntime register(EterniaModPlugin plugin) {
        var runtime = new PartyRuntime(plugin);
        active = runtime;
        plugin.getEventRegistry().registerGlobal(PlayerReadyEvent.class, event -> runtime.reload());
        plugin.getEventRegistry().registerGlobal(PlayerDisconnectEvent.class, event -> {
            UUID id = event.getPlayerRef().getUuid();
            runtime.rosters.remove(id);
            runtime.health.remove(id);
            PartyHud.forget(id);
        });
        runtime.thread.scheduleWithFixedDelay(runtime::tick, TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS);
        runtime.thread.scheduleWithFixedDelay(runtime::reloadNow, ROSTER_MILLIS, ROSTER_MILLIS, TimeUnit.MILLISECONDS);
        return runtime;
    }

    /** Runs store work on the party thread. */
    public <T> CompletableFuture<T> supply(Supplier<T> work) {
        try { return CompletableFuture.supplyAsync(work, thread); }
        catch (RejectedExecutionException closing) { return CompletableFuture.supplyAsync(work); }
    }

    /** The latest reading for a player, or null when there is none from the last few seconds. */
    public Health health(UUID player) {
        Health h = health.get(player);
        return h == null || System.currentTimeMillis() - h.at() > STALE_MILLIS ? null : h;
    }

    /** Reads the rosters again soon, after anything that may have changed a party. */
    public void reload() {
        if (closed || !reloadQueued.compareAndSet(false, true)) return;
        try { thread.execute(this::reloadNow); }
        catch (RejectedExecutionException closing) { reloadQueued.set(false); }
    }

    private void reloadNow() {
        reloadQueued.set(false);
        try {
            var services = plugin.getServices();
            var universe = Universe.get();
            if (services == null || universe == null || closed) return;
            var online = new ArrayList<UUID>();
            for (PlayerRef p : List.copyOf(universe.getPlayers())) online.add(p.getUuid());
            var parties = services.parties().findAllNow(online);
            var everyone = new HashSet<UUID>();
            parties.values().forEach(p -> everyone.addAll(p.members()));
            // Nobody online is in a party: nothing to show and nothing to read.
            Map<UUID, Roster> fresh = parties.isEmpty() ? Map.of() : services.batch(() -> {
                var accounts = services.accounts().findAll(everyone);
                var out = new HashMap<UUID, Roster>();
                parties.forEach((id, p) -> {
                    var names = new HashMap<UUID, String>();
                    for (UUID m : p.members()) names.put(m, accounts.containsKey(m) ? accounts.get(m).displayName() : "Player");
                    out.put(id, new Roster(p, Map.copyOf(names)));
                });
                return out;
            });
            rosters.keySet().retainAll(fresh.keySet());
            rosters.putAll(fresh);
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Party roster could not refresh");
        }
    }

    /** Party thread: asks every world with someone in a party to read health and redraw the HUD. */
    private void tick() {
        try {
            var universe = Universe.get();
            if (universe == null || closed) return;
            for (World world : List.copyOf(universe.getWorlds().values())) {
                if (!world.isAlive()) continue;
                boolean any = false;
                for (PlayerRef p : world.getPlayerRefs()) if (rosters.containsKey(p.getUuid()) || PartyHud.showing(p.getUuid())) { any = true; break; }
                if (!any) continue;
                try { world.execute(() -> refresh(world)); } catch (RuntimeException closing) { /* world is going away */ }
            }
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Party HUD tick failed");
        }
    }

    /** World thread. Reads health for the players here, then redraws their party HUDs. */
    private void refresh(World world) {
        if (closed || !world.isAlive()) return;
        long now = System.currentTimeMillis();
        var players = List.copyOf(world.getPlayerRefs());
        for (PlayerRef p : players) {
            var ref = p.getReference();
            if (ref == null || !ref.isValid()) continue;
            EntityStatMap stats = ref.getStore().getComponent(ref, EntityStatMap.getComponentType());
            var hp = stats == null ? null : stats.get(DefaultEntityStatTypes.getHealth());
            if (hp != null) health.put(p.getUuid(), new Health(hp.get(), hp.getMax(), p.getWorldUuid(), now));
        }
        for (PlayerRef p : players) PartyHud.push(p, mates(p.getUuid(), p.getWorldUuid()));
    }

    /** What {@code viewer}'s HUD lists: every other member, leader first, with health when they are in the same world. */
    List<PartyHud.Mate> mates(UUID viewer, UUID world) {
        Roster roster = rosters.get(viewer);
        if (roster == null) return List.of();
        var universe = Universe.get();
        var out = new ArrayList<PartyHud.Mate>();
        var order = new ArrayList<>(roster.party().members());
        order.remove(roster.party().leader());
        order.addFirst(roster.party().leader());
        for (UUID id : order) {
            if (id.equals(viewer)) continue;
            Health h = health(id);
            boolean here = universe != null && universe.getPlayer(id) != null && h != null && h.world() != null && h.world().equals(world);
            out.add(new PartyHud.Mate(roster.names().getOrDefault(id, "Player"), id.equals(roster.party().leader()), here ? h : null));
        }
        return out;
    }

    @Override public void close() {
        closed = true;
        if (active == this) active = null;
        thread.shutdownNow();
    }

}

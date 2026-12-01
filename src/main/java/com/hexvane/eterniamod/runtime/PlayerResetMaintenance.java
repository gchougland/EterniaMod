package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.NativeClaimCoordinator;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.housing.relocation.NativeRelocationCoordinator;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.production.ProductionRuntime;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.event.events.BootEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerSetupConnectEvent;
import com.hypixel.hytale.server.core.universe.Universe;
import java.util.*;
import java.util.concurrent.*;

/** Startup maintenance runs before admitting players so old sessions cannot write back cleared inventory. */
public final class PlayerResetMaintenance {
    private PlayerResetMaintenance() {}

    public static void register(EterniaModPlugin plugin) {
        var services = plugin.getServices();
        var pending = PlayerReset.pending(services);
        if (pending.isEmpty()) return;
        var blocked = ConcurrentHashMap.<UUID>newKeySet();
        blocked.addAll(pending);
        var processing = new java.util.concurrent.atomic.AtomicBoolean(true);
        plugin.getEventRegistry().register(PlayerSetupConnectEvent.class, event -> {
            if (processing.get() || blocked.contains(event.getUuid())) {
                event.setReason(Message.raw("Eternia is finishing a player reset. Please try again shortly."));
                event.setCancelled(true);
            }
        });
        plugin.getEventRegistry().register(BootEvent.class, event ->
            Thread.ofPlatform().daemon(true).name("eternia-player-reset").start(() -> {
                try {
                    for (UUID player : pending) {
                        try {
                            reset(plugin, player);
                            blocked.remove(player);
                            plugin.getLogger().atInfo().log("Finished scheduled player reset for %s", player);
                        } catch (Exception failure) {
                            if (PlayerReset.releaseUntouched(services, player)) {
                                blocked.remove(player);
                                plugin.getLogger().atWarning().withCause(failure).log("Reset for %s stopped before changing native data; review before requesting it again", player);
                            } else {
                                plugin.getLogger().atSevere().withCause(failure).log("Reset for %s is pending recovery; this player remains closed to joins", player);
                            }
                        }
                    }
                } finally { processing.set(false); }
            }));
    }

    public static void reset(EterniaModPlugin plugin, UUID player) throws Exception {
        var services = plugin.getServices();
        var owner = Owner.player(player);
        var universe = Universe.get();
        if (universe.getPlayer(player) != null) throw new IllegalStateException("The player is online.");
        services.store().transaction(tx -> { PlayerReset.preflight(tx, player); return null; });
        var plots = new HashSet<UUID>();
        for (var slot : services.housing().slots(owner)) {
            var property = slot.propertyId();
            plots.add(property);
            if (slot.state() == HousingService.State.PACKED) continue;
            if (slot.state() != HousingService.State.ACTIVE)
                throw new IllegalStateException("Finish the pending move on plot " + property);
            var location = services.housing().property(property).orElseThrow().location();
            var world = location == null ? null : universe.getWorld(location.worldId());
            if (world == null) throw new IllegalStateException("The personal plot world is unavailable: " + property);
            var instances = new HashSet<UUID>();
            boolean hasHouse = false;
            for (var instance : services.provenance().instances(property)) {
                if (!instance.state().equals("PLACED")) continue;
                if (!owner.equals(instance.owner())) throw new IllegalStateException("Return other owners' items on plot " + property + " first.");
                instances.add(instance.id());
                if ("HOUSE".equals(instance.nativeData().get("kind"))) hasHouse = true;
            }
            var baseline = NativeRelocationCoordinator.resetBaseline(plugin, property);
            var box = new PlotRect(location.minX(), location.minZ(), location.width(), location.depth());
            NativeClaimCoordinator.loadGroundFor(world, box).join();
            boolean hasRecordedHouse = hasHouse;
            boolean prepared = PlayerReset.stepPrepared(services, player, property.toString());
            CompletableFuture.runAsync(() -> {
                var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(property);
                if (plot == null && !prepared || plot != null && plot.hasBuilding() && !hasRecordedHouse)
                    throw new IllegalStateException("Check the personal plot's original house and ownership.");
            }, world).join();
            if (!prepared) PlayerReset.prepareStep(services, player, property.toString());
            CompletableFuture.runAsync(() -> NativeRelocationCoordinator.resetPersonalGround(plugin, world,
                    property, owner, instances, baseline, prepared), world).join();
        }
        PlayerReset.prepareStep(services, player, "inventory");
        ProductionRuntime.get().forgetPlayer(player, plots).join();
        universe.getPlayerStorage().remove(player).join();
        PlayerReset.finish(services, player, plots);
        com.hexvane.eterniamod.hexplots.HexLand.clearCaches();
        com.hexvane.eterniamod.wildland.WildLandIndex.reload(services);
    }
}

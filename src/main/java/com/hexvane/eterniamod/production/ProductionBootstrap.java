package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.core.event.events.player.PlayerDisconnectEvent;
import com.hypixel.hytale.server.core.event.events.player.RemovedPlayerFromWorldEvent;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;

/** Wires idle production into the server. One call in plugin setup, one in shutdown. */
public final class ProductionBootstrap {
    private static volatile ProductionRuntime runtime;

    private ProductionBootstrap() {}

    public static void register(EterniaModPlugin plugin) {
        StationTrackerPreference.type = plugin.getEntityStoreRegistry().registerComponent(
            StationTrackerPreference.class, "EterniaStationTrackerPreference", StationTrackerPreference.CODEC);
        plugin.getCodecRegistry(Interaction.CODEC).register("EterniaStationUse", EterniaStationUse.class, EterniaStationUse.CODEC);
        plugin.getEntityStoreRegistry().registerSystem(new StationGuard.Break());
        plugin.getEntityStoreRegistry().registerSystem(new StationGuard.Place());
        plugin.getEventRegistry().registerGlobal(RemovedPlayerFromWorldEvent.class, ProductionHud::departed);
        plugin.getEventRegistry().registerGlobal(PlayerDisconnectEvent.class, event -> ProductionHud.forget(event.getPlayerRef().getUuid()));
        runtime = new ProductionRuntime(plugin);
        var visuals = runtime.visuals;
        plugin.getEventRegistry().registerGlobal(com.hypixel.hytale.server.core.universe.world.events.RemoveWorldEvent.class,
            event -> { if (!event.isCancelled()) visuals.unload(event.getWorld()); });
        plugin.getLogger().atInfo().log("Eternia production ready (%d professions, %d stations)", runtime.professions.all().size(), runtime.stations().size());
    }

    public static void close() {
        var current = runtime;
        runtime = null;
        if (current != null) current.close();
    }
}

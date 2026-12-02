package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.UUID;

import java.util.concurrent.CompletableFuture;

public final class BuildingPickupCommit {
    private BuildingPickupCommit() {}

    public static CompletableFuture<Integer> pickup(Ref<EntityStore> ref, Store<EntityStore> store,
            UUID plotId, EterniaModPlugin plugin) {
        var player = store.getComponent(ref, PlayerRef.getComponentType());
        World world = store.getExternalData().getWorld();
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var plot = manager.getPlot(plotId);
        if (player == null || plot == null || !plot.hasBuilding()
                || !HousingAccess.canNow(plugin, plot, player.getUuid(), "housing.structure"))
            return CompletableFuture.failedFuture(new IllegalStateException("You cannot pack this house."));
        var snapshot = plot.snapshot();
        var building = plot.getBuilding();
        var owner = HousingAccess.owner(snapshot);
        var actor = player.getUuid();
        Runnable validate = () -> {
            if (!ref.isValid() || manager.getPlot(plotId) != plot || plot.getBuilding() != building
                    || !owner.equals(HousingAccess.owner(plot)))
                throw new IllegalStateException("The house changed while packing.");
        };
        return PropWork.submit(actor, plotId, owner, () -> {
            if (!HousingAccess.can(plugin, snapshot, actor, "housing.structure"))
                throw new IllegalStateException("You cannot pack this house.");
            UUID house = NativePlacementTransactions.house(plugin, snapshot);
            var contents = NativePlacementTransactions.inTheWay(plugin, snapshot, house);
            for (var item : contents) {
                var operation = NativePlacementTransactions.pickup(plugin, world, snapshot, actor, item.id(), validate);
                try {
                    PropWork.world(world, () -> {
                        manager.removeProp(plot, item.id());
                        return manager.saveAsync();
                    }).join();
                    NativePlacementTransactions.complete(plugin, operation);
                } catch (RuntimeException failure) {
                    NativePlacementTransactions.lock(plugin, operation);
                    throw failure;
                }
            }
            var operation = NativePlacementTransactions.pickup(plugin, world, snapshot, actor, house, validate);
            try {
                PropWork.world(world, () -> {
                    plot.setBuilding(null);
                    manager.updatePlot(plot);
                    return manager.saveAsync();
                }).join();
                plugin.getServices().housing().updateBuildingPresent(plotId, false);
                NativePlacementTransactions.complete(plugin, operation);
            } catch (RuntimeException failure) {
                NativePlacementTransactions.lock(plugin, operation);
                throw failure;
            }
            return contents.size();
        });
    }
}

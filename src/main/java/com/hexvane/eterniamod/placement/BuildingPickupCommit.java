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

    /** Packs one house with its own decorations and additions. {@code instance} is its ownership record, null for the first house. */
    public static CompletableFuture<Integer> pickup(Ref<EntityStore> ref, Store<EntityStore> store,
            UUID plotId, UUID instance, EterniaModPlugin plugin) {
        var player = store.getComponent(ref, PlayerRef.getComponentType());
        World world = store.getExternalData().getWorld();
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var plot = manager.getPlot(plotId);
        if (player == null || plot == null || !plot.hasBuilding()
                || !HousingAccess.canNow(plugin, plot, player.getUuid(), "housing.structure"))
            return CompletableFuture.failedFuture(new IllegalStateException("You cannot pack this house."));
        var snapshot = plot.snapshot();
        var building = instance == null ? plot.getBuilding() : plot.building(instance);
        if (building == null) return CompletableFuture.failedFuture(new IllegalStateException("This house is already packed."));
        var actor = player.getUuid();
        return packOnPlot(plugin, world, manager, plot, snapshot, actor, instance, building, () -> {
            if (!ref.isValid()) throw new IllegalStateException("The house changed while packing.");
        });
    }

    /** {@code building} is the entry on the live plot. {@code current} runs on the world thread before each change. */
    public static CompletableFuture<Integer> packOnPlot(EterniaModPlugin plugin, World world, com.hexvane.eterniamod.hub.HubPlotManager manager,
            com.hexvane.eterniamod.hub.HubPlotRecord plot, com.hexvane.eterniamod.hub.HubPlotRecord snapshot, UUID actor, UUID instance,
            com.hexvane.eterniamod.hub.HubPlotBuilding building, Runnable current) {
        var plotId = plot.getPlotId();
        var owner = HousingAccess.owner(snapshot);
        Runnable validate = () -> {
            current.run();
            if (manager.getPlot(plotId) != plot || !plot.getBuildings().contains(building)
                    || !owner.equals(HousingAccess.owner(plot)))
                throw new IllegalStateException("The house changed while packing.");
        };
        return PropWork.submit(actor, plotId, owner, () -> {
            if (!HousingAccess.can(plugin, snapshot, actor, "housing.structure"))
                throw new IllegalStateException("You cannot pack this house.");
            UUID house = instance != null ? instance : NativePlacementTransactions.house(plugin, snapshot, building);
            var record = plugin.getServices().provenance().find(house).orElse(null);
            if (record == null || !"PLACED".equals(record.state()) || !plotId.equals(record.propertyId()) || !"HOUSE".equals(record.nativeData().get("kind")))
                throw new IllegalStateException("This house is already packed.");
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
                var stands = new java.util.concurrent.atomic.AtomicBoolean();
                PropWork.world(world, () -> {
                    plot.removeBuilding(building);
                    stands.set(plot.hasBuilding());
                    manager.updatePlot(plot);
                    return manager.saveAsync();
                }).join();
                plugin.getServices().housing().updateBuildingPresent(plotId, stands.get());
                NativePlacementTransactions.complete(plugin, operation);
            } catch (RuntimeException failure) {
                NativePlacementTransactions.lock(plugin, operation);
                throw failure;
            }
            return contents.size();
        });
    }
}

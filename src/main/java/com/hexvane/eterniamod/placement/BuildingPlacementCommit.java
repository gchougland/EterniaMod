package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.building.BuildingDefinition;
import com.hexvane.eterniamod.building.BuildingItemMetadata;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotBuilding;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.hub.HubPlotVisibilityOverlay;
import com.hexvane.eterniamod.hub.ManagementBlockLinker;
import com.hexvane.eterniamod.hub.ReplacedBlockCell;
import com.hexvane.eterniamod.hub.EterniaPlacedInstance;
import com.hexvane.eterniamod.prefab.BuildingPrefabOps;
import com.hexvane.eterniamod.prefab.PrefabEntityOps;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.CombinedItemContainer;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferUtil;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import javax.annotation.Nonnull;
import org.joml.Vector3i;

public final class BuildingPlacementCommit {
    private BuildingPlacementCommit() {}

    public static CompletableFuture<Boolean> place(
        @Nonnull Ref<EntityStore> ref,
        @Nonnull Store<EntityStore> store,
        @Nonnull BuildingPlacementSession session,
        @Nonnull EterniaModPlugin plugin
    ) {
        World world = store.getExternalData().getWorld();
        HubPlotManager plotManager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        HubPlotRecord plot = plotManager.getPlot(session.getPlotId());
        if (plot == null) {
            return CompletableFuture.completedFuture(false);
        }
        BuildingDefinition def = plugin.getBuildingCatalog().get(session.getBuildingId());
        if (def == null) {
            return CompletableFuture.completedFuture(false);
        }
        Player player = store.getComponent(ref, Player.getComponentType());
        CombinedItemContainer inv =
            player != null ? InventoryComponent.getCombined(store, ref, InventoryComponent.EVERYTHING) : null;
        PlayerRef actor = store.getComponent(ref, PlayerRef.getComponentType());
        if (inv == null || actor == null || session.getWorld() != world) {
            return CompletableFuture.completedFuture(false);
        }
        Vector3i buildingAnchor = def.resolvePrefabAnchorWorld(session.getAnchor(), session.getPrefabYaw());
        Path prefabPath = PrefabResolveUtil.resolvePrefabPath(def.getPrefabPath());
        if (prefabPath == null) {
            return CompletableFuture.completedFuture(false);
        }
        IPrefabBuffer buffer = PrefabBufferUtil.getCached(prefabPath);
        if (buffer == null) return CompletableFuture.completedFuture(false);
        var actorId = actor.getUuid();
        var snapshot = plot.snapshot();
        var owner = NativePlacementTransactions.owner(snapshot);
        var yaw = session.getPrefabYaw();
        var anchor = new Vector3i(session.getAnchor());
        var id = session.getBuildingId();
        Runnable validate = () -> {
            if (!ref.isValid() || BuildingPlacementSessions.get(actorId) != session
                || plotManager.getPlot(snapshot.getPlotId()) != plot
                || !owner.equals(NativePlacementTransactions.owner(plot))
                || !anchor.equals(session.getAnchor()) || yaw != session.getPrefabYaw()
                || BuildingPlacementValidator.geometry(world, plot, anchor, yaw, def, plugin) != null)
                throw new IllegalStateException("The placement spot changed. Choose a spot again.");
        };
        return placeOnPlot(plugin, world, plotManager, plot, snapshot, actorId, id, buildingAnchor, yaw, buffer, validate);
    }

    /** Builds a house and writes it down on the plot, beside any houses already there. {@code validate} runs on the world thread. */
    public static CompletableFuture<Boolean> placeOnPlot(EterniaModPlugin plugin, World world, HubPlotManager plotManager, HubPlotRecord plot,
            HubPlotRecord snapshot, java.util.UUID actorId, String id, Vector3i buildingAnchor,
            com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation yaw, IPrefabBuffer buffer, Runnable validate) {
        var owner = NativePlacementTransactions.owner(snapshot);
        return PropWork.submit(actorId, plot.getPlotId(), owner, () -> {
            var placed = NativePlacementTransactions.place(plugin, world, snapshot, actorId, id,
                buildingAnchor, yaw, buffer, true, owner, true, false, validate);
            try {
                PropWork.world(world, () -> {
                    if (plotManager.getPlot(snapshot.getPlotId()) != plot)
                        throw new IllegalStateException("The plot changed while saving the house.");
                    plot.putBuilding(new HubPlotBuilding(placed.instanceId(), id, buildingAnchor, yaw));
                    plotManager.updatePlot(plot);
                    return plotManager.saveAsync();
                }).join();
                plugin.getServices().housing().updateBuildingPresent(snapshot.getPlotId(), true);
                NativePlacementTransactions.complete(plugin, placed.operation());
            } catch (RuntimeException failure) {
                NativePlacementTransactions.lock(plugin, placed.operation());
                throw failure;
            }
            return true;
        });
    }
}

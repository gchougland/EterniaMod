package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.hub.EterniaPlacedInstance;
import com.hexvane.eterniamod.prefab.PrefabEntityOps;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.prefab.PropPrefabOps;
import com.hexvane.eterniamod.prop.PropDefinition;
import com.hexvane.eterniamod.prop.PropItemMetadata;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.CombinedItemContainer;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferUtil;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.nio.file.Path;
import java.util.UUID;
import javax.annotation.Nonnull;
import org.joml.Vector3i;

public final class PropPlacementCommit {
    private PropPlacementCommit() {}

    public static java.util.concurrent.CompletableFuture<Boolean> place(
        @Nonnull Ref<EntityStore> ref,
        @Nonnull Store<EntityStore> store,
        @Nonnull PropPlacementSession session,
        @Nonnull EterniaModPlugin plugin
    ) {
        World world = store.getExternalData().getWorld();
        HubPlotManager plotManager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        HubPlotRecord plot = plotManager.getPlot(session.getPlotId());
        if (plot == null) {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }
        PropDefinition def = plugin.getPropCatalog().get(session.getPropId());
        if (def == null) {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }
        Player player = store.getComponent(ref, Player.getComponentType());
        CombinedItemContainer inv =
            player != null ? InventoryComponent.getCombined(store, ref, InventoryComponent.EVERYTHING) : null;
        var actor = store.getComponent(ref, com.hypixel.hytale.server.core.universe.PlayerRef.getComponentType());
        if (inv == null || actor == null || session.getWorld() != world) {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }
        String reason = PropPlacementValidator.geometry(world,plot,session.getAnchor(),session.getPrefabYaw(),def);
        if (reason != null) {
            actor.sendMessage(PlacementText.message(reason));
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }
        Vector3i propAnchor = def.resolvePrefabAnchorWorld(session.getAnchor(), session.getPrefabYaw());
        Path prefabPath = PrefabResolveUtil.resolvePrefabPath(HexPlacement.isGenerator(def)
            ? com.hexvane.eterniamod.production.StationPlacement.prefab(def, propAnchor.y) : def.getPrefabPath());
        if (prefabPath == null) {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }
        IPrefabBuffer buffer = PrefabBufferUtil.getCached(prefabPath);
        if (buffer == null) return java.util.concurrent.CompletableFuture.completedFuture(false);
        var actorId = actor.getUuid();
        var yaw = session.getPrefabYaw();
        var anchor = new Vector3i(session.getAnchor());
        var snapshot = plot.snapshot();
        var source = session.getCustodyOwner() != null ? session.getCustodyOwner() : NativePlacementTransactions.owner(plot);
        boolean tracked = PropPlacementSessions.get(actorId) == session;
        Runnable validate = () -> {
            if (tracked && PropPlacementSessions.get(actorId) != session)
                throw new java.util.concurrent.CancellationException("Decoration put away");
            if (!ref.isValid() || plotManager.getPlot(snapshot.getPlotId()) != plot
                || !java.util.Objects.equals(plot.getOwnerUuid(),snapshot.getOwnerUuid())
                || !java.util.Objects.equals(plot.getGuildOwnerUuid(),snapshot.getGuildOwnerUuid())
                || !java.util.Objects.equals(plot.getAttachedGuildUuid(),snapshot.getAttachedGuildUuid())
                || PropPlacementValidator.geometry(world, plot, anchor, yaw, def) != null)
                throw new IllegalStateException("The placement spot changed. Choose a spot again.");
        };
        if (!session.beginPlacement()) return java.util.concurrent.CompletableFuture.completedFuture(false);
        return placeOnPlot(plugin,world,plotManager,plot,snapshot,actorId,def,propAnchor,yaw,buffer,source,session.packedInstance,validate).handleAsync((instance, failure) -> {
            if (failure != null) {
                session.allowRetry();
                Throwable cause = failure;
                while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null)
                    cause = cause.getCause();
                if (cause instanceof java.util.concurrent.CancellationException) return false;
                plugin.getLogger().atWarning().withCause(failure).log("Prop placement did not complete");
                if (ref.isValid()) actor.sendMessage(com.hypixel.hytale.server.core.Message.raw(PropWork.message(failure)));
                return false;
            }
            if (HexPlacement.isGenerator(def)) com.hexvane.eterniamod.production.ProductionRuntime.placed(plugin, world, plot, instance, def, actor);
            return true;
        }, world);
    }

    /** Native placement shared by the carrying tool, placement page and acceptance fixture. */
    public static java.util.concurrent.CompletableFuture<UUID> placeOnPlot(EterniaModPlugin plugin, World world,
            HubPlotManager plotManager, HubPlotRecord plot, HubPlotRecord snapshot, UUID actorId,
            PropDefinition def, Vector3i propAnchor, com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation yaw,
            IPrefabBuffer buffer, com.hexvane.eterniamod.domain.Owner source, UUID packedInstance, Runnable validate) {
        String id = def.getId();
        return PropWork.submit(actorId, plot.getPlotId(), source, () -> {
            var placed = NativePlacementTransactions.place(plugin,world,snapshot,actorId,id,propAnchor,yaw,buffer,
                false,source,HexPlacement.isGenerator(def),false,validate,packedInstance);
            try {
                PropWork.world(world, () -> {
                    if (plotManager.getPlot(snapshot.getPlotId()) != plot) throw new IllegalStateException("The plot changed while saving.");
                    plot.addProp(new HubPlotProp(placed.instanceId(),id,propAnchor.x,propAnchor.y,propAnchor.z,yaw));
                    plotManager.updatePlot(plot);
                    return plotManager.saveAsync();
                }).join();
                NativePlacementTransactions.complete(plugin,placed.operation());
            } catch (RuntimeException failure) {
                NativePlacementTransactions.lock(plugin,placed.operation());
                throw failure;
            }
            return placed.instanceId();
        });
    }
}

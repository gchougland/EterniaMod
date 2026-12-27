package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.EterniaModConstants;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.prefab.PrefabEntityOps;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.prefab.PropPrefabOps;
import com.hexvane.eterniamod.prop.PropDefinition;
import com.hexvane.eterniamod.prop.PropItemMetadata;
import com.hexvane.eterniamod.prop.PropBoundsUtil;
import com.hexvane.eterniamod.prop.PropLookupUtil;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.interaction.components.CarriedBlock;
import com.hypixel.hytale.server.core.inventory.container.CombinedItemContainer;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferUtil;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.nio.file.Path;
import java.util.UUID;
import javax.annotation.Nonnull;
import org.joml.Vector3i;

public final class PropPackageCommit {
    private PropPackageCommit() {}

    public static boolean packageProp(
        @Nonnull Ref<EntityStore> ref,
        @Nonnull Store<EntityStore> store,
        @Nonnull EterniaModPlugin plugin, boolean move
    ) {
        UUIDComponent uc = store.getComponent(ref, UUIDComponent.getComponentType());
        Player player = store.getComponent(ref, Player.getComponentType());
        PlayerRef playerRef = store.getComponent(ref, PlayerRef.getComponentType());
        if (uc == null || player == null || playerRef == null) {
            return false;
        }
        CombinedItemContainer inv = InventoryComponent.getCombined(store, ref, InventoryComponent.EVERYTHING);
        if (inv == null) {
            return false;
        }
        ItemStack held = InventoryComponent.getItemInHand(store, ref);
        if (ItemStack.isEmpty(held) || !EterniaModConstants.PACKAGING_WAND_ID.equals(held.getItemId())) {
            return false;
        }
        World world = store.getExternalData().getWorld();
        HubPlotManager plotManager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        HubPlotRecord plot = PropBoundsUtil.findAimedPlot(plotManager.listPlots(), ref, store, plugin, 64.0);
        if (plot == null) plot = plotManager.findPlotAtPlayerOrTarget(ref, store);
        if (plot == null) {
            playerRef.sendMessage(Message.translation("eterniamod_common.eterniamod.common.notInPlot"));
            return false;
        }
        UUID playerUuid = uc.getUuid();
        if (PropWork.pending(playerUuid)) return false;
        var live = plot;
        var snapshot = plot.snapshot();
        var match = PropBoundsUtil.findPropAlongLookRay(plot, ref, store, plugin, 64.0);
        var prop = match == null ? null : match.prop();
        PropPackHighlight.clear(world, playerUuid);
        Runnable validate = () -> {
            if (!ref.isValid() || plotManager.getPlot(snapshot.getPlotId()) != live
                || !java.util.Objects.equals(live.getOwnerUuid(),snapshot.getOwnerUuid())
                || !java.util.Objects.equals(live.getGuildOwnerUuid(),snapshot.getGuildOwnerUuid())
                || !java.util.Objects.equals(live.getAttachedGuildUuid(),snapshot.getAttachedGuildUuid())
                || !live.getProps().contains(prop))
                throw new IllegalStateException("The decoration changed. Try packing it again.");
            var wand = InventoryComponent.getItemInHand(store,ref);
            if (ItemStack.isEmpty(wand) || !EterniaModConstants.PACKAGING_WAND_ID.equals(wand.getItemId()))
                throw new IllegalStateException("Hold your packaging wand to pack a decoration.");
            if (move && store.getComponent(ref, CarriedBlock.getComponentType()) != null)
                throw new IllegalStateException("Put down what you are carrying before moving a decoration.");
        };
        packOnPlot(plugin,world,plotManager,live,snapshot,playerUuid,prop,validate,custody -> {
            vanish(store,plugin,prop);
            if (!move || !ref.isValid() || !ref.equals(playerRef.getReference())) return false;
            var heldNow = InventoryComponent.getItemInHand(store,ref);
            if (ItemStack.isEmpty(heldNow) || !EterniaModConstants.PACKAGING_WAND_ID.equals(heldNow.getItemId())) return false;
            var session = new PropPlacementSession(world, live.getPlotId(), new Vector3i(prop.getAnchorX(),prop.getAnchorY(),prop.getAnchorZ()),
                prop.resolveRotationYaw().getDegrees() / 90, prop.getPropId(), custody, prop.getInstanceId());
            return PropCarry.start(ref,store,playerRef,session);
        }).whenCompleteAsync((message,failure) -> {
            if (failure != null) plugin.getLogger().atWarning().withCause(failure).log("Prop pickup did not complete");
            if (ref.isValid()) playerRef.sendMessage(failure == null ? message : Message.raw(PropWork.message(failure)));
        },world);
        return true;
    }

    /** Native pickup shared by the wand and the acceptance fixture. */
    public static java.util.concurrent.CompletableFuture<Message> packOnPlot(EterniaModPlugin plugin, World world,
            HubPlotManager plotManager, HubPlotRecord live, HubPlotRecord snapshot, UUID playerUuid,
            com.hexvane.eterniamod.hub.HubPlotProp prop, Runnable validate, java.util.function.Predicate<com.hexvane.eterniamod.domain.Owner> startMoving) {
        return PropWork.submit(playerUuid, snapshot.getPlotId(), () ->
            packNow(plugin, world, plotManager, live, snapshot, playerUuid, prop, validate, startMoving));
    }

    /** The pickup itself, for a storage worker that already holds the plot ({@link PropWork#submit}). */
    public static Message packNow(EterniaModPlugin plugin, World world,
            HubPlotManager plotManager, HubPlotRecord live, HubPlotRecord snapshot, UUID playerUuid,
            com.hexvane.eterniamod.hub.HubPlotProp prop, Runnable validate,
            java.util.function.Predicate<com.hexvane.eterniamod.domain.Owner> startMoving) throws Exception {
        if (com.hexvane.eterniamod.housing.HousingAccess.locked(plugin,snapshot)) {
            NativePlacementTransactions.healPickups(plugin,world,snapshot);
            if (com.hexvane.eterniamod.housing.HousingAccess.locked(plugin,snapshot)) {
                if (com.hexvane.eterniamod.housing.relocation.FailedPropRecovery.recover(plugin,world,snapshot,playerUuid)>0)
                    return Message.raw("Your interrupted decoration was returned to your build inventory.");
                throw new IllegalStateException("Open Home in your Journal and press Fix my plot.");
            }
        }
        if (prop == null) return Message.translation("eterniamod_common.eterniamod.common.noPropHere");
        UUID id = prop.getInstanceId();
        if (com.hexvane.eterniamod.production.ProductionRuntime.professionOf(prop.getPropId()) != null) {
            var alreadyPacked = plugin.getServices().provenance().find(id)
                .filter(item -> item.state().equals("PACKED") && item.propertyId().equals(snapshot.getPlotId())
                    && item.contentId().equals("eternia:prop/" + prop.getPropId()));
            if (alreadyPacked.isPresent()) {
                // An older failed tier upgrade could leave only the plot entry after a completed pickup.
                com.hexvane.eterniamod.housing.HousingCustody.require(plugin,snapshot,playerUuid,alreadyPacked.get().owner(),
                    com.hexvane.eterniamod.housing.HousingCustody.PACK);
                PropWork.world(world, () -> {
                    validate.run();
                    if (plotManager.getPlot(snapshot.getPlotId()) != live || !live.getProps().contains(prop))
                        throw new IllegalStateException("The station has moved.");
                    plotManager.removeProp(live,id);
                    return plotManager.saveAsync();
                }).join();
                return Message.raw("Your station is already packed. You can place it again from your Collection.");
            }
        }
        var operation = NativePlacementTransactions.pickup(plugin,world,snapshot,playerUuid,id,validate);
        try {
            PropWork.world(world, () -> {
                if (plotManager.getPlot(snapshot.getPlotId()) != live) throw new IllegalStateException("The plot changed while saving.");
                plotManager.removeProp(live,id);
                return plotManager.saveAsync();
            }).join();
            NativePlacementTransactions.complete(plugin,operation);
        } catch (RuntimeException failure) {
            NativePlacementTransactions.lock(plugin,operation);
            throw failure;
        }
        var custody = plugin.getServices().provenance().find(id).orElseThrow().owner();
        boolean moving = PropWork.world(world, () -> {
            return startMoving.test(custody);
        });
        if (moving) return Message.raw("Choose a spot for your decoration.");
        return custody.kind()==com.hexvane.eterniamod.domain.Owner.Kind.GUILD
            ? Message.raw("Decoration returned to the guild build inventory.")
            : Message.translation("eterniamod_common.eterniamod.common.propPackaged");
    }

    /** A swirl of sparkles where the packed decoration stood. */
    private static void vanish(Store<EntityStore> store, EterniaModPlugin plugin, com.hexvane.eterniamod.hub.HubPlotProp prop) {
        PropDefinition def = plugin.getPropCatalog().get(prop.getPropId());
        var buffer = def == null ? null : com.hexvane.eterniamod.prefab.PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
        double x = prop.getAnchorX() + 0.5, y = prop.getAnchorY(), z = prop.getAnchorZ() + 0.5;
        if (buffer != null) {
            var fp = PlotFootprintUtil.computePropFootprint(new org.joml.Vector3i(prop.getAnchorX(), prop.getAnchorY(), prop.getAnchorZ()), prop.resolveRotationYaw(), buffer);
            x = (fp.getMinX() + fp.getMaxX() + 1) * 0.5; y = fp.getMinY(); z = (fp.getMinZ() + fp.getMaxZ() + 1) * 0.5;
        }
        PropPackHighlight.vanish(store, x, y, z);
    }
}

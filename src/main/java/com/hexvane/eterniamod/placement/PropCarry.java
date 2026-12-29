package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.housing.HousingCustody;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.prop.PropDefinition;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.Page;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.interaction.components.CarriedBlock;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.util.TargetUtil;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3i;

/**
 * Carry mode for placing a decoration: the player holds a moving box in both hands (the game's own block carrying,
 * which locks the hotbar), a hologram of the prop follows the crosshair, and three keys place, rotate or put it away.
 * The box is never an inventory item: it exists only as the carried block while a placement session is open.
 */
public final class PropCarry {
    /** Block type (and item) id of the carried moving box. */
    public static final String BOX = "Eternia_Prop_Carry";
    static final String HUD = "eternia:prop-carry";
    /** How far the hologram follows the crosshair. */
    private static final double REACH = 24.0;
    private static final long FOLLOW_MILLIS = 80;

    /** Per player preview state; touched on the world thread only, read by the tick for throttling. */
    static final class View {
        @Nullable ShopHologram shop;
        volatile boolean pending;
        volatile long last;
        boolean shown;
        @Nullable Vector3i shownOrigin;
        int shownSteps = -1;
        @Nullable String shownProp;
        @Nullable String status = "";
    }

    private static final Map<UUID, View> VIEWS = new ConcurrentHashMap<>();

    private PropCarry() {}

    public static boolean carrying(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        CarriedBlock carried = store.getComponent(ref, CarriedBlock.getComponentType());
        return carried != null && BOX.equals(carried.getBlockTypeKey());
    }

    /** A store sample has a carry view but never enters either placement session registry. */
    public static boolean preview(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, String path, String name) {
        UUID actor = player.getUuid();
        if (store.getComponent(ref, CarriedBlock.getComponentType()) != null || PropWork.pending(actor)
            || PropPlacementSessions.get(actor) != null || BuildingPlacementSessions.get(actor) != null) return false;
        var sample = new ShopHologram(path);
        if (!sample.load()) return false;
        var view = new View();
        view.shop = sample;
        VIEWS.put(actor, view);
        store.addComponent(ref, CarriedBlock.getComponentType(), new CarriedBlock(BOX, null, null));
        store.getComponent(ref, Player.getComponentType()).getPageManager().setPage(ref, store, Page.None);
        PropCarryHud.showSample(ref, store, player, name);
        follow(ref, store, player);
        return true;
    }

    private static final class ShopHologram {
        final String path;
        int rotation;
        Vector3i origin;
        BuildingPlacementClientPrefabPreview.Payload payload;

        ShopHologram(String path) { this.path = path; }

        boolean load() {
            payload = BuildingPlacementClientPrefabPreview.loadPayload(path, rotation);
            origin = null;
            return payload != null;
        }

        void follow(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
            Aim aim = aim(ref, store);
            if (aim == null) {
                if (origin != null) BuildingPlacementClientPrefabPreview.hide(player);
                origin = null;
            } else if (!aim.floor().equals(origin)) {
                BuildingPlacementClientPrefabPreview.writeShow(player,
                    BuildingPlacementClientPrefabPreview.previewPacket(aim.floor(), origin == null ? payload : null));
                origin = new Vector3i(aim.floor());
            }
        }
    }

    static boolean shopPreview(UUID actor) {
        var view = VIEWS.get(actor);
        return view != null && view.shop != null;
    }

    /** Starts carrying the session's prop. Call on the world thread, outside a system tick. */
    public static boolean start(
        @Nonnull Ref<EntityStore> ref,
        @Nonnull Store<EntityStore> store,
        @Nonnull PlayerRef player,
        @Nonnull PropPlacementSession session
    ) {
        CarriedBlock carried = store.getComponent(ref, CarriedBlock.getComponentType());
        if (shopPreview(player.getUuid())) return false;
        if (carried != null && !BOX.equals(carried.getBlockTypeKey())) {
            player.sendMessage(Message.translation("eterniamod_common.eterniamod.common.carryHandsFull"));
            return false;
        }
        if (!standingOn(ref, store, plot(session))) {
            player.sendMessage(Message.raw("Stand on the plot to carry a decoration."));
            return false;
        }
        PropPlacementSession old = PropPlacementSessions.get(player.getUuid());
        if (old != null) {
            BuildingPlacementClientPrefabPreview.clearSessionCache(old);
        }
        BuildingPlacementOpenHelper.cancelActive(player, player.getUuid());
        BuildingPlacementClientPrefabPreview.hide(player);
        PropPlacementSessions.put(player.getUuid(), session);
        VIEWS.put(player.getUuid(), new View());
        if (carried == null) {
            store.addComponent(ref, CarriedBlock.getComponentType(), new CarriedBlock(BOX, null, null));
        }
        Player p = store.getComponent(ref, Player.getComponentType());
        if (p != null && p.getPageManager().getCustomPage() != null) {
            p.getPageManager().setPage(ref, store, Page.None);
        }
        follow(ref, store, player);
        return true;
    }

    /** Called by the tick: queue one follow step on the world thread at most every {@link #FOLLOW_MILLIS}. */
    static void requestFollow(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PlayerRef player) {
        View view = VIEWS.computeIfAbsent(player.getUuid(), id -> new View());
        long now = System.currentTimeMillis();
        if (view.pending || now - view.last < FOLLOW_MILLIS) return;
        view.pending = true;
        view.last = now;
        store.getExternalData().getWorld().execute(() -> {
            view.pending = false;
            if (ref.isValid() && VIEWS.get(player.getUuid()) == view) follow(ref, store, player);
        });
    }

    private static boolean standingOn(Ref<EntityStore> ref, Store<EntityStore> store, HubPlotRecord plot) {
        var transform = store.getComponent(ref, TransformComponent.getComponentType());
        return plot != null && transform != null && plot.containsColumn((int)Math.floor(transform.getPosition().x), (int)Math.floor(transform.getPosition().z));
    }

    /** Moves the hologram under the crosshair and refreshes the outline and hints. */
    static void follow(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PlayerRef player) {
        var view = VIEWS.get(player.getUuid());
        if (view != null && view.shop != null) {
            if (carrying(ref, store)) view.shop.follow(ref, store, player);
            else stop(ref, store, player);
            return;
        }
        if (PropWork.pending(player.getUuid())) return;
        PropPlacementSession session = PropPlacementSessions.get(player.getUuid());
        if (session == null || session.getWorld() != store.getExternalData().getWorld()) {
            end(ref, store, player);
            return;
        }
        if (!carrying(ref, store)) {
            end(ref, store, player);
            return;
        }
        EterniaModPlugin plugin = EterniaModPlugin.get();
        var manager = plugin == null ? null : EterniaWorldRegistries.getOrCreateHubPlotManager(session.getWorld(),plugin);
        if (manager == null || !standingOn(ref,store,manager.getPlot(session.carryPlotId()))) {
            end(ref,store,player);
            player.sendMessage(Message.raw("You left the plot. Your decoration was put away."));
            return;
        }
        PropDefinition def = plugin.getPropCatalog().get(session.getPropId());
        IPrefabBuffer buffer = def == null ? null : PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
        if (def == null || buffer == null) {
            player.sendMessage(Message.translation("eterniamod_common.eterniamod.common.unknownProp"));
            stop(ref, store, player);
            return;
        }
        Aim aim = aim(ref, store);
        if (aim != null) {
            Vector3i sign = new Vector3i(aim.floor.x, aim.floor.y + com.hexvane.eterniamod.EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR, aim.floor.z);
            var anchor = clearOfWall(centred(sign, session, def, buffer), aim, session, def, buffer);
            if ("addition".equals(def.getCategory())) {
                var plot = plot(session);
                var origin = def.resolvePrefabAnchorWorld(anchor,session.getPrefabYaw());
                Vector3i nearest = null;
                if (plot != null) for (var house : plot.getBuildings()) {
                    var style = plugin.getBuildingCatalog().get(house.getBuildingId());
                    var snap = style == null ? null : style.nearbySocket(def.getId(),house.anchor(),house.resolveRotationYaw(),origin);
                    if (snap != null && (nearest == null || snap.distanceSquared(origin) < nearest.distanceSquared(origin))) nearest = snap;
                }
                if (nearest != null) anchor.add(new Vector3i(nearest).sub(origin));
            }
            session.setAnchor(anchor);
            if (HexPlacement.isGenerator(def)) {
                var origin = def.resolvePrefabAnchorWorld(anchor, session.getPrefabYaw());
                var bounds = PlotFootprintUtil.computePropFootprint(origin, session.getPrefabYaw(), buffer);
                var rect = HexPlacement.rect(bounds);
                session.targetStationPlot(manager.getPlot(session.getPlotId()), manager.findPlotContainingHorizontal(rect.centerX(), rect.centerZ()));
            }
        }
        refresh(ref, store, player, session, def, buffer);
    }

    /**
     * Where the player is aiming: the solid block the view ray hits, the empty cell in front of the face it hits,
     * and the floor cell under that (the empty cell resting on solid ground, at most a few blocks down).
     */
    record Aim(Vector3i hit, Vector3i free, Vector3i floor) {}

    @Nullable
    static Aim aim(Ref<EntityStore> ref, Store<EntityStore> store) {
        var look = TargetUtil.getLook(ref, store);
        if (look == null) return null;
        Vector3i hit = placementSurface(store.getExternalData().getWorld(), look.getPosition(), look.getDirection());
        if (hit == null) return null;
        Vector3i normal = face(look.getPosition(), look.getDirection(), hit);
        Vector3i free = new Vector3i(hit.x + normal.x, hit.y + normal.y, hit.z + normal.z);
        // Wherever you aim, the decoration goes there: on the floor, against a wall at that height, or hanging from a
        // ceiling (see clearOfWall, which lifts it so its top touches the ceiling).
        return new Aim(hit, free, new Vector3i(free));
    }

    @Nullable
    public static Vector3i placementSurface(World world, Vector3d origin, Vector3d direction) {
        return TargetUtil.getTargetBlock(world.getChunkStore(), (blockId, fluidId) -> {
            if (blockId == 0) return false;
            BlockType block = BlockType.getAssetMap().getAsset(blockId);
            return block == null || !TerraformBlocks.isKeptGrass(block.getId());
        }, origin.x, origin.y, origin.z, direction.x, direction.y, direction.z, REACH);
    }

    /** The face of block {@code hit} the view ray enters through, as an outward unit vector (top when unsure). */
    static Vector3i face(org.joml.Vector3d from, org.joml.Vector3d dir, Vector3i hit) {
        double best = Double.NEGATIVE_INFINITY;
        Vector3i normal = new Vector3i(0, 1, 0);
        double[] o = {from.x, from.y, from.z}, d = {dir.x, dir.y, dir.z};
        int[] lo = {hit.x, hit.y, hit.z};
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(d[axis]) < 1e-9) continue;
            double t1 = (lo[axis] - o[axis]) / d[axis], t2 = (lo[axis] + 1 - o[axis]) / d[axis];
            double enter = Math.min(t1, t2);
            if (enter > best) {
                best = enter;
                int sign = d[axis] > 0 ? -1 : 1;
                normal = new Vector3i(axis == 0 ? sign : 0, axis == 1 ? sign : 0, axis == 2 ? sign : 0);
            }
        }
        return normal;
    }

    private static boolean solid(com.hypixel.hytale.server.core.universe.world.World world, int x, int y, int z) {
        var type = com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world, x, y, z);
        return type != null && type.getMaterial() == com.hypixel.hytale.protocol.BlockMaterial.Solid;
    }

    /** Against a wall: slides the prop out so it sits in front of it. Under a ceiling: lifts it so it hangs from it. */
    private static Vector3i clearOfWall(Vector3i anchor, Aim aim, PropPlacementSession session, PropDefinition def, IPrefabBuffer buffer) {
        int nx = Integer.signum(aim.free.x - aim.hit.x), nz = Integer.signum(aim.free.z - aim.hit.z), ny = Integer.signum(aim.free.y - aim.hit.y);
        var fp = PlotFootprintUtil.computePropFootprint(def.resolvePrefabAnchorWorld(anchor, session.getPrefabYaw()), session.getPrefabYaw(), buffer);
        // Under a ceiling: hang the decoration so its top block sits just below the ceiling (a chandelier, a lantern).
        if (ny < 0) return new Vector3i(anchor.x, anchor.y + (aim.free.y - fp.getMaxY()), anchor.z);
        if (nx == 0 && nz == 0) return anchor;
        int dx = nx > 0 ? Math.max(0, aim.free.x - fp.getMinX()) : nx < 0 ? Math.min(0, aim.free.x - fp.getMaxX()) : 0;
        int dz = nz > 0 ? Math.max(0, aim.free.z - fp.getMinZ()) : nz < 0 ? Math.min(0, aim.free.z - fp.getMaxZ()) : 0;
        return new Vector3i(anchor.x + dx, anchor.y, anchor.z + dz);
    }

    /** Anchor that puts the middle of the prop's footprint under the crosshair. */
    @Nonnull
    private static Vector3i centred(Vector3i sign, PropPlacementSession session, PropDefinition def, IPrefabBuffer buffer) {
        var footprint = PlotFootprintUtil.computePropFootprint(def.resolvePrefabAnchorWorld(sign, session.getPrefabYaw()), session.getPrefabYaw(), buffer);
        return centerOnAim(sign, HexPlacement.rect(footprint));
    }

    static Vector3i centerOnAim(Vector3i sign, com.hexvane.eterniamod.housing.PlotRect footprint) {
        return new Vector3i(sign.x + (sign.x - footprint.centerX()), sign.y, sign.z + (sign.z - footprint.centerZ()));
    }

    private static void refresh(
        Ref<EntityStore> ref,
        Store<EntityStore> store,
        PlayerRef player,
        PropPlacementSession session,
        PropDefinition def,
        IPrefabBuffer buffer
    ) {
        View view = VIEWS.get(player.getUuid());
        if (view == null) return;
        String error = validate(session, def, player.getUuid());
        Vector3i origin = def.resolvePrefabAnchorWorld(session.getAnchor(), session.getPrefabYaw());
        boolean moved = !view.shown || !origin.equals(view.shownOrigin) || view.shownSteps != session.getRotationSteps()
            || !session.getPropId().equals(view.shownProp);
        // Lit copies of the decoration, not the client's paste preview, which only takes sky light and goes black
        // indoors at night. Cheap when nothing changed.
        PropCarryGhost.show(session.getWorld(), player.getUuid(), def.getPrefabPath(), buffer, session.getRotationSteps(),
            session.getPrefabYaw(), origin, error == null);
        if (moved) {
            view.shown = true;
            view.shownOrigin = origin;
            view.shownSteps = session.getRotationSteps();
            view.shownProp = session.getPropId();
        }
        if (moved || !java.util.Objects.equals(error, view.status)) {
            // The size cube turns green or red with the fit, so redraw it when either the spot or the verdict changes.
            HubPlotRecord plot = plot(session);
            if (plot != null) {
                PropPlacementWireframeOverlay.send(
                    player, plot.getFootprint(), PlotFootprintUtil.computePropFootprint(origin, session.getPrefabYaw(), buffer), error == null);
            }
            view.status = error;
            PropCarryHud.show(ref, store, player, def, session, error);
        }
    }

    @Nullable
    private static HubPlotRecord plot(PropPlacementSession session) {
        EterniaModPlugin plugin = EterniaModPlugin.get();
        return plugin == null ? null : EterniaWorldRegistries.getOrCreateHubPlotManager(session.getWorld(), plugin).getPlot(session.getPlotId());
    }

    /** The reason the prop cannot go here, or null when it can. */
    @Nullable
    private static String validate(PropPlacementSession session, PropDefinition def, UUID actor) {
        EterniaModPlugin plugin = EterniaModPlugin.get();
        HubPlotRecord plot = plot(session);
        if (plugin == null || plot == null) return "notInPlot";
        if (!session.previewAllowed(plugin,plot,actor,def)) return "notYourPlot";
        return PropPlacementValidator.geometry(session.getWorld(),plot,session.getAnchor(),session.getPrefabYaw(),def);
    }

    /** Rotate key: a quarter turn, keeping the prop under the crosshair. */
    public static void rotate(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PlayerRef player) {
        var view = VIEWS.get(player.getUuid());
        if (view != null && view.shop != null) {
            view.shop.rotation = (view.shop.rotation + 1) % 4;
            if (view.shop.load()) follow(ref, store, player);
            else end(ref, store, player);
            return;
        }
        PropPlacementSession session = PropPlacementSessions.get(player.getUuid());
        if (session == null) {
            stop(ref, store, player);
            return;
        }
        session.rotateClockwise90();
        follow(ref, store, player);
    }

    /** Place key: places the prop when the spot is allowed, otherwise says why and keeps carrying. */
    public static void place(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PlayerRef player) {
        if (shopPreview(player.getUuid())) return;
        PropPlacementSession session = PropPlacementSessions.get(player.getUuid());
        EterniaModPlugin plugin = EterniaModPlugin.get();
        if (session == null || plugin == null) {
            stop(ref, store, player);
            return;
        }
        if (session.placementPending() || PropWork.pending(player.getUuid()) || !carrying(ref,store)) return;
        follow(ref,store,player);
        if (PropPlacementSessions.get(player.getUuid()) != session) return;
        PropCarryGhost.clear(session.getWorld(), player.getUuid());
        var target = plot(session);
        if (target == null) { end(ref,store,player); return; }
        var owner = session.getCustodyOwner() == null ? HousingAccess.owner(target) : session.getCustodyOwner();
        PropPlacementCommit.place(ref,store,session,plugin).thenAcceptAsync(placed -> {
            if (!ref.isValid() || PropPlacementSessions.get(player.getUuid()) != session) return;
            player.sendMessage(Message.translation(placed ? "eterniamod_common.eterniamod.common.propPlaced" : "eterniamod_common.eterniamod.common.propPlaceFailed"));
            if (!placed) return;
            if (session.packedInstance != null) {
                // Moving a particular object with the wand finishes when that object is set down.
                end(ref,store,player);
                return;
            }
            if (PropWork.hasAnother(plugin.getServices(), owner, session.getPropId())) {
                session.allowRetry();
                follow(ref,store,player);
            } else {
                end(ref,store,player);
            }
        },session.getWorld());
    }

    /** Put away key: ends carry mode without placing anything. */
    public static void putAway(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PlayerRef player) {
        end(ref, store, player);
        player.sendMessage(Message.translation("eterniamod_common.eterniamod.common.carryPutAway"));
    }

    /** Ends carry mode: removes the box, the hologram, the outline and the hints. World thread, outside a tick. */
    public static void end(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull PlayerRef player) {
        if (ref.isValid() && carrying(ref, store)) {
            store.removeComponent(ref, CarriedBlock.getComponentType());
        }
        stop(ref, store, player);
    }

    /** Clears the session and everything drawn for it, leaving any carried block alone. */
    static void stop(@Nullable Ref<EntityStore> ref, @Nullable Store<EntityStore> store, @Nonnull PlayerRef player) {
        View view = VIEWS.remove(player.getUuid());
        if (view != null && view.shop != null) {
            BuildingPlacementClientPrefabPreview.hide(player);
            if (ref != null && store != null && ref.isValid()) PropCarryHud.hide(ref, store, player);
            return;
        }
        if (store != null) PropCarryGhost.clear(store.getExternalData().getWorld(), player.getUuid());
        PropPlacementOpenHelper.cancelActive(player, player.getUuid());
        if (ref != null && store != null && ref.isValid()) PropCarryHud.hide(ref, store, player);
    }

    /** Session cleanup when the player leaves or dies; the carried box itself is handled by the game. */
    static void forget(@Nonnull com.hypixel.hytale.server.core.universe.world.World world, @Nonnull UUID player) {
        VIEWS.remove(player);
        world.execute(() -> PropCarryGhost.clear(world, player));
    }
}

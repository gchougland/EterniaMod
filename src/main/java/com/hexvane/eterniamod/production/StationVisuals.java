package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.placement.PropPackHighlight;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.housing.relocation.NativeDecorativeEntities;
import java.util.concurrent.CompletableFuture;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.math.util.FastRandom;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.SoundCategory;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.asset.type.soundevent.config.SoundEvent;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.BlockEntity;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.entity.component.EntityScaleComponent;
import com.hypixel.hytale.server.core.modules.entity.component.HeadRotation;
import com.hypixel.hytale.server.core.modules.entity.component.Intangible;
import com.hypixel.hytale.server.core.modules.entity.component.PropComponent;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.item.ItemComponent;
import com.hypixel.hytale.server.core.modules.entity.item.PreventItemMerging;
import com.hypixel.hytale.server.core.modules.entity.tracker.NetworkId;
import com.hypixel.hytale.server.core.modules.entity.teleport.Teleport;
import com.hypixel.hytale.server.core.prefab.PrefabRotation;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferCall;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.ParticleUtil;
import com.hypixel.hytale.server.core.universe.world.SoundUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.joml.Vector3d;
import org.joml.Vector3i;

/**
 * What a station looks like while it works: a bucket riding the shaft once per load, a cart rolling the rail, a heap
 * of goods on the stockpile that grows as it fills, sparkles for a golden moment. All of it is temporary copies that
 * are never saved and that placement snapshots skip, shown only while a player is near. World thread only, except
 * {@link #playersNear}.
 */
final class StationVisuals {
    static final double VIEW = 48;
    /** A sparkle that ends by itself. Never use the vanilla Dust_Sparkles systems for a moment: they run for ever. */
    static final String SPARKLE = "Eternia_Station_Sparkle";
    static final String STOCKPILE = "Eternia_Station_Stockpile", VEIN = "Eternia_Station_Vein", BOARD = "Eternia_Station_Board";
    /** The Crop Plot's spot for work by hand, a water trough. Found like the Miner's ore face. */
    static final String TROUGH = "Eternia_Station_Trough";
    private final ProductionRuntime runtime;
    private final Map<World, Map<Station, Shown>> visible = new ConcurrentHashMap<>();
    private final Map<String, Marks> marks = new ConcurrentHashMap<>();
    private final Map<World, Integer> refreshes = new ConcurrentHashMap<>();

    /** Where the used blocks and the rail sit in a station's prefab once it is turned, in blocks from the anchor. */
    record Marks(Vector3i stockpile, Vector3i vein, Vector3i board, Vector3d railFrom, Vector3d railTo) {}

    private static final class Shown {
        Ref<EntityStore> bucket, cart, marker;
        Ref<EntityStore> trunk, branches, crown;
        double treeAngle = Double.NaN;
        final List<Ref<EntityStore>> heap = new ArrayList<>();
        /** The rope from the headframe down to the bucket, one piece per block, lowest first. */
        final List<Ref<EntityStore>> rope = new ArrayList<>();
        int heapCount = -1, heapTier;
        double clock, sparkle;
        // What the slow refresh last saw, for the fast one to glide between: how far into the load the station was,
        // how long a load takes, and when that was read.
        double cycle = 1, cycleAt;
        long syncNanos, movedNanos, lastPourNanos;
        boolean working, full, ready;
        int tier = 1;
    }

    /** Most rope pieces a shaft needs, and how often the moving parts are moved. */
    private static final int ROPE_PIECES = 9;
    static final long MOTION_MILLIS = 33;

    StationVisuals(ProductionRuntime runtime) { this.runtime = runtime; }

    // ---- where things are ----

    void place(Station s, HubPlotProp prop) {
        s.x = prop.getAnchorX(); s.y = prop.getAnchorY(); s.z = prop.getAnchorZ();
        s.yaw = prop.resolveRotationYaw();
        s.located = true;
        runtime.indexLocation(s);
    }

    void locate(World world, Station s) {
        HubPlotProp prop = prop(world, s);
        if (prop != null) place(s, prop);
    }

    private HubPlotProp prop(World world, Station s) {
        HubPlotRecord plot = s.row.plot == null ? null : EterniaWorldRegistries.getOrCreateHubPlotManager(world, runtime.plugin).getPlot(s.row.plot);
        if (plot == null) return null;
        for (HubPlotProp prop : plot.getProps()) if (s.row.id.equals(prop.getInstanceId())) return prop;
        return null;
    }

    Marks marks(Station s) {
        int tier = Math.max(1, s.row.tierShown);
        boolean shallow = StationPlacement.shallow(runtime.profession(s), s.y);
        return marks.computeIfAbsent(s.row.progress.profession + ":" + tier + ":" + shallow + ":" + s.yaw.name(), key -> {
            IPrefabBuffer buffer = PrefabResolveUtil.resolvePrefabBuffer(runtime.profession(s).prefabFile(tier, shallow));
            Vector3i[] found = new Vector3i[3];
            int[] rail = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, 0};
            if (buffer != null) buffer.forEach(IPrefabBuffer.iterateAllColumns(), (x, y, z, blockId, holder, support, rotation, filler, t, fluidId, fluidLevel) -> {
                if (blockId == 0 || filler != 0) return;
                BlockType type = BlockType.getAssetMap().getAsset(blockId);
                if (type == null) return;
                switch (type.getId()) {
                    case STOCKPILE -> found[0] = new Vector3i(x, y, z);
                    case VEIN, TROUGH, "Eternia_Station_BaitTray", "Eternia_Station_ChoppingBlock" -> found[1] = new Vector3i(x, y, z);
                    case BOARD -> found[2] = new Vector3i(x, y, z);
                    case "Rail" -> { rail[0] = Math.min(rail[0], x); rail[1] = Math.min(rail[1], z); rail[2] = Math.max(rail[2], x); rail[3] = Math.max(rail[3], z); rail[4] = y; }
                    default -> {}
                }
            }, null, null, new PrefabBufferCall(new FastRandom(), PrefabRotation.fromRotation(s.yaw)));
            Vector3d from = rail[0] == Integer.MAX_VALUE ? null : new Vector3d(rail[0] + 0.5, rail[4] + 0.5, rail[1] + 0.5);
            Vector3d to = rail[0] == Integer.MAX_VALUE ? null : new Vector3d(rail[2] + 0.5, rail[4] + 0.5, rail[3] + 0.5);
            return new Marks(found[0] == null ? new Vector3i(0, 0, 0) : found[0], found[1], found[2], from, to);
        });
    }

    /** The middle of the stockpile's top, where goods pile up and burst from. */
    Vector3d heapAt(Station s) {
        Vector3i m = marks(s).stockpile();
        return new Vector3d(s.x + m.x + 0.5, s.y + m.y + 1.0, s.z + m.z + 0.5);
    }

    Vector3d pitAt(Station s) { return new Vector3d(s.x + 0.5, s.y + 0.2, s.z + 0.5); }

    /** Any thread: is a player close enough to see this station? Kept from the last refresh. */
    boolean playersNear(Station s) {
        var world = com.hypixel.hytale.server.core.universe.Universe.get().getWorld(s.row.world);
        return world != null && visible.getOrDefault(world,Map.of()).containsKey(s);
    }

    boolean hasVisible(World world) {
        return !visible.getOrDefault(world,Map.of()).isEmpty();
    }

    // ---- the refresh, a few times a second per housing world ----

    void refresh(World world, double seconds) {
        int count = refreshes.merge(world, 1, Integer::sum);
        if (count % 40 == 1) runtime.reconcile(world);
        var players = List.copyOf(world.getPlayerRefs());
        Store<EntityStore> store = world.getEntityStore().getStore();
        var nearby = new ArrayList<Station>();
        for (Station s : runtime.stationsInWorld(world.getName())) {
            if (!s.row.placed || !s.located || !world.getName().equals(s.row.world) || s.busy) continue;
            boolean near = false;
            for (PlayerRef player : players) {
                var p = player.getTransform().getPosition();
                if (p.distanceSquared(s.x + 0.5, s.y, s.z + 0.5) >= VIEW * VIEW) continue;
                near = true;
                if (insideShaft(p.x - s.x, p.y - s.y, p.z - s.z)) {
                    Profession profession = runtime.profession(s);
                    if (profession.id().equals("miner") && !StationPlacement.shallow(profession, s.y))
                        returnToRim(world, store, player, s);
                }
            }
            if (near) nearby.add(s); else s.pulse = false;
        }
        refreshVisible(world,seconds,nearby);
        ProductionHud.refresh(runtime,world);
    }

    void refreshVisible(World world, double seconds, List<Station> nearby) {
        var store = world.getEntityStore().getStore();
        var previous = visible.getOrDefault(world,Map.of());
        var next = new java.util.HashMap<Station,Shown>();
        for (Station s : nearby) {
            var v = previous.get(s);
            if (v == null) v = new Shown();
            next.put(s,v);
            try { animate(world, store, s, v, seconds); }
            catch (RuntimeException failure) { runtime.plugin.getLogger().atWarning().withCause(failure).log("Station visuals failed for %s", s.row.id); }
        }
        if (next.isEmpty()) visible.remove(world);
        else visible.put(world,Map.copyOf(next));
        previous.forEach((station,visual) -> {
            if (!next.containsKey(station)) remove(store,visual);
        });
    }

    // All deep mine tiers have the same open three by three shaft and a floor five blocks below the rim.
    static boolean insideShaft(double x, double y, double z) {
        return x >= -1 && x < 2 && z >= -1 && z < 2 && y >= -5.01 && y < -0.75;
    }

    private static void returnToRim(World world, Store<EntityStore> store, PlayerRef player, Station station) {
        var ref = player.getReference();
        if (ref == null || !ref.isValid() || ref.getStore() != store || store.getComponent(ref, Teleport.getComponentType()) != null) return;
        for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) {
            if (Math.max(Math.abs(dx), Math.abs(dz)) != 2) continue;
            int x = station.x + dx, y = station.y, z = station.z + dz;
            var floor = ChunkSectionBlockUtil.blockType(world, x, y - 1, z);
            if (floor == null || !floor.isCubeDrawType() || floor.getMaterial() != BlockMaterial.Solid) continue;
            if (ChunkSectionBlockUtil.blockSectionAt(world, x, y + 2, z) == null
                || ChunkSectionBlockUtil.blockId(world, x, y, z) != BlockType.EMPTY_ID
                || ChunkSectionBlockUtil.blockId(world, x, y + 1, z) != BlockType.EMPTY_ID
                || ChunkSectionBlockUtil.blockId(world, x, y + 2, z) != BlockType.EMPTY_ID) continue;
            var look = store.getComponent(ref, HeadRotation.getComponentType());
            store.putComponent(ref, Teleport.getComponentType(), Teleport.createForPlayer(new Vector3d(x + 0.5, y, z + 0.5),
                look == null ? new Rotation3f() : new Rotation3f(look.getRotation())));
            return;
        }
    }

    private void animate(World world, Store<EntityStore> store, Station s, Shown v, double seconds) {
        Profession p = runtime.profession(s);
        var layout = p.layout();
        double cycle, phase, fill;
        int tier;
        boolean full;
        synchronized (s) {
            var mods = runtime.mods(s);
            cycle = ProductionMath.cycleSeconds(p, mods);
            phase = Math.clamp(s.row.progress.cycleSeconds / cycle, 0, 1);
            double cap = ProductionMath.cap(runtime.rules, p, s.row.progress, mods);
            fill = cap <= 0 ? 0 : Math.clamp(s.row.progress.stockpile / cap, 0, 1);
            full = s.row.progress.full;
            tier = ProductionMath.tier(runtime.rules, s.row.progress.level);
        }
        boolean working = s.running;
        // The bucket, its rope, the cart and the hovering good are moved by motion(), many times a second, so they
        // glide. This slower pass only tells it where the station is in its load.
        v.cycle = Math.max(0.1, cycle);
        v.cycleAt = phase * v.cycle;
        v.syncNanos = System.nanoTime();
        v.working = working;
        v.full = full;
        v.tier = tier;
        v.ready = true;

        // The heap on the stockpile: more goods the fuller it is, always the newest good of the tier.
        int want = full ? 5 : (int) Math.floor(fill * 4.999);
        if (want != v.heapCount || tier != v.heapTier) {
            for (Ref<EntityStore> ref : v.heap) if (ref != null && ref.isValid()) store.removeEntity(ref, RemoveReason.REMOVE);
            v.heap.clear();
            Vector3d base = heapAt(s);
            String item = p.good(tier).item();
            for (int i = 0; i < want; i++) {
                double angle = i * 2.4, r = i == 0 ? 0 : 0.22;
                v.heap.add(item(store, item, new Vector3d(base).add(Math.cos(angle) * r, 0.05 + 0.12 * (i / 2), Math.sin(angle) * r), 1.6f, (float) angle));
            }
            v.heapCount = want;
            v.heapTier = tier;
        }

        if (!full && v.marker != null) {
            if (v.marker.isValid()) store.removeEntity(v.marker, RemoveReason.REMOVE);
            v.marker = null;
        }
        motion(store, s, v, v.syncNanos);

        if (s.pulse) {
            // A load came up: a sound, no dust. Dust is kept for when the player works it by hand.
            s.pulse = false;
            sound(store, layout.workSound() != null ? layout.workSound() : "SFX_Pickaxe_T2_Impact_Nice", pitAt(s));
        }
        if (s.veinFlash) {
            // The quirk fired: a vein struck, or Harvest Day, which also sparkles over the stockpile it fills.
            s.veinFlash = false;
            // Harvest Day sparkles above head height: the farm keeps a scarecrow where its paths cross.
            ParticleUtil.spawnParticleEffect(StationVisuals.SPARKLE, pitAt(s).add(0, p.harvest() ? 3 : 1, 0), store);
            if (p.harvest()) ParticleUtil.spawnParticleEffect(StationVisuals.SPARKLE, heapAt(s).add(0, 0.6, 0), store);
            sound(store, layout.quirkSound() != null ? layout.quirkSound() : "SFX_Discovery_Z1_Short", pitAt(s));
        }
        if (s.golden > 0) {
            v.sparkle -= seconds;
            if (v.sparkle <= 0) {
                v.sparkle = s.golden < 10 ? 1.0 : 2.0;
                ParticleUtil.spawnParticleEffect(StationVisuals.SPARKLE, heapAt(s).add(0, 0.6, 0), store);
            }
        }
    }

    // ---- the moving parts, many times a second ----

    /** Moves every station's bucket, rope, cart and hovering good a little, so they glide instead of jumping. */
    void motion(World world) {
        motion(world, System.nanoTime());
    }

    void motion(World world, long now) {
        Store<EntityStore> store = world.getEntityStore().getStore();
        for (var entry : visible.getOrDefault(world,Map.of()).entrySet()) {
            Station s = entry.getKey();
            Shown v = entry.getValue();
            if (!v.ready || s.busy || !s.row.placed || !s.located || !world.getName().equals(s.row.world)) continue;
            try { motion(store, s, v, now); }
            catch (RuntimeException failure) { runtime.plugin.getLogger().atWarning().withCause(failure).log("Station motion failed for %s", s.row.id); }
        }
    }

    private void motion(Store<EntityStore> store, Station s, Shown v, long now) {
        Profession p = runtime.profession(s);
        var layout = p.layout();
        double step = v.movedNanos == 0 ? 0 : Math.min(0.5, (now - v.movedNanos) / 1e9);
        v.movedNanos = now;
        if (v.working) v.clock += step;
        if (p.timber()) {
            fellTree(store, s, v, layout, now);
            cart(store, s, v, layout, now);
            return;
        }
        if (p.harvest()) {
            if (!v.working) v.clock = 0;
            waterCrops(store, s, v, layout, now);
            cart(store, s, v, layout, now);
            return;
        }
        // Where the load is now: what the slow pass read, plus the time since.
        double into = v.working ? v.cycleAt + (now - v.syncNanos) / 1e9 : v.cycleAt;
        double phase = Math.clamp(into / v.cycle, 0, 1);

        // The bucket goes down the shaft for the first half of a load and comes back up full for the second, easing
        // in and out at both ends.
        double travel = v.working ? (phase < 0.5 ? 1 - phase * 2 : (phase - 0.5) * 2) : v.full ? 1 : 0.85;
        travel = travel * travel * (3 - 2 * travel);
        boolean shallow = StationPlacement.shallow(p, s.y);
        double low = shallow && !p.bigCatch() ? 0.2 : layout.liftLow();
        double bucketY = s.y + (shallow && p.bigCatch() ? 1 : 0) + low + (layout.liftHigh() - low) * travel;
        // Over the Lift cell, turned with the station (the Miner's is the anchor's own cell, the middle of the pit).
        Vector3i liftCell = new Vector3i((int) Math.floor(layout.lift()[0]), 0, (int) Math.floor(layout.lift()[2]));
        PrefabRotation.fromRotation(s.yaw).rotate(liftCell);
        Vector3d bucketAt = new Vector3d(s.x + liftCell.x + 0.5, bucketY, s.z + liftCell.z + 0.5);
        v.bucket = move(store, v.bucket, bucketAt, () -> layout.liftItem()
            ? item(store, layout.liftBlock(), bucketAt, 1.4f, (float) Math.PI)
            : block(store, layout.liftBlock(), bucketAt, 0.8f, (float) Math.PI));
        if (!layout.liftRope()) { cart(store, s, v, layout, now); return; }

        // The rope: one piece per block from the bucket's handle up to the log of the headframe. The pieces ride with
        // the bucket, and the top one slides into the log, so the bucket always hangs from something.
        String line = v.tier >= 5 ? "Deco_Iron_Chains_Vertical" : "Deco_Rope";
        double top = s.y + layout.height() - 4, handle = bucketY + 0.7;
        while (v.rope.size() < ROPE_PIECES) v.rope.add(null);
        for (int i = 0; i < ROPE_PIECES; i++) {
            double y = handle + i;
            Ref<EntityStore> piece = v.rope.get(i);
            if (y >= top) {
                if (piece != null && piece.isValid()) store.removeEntity(piece, RemoveReason.REMOVE);
                v.rope.set(i, null);
                continue;
            }
            Vector3d at = new Vector3d(s.x + 0.5, y, s.z + 0.5);
            v.rope.set(i, move(store, piece, at, () -> block(store, line, at, 1f, 0f)));
        }

        cart(store, s, v, layout, now);
    }

    /** Swings the tree about the cut at its base just before each timber payout. */
    private static void fellTree(Store<EntityStore> store, Station s, Shown v, Profession.Layout layout, long now) {
        double elapsed = v.cycleAt + (v.working ? (now - v.syncNanos) / 1e9 : 0);
        double fall = Math.clamp(1 - (v.cycle - elapsed) / 1.2, 0, 1);
        double angle = fall * fall * Math.PI / 2;
        if (angle == v.treeAngle && v.trunk != null && v.trunk.isValid()
            && v.branches != null && v.branches.isValid() && v.crown != null && v.crown.isValid()) return;
        var facing = PrefabRotation.fromRotation(s.yaw);
        var base = new Vector3d(layout.lift()[0] - 0.5, 0.45, layout.lift()[2] - 0.5);
        facing.rotate(base);
        base.add(s.x + 0.5, s.y, s.z + 0.5);
        var axis = new Vector3d(0, Math.cos(angle), Math.sin(angle));
        facing.rotate(axis);
        float yaw = (float) Math.atan2(facing.getX(0, 1), facing.getZ(0, 1));
        v.trunk = treePart(store, v.trunk, layout.liftBlock(), base, axis, 0.35, 0.85f, yaw, angle);
        v.branches = treePart(store, v.branches, "Plant_Leaves_Fir", base, axis, 1.4, 1.45f, yaw, angle);
        v.crown = treePart(store, v.crown, "Plant_Leaves_Fir_Tip", base, axis, 2.35, 1.05f, yaw, angle);
        v.treeAngle = angle;
    }

    private static Ref<EntityStore> treePart(Store<EntityStore> store, Ref<EntityStore> ref, String blockId,
            Vector3d base, Vector3d axis, double height, float scale, float yaw, double angle) {
        var at = new Vector3d(base).fma(height, axis);
        var part = move(store, ref, at, () -> block(store, blockId, at, scale, yaw));
        if (part == null || !part.isValid()) return null;
        var transform = store.getComponent(part, TransformComponent.getComponentType());
        if (transform != null) transform.setRotation(new Rotation3f((float) angle, yaw, 0));
        return part;
    }

    private static void waterCrops(Store<EntityStore> store, Station s, Shown v, Profession.Layout layout, long now) {
        double angle = v.clock * Math.PI / 2;
        double tip = (1 - Math.cos(angle)) * 0.5;
        PrefabRotation facing = PrefabRotation.fromRotation(s.yaw);
        Vector3d at = new Vector3d(layout.lift()[0] - 0.5 + 0.65 * Math.sin(angle),
            layout.liftHigh() + (layout.liftLow() - layout.liftHigh()) * tip, layout.lift()[2] - 0.5);
        facing.rotate(at);
        at.add(s.x + 0.5, s.y, s.z + 0.5);
        float yaw = (float) Math.atan2(facing.getX(0, 1), facing.getZ(0, 1));
        float pitch = (float) (tip * Math.toRadians(50));
        // The block model faces away from the particle emitter. Turn it around
        // and reverse the tilt so its spout lowers toward the water.
        float canYaw = yaw + (float) Math.PI;
        float canScale = 1.4f;
        v.bucket = move(store, v.bucket, at, () -> block(store, layout.liftBlock(), at, canScale, canYaw));
        if (v.bucket == null || !v.bucket.isValid()) return;
        TransformComponent transform = store.getComponent(v.bucket, TransformComponent.getComponentType());
        if (transform != null) transform.setRotation(new Rotation3f(-pitch, canYaw, 0));
        if (tip >= 0.7 && now - v.lastPourNanos >= 400_000_000L) {
            v.lastPourNanos = now;
            ParticleUtil.spawnParticleEffect("Eternia_Crop_Pour", at, yaw, pitch, 0, canScale, 0.4f, store);
        }
    }

    /** The cart on the rail, when the prefab has one, and the good that hovers over a full stockpile. */
    private void cart(Store<EntityStore> store, Station s, Shown v, Profession.Layout layout, long now) {
        Profession p = runtime.profession(s);
        // The cart rolls the rail back and forth while the station works, including when the stockpile is full.
        // It faces along the rail whichever way the station was turned.
        Marks m = marks(s);
        if (m.railFrom() != null) {
            double along = !v.working && v.full ? 1 : 0.5 - 0.5 * Math.cos(v.clock * Math.PI / 5);
            Vector3d cartAt = new Vector3d(s.x, s.y, s.z).add(new Vector3d(m.railFrom()).lerp(m.railTo(), along));
            float yaw = (float) Math.atan2(m.railTo().x - m.railFrom().x, m.railTo().z - m.railFrom().z);
            if (layout.cartBlock() != null) v.cart = move(store, v.cart, cartAt, () -> block(store, layout.cartBlock(), cartAt, 1f, yaw));
        }

        // A full stockpile calls for attention: one good hovers and bobs above it.
        if (v.full) {
            Vector3d above = heapAt(s).add(0, 1.15 + 0.18 * Math.sin(now / 3.3e8), 0);
            v.marker = move(store, v.marker, above, () -> item(store, p.good(v.tier).item(), above, 2.2f, 0));
        }
    }

    // ---- effects for one moment ----

    void placedEffect(World world, Station s) {
        if (!s.located) return;
        Store<EntityStore> store = world.getEntityStore().getStore();
        ParticleUtil.spawnParticleEffect("Teleport", pitAt(s).add(0, 1.5, 0), store);
        sound(store, "SFX_Discovery_Z1_Medium", pitAt(s));
    }

    /** Fireworks over the headframe, for a talent kept. They end by themselves. */
    void celebrate(World world, Station s) {
        if (!s.located || !world.getName().equals(s.row.world)) return;
        Store<EntityStore> store = world.getEntityStore().getStore();
        ParticleUtil.spawnParticleEffect("Firework_GS", pitAt(s).add(0, 5, 0), store);
        ParticleUtil.spawnParticleEffect(SPARKLE, pitAt(s).add(0, 2.5, 0), store);
        sound(store, "SFX_Discovery_Z1_Medium", pitAt(s));
    }

    static void sound(Store<EntityStore> store, String event, Vector3d at) {
        int index = SoundEvent.getAssetMap().getIndex(event);
        if (index != SoundEvent.EMPTY_ID && index != Integer.MIN_VALUE) SoundUtil.playSoundEvent3d(index, SoundCategory.SFX, at, store);
    }

    // ---- changing tier ----

    /**
     * Rebuilds the station as its tier's prefab when that is not what stands there: packs the old look and places the
     * new one in the same spot, through the same safe steps as any decoration. If something stands in the way the old
     * look stays and the player is told what to move.
     */
    CompletableFuture<Boolean> showTier(World world, Station s, UUID actor) {
        int want;
        synchronized (s) { want = Math.min(ProductionMath.tier(runtime.rules, s.row.progress.level), runtime.profession(s).layout().prefabs().size()); }
        if (want == s.row.tierShown || !s.located || s.busy) return CompletableFuture.completedFuture(false);
        var plugin = runtime.plugin;
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        HubPlotRecord plot = manager.getPlot(s.row.plot);
        HubPlotProp prop = prop(world, s);
        boolean shallow = StationPlacement.shallow(runtime.profession(s), s.y);
        var profession = runtime.profession(s);
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(profession.prefabFile(want, shallow));
        var previous = PrefabResolveUtil.resolvePrefabBuffer(profession.prefabFile(s.row.tierShown, shallow));
        if (plot == null || prop == null || buffer == null || previous == null) return CompletableFuture.completedFuture(false);
        UUID who = actor != null ? actor : plot.getOwnerUuid();
        if (who == null) return CompletableFuture.completedFuture(false);
        var snapshot = plot.snapshot();
        var origin = new Vector3i(prop.getAnchorX(), prop.getAnchorY(), prop.getAnchorZ());
        var yaw = prop.resolveRotationYaw();
        Runnable validate = () -> {
            if (manager.getPlot(snapshot.getPlotId()) != plot || !plot.getProps().contains(prop)
                    || !java.util.Objects.equals(plot.getOwnerUuid(),snapshot.getOwnerUuid())
                    || !java.util.Objects.equals(plot.getGuildOwnerUuid(),snapshot.getGuildOwnerUuid())
                    || !java.util.Objects.equals(plot.getAttachedGuildUuid(),snapshot.getAttachedGuildUuid()))
                throw new IllegalStateException("The station or plot changed. Try again.");
        };
        s.busy = true;
        hide(world, s);
        return PropWork.submit(who, snapshot.getPlotId(), () -> {
            var custody = plugin.getServices().provenance().find(s.id()).orElseThrow().owner();
            return PropWork.withInventory(custody, () -> {
                PropWork.world(world, () -> {
                    validate.run();
                    NativeDecorativeEntities.prepare(buffer,yaw,s.id(),prop.getPropId(),false);
                    return null;
                });
                UUID pickup = NativePlacementTransactions.pickup(plugin, world, snapshot, who, s.id(),validate);
                NativePlacementTransactions.complete(plugin, pickup);
                NativePlacementTransactions.Placed replacement;
                try {
                    replacement = NativePlacementTransactions.place(plugin,world,snapshot,who,prop.getPropId(),
                        origin,yaw,buffer,false,custody,true,true,validate,s.id());
                } catch (Exception refused) {
                    try {
                        var restored = NativePlacementTransactions.place(plugin,world,snapshot,who,prop.getPropId(),
                            origin,yaw,previous,false,custody,true,false,validate,s.id());
                        NativePlacementTransactions.complete(plugin,restored.operation());
                    } catch (Exception rollback) {
                        refused.addSuppressed(rollback);
                        // When replacement failed before any world write the instance really is packed.
                        // Remove the stale plot entry so the player can place their saved copy again.
                        var authority = plugin.getServices().provenance().find(s.id()).orElseThrow();
                        if ("PACKED".equals(authority.state()) && !com.hexvane.eterniamod.housing.HousingAccess.locked(plugin,snapshot)) {
                            PropWork.world(world, () -> {
                                validate.run();
                                manager.removeProp(plot,s.id());
                                return manager.saveAsync();
                            }).join();
                        }
                    }
                    throw refused;
                }
                NativePlacementTransactions.complete(plugin,replacement.operation());
                return true;
            });
        }).handleAsync((changed, failure) -> {
            s.busy = false;
            if (failure != null) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not rebuild station %s on plot %s in %s",s.id(),snapshot.getPlotId(),world.getName());
                ProductionFeedback.lookKept(runtime,s,s.row.placed ? "Check the space around your station and try again." : "Place the station again from your Collection.");
                return false;
            }
            synchronized (s) { s.row.tierShown = want; s.dirty = true; }
            runtime.save(s);
            Store<EntityStore> store = world.getEntityStore().getStore();
            ParticleUtil.spawnParticleEffect("Teleport", pitAt(s).add(0, 1.5, 0), store);
            ParticleUtil.spawnParticleEffect("Block_Break_Dust", pitAt(s), store);
            return true;
        },world);
    }

    // ---- copies ----

    void hide(World world, Station s) {
        var current = visible.get(world);
        if (current == null || !current.containsKey(s)) return;
        var remaining = new java.util.HashMap<>(current);
        var hidden = remaining.remove(s);
        if (remaining.isEmpty()) visible.remove(world);
        else visible.put(world,Map.copyOf(remaining));
        remove(world.getEntityStore().getStore(),hidden);
    }

    void unload(World world) {
        visible.remove(world);
        refreshes.remove(world);
    }

    private static void remove(Store<EntityStore> store, Shown v) {
        for (Ref<EntityStore> ref : v.heap) if (ref != null && ref.isValid()) store.removeEntity(ref, RemoveReason.REMOVE);
        v.heap.clear();
        v.heapCount = -1;
        for (Ref<EntityStore> ref : v.rope) if (ref != null && ref.isValid()) store.removeEntity(ref, RemoveReason.REMOVE);
        v.rope.clear();
        for (Ref<EntityStore> ref : java.util.Arrays.asList(v.bucket, v.cart, v.marker, v.trunk, v.branches, v.crown)) if (ref != null && ref.isValid()) store.removeEntity(ref, RemoveReason.REMOVE);
        v.trunk = v.branches = v.crown = null;
        v.treeAngle = Double.NaN;
        v.bucket = v.cart = v.marker = null;
        v.ready = false;
        v.movedNanos = 0;
    }

    private interface Maker { Ref<EntityStore> make(); }

    private static Ref<EntityStore> move(Store<EntityStore> store, Ref<EntityStore> ref, Vector3d to, Maker maker) {
        if (ref == null || !ref.isValid()) return maker.make();
        TransformComponent transform = store.getComponent(ref, TransformComponent.getComponentType());
        if (transform != null) transform.teleportPosition(to);
        return ref;
    }

    private static Ref<EntityStore> block(Store<EntityStore> store, String blockId, Vector3d at, float scale, float yaw) {
        Holder<EntityStore> copy = EntityStore.REGISTRY.newHolder();
        copy.putComponent(TransformComponent.getComponentType(), new TransformComponent(new Vector3d(at), new Rotation3f(0f, yaw, 0f)));
        copy.putComponent(BlockEntity.getComponentType(), new BlockEntity(blockId));
        copy.putComponent(EntityScaleComponent.getComponentType(), new EntityScaleComponent(scale));
        return spawn(store, copy);
    }

    private static Ref<EntityStore> item(Store<EntityStore> store, String itemId, Vector3d at, float scale, float yaw) {
        Holder<EntityStore> copy = EntityStore.REGISTRY.newHolder();
        copy.putComponent(TransformComponent.getComponentType(), new TransformComponent(new Vector3d(at), new Rotation3f(0f, yaw, 0f)));
        copy.putComponent(ItemComponent.getComponentType(), new ItemComponent(new ItemStack(itemId)));
        copy.putComponent(EntityScaleComponent.getComponentType(), new EntityScaleComponent(scale));
        copy.ensureComponent(PreventItemMerging.getComponentType());
        return spawn(store, copy);
    }

    /** Never saved, skipped by placement snapshots, and cannot be touched or picked up. */
    private static Ref<EntityStore> spawn(Store<EntityStore> store, Holder<EntityStore> holder) {
        holder.putComponent(NetworkId.getComponentType(), new NetworkId(store.getExternalData().takeNextNetworkId()));
        holder.putComponent(UUIDComponent.getComponentType(), UUIDComponent.randomUUID());
        holder.putComponent(PropPackHighlight.Ghost.getComponentType(), new PropPackHighlight.Ghost());
        holder.putComponent(PropComponent.getComponentType(), PropComponent.get());
        holder.putComponent(Intangible.getComponentType(), Intangible.INSTANCE);
        holder.ensureComponent(EntityStore.REGISTRY.getNonSerializedComponentType());
        return store.addEntity(holder, AddReason.SPAWN);
    }

    void close() { visible.clear(); refreshes.clear(); }
}

package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.hub.HubPlotFootprint;
import com.hypixel.hytale.math.util.FastRandom;
import org.joml.Vector3i;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.prefab.PrefabRotation;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferCall;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import java.util.Random;
import javax.annotation.Nonnull;

public final class PlotFootprintUtil {
    private PlotFootprintUtil() {}

    @Nonnull
    public static HubPlotFootprint computeFootprint(@Nonnull Vector3i origin, @Nonnull Rotation yaw, @Nonnull IPrefabBuffer buffer) {
        return computeFootprint(origin, yaw, buffer, false);
    }

    /** Footprint of a decoration: its blocks, or its entity furniture when it has no blocks. */
    @Nonnull
    public static HubPlotFootprint computePropFootprint(@Nonnull Vector3i origin, @Nonnull Rotation yaw, @Nonnull IPrefabBuffer buffer) {
        return computeFootprint(origin, yaw, buffer, true);
    }

    @Nonnull
    private static HubPlotFootprint computeFootprint(@Nonnull Vector3i origin, @Nonnull Rotation yaw, @Nonnull IPrefabBuffer buffer, boolean entities) {
        var shape = geometry(yaw, buffer);
        // A decoration's footprint is every cell its blocks fill, so the far half of a bed counts against walls and edges.
        var bounds = entities ? shape.decoration() : shape.blocks();
        return new HubPlotFootprint(origin.x + bounds.getMinX(), origin.y + bounds.getMinY(), origin.z + bounds.getMinZ(),
            origin.x + bounds.getMaxX(), origin.y + bounds.getMaxY(), origin.z + bounds.getMaxZ());
    }

    /** Every cell placing the prefab writes to: its blocks, the air it clears, and its entities. */
    @Nonnull
    public static HubPlotFootprint computeWritten(@Nonnull Vector3i origin, @Nonnull Rotation yaw, @Nonnull IPrefabBuffer buffer) {
        var b = geometry(yaw, buffer).written();
        return new HubPlotFootprint(origin.x + b.getMinX(), origin.y + b.getMinY(), origin.z + b.getMinZ(),
            origin.x + b.getMaxX(), origin.y + b.getMaxY(), origin.z + b.getMaxZ());
    }

    private record Geometry(HubPlotFootprint blocks, HubPlotFootprint decoration, HubPlotFootprint written, boolean nonempty) {}
    // Cached prefab buffers are replaced on reload. World threads never contend on a shared geometry lock.
    private static final ThreadLocal<java.util.WeakHashMap<IPrefabBuffer, Geometry[]>> FOOTPRINTS =
        ThreadLocal.withInitial(java.util.WeakHashMap::new);

    private static Geometry geometry(Rotation yaw, IPrefabBuffer buffer) {
        var rotations = FOOTPRINTS.get().computeIfAbsent(buffer, ignored -> new Geometry[Rotation.values().length]);
        var shape = rotations[yaw.ordinal()];
        if (shape == null) rotations[yaw.ordinal()] = shape = measure(yaw, buffer);
        return shape;
    }

    private static Geometry measure(Rotation yaw, IPrefabBuffer buffer) {
        final boolean[] hasEntities = {false};
        PrefabRotation pr = PrefabRotation.fromRotation(yaw);
        Random random = new FastRandom();
        PrefabBufferCall call = new PrefabBufferCall(random, pr);
        final int[] b = {
            Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE
        };
        final int[] f = {
            Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE
        };
        final int[] e = {
            Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE
        };
        final int[] w = e.clone();
        buffer.forEach(
            IPrefabBuffer.iterateAllColumns(),
            (x, y, z, blockId, holder, supportValue, blockRotation, filler, t, fluidId, fluidLevel) -> {
                include(w, x, y, z);
                if (blockId == 0) {
                    return;
                }
                int wx = x;
                int wy = y;
                int wz = z;
                f[0] = Math.min(f[0], wx);
                f[1] = Math.min(f[1], wy);
                f[2] = Math.min(f[2], wz);
                f[3] = Math.max(f[3], wx);
                f[4] = Math.max(f[4], wy);
                f[5] = Math.max(f[5], wz);
                if (filler != 0) {
                    return;
                }
                b[0] = Math.min(b[0], wx);
                b[1] = Math.min(b[1], wy);
                b[2] = Math.min(b[2], wz);
                b[3] = Math.max(b[3], wx);
                b[4] = Math.max(b[4], wy);
                b[5] = Math.max(b[5], wz);
            },
            // Entities (potions on a shelf, plates on a table) are collected separately: they only size a prop that has no
            // blocks at all, since they usually sit inside the prop's blocks.
            (x, z, holders, t) -> {
                if (holders == null || holders.length == 0) return;
                hasEntities[0] = true;
                for (var holder : holders) {
                    var transform = holder.getComponent(com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
                    if (transform == null || transform.getPosition() == null) continue;
                    // Turn the point about the middle of its block, the way block cells turn, so it stays in its own cell.
                    var at = new org.joml.Vector3d(transform.getPosition()).sub(0.5, 0, 0.5);
                    pr.rotate(at);
                    at.add(0.5, 0, 0.5);
                    int wx = (int) Math.floor(at.x), wy = (int) Math.floor(at.y), wz = (int) Math.floor(at.z);
                    include(w, wx, wy, wz);
                    e[0] = Math.min(e[0], wx);
                    e[1] = Math.min(e[1], wy);
                    e[2] = Math.min(e[2], wz);
                    e[3] = Math.max(e[3], wx);
                    e[4] = Math.max(e[4], wy);
                    e[5] = Math.max(e[5], wz);
                }
            },
            null,
            call
        );
        boolean hasBlocks = b[0] != Integer.MAX_VALUE;
        var blocks = hasBlocks ? bounds(b) : new HubPlotFootprint(0, 0, 0, 0, 0, 0);
        var decoration = hasBlocks ? bounds(f) : e[0] != Integer.MAX_VALUE ? bounds(e) : blocks;
        return new Geometry(blocks, decoration, w[0] == Integer.MAX_VALUE ? blocks : bounds(w), hasBlocks || hasEntities[0]);
    }

    private static void include(int[] box, int x, int y, int z) {
        box[0] = Math.min(box[0], x);
        box[1] = Math.min(box[1], y);
        box[2] = Math.min(box[2], z);
        box[3] = Math.max(box[3], x);
        box[4] = Math.max(box[4], y);
        box[5] = Math.max(box[5], z);
    }

    private static HubPlotFootprint bounds(int[] b) {
        return new HubPlotFootprint(b[0], b[1], b[2], b[3], b[4], b[5]);
    }

    /** True when the prefab has anything to place: a block or an entity. */
    public static boolean hasSolidVoxels(@Nonnull Rotation yaw, @Nonnull IPrefabBuffer buffer) {
        return geometry(yaw, buffer).nonempty();
    }
}

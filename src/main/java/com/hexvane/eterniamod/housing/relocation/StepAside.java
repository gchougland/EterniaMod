package com.hexvane.eterniamod.housing.relocation;

import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.HeadRotation;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.teleport.Teleport;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import javax.annotation.Nullable;
import org.joml.Vector3d;

/**
 * Moves players off land that a home is about to be set down on, to the nearest spot a few blocks past its edge.
 * The snapshot then reads the land without them on it, instead of refusing until they walk off.
 */
public final class StepAside {
    /** Blocks kept clear between the edge of the land and where a player is put. */
    static final int MARGIN = 2;
    /** How far to look for a spot outside the land. Bigger than any plot. */
    static final int SEARCH = 320;

    private StepAside() {}

    /**
     * Moves every player standing in {@code bounds} on a column inside {@code mask}. World thread only.
     *
     * @return how many players were moved; their move lands on the next tick
     */
    public static int movePlayers(World world, NativeSnapshotStore.Bounds bounds, ColumnMask mask) {
        var store = world.getEntityStore().getStore();
        store.assertThread();
        int moved = 0;
        for (var ref : NativeSnapshotStore.entities(world, bounds, mask)) {
            if (!ref.isValid() || store.getComponent(ref, Player.getComponentType()) == null) continue;
            if (store.getComponent(ref, Teleport.getComponentType()) != null) { moved++; continue; }
            var transform = store.getComponent(ref, TransformComponent.getComponentType());
            if (transform == null) continue;
            var p = transform.getPosition();
            int[] spot = spotOutside(mask, bounds, (int) Math.floor(p.x), (int) Math.floor(p.z));
            if (spot == null) continue;
            var target = new Vector3d(spot[0] + .5, groundAbove(world, spot[0], spot[1], p.y), spot[1] + .5);
            var mounted = store.getComponent(ref, com.hypixel.hytale.builtin.mounts.MountedComponent.getComponentType());
            var mount = mounted == null ? null : mounted.getMountedToEntity();
            if (mount != null && mount.isValid() && mount.getStore() == store && store.getComponent(mount, Teleport.getComponentType()) == null) {
                var pose = store.getComponent(mount, TransformComponent.getComponentType());
                store.putComponent(mount, Teleport.getComponentType(), new Teleport(target, pose == null ? new Rotation3f() : new Rotation3f(pose.getRotation())));
            } else {
                var head = store.getComponent(ref, HeadRotation.getComponentType());
                store.putComponent(ref, Teleport.getComponentType(), Teleport.createForPlayer(target, head == null ? new Rotation3f() : new Rotation3f(head.getRotation())));
            }
            var player = store.getComponent(ref, PlayerRef.getComponentType());
            if (player != null) player.sendMessage(Message.raw("You were moved to the edge so a home can be set down here."));
            moved++;
        }
        return moved;
    }

    /**
     * The nearest column to (x, z) that is outside the land, with {@link #MARGIN} clear blocks around it, or null when
     * there is none within {@link #SEARCH}. For a rectangle plot ({@link ColumnMask#ALL}) the land is {@code bounds}.
     */
    @Nullable
    static int[] spotOutside(ColumnMask mask, NativeSnapshotStore.Bounds bounds, int x, int z) {
        int[] best = null;
        long bestDistance = Long.MAX_VALUE;
        for (int r = 1; r <= SEARCH; r++) {
            if (best != null && (long) (r - 1) * (r - 1) > bestDistance) break;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    long distance = (long) dx * dx + (long) dz * dz;
                    if (distance >= bestDistance || !clear(mask, bounds, x + dx, z + dz)) continue;
                    best = new int[] {x + dx, z + dz};
                    bestDistance = distance;
                }
            }
        }
        return best;
    }

    private static boolean clear(ColumnMask mask, NativeSnapshotStore.Bounds bounds, int x, int z) {
        for (int dx = -MARGIN; dx <= MARGIN; dx++) for (int dz = -MARGIN; dz <= MARGIN; dz++)
            if (onLand(mask, bounds, x + dx, z + dz)) return false;
        return true;
    }

    private static boolean onLand(ColumnMask mask, NativeSnapshotStore.Bounds bounds, int x, int z) {
        boolean inBox = x >= bounds.minX() && x < bounds.maxX() && z >= bounds.minZ() && z < bounds.maxZ();
        return inBox && mask.contains(x, z);
    }

    /** Feet height on top of the highest block of a loaded column, or {@code fallback} when it is not loaded. */
    private static double groundAbove(World world, int x, int z, double fallback) {
        if (ChunkSectionBlockUtil.worldChunkIfInMemory(world, x, z) == null) return fallback;
        int top = ChunkSectionBlockUtil.columnHeight(world, x, z);
        return top < NativeSnapshotStore.MIN_Y ? fallback : top + 1;
    }
}

package com.hexvane.eterniamod.runtime;

import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.tracker.EntityTrackerSystems;
import com.hypixel.hytale.server.core.modules.entity.tracker.EntityVisibilityFilter;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;

/**
 * Caps how many entities a player receives per tick ({@link EntityArrival}). A visibility filter, so it runs inside the
 * engine's own scan of what each player can see, and it only ever holds back entities the player does not have yet:
 * nothing they can already see disappears. Held back entities arrive over the next ticks, nearest first. This holds
 * however the player arrived (join, teleport, a view distance change from the client, which resets the entity range
 * to full) and however many entities the area holds.
 */
final class EntityArrivalBudget extends EntityVisibilityFilter {
    /** Players in the first seconds after joining a world or teleporting, kept by {@link PlayerLifecycle}. */
    static final Set<UUID> SETTLING = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Viewer> VIEWERS = new ConcurrentHashMap<>();

    private static final class Viewer {
        final EntityArrival.Gate gate = new EntityArrival.Gate();
        double x, y, z;
    }

    /** Forgets a player who left. */
    static void forget(UUID player) {
        SETTLING.remove(player);
        VIEWERS.remove(player);
    }

    @Nonnull @Override public Query<EntityStore> getQuery() { return TransformComponent.getComponentType(); }

    @Override
    public boolean appliesTo(@Nonnull ArchetypeChunk<EntityStore> viewerChunk, int viewerIndex, @Nonnull CommandBuffer<EntityStore> commands) {
        var player = viewerChunk.getComponent(viewerIndex, PlayerRef.getComponentType());
        var transform = viewerChunk.getComponent(viewerIndex, TransformComponent.getComponentType());
        if (player == null || transform == null) return false;
        var viewer = VIEWERS.computeIfAbsent(player.getUuid(), id -> new Viewer());
        var at = transform.getPosition();
        viewer.x = at.x; viewer.y = at.y; viewer.z = at.z;
        viewer.gate.startTick(SETTLING.contains(player.getUuid()) ? EntityArrival.SETTLING_BUDGET_PER_TICK : EntityArrival.BUDGET_PER_TICK);
        return true;
    }

    @Override
    public boolean isHidden(@Nonnull ArchetypeChunk<EntityStore> viewerChunk, int viewerIndex, @Nonnull Ref<EntityStore> target, @Nonnull CommandBuffer<EntityStore> commands) {
        var entityViewer = viewerChunk.getComponent(viewerIndex, EntityTrackerSystems.EntityViewer.getComponentType());
        var player = viewerChunk.getComponent(viewerIndex, PlayerRef.getComponentType());
        if (entityViewer == null || player == null) return false;
        if (entityViewer.visible.contains(target) || entityViewer.sent.containsKey(target)) return false;
        var viewer = VIEWERS.get(player.getUuid());
        if (viewer == null || target.equals(viewerChunk.getReferenceTo(viewerIndex))) return false;
        // The command buffer reads past the thread check, as the engine's own visibility filters do.
        var where = commands.getComponent(target, TransformComponent.getComponentType());
        double distance = 0;
        if (where != null) {
            var p = where.getPosition();
            double dx = p.x - viewer.x, dy = p.y - viewer.y, dz = p.z - viewer.z;
            distance = dx * dx + dy * dy + dz * dz;
        }
        return !viewer.gate.admit(distance, commands.getComponent(target, PlayerRef.getComponentType()) != null);
    }
}

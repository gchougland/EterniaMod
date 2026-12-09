package com.hexvane.eterniamod.runtime;

import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.dependency.Dependency;
import com.hypixel.hytale.component.dependency.RootDependency;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EcsEvent;
import com.hypixel.hytale.component.system.ICancellableEcsEvent;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.event.events.ecs.BreakBlockEvent;
import com.hypixel.hytale.server.core.event.events.ecs.DamageBlockEvent;
import com.hypixel.hytale.server.core.event.events.ecs.PlaceBlockEvent;
import com.hypixel.hytale.server.core.event.events.ecs.UseBlockEvent;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Set;
import java.util.function.Function;
import javax.annotation.Nonnull;

/**
 * Since Update 8 a block event can target a chunk grid carried by an entity, with the position local to that grid.
 * Every Eternia rule (plots, claims, stations, loot, portals) reads positions as world positions, so a player may not
 * change or use blocks on any grid but the world's own. Vanilla content makes no such grids; this keeps the rules
 * from judging the wrong place if saved data or another mod ever does.
 */
public abstract class OffGridBlockGuard<E extends EcsEvent & ICancellableEcsEvent> extends EntityEventSystem<EntityStore, E> {
    private final Function<E, ChunkGrid> grid;

    OffGridBlockGuard(Class<E> type, Function<E, ChunkGrid> grid) {
        super(type);
        this.grid = grid;
    }

    public static void register(com.hypixel.hytale.server.core.plugin.JavaPlugin plugin) {
        var systems = plugin.getEntityStoreRegistry();
        // The engine keeps one system per class, so each event has its own.
        systems.registerSystem(new Place());
        systems.registerSystem(new Break());
        systems.registerSystem(new Damage());
        systems.registerSystem(new Use());
    }

    static final class Place extends OffGridBlockGuard<PlaceBlockEvent> { Place() { super(PlaceBlockEvent.class, PlaceBlockEvent::getChunkGrid); } }
    static final class Break extends OffGridBlockGuard<BreakBlockEvent> { Break() { super(BreakBlockEvent.class, BreakBlockEvent::getChunkGrid); } }
    static final class Damage extends OffGridBlockGuard<DamageBlockEvent> { Damage() { super(DamageBlockEvent.class, DamageBlockEvent::getChunkGrid); } }
    static final class Use extends OffGridBlockGuard<UseBlockEvent.Pre> { Use() { super(UseBlockEvent.Pre.class, UseBlockEvent::getChunkGrid); } }

    @Override
    public void handle(int index, @Nonnull ArchetypeChunk<EntityStore> chunk, @Nonnull Store<EntityStore> store,
                       @Nonnull CommandBuffer<EntityStore> commands, @Nonnull E event) {
        if (!grid.apply(event).isMainChunkGrid()) event.setCancelled(true);
    }

    @Override public Query<EntityStore> getQuery() { return Player.getComponentType(); }

    @Nonnull @Override public Set<Dependency<EntityStore>> getDependencies() { return RootDependency.firstSet(); }
}

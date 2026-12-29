package com.hexvane.eterniamod.inventory;

import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentRegistryProxy;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.dependency.Dependency;
import com.hypixel.hytale.component.dependency.Order;
import com.hypixel.hytale.component.dependency.SystemDependency;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.server.core.modules.entitystats.EntityStatMap;
import com.hypixel.hytale.server.core.modules.entitystats.EntityStatsSystems;
import com.hypixel.hytale.server.core.modules.entitystats.asset.DefaultEntityStatTypes;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Set;

/**
 * The health a player arrives with, held until their swapped armor counts. The engine adds armor to the maximum on the
 * first tick in the new world and cuts health above the old maximum before that, so setting it any earlier loses the
 * part the armor gives. Never saved: it lasts one tick.
 */
final class ArrivalHealth implements Component<EntityStore> {
    private static ComponentType<EntityStore, ArrivalHealth> type;
    /** Null means full. */
    private final Float health;

    private ArrivalHealth(Float health) { this.health = health; }

    static void register(ComponentRegistryProxy<EntityStore> registry) {
        type = registry.registerComponent(ArrivalHealth.class, () -> new ArrivalHealth(null));
        registry.registerSystem(new Restore());
    }

    /** Health to put away with the inventory: what they are still due if they move on before the first tick. */
    static org.bson.BsonDouble carried(Holder<EntityStore> holder, float live) {
        var due = holder.getComponent(type);
        return due == null ? new org.bson.BsonDouble(live) : due.health == null ? null : new org.bson.BsonDouble(due.health);
    }

    static void arrive(Holder<EntityStore> holder, EntityStatMap stats, Float health) {
        stats.getStatModifiersManager().scheduleRecalculate();
        holder.putComponent(type, new ArrivalHealth(health));
    }

    @Override public ArrivalHealth clone() { return new ArrivalHealth(health); }

    private static final class Restore extends EntityTickingSystem<EntityStore> {
        private final Query<EntityStore> query = Query.and(type, EntityStatMap.getComponentType());

        @Override public Query<EntityStore> getQuery() { return query; }

        @Override public Set<Dependency<EntityStore>> getDependencies() {
            return Set.of(new SystemDependency<>(Order.AFTER, EntityStatsSystems.Recalculate.class));
        }

        @Override public void tick(float dt, int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> buffer) {
            var stats = chunk.getComponent(index, EntityStatMap.getComponentType());
            var due = chunk.getComponent(index, type);
            int id = DefaultEntityStatTypes.getHealth();
            var live = stats.get(id);
            if (live != null) stats.setStatValue(id, due.health == null ? live.getMax() : Math.clamp(due.health, live.getMin(), live.getMax()));
            buffer.tryRemoveComponent(chunk.getReferenceTo(index), type);
        }
    }
}

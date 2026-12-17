package com.hexvane.eterniamod.setup;

import com.hypixel.hytale.builtin.adventure.worldevents.event.WorldEvent;
import com.hypixel.hytale.builtin.adventure.worldevents.system.WorldEventInitSystem;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.dependency.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.RefSystem;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Native code only checks the world switch when it loads a world's own events: a global event started
 * from any other world still starts here, and so do commands and interactions. Every route ends in
 * this entity, so removing it here takes the normal removal path and rolls back anything it did.
 *
 * <p>The Hub and housing worlds never run world events, whatever their switch says: goblin breaches
 * belong to adventure worlds. Events already saved in those worlds are removed as they load.
 */
public final class DisabledWorldEvents extends RefSystem<EntityStore> {
    private final Predicate<String> eventFree;
    /** @param eventFree world names that never run events; read from memory on the world thread */
    public DisabledWorldEvents(Predicate<String> eventFree){this.eventFree=eventFree;}
    @Override public Query<EntityStore> getQuery(){return WorldEvent.getComponentType();}
    @Override public Set<Dependency<EntityStore>> getDependencies(){return Set.of(new SystemDependency<>(Order.AFTER,WorldEventInitSystem.class));}
    @Override public void onEntityAdded(Ref<EntityStore> ref,AddReason reason,Store<EntityStore> store,CommandBuffer<EntityStore> commands) {
        var world=store.getExternalData().getWorld();
        if(!allowed(world.getName(),HubNaturalSpawns.eventsEnabled(world.getWorldConfig())))commands.tryRemoveEntity(ref,RemoveReason.REMOVE);
    }
    boolean allowed(String world,boolean switchOn){return switchOn&&!eventFree.test(world);}
    @Override public void onEntityRemove(Ref<EntityStore> ref,RemoveReason reason,Store<EntityStore> store,CommandBuffer<EntityStore> commands) {}
}

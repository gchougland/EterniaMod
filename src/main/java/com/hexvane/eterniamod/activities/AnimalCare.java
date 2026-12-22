package com.hexvane.eterniamod.activities;

import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.dependency.Dependency;
import com.hypixel.hytale.component.dependency.Order;
import com.hypixel.hytale.component.dependency.SystemDependency;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.component.system.RefSystem;
import com.hypixel.hytale.component.system.tick.TickingSystem;
import com.hypixel.hytale.protocol.GameMode;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.event.events.ecs.UseEntityEvent;
import com.hypixel.hytale.server.core.modules.entity.component.Interactable;
import com.hypixel.hytale.server.core.modules.interaction.system.InteractionSystems;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import com.hypixel.hytale.server.npc.role.support.StateSupport;
import com.hypixel.hytale.server.npc.storage.AlarmStore;
import com.hypixel.hytale.server.npc.systems.RoleSystems;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * Sees a player tame an animal, and milk or shear one. The game decides both inside the animal's own behaviour and
 * tells nobody, so each is read as a cause and its result: the player's use of the animal, then the change only a
 * success makes. Everything here only looks; it never changes an animal.
 */
final class AnimalCare {
    static final String TAMED = "Tamed_";
    /** Set by the vanilla livestock behaviour at each collection, for the hours until the next. */
    static final String COLLECTED_ALARM = "Harvest_Ready";
    private static final List<String> COLLECTING = List.of("Milk", "Shear");

    /**
     * Matches a success to the last player who used that animal just before it. A use in Creative is remembered
     * without a player, so nobody else is credited for it.
     */
    static final class Uses {
        static final long WINDOW_NANOS = 2_000_000_000L;
        private record Use(UUID player, String role, long at) {}
        private final Map<UUID, Use> last = new ConcurrentHashMap<>();
        void used(UUID animal, UUID player, String role, long now) {
            last.values().removeIf(use -> now - use.at > WINDOW_NANOS);
            last.put(animal, new Use(player, role, now));
        }
        /** The player who tamed this animal, once, when it was wild at their use and is tame now. */
        Optional<UUID> tamed(UUID animal, String role, long now) {
            if (role == null || !role.startsWith(TAMED)) return Optional.empty();
            var use = last.get(animal);
            if (use == null || use.role.startsWith(TAMED) || !last.remove(animal, use) || now - use.at > WINDOW_NANOS) return Optional.empty();
            return Optional.ofNullable(use.player);
        }
        int size() { return last.size(); }
    }

    private final Uses uses = new Uses();
    private final ActivityBootstrap activities;
    AnimalCare(ActivityBootstrap activities) { this.activities = activities; }

    void register(ComponentRegistryProxy<EntityStore> registry) {
        registry.registerSystem(new Used());
        registry.registerSystem(new Tamed());
        registry.registerSystem(new Collected());
    }

    private static UUID creditable(Store<EntityStore> store, Ref<EntityStore> ref, PlayerRef player) {
        var body = store.getComponent(ref, Player.getComponentType());
        return body == null || body.getGameMode() == GameMode.Creative ? null : player.getUuid();
    }

    private final class Used extends EntityEventSystem<EntityStore, UseEntityEvent.Post> {
        Used() { super(UseEntityEvent.Post.class); }
        @Override public Query<EntityStore> getQuery() { return PlayerRef.getComponentType(); }
        @Override public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store, CommandBuffer<EntityStore> buffer, UseEntityEvent.Post event) {
            var player = chunk.getComponent(index, PlayerRef.getComponentType());
            if (player == null) return;
            activities.acted(player.getUuid());
            var target = event.getTargetEntity(); if (!target.isValid()) return;
            var npc = store.getComponent(target, NPCComponent.getComponentType()); var id = store.getComponent(target, UUIDComponent.getComponentType());
            if (npc == null || id == null || npc.getRoleName() == null) return;
            uses.used(id.getUuid(), creditable(store, chunk.getReferenceTo(index), player), npc.getRoleName(), System.nanoTime());
        }
    }

    /** Taming swaps the animal's role, which takes it out of the world and puts the same animal back. */
    private final class Tamed extends RefSystem<EntityStore> {
        private final Query<EntityStore> query = Query.and(NPCComponent.getComponentType(), UUIDComponent.getComponentType());
        @Override public Query<EntityStore> getQuery() { return query; }
        @Override public void onEntityAdded(Ref<EntityStore> ref, AddReason reason, Store<EntityStore> store, CommandBuffer<EntityStore> buffer) {
            if (reason != AddReason.LOAD || uses.size() == 0) return;
            var npc = store.getComponent(ref, NPCComponent.getComponentType()); var id = store.getComponent(ref, UUIDComponent.getComponentType());
            if (npc == null || id == null) return;
            uses.tamed(id.getUuid(), npc.getRoleName(), System.nanoTime())
                .ifPresent(player -> activities.tamed(player, store.getExternalData().getWorld(), id.getUuid(), npc.getRoleName().substring(TAMED.length())));
        }
        @Override public void onEntityRemove(Ref<EntityStore> ref, RemoveReason reason, Store<EntityStore> store, CommandBuffer<EntityStore> buffer) {}
    }

    /**
     * Runs just before animals think, while the game still holds which player offered shears or a bucket. The animal
     * accepts only when its alarm is unset, and setting the alarm is what a collection does.
     */
    private final class Collected extends TickingSystem<EntityStore> {
        private record Offer(UUID player, String role, long at) {}
        private final Map<Ref<EntityStore>, Offer> offers = new ConcurrentHashMap<>();
        private final Query<EntityStore> query = Query.and(NPCComponent.getComponentType(), Interactable.getComponentType(), StateSupport.getComponentType());
        private final Set<Dependency<EntityStore>> dependencies = Set.of(
            new SystemDependency<>(Order.AFTER, InteractionSystems.TickInteractionManagerSystem.class),
            new SystemDependency<>(Order.BEFORE, RoleSystems.BehaviourTickSystem.class));
        @Override public Set<Dependency<EntityStore>> getDependencies() { return dependencies; }
        @Override public void tick(float dt, int systemIndex, Store<EntityStore> store) {
            long now = System.nanoTime();
            if (!offers.isEmpty()) offers.forEach((animal, offer) -> {
                if (animal.isValid() && animal.getStore() != store) return;
                if (!animal.isValid() || now - offer.at > Uses.WINDOW_NANOS) offers.remove(animal, offer);
                else if (alarmSet(store, animal) && offers.remove(animal, offer) && offer.player != null) activities.collected(offer.player, offer.role);
            });
            var players = store.getExternalData().getWorld().getPlayerRefs();
            if (players.isEmpty()) return;
            store.forEachChunk(query, (chunk, buffer) -> {
                for (int i = 0; i < chunk.size(); i++) {
                    var support = chunk.getComponent(i, StateSupport.getComponentType());
                    for (var player : players) {
                        var ref = player.getReference();
                        if (ref == null || !ref.isValid() || ref.getStore() != store || !support.willInteractWith(ref)) continue;
                        if (COLLECTING.stream().noneMatch(context -> support.hasContextualInteraction(ref, context))) continue;
                        var animal = chunk.getReferenceTo(i);
                        if (!alarmSet(store, animal))
                            offers.put(animal, new Offer(creditable(store, ref, player), chunk.getComponent(i, NPCComponent.getComponentType()).getRoleName(), now));
                    }
                }
            });
        }
        private static boolean alarmSet(Store<EntityStore> store, Ref<EntityStore> animal) {
            var alarms = store.getComponent(animal, AlarmStore.getComponentType());
            return alarms != null && alarms.get(COLLECTED_ALARM).isSet();
        }
    }
}

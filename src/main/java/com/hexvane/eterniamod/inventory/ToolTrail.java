package com.hexvane.eterniamod.inventory;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.server.core.event.events.ecs.DropItemEvent;
import com.hypixel.hytale.server.core.event.events.ecs.InventoryChangeEvent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Leaves a line in the server log whenever a tool or weapon leaves a player, saying what took it, and which tools they
 * carried into each world. A report of lost tools can then be answered from the log. Reads only the live inventory.
 */
final class ToolTrail {
    private record Thrown(String item, long at) {}
    private static final long THROWN_MILLIS = 2000;
    private static final int DETAIL = 400;
    private static final Map<UUID, Map<String, Integer>> CARRIED = new ConcurrentHashMap<>();
    private static final Map<UUID, Thrown> THROWN = new ConcurrentHashMap<>();

    private ToolTrail() {}

    static void install(EterniaModPlugin plugin) {
        plugin.getEntityStoreRegistry().registerSystem(new Throws());
        plugin.getEntityStoreRegistry().registerSystem(new Changes(plugin));
    }

    static void left(UUID player) { CARRIED.remove(player); THROWN.remove(player); }

    /** The player is between worlds and the right inventory is already on them. */
    static void entered(EterniaModPlugin plugin, PlayerRef player, String world, String group, boolean swapped, Holder<EntityStore> holder) {
        var tools = count(holder::getComponent);
        CARRIED.put(player.getUuid(), tools);
        plugin.getLogger().atInfo().log("Tools of %s entering %s (inventory %s%s): %s", player.getUsername(), world, group,
            swapped ? ", swapped" : "", tools);
    }

    /** What is in {@code before} and no longer in {@code after}. */
    static Map<String, Integer> missing(Map<String, Integer> before, Map<String, Integer> after) {
        var gone = new TreeMap<String, Integer>();
        before.forEach((item, amount) -> {
            int lost = amount - after.getOrDefault(item, 0);
            if (lost > 0) gone.put(item, lost);
        });
        return gone;
    }

    private static Map<String, Integer> count(Function<ComponentType<EntityStore, ? extends InventoryComponent>, InventoryComponent> parts) {
        var tools = new TreeMap<String, Integer>();
        for (var type : List.of(InventoryComponent.Hotbar.getComponentType(), InventoryComponent.Storage.getComponentType(),
            InventoryComponent.Backpack.getComponentType(), InventoryComponent.Utility.getComponentType())) {
            var part = parts.apply(type);
            if (part != null) add(tools, part.getInventory());
        }
        return tools;
    }

    private static void add(Map<String, Integer> tools, ItemContainer container) {
        for (short slot = 0; slot < container.getCapacity(); slot++) {
            var stack = container.getItemStack(slot);
            if (ItemStack.isEmpty(stack)) continue;
            var item = stack.getItem();
            if (item.getTool() != null || item.getWeapon() != null) tools.merge(stack.getItemId(), stack.getQuantity(), Integer::sum);
        }
    }

    private static final class Throws extends EntityEventSystem<EntityStore, DropItemEvent.Drop> {
        Throws() { super(DropItemEvent.Drop.class); }
        @Override public Query<EntityStore> getQuery() { return PlayerRef.getComponentType(); }
        @Override public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store,
                                     CommandBuffer<EntityStore> buffer, DropItemEvent.Drop event) {
            THROWN.put(chunk.getComponent(index, PlayerRef.getComponentType()).getUuid(),
                new Thrown(event.getItemStack().getItemId(), System.currentTimeMillis()));
        }
    }

    private static final class Changes extends EntityEventSystem<EntityStore, InventoryChangeEvent> {
        private final EterniaModPlugin plugin;
        Changes(EterniaModPlugin plugin) { super(InventoryChangeEvent.class); this.plugin = plugin; }
        @Override public Query<EntityStore> getQuery() { return PlayerRef.getComponentType(); }
        @Override public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store,
                                     CommandBuffer<EntityStore> buffer, InventoryChangeEvent event) {
            var player = chunk.getComponent(index, PlayerRef.getComponentType());
            var now = count(type -> chunk.getComponent(index, type));
            var before = CARRIED.replace(player.getUuid(), now);
            if (before == null) return;
            var gone = missing(before, now);
            if (gone.isEmpty()) return;
            var thrown = THROWN.get(player.getUuid());
            boolean dropped = thrown != null && gone.containsKey(thrown.item()) && System.currentTimeMillis() - thrown.at() < THROWN_MILLIS;
            var detail = String.valueOf(event.getTransaction());
            plugin.getLogger().atInfo().log("Tools left %s in %s: %s%s. %s", player.getUsername(),
                store.getExternalData().getWorld().getName(), gone, dropped ? " (dropped on the ground)" : "",
                detail.length() > DETAIL ? detail.substring(0, DETAIL) : detail);
        }
    }
}

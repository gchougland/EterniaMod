package com.hexvane.eterniamod.wildland;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.SystemGroup;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.asset.type.attitude.Attitude;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.Damage;
import com.hypixel.hytale.server.core.modules.entity.damage.DamageEventSystem;
import com.hypixel.hytale.server.core.modules.entity.damage.DamageModule;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.role.support.WorldSupport;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Animals and other creatures that do not attack players are safe on land that is not yours: a claim in an adventure
 * world, or a plot in a housing world. The owner and the people they share building with may still hunt there, and
 * monsters can always be fought. Everything is answered from memory on the world thread.
 */
public final class ClaimedAnimals {
    private static final long NOTICE_MILLIS = 2500;
    private static final Map<UUID, Long> NOTICES = new ConcurrentHashMap<>();

    private ClaimedAnimals() {}

    public static void register(EterniaModPlugin plugin) {
        plugin.getEntityStoreRegistry().registerSystem(new Guard(plugin));
    }

    /** Creatures that are hostile to players by default can always be fought; every other one is somebody's animal. */
    static boolean guarded(Attitude towardPlayers) {
        return towardPlayers != Attitude.HOSTILE;
    }

    /** The player behind a hit, including one who shot it; null when no player caused it. */
    static Ref<EntityStore> attacker(Damage damage, CommandBuffer<EntityStore> commands) {
        if (!(damage.getSource() instanceof Damage.EntitySource source)) return null;
        Ref<EntityStore> ref = source.getRef();
        if (ref == null || !ref.isValid() || commands.getComponent(ref, PlayerRef.getComponentType()) == null) return null;
        return ref;
    }

    /** Null when {@code player} may hunt at this column, else what to tell them. */
    static String refusal(EterniaModPlugin plugin, World world, PlayerRef player, Player component, int x, int z) {
        if (WildProtection.covered(plugin, world)) {
            WildLandIndex.Land land = WildLandIndex.at(world.getName(), x, z);
            if (land == null || WildProtection.staff(component, player.getUuid())) return null;
            if (WildAccess.allowed(land, player.getUuid(), () -> plugin.getServices().guilds().standingNow(player.getUuid()), WildPerm.BUILD)) return null;
            return "This animal lives on " + land.ownerName() + "'s land. Ask them to add you as a friend.";
        }
        if (!plugin.getInfrastructure().isHousing(world.getName())) return null;
        var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).findPlotContainingHorizontal(x, z);
        if (plot == null) return null;
        if (com.hexvane.eterniamod.customization.HubBuildMode.canEdit(plugin, player.getUuid(), world, x, z, true)) return null;
        if (com.hexvane.eterniamod.housing.HousingAccess.canNow(plugin, plot, player.getUuid(), "housing.block.break")) return null;
        return "This animal lives on someone else's plot.";
    }

    private static final class Guard extends DamageEventSystem {
        private final EterniaModPlugin plugin;

        Guard(EterniaModPlugin plugin) { this.plugin = plugin; }

        @Override public Query<EntityStore> getQuery() { return WorldSupport.getComponentType(); }

        @Override public SystemGroup<EntityStore> getGroup() { return DamageModule.get().getFilterDamageGroup(); }

        @Override
        public void handle(int index, ArchetypeChunk<EntityStore> chunk, Store<EntityStore> store,
                           CommandBuffer<EntityStore> commands, Damage damage) {
            if (damage.isCancelled()) return;
            Ref<EntityStore> attacker = attacker(damage, commands);
            if (attacker == null) return;
            WorldSupport support = chunk.getComponent(index, WorldSupport.getComponentType());
            if (support == null || !guarded(support.getDefaultPlayerAttitude())) return;
            TransformComponent at = chunk.getComponent(index, TransformComponent.getComponentType());
            if (at == null) return;
            PlayerRef player = commands.getComponent(attacker, PlayerRef.getComponentType());
            String refusal = refusal(plugin, store.getExternalData().getWorld(), player, commands.getComponent(attacker, Player.getComponentType()),
                (int) Math.floor(at.getPosition().x), (int) Math.floor(at.getPosition().z));
            if (refusal == null) return;
            damage.setCancelled(true);
            long now = System.currentTimeMillis();
            Long last = NOTICES.get(player.getUuid());
            if (last != null && now - last < NOTICE_MILLIS) return;
            NOTICES.put(player.getUuid(), now);
            player.sendMessage(Message.raw(refusal));
        }
    }
}

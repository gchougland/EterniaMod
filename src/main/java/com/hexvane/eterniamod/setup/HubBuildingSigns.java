package com.hexvane.eterniamod.setup;

import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.system.DelayedSystem;
import com.hypixel.hytale.server.core.universe.world.ParticleUtil;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import org.joml.Vector3d;

/** Street-facing labels above occupied roofs. Each sign expires if its NPC moves or leaves. */
final class HubBuildingSigns extends DelayedSystem<EntityStore> {
    private final ManagedHubRegistry registry;

    HubBuildingSigns(ManagedHubRegistry registry) {
        super(2f);
        this.registry = registry;
    }

    @Override public void delayedTick(float dt, int systemIndex, Store<EntityStore> store) {
        var world = store.getExternalData().getWorld();
        var players = world.getPlayerRefs();
        if (players.isEmpty()) return;
        for (var npc : registry.activeNpcs(world.getName())) {
            var pose = npc.pose();
            var viewers = new ArrayList<Ref<EntityStore>>();
            for (var player : players) {
                var ref = player.getReference();
                if (ref != null && ref.isValid() && ref.getStore() == store
                    && player.getTransform().getPosition().distanceSquared(pose.x() + 0.5, pose.y(), pose.z() + 0.5) <= 56 * 56)
                    viewers.add(ref);
            }
            if (viewers.isEmpty()) continue;
            int roof = ChunkSectionBlockUtil.columnHeight(world, pose.x(), pose.z());
            if (roof < pose.y() - 1) continue;
            var at = new Vector3d(pose.x() + 0.5, Math.max(roof + 2, pose.y() + 4), pose.z() + 0.5);
            ParticleUtil.spawnParticleEffect(npc.role() + "_BuildingSign", at, viewers, store);
        }
    }
}

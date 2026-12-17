package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.builtin.instances.config.InstanceWorldConfig;
import com.hypixel.hytale.builtin.triggervolumes.TriggerVolumesPlugin;
import com.hypixel.hytale.builtin.triggervolumes.effect.SignalTag;
import com.hypixel.hytale.builtin.triggervolumes.effect.TriggerEventType;
import com.hypixel.hytale.builtin.triggervolumes.manager.TriggerVolumeManager;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.system.DelayedSystem;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;

/** Reconcile the temple host's power step with the gate after a missed repair signal or instance reload. */
public final class ForgottenTempleGate extends DelayedSystem<EntityStore> {
    // The vanilla gate volume places its fence one block below its origin.
    private static final String GATE_VOLUME = "50b2f1ad-bc5f-408a-9f38-12c5caee08b3";
    private static final List<SignalTag> POWER_ON = List.of(new SignalTag("GoblinLabPower", "On"));

    public ForgottenTempleGate() { super(2f); }

    @Override public void delayedTick(float dt, int systemIndex, Store<EntityStore> store) {
        var world = store.getExternalData().getWorld();
        var config = InstanceWorldConfig.get(world.getWorldConfig());
        if (config == null || !"Forgotten_Temple_Goblins".equals(config.getInstanceName())) return;
        if (!com.hexvane.eterniamod.goblins.GoblinCampaign.ready(world)) return;
        if (com.hexvane.eterniamod.goblins.GoblinCampaign.level(world, com.hexvane.eterniamod.goblins.GoblinProgress.POWER) < 1) return;
        var manager = store.getResource(TriggerVolumesPlugin.get().getManagerResourceType());
        var gate = manager.getVolume(GATE_VOLUME);
        if (gate == null || !gate.isEnabled()) return;
        var pos = gate.getPosition();
        var block = ChunkSectionBlockUtil.blockType(world, (int)Math.floor(pos.x), (int)Math.floor(pos.y)-1, (int)Math.floor(pos.z));
        if (block == null || !"Spawn_Temple_Goblin_Fence".equals(block.getId())) return;
        manager.enqueueVolumeEvent(TriggerEventType.SIGNAL_RECEIVED, null, TriggerVolumeManager.ENVIRONMENT_ACTOR_UUID,
            GATE_VOLUME, POWER_ON);
    }
}

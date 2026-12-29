package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.activities.ActivityXp.Creature;
import com.hexvane.eterniamod.domain.SeasonService;
import com.hexvane.eterniamod.localplayground.LocalPlayground;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.RootInteraction;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import com.hypixel.hytale.server.npc.NPCPlugin;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import java.util.*;
import org.joml.Vector3d;
import com.hypixel.hytale.builtin.instances.InstancesPlugin;
import com.hypixel.hytale.math.vector.Transform;
import com.hypixel.hytale.server.core.universe.Universe;
import org.joml.Vector3i;

/** Checks the season activity assets, the creature lists and the fish trap against the real game in the disposable world. */
public final class NativeSeasonActivitySmoke {
    private NativeSeasonActivitySmoke() {}

    public static void run(EterniaModPlugin plugin) throws Exception {
        uses("Coop_Chicken", null, EterniaUseCoop.class);
        for (String state : List.of("StageFinal", "Baited_StageFinal")) uses(ActivityXp.FISH_TRAP, state, EterniaHarvestCrop.class);

        var world = LocalPlayground.createFlatWorld("eternia_season_smoke").join();
        world.getChunkStore().getChunkSectionReferenceAsync(0, 0, 0, GetChunkFlags.SET_TICKING).join();
        var dungeon = InstancesPlugin.get().spawnInstance("Forgotten_Temple_Goblins", Universe.get().getDefaultWorld(), new Transform()).join();
        var activities = ActivityBootstrap.active();
        if (!activities.killsEnabled(dungeon)) throw new AssertionError("Enemies in a dungeon must count");
        if (activities.enabled(dungeon)) throw new AssertionError("Ore and crops in a dungeon must not count");
        if (activities.dungeon(world)) throw new AssertionError("An ordinary world is not a dungeon");
        var expected = new LinkedHashMap<String, Creature>();
        for (String role : List.of("Skeleton_Fighter", "Spider", "Wolf_Black", "Scarak_Defender", "Goblin_Scrapper", "Trork_Warrior", "Piranha", "Chicken_Undead", "Void_Tentacle", "Dungeon_Skeleton_Sand_Soldier")) expected.put(role, Creature.HOSTILE);
        for (String role : List.of("Cow", "Chicken", "Tamed_Cow", "Sparrow", "Bat", "Frog_Blue", "Salmon", "Deer_Stag", "Kweebec_Sapling", "Klops_Merchant", "Snail_Frost", "Horse_Skeleton", "Risen_Knight")) expected.put(role, Creature.PEACEFUL);
        for (String role : List.of("Yeti", "Goblin_Glutton", "Trork_Chieftain", "Golem_Firesteel")) expected.put(role, Creature.ELITE);
        expected.put("Dungeon_Scarak_Broodmother", Creature.BOSS); expected.put("Goblin_Gobliterator_Phase1", Creature.PHASE);
        var kinds = CreatureKinds.load(ActivityBootstrap.class.getClassLoader());
        PropWork.world(world, () -> {
            var npcs = NPCPlugin.get(); var store = world.getEntityStore().getStore();
            for (var entry : expected.entrySet()) {
                var spawned = npcs.spawnEntity(store, npcs.getIndex(entry.getKey()), new Vector3d(8.5, 3, 8.5), new Rotation3f(0, 0, 0), null, (npc, holder, accessor) -> {}, null);
                if (spawned == null) throw new AssertionError("Could not spawn " + entry.getKey());
                var kind = kinds.of(store, spawned.first(), store.getComponent(spawned.first(), NPCComponent.getComponentType()));
                if (kind != entry.getValue()) throw new AssertionError(entry.getKey() + " counted as " + kind + ", expected " + entry.getValue());
                store.removeEntity(spawned.first(), RemoveReason.REMOVE);
            }
            // Every skeleton the game can spawn must reach the skeleton quests, whatever it is worth.
            int skeletons = 0;
            for (String role : npcs.getRoleTemplateNames(true)) {
                if (!role.contains("Skeleton") && !role.startsWith("Risen_")) continue;
                skeletons++;
                if (ActivityXp.of(SeasonService.ActivityKind.KILL, role, Creature.PEACEFUL, Map.of(), Set.of()) == null) throw new AssertionError(role + " is not reported");
            }
            if (skeletons < 100) throw new AssertionError("Only " + skeletons + " skeletons found");
            return null;
        });

        var actor = UUID.randomUUID();
        plugin.getRuntime().welcome(actor, "TrapTester");
        var quest = new SeasonService.Quest("eternia:trap_smoke", SeasonService.ActivityKind.FISH_TRAP, SeasonService.ObjectiveKind.COUNT, Set.of(ActivityXp.FISH_TRAP), 9, 10, 0L,
            SeasonService.Cadence.DAILY, "Traps", "Empty nine traps.");
        var pass = new SeasonService.Definition("eternia:trap_smoke_pass", "Traps", List.of(1000L), List.of(), List.of(quest));
        plugin.getServices().seasons().register(pass); plugin.getServices().seasons().select(actor, pass.id());
        PropWork.world(world, () -> {
            int x = 4;
            for (String state : List.of("StageFinal", "Baited_StageFinal")) {
                var pos = new Vector3i(x += 3, 2, 4);
                ChunkSectionBlockUtil.setBlock(world, pos.x, pos.y, pos.z, BlockType.getAssetMap().getAsset(ActivityXp.FISH_TRAP).getBlockForState(state), 0);
                if (!EterniaHarvestCrop.harvest(world, world.getEntityStore().getStore(), null, pos, actor)) throw new AssertionError("The trap did not empty: " + state);
                // The same moment again: still the same catch.
                EterniaHarvestCrop.harvest(world, world.getEntityStore().getStore(), null, pos, actor);
            }
            return null;
        });
        PropWork.world(world, () -> {
            for (int x : new int[]{7, 10})
                if (EterniaHarvestCrop.harvest(world, world.getEntityStore().getStore(), null, new Vector3i(x, 2, 4), actor)) throw new AssertionError("An empty trap was emptied again");
            return null;
        });
        Thread.sleep(3000);
        for (int attempt = 0; attempt < 100; attempt++) {
            var progress = plugin.getServices().seasons().quests(actor, pass.id()).getFirst();
            if (progress.count() > 2) throw new AssertionError("Two catches counted " + progress.count() + " times");
            if (progress.count() == 2) { plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SEASON_ACTIVITIES_PASS: %d creatures, two fish traps", expected.size()); return; }
            Thread.sleep(100);
        }
        throw new AssertionError("Emptied fish traps were not counted");
    }

    private static void uses(String item, String state, Class<? extends Interaction> type) {
        var block = BlockType.getAssetMap().getAsset(item); if (state != null) block = block.getBlockForState(state);
        var root = RootInteraction.getAssetMap().getAsset(block.getInteractions().get(InteractionType.Use));
        if (Arrays.stream(root.getInteractionIds()).noneMatch(id -> type.isInstance(Interaction.getAssetMap().getAsset(id)))) throw new AssertionError(block.getId() + " does not use " + type.getSimpleName());
    }
}

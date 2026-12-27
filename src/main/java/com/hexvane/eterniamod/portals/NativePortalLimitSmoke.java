package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.PortalService;
import com.hexvane.eterniamod.housing.HousingInfrastructure;
import com.hexvane.eterniamod.localplayground.LocalPlayground;
import com.hexvane.eterniamod.memories.PersonalMemoriesCondition;
import com.hexvane.eterniamod.placement.PropWork;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.modules.block.BlockEntity;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.modules.interaction.components.PlacedByInteractionComponent;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockComponentSection;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import com.hypixel.hytale.server.core.util.FillerBlockUtil;
import java.util.*;

/** Opt-in acceptance on the real engine: the pad's own checks are the ones loaded, and each player has their own limit in each world. */
public final class NativePortalLimitSmoke {
    private NativePortalLimitSmoke() {}

    public static void run(EterniaModPlugin plugin) throws Exception {
        var assets = Interaction.getAssetMap();
        check(assets.getAsset("Teleporter_Place") instanceof PortalPlacement.AdventureOnly, "Teleporter_Place does not check the world");
        check(assets.getAsset("Teleporter_Try_Place") instanceof PortalPlacement.Limit, "Teleporter_Try_Place still uses the shared count");
        var limits = new TreeSet<Integer>(); int memories = 0;
        for (var entry : assets.getAssetMap().entrySet()) {
            if (!entry.getKey().contains("Teleporter_Place")) continue;
            if (entry.getValue() instanceof PortalPlacement.Limit limit) limits.add(limit.value());
            if (entry.getValue() instanceof PersonalMemoriesCondition) memories++;
        }
        check(memories == 1 && limits.equals(new TreeSet<>(List.of(2, 3, 4, 6, 8))), "the limits by memories are " + limits + " from " + memories + " checks");

        World first = LocalPlayground.createFlatWorld("smoke_pads_one").join(), second = LocalPlayground.createFlatWorld("smoke_pads_two").join();
        var infra = plugin.getInfrastructure();
        check(!PortalPlacement.allowedIn(first), "a world with no role allows teleporters");
        infra.saveWorld(infra.snapshot().revision(), first.getName(), new HousingInfrastructure.WorldPlan("housing", List.of(), List.of(), null));
        check(!PortalPlacement.allowedIn(first), "a housing world allows teleporters");
        for (World w : List.of(first, second)) {
            infra.saveWorld(infra.snapshot().revision(), w.getName(), new HousingInfrastructure.WorldPlan("adventure", List.of(), List.of(), null));
            check(PortalPlacement.allowedIn(w), "an adventure world refuses teleporters");
            w.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunk(0, 0), GetChunkFlags.SET_TICKING).join();
            w.getChunkStore().getChunkSectionReferenceAsync(0, 0, 0, GetChunkFlags.SET_TICKING).join();
        }
        UUID aria = UUID.randomUUID(), bram = UUID.randomUUID();
        for (UUID id : List.of(aria, bram)) plugin.getServices().accounts().recordAuthenticatedLogin(id, "pads-" + id.toString().substring(0, 8));
        // Checked in the same world task as the placement, so before the pad can have been saved.
        PropWork.world(first, () -> {
            check(PortalPlacement.underLimit(first, aria, 2), "a new player is already at the limit");
            place(first, 4, aria);
            check(PortalPlacement.underLimit(first, aria, 2), "one pad reached a limit of two");
            place(first, 12, aria);
            check(!PortalPlacement.underLimit(first, aria, 2), "a third pad could go down before the second was saved");
            check(PortalPlacement.underLimit(first, bram, 2), "one player's pads used up another player's limit");
            check(PortalPlacement.underLimit(first, aria, 3), "more memories did not raise the limit");
            place(first, 20, bram);
            return null;
        });
        check(PortalPlacement.underLimit(second, aria, 1), "pads in one adventure world count in another");
        for (int i = 0; i < 60 && plugin.getServices().portals().inWorld(first.getName()).size() < 3; i++) Thread.sleep(100);
        var saved = plugin.getServices().portals().inWorld(first.getName());
        check(saved.size() == 3, "expected 3 saved pads, found " + saved.size());
        // What a restart reads back.
        var again = new PortalIndex(plugin.getServices()); again.loaded(plugin.getServices().portals().all());
        check(again.count(aria, first.getName()) == 2 && again.count(bram, first.getName()) == 1 && again.count(aria, second.getName()) == 0, "the counts did not come back from storage");

        PropWork.world(first, () -> {
            var chunks = first.getChunkStore(); var section = chunks.getChunkSectionReferenceAtBlock(4, 2, 8);
            BlockOperations.setBlock(chunks, section, 4, 2, 8, 0, BlockType.EMPTY, 0, FillerBlockUtil.NO_FILLER, 0);
            return null;
        });
        for (int i = 0; i < 60 && !PortalPlacement.underLimit(first, aria, 2); i++) Thread.sleep(100);
        check(PortalPlacement.underLimit(first, aria, 2), "breaking a pad did not free its place");
        String broken = PortalService.id(first.getName(), 4, 2, 8);
        for (int i = 0; i < 60 && plugin.getServices().portals().find(broken).isPresent(); i++) Thread.sleep(100);
        check(plugin.getServices().portals().find(broken).isEmpty(), "a broken pad stayed saved");
        plugin.getLogger().atInfo().log("ETERNIA_PORTAL_LIMIT_PASS");
    }

    private static void place(World world, int x, UUID owner) {
        var chunks = world.getChunkStore(); var store = chunks.getStore();
        var section = chunks.getChunkSectionReferenceAtBlock(x, 2, 8);
        var type = BlockType.getAssetMap().getAsset(PortalBootstrap.BLOCK);
        BlockOperations.setBlock(chunks, section, x, 2, 8, BlockType.getAssetMap().getIndex(PortalBootstrap.BLOCK), type, 0, FillerBlockUtil.NO_FILLER, 0);
        var ref = BlockModule.getBlockEntity(store, section, x, 2, 8);
        if (ref == null) {
            BlockEntity.setBlockEntity(store, section, store.getComponent(section, BlockComponentSection.getComponentType()), x, 2, 8, type, 0, type.getBlockEntity().clone());
            ref = BlockModule.getBlockEntity(store, section, x, 2, 8);
        }
        store.putComponent(ref, PlacedByInteractionComponent.getComponentType(), new PlacedByInteractionComponent(owner));
    }

    private static void check(boolean ok, String failure) { if (!ok) throw new AssertionError(failure); }
}

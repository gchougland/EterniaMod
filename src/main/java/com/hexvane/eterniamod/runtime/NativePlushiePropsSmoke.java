package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModConstants;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.placement.PropPackageCommit;
import com.hexvane.eterniamod.placement.PropPlacementCommit;
import com.hexvane.eterniamod.placement.PropPlacementValidator;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.joml.Vector3i;

/** Buys, places and packs every plushie and treasure decoration, and sets the hot spring into the ground. */
final class NativePlushiePropsSmoke {
    private static final List<String> PROPS = List.of("bat_plushie_chair", "goblin_plushie_chair", "kweebec_plushie_chair",
        "penguin_plushie_chair", "harvest_trophy_chair", "bat_plushie_shelf", "goblin_plushie_shelf", "kweebec_plushie_shelf",
        "penguin_plushie_shelf", "harvest_trophy_shelf", "plushie_adventure", "plushie_bed", "plushie_bookcase",
        "plushie_collector", "plushie_display_desk_1", "plushie_display_desk_2", "plushie_picnic", "treasure_talk", "plushie_hot_spring");
    private static final String POND = "plushie_hot_spring";
    private static final int SURFACE = 1;

    private final EterniaModPlugin plugin;
    private final World world;
    private final UUID actor = UUID.randomUUID();
    private HubPlotManager manager;
    private HubPlotRecord plot;

    private NativePlushiePropsSmoke(EterniaModPlugin plugin, World world) { this.plugin = plugin; this.world = world; }

    static void run(EterniaModPlugin plugin, World world) throws Exception { new NativePlushiePropsSmoke(plugin, world).run(); }

    private void run() throws Exception {
        plugin.getRuntime().welcome(actor, "PropTester");
        var premium = plugin.getServices().premium();
        premium.creditLocalExample(actor, 5000, "local-playground:plushie-props:" + actor);
        var property = PropWork.world(world, () -> plugin.getClaims().submitRectangle(world, actor, new PlotRect(8, 8, 24, 24),
            0, HousingRules.Scope.PUBLIC, false, UUID.randomUUID())).join();
        manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin));
        plot = PropWork.world(world, () -> manager.getPlot(property));
        ground("Soil_Sand");
        var anchor = new Vector3i(20, SURFACE + 1, 20);
        var untouched = cells();
        for (String id : PROPS) {
            var item = premium.listed().stream().filter(i -> i.id().equals("eternia:store/" + id)).findFirst().orElseThrow();
            premium.purchase(actor, item.id(), item.revision(), item.price(), id);
            for (Rotation yaw : Rotation.values()) {
                var placed = place(id, anchor, yaw);
                if (cells().equals(untouched) && !entityOnly(id)) throw new AssertionError(id + " placed nothing at " + yaw);
                pack(placed);
                same(untouched, id + " at " + yaw);
            }
        }
        plugin.getLogger().atInfo().log("ETERNIA_PLUSHIE_PROPS_PASS");
        pond(anchor);
    }

    private static boolean entityOnly(String id) { return id.equals("plushie_picnic") || id.equals("treasure_talk"); }

    private void pond(Vector3i anchor) throws Exception {
        // Grass standing on the land goes while the pond is there, and comes back with the ground.
        set(anchor.x, SURFACE + 1, anchor.z, "Plant_Grass_Lush_Short");
        set(anchor.x + 5, SURFACE + 1, anchor.z, "Plant_Grass_Lush_Short");
        var meadow = cells();
        var pond = place(POND, anchor, Rotation.None);
        awake(() -> {
            int water = 0;
            for (int x = 8; x < 32; x++) for (int z = 8; z < 32; z++) {
                if (fluid(x, SURFACE, z) != 0) water++;
                if (fluid(x, SURFACE + 1, z) != 0) throw new AssertionError("Water above the ground at " + x + " " + z);
            }
            if (water != 46) throw new AssertionError("Expected 46 water blocks level with the ground, found " + water);
            if (id(anchor.x + 5, SURFACE + 1, anchor.z).startsWith("Plant_")) throw new AssertionError("Grass was left hanging over the pond");
            if (!id(anchor.x + 8, SURFACE, anchor.z).equals("Soil_Sand")) throw new AssertionError("The ground beside the pond changed");
            return null;
        });
        // Awake land, so the water has time to flow if it can.
        for (int i = 0; i < 30; i++) { awake(() -> null); Thread.sleep(100); }
        int settled = awake(() -> {
            int water = 0;
            for (int x = 8; x < 32; x++) for (int z = 8; z < 32; z++) for (int y = 0; y < 6; y++) if (fluid(x, y, z) != 0) water++;
            return water;
        });
        if (settled != 46) throw new AssertionError("The pond leaked: " + settled + " water blocks");
        // A chair may not be put inside the pond's rim, and the pond may not go over a house, a chair or a picnic.
        refused("bat_plushie_chair", new Vector3i(anchor).add(5, 0, 0).sub(0, 1, 0));
        pack(pond);
        same(meadow, "the pond");
        for (String blocker : List.of("bat_plushie_chair", "plushie_picnic")) {
            var other = place(blocker, new Vector3i(anchor).add(3, 0, 3), Rotation.None);
            refused(POND, anchor);
            pack(other);
        }
        for (String built : List.of("Rock_Stone_Brick", "Wood_Oak_Trunk")) {
            String old = awake(() -> id(anchor.x + 2, SURFACE, anchor.z + 2));
            set(anchor.x + 2, SURFACE, anchor.z + 2, built);
            refused(POND, anchor);
            set(anchor.x + 2, SURFACE, anchor.z + 2, old);
        }
        // Set into bare stone, packed, then set into sand: its own stone floor must still be whole.
        ground("Rock_Stone");
        pack(place(POND, anchor, Rotation.Ninety));
        ground("Soil_Sand");
        var again = place(POND, anchor, Rotation.Ninety);
        awake(() -> {
            int stone = 0;
            for (int x = 8; x < 32; x++) for (int z = 8; z < 32; z++) if (id(x, 0, z).startsWith("Rock_Stone")) stone++;
            if (stone != 101) throw new AssertionError("The pond floor has " + stone + " stone blocks, not 101");
            return null;
        });
        pack(again);
        plugin.getLogger().atInfo().log("ETERNIA_SUNKEN_POND_PASS");
    }

    private void refused(String id, Vector3i anchor) throws Exception {
        var def = plugin.getPropCatalog().get(id);
        String reason = awake(() -> PropPlacementValidator.geometry(world, plot, sign(anchor), Rotation.None, def));
        if (!"blocked".equals(reason)) throw new AssertionError(id + " should be blocked, got " + reason);
    }

    private static Vector3i sign(Vector3i anchor) {
        return new Vector3i(anchor).add(0, EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR, 0);
    }

    private UUID place(String id, Vector3i anchor, Rotation yaw) throws Exception {
        var def = plugin.getPropCatalog().get(id);
        var packed = plugin.getServices().provenance().ownedInstances(Owner.player(actor)).stream()
            .filter(i -> i.contentId().equals("eternia:prop/" + id) && i.state().equals("PACKED")).map(i -> i.id()).findFirst().orElse(null);
        return PropPlacementCommit.placeOnPlot(plugin, world, manager, plot, PropWork.world(world, plot::snapshot), actor, def,
            def.resolvePrefabAnchorWorld(sign(anchor), yaw), yaw, PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath()),
            Owner.player(actor), packed, () -> {
                String refusal = PropPlacementValidator.geometry(world, plot, sign(anchor), yaw, def);
                if (refusal != null) throw new AssertionError(id + " " + yaw + ": " + refusal);
            }).join();
    }

    private void pack(UUID instance) throws Exception {
        var prop = awake(() -> plot.getProps().stream().filter(p -> instance.equals(p.getInstanceId())).findFirst().orElseThrow());
        PropPackageCommit.packOnPlot(plugin, world, manager, plot, PropWork.world(world, plot::snapshot), actor, prop, () -> {}, custody -> false).join();
    }

    private void set(int x, int y, int z, String block) throws Exception {
        awake(() -> {
            if (!ChunkSectionBlockUtil.setBlockByKey(world, x, y, z, block, 0)) throw new AssertionError("Could not set " + block);
            return null;
        });
    }

    private void ground(String block) throws Exception {
        awake(() -> {
            for (int x = 8; x < 32; x++) for (int z = 8; z < 32; z++) for (int y = 0; y <= SURFACE; y++)
                if (!block.equals(id(x, y, z)) && !ChunkSectionBlockUtil.setBlockByKey(world, x, y, z, block, 0)) throw new AssertionError("Could not lay " + block);
            return null;
        });
    }

    /** The land is as it was before, down to every block, turn and drop of water. */
    private void same(List<Integer> before, String what) throws Exception {
        var after = cells();
        for (int i = 0; i < before.size(); i++) if (!before.get(i).equals(after.get(i))) {
            int cell = i / 4;
            var assets = com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.getAssetMap();
            throw new AssertionError("Land not put back after " + what + " at " + (8 + cell / 168) + " " + cell % 7 + " " + (8 + cell / 7 % 24)
                + ": field " + i % 4 + " " + before.get(i) + " became " + after.get(i) + (i % 4 == 0 ? " " + assets.getAsset(before.get(i)).getId() + " " + assets.getAsset(after.get(i)).getId() : ""));
        }
    }

    /** The test world has no players, so its land is loaded and set ticking before each look at it. */
    private <T> T awake(java.util.function.Supplier<T> work) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            world.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunkFromBlock(20, 20), GetChunkFlags.SET_TICKING).join();
            world.getChunkStore().getChunkSectionReferenceAsync(0, 0, 0, GetChunkFlags.SET_TICKING).join();
            var seen = PropWork.world(world, () -> ChunkSectionBlockUtil.sectionRefAt(world, 20, SURFACE, 20) == null
                ? null : java.util.Optional.ofNullable(work.get()));
            if (seen != null) return seen.orElse(null);
            Thread.sleep(50);
        }
        throw new AssertionError("The test land would not stay loaded");
    }

    private String id(int x, int y, int z) { return ChunkSectionBlockUtil.blockType(world, x, y, z).getId(); }

    private int fluid(int x, int y, int z) {
        var section = ChunkSectionBlockUtil.sectionRefAt(world, x, y, z);
        var fluids = section.getStore().getComponent(section, FluidSection.getComponentType());
        return fluids == null ? 0 : fluids.getFluidId(x, y, z);
    }

    private List<Integer> cells() throws Exception {
        return awake(() -> {
            var out = new ArrayList<Integer>();
            for (int x = 8; x < 32; x++) for (int z = 8; z < 32; z++) for (int y = 0; y < 7; y++) {
                out.add(ChunkSectionBlockUtil.blockId(world, x, y, z));
                out.add(ChunkSectionBlockUtil.filler(world, x, y, z));
                out.add(ChunkSectionBlockUtil.rotationIndex(world, x, y, z));
                out.add(fluid(x, y, z));
            }
            return out;
        });
    }
}

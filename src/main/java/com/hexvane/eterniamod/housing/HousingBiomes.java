package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.builtin.hytalegenerator.plugin.HandleProvider;
import com.hypixel.hytale.builtin.worldgen.HytaleAssetsWorldGenProvider;
import com.hypixel.hytale.builtin.worldgen.chunk.ChunkGenerator;
import com.hypixel.hytale.server.core.asset.type.environment.config.Environment;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Which hexes of a housing world may be claimed, by the environment of the land under them.
 *
 * <p>The river world (World Gen V2 structure {@code Eternia_Housing}) takes the biome at each hex centre and keeps both
 * river environments wild. The housing lands (World Gen V1 config {@code Eternia_Housing_Lands}) allow only their plains:
 * the centre, a point just inside each corner and a grid across the hex must all be plains, so no hex reaches into
 * mountains, beach, sea or a river. The lands ask their generator, so land that is not loaded yet answers the same as
 * loaded land; the river world reads the loaded chunks.
 */
public final class HousingBiomes {
    // Both generators give every height of a column its environment (the river world's Base framework sits here,
    // the lands have no caves), so a fixed layer also works after leveling.
    static final int SAMPLE_Y = 100;
    static final String LANDS_CONFIG = "Eternia_Housing_Lands";
    // Corner samples sit this share of the way from the centre, a couple of blocks inside the hex.
    static final double CORNER_REACH = 0.9;
    // Grid spacing inside a hex: well under the narrowest river band, so a river cannot slip between samples.
    static final int GRID_STEP = 6;

    enum Kind {
        RIVER(Set.of("Env_Zone1_Plains", "Env_Zone1_Caves_Plains"), false),
        LANDS(Set.of("Env_Eternia_Housing_Plains"), true);

        final Set<String> claimable;
        final boolean whole;

        Kind(Set<String> claimable, boolean whole) {
            this.claimable = claimable;
            this.whole = whole;
        }
    }

    private HousingBiomes() {}

    static Kind kind(World world) {
        var provider = world.getWorldConfig().getWorldGenProvider();
        if (provider instanceof HandleProvider handle && "Eternia_Housing".equals(handle.getWorldStructureName())) return Kind.RIVER;
        if (provider instanceof HytaleAssetsWorldGenProvider assets && LANDS_CONFIG.equals(assets.getConfig())) return Kind.LANDS;
        return null;
    }

    static boolean applies(World world) {
        return kind(world) != null;
    }

    /**
     * Block columns sampled for one hex: its centre, then (when {@code whole}) a point just inside each corner and a
     * grid across the hex.
     */
    static List<int[]> samplePoints(HexLattice lattice, HexCoord cell, boolean whole) {
        double cx = lattice.centerX(cell), cz = lattice.centerZ(cell);
        var points = new ArrayList<int[]>();
        points.add(new int[] {(int) Math.floor(cx), (int) Math.floor(cz)});
        if (whole) {
            for (double[] corner : lattice.corners(cell)) {
                points.add(new int[] {
                    (int) Math.floor(cx + (corner[0] - cx) * CORNER_REACH),
                    (int) Math.floor(cz + (corner[1] - cz) * CORNER_REACH)});
            }
            var bounds = lattice.bounds(cell);
            for (int z = bounds.z() + GRID_STEP / 2; z < bounds.z() + bounds.depth(); z += GRID_STEP)
                for (int x = bounds.x() + GRID_STEP / 2; x < bounds.x() + bounds.width(); x += GRID_STEP)
                    if (lattice.contains(cell, x, z)) points.add(new int[] {x, z});
        }
        return points;
    }

    public static HexClaimRules.Reason refusal(World world, HexLattice lattice, Collection<HexCoord> cells) {
        Kind kind = kind(world);
        if (kind == null) return null;
        boolean loading = false;
        var generator = kind == Kind.LANDS ? world.getChunkStore().getGenerator() : null;
        int seed = (int) world.getWorldConfig().getSeed();
        for (HexCoord cell : cells) {
            for (int[] point : samplePoints(lattice, cell, kind.whole)) {
                int id = generator instanceof ChunkGenerator lands
                    ? generated(lands, seed, point[0], point[1])
                    : ChunkSectionBlockUtil.environmentId(world, point[0], SAMPLE_Y, point[1]);
                var environment = id == Environment.UNKNOWN_ID ? null : Environment.getAssetMap().getAsset(id);
                if (environment == null) {
                    loading = true;
                    continue;
                }
                if (!kind.claimable.contains(environment.getId())) return HexClaimRules.Reason.WILDERNESS;
            }
        }
        return loading ? HexClaimRules.Reason.BIOME_LOADING : null;
    }

    /**
     * The environment the lands generator gives a column, exactly as it writes it into a new chunk. Answers for land
     * nobody has loaded yet, so the claim map and the claim agree before the ground loads. Thread safe.
     */
    static int generated(ChunkGenerator generator, int seed, int x, int z) {
        return generator.getZoneBiomeResultAt(seed, x, z).getBiome().getEnvironmentContainer().getEnvironmentAt(seed, x, z);
    }

    /** Remembers each hexagon's answer. In the lands every hexagon is known; in the river world unloaded land counts as allowed and is checked when the claim loads it. */
    public static java.util.function.Predicate<HexCoord> preview(World world, HexLattice lattice) {
        if (!applies(world)) return ignored -> true;
        var eligibility = new java.util.HashMap<HexCoord, Boolean>();
        return cell -> eligibility.computeIfAbsent(cell, c ->
            refusal(world, lattice, java.util.List.of(c)) != HexClaimRules.Reason.WILDERNESS);
    }
}

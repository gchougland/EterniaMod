package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.builtin.hytalegenerator.plugin.HandleProvider;
import com.hypixel.hytale.builtin.worldgen.HytaleAssetsWorldGenProvider;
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
 * the centre and a point just inside each corner must all be plains, so no hex reaches into mountains, beach or sea.
 */
public final class HousingBiomes {
    // Both generators give every height of a column its environment (the river world's Base framework sits here,
    // the lands have no caves), so a fixed layer also works after leveling.
    static final int SAMPLE_Y = 100;
    static final String LANDS_CONFIG = "Eternia_Housing_Lands";
    // Corner samples sit this share of the way from the centre, a couple of blocks inside the hex.
    static final double CORNER_REACH = 0.9;

    enum Kind {
        RIVER(Set.of("Env_Zone1_Plains", "Env_Zone1_Caves_Plains"), false),
        LANDS(Set.of("Env_Eternia_Housing_Plains"), true);

        final Set<String> claimable;
        final boolean corners;

        Kind(Set<String> claimable, boolean corners) {
            this.claimable = claimable;
            this.corners = corners;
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

    /** Block columns sampled for one hex: its centre, then (when {@code corners}) a point just inside each corner. */
    static List<int[]> samplePoints(HexLattice lattice, HexCoord cell, boolean corners) {
        double cx = lattice.centerX(cell), cz = lattice.centerZ(cell);
        var points = new ArrayList<int[]>(corners ? 7 : 1);
        points.add(new int[] {(int) Math.floor(cx), (int) Math.floor(cz)});
        if (corners) {
            for (double[] corner : lattice.corners(cell)) {
                points.add(new int[] {
                    (int) Math.floor(cx + (corner[0] - cx) * CORNER_REACH),
                    (int) Math.floor(cz + (corner[1] - cz) * CORNER_REACH)});
            }
        }
        return points;
    }

    public static HexClaimRules.Reason refusal(World world, HexLattice lattice, Collection<HexCoord> cells) {
        Kind kind = kind(world);
        if (kind == null) return null;
        boolean loading = false;
        for (HexCoord cell : cells) {
            for (int[] point : samplePoints(lattice, cell, kind.corners)) {
                int id = ChunkSectionBlockUtil.environmentId(world, point[0], SAMPLE_Y, point[1]);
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

    /** Used for one destination search on the world thread. Distant land is checked when the claim loads it. */
    public static java.util.function.Predicate<HexCoord> preview(World world, HexLattice lattice) {
        if (!applies(world)) return ignored -> true;
        var eligibility = new java.util.HashMap<HexCoord, Boolean>();
        return cell -> eligibility.computeIfAbsent(cell, c ->
            refusal(world, lattice, java.util.List.of(c)) != HexClaimRules.Reason.WILDERNESS);
    }
}

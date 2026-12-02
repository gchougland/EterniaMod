package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.builtin.hytalegenerator.plugin.HandleProvider;
import com.hypixel.hytale.server.core.asset.type.environment.config.Environment;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.Collection;

/** A hex takes the biome at its centre. Both river environments stay wilderness. */
public final class HousingBiomes {
    // The housing generator's Base framework height. Sampling a fixed layer also works after leveling.
    static final int SAMPLE_Y = 100;

    private HousingBiomes() {}

    static boolean applies(World world) {
        return world.getWorldConfig().getWorldGenProvider() instanceof HandleProvider provider
            && "Eternia_Housing".equals(provider.getWorldStructureName());
    }

    public static HexClaimRules.Reason refusal(World world, HexLattice lattice, Collection<HexCoord> cells) {
        if (!applies(world)) return null;
        for (HexCoord cell : cells) {
            int x = (int) Math.floor(lattice.centerX(cell));
            int z = (int) Math.floor(lattice.centerZ(cell));
            int id = ChunkSectionBlockUtil.environmentId(world, x, SAMPLE_Y, z);
            if (id == Environment.UNKNOWN_ID) return HexClaimRules.Reason.BIOME_LOADING;
            var environment = Environment.getAssetMap().getAsset(id);
            if (environment == null) return HexClaimRules.Reason.BIOME_LOADING;
            if (!"Env_Zone1_Plains".equals(environment.getId()) && !"Env_Zone1_Caves_Plains".equals(environment.getId()))
                return HexClaimRules.Reason.WILDERNESS;
        }
        return null;
    }
}

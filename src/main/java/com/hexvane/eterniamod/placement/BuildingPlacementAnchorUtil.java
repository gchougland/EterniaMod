package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.EterniaModConstants;
import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.BlockPosition;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.universe.world.World;
import javax.annotation.Nonnull;
import org.joml.Vector3i;

public final class BuildingPlacementAnchorUtil {
    private BuildingPlacementAnchorUtil() {}

    @Nonnull
    public static Vector3i pickAnchor(@Nonnull World world, @Nonnull BlockPosition tb) {
        int surfaceY = tb.y;
        BlockType target = ChunkSectionBlockUtil.blockType(world, tb.x, surfaceY, tb.z);
        while (target != null && TerraformBlocks.isKeptGrass(target.getId())) {
            target = ChunkSectionBlockUtil.blockType(world, tb.x, --surfaceY, tb.z);
        }
        Vector3i above = new Vector3i(tb.x, surfaceY + 1, tb.z);
        Vector3i picked;
        if (isReplaceable(world, above.x, above.y, above.z)) {
            picked = above;
        } else {
            Vector3i on = new Vector3i(tb.x, surfaceY, tb.z);
            if (isReplaceable(world, on.x, on.y, on.z)) {
                picked = on;
            } else {
                picked = above;
            }
        }
        return new Vector3i(
            picked.x,
            picked.y + EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR,
            picked.z
        );
    }

    private static boolean isReplaceable(@Nonnull World world, int x, int y, int z) {
        BlockType t = ChunkSectionBlockUtil.blockType(world, x, y, z);
        return t == null || t.getMaterial() == BlockMaterial.Empty;
    }
}

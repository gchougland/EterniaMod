package com.hexvane.eterniamod.prefab;

import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.assetstore.map.BlockTypeAssetMap;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.world.SetBlockSettings;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.util.FillerBlockUtil;
import javax.annotation.Nonnull;
import org.joml.Vector3i;

/** Prefab paste for props: solids only, no terrain carving. */
public final class PropPrefabOps {
    private static final int PLACE_SETTINGS = SetBlockSettings.NONE;

    private PropPrefabOps() {}

    public static void pasteSolidsOnly(
        @Nonnull World world,
        @Nonnull Vector3i origin,
        @Nonnull Rotation yaw,
        @Nonnull IPrefabBuffer buffer
    ) {
        BuildingPrefabSequence sequence = BuildingPrefabSequenceBuilder.build(buffer, yaw);
        BlockTypeAssetMap<String, BlockType> blockTypeMap = BlockType.getAssetMap();
        for (BuildingPrefabCell cell : sequence.cells()) {
            if (isFillerCompanion(cell)) {
                attachFillerHolder(world, origin, cell, blockTypeMap);
                continue;
            }
            if (BuildingPrefabOps.isPureAirCell(cell)) {
                continue;
            }
            if (BuildingPrefabOps.isOriginSolid(cell)) {
                int wx = origin.x + cell.x();
                int wy = origin.y + cell.y();
                int wz = origin.z + cell.z();
                placeOriginSolid(world, wx, wy, wz, cell, blockTypeMap);
            }
        }
    }

    public static void removeSolidsOnly(
        @Nonnull World world,
        @Nonnull Vector3i origin,
        @Nonnull Rotation yaw,
        @Nonnull IPrefabBuffer buffer
    ) {
        BuildingPrefabSequence sequence = BuildingPrefabSequenceBuilder.build(buffer, yaw);
        BlockTypeAssetMap<String, BlockType> blockTypeMap = BlockType.getAssetMap();
        for (BuildingPrefabCell cell : sequence.cells()) {
            if (isFillerCompanion(cell)) {
                continue;
            }
            if (!BuildingPrefabOps.isOriginSolid(cell)) {
                continue;
            }
            int wx = origin.x + cell.x();
            int wy = origin.y + cell.y();
            int wz = origin.z + cell.z();
            if (!stillMatchesPrefabPlacement(world, wx, wy, wz, cell, blockTypeMap)) {
                continue;
            }
            WorldBlockSnapshotUtil.clearCell(world, wx, wy, wz);
        }
    }

    public static boolean canPlaceSolids(
        @Nonnull World world,
        @Nonnull Vector3i origin,
        @Nonnull Rotation yaw,
        @Nonnull IPrefabBuffer buffer
    ) {
        BuildingPrefabSequence sequence = BuildingPrefabSequenceBuilder.build(buffer, yaw);
        BlockTypeAssetMap<String, BlockType> blockTypeMap = BlockType.getAssetMap();
        for (BuildingPrefabCell cell : sequence.cells()) {
            if (!BuildingPrefabOps.isOriginSolid(cell)) {
                continue;
            }
            int wx = origin.x + cell.x();
            int wy = origin.y + cell.y();
            int wz = origin.z + cell.z();
            BlockSection section = ChunkSectionBlockUtil.blockSectionAt(world, wx, wy, wz);
            if (section == null) {
                return false;
            }
            BlockType block = blockTypeMap.getAsset(cell.blockId());
            if (block == null) {
                return false;
            }
            // Test every cell the block covers, not just its main one: a bed's foot or a wardrobe's top can reach
            // into a wall even when the cell it is anchored in is empty.
            Store<ChunkStore> store = world.getChunkStore().getStore();
            if (!BlockOperations.testPlaceBlock(store, world.getChunkStore(), section, wx, wy, wz, block, cell.blockRotation())) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when everything this prefab would replace is air, natural ground or loose plants. Anything built, farmed or
     * growing as a tree is in the way, and so is a plant reaching above the prefab, whose top would be left hanging.
     */
    public static boolean canDig(@Nonnull World world, @Nonnull Vector3i origin, @Nonnull Rotation yaw, @Nonnull IPrefabBuffer buffer) {
        var top = new java.util.HashMap<Long, int[]>();
        int highest = Integer.MIN_VALUE;
        for (BuildingPrefabCell cell : BuildingPrefabSequenceBuilder.build(buffer, yaw).cells()) {
            int wx = origin.x + cell.x(), wy = origin.y + cell.y(), wz = origin.z + cell.z();
            if (!diggable(world, wx, wy, wz)) return false;
            highest = Math.max(highest, wy);
            top.merge(((long) wx << 32) | (wz & 0xFFFFFFFFL), new int[] {wx, wy, wz}, (a, b) -> a[1] >= b[1] ? a : b);
        }
        for (int[] column : top.values()) {
            for (int y = column[1] + 1; y <= highest; y++) if (!diggable(world, column[0], y, column[2])) return false;
            var above = blockId(world, column[0], highest + 1, column[2]);
            if (above == null || TerraformBlocks.isGroundCover(above)) return false;
        }
        return true;
    }

    private static boolean diggable(World world, int x, int y, int z) {
        String id = blockId(world, x, y, z);
        if (id == null) return false;
        if (id.isEmpty()) return true;
        if (TerraformBlocks.isTilled(id) || TerraformBlocks.isCrop(id)) return false;
        return TerraformBlocks.isGround(id) || TerraformBlocks.isGroundCover(id);
    }

    /** The block's id, "" for air, or null where the world is not loaded or has no such height. */
    private static String blockId(World world, int x, int y, int z) {
        BlockSection section = ChunkSectionBlockUtil.blockSectionAt(world, x, y, z);
        if (section == null) return null;
        int block = section.get(x, y, z);
        BlockType type = block == 0 ? null : BlockType.getAssetMap().getAsset(block);
        return block == 0 ? "" : type == null ? null : type.getId();
    }

    public static boolean isIntact(
        @Nonnull World world,
        @Nonnull Vector3i origin,
        @Nonnull Rotation yaw,
        @Nonnull IPrefabBuffer buffer
    ) {
        BuildingPrefabSequence sequence = BuildingPrefabSequenceBuilder.build(buffer, yaw);
        BlockTypeAssetMap<String, BlockType> blockTypeMap = BlockType.getAssetMap();
        for (BuildingPrefabCell cell : sequence.cells()) {
            if (!BuildingPrefabOps.isOriginSolid(cell)) {
                continue;
            }
            int wx = origin.x + cell.x();
            int wy = origin.y + cell.y();
            int wz = origin.z + cell.z();
            if (!stillMatchesPrefabPlacement(world, wx, wy, wz, cell, blockTypeMap)) {
                return false;
            }
        }
        return true;
    }

    public static boolean blockBelongsToProp(
        @Nonnull World world,
        @Nonnull Vector3i origin,
        @Nonnull Rotation yaw,
        @Nonnull IPrefabBuffer buffer,
        int wx,
        int wy,
        int wz
    ) {
        BuildingPrefabSequence sequence = BuildingPrefabSequenceBuilder.build(buffer, yaw);
        BlockTypeAssetMap<String, BlockType> blockTypeMap = BlockType.getAssetMap();
        for (BuildingPrefabCell cell : sequence.cells()) {
            if (!BuildingPrefabOps.isOriginSolid(cell)) {
                continue;
            }
            if (origin.x + cell.x() == wx && origin.y + cell.y() == wy && origin.z + cell.z() == wz) {
                return stillMatchesPrefabPlacement(world, wx, wy, wz, cell, blockTypeMap);
            }
        }
        return false;
    }

    private static boolean isFillerCompanion(@Nonnull BuildingPrefabCell cell) {
        return cell.filler() != FillerBlockUtil.NO_FILLER && cell.blockId() != 0;
    }

    private static boolean stillMatchesPrefabPlacement(
        @Nonnull World world,
        int wx,
        int wy,
        int wz,
        @Nonnull BuildingPrefabCell cell,
        @Nonnull BlockTypeAssetMap<String, BlockType> blockTypeMap
    ) {
        if (ChunkSectionBlockUtil.sectionRefAt(world, wx, wy, wz) == null) {
            return false;
        }
        BlockType expected = blockTypeMap.getAsset(cell.blockId());
        if (expected == null) {
            return false;
        }
        BlockType current = ChunkSectionBlockUtil.blockType(world, wx, wy, wz);
        if (current == null || current == BlockType.EMPTY) {
            return false;
        }
        return cell.blockId() == ChunkSectionBlockUtil.blockId(world, wx, wy, wz)
            || expected.getId() != null && expected.getId().equals(current.getId());
    }

    private static void placeOriginSolid(
        @Nonnull World world,
        int wx,
        int wy,
        int wz,
        @Nonnull BuildingPrefabCell cell,
        @Nonnull BlockTypeAssetMap<String, BlockType> blockTypeMap
    ) {
        if (ChunkSectionBlockUtil.sectionRefAt(world, wx, wy, wz) == null) {
            return;
        }
        BlockType block = blockTypeMap.getAsset(cell.blockId());
        if (block == null) {
            return;
        }
        ChunkSectionBlockUtil.setBlock(
            world,
            wx,
            wy,
            wz,
            cell.blockId(),
            block,
            cell.blockRotation(),
            FillerBlockUtil.NO_FILLER,
            PLACE_SETTINGS
        );
        if (cell.holder() != null) {
            BuildingPrefabOps.attachBlockEntity(world, wx, wy, wz, block, cell.blockRotation(), cell.holder().clone());
        } else if (block.getBlockEntity() != null) {
            BuildingPrefabOps.attachBlockEntity(
                world, wx, wy, wz, block, cell.blockRotation(), block.getBlockEntity().clone()
            );
        }
    }

    private static void attachFillerHolder(
        @Nonnull World world,
        @Nonnull Vector3i origin,
        @Nonnull BuildingPrefabCell cell,
        @Nonnull BlockTypeAssetMap<String, BlockType> blockTypeMap
    ) {
        if (cell.holder() == null) {
            return;
        }
        int wx = origin.x + cell.x();
        int wy = origin.y + cell.y();
        int wz = origin.z + cell.z();
        if (ChunkSectionBlockUtil.sectionRefAt(world, wx, wy, wz) == null) {
            return;
        }
        BlockType block = blockTypeMap.getAsset(cell.blockId());
        if (block == null) {
            return;
        }
        BuildingPrefabOps.attachBlockEntity(world, wx, wy, wz, block, cell.blockRotation(), cell.holder().clone());
    }
}

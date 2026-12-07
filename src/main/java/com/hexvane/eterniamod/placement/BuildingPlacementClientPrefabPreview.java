package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.math.Axis;
import com.hypixel.hytale.math.util.MathUtil;
import com.hypixel.hytale.protocol.packets.buildertools.ClipboardEntityChange;
import com.hypixel.hytale.protocol.packets.interface_.BlockChange;
import com.hypixel.hytale.protocol.packets.interface_.EditorBlocksChange;
import com.hypixel.hytale.protocol.packets.interface_.FluidChange;
import com.hypixel.hytale.protocol.packets.player.HideTriggerVolumePastePrefabPreview;
import com.hypixel.hytale.protocol.packets.player.ShowTriggerVolumePastePrefabPreview;
import com.hypixel.hytale.server.core.asset.type.environment.config.Environment;
import com.hypixel.hytale.server.core.asset.util.ColorParseUtil;
import com.hypixel.hytale.server.core.prefab.PrefabStore;
import com.hypixel.hytale.server.core.prefab.selection.standard.BlockSelection;
import com.hypixel.hytale.server.core.prefab.selection.standard.RotateBlockMode;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockChunk;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.nio.file.Path;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3i;

public final class BuildingPlacementClientPrefabPreview {
    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final int DEFAULT_BIOME_TINT =
        ColorParseUtil.colorToARGBInt(
            com.hypixel.hytale.builtin.buildertools.prefabeditor.PrefabEditSessionManager.DEFAULT_TINT
        )
            & 16777215;
    private static final int DEFAULT_WATER_TINT =
        ColorParseUtil.colorToARGBInt(Environment.getUnknownFor("").getWaterTint()) & 16777215;

    private BuildingPlacementClientPrefabPreview() {}

    public record Payload(
        @Nullable BlockChange[] blocksChange,
        @Nullable FluidChange[] fluidsChange,
        @Nullable ClipboardEntityChange[] entityChanges
    ) {}

    public static void hide(@Nonnull PlayerRef playerRef) {
        playerRef.getPacketHandler().write(new HideTriggerVolumePastePrefabPreview());
    }

    public static boolean sendFull(
        @Nonnull PlayerRef playerRef,
        @Nonnull String prefabPathKey,
        int rotationSteps,
        @Nonnull Vector3i prefabOriginWorld,
        @Nonnull PrefabPreviewCacheHolder session
    ) {
        Payload payload = resolvePayload(prefabPathKey, rotationSteps, session);
        if (payload == null) {
            return false;
        }
        // Both the editor packet and the placement buffer already contain anchor-relative coordinates.
        writeShow(playerRef, previewPacket(prefabOriginWorld, payload));
        return true;
    }

    public static void sendPositionOnly(
        @Nonnull PlayerRef playerRef,
        @Nonnull Vector3i prefabOriginWorld
    ) {
        writeShow(playerRef, previewPacket(prefabOriginWorld, null));
    }

    public static void clearSessionCache(@Nonnull PrefabPreviewCacheHolder session) {
        session.clearClientPrefabPreviewCache();
    }

    @Nullable
    static Payload resolvePayload(
        @Nonnull String prefabPathKey,
        int rotationSteps,
        @Nonnull PrefabPreviewCacheHolder session
    ) {
        int steps = (rotationSteps % 4 + 4) % 4;
        Payload cached = session.getClientPrefabPreviewPayload();
        if (cached != null
            && steps == session.getClientPrefabPreviewRotationSteps()
            && prefabPathKey.equals(session.getClientPrefabPreviewPathKey())) {
            return cached;
        }
        Payload payload = loadPayload(prefabPathKey, steps);
        if (payload != null) session.setClientPrefabPreviewCache(prefabPathKey, steps, payload);
        return payload;
    }

    @Nullable
    static Payload loadPayload(String prefabPathKey, int steps) {
        Path resolved = PrefabResolveUtil.resolvePrefabPath(prefabPathKey);
        if (resolved == null) {
            LOGGER.atWarning().log("Building placement prefab not found: %s", prefabPathKey);
            return null;
        }
        BlockSelection selection;
        try {
            selection = PrefabStore.get().getPrefab(resolved);
        } catch (Exception e) {
            LOGGER.atWarning().withCause(e).log("Building placement prefab failed to load: %s", resolved);
            return null;
        }
        if (selection == null) {
            LOGGER.atWarning().log("Building placement prefab resolved empty: %s", resolved);
            return null;
        }
        BlockSelection rotated = selection.cloneSelection();
        if (steps != 0) {
            rotated = rotated.rotate(Axis.Y, 90 * steps, RotateBlockMode.ALL);
        }
        EditorBlocksChange editor = rotated.toPacket();
        // Decorations such as potions, mugs and bread are block entities that also carry an item. The world draws them
        // at block entity size (1/32 block per model unit times their scale). Given a block and an item, the preview
        // draws them through the block path times the item's own Scale; given only the item, at half that. So send
        // only the item, with the scale doubled and divided by the item's Scale, and every one matches the world.
        if (editor.entityChanges != null) {
            for (ClipboardEntityChange entity : editor.entityChanges) {
                if (entity == null || entity.itemId == null || entity.itemId.isEmpty()) continue;
                var item = com.hypixel.hytale.server.core.asset.type.item.config.Item.getAssetMap().getAsset(entity.itemId);
                float itemScale = item == null || item.getScale() <= 0f ? 1f : item.getScale();
                float scale = entity.scale <= 0f ? 1f : entity.scale;
                entity.blockId = 0;
                entity.scale = scale * 2f / itemScale;
            }
        }
        Payload payload =
            new Payload(
                editor.blocksChange,
                editor.fluidsChange,
                editor.entityChanges
            );
        int blockCount = payload.blocksChange() != null ? payload.blocksChange().length : 0;
        LOGGER.atInfo().log(
            "Building placement prefab payload ready: %s blocks=%d anchor=(%d,%d,%d)",
            prefabPathKey,
            blockCount,
            selection.getAnchorX(),
            selection.getAnchorY(),
            selection.getAnchorZ()
        );
        return payload;
    }

    static ShowTriggerVolumePastePrefabPreview previewPacket(Vector3i origin, @Nullable Payload payload) {
        var packet = new ShowTriggerVolumePastePrefabPreview();
        packet.position = new Vector3f(origin);
        if (payload != null) {
            packet.blocksChange = payload.blocksChange();
            packet.fluidsChange = payload.fluidsChange();
            packet.entityChanges = payload.entityChanges();
        }
        return packet;
    }

    static void writeShow(PlayerRef playerRef, ShowTriggerVolumePastePrefabPreview packet) {
        applyTintFromPlayerPosition(playerRef, packet);
        playerRef.getPacketHandler().write(packet);
    }

    private static void applyTintFromPlayerPosition(
        @Nonnull PlayerRef playerRef,
        @Nonnull ShowTriggerVolumePastePrefabPreview packet
    ) {
        Ref<EntityStore> ref = playerRef.getReference();
        if (ref == null) {
            packet.biomeTint = DEFAULT_BIOME_TINT;
            packet.waterTint = DEFAULT_WATER_TINT;
            return;
        }
        Store<EntityStore> store = ref.getStore();
        World world = store.getExternalData().getWorld();
        Vector3d pos = playerRef.getTransform().getPosition();
        applyTintFromWorldPosition(world, MathUtil.floor(pos.x), MathUtil.floor(pos.y), MathUtil.floor(pos.z), packet);
    }

    private static void applyTintFromWorldPosition(
        @Nonnull World world,
        int x,
        int y,
        int z,
        @Nonnull ShowTriggerVolumePastePrefabPreview packet
    ) {
        BlockChunk blockChunk = ChunkSectionBlockUtil.blockChunkAt(world, x, z);
        if (blockChunk != null) {
            packet.biomeTint = blockChunk.getTint(x, z);
            int envId = ChunkSectionBlockUtil.environmentId(world, x, y, z);
            Environment environment = Environment.getAssetMap().getAsset(envId);
            if (environment != null) {
                com.hypixel.hytale.protocol.Color waterColor = environment.getWaterTint();
                if (waterColor != null) {
                    packet.waterTint =
                        (waterColor.red & 255) << 16 | (waterColor.green & 255) << 8 | waterColor.blue & 255;
                    return;
                }
            }
            packet.waterTint = DEFAULT_WATER_TINT;
        } else {
            packet.biomeTint = DEFAULT_BIOME_TINT;
            packet.waterTint = DEFAULT_WATER_TINT;
        }
    }
}

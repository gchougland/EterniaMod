package com.hexvane.eterniamod.ui;

import com.hexvane.eterniamod.collections.CustomWearables;
import com.hexvane.eterniamod.domain.CollectionService;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import java.util.List;
import javax.annotation.Nullable;

/** The model {@link PrefabCardPreview} turns for a pet, a mount, or wearables on a figure. */
public final class ContentModel {
    private ContentModel() {}

    /** Null when there is nothing to show as a model. */
    @Nullable
    public static com.hypixel.hytale.protocol.Model of(CollectionService.Kind kind, List<String> assets) {
        return switch (kind) {
            case PET, MOUNT -> {
                var asset = assets.size() == 1 ? ModelAsset.getAssetMap().getAsset(assets.getFirst()) : null;
                yield asset == null ? null : Model.createUnitScaleModel(asset).toPacket();
            }
            case WEARABLE -> CustomWearables.preview(assets);
            default -> null;
        };
    }
}

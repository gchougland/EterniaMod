package com.hexvane.eterniamod.hub;

import com.google.gson.annotations.SerializedName;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.joml.Vector3i;

public final class HubPlotBuilding {
    @SerializedName("buildingId")
    private String buildingId;

    @SerializedName("anchorX")
    private int anchorX;

    @SerializedName("anchorY")
    private int anchorY;

    @SerializedName("anchorZ")
    private int anchorZ;

    @SerializedName("rotationYaw")
    private String rotationYaw = "None";

    @SerializedName("replacedBlocks")
    @Nullable
    private List<ReplacedBlockCell> replacedBlocks;

    /** The ownership record of this house. Null for a house from before a plot could hold several. */
    @SerializedName("instanceId")
    @Nullable
    private UUID instanceId;

    public HubPlotBuilding() {}

    public HubPlotBuilding(@Nullable UUID instanceId, @Nullable String buildingId, @Nonnull Vector3i anchor, @Nullable Rotation rotationYaw) {
        this(buildingId, anchor.x, anchor.y, anchor.z, rotationYaw, List.of());
        this.instanceId = instanceId;
    }

    @Nullable
    public UUID getInstanceId() { return instanceId; }

    @Nonnull
    public Vector3i anchor() { return new Vector3i(anchorX, anchorY, anchorZ); }

    /** The same house on a plot that was set down somewhere else. */
    @Nonnull
    public HubPlotBuilding movedBy(int dx, int dy, int dz) {
        return new HubPlotBuilding(instanceId, buildingId, anchor().add(dx, dy, dz), resolveRotationYaw());
    }

    /** The same style in the same place, turned the same way. */
    public boolean standsAs(@Nonnull HubPlotBuilding other) {
        return java.util.Objects.equals(buildingId, other.buildingId) && anchor().equals(other.anchor())
            && resolveRotationYaw() == other.resolveRotationYaw();
    }

    public HubPlotBuilding(
        @Nullable String buildingId,
        int anchorX,
        int anchorY,
        int anchorZ,
        @Nullable Rotation rotationYaw,
        @Nullable List<ReplacedBlockCell> replacedBlocks
    ) {
        this.buildingId = buildingId;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.rotationYaw = rotationYaw != null ? rotationYaw.name() : Rotation.None.name();
        this.replacedBlocks = replacedBlocks != null ? new ArrayList<>(replacedBlocks) : null;
    }

    @Nullable
    public String getBuildingId() {
        return buildingId;
    }

    public int getAnchorX() {
        return anchorX;
    }

    public int getAnchorY() {
        return anchorY;
    }

    public int getAnchorZ() {
        return anchorZ;
    }

    public Rotation resolveRotationYaw() {
        if (rotationYaw == null || rotationYaw.isBlank()) {
            return Rotation.None;
        }
        try {
            return Rotation.valueOf(rotationYaw.trim());
        } catch (IllegalArgumentException e) {
            return Rotation.None;
        }
    }

    @Nonnull
    public List<ReplacedBlockCell> getReplacedBlocks() {
        return replacedBlocks != null ? replacedBlocks : Collections.emptyList();
    }
}

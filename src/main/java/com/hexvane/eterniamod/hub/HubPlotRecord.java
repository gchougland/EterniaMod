package com.hexvane.eterniamod.hub;

import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

public final class HubPlotRecord {
    @SerializedName("plotId")
    private UUID plotId;

    @SerializedName("worldName")
    private String worldName;

    @SerializedName("footprint")
    private HubPlotFootprint footprint;

    @SerializedName("ownerUuid")
    @Nullable
    private UUID ownerUuid;
    @Nullable private UUID guildOwnerUuid;
    @Nullable private UUID attachedGuildUuid;

    public UUID getGuildOwnerUuid() { return guildOwnerUuid; }
    public UUID getAttachedGuildUuid() { return attachedGuildUuid; }
    public void setGuildOwnerUuid(UUID value) { guildOwnerUuid=value; }
    public void setAttachedGuildUuid(UUID value) { attachedGuildUuid=value; }

    @SerializedName("building")
    @Nullable
    private HubPlotBuilding building;

    @SerializedName("props")
    @Nullable
    private List<HubPlotProp> props;

    /** Hex plots: the ground height (top block y) the plot's land was shaped to, or null when it was never shaped. */
    @SerializedName("terrainLevel")
    @Nullable
    private Integer terrainLevel;

    @Nullable
    public Integer getTerrainLevel() { return terrainLevel; }

    /** Uppermost building block, relative to the shaped ground or the original claim elevation. */
    public int buildingCeilingY() {
        int ground = terrainLevel == null ? footprint.resolveVisualCenterY() : terrainLevel;
        return ground + 49;
    }

    /** Records the shaped ground height. Call {@link HubPlotManager#updatePlot} afterwards. */
    public void setTerrainLevel(@Nullable Integer value) { terrainLevel = value; }

    public HubPlotRecord() {}

    /** Footprints, buildings and prop entries are replaced as values. Only the prop list is edited in place. */
    public HubPlotRecord snapshot() {
        getCells(); // Initialize the footprint's lazy index before handing it to a worker.
        var copy = new HubPlotRecord(plotId, worldName, footprint, ownerUuid);
        copy.guildOwnerUuid = guildOwnerUuid;
        copy.attachedGuildUuid = attachedGuildUuid;
        copy.terrainLevel = terrainLevel;
        copy.building = building;
        copy.props = props == null ? null : new ArrayList<>(props);
        return copy;
    }

    public HubPlotRecord(
        @Nonnull UUID plotId,
        @Nonnull String worldName,
        @Nonnull HubPlotFootprint footprint,
        @Nullable UUID ownerUuid
    ) {
        this.plotId = plotId;
        this.worldName = worldName;
        this.footprint = footprint;
        this.ownerUuid = ownerUuid;
    }

    @Nonnull
    public UUID getPlotId() {
        return plotId;
    }

    @Nonnull
    public String getWorldName() {
        return worldName;
    }

    @Nonnull
    public HubPlotFootprint getFootprint() {
        return footprint;
    }

    /** Replaces the plot's land (hex expansion commit). Call {@link HubPlotManager#updatePlot} afterwards. */
    public void setFootprint(@Nonnull HubPlotFootprint footprint) {
        this.footprint = footprint;
    }

    /** True when column (x, z) is part of this plot: its cells for a hex plot, its rectangle otherwise. */
    public boolean containsColumn(int x, int z) {
        return footprint.containsHorizontal(x, z);
    }

    /** The plot's hex cells, or null for a rectangle plot. */
    @Nullable
    public com.hexvane.eterniamod.hexplots.PlotCells getCells() {
        return footprint.getCells();
    }

    public boolean isHex() {
        return footprint.isHex();
    }

    @Nullable
    public UUID getOwnerUuid() {
        return ownerUuid;
    }

    public void setOwnerUuid(@Nullable UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    @Nullable
    public HubPlotBuilding getBuilding() {
        return building;
    }

    public void setBuilding(@Nullable HubPlotBuilding building) {
        this.building = building;
    }

    public boolean hasBuilding() {
        return building != null && building.getBuildingId() != null && !building.getBuildingId().isBlank();
    }

    public boolean isOwnedBy(@Nonnull UUID playerUuid) {
        return ownerUuid != null && ownerUuid.equals(playerUuid);
    }

    @Nonnull
    public List<HubPlotProp> getProps() {
        return props != null ? props : Collections.emptyList();
    }

    public void addProp(@Nonnull HubPlotProp prop) {
        if (props == null) {
            props = new ArrayList<>();
        }
        props.add(prop);
    }

    public boolean removeProp(@Nonnull UUID instanceId) {
        if (props == null) {
            return false;
        }
        return props.removeIf(p -> p.getInstanceId().equals(instanceId));
    }
}

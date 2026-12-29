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

    /** Houses after the first. {@code building} is never empty while this holds any. */
    @SerializedName("moreBuildings")
    @Nullable
    private List<HubPlotBuilding> moreBuildings;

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

    /** Footprints, buildings and prop entries are replaced as values. Only the prop and house lists are edited in place. */
    public HubPlotRecord snapshot() {
        getCells(); // Initialize the footprint's lazy index before handing it to a worker.
        var copy = new HubPlotRecord(plotId, worldName, footprint, ownerUuid);
        copy.guildOwnerUuid = guildOwnerUuid;
        copy.attachedGuildUuid = attachedGuildUuid;
        copy.terrainLevel = terrainLevel;
        copy.building = building;
        copy.moreBuildings = moreBuildings == null ? null : new ArrayList<>(moreBuildings);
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

    /** The plot's first house: where /home and shop visits land. */
    @Nullable
    public HubPlotBuilding getBuilding() {
        return building;
    }

    /** Replaces the first house, or takes it off the plot with null (the next one is first then). */
    public void setBuilding(@Nullable HubPlotBuilding building) {
        if (building == null && moreBuildings != null && !moreBuildings.isEmpty()) this.building = moreBuildings.removeFirst();
        else this.building = building;
    }

    /** Every house on the plot, the first one first. */
    @Nonnull
    public List<HubPlotBuilding> getBuildings() {
        if (!hasBuilding()) return List.of();
        var all = new ArrayList<HubPlotBuilding>();
        all.add(building);
        if (moreBuildings != null) all.addAll(moreBuildings);
        return all;
    }

    /** The house with this ownership record. A house from before records were kept is the only one without its own. */
    @Nullable
    public HubPlotBuilding building(@Nonnull UUID instanceId) {
        HubPlotBuilding unnamed = null;
        for (var house : getBuildings()) {
            if (instanceId.equals(house.getInstanceId())) return house;
            if (house.getInstanceId() == null) unnamed = house;
        }
        return unnamed;
    }

    /** Adds a house. One already recorded for the same placement is replaced, so finishing it twice is harmless. */
    public void putBuilding(@Nonnull HubPlotBuilding house) {
        var houses = getBuildings();
        for (int i = 0; i < houses.size(); i++) {
            var old = houses.get(i);
            boolean same = old.getInstanceId() == null ? old.standsAs(house) : old.getInstanceId().equals(house.getInstanceId());
            if (!same) continue;
            if (i == 0) building = house; else moreBuildings.set(i - 1, house);
            return;
        }
        if (houses.isEmpty()) { building = house; return; }
        if (moreBuildings == null) moreBuildings = new ArrayList<>();
        moreBuildings.add(house);
    }

    public boolean removeBuilding(@Nullable HubPlotBuilding house) {
        if (house == null) return false;
        if (house == building) { setBuilding(null); return true; }
        return moreBuildings != null && moreBuildings.removeIf(other -> other == house);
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

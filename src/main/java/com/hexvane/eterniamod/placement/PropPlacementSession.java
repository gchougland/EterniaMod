package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.housing.HousingCustody;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.domain.Owner;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.UUID;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.joml.Vector3i;

public final class PropPlacementSession implements PrefabPreviewCacheHolder {
    private java.util.concurrent.CompletableFuture<Boolean> previewAccess;
    private long previewExpires;
    private boolean placementPending;

    boolean beginPlacement() {
        if (placementPending) return false;
        placementPending = true;
        return true;
    }

    void allowRetry() { placementPending = false; }

    private long previewRevision = -1;

    /** Advisory only. A click always checks current custody again on the storage worker. */
    public boolean previewAllowed(com.hexvane.eterniamod.EterniaModPlugin plugin,
            com.hexvane.eterniamod.hub.HubPlotRecord plot, java.util.UUID actor, long revision,
            com.hexvane.eterniamod.prop.PropDefinition definition) {
        Owner owner = getCustodyOwner() == null ? HousingAccess.owner(plot) : getCustodyOwner();
        if (!"guild_waygate".equals(definition.getId())) {
            return HousingCustody.canNow(plugin, plot, actor, owner, HousingCustody.placementCapability(definition))
                && (!"addition".equals(definition.getCategory()) || HousingAccess.canNow(plugin, plot, actor, "housing.addition"));
        }
        if (previewAccess != null && !previewAccess.isDone()) return false;
        if (previewAccess == null || previewRevision != revision || System.nanoTime() >= previewExpires) {
            var snapshot = plot.snapshot();
            previewRevision = revision;
            previewExpires = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            previewAccess = com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(plugin.getServices(), () ->
                plugin.getServices().batch(() -> HousingCustody.can(plugin,snapshot,actor,owner,HousingCustody.placementCapability(definition))
                    && com.hexvane.eterniamod.runtime.GuildWaygate.canPlace(plugin,snapshot,owner)))
                .exceptionally(failure -> false);
        }
        return previewAccess.getNow(false);
    }

    @Nonnull
    private final World world;

    @Nonnull
    private UUID plotId;

    @Nonnull
    private Vector3i anchor;

    private int rotationSteps;

    @Nonnull
    private String propId;
    /** Server-selected source; never decoded from a token, UI event or browser field. */
    @Nullable private final Owner custodyOwner;
    @Nullable final UUID packedInstance;

    @Nullable
    private String clientPrefabPreviewPathKey;
    private int clientPrefabPreviewRotationSteps = -1;

    @Nullable
    private BuildingPlacementClientPrefabPreview.Payload clientPrefabPreviewPayload;

    public PropPlacementSession(
        @Nonnull World world,
        @Nonnull UUID plotId,
        @Nonnull Vector3i anchor,
        int rotationSteps,
        @Nonnull String propId
    ) {
        this(world,plotId,anchor,rotationSteps,propId,null);
    }

    public PropPlacementSession(@Nonnull World world,@Nonnull UUID plotId,@Nonnull Vector3i anchor,int rotationSteps,@Nonnull String propId,@Nullable Owner custodyOwner) {
        this(world,plotId,anchor,rotationSteps,propId,custodyOwner,null);
    }

    PropPlacementSession(World world, UUID plotId, Vector3i anchor, int rotationSteps, String propId, Owner custodyOwner, UUID packedInstance) {
        this.packedInstance = packedInstance;
        this.world = world;
        this.plotId = plotId;
        this.anchor = new Vector3i(anchor);
        this.rotationSteps = rotationSteps;
        this.propId = propId;
        this.custodyOwner = custodyOwner;
    }

    @Nonnull
    public World getWorld() {
        return world;
    }

    @Nonnull
    public UUID getPlotId() {
        return plotId;
    }

    /** Carry previews may cross between the same owner's plots. Commit checks the selected plot again. */
    void targetStationPlot(com.hexvane.eterniamod.hub.HubPlotRecord current,
                           com.hexvane.eterniamod.hub.HubPlotRecord aimed) {
        if (placementPending || current == null || aimed == null || !plotId.equals(current.getPlotId())
            || plotId.equals(aimed.getPlotId())) return;
        var owner = com.hexvane.eterniamod.housing.HousingAccess.owner(current);
        if (owner == null || !owner.equals(com.hexvane.eterniamod.housing.HousingAccess.owner(aimed))) return;
        plotId = aimed.getPlotId();
        // Let any in-flight read finish, then fetch permissions for the new plot before showing green.
        previewRevision = -1;
    }

    @Nonnull
    public Vector3i getAnchor() {
        return new Vector3i(anchor);
    }

    public void setAnchor(@Nonnull Vector3i anchor) {
        this.anchor = new Vector3i(anchor);
    }

    public int getRotationSteps() {
        return rotationSteps;
    }

    public void setRotationSteps(int rotationSteps) {
        this.rotationSteps = (rotationSteps % 4 + 4) % 4;
    }

    public void rotateClockwise90() {
        setRotationSteps(rotationSteps + 1);
    }

    @Nonnull
    public Rotation getPrefabYaw() {
        return switch (rotationSteps) {
            case 1 -> Rotation.Ninety;
            case 2 -> Rotation.OneEighty;
            case 3 -> Rotation.TwoSeventy;
            default -> Rotation.None;
        };
    }

    @Nonnull
    public String getPropId() {
        return propId;
    }
    @Nullable public Owner getCustodyOwner(){return custodyOwner;}

    public void nudge(int dx, int dy, int dz) {
        anchor = anchor.add(dx, dy, dz);
    }

    @Override
    @Nullable
    public BuildingPlacementClientPrefabPreview.Payload getClientPrefabPreviewPayload() {
        return clientPrefabPreviewPayload;
    }

    @Override
    @Nullable
    public String getClientPrefabPreviewPathKey() {
        return clientPrefabPreviewPathKey;
    }

    @Override
    public int getClientPrefabPreviewRotationSteps() {
        return clientPrefabPreviewRotationSteps;
    }

    @Override
    public void setClientPrefabPreviewCache(
        @Nonnull String prefabPathKey,
        int rotationSteps,
        @Nonnull BuildingPlacementClientPrefabPreview.Payload payload
    ) {
        clientPrefabPreviewPathKey = prefabPathKey;
        clientPrefabPreviewRotationSteps = (rotationSteps % 4 + 4) % 4;
        clientPrefabPreviewPayload = payload;
    }

    @Override
    public void clearClientPrefabPreviewCache() {
        clientPrefabPreviewPathKey = null;
        clientPrefabPreviewRotationSteps = -1;
        clientPrefabPreviewPayload = null;
    }
}

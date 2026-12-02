package com.hexvane.eterniamod.building;

import com.google.gson.annotations.SerializedName;
import com.hexvane.eterniamod.EterniaModConstants;
import org.joml.Vector3i;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.prefab.PrefabRotation;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

public final class BuildingDefinition {
    @SerializedName("id")
    private String id;

    @SerializedName("displayName")
    private String displayName;

    @SerializedName("prefabPath")
    private String prefabPath;

    @SerializedName("plotAnchorOffset")
    private int[] plotAnchorOffset = new int[] {0, 0, 0};

    @SerializedName("managementBlockLocalPos")
    @Nullable
    private int[] managementBlockLocalPos;

    @SerializedName("rotationYaw")
    private String rotationYaw = "None";
    /** Exact prefab origins, relative to the placed house, for compatible additions. */
    private record AdditionSocket(String addition, int[] origin, Rotation rotationYaw) {}
    private AdditionSocket[] additionSockets;
    public boolean hasAdditionSockets() { return additionSockets != null; }

    /** Point the kit at the doorstep to line it up. Rotation stays under the player's control. */
    @Nullable
    public Vector3i nearbySocket(String addition, Vector3i house, Rotation houseYaw, Vector3i aim) {
        if (additionSockets == null) return null;
        Vector3i nearest = null;
        long best = 10; // Up to three blocks from the aimed prefab origin.
        for (var socket : additionSockets) {
            if (!addition.equals(socket.addition())) continue;
            var target = socketWorld(socket,house,houseYaw);
            long distance = target.distanceSquared(aim);
            if (distance < best) { best = distance; nearest = target; }
        }
        return nearest;
    }

    private static Vector3i socketWorld(AdditionSocket socket, Vector3i house, Rotation houseYaw) {
        int[] p = socket.origin();
        var offset = new Vector3i(p[0], p[1], p[2]);
        PrefabRotation.fromRotation(houseYaw).rotate(offset);
        return offset.add(house);
    }

    @Nullable
    public String socketProblem(String addition, Vector3i house, Rotation houseYaw, Vector3i anchor, Rotation additionYaw) {
        if (additionSockets == null) return null; // Older houses use the contact rule alone.
        boolean compatible = false;
        for (var socket : additionSockets) {
            if (!addition.equals(socket.addition())) continue;
            compatible = true;
            if (!socketWorld(socket,house,houseYaw).equals(anchor)) continue;
            if ((houseYaw.getDegrees() + socket.rotationYaw().getDegrees()) % 360 == additionYaw.getDegrees()) return null;
        }
        return compatible ? "additionSocket" : "additionIncompatible";
    }

    private int[] spawnLocalPos;
    private String housingKind = "personal";
    public String getHousingKind() { return housingKind == null ? "personal" : housingKind; }
    public int[] getSpawnLocalPos() { return spawnLocalPos != null && spawnLocalPos.length == 3 ? spawnLocalPos.clone() : null; }

    @Nonnull
    public String getId() {
        return id != null ? id : "";
    }

    @Nullable
    public String getDisplayName() {
        return displayName;
    }

    @Nonnull
    public String getPrefabPath() {
        return prefabPath != null ? prefabPath : "";
    }

    @Nonnull
    public int[] getPlotAnchorOffset() {
        return plotAnchorOffset != null ? plotAnchorOffset : new int[] {0, 0, 0};
    }

    @Nullable
    public int[] getManagementBlockLocalPos() {
        return managementBlockLocalPos != null && managementBlockLocalPos.length == 3 ? managementBlockLocalPos : null;
    }

    @Nonnull
    public Rotation getDefaultRotationYaw() {
        if (rotationYaw == null || rotationYaw.isBlank()) {
            return Rotation.None;
        }
        try {
            return Rotation.valueOf(rotationYaw.trim());
        } catch (IllegalArgumentException e) {
            return Rotation.None;
        }
    }

    /** A copy with a new label; placement fields and the prefab stay the same. */
    @Nonnull
    public BuildingDefinition withDisplayName(@Nonnull String newDisplayName) {
        BuildingDefinition def = new BuildingDefinition();
        def.id = id;
        def.displayName = newDisplayName;
        def.prefabPath = prefabPath;
        def.plotAnchorOffset = plotAnchorOffset == null ? new int[] {0, 0, 0} : plotAnchorOffset.clone();
        def.managementBlockLocalPos = managementBlockLocalPos == null ? null : managementBlockLocalPos.clone();
        def.rotationYaw = rotationYaw;
        def.spawnLocalPos = spawnLocalPos == null ? null : spawnLocalPos.clone();
        def.housingKind = housingKind;
        def.additionSockets = additionSockets == null ? null : additionSockets.clone();
        return def;
    }

    @Nonnull
    public static BuildingDefinition create(
        @Nonnull String id,
        @Nonnull String displayName,
        @Nonnull String prefabPath,
        @Nullable int[] managementBlockLocalPos
    ) {
        BuildingDefinition def = new BuildingDefinition();
        def.id = id;
        def.displayName = displayName;
        def.prefabPath = prefabPath;
        def.plotAnchorOffset = new int[] {0, 0, 0};
        def.managementBlockLocalPos = managementBlockLocalPos == null ? null : managementBlockLocalPos.clone();
        def.rotationYaw = "None";
        return def;
    }

    @Nonnull
    public Vector3i resolvePrefabAnchorWorld(@Nonnull Vector3i plotSignBlockWorldPos, @Nonnull Rotation placementYaw) {
        Vector3i logical =
            new Vector3i(
                plotSignBlockWorldPos.x,
                plotSignBlockWorldPos.y - EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR,
                plotSignBlockWorldPos.z
            );
        int[] o = getPlotAnchorOffset();
        Vector3i off = new Vector3i(o[0], o[1], o[2]);
        PrefabRotation.fromRotation(placementYaw).rotate(off);
        return new Vector3i(logical.x + off.x, logical.y + off.y, logical.z + off.z);
    }
}

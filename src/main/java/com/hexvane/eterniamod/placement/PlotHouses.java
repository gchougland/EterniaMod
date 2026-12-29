package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hub.HubPlotBuilding;
import com.hexvane.eterniamod.hub.HubPlotFootprint;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import org.joml.Vector3i;

/**
 * Where the houses of a plot stand. A plot holds as many as fit, but never two on the same ground: packing one puts back
 * the land it was built on, which would cut a hole in the other. Reads only the plot and the loaded catalogs.
 */
public final class PlotHouses {
    public static final String HOUSE = "houseInWay", DECORATION = "decorationInWay";

    /** Ground something already uses, and the refusal it gives a new house. */
    public record Taken(HubPlotFootprint area, String reason, boolean wholeColumn) {
        boolean blocks(HubPlotFootprint house) {
            return area.getMinX() <= house.getMaxX() && house.getMinX() <= area.getMaxX()
                && area.getMinZ() <= house.getMaxZ() && house.getMinZ() <= area.getMaxZ()
                && (wholeColumn || area.getMinY() <= house.getMaxY() && house.getMinY() <= area.getMaxY());
        }
    }

    private PlotHouses() {}

    @Nullable
    private static IPrefabBuffer buffer(EterniaModPlugin plugin, HubPlotBuilding house) {
        var def = plugin.getBuildingCatalog().get(house.getBuildingId());
        return def == null ? null : PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
    }

    /** The blocks of a placed house, or null when its style is no longer in the catalog. */
    @Nullable
    public static HubPlotFootprint footprint(EterniaModPlugin plugin, HubPlotBuilding house) {
        var buffer = buffer(plugin, house);
        return buffer == null ? null : PlotFootprintUtil.computeFootprint(house.anchor(), house.resolveRotationYaw(), buffer);
    }

    /** Everything on the plot a new house may not cover: other houses and additions at any height, decorations where they stand. */
    public static List<Taken> taken(EterniaModPlugin plugin, HubPlotRecord plot) {
        var out = new ArrayList<Taken>();
        for (var house : plot.getBuildings()) {
            var buffer = buffer(plugin, house);
            if (buffer != null) out.add(new Taken(PlotFootprintUtil.computeWritten(house.anchor(), house.resolveRotationYaw(), buffer), HOUSE, true));
        }
        for (var prop : plot.getProps()) {
            var def = plugin.getPropCatalog().get(prop.getPropId());
            var buffer = def == null ? null : PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
            if (buffer == null) continue;
            boolean addition = "addition".equals(def.getCategory());
            out.add(new Taken(PlotFootprintUtil.computeWritten(new Vector3i(prop.getAnchorX(), prop.getAnchorY(), prop.getAnchorZ()),
                prop.resolveRotationYaw(), buffer), addition ? HOUSE : DECORATION, addition));
        }
        return out;
    }

    /** Why a house cannot stand at {@code anchor}, or null when nothing is there yet. */
    @Nullable
    public static String conflict(List<Taken> taken, Vector3i anchor, Rotation yaw, IPrefabBuffer house) {
        if (taken.isEmpty()) return null;
        return reason(taken, PlotFootprintUtil.computeWritten(anchor, yaw, house));
    }

    @Nullable
    public static String reason(List<Taken> taken, HubPlotFootprint house) {
        for (var other : taken) if (other.blocks(house)) return other.reason();
        return null;
    }

    /** The house a block belongs to: the one it is inside, else the plot's first. */
    @Nullable
    public static HubPlotBuilding at(EterniaModPlugin plugin, HubPlotRecord plot, int x, int z) {
        for (var house : plot.getBuildings()) {
            var area = footprint(plugin, house);
            if (area != null && area.containsHorizontal(x, z)) return house;
        }
        return plot.getBuilding();
    }
}

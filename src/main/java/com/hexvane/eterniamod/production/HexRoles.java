package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.placement.HexPlacement;
import com.hexvane.eterniamod.placement.PlotFootprintUtil;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.joml.Vector3i;

/**
 * The roles of a real plot's hexagons: {@link PlotRoles} fed with what stands on the plot (its house, its stations)
 * and kept beside the plot's production record. World thread.
 */
public final class HexRoles {
    private HexRoles() {}

    /** The plot's roles as they stand now, saved if they changed. Null for a plot that is not made of hexagons. */
    public static PlotRoles of(EterniaModPlugin plugin, HubPlotRecord plot) {
        ProductionRuntime runtime = ProductionRuntime.get();
        if (runtime == null || plot == null || !plot.isHex()) return null;
        var state = runtime.plot(plot.getPlotId());
        PlotRoles roles;
        boolean changed;
        synchronized (state) {
            // A house may stay on a hexagon its owner swapped to production, so where it stands no longer forces the kind.
            roles = PlotRoles.resolve(plot.getCells(), state.plot().roles, Set.of(), Map.of(), maxProduction(plot));
            changed = !roles.text().equals(state.plot().roles);
            if (changed) state.plot().roles = roles.text();
        }
        if (changed) runtime.save(state);
        return roles;
    }

    /** Install the packed layout before publishing the restored property to world listeners. */
    public static void restore(HubPlotRecord restored, com.hexvane.eterniamod.hexplots.PlotCells source, String saved) {
        var runtime = ProductionRuntime.get();
        if (runtime == null) return;
        var state = runtime.plot(restored.getPlotId());
        synchronized (state) {
            // Older packing manifests did not record roles. Their production record still holds the source layout.
            var before = PlotRoles.resolve(source, saved == null ? state.plot().roles : saved,
                Set.of(), Map.of(), maxProduction(restored));
            state.plot().roles = before.movedTo(restored.getCells()).text();
        }
        runtime.save(state);
    }

    /**
     * The kinds a packed plot's hexagons will have once it is set down on {@code destination}, laid out the way
     * {@link #restore} lays them out. Empty when the roles are unknown or the shapes do not match. Reads memory only.
     */
    public static Map<HexCoord, PlotRoles.Role> packedPreview(UUID property, com.hexvane.eterniamod.hexplots.PlotCells source,
            com.hexvane.eterniamod.hexplots.PlotCells destination, boolean guild) {
        ProductionRuntime runtime = ProductionRuntime.get();
        if (runtime == null || property == null || source == null || destination == null || source.size() != destination.size()) return Map.of();
        var state = runtime.existingPlot(property);
        if (state == null) return Map.of();
        String saved;
        synchronized (state) { saved = state.plot().roles; }
        if (saved == null || saved.isBlank()) return Map.of();
        int max = com.hexvane.eterniamod.hexplots.PlotRules.current().tier(guild).productionMax();
        try {
            return PlotRoles.resolve(source, saved, Set.of(), Map.of(), max).movedTo(destination).all();
        } catch (IllegalArgumentException mismatch) {
            return Map.of();
        }
    }

    /** The most housing hexagons this plot may have (4 on a player plot, 10 on a guild plot). */
    public static int maxHouse(HubPlotRecord plot) {
        return com.hexvane.eterniamod.hexplots.PlotRules.current().tier(plot.getGuildOwnerUuid() != null).houseMax();
    }

    public static int stationsPerHexagon(HubPlotRecord plot) {
        return com.hexvane.eterniamod.hexplots.PlotRules.current().tier(plot.getGuildOwnerUuid() != null).unitsPerHexagon();
    }

    /** The most production hexagons this plot may have (6 on a player plot, 12 on a guild plot). */
    public static int maxProduction(HubPlotRecord plot) {
        return com.hexvane.eterniamod.hexplots.PlotRules.current().tier(plot.getGuildOwnerUuid() != null).productionMax();
    }

    /** The hexagons the plot's house stands on. Empty when there is no house. */
    public static Set<HexCoord> houseCells(EterniaModPlugin plugin, HubPlotRecord plot) {
        var rect = houseRect(plugin, plot);
        return rect == null ? Set.of() : new HashSet<>(plot.getCells().lattice().cellsTouching(rect));
    }

    private static com.hexvane.eterniamod.housing.PlotRect houseRect(EterniaModPlugin plugin, HubPlotRecord plot) {
        if (!plot.hasBuilding()) return null;
        var house = plot.getBuilding();
        var def = plugin.getBuildingCatalog().get(house.getBuildingId());
        var buffer = def == null ? null : PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
        if (buffer == null) return null;
        return HexPlacement.rect(PlotFootprintUtil.computeFootprint(
            new Vector3i(house.getAnchorX(), house.getAnchorY(), house.getAnchorZ()), house.resolveRotationYaw(), buffer));
    }

    /** The hexagons that hold at least one station. */
    public static Set<HexCoord> stationCells(EterniaModPlugin plugin, HubPlotRecord plot) {
        var out = new HashSet<HexCoord>();
        for (HubPlotProp prop : plot.getProps()) {
            var def = plugin.getPropCatalog().get(prop.getPropId());
            if (def != null && HexPlacement.isGenerator(def)) out.add(HexPlacement.standingCell(plot.getCells().lattice(), prop, def));
        }
        return out;
    }
}

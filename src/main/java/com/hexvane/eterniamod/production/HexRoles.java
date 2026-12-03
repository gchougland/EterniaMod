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
        var house = houseCells(plugin, plot);
        PlotRoles roles;
        boolean changed;
        synchronized (state) {
            roles = PlotRoles.resolve(plot.getCells(), state.plot().roles, house, Map.of(), maxProduction(plot));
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

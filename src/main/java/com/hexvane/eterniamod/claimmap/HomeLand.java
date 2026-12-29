package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.*;
import com.hexvane.eterniamod.housing.HousingBiomes;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.housing.relocation.HexRelocation;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.pathtool.SplineRoadTool;
import com.hexvane.eterniamod.placement.HexPlacement;
import com.hexvane.eterniamod.production.HexRoles;
import com.hexvane.eterniamod.production.PlotRoles;
import com.hexvane.eterniamod.runtime.WorldDisplayNames;
import com.hexvane.eterniamod.wildland.SharedLand;
import com.hexvane.eterniamod.wildland.WildLand;
import com.hexvane.eterniamod.wildland.WildLandIndex;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import java.util.function.Predicate;

/**
 * The part of a world the Home map shows, read once on that world's thread and never changed, so the page can show land
 * the player is not standing on. {@code wild} is ground no plot may use and {@code spots} where the packed plot being set
 * down fits. In an adventure world {@code claims} and {@code kept} replace the plots.
 */
public record HomeLand(String world, String worldName, ClaimMapGeometry map, HexLandView view, Map<UUID, Plot> plots,
                       Set<HexCoord> wild, Set<HexCoord> spots, boolean roadWork, boolean closed, List<PlotRect> roads,
                       boolean adventure, Map<HexCoord, WildLandIndex.Land> claims, Set<HexCoord> kept) {
    private static final int PACKED_RADIUS = 7, PACKED_LIMIT = 60, FREE_LOOKUPS = 400;

    /** One of the viewer's plots as it stands: its hexes, the houses standing on each hex, and the stations on each hex. */
    public record Plot(PlotRoles roles, Map<HexCoord, List<String>> houses, Map<HexCoord, Map<String, Integer>> stations) {}

    /** The packed plot being set down. */
    public record Packed(PlotCells cells, HexClaimRules.Kind kind) {}

    /** World thread of {@code world}. Null when the world has no housing land. */
    static HomeLand housing(EterniaModPlugin plugin, World world, HexLandView view, ClaimMapGeometry map, UUID player, UUID guild,
            Predicate<HexCoord> allowed, Packed packed) {
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var plots = new HashMap<UUID, Plot>();
        for (var info : view.plots().values()) {
            boolean own = info.ownerKind() == HexLandView.OwnerKind.PLAYER ? player.equals(info.ownerId()) : guild != null && guild.equals(info.ownerId());
            HubPlotRecord record = own ? manager.getPlot(info.plotId()) : null;
            var roles = record == null ? null : HexRoles.of(plugin, record);
            if (roles != null) plots.put(info.plotId(), new Plot(roles, houses(plugin, record), stations(plugin, record)));
        }
        var wild = new HashSet<HexCoord>();
        for (HexCoord cell : map.visibleCells()) if (!allowed.test(cell)) wild.add(cell);
        boolean roadWork = !SplineRoadTool.pendingRects(world.getName()).isEmpty();
        var spots = new HashSet<HexCoord>();
        if (packed != null && !roadWork) {
            var middle = map.cellAtPixel(map.pixelWidth() / 2.0, map.pixelHeight() / 2.0);
            for (var spot : HexRelocation.destinations(view.land(), packed.kind(), packed.cells(), Set.of(), middle, PACKED_RADIUS, PACKED_LIMIT, allowed))
                spots.addAll(spot.cells());
        }
        var roads = new ArrayList<PlotRect>();
        plugin.getInfrastructure().world(world.getName()).ifPresent(plan -> { roads.addAll(plan.roads()); roads.addAll(plan.portals()); });
        return new HomeLand(world.getName(), WorldDisplayNames.name(world.getName()), map, view, Map.copyOf(plots), Set.copyOf(wild), Set.copyOf(spots),
            roadWork, plugin.getClaimClosures().isClosed(world.getName()), List.copyOf(roads), false, Map.of(), Set.of());
    }

    private static Map<HexCoord, List<String>> houses(EterniaModPlugin plugin, HubPlotRecord plot) {
        var out = new HashMap<HexCoord, List<String>>();
        for (var house : plot.getBuildings())
            for (var cell : HexRoles.houseCells(plugin, plot, house)) out.computeIfAbsent(cell, c -> new ArrayList<>()).add("eternia:house/" + house.getBuildingId());
        return out;
    }

    /** The land around {@code map} in an adventure world, where hexes are claimed one by one. */
    static HomeLand adventure(EterniaModPlugin plugin, World world, ClaimMapGeometry map) {
        var blocked = WildLand.blocked(plugin, world.getName());
        var kept = new HashSet<HexCoord>();
        for (HexCoord cell : map.visibleCells()) if (blocked.test(cell)) kept.add(cell);
        return new HomeLand(world.getName(), WorldDisplayNames.name(world.getName()), map, null, Map.of(), Set.of(), Set.of(), false, false, List.of(),
            true, WildLandIndex.world(world.getName()), Set.copyOf(kept));
    }

    /** The same land with the Forgotten Temples and Outlander mines kept free too. Not on a world thread: finding them can take a moment. */
    HomeLand withSharedLand(World in) {
        var all = new HashSet<>(SharedLand.among(in, map.lattice(), map.visibleCells()));
        if (all.isEmpty()) return this;
        all.addAll(kept);
        return new HomeLand(world, worldName, map, view, plots, wild, spots, roadWork, closed, roads, adventure, claims, Set.copyOf(all));
    }

    /**
     * The nearest free hex beside a street that homes may go on, or null. {@code skip} leaves out spots already shown.
     * World thread, because an unloaded river world is asked about its ground.
     */
    static HexCoord freeSpot(HexLandView view, Predicate<HexCoord> allowed, double x, double z, Set<HexCoord> skip) {
        var free = new HashSet<HexCoord>();
        for (HexCoord street : view.streetCells()) for (HexCoord cell : street.neighbors())
            if (!skip.contains(cell) && view.isFrontage(cell) && view.isFree(cell)) free.add(cell);
        var lattice = view.lattice();
        return free.stream().sorted(Comparator.comparingDouble(cell -> {
            double dx = lattice.centerX(cell) - x, dz = lattice.centerZ(cell) - z;
            return dx * dx + dz * dz;
        })).limit(FREE_LOOKUPS).filter(allowed).findFirst().orElse(null);
    }

    static Predicate<HexCoord> allowed(World world, HexLattice lattice) { return HousingBiomes.preview(world, lattice); }

    private static Map<HexCoord, Map<String, Integer>> stations(EterniaModPlugin plugin, HubPlotRecord plot) {
        var out = new HashMap<HexCoord, Map<String, Integer>>();
        for (var prop : plot.getProps()) {
            var def = plugin.getPropCatalog().get(prop.getPropId());
            if (def == null || !HexPlacement.isGenerator(def)) continue;
            out.computeIfAbsent(HexPlacement.standingCell(plot.getCells().lattice(), prop, def), c -> new TreeMap<>())
                .merge("eternia:prop/" + prop.getPropId(), 1, Integer::sum);
        }
        return out;
    }
}

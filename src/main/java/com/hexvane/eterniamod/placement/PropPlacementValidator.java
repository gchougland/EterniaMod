package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.housing.HousingCustody;
import com.hexvane.eterniamod.hub.HubPlotFootprint;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.prefab.PropPrefabOps;
import com.hexvane.eterniamod.prop.PropDefinition;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.world.World;
import java.nio.file.Path;
import java.util.UUID;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.joml.Vector3i;

public final class PropPlacementValidator {
    private PropPlacementValidator() {}

    @Nullable
    public static String validate(
        @Nonnull World world,
        @Nonnull HubPlotRecord plot,
        @Nonnull UUID playerUuid,
        @Nonnull Vector3i previewSignAnchor,
        @Nonnull Rotation prefabYaw,
        @Nonnull PropDefinition def
    ) {
        return validateInternal(world,plot,playerUuid,previewSignAnchor,prefabYaw,def);
    }
    public static String preview(World world,HubPlotRecord plot,UUID playerUuid,Vector3i previewSignAnchor,Rotation prefabYaw,PropDefinition def){return validateInternal(world,plot,playerUuid,previewSignAnchor,prefabYaw,def);}
    private static String validateInternal(World world,HubPlotRecord plot,UUID playerUuid,Vector3i previewSignAnchor,Rotation prefabYaw,PropDefinition def){
        var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
        if (plugin == null || !com.hexvane.eterniamod.housing.HousingAccess.canNow(plugin,plot,playerUuid,HousingCustody.placementCapability(def))) {
            return "notYourPlot";
        }
        if(def.getId().equals("guild_waygate")&&!com.hexvane.eterniamod.runtime.GuildWaygate.canPlaceNow(plugin,plot,com.hexvane.eterniamod.housing.HousingAccess.owner(plot)))return "notYourPlot";
        if (def.getCategory().equals("addition") && !com.hexvane.eterniamod.housing.HousingAccess.canNow(plugin,plot,playerUuid,"housing.addition")) return "notYourPlot";
        return geometry(world,plot,previewSignAnchor,prefabYaw,def);
    }

    /** Inclusive block bounds must overlap or share a face. Touching only at a corner is detached. */
    static boolean additionTouches(HubPlotFootprint a, HubPlotFootprint b) {
        return separation(a.getMinX(),a.getMaxX(),b.getMinX(),b.getMaxX())
            + separation(a.getMinY(),a.getMaxY(),b.getMinY(),b.getMaxY())
            + separation(a.getMinZ(),a.getMaxZ(),b.getMinZ(),b.getMaxZ()) <= 1;
    }
    private static long separation(int amin,int amax,int bmin,int bmax) {
        return Math.max(0L, Math.max((long)amin-bmax,(long)bmin-amax));
    }

    public static String geometry(World world, HubPlotRecord plot, Vector3i previewSignAnchor, Rotation prefabYaw, PropDefinition def) {
        var plugin = com.hexvane.eterniamod.EterniaModPlugin.get();
        String prefabKey = HexPlacement.isGenerator(def) ? com.hexvane.eterniamod.production.StationPlacement.prefab(def, previewSignAnchor.y - com.hexvane.eterniamod.EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR) : def.getPrefabPath();
        Path prefabPath = PrefabResolveUtil.resolvePrefabPath(prefabKey);
        if (prefabPath == null) {
            return "prefabMissing";
        }
        IPrefabBuffer buf = PrefabResolveUtil.resolvePrefabBuffer(prefabKey);
        if (buf == null) {
            return "prefabMissing";
        }
        Vector3i propAnchor = def.resolvePrefabAnchorWorld(previewSignAnchor, prefabYaw);
        HubPlotFootprint propFp = PlotFootprintUtil.computePropFootprint(propAnchor, prefabYaw, buf);
        HubPlotFootprint plotFp = plot.getFootprint();
        boolean station = HexPlacement.isGenerator(def);
        boolean building = station || def.getCategory().equals("addition");
        int ceiling = building ? plot.buildingCeilingY() : Integer.MAX_VALUE;
        if (propFp.getMaxY() > ceiling) return "buildingTooHigh";
        if (def.getCategory().equals("addition")) {
            if (!plot.hasBuilding()) return "needsHouse";
            if (plot.isHex()) {
                String hex = HexPlacement.structure(plot.getCells(), HexPlacement.rect(propFp), plugin.getInfrastructure().structureRoads(world.getName()), com.hexvane.eterniamod.hexplots.HexPlotSettings.current().houseSetback());
                if (hex != null) return hex;
            } else {
            var result = com.hexvane.eterniamod.housing.HousingRules.structure(
                com.hexvane.eterniamod.housing.NativeHousingChecks.rect(plotFp),com.hexvane.eterniamod.housing.NativeHousingChecks.rect(propFp),
                plugin.getInfrastructure().structureRoads(world.getName()));
            if (!result.valid()) return result.code();
            }
            // It may belong to any house here. The best answer counts: it fits one, or it meets one the wrong way, or it meets none.
            String problem = "prefabMissing";
            for (var house : plot.getBuildings()) {
                String here = houseProblem(plugin, plot, house, def, propFp, propAnchor, prefabYaw);
                if (here == null) { problem = null; break; }
                if (problem.equals("prefabMissing") || problem.equals("additionDetached") && !here.equals("prefabMissing")) problem = here;
            }
            if (problem != null) return problem;
        }
        if (plot.isHex()) {
            if (!def.getCategory().equals("addition")) {
                var cells = plot.getCells();var rect = HexPlacement.rect(propFp);boolean generator = HexPlacement.isGenerator(def);
                String hex = !generator && com.hexvane.eterniamod.domain.DecorationUnlock.applies("eternia:prop/" + def.getId())
                    ? (com.hexvane.eterniamod.hexplots.HexFit.fits(cells.lattice(), cells.cells(), rect, 0) ? null : HexPlacement.OUTSIDE)
                    : HexPlacement.prop(cells, rect, HexPlacement.standingCell(cells.lattice(), rect), generator,
                    HexPlacement.countPerCell(plugin, plot, generator), com.hexvane.eterniamod.hexplots.HexPlotSettings.current(),
                    com.hexvane.eterniamod.production.HexRoles.stationsPerHexagon(plot));
                if (hex != null) return hex;
            }
        } else if (!plotFp.containsFootprintHorizontal(propFp)) {
            return "outsidePlot";
        }
        if (!PlotFootprintUtil.hasSolidVoxels(prefabYaw, buf)) {
            return "prefabMissing";
        }
        // A station cuts into the ground like a house does, so solid ground under it is expected, not in the way.
        if (station) {
            String refused = com.hexvane.eterniamod.production.StationPlacement.check(plugin, world, plot, def, propFp);
            if (refused != null) return refused;
        } else if (def.isSunken()) {
            if (!PropPrefabOps.canDig(world, propAnchor, prefabYaw, buf)) return "blocked";
            // Decorations made only of entities leave no blocks to find, but would be left hanging over the hole.
            var written = PlotFootprintUtil.computeWritten(propAnchor, prefabYaw, buf);
            for (var other : PlotHouses.taken(plugin, plot)) if (!other.wholeColumn() && other.blocks(written)) return "blocked";
        } else if (!PropPrefabOps.canPlaceSolids(world, propAnchor, prefabYaw, buf)) {
            return "blocked";
        }
        String mutation = com.hexvane.eterniamod.housing.NativeHousingChecks.mutation(world, plot, propAnchor, prefabYaw, buf, HexPlacement.digs(def), ceiling);
        if (mutation != null) return mutation;
        return null;
    }

    /** Why an addition does not fit this house, or null when it does. */
    private static String houseProblem(com.hexvane.eterniamod.EterniaModPlugin plugin, HubPlotRecord plot, com.hexvane.eterniamod.hub.HubPlotBuilding house,
            PropDefinition def, HubPlotFootprint propFp, Vector3i propAnchor, Rotation prefabYaw) {
        var houseDef = plugin.getBuildingCatalog().get(house.getBuildingId());
        var houseFp = PlotHouses.footprint(plugin, house);
        if (houseFp == null) return "prefabMissing";
        if (!additionTouches(houseFp, propFp)) return "additionDetached";
        String socket = houseDef.socketProblem(def.getId(), house.anchor(), house.resolveRotationYaw(), propAnchor, prefabYaw);
        if (socket != null) return socket;
        if (houseDef.hasAdditionSockets()) {
            for (var placed : plot.getProps()) {
                if (placed.getAnchorX() != propAnchor.x || placed.getAnchorY() != propAnchor.y || placed.getAnchorZ() != propAnchor.z) continue;
                var other = plugin.getPropCatalog().get(placed.getPropId());
                if (other != null && "addition".equals(other.getCategory())) return "additionOccupied";
            }
        }
        return null;
    }
}

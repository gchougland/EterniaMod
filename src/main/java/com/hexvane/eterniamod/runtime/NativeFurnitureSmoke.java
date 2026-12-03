package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.placement.*;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import org.joml.Vector3i;

/** Runs in the disposable native acceptance world with actual starter inventory and world blocks. */
final class NativeFurnitureSmoke {
    static void run(EterniaModPlugin plugin, World world) throws Exception {
        UUID actor = UUID.randomUUID();
        var owner = Owner.player(actor);
        plugin.getRuntime().welcome(actor, "FurnitureTester");
        var property = PropWork.world(world, () -> plugin.getClaims().submitRectangle(world,actor,new PlotRect(8,8,24,24),
            0,HousingRules.Scope.PUBLIC,false,UUID.randomUUID())).join();
        var manager = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin));
        var plot = PropWork.world(world, () -> manager.getPlot(property));
        var anchor = new Vector3i(20,2,20);
        var preview = new Vector3i(anchor).add(0, com.hexvane.eterniamod.EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR, 0);
        var before = PropWork.world(world, () -> footprint(world,anchor));
        int tested = 0;
        for (String content : plugin.getServices().starters().free()) {
            if (!content.matches("eternia:prop/(village|lumberjack|tavern)_.*")) continue;
            var id = content.substring(content.indexOf('/')+1);
            var def = plugin.getPropCatalog().get(id);
            var buffer = PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
            String expected = def.getPrefabPath().substring(def.getPrefabPath().lastIndexOf('/')+1).replace(".prefab.json","");
            UUID instance = null;
            var rotations = new HashSet<Integer>();
            for (Rotation yaw : Rotation.values()) {
                var snapshot = PropWork.world(world,plot::snapshot);
                var placed = PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,snapshot,actor,def,def.resolvePrefabAnchorWorld(preview,yaw),yaw,
                    buffer,owner,instance,() -> {
                        String refusal = PropPlacementValidator.geometry(world,plot,preview,yaw,def);
                        if (refusal != null) throw new AssertionError(id + " " + yaw + ": " + refusal);
                    }).join();
                if (instance != null && !instance.equals(placed)) throw new AssertionError(id + " lost its identity");
                instance = placed;
                var prop = PropWork.world(world, () -> {
                    String actual = ChunkSectionBlockUtil.blockType(world,anchor.x,anchor.y,anchor.z).getId();
                    if (!expected.equals(actual)) throw new AssertionError(id + " placed " + actual);
                    rotations.add(ChunkSectionBlockUtil.rotationIndex(world,anchor.x,anchor.y,anchor.z));
                    return plot.getProps().getFirst();
                });
                PropPackageCommit.packOnPlot(plugin,world,manager,plot,PropWork.world(world,plot::snapshot),
                    actor,prop,() -> {},custody -> false).join();
                if (!before.equals(PropWork.world(world, () -> footprint(world,anchor))))
                    throw new AssertionError(id + " left blocks after pickup at " + yaw);
                var packed = plugin.getServices().provenance().find(instance).orElseThrow();
                if (!packed.state().equals("PACKED") || !packed.owner().equals(owner))
                    throw new AssertionError(id + " did not return to its owner");
            }
            if (rotations.size()!=4) throw new AssertionError(id + " had rotations " + rotations);
            tested++;
        }
        if (tested!=20) throw new AssertionError("Expected 20 starter furniture pieces, got "+tested);
        plugin.getLogger().atInfo().log("ETERNIA_STARTER_FURNITURE_PASS: 20 pieces placed and packed in all four orientations");
    }

    private static List<Integer> footprint(World world, Vector3i anchor) {
        var cells = new ArrayList<Integer>();
        for (int x=anchor.x-3;x<=anchor.x+3;x++) for(int z=anchor.z-3;z<=anchor.z+3;z++) {
            for (int y=anchor.y-1;y<=anchor.y+4;y++) {
                cells.add(ChunkSectionBlockUtil.blockId(world,x,y,z));
                cells.add(ChunkSectionBlockUtil.filler(world,x,y,z));
                cells.add(ChunkSectionBlockUtil.rotationIndex(world,x,y,z));
            }
        }
        return cells;
    }
}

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
        if("yard-trees".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var yardBefore=PropWork.world(world,()->footprint(world,anchor,9,12));
            for(var tree:com.hexvane.eterniamod.prop.VanillaFurniture.sets().get("Trees")) {
                var def=plugin.getPropCatalog().get(tree.id());
                var buffer=Objects.requireNonNull(PrefabResolveUtil.resolvePrefabBuffer(tree.prefab()),tree.prefab());
                var rotation=Rotation.Ninety;
                String content="eternia:prop/"+tree.id();
                if(plugin.getServices().ownership().available(owner,content)!=0)
                    throw new AssertionError("Expected no tree inventory for "+tree.id());
                var copies=new ArrayList<UUID>();
                for(var origin:List.of(anchor,new Vector3i(12,2,12))) {
                    var sign=new Vector3i(origin).add(0,com.hexvane.eterniamod.EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR,0);
                    copies.add(PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,PropWork.world(world,plot::snapshot),actor,
                        def,def.resolvePrefabAnchorWorld(sign,rotation),rotation,buffer,owner,null,()->{
                            var refusal=PropPlacementValidator.geometry(world,plot,sign,rotation,def);
                            if(refusal!=null) throw new AssertionError(tree.id()+": "+refusal);
                        }).join());
                }
                var standing=plugin.getServices().provenance().instances(property).stream()
                    .filter(i->content.equals(i.contentId()) && "PLACED".equals(i.state())).toList();
                if(copies.getFirst().equals(copies.getLast()) || standing.size()!=2
                    || standing.stream().anyMatch(i->!i.sourceReference().equals("unlock:"+content)))
                    throw new AssertionError("Expected two free standing copies of "+tree.id());
                for(var placed:copies) {
                    var prop=PropWork.world(world,()->plot.getProps().stream()
                        .filter(item->item.getInstanceId().equals(placed)).findFirst().orElseThrow());
                    PropPackageCommit.packOnPlot(plugin,world,manager,plot,PropWork.world(world,plot::snapshot),actor,prop,()->{},custody->false).join();
                }
                if(!yardBefore.equals(PropWork.world(world,()->footprint(world,anchor,9,12)))) throw new AssertionError("Tree did not pack: "+tree.id());
            }
            plugin.getLogger().atInfo().log("ETERNIA_YARD_TREES_PASS");
            return;
        }
        bedAgainstWall(plugin,world,plot,preview);
        // A newly added set is available without grants, including when another copy is standing.
        var chair=plugin.getPropCatalog().get("ancient_chair");
        if(plugin.getServices().ownership().available(owner,"eternia:prop/ancient_chair")!=0) throw new AssertionError("Fixture already owns this chair");
        var chairBuffer=PrefabResolveUtil.resolvePrefabBuffer(chair.getPrefabPath());
        for(int x:List.of(14,16)){
            var at=new Vector3i(x,2,14);
            PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,PropWork.world(world,plot::snapshot),actor,chair,at,Rotation.None,
                chairBuffer,owner,null,()->{
                    if(!com.hexvane.eterniamod.prefab.PropPrefabOps.canPlaceSolids(world,at,Rotation.None,chairBuffer)) throw new AssertionError("Fixture position occupied");
                }).join();
        }
        var copies=plugin.getServices().provenance().instances(property).stream().filter(i->i.contentId().equals("eternia:prop/ancient_chair")).toList();
        if(copies.size()!=2 || copies.stream().anyMatch(i->!i.sourceReference().equals("unlock:eternia:prop/ancient_chair")))
            throw new AssertionError("Repeated furniture placement did not retain separate instances");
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
                    return plot.getProps().stream().filter(p->p.getInstanceId().equals(placed)).findFirst().orElseThrow();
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

    /** A bed whose head cell is free but whose foot would sit inside a wall is refused, in every orientation. */
    private static void bedAgainstWall(EterniaModPlugin plugin, World world, com.hexvane.eterniamod.hub.HubPlotRecord plot, Vector3i preview) throws Exception {
        var bed=plugin.getPropCatalog().get("village_bed");
        var buffer=Objects.requireNonNull(PrefabResolveUtil.resolvePrefabBuffer(bed.getPrefabPath()),bed.getPrefabPath());
        for(Rotation yaw:Rotation.values()) {
            var origin=bed.resolvePrefabAnchorWorld(preview,yaw);
            var fp=PlotFootprintUtil.computePropFootprint(origin,yaw,buffer);
            // The bed's other half: the footprint cell furthest from the anchor on the floor.
            Vector3i foot=null;
            for(int x=fp.getMinX();x<=fp.getMaxX();x++) for(int z=fp.getMinZ();z<=fp.getMaxZ();z++)
                if((x!=origin.x||z!=origin.z)&&(foot==null||Math.abs(x-origin.x)+Math.abs(z-origin.z)>Math.abs(foot.x-origin.x)+Math.abs(foot.z-origin.z)))
                    foot=new Vector3i(x,origin.y,z);
            if(foot==null) throw new AssertionError("Bed footprint is one cell at "+yaw+": "+fp);
            var wall=foot;
            String clear=PropWork.world(world,()->PropPlacementValidator.geometry(world,plot,preview,yaw,bed));
            if(clear!=null) throw new AssertionError("Bed refused on open floor at "+yaw+": "+clear);
            String walled=PropWork.world(world,()->{
                if(!ChunkSectionBlockUtil.setBlockByKey(world,wall.x,wall.y,wall.z,"Rock_Stone",0)) throw new AssertionError("Could not build the wall");
                try { return PropPlacementValidator.geometry(world,plot,preview,yaw,bed); }
                finally { ChunkSectionBlockUtil.setBlockEmpty(world,wall.x,wall.y,wall.z,0); }
            });
            if(!"blocked".equals(walled)) throw new AssertionError("Bed foot inside a wall was allowed at "+yaw+": "+walled);
        }
        plugin.getLogger().atInfo().log("ETERNIA_BED_WALL_PASS");
    }

    static void catalog() throws Exception {
        for(var set:com.hexvane.eterniamod.prop.VanillaFurniture.sets().values()) for(var piece:set){
            if(piece.set().equals("Trees")) {
                Objects.requireNonNull(PrefabResolveUtil.resolvePrefabBuffer(piece.prefab()),piece.prefab());
                continue;
            }
            String id=piece.block();
            var block=com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.getAssetMap().getAsset(id);
            if(block==null) throw new AssertionError("Missing furniture block "+id);
            var boxes=com.hypixel.hytale.server.core.asset.type.blockhitbox.BlockBoundingBoxes.getAssetMap().getAsset(block.getHitboxTypeIndex());
            List<Map<String,Object>> cells=new ArrayList<>();
            cells.add(Map.of("x",0,"y",0,"z",0,"name",id));
            com.hypixel.hytale.server.core.util.FillerBlockUtil.forEachFillerBlock(boxes.get(0),(x,y,z)->{
                int filler=com.hypixel.hytale.server.core.util.FillerBlockUtil.pack(x,y,z);
                if(filler!=0) cells.add(Map.of("x",x,"y",y,"z",z,"name",id,"filler",filler));
            });
            var loaded=PrefabResolveUtil.resolvePrefabBuffer(piece.prefab());
            var actual=new HashSet<String>();
            loaded.forEach(com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer.iterateAllColumns(),
                (x,y,z,b,h,s,r,f,t,fluid,level)->actual.add(x+","+y+","+z+","+f+","+com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.getAssetMap().getAsset(b).getId()),
                null,null,new com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferCall(new com.hypixel.hytale.math.util.FastRandom(),com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(Rotation.None)));
            var expected=new HashSet<String>();
            for(var cell:cells) expected.add(cell.get("x")+","+cell.get("y")+","+cell.get("z")+","+cell.getOrDefault("filler",0)+","+id);
            if(!actual.equals(expected)) throw new AssertionError("Furniture footprint differs for "+id);
        }
    }

    private static List<Integer> footprint(World world, Vector3i anchor) {
        return footprint(world,anchor,3,4);
    }

    private static List<Integer> footprint(World world, Vector3i anchor,int radius,int height) {
        var cells = new ArrayList<Integer>();
        for (int x=anchor.x-radius;x<=anchor.x+radius;x++) for(int z=anchor.z-radius;z<=anchor.z+radius;z++) {
            for (int y=anchor.y-1;y<=anchor.y+height;y++) {
                cells.add(ChunkSectionBlockUtil.blockId(world,x,y,z));
                cells.add(ChunkSectionBlockUtil.filler(world,x,y,z));
                cells.add(ChunkSectionBlockUtil.rotationIndex(world,x,y,z));
            }
        }
        return cells;
    }
}

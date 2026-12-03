package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.OwnershipService;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.UUID;
import org.joml.Vector3i;

/** Compares the ghost packet, including a position-only update, to real blocks after placement. */
public final class NativeCabinPreviewSmoke {
    private NativeCabinPreviewSmoke() {}

    public static void run(EterniaModPlugin plugin, World world) throws Exception {
        var cabin = plugin.getBuildingCatalog().get("log_cabin");
        var prefab = PrefabResolveUtil.resolvePrefabBuffer(cabin.getPrefabPath());
        int checked = 0;
        for (int step = 0; step < 4; step++) {
            var actor = UUID.randomUUID();
            var owner = Owner.player(actor);
            plugin.getRuntime().welcome(actor,"CabinTester"+step);
            plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("cabin-room-"+step, owner,
                "eternia:plot/personal_32",OwnershipService.Kind.CAPABILITY,1,null));
            var rect = new PlotRect(8 + 56*(step%2),8 + 42*(step/2),32,32);
            var id = PropWork.world(world,()->plugin.getClaims().submitRectangle(world,actor,rect,0,HousingRules.Scope.PUBLIC,true,UUID.randomUUID())).join();
            var plot = PropWork.world(world,()->EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(id).snapshot());
            var anchor = new Vector3i(rect.x()+14,3,rect.z()+14);
            var session = new BuildingPlacementSession(world,id,anchor,0,cabin.getId());
            session.setRotationSteps(step);
            var yaw = session.getPrefabYaw();
            var payload = BuildingPlacementClientPrefabPreview.resolvePayload(cabin.getPrefabPath(),step,session);
            if (payload==null) throw new AssertionError("No cabin preview payload");
            var full = BuildingPlacementClientPrefabPreview.previewPacket(cabin.resolvePrefabAnchorWorld(anchor,yaw),payload);
            session.setAnchor(new Vector3i(anchor).add(2,1,1));
            var origin = cabin.resolvePrefabAnchorWorld(session.getAnchor(),yaw);
            var moved = BuildingPlacementClientPrefabPreview.previewPacket(origin,null);
            if (!moved.position.equals(new org.joml.Vector3f(full.position).add(2,1,1)) || moved.blocksChange!=null)
                throw new AssertionError("Moving the ghost changed its offset or block data");
            var house = NativePlacementTransactions.place(plugin,world,plot,actor,cabin.getId(),origin,yaw,prefab,true);
            NativePlacementTransactions.complete(plugin,house.operation());
            checked += PropWork.world(world,()->{
                int count=0;
                for (var cell:full.blocksChange) {
                    if(cell.block<=0) continue;
                    int x=(int)moved.position.x()+cell.x, y=(int)moved.position.y()+cell.y, z=(int)moved.position.z()+cell.z;
                    if(ChunkSectionBlockUtil.blockId(world,x,y,z)!=cell.block)
                        throw new AssertionError("Cabin preview differs at "+x+","+y+","+z+" for "+yaw);
                    count++;
                }
                if(count==0) throw new AssertionError("Empty cabin preview");
                return count;
            });
        }
        plugin.getLogger().atInfo().log("ETERNIA_CABIN_PREVIEW_PASS: %d solid preview blocks matched four moved and rotated cabins",checked);
    }
}

package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.*;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.placement.*;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import org.joml.Vector3i;

/** Runs only in NativeSmoke's fresh loopback world. */
final class NativePorchSmoke {
    static void run(EterniaModPlugin plugin, World world) throws Exception {
        var actor=UUID.randomUUID(); var owner=Owner.player(actor); var services=plugin.getServices();
        plugin.getRuntime().welcome(actor,"PorchTester");
        services.ownership().grant(new OwnershipService.GrantRequest("porch-fixture-room",owner,"eternia:plot/personal_32",OwnershipService.Kind.CAPABILITY,1,null));
        var property=PropWork.world(world,()->plugin.getClaims().submitRectangle(world,actor,new PlotRect(8,8,32,32),0,HousingRules.Scope.PUBLIC,true,UUID.randomUUID())).join();
        var manager=PropWork.world(world,()->EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin));
        var plot=PropWork.world(world,()->manager.getPlot(property));
        var cabin=plugin.getBuildingCatalog().get("log_cabin");
        var porch=plugin.getPropCatalog().get("log_cabin_porch");
        var at=new Vector3i(23,1,23);
        var deck=new Vector3i(at).add(6,0,0);
        var sign=new Vector3i(deck).add(0,EterniaModConstants.PLOT_SIGN_BLOCK_Y_ABOVE_LOGICAL_ANCHOR,0);
        var yaw=Rotation.None;
        var house=NativePlacementTransactions.place(plugin,world,plot,actor,cabin.getId(),at,yaw,PrefabResolveUtil.resolvePrefabBuffer(cabin.getPrefabPath()),true);
        PropWork.world(world,()->{
            plot.setBuilding(new HubPlotBuilding(cabin.getId(),at.x,at.y,at.z,yaw,List.of()));
            manager.updatePlot(plot);return manager.saveAsync();
        }).join();
        services.housing().updateBuildingPresent(property,true);
        NativePlacementTransactions.complete(plugin,house.operation());
        PropWork.world(world,()->{
            String reason=PropPlacementValidator.preview(world,plot,actor,sign,yaw,porch);
            if(reason!=null)throw new AssertionError("Porch preview rejected: "+reason);
            return null;
        });
        Runnable validate=()->{
            String reason=PropPlacementValidator.geometry(world,plot,sign,yaw,porch);
            if(reason!=null)throw new AssertionError("Porch socket rejected: "+reason);
        };
        String content="eternia:prop/"+porch.getId();
        if(services.ownership().available(owner,content)!=1)throw new AssertionError("Missing free porch");
        int ground=PropWork.world(world,()->ChunkSectionBlockUtil.blockId(world,deck.x,deck.y,deck.z));
        var instance=PropWork.world(world,()->PropPlacementCommit.placeOnPlot(plugin,world,manager,plot,plot.snapshot(),actor,porch,deck,yaw,
            PrefabResolveUtil.resolvePrefabBuffer(porch.getPrefabPath()),owner,null,validate)).join();
        PropWork.world(world,()->{
            if(!"Wood_Hardwood_Planks".equals(ChunkSectionBlockUtil.blockType(world,deck.x,deck.y,deck.z).getId())
                ||ChunkSectionBlockUtil.blockId(world,deck.x,deck.y+1,deck.z)!=0)throw new AssertionError("Porch walkway obstructed");
            if(!"additionOccupied".equals(PropPlacementValidator.preview(world,plot,actor,sign,yaw,porch)))throw new AssertionError("Occupied porch socket accepted");
            return PropPackageCommit.packOnPlot(plugin,world,manager,plot,plot.snapshot(),actor,plot.getProps().getFirst(),()->{},custody->false);
        }).join();
        PropWork.world(world,()->{
            validate.run();
            if(ChunkSectionBlockUtil.blockId(world,deck.x,deck.y,deck.z)!=ground || !plot.hasBuilding() || !plot.getProps().isEmpty())
                throw new AssertionError("Packing the porch changed the cabin or ground");
            return null;
        });
        if(!services.provenance().find(instance).orElseThrow().state().equals("PACKED"))throw new AssertionError("Porch custody lost");
        plugin.getLogger().atInfo().log("ETERNIA_PORCH_PASS: starter porch placed, open walkway, duplicate refused, packed with cabin and socket intact");
    }
}

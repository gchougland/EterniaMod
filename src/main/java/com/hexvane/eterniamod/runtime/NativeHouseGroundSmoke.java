package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import org.joml.Vector3i;

/** Only run in NativeSmoke's fresh file-backed housing world. */
final class NativeHouseGroundSmoke {
    static void run(EterniaModPlugin plugin, World world) throws Exception {
        // Keep natural grass decay separate from the terrain changes made by the house transaction.
        PropWork.world(world, () -> { world.getWorldConfig().setBlockTicking(false); return null; });
        var services = plugin.getServices();
        var actor = UUID.randomUUID();
        plugin.getRuntime().welcome(actor, "HouseTester");
        var guild = services.guilds().create(actor, "House Test Guild", "house-test");
        for (int i = 0; i < 4; i++) {
            var member = UUID.randomUUID();
            plugin.getRuntime().welcome(member, "HouseMember" + i);
            services.guilds().acceptInvite(member, services.guilds().invite(actor, member));
        }
        verify(plugin, world, actor, Owner.player(actor), "stone_cottage", 20, 20, 1, new PlotRect(8,8,24,24));
        verify(plugin, world, actor, Owner.guild(guild.id()), "founders_hall", 72, 32, 2, new PlotRect(48,8,48,48));
    }

    private static void verify(EterniaModPlugin plugin, World world, UUID actor, Owner owner, String id,
                               int x, int z, int floor, PlotRect rect) throws Exception {
        var service = plugin.getServices();
        var scope = owner.kind()==Owner.Kind.GUILD ? HousingRules.Scope.GUILD_ROOT : HousingRules.Scope.PUBLIC;
        var held = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var holder = java.util.concurrent.CompletableFuture.runAsync(() -> service.batch(() -> {
            held.countDown();
            try {
                if (!release.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Claim blocked the world");
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            return null;
        }));
        UUID property;
        try {
            if (!held.await(5,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Storage lock unavailable");
            var submitted = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                plugin.getClaims().submitRectangle(world,actor,rect,0,scope,false,UUID.randomUUID()),world)
                .get(3,java.util.concurrent.TimeUnit.SECONDS);
            java.util.concurrent.CompletableFuture.runAsync(() -> {}, world).get(3,java.util.concurrent.TimeUnit.SECONDS);
            if (submitted.isDone()) throw new AssertionError("Rectangle claim did not wait for storage");
            release.countDown();
            property = submitted.get(60,java.util.concurrent.TimeUnit.SECONDS);
        } finally { release.countDown(); holder.join(); }
        var plot = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property));
        if (!NativePlacementTransactions.owner(plot).equals(owner) || service.housing().slot(property).orElseThrow().state()!=HousingService.State.ACTIVE)
            throw new AssertionError("Rectangle claim did not publish and activate for the requested owner");
        service.ownership().grant(new OwnershipService.GrantRequest("floor:"+id,owner,"eternia:house/"+id,OwnershipService.Kind.UNLOCK,1,null));
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(plugin.getBuildingCatalog().get(id).getPrefabPath());
        var origin = new Vector3i(x,1,z);
        PropWork.world(world, () -> {
            for (int dx=-1; dx<=1; dx++) for (int y=1; y<=floor+dx+2; y++)
                if (!ChunkSectionBlockUtil.setBlockByKey(world,x+dx,y,z,"Soil_Dirt",0))
                    throw new AssertionError("Could not prepare uneven ground for "+id);
            return null;
        });
        var placed = NativePlacementTransactions.place(plugin,world,plot,actor,id,origin,Rotation.None,buffer,true);
        PropWork.world(world, () -> {
            for (int dx=-1; dx<=1; dx++) {
                if (ChunkSectionBlockUtil.blockId(world,x+dx,floor,z)<=0
                    || ChunkSectionBlockUtil.blockId(world,x+dx,floor+1,z)!=0
                    || ChunkSectionBlockUtil.blockId(world,x+dx,floor+2,z)!=0)
                    throw new AssertionError(id+" floor passage obstructed at "+(x+dx)+","+floor+","+z);
            }
            plot.setBuilding(new HubPlotBuilding(id,x,1,z,Rotation.None,List.of()));
            var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
            manager.updatePlot(plot);manager.saveIfDirty();
            return null;
        });
        service.housing().updateBuildingPresent(plot.getPlotId(),true);
        NativePlacementTransactions.complete(plugin,placed.operation());
        var pickup=NativePlacementTransactions.pickup(plugin,world,plot,actor,plot.getPlotId());
        PropWork.world(world, () -> {
            plot.setBuilding(null);
            var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
            manager.updatePlot(plot);manager.saveIfDirty();
            NativePlacementTransactions.snapshots(plugin).verifyExact(world,placed.before(),placed.before().bounds().origin(),Set.of(),true);
            return null;
        });
        service.housing().updateBuildingPresent(plot.getPlotId(),false);
        NativePlacementTransactions.complete(plugin,pickup);
        plugin.getLogger().atInfo().log("ETERNIA_HOUSE_GROUND_PASS: "+id+" three floor columns clear and exact terrain restored");
    }
}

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
        PropWork.world(world, () -> { world.getWorldConfig().setBlockTicking(false); world.getWorldConfig().setCanUnloadChunks(false); return null; });
        var services = plugin.getServices();
        var actor = UUID.randomUUID();
        plugin.getRuntime().welcome(actor, "HouseTester");
        var guild = services.guilds().create(actor, "House Test Guild", "house-test");
        for (int i = 0; i < 4; i++) {
            var member = UUID.randomUUID();
            plugin.getRuntime().welcome(member, "HouseMember" + i);
            services.guilds().acceptInvite(member, services.guilds().invite(actor, member));
        }
        if ("house-grass".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            grassInside(plugin, world, actor);
            return;
        }
        if ("starter-guild-hall".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            verify(plugin, world, actor, Owner.guild(guild.id()), "starter_guild_hall", 72,32,1,new PlotRect(48,8,48,48));
            plugin.getLogger().atInfo().log("ETERNIA_STARTER_GUILD_HALL_PASS");
            return;
        }
        if ("rapid-houses".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            services.ownership().grant(new OwnershipService.GrantRequest("round:plot",Owner.player(actor),"eternia:plot/personal_32",OwnershipService.Kind.CAPABILITY,1,null));
            roundTrips(plugin, world, actor, Owner.player(actor), new PlotRect(8,8,32,32), List.of("autumns_nook", "black_top_tavern", "bluebirds_keep",
                "briars_cottage", "dark_lodge_cabin", "ember_cottage", "golden_eaves_pagoda", "grays_cottage", "mages_rest", "the_cozy_cabin",
                "the_sunset_cottage", "winters_cottage", "founders_house"));
            roundTrips(plugin, world, actor, Owner.guild(guild.id()), new PlotRect(48,8,48,48), List.of("shadow_weave_keep", "guild_hall", "nightshade_manor"));
            plugin.getLogger().atInfo().log("ETERNIA_RAPID_HOUSES_PASS");
            return;
        }
        verify(plugin, world, actor, Owner.player(actor), "stone_cottage", 20, 20, 1, new PlotRect(8,8,24,24));
        verify(plugin, world, actor, Owner.guild(guild.id()), "founders_hall", 72, 32, 2, new PlotRect(48,8,48,48));
    }

    /**
     * The Lightwood Cabin leaves many room cells unwritten. Grass blades standing there must go when it is placed,
     * blades beside the house must stay, and picking the house up must bring the blades back.
     */
    private static void grassInside(EterniaModPlugin plugin, World world, UUID actor) throws Exception {
        var service = plugin.getServices();
        String id = "lightwood_cabin";
        var rect = new PlotRect(8,8,24,24);
        int x = 20, z = 20, grassY = 2;
        UUID property = plugin.getClaims().submitRectangle(world,actor,rect,0,HousingRules.Scope.PUBLIC,false,UUID.randomUUID())
            .get(60,java.util.concurrent.TimeUnit.SECONDS);
        var plot = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property));
        service.ownership().grant(new OwnershipService.GrantRequest("floor:"+id,Owner.player(actor),"eternia:house/"+id,OwnershipService.Kind.UNLOCK,1,null));
        var buffer = PrefabResolveUtil.resolvePrefabBuffer(plugin.getBuildingCatalog().get(id).getPrefabPath());
        var houseColumns = new HashSet<Long>();
        var written = new HashSet<Long>();
        buffer.forEach(com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer.iterateAllColumns(),
            (bx,by,bz,b,h,s,r,f,t,fluid,level) -> {
                if (b==0 && f==0) return;
                houseColumns.add(key(x+bx,0,z+bz));
                written.add(key(x+bx,1+by,z+bz));
            }, null, null, new com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferCall(
                new com.hypixel.hytale.math.util.FastRandom(), com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(Rotation.None)));
        var inside = new ArrayList<int[]>();
        var outside = new ArrayList<int[]>();
        PropWork.world(world, () -> {
            for (int gx = rect.x(); gx < rect.x()+rect.width(); gx++) for (int gz = rect.z(); gz < rect.z()+rect.depth(); gz++) {
                if (!ChunkSectionBlockUtil.setBlockByKey(world,gx,grassY,gz,"Plant_Grass_Lush_Short",0))
                    throw new AssertionError("Could not plant grass at "+gx+","+gz);
                if (houseColumns.contains(key(gx,0,gz))) { if (!written.contains(key(gx,grassY,gz))) inside.add(new int[]{gx,gz}); }
                else outside.add(new int[]{gx,gz});
            }
            return null;
        });
        if (inside.isEmpty() || outside.isEmpty()) throw new AssertionError("House grass test has nothing to check");
        var placed = NativePlacementTransactions.place(plugin,world,plot,actor,id,new Vector3i(x,1,z),Rotation.None,buffer,true);
        PropWork.world(world, () -> {
            for (var c : inside) {
                var type = ChunkSectionBlockUtil.blockType(world,c[0],grassY,c[1]);
                if (type != null && type.getId().startsWith("Plant_"))
                    throw new AssertionError("Grass left inside the house at "+c[0]+","+grassY+","+c[1]);
            }
            for (var c : outside) {
                var type = ChunkSectionBlockUtil.blockType(world,c[0],grassY,c[1]);
                if (type == null || !type.getId().startsWith("Plant_Grass"))
                    throw new AssertionError("Grass beside the house was removed at "+c[0]+","+grassY+","+c[1]);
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
        plugin.getLogger().atInfo().log("ETERNIA_HOUSE_GRASS_PASS: "+inside.size()+" blades cleared inside, "+outside.size()+" kept outside, grass back after pickup");
    }

    /** Places each house on one plot, checks every written block and the arrival spot, then picks it up and checks the ground. */
    private static void roundTrips(EterniaModPlugin plugin, World world, UUID actor, Owner owner, PlotRect rect, List<String> ids) throws Exception {
        var service = plugin.getServices();
        var scope = owner.kind()==Owner.Kind.GUILD ? HousingRules.Scope.GUILD_ROOT : HousingRules.Scope.PUBLIC;
        UUID property = plugin.getClaims().submitRectangle(world,actor,rect,0,scope,scope==HousingRules.Scope.PUBLIC,UUID.randomUUID())
            .get(60,java.util.concurrent.TimeUnit.SECONDS);
        var plot = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property));
        int x = rect.x()+rect.width()/2, z = rect.z()+rect.depth()/2-1;
        for (String id : ids) {
            var definition = plugin.getBuildingCatalog().get(id);
            var content = "eternia:house/"+id;
            if (Set.of("autumns_nook","ember_cottage","grays_cottage","shadow_weave_keep").contains(id)) {
                if (!service.ownership().owns(owner,content)) throw new AssertionError(id+" should be free");
                // The Crown Shop hands every house, guild houses included, to the player who paid.
            } else service.ownership().grant(new OwnershipService.GrantRequest("round:"+id,Owner.player(actor),content,OwnershipService.Kind.UNLOCK,1,null));
            var buffer = PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());
            // A house with a cellar needs ground deep enough to dig it into; this flat world has one block.
            int[] lowest = {0};
            var shape = new com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferCall(
                new com.hypixel.hytale.math.util.FastRandom(), com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(Rotation.None));
            buffer.forEach(com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer.iterateAllColumns(),
                (bx,by,bz,b,h,s,r,f,t,fluid,level) -> { if (b>0) lowest[0]=Math.min(lowest[0],by); }, null, null, shape);
            int y = 1-lowest[0];
            if (y>1) PropWork.world(world, () -> {
                for (int gx=rect.x(); gx<rect.x()+rect.width(); gx++) for (int gz=rect.z(); gz<rect.z()+rect.depth(); gz++) for (int gy=1; gy<y; gy++)
                    if (!ChunkSectionBlockUtil.setBlockByKey(world,gx,gy,gz,"Soil_Dirt",0)) throw new AssertionError("Could not raise the ground for "+id);
                return null;
            });
            var expected = new HashMap<Vector3i,Integer>();
            buffer.forEach(com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer.iterateAllColumns(),
                (bx,by,bz,b,h,s,r,f,t,fluid,level) -> { if (b>0) expected.put(new Vector3i(x+bx,y+by,z+bz),b); },
                null, null, new com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferCall(
                    new com.hypixel.hytale.math.util.FastRandom(), com.hypixel.hytale.server.core.prefab.PrefabRotation.fromRotation(Rotation.None)));
            if (expected.isEmpty()) throw new AssertionError(id+" has no blocks");
            var placed = NativePlacementTransactions.place(plugin,world,plot,actor,id,new Vector3i(x,y,z),Rotation.None,buffer,true);
            PropWork.world(world, () -> {
                int wrong = 0; String first = "";
                for (var e : expected.entrySet()) {
                    var c = e.getKey();
                    int found = ChunkSectionBlockUtil.blockId(world,c.x,c.y,c.z);
                    if (found!=e.getValue() && wrong++==0) first = c+" expected "+e.getValue()+" found "+found;
                }
                if (wrong>0) throw new AssertionError(id+" placed "+wrong+" wrong blocks, first "+first);
                int[] spawn = definition.getSpawnLocalPos();
                int sx = x+spawn[0], sy = y+spawn[1], sz = z+spawn[2];
                if (ChunkSectionBlockUtil.blockId(world,sx,sy-1,sz)<=0 || ChunkSectionBlockUtil.blockId(world,sx,sy,sz)!=0
                    || ChunkSectionBlockUtil.blockId(world,sx,sy+1,sz)!=0) throw new AssertionError(id+" arrival spot is blocked");
                plot.setBuilding(new HubPlotBuilding(id,x,y,z,Rotation.None,List.of()));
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
                return null;
            });
            com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> {
                NativePlacementTransactions.snapshots(plugin).verifyExact(world,placed.before(),placed.before().bounds().origin(),Set.of(),true);
                return null;
            });
            service.housing().updateBuildingPresent(plot.getPlotId(),false);
            NativePlacementTransactions.complete(plugin,pickup);
            plugin.getLogger().atInfo().log("ETERNIA_ROUND_TRIP_PASS: "+id+" "+expected.size()+" blocks");
        }
    }

    private static long key(int x, int y, int z) { return ((long)(x & 0x1FFFFF) << 42) | ((long)(y & 0x1FFFFF) << 21) | (z & 0x1FFFFF); }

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
                    || (id.equals("starter_guild_hall") && dx==-1 ? !"Wood_Darkwood_Stairs".equals(ChunkSectionBlockUtil.blockType(world,x+dx,floor+1,z).getId()) : ChunkSectionBlockUtil.blockId(world,x+dx,floor+1,z)!=0)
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
        if (!"rectangle-restore".equals(System.getenv("ETERNIA_NATIVE_CASE"))) return;
        var relocation=plugin.getRelocation();
        var operation=UUID.randomUUID();
        int oldMark=PropWork.world(world,()->ChunkSectionBlockUtil.blockId(world,x+1,floor+1,z));
        if (oldMark<=0) throw new AssertionError("Expected the cottage test ridge");
        if (owner.kind()==Owner.Kind.PLAYER) {
            var house=NativePlacementTransactions.place(plugin,world,plot,actor,id,origin,Rotation.None,buffer,true);
            PropWork.world(world,()->{
                plot.setBuilding(new HubPlotBuilding(id,x,1,z,Rotation.None,List.of()));
                var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
                manager.updatePlot(plot);return manager.saveAsync();
            }).join();
            service.housing().updateBuildingPresent(property,true);
            NativePlacementTransactions.complete(plugin,house.operation());
        }
        relocation.pack(world,property,operation,true,relocation.readPackBaseline(property));
        if (service.housing().slot(property).orElseThrow().state()!=HousingService.State.PACKED)
            throw new AssertionError("Test plot did not pack");
        var destination=new PlotRect(rect.x(),rect.z()+rect.depth()+8,rect.width(),rect.depth());
        int newZ=z+destination.z()-rect.z();
        if (owner.kind()==Owner.Kind.PLAYER) {
            var restored=plugin.getClaims().submitRectangle(world,actor,destination,0,scope,false,UUID.randomUUID())
                .get(60,java.util.concurrent.TimeUnit.SECONDS);
            if (!property.equals(restored) || service.housing().slot(property).orElseThrow().state()!=HousingService.State.ACTIVE
                || !PropWork.world(world,()->{
                    var moved=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property);
                    return moved!=null && moved.hasBuilding() && moved.getBuilding().getAnchorZ()==newZ
                        && ChunkSectionBlockUtil.blockId(world,x+1,floor+1,newZ)==0;
                }))
                throw new AssertionError("Rectangle restore lost the plot or did not translate its edited terrain");
            var movedPlot=PropWork.world(world,()->EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property));
            var parked=new java.util.concurrent.atomic.AtomicBoolean();
            var packHouse=NativePlacementTransactions.pickup(plugin,world,movedPlot,actor,property,()->{
                if(!parked.compareAndSet(false,true))return;
                var ref=ChunkSectionBlockUtil.sectionRefAt(world,x,1,newZ);
                var chunks=world.getChunkStore().getStore();
                chunks.ensureComponent(ref,com.hypixel.hytale.server.core.universe.world.storage.ChunkStore.REGISTRY.getNonTickingComponentType());
                var section=chunks.getComponent(ref,com.hypixel.hytale.server.core.universe.world.chunk.section.EntitySection.getComponentType());
                if(section==null || section.getEntityHolders().isEmpty())
                    throw new AssertionError("No furnishings went idle before the pickup recheck");
            });
            if(PropWork.world(world,()->ChunkSectionBlockUtil.blockId(world,x+1,floor+1,newZ))!=oldMark)
                throw new AssertionError("Packing the translated house did not restore the moved ridge");
            PropWork.world(world,()->{
                movedPlot.setBuilding(null);
                var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
                manager.updatePlot(movedPlot);return manager.saveAsync();
            }).join();
            service.housing().updateBuildingPresent(property,false);
            NativePlacementTransactions.complete(plugin,packHouse);
            plugin.getLogger().atInfo().log("ETERNIA_RECT_RESTORE_PASS: original property and moved terrain active");
        } else {
            var startHold=new java.util.concurrent.CompletableFuture<Void>();
            var heartbeat=startHold.thenRunAsync(()->service.batch(()->{
                try {
                    // A queued world task must run even while this other transaction holds storage.
                    java.util.concurrent.CompletableFuture.runAsync(()->{},world).get(3,java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception stalled) {throw new AssertionError("World waited for rectangle restore storage",stalled);}
                return null;
            }));
            try {
                relocation.restore(world,actor,owner,operation,destination,0,scope,false,()->{
                    startHold.complete(null);
                    if (service.housing().byOperationNow(owner,operation).orElseThrow().state()==HousingService.State.RESTORING)
                        ChunkSectionBlockUtil.setBlockByKey(world,x+1,floor+1,newZ,"Rock_Stone",0);
                });
                throw new AssertionError("Rectangle restore accepted a late terrain change");
            } catch (IllegalStateException refused) {
                if (!refused.getMessage().contains("locked for recovery")) throw refused;
            }
            heartbeat.get(5,java.util.concurrent.TimeUnit.SECONDS);
            if (service.journal().find(operation).orElseThrow().state()!=JournalService.State.RECOVERY_REQUIRED
                || !PropWork.world(world,()->"Rock_Stone".equals(ChunkSectionBlockUtil.blockType(world,x+1,floor+1,newZ).getId())
                    && EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property)==null))
                throw new AssertionError("Late edit was overwritten or the changed plot was activated");
            plugin.getLogger().atInfo().log("ETERNIA_RECT_RESTORE_LATE_EDIT_PASS: changed terrain retained, no projection");
        }

    }
}

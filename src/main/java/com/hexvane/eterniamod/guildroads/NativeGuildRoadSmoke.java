package com.hexvane.eterniamod.guildroads;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.housing.relocation.*;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;

/** Called only by NativeSmoke after its isolated local-fixture guard and guild/member claims. */
public final class NativeGuildRoadSmoke {
    private NativeGuildRoadSmoke(){}
    public record Proof(UUID road,NativeSnapshotStore.Snapshot terrain){}
    public static void packOnWorker(EterniaModPlugin plugin, World world) {
        var leader = UUID.randomUUID();
        plugin.getRuntime().welcome(leader, "RoadLeader");
        var guilds = plugin.getServices().guilds();
        var guild = guilds.create(leader, "Road Crew", "road-crew").id();
        var builder = UUID.randomUUID();
        for (String name : List.of("RoadBuilder", "RoadVisitor")) {
            var member = name.equals("RoadBuilder") ? builder : UUID.randomUUID();
            plugin.getRuntime().welcome(member,name);
            guilds.acceptInvite(member,guilds.invite(leader,member));
        }
        record Fixture(UUID plot, Proof proof) {}
        if ("guild-road-removal".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var services = plugin.getServices();
            var service = GuildRoads.service();
            services.ownership().grant(new com.hexvane.eterniamod.domain.OwnershipService.GrantRequest(
                "road-menu-gravel",com.hexvane.eterniamod.domain.Owner.guild(guild),"eternia:path/gravel",
                com.hexvane.eterniamod.domain.OwnershipService.Kind.UNLOCK,1,null));
            services.store().transaction(tx -> {
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    var access = service.menuAccess(leader);
                    check(access.manage() && access.guild().equals(guild),"Guild leader lost the road controls");
                    check(access.styles().stream().map(style -> style.id()).toList().equals(List.of("cobblestone","gravel")),
                        "Guild menu did not show the free and unlocked road styles");
                    check(service.menuAccess(builder).styles().isEmpty(),"A regular member received road building controls");
                },world).orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
                return null;
            });
            services.ownership().revokeSource("road-menu-gravel");
            check(service.menuAccess(leader).styles().stream().noneMatch(style -> style.id().equals("gravel")),"Revoked gravel remained visible");
            plugin.getLogger().atInfo().log("ETERNIA_GUILD_ROAD_MENU_PASS");
        }
        var propertyId = com.hexvane.eterniamod.placement.PropWork.world(world, () -> {
            try {
                return plugin.getClaims().claim(world,leader,new com.hexvane.eterniamod.housing.PlotRect(48,8,48,48),
                    0,com.hexvane.eterniamod.housing.HousingRules.Scope.GUILD_ROOT,false,UUID.randomUUID());
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        var roadService = GuildRoads.service();
        var changed = plugin.getServices().store().transaction(tx -> {
            var pending = java.util.concurrent.CompletableFuture.supplyAsync(() -> roadService.submitPreview(world,leader,guild,
                new GuildRoadPlanner.Cell(50,10),new GuildRoadPlanner.Cell(55,10),0,"cobblestone"),world)
                .orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
            java.util.concurrent.CompletableFuture.runAsync(() -> check(!pending.isDone(),"Preview bypassed delayed storage"),world)
                .orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
            return pending;
        }).join();
        guilds.assignRole(leader,builder,"architect");
        var obsolete = roadService.submitPreview(world,builder,guild,new GuildRoadPlanner.Cell(50,10),new GuildRoadPlanner.Cell(55,10),0,"cobblestone").join();
        guilds.assignRole(leader,builder,"member");
        try {
            roadService.submitConfirmation(world,obsolete).join();
            throw new AssertionError("Revoked builder placed a road");
        } catch (java.util.concurrent.CompletionException expected) {
            check(expected.getCause().getMessage().contains("permission"),"Unexpected rejection: "+expected.getCause());
        }
        var original = com.hexvane.eterniamod.placement.PropWork.world(world, () -> {
            var block = com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world,52,0,10);
            String other = block.getId().equals("Rock_Stone") ? "Soil_Dirt" : "Rock_Stone";
            check(com.hexvane.eterniamod.world.ChunkSectionBlockUtil.setBlock(world,52,0,10,
                com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType.getAssetMap().getAsset(other),0),"Could not alter road terrain");
            return block;
        });
        try {
            roadService.submitConfirmation(world,changed).join();
            throw new AssertionError("Road overwrote changed ground");
        } catch (java.util.concurrent.CompletionException expected) {
            check(!GuildRoads.protectedColumn(world.getName(),52,10),"Rejected road kept its protection");
            check(plugin.getServices().journal().find(changed.road().operation()).orElseThrow().state()
                ==com.hexvane.eterniamod.domain.JournalService.State.CANCELLED,"Rejected road kept its journal lock");
        }
        com.hexvane.eterniamod.placement.PropWork.world(world, () -> {
            check(com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world,52,0,10)!=original,"Changed terrain was overwritten");
            return com.hexvane.eterniamod.world.ChunkSectionBlockUtil.setBlock(world,52,0,10,original,0);
        });
        var ready = roadService.submitPreview(world,leader,guild,new GuildRoadPlanner.Cell(50,10),new GuildRoadPlanner.Cell(55,10),0,"cobblestone").join();
        plugin.getServices().store().transaction(tx -> {
            var pending = java.util.concurrent.CompletableFuture.supplyAsync(() -> roadService.submitConfirmation(world,ready),world)
                .orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                check(!pending.isDone() && !GuildRoads.protectedColumn(world.getName(),52,10),"Road built before storage resumed");
            },world).orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
            return pending;
        }).join();
        var fixture = com.hexvane.eterniamod.placement.PropWork.world(world, () -> {
            try {
                check(GuildRoads.protectedColumn(world.getName(),52,10),"Road was never placed");
                return new Fixture(propertyId,new Proof(ready.road().id(),NativePlacementTransactions.snapshots(plugin).load(ready.road().before())));
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        if ("guild-road-removal".equals(System.getenv("ETERNIA_NATIVE_CASE"))) {
            var service = GuildRoads.service();
            var memberPlot = com.hexvane.eterniamod.placement.PropWork.world(world, () -> {
                try {
                    var manager = com.hexvane.eterniamod.hub.EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
                    com.hexvane.eterniamod.runtime.NativeGuildSmoke.placeHouse(plugin,world,manager.getPlot(fixture.plot()),
                        leader,"founders_hall",new org.joml.Vector3i(72,1,32));
                    var property=plugin.getClaims().claim(world,builder,new com.hexvane.eterniamod.housing.PlotRect(100,8,24,24),
                        0,com.hexvane.eterniamod.housing.HousingRules.Scope.GUILD_MEMBER,false,UUID.randomUUID());
                    return manager.getPlot(property).snapshot();
                } catch(Exception failure) { throw new IllegalStateException(failure); }
            });
            var consent = plugin.getServices().store().transaction(tx -> {
                var request = service.submitEasement(world,builder,memberPlot.getPlotId(),guild,true);
                java.util.concurrent.CompletableFuture.runAsync(() -> check(!service.easement(memberPlot),
                    "Consent changed before the owner check"),world).orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
                check(!request.isDone(),"The store delay should hold the grant");
                return request;
            });
            consent.join();
            check(service.easement(memberPlot),"Owner grant was not saved");
            try {
                service.submitEasement(world,leader,memberPlot.getPlotId(),guild,false).join();
                throw new AssertionError("A guild leader revoked a member's consent");
            } catch(java.util.concurrent.CompletionException expected) {
                check(expected.getCause().getMessage().contains("owner"),"Unexpected refusal: "+expected.getCause());
            }
            service.submitEasement(world,builder,memberPlot.getPlotId(),guild,false).join();
            check(!service.easement(memberPlot),"Owner revocation was not saved");
            plugin.getLogger().atInfo().log("ETERNIA_GUILD_EASEMENT_PASS");
            guilds.assignRole(leader,builder,"architect");
            var stale = com.hexvane.eterniamod.placement.PropWork.world(world, () ->
                service.previewRemoval(world,builder,fixture.proof().road()));
            guilds.assignRole(leader,builder,"member");
            try {
                service.submitConfirmation(world,stale).join();
                throw new AssertionError("A revoked architect removed the guild road");
            } catch (java.util.concurrent.CompletionException expected) {
                check(expected.getCause().getMessage().contains("permission"),"Unexpected refusal: "+expected.getCause());
            }
            var removal = plugin.getServices().store().transaction(tx -> {
                // Hold the local authority while a player previews and submits the removal.
                var pending = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        var preview = service.previewRemoval(world,leader,fixture.proof().road());
                        var first = service.submitConfirmation(world,preview);
                        check(service.submitConfirmation(world,preview).isCompletedExceptionally(),"Duplicate removal was queued");
                        return first;
                    } catch (Exception failure) { throw new IllegalStateException(failure); }
                },world).orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
                java.util.concurrent.CompletableFuture.runAsync(() ->
                    check(GuildRoads.protectedColumn(world.getName(),52,10),"Road was released before storage resumed"),world)
                    .orTimeout(3,java.util.concurrent.TimeUnit.SECONDS).join();
                check(!pending.isDone(),"Storage delay did not hold the pending removal");
                return pending;
            });
            removal.join();
            com.hexvane.eterniamod.placement.PropWork.world(world, () -> {
                check(!GuildRoads.protectedColumn(world.getName(),52,10),"Road protection survived removal");
                var terrain = fixture.proof().terrain();
                NativePlacementTransactions.snapshots(plugin).verifyExact(world,terrain,terrain.bounds().origin(),Set.of(),false);
                return null;
            });
            plugin.getLogger().atInfo().log("ETERNIA_MANUAL_ROAD_REMOVAL_PASS");
            guilds.leave(builder);
            try {
                service.submitEasement(world,builder,memberPlot.getPlotId(),guild,true).join();
                throw new AssertionError("A former member granted their old guild an easement");
            } catch(java.util.concurrent.CompletionException expected) {
                check(expected.getCause().getMessage().contains("membership changed"),"Unexpected refusal: "+expected.getCause());
            }
            check(!service.easement(memberPlot),"Stale guild consent was saved");
            return;
        }
        plugin.getLogger().atInfo().log("ETERNIA_ROAD_WORKER_BEGIN");
        plugin.getRelocation().packForAdmin(world,fixture.plot());
        com.hexvane.eterniamod.placement.PropWork.world(world, () -> {
            check(!GuildRoads.protectedColumn(world.getName(),52,10),"Packing retained road protection");
            var terrain = fixture.proof().terrain();
            NativePlacementTransactions.snapshots(plugin).verifyExact(world,terrain,terrain.bounds().origin(),Set.of(),false);
            return null;
        });
        check(plugin.getServices().housing().slot(fixture.plot()).orElseThrow().state()==com.hexvane.eterniamod.domain.HousingService.State.PACKED,"Guild plot was not packed");
        plugin.getLogger().atInfo().log("ETERNIA_ROAD_WORKER_PASS");
    }
    public static Proof prepareForMemberPack(EterniaModPlugin plugin,World world,UUID leader,UUID member)throws Exception{
        var service=GuildRoads.service();var files=NativePlacementTransactions.snapshots(plugin);
        var root=service.preview(world,leader,new GuildRoadPlanner.Cell(50,10),new GuildRoadPlanner.Cell(55,10),0,"cobblestone");
        service.confirm(world,root);check(GuildRoads.protectedColumn(world.getName(),52,10),"Built road must protect its full column");
        var protectedRects=GuildRoads.roadRects(world.getName());
        check(protectedRects.contains(root.road().rectangle()) && protectedRects==GuildRoads.roadRects(world.getName()),
            "Housing checks must reuse the current world's protected guild roads");
        check(GuildRoads.roadRects("other_world").isEmpty(),"Guild road protection must stay in its world");
        service.confirm(world,service.previewRemoval(world,leader,root.road().id()));
        var original=files.load(root.road().before());files.verifyExact(world,original,original.bounds().origin(),Set.of(),false);
        check(!GuildRoads.protectedColumn(world.getName(),52,10),"Removing road must release its protection");
        check(!GuildRoads.roadRects(world.getName()).contains(root.road().rectangle()),"Housing checks must release removed roads");
        var rebuilt=service.preview(world,leader,new GuildRoadPlanner.Cell(55,10),new GuildRoadPlanner.Cell(50,10),0,"cobblestone");
        service.confirm(world,rebuilt);service.confirm(world,service.previewRemoval(world,leader,rebuilt.road().id()));
        var plot=service.personalPlot(world,member,100,9);check(plot!=null,"Expected fixture member plot");
        expectFailure(()->service.preview(world,leader,new GuildRoadPlanner.Cell(102,8),new GuildRoadPlanner.Cell(105,8),0,"cobblestone"),"A leader cannot build on a member plot without an easement");
        service.setEasement(world,member,plot.getPlotId(),plot.getAttachedGuildUuid(),true);
        var stale=service.preview(world,leader,new GuildRoadPlanner.Cell(102,8),new GuildRoadPlanner.Cell(105,8),0,"cobblestone");
        service.setEasement(world,member,plot.getPlotId(),plot.getAttachedGuildUuid(),false);
        expectFailure(()->service.confirm(world,stale),"Revoked owner consent must invalidate a preview");
        service.setEasement(world,member,plot.getPlotId(),plot.getAttachedGuildUuid(),true);
        var attached=service.preview(world,leader,new GuildRoadPlanner.Cell(102,8),new GuildRoadPlanner.Cell(105,8),0,"cobblestone");
        service.confirm(world,attached);
        expectFailure(()->service.setEasement(world,member,plot.getPlotId(),plot.getAttachedGuildUuid(),false),"An easement cannot strand an existing road");
        check(GuildRoads.protectedColumn(world.getName(),103,8)&&GuildRoads.protectedColumn(world.getName(),105,8),"Road must protect the selected member plot columns");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_ROAD_SMOKE_STAGE: root build/remove/rebuild verified; owner consent and stale preview checked; attached road awaits forced pack");
        return new Proof(attached.road().id(),files.load(attached.road().before()));
    }
    public static void assertMemberPackRestoredTerrain(EterniaModPlugin plugin,World world,Proof proof){
        check(GuildRoads.service().roads().stream().noneMatch(r->r.id().equals(proof.road())),"Member packing must remove the complete crossing road segment");
        check(!GuildRoads.protectedColumn(world.getName(),103,8)&&!GuildRoads.protectedColumn(world.getName(),105,8),"Packed plot must release old road protection");
        NativePlacementTransactions.snapshots(plugin).verifyExact(world,proof.terrain(),proof.terrain().bounds().origin(),Set.of(),false);
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_ROAD_SMOKE_PASS: exact terrain restored before forced member packing");
    }
    private interface Action{void run()throws Exception;}
    private static void expectFailure(Action action,String message)throws Exception{try{action.run();}catch(IllegalArgumentException|IllegalStateException expected){return;}throw new IllegalStateException(message);}
    private static void check(boolean value,String message){if(!value)throw new IllegalStateException(message);}
}

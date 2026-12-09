package com.hexvane.eterniamod.inventory.ui;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.building.PrefabLocalOffset;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.NativeHousingChecks;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.teleport.Teleport;
import com.hypixel.hytale.server.core.universe.*;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3d;
import java.util.*;
import java.util.concurrent.*;

/** Seller destinations come from the active native property, never from a UI coordinate or stale listing snapshot. */
public final class NativeShopTravel {
    private NativeShopTravel(){}
    private static final ConcurrentHashMap<UUID,CompletableFuture<Boolean>> visits=new ConcurrentHashMap<>();
    private record Visit(UUID property,String shopWorld,String originWorld,Vector3d origin){}
    private static final ConcurrentHashMap<UUID,Visit> guests=new ConcurrentHashMap<>();
    public static boolean isGuest(UUID player,HubPlotRecord plot){var visit=guests.get(player);return visit!=null&&visit.property.equals(plot.getPlotId())&&visit.shopWorld.equals(plot.getWorldName());}
    public static void forget(UUID player){guests.remove(player);}
    public static void returnFromVisit(EterniaModPlugin plugin,PlayerRef player){
        var visit=guests.get(player.getUuid());var ref=player.getReference();if(visit==null||ref==null||!ref.isValid())throw new IllegalStateException("You have no current shop visit to return from.");
        var store=ref.getStore();var world=store.getExternalData().getWorld();var t=store.getComponent(ref,TransformComponent.getComponentType());
        var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(visit.property);
        if(t==null||plot==null||!world.getName().equals(visit.shopWorld)||!plot.containsColumn((int)Math.floor(t.getPosition().x),(int)Math.floor(t.getPosition().z)))throw new IllegalStateException("Return from the shop plot where this visit began.");
        plugin.getTravel().returnFromShop(player,visit.originWorld,new Vector3d(visit.origin)).thenAccept(ok->{if(ok)guests.remove(player.getUuid(),visit);else player.sendMessage(com.hypixel.hytale.server.core.Message.raw("The return point is obstructed. Your shop doors remain usable; try returning after the obstruction is cleared."));});
    }
    private record Destination(MarketService.Listing listing,World world,HubPlotRecord plot,Vector3d point){}
    public record Shop(MarketService.Listing listing, String world) {}

    public static CompletableFuture<Shop> loadShop(EterniaModPlugin plugin, String id) {
        var services = plugin.getServices();
        return com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(services, () -> services.batch(() -> {
            var listing = services.market().findActive(id).orElseThrow(() -> new IllegalStateException("This listing is no longer available."));
            var property = services.housing().homeProperty(Owner.player(listing.seller())).orElseThrow();
            var home = property.slot();
            var location = property.location();
            if (!home.propertyId().equals(listing.propertyId()) || home.state() != HousingService.State.ACTIVE
                || location == null || !location.buildingPresent()) throw new IllegalStateException("The seller's house is currently unavailable.");
            return new Shop(listing, location.worldId());
        }));
    }

    public static void requireAtShop(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef buyer,MarketService.Listing listing){
        store.assertThread();var identity=store.getComponent(ref,PlayerRef.getComponentType());if(identity==null||!identity.getUuid().equals(buyer.getUuid()))throw new IllegalStateException("Player location is unavailable.");
        var world=store.getExternalData().getWorld();var destination=destination(plugin,listing,world);
        var position=store.getComponent(ref,TransformComponent.getComponentType());
        if(position==null||!destination.plot.containsColumn((int)Math.floor(position.getPosition().x),(int)Math.floor(position.getPosition().z))||position.getPosition().distanceSquared(destination.point)>144)
            throw new IllegalStateException("Visit this house's shop entrance before purchasing.");
    }
    public static CompletableFuture<Boolean> visit(EterniaModPlugin plugin,PlayerRef buyer,Shop shop){
        var sourceRef=buyer.getReference();if(sourceRef==null||!sourceRef.isValid())return CompletableFuture.completedFuture(false);
        var source=sourceRef.getStore();source.assertThread();
        var originTransform=source.getComponent(sourceRef,TransformComponent.getComponentType());if(originTransform==null)return CompletableFuture.completedFuture(false);
        World sourceWorld = source.getExternalData().getWorld();
        String originWorld=sourceWorld.getName();Vector3d origin=new Vector3d(originTransform.getPosition());
        var listing=shop.listing();World target=Universe.get().getWorld(shop.world());
        if(target==null)return CompletableFuture.completedFuture(false);
        var result=new CompletableFuture<Boolean>();if(visits.putIfAbsent(buyer.getUuid(),result)!=null)throw new IllegalStateException("A shop visit is already in progress.");
        result.orTimeout(12,TimeUnit.SECONDS).whenComplete((value,error)->visits.remove(buyer.getUuid(),result));plugin.getTravel().canUseTravelAsync(sourceRef,source,buyer.getUuid()).thenAcceptAsync(allowed -> {
            if(result.isDone())return;
            if(!allowed){result.complete(false);return;}
            try{
                var first=destination(plugin,listing,target);var p=first.point;
                com.hexvane.eterniamod.runtime.TravelLanding.load(target,p,2).thenCompose(chunk -> loadShop(plugin, listing.id())).whenComplete((currentShop,error)->target.execute(()->{
                    if(result.isDone())return;
                    if(error!=null || !currentShop.world().equals(shop.world()) || !currentShop.listing().propertyId().equals(listing.propertyId())){result.complete(false);return;}
                    try{
                        var current=destination(plugin,listing,target);if(!current.plot.getPlotId().equals(first.plot.getPlotId())||current.point.distanceSquared(p)>0.01){result.complete(false);return;}
                        Vector3d safe = findArrival(plugin, current);
                        if(safe==null){result.complete(false);return;}
                        Vector3d arrival=safe;
                        sourceWorld.execute(() -> {
                            if (result.isDone() || !sourceRef.isValid()) { result.complete(false); return; }
                            plugin.getTravel().canUseTravelAsync(sourceRef,source,buyer.getUuid()).thenAccept(permitted -> {
                                if (result.isDone()) return;
                                if (!permitted || !sourceRef.isValid()) { result.complete(false); return; }
                                source.putComponent(sourceRef,Teleport.getComponentType(),Teleport.createForPlayer(target,arrival,new Rotation3f()));
                                guests.put(buyer.getUuid(),new Visit(listing.propertyId(),target.getName(),originWorld,origin));
                                awaitArrival(plugin,buyer,listing,target,result,25);
                            }).exceptionally(failure -> { result.completeExceptionally(failure); return null; });
                        });
                    }catch(RuntimeException failure){result.complete(false);}
                }));
            }catch(RuntimeException failure){result.complete(false);}
        },target).exceptionally(failure -> { result.completeExceptionally(failure); return null; });return result;
    }
    private static void awaitArrival(EterniaModPlugin plugin,PlayerRef buyer,MarketService.Listing listing,World target,CompletableFuture<Boolean> result,int remaining){
        if(result.isDone())return;if(remaining==0){result.complete(false);return;}
        com.hexvane.eterniamod.runtime.PluginTasks.schedule(()->{
            var ref=buyer.getReference();if(ref==null||!ref.isValid()){result.complete(false);return;}var store=ref.getStore();
            try{store.getExternalData().getWorld().execute(()->{
                if(!ref.isValid()){result.complete(false);return;}
                if(store.getExternalData().getWorld()==target&&store.getComponent(ref,Teleport.getComponentType())==null){
                    try{requireAtShop(plugin,ref,store,buyer,listing);result.complete(true);}catch(RuntimeException failure){result.complete(false);}return;
                }awaitArrival(plugin,buyer,listing,target,result,remaining-1);
            });}catch(RuntimeException failure){result.complete(false);}
        },200,TimeUnit.MILLISECONDS);
    }
    private static Destination destination(EterniaModPlugin plugin,MarketService.Listing listing,World world){
        var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(listing.propertyId());if(plot==null||!plot.isOwnedBy(listing.seller())||!plot.hasBuilding())throw new IllegalStateException("The seller's house is not ready for visitors.");
        var house=plot.getBuilding();var definition=plugin.getBuildingCatalog().get(house.getBuildingId());int[] local=definition==null?null:definition.getSpawnLocalPos();if(local==null)throw new IllegalStateException("This house has no configured shop entrance.");
        var buffer=com.hexvane.eterniamod.prefab.PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());if(buffer==null)throw new IllegalStateException("The shop building is unavailable.");
        var footprint=com.hexvane.eterniamod.placement.PlotFootprintUtil.computeFootprint(new org.joml.Vector3i(house.getAnchorX(),house.getAnchorY(),house.getAnchorZ()),house.resolveRotationYaw(),buffer);
        // The house's login spawn is indoors. Place shoppers in the five-block yard,
        // beyond the complete prefab footprint, regardless of rotation or style.
        return new Destination(listing,world,plot,new Vector3d((footprint.getMinX()+footprint.getMaxX()+1)/2.0,plot.getFootprint().resolveVisualCenterY(),footprint.getMinZ()-2.5));
    }
    public static boolean hasSafeArrival(EterniaModPlugin plugin, MarketService.Listing listing, World world) {
        return findArrival(plugin, destination(plugin, listing, world)) != null;
    }

    private static Vector3d findArrival(EterniaModPlugin plugin, Destination destination) {
        var point = destination.point;
        int baseY = (int)Math.floor(point.y);
        for (int radius = 0; radius <= 2; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int x = (int)Math.floor(point.x) + dx;
                    int z = (int)Math.floor(point.z) + dz;
                    if (!destination.plot.containsColumn(x, z)) continue;
                    for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3}) {
                        if (safe(plugin, destination.world, x, baseY + dy, z))
                            return new Vector3d(x + .5, baseY + dy, z + .5);
                    }
                }
            }
        }
        return null;
    }
    private static boolean safe(EterniaModPlugin plugin,World world,int x,int y,int z){
        if(plugin.getInfrastructure().protectedColumn(world.getName(),x,z))return false;var floor=ChunkSectionBlockUtil.blockType(world,x,y-1,z);if(floor==null||!floor.getMaterial().name().equals("Solid"))return false;
        for(int dy=0;dy<2;dy++){var section=ChunkSectionBlockUtil.sectionRefAt(world,x,y+dy,z);if(section==null||ChunkSectionBlockUtil.blockId(world,x,y+dy,z)!=0)return false;var fluid=section.getStore().getComponent(section,FluidSection.getComponentType());if(fluid!=null&&fluid.getFluidId(x,y+dy,z)!=0)return false;}return true;
    }
}

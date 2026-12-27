package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.runtime.WorkerPools;
import java.util.concurrent.ExecutorService;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.placement.*;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.*;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;
import org.joml.Vector3i;

public final class HousingInventory {
    private HousingInventory(){}
    /** Every way into housing opens the Journal's Home, after any unfinished placement is picked up. */
    public static void open(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        com.hexvane.eterniamod.socialui.SocialUiBootstrap.openJournalTab(ref,store,player,"HOUSING");
    }
    /** Finishes a stuck pickup and reopens an unfinished placement. True when a page was opened. */
    public static boolean prepare(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        healStuckPickups(plugin,store,player);
        return resume(plugin,ref,store,player);
    }
    public static boolean resume(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        var building=BuildingPlacementSessions.get(player.getUuid());
        if(building!=null&&building.getWorld()==store.getExternalData().getWorld()) {
            var plot=plot(plugin,store,building.getPlotId());
            if(plot!=null&&!plot.hasBuilding()&&HousingAccess.canNow(plugin,plot,player.getUuid(),"housing.structure")) {
                store.getComponent(ref,Player.getComponentType()).getPageManager().openCustomPage(ref,store,new BuildingPlacementPage(player,building));return true;
            }
            BuildingPlacementOpenHelper.cancelActive(player,player.getUuid());
        }
        // A decoration being carried stays in hand while the menus are open; an orphaned session is cleared.
        if(PropPlacementSessions.get(player.getUuid())!=null&&!PropCarry.carrying(ref,store))PropPlacementOpenHelper.cancelActive(player,player.getUuid());
        return false;
    }
    /** Storage reads for the pickup check; never a world thread. */
    private static final WorkerPools.Key<ExecutorService> CHECKS =
        new WorkerPools.Key<>("HousingInventory", () -> java.util.concurrent.Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-housing-checks").factory()));

    /** Home reads the committed journal. Only interrupted pickups start a worker job. */
    private static void healStuckPickups(EterniaModPlugin plugin,Store<EntityStore> store,PlayerRef player){
        var world = store.getExternalData().getWorld();
        var actor = player.getUuid();
        var owner = Owner.player(actor);
        var services = plugin.getServices();
        var ids = services.journal().pickupPlotsNow(owner);
        if (ids.isEmpty()) return;
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        for (var id : ids) {
            var plot = manager.getPlot(id);
            if (plot == null || !owner.equals(HousingAccess.owner(plot)) ||
                services.housing().slotNow(id).filter(slot -> owner.equals(slot.owner())).isEmpty()) continue;
            var snapshot = plot.snapshot();
            PropWork.recoverPlot(id, () -> {
                if (!world.isAlive() || services.housing().property(id).filter(property ->
                    owner.equals(property.slot().owner()) && property.location() != null &&
                    world.getName().equals(property.location().worldId())).isEmpty()) return 0;
                return com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.healPickups(plugin, world, snapshot);
            }).thenAcceptAsync(healed -> {
                var ref = player.getReference();
                if (healed > 0 && ref != null && ref.isValid() && ref.getStore() == store)
                    player.sendMessage(Message.raw("Your interrupted pickup has been sorted out."));
            }, world).exceptionally(failure -> {
                plugin.getLogger().atWarning().withCause(failure).log("Could not finish an interrupted pickup on plot %s", id);
                return null;
            });
        }
    }
    private static HubPlotRecord plot(EterniaModPlugin p,Store<EntityStore>s,UUID id){return EterniaWorldRegistries.getOrCreateHubPlotManager(s.getExternalData().getWorld(),p).getPlot(id);}
    /** The houses a guild owns, to place on the guild plot the player stands on. */
    public static void guildHouses(EterniaModPlugin p,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,Owner guild) {
        var definitions=List.copyOf(p.getBuildingCatalog().asMap().values());
        ChoicePage.openLoading(ref,store,player,"Guild houses","Stand on your guild plot and choose Place.",
            ()->SocialUiBootstrap.supply(p.getServices(),()->HouseUnlocks.usable(p.getServices(),guild,player.getUuid())),owned->{
                var choices=new ArrayList<ChoicePage.Choice>();
                for(var def:definitions){
                    String content="eternia:house/"+def.getId();
                    if(!owned.contains(content)||!HouseUnlocks.fits(def.getHousingKind(),guild))continue;
                    choices.add(new ChoicePage.Choice(name(def.getDisplayName(),def.getId()),"Place",(r,s)->placeHouse(p,r,s,player,guild,def.getId()),content));
                }
                return choices;
            });
    }
    /** The guild's decorations and stations, to place on the guild plot the player stands on. */
    public static void guildDecorations(EterniaModPlugin p,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,Owner guild) {
        ChoicePage.openLoading(ref,store,player,"Guild decorations and stations","Stand on your guild plot and choose Place. Everyone in the guild shares these.",
            ()->SocialUiBootstrap.supply(p.getServices(),()->{
                p.getServices().guildBenefits().ensureWaygateProp(guild.id());
                return p.getServices().batch(()->CollectionInventory.summarize(p.getServices().ownership().grants(guild),p.getServices().provenance().ownedInstances(guild),java.time.Instant.now()));
            }),stock->{
                var choices=new ArrayList<ChoicePage.Choice>();
                com.hexvane.eterniamod.prop.VanillaFurniture.sets().forEach((set,pieces)->choices.add(new ChoicePage.Choice(
                    UiPresentation.friendlyId(set)+" · "+com.hexvane.eterniamod.prop.VanillaFurniture.setCount(set,pieces.size()),"Open set",(r,s)->ChoicePage.open(r,s,player,
                        UiPresentation.friendlyId(set),"Choose a piece. You can place as many as fit on the plot.",
                        pieces.stream().map(piece->new ChoicePage.Choice(piece.displayName(),"Place",(rr,ss)->placeProp(p,rr,ss,player,guild,piece.id()),piece.block())).toList()),pieces.getFirst().block())));
                for(var item:stock){
                    var def=item.contentId().startsWith("eternia:prop/")?p.getPropCatalog().get(item.contentId().substring("eternia:prop/".length())):null;
                    if(def==null||com.hexvane.eterniamod.prop.VanillaFurniture.includes(def.getId())||com.hexvane.eterniamod.production.Professions.comingSoonProp(item.contentId()))continue;
                    if(!item.unlimited()&&item.available()+item.packed()<=0)continue;
                    choices.add(new ChoicePage.Choice(name(def.getDisplayName(),def.getId())+" · "+item.status(),"Place",(r,s)->placeProp(p,r,s,player,guild,def.getId()),item.contentId()));
                }
                return choices;
            });
    }
    private static String name(String shown,String id){return shown==null?UiPresentation.friendlyId(id):shown;}
    /** Starts placing house style {@code id} on the plot the player stands on (the placement page). */
    public static void placeHouse(EterniaModPlugin p,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,Owner owner,String id){
        var current=placementPlot(p,ref,store,player,owner,null);if(current==null)return;
        var world=store.getExternalData().getWorld();
        var page=store.getComponent(ref,Player.getComponentType()).getPageManager().getCustomPage();
        var plotId=current.getPlotId();
        java.util.concurrent.CompletableFuture.supplyAsync(()->HouseUnlocks.usable(p.getServices(),owner,player.getUuid(),"eternia:house/"+id),CHECKS.get())
            .whenCompleteAsync((owned,failure)->{
                if(!ref.isValid() || player.getReference()!=ref) return;
                var component=store.getComponent(ref,Player.getComponentType());
                if(component==null || component.getPageManager().getCustomPage()!=page) return;
                if(failure!=null){
                    p.getLogger().atWarning().withCause(failure).log("Could not check house style ownership");
                    player.sendMessage(Message.raw("Your house styles could not be checked. Try again in a moment."));
                    return;
                }
                if(!owned){player.sendMessage(Message.raw("You do not own this house style yet."));return;}
                var plot=placementPlot(p,ref,store,player,owner,null);
                if(plot!=null && plotId.equals(plot.getPlotId())) openHousePreview(p,ref,store,player,plot,id);
            },world);
    }
    private static void openHousePreview(EterniaModPlugin p,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,HubPlotRecord current,String id){
        var def=p.getBuildingCatalog().get(id);if(def==null)return;
        if(current.hasBuilding()){player.sendMessage(Message.raw("Pack the house on this plot before placing another. Open Home and press Pack house."));return;}
        Vector3i anchor=BuildingPlacementSnapUtil.anchorAtPlayerFeet(ref,store);if(anchor==null)return;
        var session=new BuildingPlacementSession(store.getExternalData().getWorld(),current.getPlotId(),anchor,0,id);
        BuildingPlacementValidator.findValidPosition(store.getExternalData().getWorld(),current,player.getUuid(),session,def,p);BuildingPlacementSessions.put(player.getUuid(),session);
        var pages=store.getComponent(ref,Player.getComponentType()).getPageManager();
        pages.openCustomPage(ref,store,new BuildingPlacementPage(player,session).withReturnFrom(pages.getCustomPage()));
    }
    /** Starts carrying decoration {@code id} on the plot the player stands on. */
    public static void placeProp(EterniaModPlugin p,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,Owner owner,String id){
        var def=p.getPropCatalog().get(id);if(def==null)return;
        var current=placementPlot(p,ref,store,player,owner,def);if(current==null)return;
        if(id.equals("guild_waygate")&&!com.hexvane.eterniamod.runtime.GuildWaygate.canPlaceNow(p,current,owner)){player.sendMessage(Message.raw("Place one Guild Waygate on your guild estate after unlocking guild travel."));return;}
        Vector3i anchor=BuildingPlacementSnapUtil.anchorInFrontOfPlayer(ref,store);if(anchor==null)return;
        PropCarry.start(ref,store,player,new PropPlacementSession(store.getExternalData().getWorld(),current.getPlotId(),anchor,0,id,owner));
    }
    private static HubPlotRecord placementPlot(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,Owner owner,com.hexvane.eterniamod.prop.PropDefinition prop){
        var transform=store.getComponent(ref,com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
        var position=transform==null?null:transform.getPosition();
        var plot=position==null?null:EterniaWorldRegistries.getOrCreateHubPlotManager(store.getExternalData().getWorld(),plugin).findPlotContainingHorizontal((int)Math.floor(position.x),(int)Math.floor(position.z));
        // World thread: answered from memory. Saving the placement authorizes it again against storage.
        boolean allowed = plot != null && (prop == null
            ? owner.equals(HousingAccess.owner(plot)) && HousingAccess.canNow(plugin,plot,player.getUuid(),"housing.structure")
            : HousingCustody.canNow(plugin,plot,player.getUuid(),owner,HousingCustody.placementCapability(prop)));
        if(!allowed){player.sendMessage(Message.raw(owner.kind()==Owner.Kind.PLAYER?"Stand on your personal plot to place this item.":"Stand on a guild plot where your role allows this item to be placed."));return null;}
        return plot;
    }

}

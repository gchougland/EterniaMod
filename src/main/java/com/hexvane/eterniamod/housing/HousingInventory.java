package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.runtime.WorkerPools;
import java.util.concurrent.ExecutorService;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.placement.*;
import com.hexvane.eterniamod.ui.*;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;
import org.joml.Vector3i;

public final class HousingInventory {
    private record InventoryKey(Owner owner,String kind,List<String> ids) {}
    private record Stock(List<ProvenanceService.Instance> instances,Map<String,Long> available) {}
    private HousingInventory(){}
    /** Every way into housing opens the Journal's Home, after any unfinished placement is picked up. */
    public static void open(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        if(prepare(plugin,ref,store,player))return;
        com.hexvane.eterniamod.socialui.SocialUiBootstrap.openJournal(ref,store,player,com.hexvane.eterniamod.socialui.EterniaServicesPage.Section.HOUSING);
    }
    /** Finishes a stuck pickup and reopens an unfinished placement. True when a page was opened. */
    public static boolean prepare(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        healStuckPickups(plugin,store,player);
        return resume(plugin,ref,store,player);
    }
    /** The old card menu. No longer linked from anywhere; Home in the Journal replaced it. */
    public static void openCards(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        var cards=new ArrayList<IllustratedMenuPage.Card>();
        Owner personal=Owner.player(player.getUuid());
        cards.add(new IllustratedMenuPage.Card("YOUR HOUSE STYLES","Browse your homes. Stand on your personal plot to place one.",ContentImages.path("eternia:house/log_cabin",false),"House styles",(r,s)->houses(plugin,r,s,player,personal)));
        cards.add(new IllustratedMenuPage.Card("YOUR DECORATIONS","Furniture, garden treasures and packed belongings for your own plot.",ContentImages.path("eternia:prop/potion_shelf",false),"Decorations",(r,s)->props(plugin,r,s,player,personal)));
        var membership=plugin.getServices().guilds().membership(player.getUuid()).orElse(null);
        if(membership!=null){
            Owner guild=Owner.guild(membership.guildId());
            plugin.getServices().guildBenefits().ensureWaygateProp(guild.id());
            cards.add(new IllustratedMenuPage.Card("GUILD HOUSE STYLES","Homes owned by your guild. Your role controls building on the estate.",ContentImages.path("eternia:house/founders_hall",false),"Guild houses",(r,s)->houses(plugin,r,s,player,guild)));
            cards.add(new IllustratedMenuPage.Card("GUILD DECORATIONS","A separate collection shared by your guild. Personal items stay in your collection.","EterniaMod/Icons/guild.png","Guild decorations",(r,s)->props(plugin,r,s,player,guild)));
        }
        cards.add(new IllustratedMenuPage.Card("PALETTES & PATHS","Choose your materials, add a room or lay a welcoming garden path.","EterniaMod/Icons/palette.png","Customize home",(r,s)->com.hexvane.eterniamod.customization.CustomizationMenus.open(plugin,r,s,player)));
        cards.add(new IllustratedMenuPage.Card("MANAGE YOUR HOME","Find your land, pack a house style or move your whole furnished plot.","EterniaMod/Icons/plot.png","Manage plots",(r,s)->manage(plugin,r,s,player)));
        IllustratedMenuPage.open(ref,store,player,"Housing inventory","BUILD SOMETHING THAT FEELS LIKE HOME","Browse from anywhere. To place a house or decoration, stand on the plot that will hold it.",cards);
    }
    private static void manage(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player){
        var choices=new ArrayList<ChoicePage.Choice>();
        choices.add(new ChoicePage.Choice("Find your plot, restore a packed home or move your whole furnished plot","My plots",(r,s)->MyPlotsPage.open(plugin,r,s,player),"eternia:plot/free"));
        choices.add(new ChoicePage.Choice("Stand on your plot to pack its house style. Pack decorations and additions first.","Pack house",(r,s)->{
            var current=EterniaWorldRegistries.getOrCreateHubPlotManager(s.getExternalData().getWorld(),plugin).findPlotAtPlayerOrTarget(r,s);
            if(current==null||!HousingAccess.can(plugin,current,player.getUuid(),"housing.structure")){player.sendMessage(Message.raw("Stand on a plot where you can change the house first."));return;}
            if(!current.hasBuilding()){player.sendMessage(Message.raw("No house is placed on this plot."));return;}
            s.getComponent(r,Player.getComponentType()).getPageManager().openCustomPage(r,s,new BuildingPickupPage(player,current.getPlotId()).withReturnFrom(s.getComponent(r,Player.getComponentType()).getPageManager().getCustomPage()));
        },"eternia:move/house"));
        ChoicePage.open(ref,store,player,"Manage your home","Keep your belongings when changing your home or moving to a new neighborhood.",choices);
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
    private static void houses(EterniaModPlugin p,Ref<EntityStore> r,Store<EntityStore>s,PlayerRef player,Owner owner) {
        var choices=new ArrayList<ChoicePage.Choice>();
        var definitions=List.copyOf(p.getBuildingCatalog().asMap().values());
        var owned=p.getServices().readView(new InventoryKey(owner,"houses:"+player.getUuid(),definitions.stream().map(d->d.getId()).toList()),java.time.Duration.ofSeconds(2),()->definitions.stream().filter(d->HouseUnlocks.fits(d.getHousingKind(),owner)&&HouseUnlocks.usable(p.getServices(),owner,player.getUuid(),"eternia:house/"+d.getId())).map(d->d.getId()).collect(java.util.stream.Collectors.toUnmodifiableSet()));
        for(var def:definitions)if(owned.contains(def.getId()))choices.add(new ChoicePage.Choice(def.getDisplayName()==null?com.hexvane.eterniamod.ui.UiPresentation.friendlyId(def.getId()):def.getDisplayName(),"Place",(ref,store)->placeHouse(p,ref,store,player,owner,def.getId()),"eternia:house/"+def.getId()));
        ChoicePage.open(r,s,player,owner.kind()==Owner.Kind.GUILD?"Guild house styles":"Your house styles","Browse from anywhere. Stand on your "+(owner.kind()==Owner.Kind.GUILD?"guild estate":"personal plot")+" to place a house. Leave five blocks inside borders and away from roads.",choices);
    }
    private static void props(EterniaModPlugin p,Ref<EntityStore>r,Store<EntityStore>s,PlayerRef player,Owner owner) {
        var choices=new ArrayList<ChoicePage.Choice>();
        com.hexvane.eterniamod.prop.VanillaFurniture.sets().forEach((set,pieces)->choices.add(new ChoicePage.Choice(
            UiPresentation.friendlyId(set)+" · "+com.hexvane.eterniamod.prop.VanillaFurniture.setCount(set,pieces.size()),"Open set",(ref,store)->ChoicePage.open(ref,store,player,
                UiPresentation.friendlyId(set),set.equals("Trees")?"Choose a tree to place on your plot.":"Choose a piece. You can place as many as fit on your plot.",
                pieces.stream().map(piece->new ChoicePage.Choice(piece.displayName(),"Place",(rr,ss)->placeProp(p,rr,ss,player,owner,piece.id()),piece.block())).toList()),pieces.getFirst().block())));
        var ids=p.getPropCatalog().ids().stream().filter(id->!com.hexvane.eterniamod.prop.VanillaFurniture.includes(id)).toList();
        var stock=p.getServices().readView(new InventoryKey(owner,"props",ids),java.time.Duration.ofSeconds(2),()->{var amounts=new HashMap<String,Long>();for(var id:ids)amounts.put("eternia:prop/"+id,p.getServices().ownership().available(owner,"eternia:prop/"+id));return new Stock(p.getServices().provenance().ownedInstances(owner),Map.copyOf(amounts));});
        var instances=stock.instances();var packed=instances.stream().filter(i->i.state().equals("PACKED")).toList();
        for(var def:p.getPropCatalog().asMap().values()) {
            if(com.hexvane.eterniamod.prop.VanillaFurniture.includes(def.getId())) continue;
            String content="eternia:prop/"+def.getId();long available=stock.available().getOrDefault(content,0L);long stored=packed.stream().filter(i->i.contentId().equals(content)).count();
            long placed=instances.stream().filter(i->i.contentId().equals(content)&&i.state().equals("PLACED")).count();
            if(available+stored==0){
                if(placed>0)choices.add(new ChoicePage.Choice((def.getDisplayName()==null?UiPresentation.friendlyId(def.getId()):def.getDisplayName())+" · "+placed+" placed. Use the Packaging Wand to recover it.","My plots",(rr,ss)->MyPlotsPage.open(p,rr,ss,player),content));
                continue;
            }
            choices.add(new ChoicePage.Choice((def.getDisplayName()==null?com.hexvane.eterniamod.ui.UiPresentation.friendlyId(def.getId()):def.getDisplayName())+"  ·  "+available+" available, "+stored+" packed","Place",(ref,store)->placeProp(p,ref,store,player,owner,def.getId()),content));
        }
        boolean guild=owner.kind()==Owner.Kind.GUILD;
        ChoicePage.open(r,s,player,guild?"Guild decorations":"Decorations",guild?"Browse from anywhere. Stand on your guild estate or an attached member plot to place these, with permission from your guild.":"Browse from anywhere. Stand on your personal plot to place these decorations. Packed decorations keep their contents.",choices);
    }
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
        if(current.hasBuilding()){player.sendMessage(Message.raw("Pack the existing house before placing another style."));return;}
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

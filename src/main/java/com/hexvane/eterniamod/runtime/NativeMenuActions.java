package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.socialui.*;
import com.hexvane.eterniamod.ui.ChoicePage;
import com.hexvane.eterniamod.inventory.ui.*;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;

public final class NativeMenuActions implements SocialUiActions {
    private final EterniaModPlugin plugin;
    public NativeMenuActions(EterniaModPlugin plugin){this.plugin=plugin;}
    @Override public Result perform(Action action,Ref<EntityStore>ref,Store<EntityStore>store,PlayerRef player) {
        switch(action) {
            case ARCHITECT_LEDGER -> com.hexvane.eterniamod.customization.CustomizationTools.ledger(plugin,ref,store,player);
            case HOUSING_INVENTORY -> HousingInventory.open(plugin,ref,store,player);
            case HOUSING_CLAIM -> {
                // Hex worlds: no walking the deed around. The Claim Map opens right here (the toolkit is still topped up).
                if(com.hexvane.eterniamod.claimmap.ClaimMapRoutes.inHexWorld(store)){com.hexvane.eterniamod.customization.CustomizationTools.reissue(ref,store,player,true);com.hexvane.eterniamod.claimmap.ClaimMapRoutes.claim(plugin,ref,store,player);return Result.openedPage();}
                var notice=com.hexvane.eterniamod.customization.CustomizationTools.reissue(ref,store,player,true)+" To claim your free house hexagon, travel to the housing world and type /e claim.";player.sendMessage(Message.raw(notice));return Result.notice(notice);}
            case HOUSING_MANAGE -> {player.sendMessage(Message.raw(com.hexvane.eterniamod.customization.CustomizationTools.reissue(ref,store,player,true)));HousingInventory.open(plugin,ref,store,player);}
            case GUILD_HOUSING -> {
                boolean hexWorld = com.hexvane.eterniamod.claimmap.ClaimMapRoutes.inHexWorld(store);
                var choices = new ArrayList<ChoicePage.Choice>();
                if (hexWorld) choices.add(new ChoicePage.Choice("Choose guild land on the hexagon map", "Open map",
                    (r,s) -> com.hexvane.eterniamod.claimmap.ClaimMapRoutes.claimNew(plugin,r,s,player,true)));
                choices.addAll(List.of(
                new ChoicePage.Choice("Furnish the estate","Inventory",(r,s)->HousingInventory.open(plugin,r,s,player)),
                new ChoicePage.Choice("Stand on the estate, then choose Guild decorations to place your unlocked Waygate portal","Place Waygate",(r,s)->HousingInventory.open(plugin,r,s,player),"eternia:prop/guild_waygate"),
                new ChoicePage.Choice("Plan or remove a community road","Roads",(r,s)->com.hexvane.eterniamod.guildroads.GuildRoads.open(r,s,player)),
                new ChoicePage.Choice("See and give the guild's own Crowns, spent on more guild plots and hexagons","Guild Crowns",(r,s)->GuildCrownsMenu.open(plugin,r,s,player)),
                new ChoicePage.Choice("See and give the guild's Coins, spent on guild land in adventure worlds","Guild Coins",(r,s)->com.hexvane.eterniamod.wildland.GuildCoinsMenu.open(plugin,r,s,player)),
                new ChoicePage.Choice("Redeem a purchased guild upgrade","Review vouchers",(r,s)->GuildBenefitsMenu.open(plugin,r,s,player))));
                String guidance = com.hexvane.eterniamod.hexplots.HexPlotSettings.current().guildEstateGuidance(plugin.getRuntimeConfig().local());
                ChoicePage.open(ref,store,player,"Guild estate", guidance + (hexWorld
                    ? " You can buy more guild plots and hexagons with guild Crowns."
                    : " Visit a housing world and open Guild estate to choose land on the hexagon map."), choices);
            }
            case WORLD_SELECT -> {
                WorldDestinationsMenu.open(plugin,ref,store,player);
            }
            case HUB_TRAVEL -> {
                var hub=plugin.getInfrastructure().worlds().entrySet().stream().filter(e->e.getValue().role().equals("hub")).findFirst().orElse(null);
                if(hub==null)return Result.notice("A hub destination has not been configured yet.");
                plugin.getTravel().selectWorld(player,hub.getKey());return Result.notice("Travel requested. The destination is checked before teleporting.");
            }
            case STORE_OPEN -> {
                com.hexvane.eterniamod.premium.PremiumShopPage.open(plugin,ref,store,player);
            }
            case SHOP_BROWSE -> SocialUiBootstrap.open(ref,store,player,plugin.getServices(),this,EterniaServicesPage.Section.SHOP);
            case SHOP_MANAGE -> CommerceDeskPage.open(plugin,ref,store,player,CommerceDeskPage.Mode.MY_SHOP);
            case ITEM_DESK -> CommerceDeskPage.open(plugin,ref,store,player,CommerceDeskPage.Mode.DELIVERIES);
            case TRADE_DESK -> CommerceDeskPage.open(plugin,ref,store,player,CommerceDeskPage.Mode.TRADES);
        }
        return Result.openedPage();
    }
    @Override public Result composeMail(String recipient,String subject,String body,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player){
        CommerceDeskPage.open(plugin,ref,store,player,CommerceDeskPage.Mode.MAIL,"",recipient,subject,body);return Result.openedPage();
    }
    @Override public Result visitShop(String listingId,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player){
        var component=store.getComponent(ref,Player.getComponentType());var origin=component==null?null:component.getPageManager().getCustomPage();
        var sourceWorld = store.getExternalData().getWorld();
        NativeShopTravel.loadShop(plugin, listingId).thenAcceptAsync(shop -> {
            if (!ref.isValid() || component == null || component.getPageManager().getCustomPage() != origin) return;
            try {
                NativeShopTravel.requireAtShop(plugin, ref, store, player, shop.listing());
            } catch (IllegalStateException away) {
                travelToShop(shop, player, listingId, origin);
                return;
            }
            CommerceDeskPage.open(plugin,ref,store,player,CommerceDeskPage.Mode.BUY,listingId,"1","","");
        }, sourceWorld).exceptionally(error -> {
            player.sendMessage(Message.raw("That shop is unavailable. Refresh the directory and try again."));
            return null;
        });
        return Result.notice("Checking the seller's shop entrance…");
    }
    private void travelToShop(NativeShopTravel.Shop shop, PlayerRef player, String listingId,
                              com.hypixel.hytale.server.core.entity.entities.player.pages.CustomUIPage origin) {
        NativeShopTravel.visit(plugin,player,shop).whenComplete((arrived,failure)->{
            var current=player.getReference();if(current==null||!current.isValid())return;var currentStore=current.getStore();
            try{currentStore.getExternalData().getWorld().execute(()->{
                if(!current.isValid())return;var playerComponent=currentStore.getComponent(current,Player.getComponentType());
                if(failure!=null||!Boolean.TRUE.equals(arrived)){player.sendMessage(Message.raw("That shop is unavailable or its entrance is obstructed. Refresh the directory and try again."));return;}
                player.sendMessage(Message.raw("You can use the shop doors. Choose Return from visit in the market menu, or /e shopreturn, to go back."));
                if(playerComponent!=null&&playerComponent.getPageManager().getCustomPage()==origin&&origin!=null)CommerceDeskPage.open(plugin,current,currentStore,player,CommerceDeskPage.Mode.BUY,listingId,"1","","");
                else player.sendMessage(Message.raw("You arrived at the shop. Open Player shops and select this listing to purchase here."));
            });}catch(RuntimeException ignored){}
        });
    }
}

package com.hexvane.eterniamod.premium;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.seasonsales.SeasonSaleText;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hexvane.eterniamod.ui.UiPresentation;
import com.hexvane.eterniamod.ui.UiAnchors;
import com.hypixel.hytale.codec.*;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.protocol.packets.interface_.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.ui.builder.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;
import java.util.function.Supplier;

/** The world thread renders detached snapshots; database work uses the shared service-menu executor. */
public final class PremiumShopPage extends EterniaInteractiveCustomUIPage<PremiumShopPage.Data> {
    private final EterniaModPlugin plugin;
    private final UUID actor;
    private final Map<String,String> routes=new HashMap<>();
    private PremiumShopSnapshot snapshot=PremiumShopSnapshot.empty();
    private List<PremiumService.Item> visible=List.of();
    private List<String> categories=List.of();
    private String search="",category="All",notice="Loading the Crown Store…",requestId,confirmNotice;
    private long generation;
    private boolean busy,initial=true;
    private PremiumService.Item selected;
    private com.hypixel.hytale.protocol.Model entityModel;

    private com.hypixel.hytale.protocol.Model modelFor(PremiumService.Item item) {
        var definitions=item.benefits().stream().map(b->snapshot.definitions().get(b.contentId())).toList();
        if(definitions.isEmpty() || definitions.stream().anyMatch(Objects::isNull))return null;
        var first=definitions.getFirst();
        if(definitions.size()==1 && (first.kind()==CollectionService.Kind.PET || first.kind()==CollectionService.Kind.MOUNT)){
            var asset=com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset.getAssetMap().getAsset(first.assetId());
            return asset==null?null:com.hypixel.hytale.server.core.asset.type.model.config.Model.createUnitScaleModel(asset).toPacket();
        }
        if(definitions.stream().allMatch(d->d.kind()==CollectionService.Kind.WEARABLE))
            return com.hexvane.eterniamod.collections.CustomWearables.preview(definitions.stream().map(CollectionService.Definition::assetId).toList());
        return null;
    }

    private static final int CARDS_PER_ROW=3;
    private static String imageId(PremiumService.Item item){return item.bundlePrices().isEmpty()?item.benefits().getFirst().contentId():item.id();}
    private static String categoryIcon(String category){return switch(category){case "All"->"crown";case "Companions"->"pet";case "Furnishings"->"furnishing";case "Guild charters"->"charter";case "Housing"->"housing";case "Season passes"->"season";case "Titles"->"title";case "Wardrobe"->"wardrobe";default->"collection";};}
    private PremiumShopPage(EterniaModPlugin plugin,PlayerRef player){super(player,CustomPageLifetime.CanDismissOrCloseThroughInteraction,Data.CODEC);this.plugin=plugin;actor=player.getUuid();preview=new com.hexvane.eterniamod.ui.PrefabCardPreview(player);}
    public static void open(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player){
        if(!SocialUiBootstrap.isOpen(plugin.getServices())||!ref.isValid())return;
        var component=store.getComponent(ref,Player.getComponentType());
        if(component!=null)component.getPageManager().openCustomPage(ref,store,new PremiumShopPage(plugin,player));
    }
    @Override public void build(Ref<EntityStore> ref,UICommandBuilder c,UIEventBuilder e,Store<EntityStore> store){
        c.append("EterniaMod/PremiumShopPage.ui");bindHome(e);showWallet(c,ref,store);routes.clear();com.hexvane.eterniamod.socialui.SocialUiBootstrap.journalTabs(c,"STORE",busy,(tab,route)->bind(e,tab,route));var balance=snapshot.balance();

        c.set("#Notice.Text",busy?"Working…":balance.owed()>0?"A refunded Crown purchase left "+balance.owed()+" Crowns to restore before further purchases.":notice);
        var cats=new ArrayList<String>();cats.add("All");snapshot.items().stream().map(PremiumService.Item::category).filter(name->!name.equals("All")).distinct().sorted().forEach(cats::add);categories=List.copyOf(cats);
        for(int n=0;n<categories.size();n++){
            String name=categories.get(n);
            bind(e,com.hexvane.eterniamod.ui.JournalChrome.sideTab(c,"#Categories",n,PremiumService.categoryLabel(name),categoryIcon(name),category.equals(name),busy),"Category:"+n);
        }
        c.set("#Catalog.Visible",selected==null);c.set("#ConfirmView.Visible",selected!=null);
        if(selected==null){
            c.append("#SearchBar","EterniaMod/CatalogSearch.ui");
            c.set("#SearchText.Value", search);
            bind(e,"#SearchApply","Search");
            bind(e,"#SearchClear","Clear");
            String query=search.toLowerCase(Locale.ROOT);
            visible=snapshot.items().stream().filter(item->category.equals("All")||item.category().equals(category))
                .filter(item->item.name().toLowerCase(Locale.ROOT).contains(query) || item.description().toLowerCase(Locale.ROOT).contains(query)).toList();
            c.set("#SearchEmpty.Visible", !busy && !query.isEmpty() && visible.isEmpty());
            for(int n=0;n<visible.size();n++){
                var item=visible.get(n);
                String row="#Cards["+(n/CARDS_PER_ROW)+"]";
                if(n%CARDS_PER_ROW==0){
                    c.append("#Cards","EterniaMod/PremiumCard.ui");
                    for(int card=0;card<CARDS_PER_ROW;card++)c.set(row+" #Card"+card+".Visible",n+card<visible.size());
                }
                String s=row+" #Card"+(n%CARDS_PER_ROW);
                com.hexvane.eterniamod.ui.ContentImages.show(c,s+" #ItemImage",imageId(item),false);
                c.set(s+" #ItemName.Text",item.name());c.set(s+" #ItemDescription.Text",item.description());c.set(s+" #ItemCategory.Text",PremiumService.categoryLabel(item.category()));
                c.set(s+" #Price.Text",String.format(Locale.US,"%,d",snapshot.quote(item).price()));boolean owned=snapshot.owned().contains(item.id());
                long savings=owned?0:snapshot.savings(item);
                c.set(s+" #SaleBadge.Text",owned?"":savings>0?"Save "+savings:!item.bundlePrices().isEmpty()?"Bundle":SeasonSaleText.badge(snapshot.sale(item),snapshot.at()));
                c.set(s+" #Review.Text",owned?"Owned":com.hexvane.eterniamod.ui.PrefabCardPreview.supports(imageId(item)) || item.benefits().stream().allMatch(b->snapshot.definitions().containsKey(b.contentId()))?"View":"Details");c.set(s+" #Review.Disabled",busy);bind(e,s+" #Review","Select:"+n);
            }
        }else{
            String content=imageId(selected);
            boolean prefab=com.hexvane.eterniamod.ui.PrefabCardPreview.supports(content);
            entityModel=modelFor(selected);
            boolean model=prefab || entityModel!=null;
            c.set("#WorldPreview.Visible",prefab);
            if(prefab && !busy) bind(e,"#WorldPreview","WorldPreview");
            com.hexvane.eterniamod.ui.ContentImages.shopPreview(c,content,model);
            c.set("#PrefabPreview.Visible",model);
            c.set("#PreviewHint.Visible",model);
            String description=selected.description();
            if (selected.benefits().stream().allMatch(b -> com.hexvane.eterniamod.domain.DecorationUnlock.applies(b.contentId())))
                description += "\nUnlock once and place as many copies as fit on your plot.";
            if(!selected.bundlePrices().isEmpty() && snapshot.quote(selected).missing().size()<selected.benefits().size()){
                var names=selected.benefits().stream().map(b->b.contentId()).filter(snapshot.ownedContent()::contains)
                    .map(UiPresentation::contentName).toList();
                description+="\nAlready yours: "+String.join(", ",names)+".";
            }
            c.set("#SelectedName.Text",selected.name());c.set("#SelectedDescription.Text",description);
            c.setObject("#SelectedDescription.Anchor",UiAnchors.height(Math.max(100,UiPresentation.wrappedHeight(description,540,25))));c.setObject("#SelectedName.Anchor",UiAnchors.height(Math.max(58,UiPresentation.wrappedHeight(selected.name(),540,36))));
            boolean owned=snapshot.owned().contains(selected.id()),onSale=snapshot.onSale(selected);var sale=snapshot.sale(selected);long price=snapshot.quote(selected).price();
            c.set("#SelectedPrice.Text",owned?String.format(Locale.US,"Already yours.\nYour balance: %,d Crowns",balance.available()):!onSale?String.format(Locale.US,"Price: %,d Crowns\nYour balance: %,d Crowns",price,balance.available()):String.format(Locale.US,"Price: %,d Crowns\nYour balance: %,d Crowns\nAfter purchase: %,d Crowns",price,balance.available(),Math.max(0,balance.available()-price)));
            // A rejected purchase explains itself here; otherwise season items say when they can be bought.
            String saleNote=confirmNotice!=null?confirmNotice:owned?"":SeasonSaleText.note(sale);
            if(!owned && onSale && confirmNotice==null && !selected.bundlePrices().isEmpty()){
                var q=snapshot.quote(selected);long savings=snapshot.savings(selected);
                saleNote=q.missing().size()+" of "+selected.benefits().size()+" pieces to unlock."
                    +(savings>0?String.format(Locale.US," Save %,d Crowns compared with buying them separately.",savings):"");
            }
            c.set("#SaleNote.Text",saleNote);c.set("#SaleNote.Visible",!saleNote.isEmpty());
            c.set("#Purchase.Text",owned?"Owned":!onSale?SeasonSaleText.closedButton(sale.state()):"Confirm purchase");
            c.set("#Purchase.Disabled",busy||owned||!onSale||balance.available()<price);
        }
        for(String action:List.of("Close","GetCrowns","Back","Purchase"))bind(e,"#"+action,action);
        for(String action:List.of("GetCrowns","Back"))c.set("#"+action+".Disabled",busy);
        if(initial){initial=false;store.getExternalData().getWorld().execute(()->refresh(ref,store));}
    }
    private final com.hexvane.eterniamod.ui.PrefabCardPreview preview;
    /** Every rebuild recreates the viewer, so the open item's model follows each rebuild; no item clears it. */
    @Override protected void rebuild(){super.rebuild();if(isDismissed())return;var item=selected;preview.show(item==null?null:imageId(item),item==null?null:entityModel);}
    @Override public void onDismiss(Ref<EntityStore> ref,Store<EntityStore> store){preview.clear();super.onDismiss(ref,store);}
    private void bind(UIEventBuilder events,String selector,String action){String token=generation+":"+routes.size();routes.put(token,action);var event=new EventData().append("Action",token);
        if(action.equals("Search"))event.append("@Search","#SearchText.Value");
        events.addEventBinding(CustomUIEventBindingType.Activating,selector,event,false);}
    @Override public void handleDataEvent(Ref<EntityStore> ref,Store<EntityStore> store,Data data){
        if(data.action==null||isDismissed())return;
        try{store.getExternalData().getWorld().execute(()->handle(ref,store,data));}catch(RuntimeException ignored){/* The old world is stopping. */}
    }
    private void handle(Ref<EntityStore> ref,Store<EntityStore> store,Data data){
        if(!current(ref,store))return;String action=routes.get(data.action);if(action==null)return;
        if(action.startsWith("nav:") && !busy){com.hexvane.eterniamod.socialui.SocialUiBootstrap.openJournalTab(ref,store,playerRef,action.substring(4));return;}
        if(action.equals("Close")){close();return;}if(busy)return;
        try{
            if(action.equals("Search") || action.equals("Clear")){
                search=action.equals("Clear") || data.search==null ? "" : data.search.substring(0,Math.min(80,data.search.length())).strip();
            }else if(action.equals("GetCrowns")){
                String url=plugin.getRuntimeConfig().websiteUrl();notice=url.isBlank()?"Website top-ups are not configured. Local testers can collect example Crowns from /e playground.":"Your secure Crown top-up link is in chat.";
                if(!url.isBlank()){
                    String storeUrl=url.replaceAll("/+$","")+"/store";
                    close();
                    playerRef.sendMessage(Message.raw("Click to get Crowns: ").insert(Message.raw(storeUrl).link(storeUrl)));
                    return;
                }
            }else if(action.startsWith("Category:")){
                int index=Integer.parseInt(action.substring(9));if(index>=0&&index<categories.size()){category=categories.get(index);selected=null;requestId=null;confirmNotice=null;}
            }else if(action.startsWith("Select:")&&selected==null){
                int index=Integer.parseInt(action.substring(7));if(index>=0&&index<visible.size()){selected=visible.get(index);confirmNotice=null;requestId=snapshot.owned().contains(selected.id())?null:UUID.randomUUID().toString();}
            }else if(action.equals("Back")){selected=null;requestId=null;confirmNotice=null;}
            else if(action.equals("WorldPreview") && selected!=null){
                String path=com.hexvane.eterniamod.ui.PrefabCardPreview.prefabPath(imageId(selected));
                if(path!=null && com.hexvane.eterniamod.placement.PropCarry.preview(ref,store,playerRef,path,selected.name()))return;
                confirmNotice="Could not start the preview. Put away any active tool and try again.";
            }
            else if(action.equals("Purchase")&&selected!=null&&requestId!=null){
                var reviewed=selected;var quote=snapshot.quote(reviewed);String receipt=requestId;
                work(ref,store,()->{
                    try{var purchase=PremiumShopSnapshot.checkout(plugin.getServices(),actor,reviewed,receipt,quote);return new Loaded(purchase.snapshot(),purchase.order().name()+" is yours. Find it in housing inventory, Collection, a Season Pass, or guild upgrades.",true);}
                    catch(DomainException rejected){
                        // A page left open past a season's end: keep the review open, explain, and show the current state.
                        if(rejected.code()!=DomainException.Code.INVALID_STATE && rejected.code()!=DomainException.Code.CONFLICT)throw rejected;
                        return new Loaded(PremiumShopSnapshot.load(plugin.getServices(),actor),rejected.getMessage(),false,true);
                    }
                });return;
            }
            generation++;rebuild();
        }catch(RuntimeException failure){failure(failure);generation++;rebuild();}
    }
    private void refresh(Ref<EntityStore> ref,Store<EntityStore> store){work(ref,store,()->new Loaded(PremiumShopSnapshot.load(plugin.getServices(),actor),"Choose something for your home or your next adventure.",false));}
    private void work(Ref<EntityStore> ref,Store<EntityStore> store,Supplier<Loaded> operation){
        if(busy||!current(ref,store))return;busy=true;long expected=++generation;rebuild();var world=store.getExternalData().getWorld();
        SocialUiBootstrap.supply(plugin.getServices(),operation).whenComplete((loaded,error)->{
            try{world.execute(()->{
                if(!current(ref,store)||generation!=expected)return;busy=false;
                if(error!=null)failure(error);
                else{snapshot=loaded.snapshot;notice=loaded.notice;confirmNotice=loaded.rejected?loaded.notice:null;if(loaded.purchased){selected=null;requestId=null;}
                    if(selected!=null){var id=selected.id();selected=snapshot.items().stream().filter(item->item.id().equals(id)).findFirst().orElse(selected);}}
                generation++;rebuild();
            });}catch(RuntimeException ignored){/* Detached pages cannot push updates; any committed order remains durable. */}
        });
    }
    private boolean current(Ref<EntityStore> ref,Store<EntityStore> store){
        if(isDismissed()||!ref.isValid()||!SocialUiBootstrap.isOpen(plugin.getServices()))return false;
        var component=store.getComponent(ref,Player.getComponentType());return component!=null&&component.getPageManager().getCustomPage()==this;
    }
    private void failure(Throwable error){
        while(error.getCause()!=null)error=error.getCause();
        notice=error instanceof DomainException?error.getMessage():"The store could not refresh. Retry this purchase or reopen the store to check your balance.";
        if(!(error instanceof DomainException))plugin.getLogger().atWarning().withCause(error).log("Crown store request remains available for safe retry");
    }
    private record Loaded(PremiumShopSnapshot snapshot,String notice,boolean purchased,boolean rejected) {Loaded(PremiumShopSnapshot snapshot,String notice,boolean purchased){this(snapshot,notice,purchased,false);}}
    public static final class Data {public String action,search;public static final BuilderCodec<Data> CODEC=BuilderCodec.builder(Data.class,Data::new).append(new KeyedCodec<>("Action",Codec.STRING),(d,v)->d.action=v,d->d.action).add().append(new KeyedCodec<>("@Search",Codec.STRING),(d,v)->d.search=v,d->d.search).add().build();}
}

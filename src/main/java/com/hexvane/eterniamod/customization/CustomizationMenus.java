package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hexvane.eterniamod.ui.ChoicePage;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;

public final class CustomizationMenus {
    private CustomizationMenus(){}
    public static void open(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        var service=CustomizationBootstrap.service();if(service==null){player.sendMessage(Message.raw("Customization is unavailable."));return;}
        var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(store.getExternalData().getWorld(),plugin).findPlotAtPlayerOrTarget(ref,store);
        if(plot==null){player.sendMessage(Message.raw("Stand in your plot to customize it."));return;}
        var owner = HousingAccess.owner(plot);
        if (owner == null) { player.sendMessage(Message.raw("This plot has no owner.")); return; }
        var component = store.getComponent(ref, Player.getComponentType());
        if (component == null) return;
        var origin = component.getPageManager().getCustomPage();
        var world = store.getExternalData().getWorld();
        var services = plugin.getServices();
        SocialUiBootstrap.supply(services, () -> services.ownership().ownedContent(owner)).whenComplete((owned, error) -> {
            try {
                world.execute(() -> {
                    if (!world.isInThread() || !ref.isValid()) return;
                    var current = store.getComponent(ref, Player.getComponentType());
                    if (current == null || current.getPageManager().getCustomPage() != origin) return;
                    if (error != null) { player.sendMessage(Message.raw("Your materials could not be loaded. Try again.")); return; }
                    var target = EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).findPlotAtPlayerOrTarget(ref,store);
                    if (target == null || !target.getPlotId().equals(plot.getPlotId()) || !owner.equals(HousingAccess.owner(target))) {
                        player.sendMessage(Message.raw("Stand in your plot to customize it."));
                        return;
                    }
                    showMaterials(service, target, owned, ref, store, player);
                });
            } catch (RuntimeException closing) { /* World stopped before the lookup finished. */ }
        });
    }

    private static void showMaterials(CustomizationService service, HubPlotRecord plot, Set<String> owned,
                                      Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        List<ChoicePage.Choice> choices = new ArrayList<>();
        for(var palette:service.catalog().palettes())if(owned.contains("eternia:palette/"+palette.id()))
            choices.add(new ChoicePage.Choice(palette.name(),"Preview palette",(r,s)->preview(player,r,s,()->service.palette(s.getExternalData().getWorld(),plot.getPlotId(),player.getUuid(),palette))));
        for(var path:service.catalog().paths())if(owned.contains("eternia:path/"+path.id()))
            choices.add(new ChoicePage.Choice(path.name()+" · choose a width and review your route","Choose path",(r,s)->pathWidth(service,plot.getPlotId(),path,r,s,player)));
        choices.add(new ChoicePage.Choice("Restore the ground beneath your existing path","Remove path",(r,s)->previewRemoval(service,plot.getPlotId(),player,r,s)));
        choices.add(new ChoicePage.Choice("Replace missing deed and service tools","Reissue tools",(r,s)->player.sendMessage(Message.raw(CustomizationTools.reissue(r,s,player,true)))));
        ChoicePage.open(ref,store,player,"Home customization","Palettes affect authored house surfaces. Paths use level, clear ground inside your lot and stop before public roads. Every change requires confirmation.",choices);
    }
    /** Previews palette {@code id} on the plot the player stands on. */
    public static void palette(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,String id) {
        var service=CustomizationBootstrap.service();var plot=standing(plugin,ref,store,player);if(service==null||plot==null)return;
        service.catalog().palettes().stream().filter(p->p.id().equals(id)).findFirst().ifPresent(palette->preview(player,ref,store,()->service.palette(store.getExternalData().getWorld(),plot.getPlotId(),player.getUuid(),palette)));
    }
    /** Starts laying path {@code id} from where the player stands: choose a width, then a preview. */
    public static void path(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,String id) {
        var service=CustomizationBootstrap.service();var plot=standing(plugin,ref,store,player);if(service==null||plot==null)return;
        service.catalog().paths().stream().filter(p->p.id().equals(id)).findFirst().ifPresent(style->pathWidth(service,plot.getPlotId(),style,ref,store,player));
    }
    /** Previews removing the plot's garden path. */
    public static void removePath(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        var service=CustomizationBootstrap.service();var plot=standing(plugin,ref,store,player);if(service==null||plot==null)return;
        previewRemoval(service,plot.getPlotId(),player,ref,store);
    }
    private static void previewRemoval(CustomizationService service,UUID plot,PlayerRef player,Ref<EntityStore> ref,Store<EntityStore> store){
        var world=store.getExternalData().getWorld();
        var origin=store.getComponent(ref,Player.getComponentType()).getPageManager().getCustomPage();
        var actor=player.getUuid();
        com.hexvane.eterniamod.placement.PropWork.submit(actor,plot,()->service.removePath(world,plot,actor))
            .whenCompleteAsync((preview,error)->{
                if(!ref.isValid())return;
                var component=store.getComponent(ref,Player.getComponentType());
                if(component==null||component.getPageManager().getCustomPage()!=origin)return;
                if(error!=null){
                    while(error instanceof java.util.concurrent.CompletionException && error.getCause()!=null)error=error.getCause();
                    player.sendMessage(Message.raw(Objects.requireNonNullElse(error.getMessage(),"Could not prepare path removal.")));
                    return;
                }
                component.getPageManager().openCustomPage(ref,store,new CustomizationPreviewPage(player,preview).withReturnFrom(origin));
            },world);
    }
    private static com.hexvane.eterniamod.hub.HubPlotRecord standing(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player){
        var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(store.getExternalData().getWorld(),plugin).findPlotAtPlayerOrTarget(ref,store);
        if(plot==null)player.sendMessage(Message.raw("Stand on your plot first."));
        return plot;
    }
    private static void pathWidth(CustomizationService service,UUID plot,CustomizationCatalog.PathStyle style,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player){
        List<ChoicePage.Choice> choices=new ArrayList<>();
        for(int value=1;value<=3;value++){final int width=value;choices.add(new ChoicePage.Choice(width==1?"A narrow garden path":width==2?"Room for a comfortable walkway":"A broad entrance path",width+" block"+(width==1?"":"s")+" wide",(r,s)->PathPaintPage.open(service,plot,style,width,r,s,player)));}
        ChoicePage.open(ref,store,player,"Path width","Choose how wide to paint your path. The map opens where you are standing.",choices);
    }
    private interface PreviewFactory {CustomizationService.Preview get()throws Exception;}
    private static void preview(PlayerRef player,Ref<EntityStore> ref,Store<EntityStore> store,PreviewFactory factory){try{var preview=factory.get();store.getComponent(ref,Player.getComponentType()).getPageManager().openCustomPage(ref,store,new CustomizationPreviewPage(player,preview).withReturnFrom(store.getComponent(ref,Player.getComponentType()).getPageManager().getCustomPage()));}catch(Exception error){player.sendMessage(Message.raw(error.getMessage()==null?"Could not prepare customization preview":error.getMessage()));}}
}

package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.customization.PathPlanner.Cell;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.ui.ChoicePage;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;

/** One square per world column. Editing points only changes this player's draft. */
final class PathPaintPage extends EterniaInteractiveCustomUIPage<ChoicePage.Data> {
    private static final int SIZE=15, HALF=SIZE/2;
    private final CustomizationService service;
    private final CustomizationCatalog.PathStyle style;
    private final UUID plotId;
    private final int width, groundY;
    private final Cell standing;
    private final List<Cell> points=new ArrayList<>();
    private final HubPlotRecord plot;
    private final Set<Cell> landmarks=new HashSet<>();
    private final List<PlotRect> roads;
    private final com.hexvane.eterniamod.hexplots.HexLandView land;
    private ChoicePage widthMenu;
    private final String[] shown=new String[SIZE*SIZE];
    private int centerX,centerZ;
    private Set<Cell> painted=Set.of();
    private boolean reviewing;
    private String status="Each square is one block.";

    private PathPaintPage(PlayerRef player,CustomizationService service,HubPlotRecord plot,CustomizationCatalog.PathStyle style,
                          int width,Cell standing,int y,List<PlotRect> roads,com.hexvane.eterniamod.hexplots.HexLandView land) {
        super(player,CustomPageLifetime.CanDismissOrCloseThroughInteraction,ChoicePage.Data.CODEC);
        this.service=service; this.plot=plot; this.plotId=plot.getPlotId(); this.style=style; this.width=width;
        this.standing=standing; groundY=y; centerX=standing.x(); centerZ=standing.z(); this.roads=roads; this.land=land;
        if(plot.hasBuilding())landmarks.add(new Cell(plot.getBuilding().getAnchorX(),plot.getBuilding().getAnchorZ()));
        for(var prop:plot.getProps())landmarks.add(new Cell(prop.getAnchorX(),prop.getAnchorZ()));
    }

    static void open(CustomizationService service,UUID id,CustomizationCatalog.PathStyle style,int width,
                     Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player) {
        var world=store.getExternalData().getWorld();
        var plugin=EterniaModPlugin.get();
        var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(id);
        if(plot==null){player.sendMessage(com.hypixel.hytale.server.core.Message.raw("This plot is no longer here."));return;}
        var pos=store.getComponent(ref,TransformComponent.getComponentType()).getPosition();
        var page=new PathPaintPage(player,service,plot,style,width,new Cell((int)Math.floor(pos.x),(int)Math.floor(pos.z)),
            (int)Math.floor(pos.y),plugin.getInfrastructure().structureRoads(world.getName()),HexLand.view(plugin,world).orElse(null));
        var manager=store.getComponent(ref,Player.getComponentType()).getPageManager();
        page.widthMenu = manager.getCustomPage() instanceof ChoicePage menu ? menu : null;
        manager.openCustomPage(ref,store,page.withReturnFrom(page.widthMenu));
    }

    private static String tile(int index) {return "#Rows["+index/SIZE+"] #C"+index%SIZE;}
    private Cell cell(int index) {return new Cell(centerX+index%SIZE-HALF,centerZ+index/SIZE-HALF);}
    private boolean road(Cell c) {return roads.stream().anyMatch(r->r.contains(c.x(),c.z()));}
    private boolean available(Cell c) {
        return plot.containsColumn(c.x(),c.z()) || land!=null && land.isStreet(land.lattice().cellAt(c.x(),c.z()));
    }

    @Override public void build(Ref<EntityStore> ref,UICommandBuilder ui,UIEventBuilder events,Store<EntityStore> store) {
        ui.append("EterniaMod/PathPaint.ui"); bindHome(events);
        ui.set("#Title.Text",style.name()+" · "+width+" block"+(width==1?"":"s")+" wide");
        for(int i=0;i<SIZE*SIZE;i++)bind(events,tile(i),"Tile"+i);
        for(String action:List.of("North","South","West","East","Review","Auto","Back","Undo"))bind(events,"#"+action,action);
        Arrays.fill(shown,null);
        draw(ui);
    }

    private static void bind(UIEventBuilder events,String selector,String action) {
        events.addEventBinding(CustomUIEventBindingType.Activating,selector,new EventData().append("Action",action),false);
    }

    private void draw(UICommandBuilder ui) {
        for(int i=0;i<shown.length;i++) {
            Cell c=cell(i);
            String color=painted.contains(c)?"#dfb768":standing.equals(c)?"#70bcda":landmarks.contains(c)?"#985f42":
                road(c)?"#939491":available(c)?"#46654e":"#252f31";
            if(!color.equals(shown[i]))ui.setObject(tile(i)+".Background",new PatchStyle().setColor(Value.of(color)));
            shown[i]=color;
        }
        ui.set("#Status.Text",status);
        ui.set("#Review.Disabled",reviewing||points.size()<2);
        ui.set("#Auto.Disabled",reviewing);
        ui.set("#Undo.Disabled",points.isEmpty());
    }

    @Override public void handleDataEvent(Ref<EntityStore> ref,Store<EntityStore> store,ChoicePage.Data data) {
        if(data.action==null)return;
        var world=store.getExternalData().getWorld();
        world.execute(()->{
            if(isDismissed()||!ref.isValid()||reviewing)return;
            try {
                switch(data.action) {
                    case "North" -> centerZ-=HALF;
                    case "South" -> centerZ+=HALF;
                    case "West" -> centerX-=HALF;
                    case "East" -> centerX+=HALF;
                    case "Back" -> {returnOrClose(ref,store);return;}
                    case "Auto","Review" -> {
                        boolean auto=data.action.equals("Auto");
                        if(!auto&&points.size()<2)return;
                        Cell start=auto?standing:points.getFirst();
                        var draft=auto?null:List.copyOf(points);
                        reviewing=true;
                        status="Checking your path...";
                        var ui=new UICommandBuilder();draw(ui);sendUpdate(ui,null,false);
                        var actor=playerRef.getUuid();
                        com.hexvane.eterniamod.placement.PropWork.submit(actor,plotId,
                            ()->service.path(world,plotId,actor,style,start.x(),groundY,start.z(),width,draft))
                            .whenCompleteAsync((preview,error)->{
                                reviewing=false;
                                if(isDismissed()||!ref.isValid())return;
                                var manager=store.getComponent(ref,Player.getComponentType()).getPageManager();
                                if(manager.getCustomPage()!=this)return;
                                if(error==null){
                                    manager.openCustomPage(ref,store,new CustomizationPreviewPage(playerRef,preview,this::reopen));
                                }else{
                                    while(error instanceof java.util.concurrent.CompletionException && error.getCause()!=null)error=error.getCause();
                                    status=Objects.requireNonNullElse(error.getMessage(),"Could not prepare your path.");
                                    var update=new UICommandBuilder();draw(update);sendUpdate(update,null,false);
                                }
                            },world);
                        return;
                    }
                    case "Undo" -> {if(!points.isEmpty())points.removeLast(); updatePaint();}
                    default -> {
                        if(!data.action.startsWith("Tile"))return;
                        int index=Integer.parseInt(data.action.substring(4));
                        if(index<0||index>=shown.length)return;
                        Cell next=cell(index);
                        if(!available(next)||road(next))throw new IllegalArgumentException("Choose open ground on your plot or beside the road.");
                        if(points.isEmpty()&&!plot.containsColumn(next.x(),next.z()))throw new IllegalArgumentException("Start inside your plot by the door.");
                        if(!points.isEmpty()&&points.getLast().equals(next))return;
                        points.add(next);
                        try{updatePaint();}catch(IllegalArgumentException bad){points.removeLast();throw bad;}
                    }
                }
                centerX=Math.clamp(centerX,standing.x()-CustomizationService.PATH_SEARCH,standing.x()+CustomizationService.PATH_SEARCH);
                centerZ=Math.clamp(centerZ,standing.z()-CustomizationService.PATH_SEARCH,standing.z()+CustomizationService.PATH_SEARCH);
            }catch(IllegalArgumentException bad){status=bad.getMessage();}
            var ui=new UICommandBuilder();draw(ui);sendUpdate(ui,null,false);
        });
    }

    private void reopen(Ref<EntityStore> ref, Store<EntityStore> store) {
        var next=new PathPaintPage(playerRef,service,plot,style,width,standing,groundY,roads,land);
        next.points.addAll(points);
        next.updatePaint();
        next.centerX=centerX;
        next.centerZ=centerZ;
        next.widthMenu=widthMenu;
        store.getComponent(ref,Player.getComponentType()).getPageManager().openCustomPage(ref,store,next.withReturnFrom(widthMenu));
    }

    private void updatePaint() {
        painted=points.isEmpty()?Set.of():Set.copyOf(PathPlanner.brush(points,width).blocks());
        status=painted.size()+" paving blocks selected.";
    }
}

package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.relocation.*;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import java.util.concurrent.*;

/** Evacuates occupants before a voluntary move. Permissions and credit are checked again at mutation. */
public final class VoluntaryPlotMover implements AutoCloseable {
    private final EterniaModPlugin plugin;
    private final ScheduledExecutorService scheduler=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"eternia-plot-moves");t.setDaemon(true);return t;});
    private final Set<UUID> pending=ConcurrentHashMap.newKeySet();
    public VoluntaryPlotMover(EterniaModPlugin plugin){this.plugin=plugin;}
    /** Packs the owner's home plot. */
    public void request(World world,Owner owner,PlayerRef actor){request(world,owner,actor,false);}
    public void request(World world,Owner owner,PlayerRef actor,boolean thenPlace){
        CompletableFuture.supplyAsync(()->plugin.getServices().housing().home(owner),scheduler)
            .whenCompleteAsync((home,failure)->{
                if(failure!=null || home.isEmpty()){actor.sendMessage(Message.raw("There is no plot to move."));return;}
                request(world,home.get().propertyId(),actor,thenPlace);
            },world);
    }
    /** Packs one plot; with {@code thenPlace} the map opens right after so the player can set it down somewhere new. */
    public void request(World world,UUID propertyId,PlayerRef actor,boolean thenPlace){
        if(!pending.add(propertyId)){actor.sendMessage(Message.raw("This plot is already being packed."));return;}
        var services=plugin.getServices();
        NativeRelocationCoordinator.groundReady(propertyId).thenApplyAsync(ignored->{
            var owner=services.batch(()->{
                var slot=services.housing().slot(propertyId).orElseThrow(()->new IllegalStateException("The original plot is unavailable."));
                if (slot.state() != HousingService.State.ACTIVE || services.journal().hasHousingLockNow(slot.owner()))
                    throw new IllegalStateException("An unfinished plot change must finish before you can move.");
                if(!plugin.getFreeMoves().on()&&services.ownership().available(slot.owner(),HousingService.MOVE_CREDIT)<1)
                    throw new IllegalStateException("A move credit is required.");
                return slot.owner();
            });
            if(!canMove(owner,actor))throw new IllegalStateException("Your role cannot move this plot.");
            try{return new Preparation(owner,plugin.getRelocation().readPackBaseline(propertyId));}
            catch(java.io.IOException failure){throw new CompletionException("Your saved plot ground could not be read.",failure);}
        },scheduler).whenCompleteAsync((prepared,failure)->{
            if(failure!=null){
                pending.remove(propertyId);
                actor.sendMessage(Message.raw(failure.getCause() instanceof IllegalStateException reason
                    ?PlayerReasons.plain(reason.getMessage()):"Your plot could not be prepared for packing. Try again in a moment."));
                return;
            }
            var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(propertyId);
            if(plot==null){
                pending.remove(propertyId);
                actor.sendMessage(Message.raw("The original plot is unavailable."));
                return;
            }
            if (!plot.isHex()) {
                pending.remove(propertyId);
                actor.sendMessage(Message.raw("Ask staff to help move this older plot."));
                return;
            }
            var bounds=NativeRelocationCoordinator.bounds(plot);
            var box=new PlotRect(bounds.minX(),bounds.minZ(),bounds.maxX()-bounds.minX(),bounds.maxZ()-bounds.minZ());
            NativeClaimCoordinator.loadSections(world,box,bounds.minY(),bounds.maxY()).whenCompleteAsync((ignored,loadFailure)->{
                if(loadFailure==null)step(world,propertyId,actor,UUID.randomUUID(),0,thenPlace,prepared);
                else {
                    pending.remove(propertyId);
                    actor.sendMessage(Message.raw("Your plot could not be loaded. Try packing again in a moment."));
                }
            },world);
        },world);
    }
    private record Preparation(Owner owner,NativeSnapshotStore.Snapshot ground) {}
    private boolean canMove(Owner owner,PlayerRef actor){
        return owner.kind()==Owner.Kind.PLAYER?owner.id().equals(actor.getUuid())
            :plugin.getServices().guilds().canNow(actor.getUuid(),owner.id(),"housing.move");
    }
    private void step(World world,UUID propertyId,PlayerRef actor,UUID operation,int attempt,boolean thenPlace,Preparation prepared){
        Owner owner=prepared.owner();
        try {
            var ready=NativeRelocationCoordinator.groundReady(propertyId);
            if(!ready.isDone()){
                ready.whenCompleteAsync((ignored,failure)->{
                    if(failure==null)step(world,propertyId,actor,operation,attempt,thenPlace,prepared);
                    else {pending.remove(propertyId);actor.sendMessage(Message.raw("Your plot ground could not be saved."));}
                },world);
                return;
            }
            ready.join();
            var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(propertyId);
            if(plot==null || !owner.equals(NativePlacementTransactions.owner(plot))) throw new IllegalStateException("The original plot is unavailable.");
            boolean occupied=false;
            for(var ref:NativeSnapshotStore.entities(world,NativeRelocationCoordinator.bounds(plot),ColumnMask.of(plot.getCells()))){
                var player=ref.getStore().getComponent(ref,PlayerRef.getComponentType());
                if(player!=null){stepOff(world,plot,player);occupied=true;}
            }
            if(occupied){
                if(attempt>=15)throw new IllegalStateException("Everyone needs to step off the plot before it can be packed. Walk onto the road and try again.");
                if(attempt==0)actor.sendMessage(Message.raw("Stepping everyone onto the road beside the plot before packing."));
                scheduler.schedule(()->world.execute(()->step(world,propertyId,actor,operation,attempt+1,thenPlace,prepared)),1,TimeUnit.SECONDS);return;
            }
            CompletableFuture.supplyAsync(() -> plugin.getRelocation().packForPlayer(world,propertyId,operation,prepared.ground(),actor.getUuid()),scheduler)
                .whenCompleteAsync((packed,failure) -> {
                    pending.remove(propertyId);
                    if (failure != null) {
                        plugin.getLogger().atWarning().withCause(failure).log("Player plot pack failed for %s",propertyId);
                        var slot = plugin.getServices().housing().slotNow(propertyId);
                        boolean locked = slot.isPresent() && slot.get().state() == HousingService.State.MOVING;
                        actor.sendMessage(Message.raw(locked ? "Your plot needs staff help before it can be moved again."
                            : "Your plot could not be packed. Check that everyone is off the land and try again."));
                    } else if (thenPlace) {
                        actor.sendMessage(Message.raw("Your plot is packed. Pick the hexagons to set it down on."));
                        var ref=actor.getReference();
                        if(ref!=null&&ref.isValid()){var store=ref.getStore();store.getExternalData().getWorld().execute(()->{if(!ref.isValid())return;
                            com.hexvane.eterniamod.claimmap.ClaimMapRoutes.restore(plugin,ref,store,actor,owner.kind()==Owner.Kind.GUILD,packed);});}
                    } else actor.sendMessage(Message.raw("Your plot is packed with everything on it. Set it down again from Home in your Journal."));
                },world);
        }catch(RuntimeException failure){pending.remove(propertyId);actor.sendMessage(Message.raw(failure.getMessage()==null?"The plot could not be moved.":PlayerReasons.plain(failure.getMessage())));}
    }
    /**
     * Moves a player standing on the plot onto the nearest road beside it, in the same world. Falls back to the hub
     * only when the world has no road to stand on.
     */
    private void stepOff(World world,com.hexvane.eterniamod.hub.HubPlotRecord plot,PlayerRef player){
        var ref=player.getReference();
        var transform=ref==null?null:ref.getStore().getComponent(ref,com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
        var view=com.hexvane.eterniamod.hexplots.HexLand.view(plugin,world).orElse(null);
        if(transform==null||view==null||view.streetCells().isEmpty()){plugin.getTravel().returnHub(player);return;}
        var at=transform.getPosition();var lattice=view.lattice();
        com.hexvane.eterniamod.hexplots.HexCoord best=null;double bestDistance=Double.MAX_VALUE;
        for(var cell:view.streetCells()){double dx=lattice.centerX(cell)-at.x,dz=lattice.centerZ(cell)-at.z,d=dx*dx+dz*dz;if(d<bestDistance){bestDistance=d;best=cell;}}
        int x=(int)Math.floor(lattice.centerX(best)),z=(int)Math.floor(lattice.centerZ(best));
        int y=surface(world,x,z,(int)Math.floor(at.y));
        var point=new org.joml.Vector3d(x+.5,y,z+.5);
        plugin.getTravel().stepTo(player,world,point).thenAccept(ok->{if(!ok)plugin.getTravel().returnHub(player);});
    }
    /** The first free cell above solid ground near {@code fromY} at column (x, z). */
    private static int surface(World world,int x,int z,int fromY){
        for(int y=Math.min(fromY+24,318);y>Math.max(fromY-40,1);y--){
            var below=com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world,x,y-1,z);
            if(below!=null&&below.getMaterial().name().equals("Solid")&&com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockId(world,x,y,z)==0)return y;
        }
        return fromY;
    }
    @Override public void close(){scheduler.shutdownNow();pending.clear();}
}

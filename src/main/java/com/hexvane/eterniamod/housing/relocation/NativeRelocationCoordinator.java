package com.hexvane.eterniamod.housing.relocation;

import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.placement.PropWork;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import com.google.gson.Gson;
import com.hypixel.hytale.builtin.buildertools.world.Prefetch;
import com.hypixel.hytale.builtin.buildertools.world.PrefetchLease;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.hexplots.HexClaimRules;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.hub.*;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.bson.*;
import org.joml.Vector3i;

/** Explicit pack/restore entry points. Call on the affected world thread; errors retain custody and lock ambiguity. */
public final class NativeRelocationCoordinator {
    private static final Gson JSON=new Gson();
    private final EterniaModPlugin plugin;
    public NativeRelocationCoordinator(EterniaModPlugin plugin) {
        this.plugin = plugin;
        try { snapshots().files().discardAbandonedStages(); }
        catch (IOException failure) { plugin.getLogger().atWarning().withCause(failure).log("Could not remove abandoned plot restore files"); }
    }
    NativeSnapshotStore snapshots(){return NativePlacementTransactions.snapshots(plugin);}
    public record RecoveryInspection(UUID operation,String kind,String state,String owner,String snapshot,boolean verified,String problem) {}
    /** Read-only administrator evidence; never clears a lock simply because a process restarted. */
    public RecoveryInspection inspect(UUID operation) {
        var op=plugin.getServices().journal().find(operation).orElseThrow();
        try{snapshots().files().read(new SnapshotFiles.Saved(op.snapshotRef(),op.snapshotHash()));return new RecoveryInspection(op.id(),op.kind(),op.state().name(),op.owner().key(),op.snapshotRef(),true,"");}
        catch(Exception failure){return new RecoveryInspection(op.id(),op.kind(),op.state().name(),op.owner().key(),op.snapshotRef(),false,failure.getMessage());}
    }
    /**
     * Storage worker. Ends a pack that stopped partway: the plot stands where it was, active, with its move credit back.
     * A pack still running is left alone, and so is one whose land no longer matches. False when there was nothing to end.
     */
    public boolean endStoppedPack(World world, UUID propertyId) {
        var services = plugin.getServices();
        var property = services.housing().property(propertyId).orElseThrow();
        var slot = property.slot();
        if (slot.state() != HousingService.State.MOVING || property.location() == null
            || !world.getName().equals(property.location().worldId()) || packing.contains(propertyId)) return false;
        // No saved copy yet means the pack never reached the world.
        if (services.journal().find(slot.operationId()).orElseThrow().state() == JournalService.State.PREPARED)
            services.housing().cancelRelocationBeforeMutation(propertyId, slot.operationId());
        else recoverPackToSource(world, slot.owner(), slot.operationId());
        plugin.getLogger().atInfo().log("Plot %s in %s did not finish being packed. It stands where it was again.", propertyId, world.getName());
        return true;
    }

    /** The ground height a plot was claimed at, from the ground saved with its claim. Storage worker. */
    public int claimedGround(UUID propertyId) throws IOException {
        var saved = loadPointer(snapshots(), snapshots().files().resolve("baseline-" + propertyId + ".pointer"));
        return saved.bounds().minY() + BELOW_GROUND;
    }

    /** Explicit admin recovery of an interrupted source pack. Restores verified source custody before releasing its move credit. Storage worker. */
    public void recoverPackToSource(World world,Owner owner,UUID operation) {
        if(world.isInThread())throw new IllegalStateException("Recovering a plot needs a storage worker");
        var services=plugin.getServices();var slot=services.housing().byOperationNow(owner,operation).orElseThrow();var op=services.journal().find(operation).orElseThrow();
        if(slot.state()!=HousingService.State.MOVING||!slot.operationId().equals(operation)||!Set.of("MOVE","FORCED_RETURN").contains(op.kind()))throw new IllegalStateException("Only an interrupted source pack can use this recovery");
        try {
            var store=snapshots();var manifest=BsonDocument.parse(new String(store.files().read(new SnapshotFiles.Saved(op.snapshotRef(),op.snapshotHash())),StandardCharsets.UTF_8));
            var plot=JSON.fromJson(manifest.getDocument("plot").toJson(),HubPlotRecord.class);if(!plot.getWorldName().equals(world.getName()))throw new IllegalStateException("Recovery needs the original world");
            var original=store.load(parseReference(manifest.getString("original").getValue()));
            var instances=services.provenance().instances(slot.propertyId());Set<UUID> known=new HashSet<>();instances.forEach(i->known.add(i.id()));
            if(!Objects.equals(original.cells(),plot.getCells()))throw new IllegalStateException("Packed snapshot does not match the plot's hexagons");
            var b=original.bounds();var area=new PlotRect(b.minX(),b.minZ(),b.maxX()-b.minX(),b.maxZ()-b.minZ());
            var lease=holdPlotChunks(world,area,b);
            try {
                loadPlotSections(world,area,b);
                clearOfPlayers(world,b,original.mask());
                com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, ()->{
                    // Refuses while a player or somebody else's belongings are on the land. Safe to repeat: it always writes the saved plot.
                    store.capture(world,b,original.mask(),known,true,true);
                    removeEntities(world,b,original.mask(),known);store.apply(world,original,b.origin());store.verify(world,original,b.origin(),known,true);
                    return null;
                });
                NativePlacementTransactions.flush(world,b);
            } finally { lease.release(); }
            PropWork.world(world,()->{var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);if(manager.getPlot(plot.getPlotId())==null)manager.addPlot(plot);else manager.updatePlot(plot);return manager.saveAsync();}).join();
            Set<UUID> originallyPlaced=new HashSet<>();for(var value:manifest.getArray("instances"))originallyPlaced.add(UUID.fromString(value.asString().getValue()));for(var value:manifest.getArray("guildReturns"))originallyPlaced.add(UUID.fromString(value.asDocument().getString("instance").getValue()));
            for(var item:instances)if(originallyPlaced.contains(item.id())&&item.state().equals("PACKED"))services.provenance().acknowledgeRestored(item.id(),item.revision(),slot.propertyId());
            op=services.journal().find(operation).orElseThrow();
            if(op.state()!=JournalService.State.SNAPSHOT_READY){if(op.state()!=JournalService.State.RECOVERY_REQUIRED)op=services.journal().advance(operation,op.revision(),JournalService.State.RECOVERY_REQUIRED);services.journal().advance(operation,op.revision(),JournalService.State.SNAPSHOT_READY);}
            services.housing().cancelRelocationBeforeMutation(slot.propertyId(),operation);
        }catch(Throwable failure){NativePlacementTransactions.lock(plugin,operation);throw new IllegalStateException("Recovery retained its lock: "+failure.getMessage(),failure);}
    }
    /** Blocks below the plot's ground level that its saved snapshots cover. */
    public static final int BELOW_GROUND=12;
    /** Blocks above the plot's ground level that its saved snapshots cover. */
    public static final int ABOVE_GROUND=100;
    /**
     * The box a plot's snapshots cover: its columns, from a little below its ground to well above it. Not bedrock to
     * sky: deep stone and high air were most of every snapshot and made buying, selling and moving slow.
     */
    public static NativeSnapshotStore.Bounds bounds(HubPlotRecord plot){
        var f=plot.getFootprint();int ground=f.resolveVisualCenterY();
        int minY=Math.max(com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y,Math.min(ground-BELOW_GROUND,NativeSnapshotStore.MAX_Y-2)),maxY=Math.min(NativeSnapshotStore.MAX_Y,Math.max(ground+ABOVE_GROUND,minY+2));
        if(plot.getCells()!=null)return NativeSnapshotStore.Bounds.forCells(plot.getCells(),minY,maxY);
        return new NativeSnapshotStore.Bounds(f.getMinX(),minY,f.getMinZ(),f.getMaxX()+1,maxY,f.getMaxZ()+1);
    }
    /** Before claim activation, while construction is still locked. Existing unproven plots are never auto-baselined. */
    public static void captureBaseline(EterniaModPlugin plugin,World world,HubPlotRecord plot) {
        var ground=readBaseline(plugin,world,plot);
        if(ground!=null)saveBaseline(plugin,ground);
    }
    /** A plot's ground as read from the world, not saved yet. */
    public record CapturedGround(UUID plotId,NativeSnapshotStore.Bounds bounds,PlotCells cells,NativeSnapshotStore.GroundCapture encode){}


    /**
     * World thread, quick: reads a new plot's ground, or null when it was saved already. Saving it is the slow part and
     * belongs off the world thread ({@link #saveBaseline}); claiming used to freeze the world for seconds doing both.
     */
    public static CapturedGround readBaseline(EterniaModPlugin plugin,World world,HubPlotRecord plot) {
        var store=NativePlacementTransactions.snapshots(plugin);var b=bounds(plot);
        Path pointer;
        try{pointer=store.files().resolve("baseline-"+plot.getPlotId()+".pointer");}catch(IOException e){throw new UncheckedIOException(e);}
        if(Files.exists(pointer))return null;
        if(plot.hasBuilding()||!plot.getProps().isEmpty())throw new IllegalStateException("Cannot invent original terrain for an existing house");
        var cells=plot.getCells();
        return new CapturedGround(plot.getPlotId(),b,cells,store.readGround(world,b,ColumnMask.of(cells)));
    }
    /** Recheck the exact detached terrain on the world thread before publishing a new rectangle claim. */
    public static boolean sameBaseline(EterniaModPlugin plugin,World world,CapturedGround prior) {
        var store=NativePlacementTransactions.snapshots(plugin);
        return store.readGround(world,prior.bounds(),ColumnMask.of(prior.cells())).sameGround(prior.encode());
    }
    /** Any thread: saves ground read by {@link #readBaseline} as the plot's saved ground. */
    public static void saveBaseline(EterniaModPlugin plugin,CapturedGround ground) {
        try {
            var store=NativePlacementTransactions.snapshots(plugin);
            Path pointer=store.files().resolve("baseline-"+ground.plotId()+".pointer");
            var baseline=store.save(ground.plotId()+"-baseline.json",ground.bounds(),ground.cells(),ground.encode().get());
            writePointer(pointer,baseline.file());
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    /**
     * After a hex plot grows: adds the new hexagons' ground to the plot's baseline so packing can later restore it.
     * Call on the world thread with {@code plot} already carrying the grown cells, before players can build on the new
     * hexagon (the plots engine calls it in the expansion tail and again when it reapplies a pending expansion).
     * Idempotent: a baseline that already has these cells is left alone. Old baseline files are kept, never deleted;
     * the pointer is replaced atomically, so an interruption leaves either the old or the grown baseline.
     */
    /** One queue for saved ground changes, so two changes to one plot's saved ground never race. */
    private static final WorkerPools.Key<ExecutorService> GROUND_SAVES =
        new WorkerPools.Key<>("NativeRelocationCoordinator", WorkerPools.Phase.STORAGE, () -> java.util.concurrent.Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"eternia-ground-saves");t.setDaemon(true);return t;}));

    private static final PlotGroundSaves pendingGround = new PlotGroundSaves();

    /**
     * World thread, quick: reads the new hexagon {@code cell}'s ground now (before anyone can build on it), then loads,
     * merges and saves the plot's saved ground off the world thread. Older plots saved with a different height band
     * have the hexagon read again in that band. The plot's saved ground is only replaced once the new one is written.
     */
    public static java.util.concurrent.CompletableFuture<Void> extendBaselineLater(EterniaModPlugin plugin,World world,HubPlotRecord plot,com.hexvane.eterniamod.hexplots.HexCoord cell) {
        var cells=plot.getCells();if(cells==null||!cells.contains(cell))throw new IllegalStateException("Only hexagon plots grow");
        var store=NativePlacementTransactions.snapshots(plugin);
        var added=com.hexvane.eterniamod.hexplots.PlotCells.of(cells.lattice(),java.util.List.of(cell));
        var box=added.bounds();var band=bounds(plot);
        var readNow=new NativeSnapshotStore.Bounds(box.x(),band.minY(),box.z(),box.endX(),band.maxY(),box.endZ());
        var captured=store.readGround(world,readNow,ColumnMask.of(added));
        var plotNow=plot;
        return pendingGround.submit(plotNow.getPlotId(),GROUND_SAVES.get(),()->{
            try {
                Path pointer=store.files().resolve("baseline-"+plotNow.getPlotId()+".pointer");
                if(!Files.exists(pointer))return;
                var old=loadPointer(store,pointer);
                if(old.cells()!=null&&old.cells().contains(cell))return;
                if(old.cells()==null||!old.cells().lattice().equals(cells.lattice()))throw new IllegalStateException("Plot baseline is not on the plot's hexagon grid");
                var addedBounds=new NativeSnapshotStore.Bounds(box.x(),old.bounds().minY(),box.z(),box.endX(),old.bounds().maxY(),box.endZ());
                if(old.bounds().minY()!=readNow.minY()||old.bounds().maxY()!=readNow.maxY()){
                    // An older plot saved a different height band. Never wait on the world from here (the world may be
                    // waiting on this queue): leave the saved ground as it is; packing refits it.
                    plugin.getLogger().atInfo().log("Plot %s keeps its older saved ground; packing will refit the new hexagon",plotNow.getPlotId());
                    return;
                }
                var grownCells=old.cells().with(cell);
                var grown=NativeSnapshotStore.Bounds.forCells(grownCells,old.bounds().minY(),old.bounds().maxY());
                var merged=HexRelocation.mergeBaseline(old.document(),old.bounds(),captured.get(),addedBounds,grown);
                var baseline=store.save(plotNow.getPlotId()+"-baseline-"+grownCells.size()+"-"+UUID.randomUUID()+".json",grown,grownCells,merged);
                writePointer(pointer,baseline.file());
            } catch(IOException e){throw new UncheckedIOException(e);}
        });
    }

    /** The latest queued ground save for this property, or a completed future if there is none. */
    public static CompletableFuture<Void> groundReady(UUID propertyId) {
        return pendingGround.ready(propertyId).orTimeout(30, java.util.concurrent.TimeUnit.SECONDS);
    }

    public static void extendBaseline(EterniaModPlugin plugin,World world,HubPlotRecord plot) {
        groundReady(plot.getPlotId()).join();
        var cells=plot.getCells();if(cells==null)throw new IllegalStateException("Only hexagon plots grow");
        try {
            var store=NativePlacementTransactions.snapshots(plugin);Path pointer=store.files().resolve("baseline-"+plot.getPlotId()+".pointer");
            var old=loadPointer(store,pointer);
            if(cells.equals(old.cells()))return;
            if(old.cells()==null||!old.cells().lattice().equals(cells.lattice())||!cells.asSet().containsAll(old.cells().asSet()))throw new IllegalStateException("Plot baseline is not a smaller set of the same hexagons");
            var added=cells.cells().stream().filter(c->!old.cells().contains(c)).toList();
            var addedCells=com.hexvane.eterniamod.hexplots.PlotCells.of(cells.lattice(),added);
            var addedBounds=NativeSnapshotStore.Bounds.forCells(addedCells,old.bounds().minY(),old.bounds().maxY());
            // The grown ground keeps the height band it was saved with (older plots were saved bedrock to sky).
            var grown=NativeSnapshotStore.Bounds.forCells(cells,old.bounds().minY(),old.bounds().maxY());
            var capture=store.capture(world,addedBounds,ColumnMask.of(addedCells),Set.of(),true,false);
            var merged=HexRelocation.mergeBaseline(old.document(),old.bounds(),capture,addedBounds,grown);
            var baseline=store.save(plot.getPlotId()+"-baseline-"+cells.size()+"-"+UUID.randomUUID()+".json",grown,cells,merged);
            writePointer(pointer,baseline.file());
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    /**
     * Before a hex plot gives up {@code cell}: puts that hexagon's ground back the way the plot's saved ground has it
     * (anything built there is removed), then saves the plot's ground without that hexagon. Columns a road protects
     * now are left alone. Returns false when no saved ground covers the hexagon; its ground is then left as it is.
     * World thread; the hexagon's chunks must be loaded.
     */
    public static boolean releaseCell(EterniaModPlugin plugin,World world,HubPlotRecord plot,HexCoord cell) {
        return releaseCell(plugin,world,plot,cell,Runnable::run);
    }
    public static boolean releaseCell(EterniaModPlugin plugin,World world,HubPlotRecord plot,HexCoord cell,java.util.function.Consumer<Runnable> verify) {
        return releaseCell(plugin,world,plot,cell,verify,null);
    }

    public record SaleBaseline(NativeSnapshotStore.Snapshot original,PlotCells remaining,byte[] encodedRemaining) {}

    /** Prepares the remaining plot's file without changing the live pointer or writing speculative files. */
    public static SaleBaseline readSaleBaseline(EterniaModPlugin plugin,UUID plot,PlotCells cells,HexCoord cell) throws IOException {
        groundReady(plot).join();
        var store=NativePlacementTransactions.snapshots(plugin);
        Path pointer=store.files().resolve("baseline-"+plot+".pointer");
        if(!Files.exists(pointer)||cells==null||!cells.contains(cell))return null;
        var original=loadPointer(store,pointer);
        var remaining=cells.size()==1?null:cells.without(cell);
        return new SaleBaseline(original,remaining,remaining==null?null:encodeRemainingGround(original,remaining));
    }

    private static byte[] encodeRemainingGround(NativeSnapshotStore.Snapshot original,PlotCells remaining) {
        var old=original.bounds();
        var box=remaining.bounds();
        var bounds=NativeSnapshotStore.Bounds.forCells(remaining,old.minY(),old.maxY());
        var doc=new BsonDocument();
        doc.putAll(original.document());
        doc.remove("entities");
        for(String type:List.of("blocks","fluids")){
            var entries=new BsonArray();
            for(var value:original.document().getArray(type,new BsonArray())){
                var entry=value.asDocument();
                int x=old.minX()+entry.getInt32("x").getValue(),z=old.minZ()+entry.getInt32("z").getValue();
                if(!remaining.containsColumn(x,z))continue;
                var moved=entry.clone();
                moved.put("x",new BsonInt32(x-box.x()));
                moved.put("z",new BsonInt32(z-box.z()));
                entries.add(moved);
            }
            doc.put(type,entries);
        }
        return NativeSnapshotStore.encodeSnapshot(bounds,remaining,doc).bytes();
    }

    public static boolean releaseCell(EterniaModPlugin plugin,World world,HubPlotRecord plot,HexCoord cell,
            java.util.function.Consumer<Runnable> verify,SaleBaseline prepared) {
        groundReady(plot.getPlotId()).join();
        var cells=plot.getCells();if(cells==null||!cells.contains(cell))throw new IllegalStateException("This hexagon is not part of the plot");
        try {
            var store=NativePlacementTransactions.snapshots(plugin);Path pointer=store.files().resolve("baseline-"+plot.getPlotId()+".pointer");
            if(!Files.exists(pointer)){plugin.getLogger().atInfo().log("Plot %s sells %s with no saved ground; ground left as it is",plot.getPlotId(),cell);return false;}
            var current=parseReference(Files.readString(pointer));
            boolean sameFile=prepared!=null&&current.equals(prepared.original().file());
            var old=sameFile?prepared.original():store.load(current);
            var ob=old.bounds();var lattice=cells.lattice();
            var rest=cells.size()==1?null:cells.without(cell);
            BsonDocument back=new BsonDocument();back.putAll(old.document());back.remove("entities");
            for(String type:List.of("blocks","fluids")){
                var toBack=new BsonArray();
                for(var value:old.document().getArray(type,new BsonArray())){
                    var d=value.asDocument();int x=ob.minX()+d.getInt32("x").getValue(),z=ob.minZ()+d.getInt32("z").getValue();
                    var at=lattice.cellAt(x,z);
                    if(at.equals(cell)){if(!plugin.getInfrastructure().protectedColumn(world.getName(),x,z))toBack.add(d);}
                }
                back.put(type,toBack);
            }
            boolean restored=!back.getArray("blocks").isEmpty();
            if(restored){
                var only=PlotCells.of(lattice,List.of(cell));
                // The original file already holds these exact blocks. Apply its masked subset in memory.
                HexRelocation.requireInside(back,ColumnMask.of(only),ob.minX(),ob.minZ());
                var ground=new NativeSnapshotStore.Snapshot(null,ob,back,only);
                store.apply(world,ground,ob.origin());
                try {
                    verify.accept(store.readForVerification(world,ground,ob.origin(),Set.of(),false));
                } catch(RuntimeException failure) {
                    plugin.getLogger().atWarning().withCause(failure).log("Could not verify restored ground for %s",cell);
                }
                var box=only.bounds();NativePlacementTransactions.flush(world,new NativeSnapshotStore.Bounds(box.x(),ob.minY(),box.z(),box.endX(),ob.maxY(),box.endZ()));
            }else plugin.getLogger().atInfo().log("Plot %s sells %s but its saved ground does not cover it; ground left as it is",plot.getPlotId(),cell);
            if(rest==null)return restored; // Retain the original baseline until the sale commits, including on retries.
            byte[] bytes=sameFile&&rest.equals(prepared.remaining())?prepared.encodedRemaining():encodeRemainingGround(old,rest);
            var shrunk=store.files().write(plot.getPlotId()+"-baseline-"+rest.size()+"-"+UUID.randomUUID()+".json",bytes);
            writePointer(pointer,shrunk);
            return restored;
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    /** Load the original ground on the maintenance worker. Keep the pointer available for a retry. */
    public static NativeSnapshotStore.Snapshot resetBaseline(EterniaModPlugin plugin, UUID plot) throws IOException {
        groundReady(plot).join();
        var store = NativePlacementTransactions.snapshots(plugin);
        return loadPointer(store, store.files().resolve("baseline-" + plot + ".pointer"));
    }

    /** World thread. Database ownership and the original ground are supplied by the maintenance worker. */
    public static void resetPersonalGround(EterniaModPlugin plugin, World world, UUID property, Owner owner,
            Set<UUID> instances, NativeSnapshotStore.Snapshot baseline, boolean previouslyPrepared) {
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var plot = manager.getPlot(property);
        if (plot == null && previouslyPrepared) { manager.saveIfDirty(); return; }
        if (plot == null || !owner.equals(HousingAccess.owner(plot)) || !Objects.equals(plot.getCells(), baseline.cells())
                || !bounds(plot).equals(baseline.bounds()))
            throw new IllegalStateException("The personal plot no longer matches its saved ground.");
        if (plot.getProps().stream().anyMatch(prop -> !instances.contains(prop.getInstanceId())))
            throw new IllegalStateException("A decoration on this plot needs ownership review.");
        var contents = baseline.document().clone();
        contents.remove("entities");
        for (String type : List.of("blocks", "fluids")) {
            var kept = new BsonArray();
            for (var cell : contents.getArray(type, new BsonArray())) {
                var d = cell.asDocument();
                if (!plugin.getInfrastructure().protectedColumn(world.getName(), baseline.bounds().minX() + d.getInt32("x").getValue(),
                        baseline.bounds().minZ() + d.getInt32("z").getValue())) kept.add(cell);
            }
            contents.put(type, kept);
        }
        var ground = new NativeSnapshotStore.Snapshot(baseline.file(), baseline.bounds(), contents, baseline.cells());
        removeEntities(world, ground.bounds(), ground.mask(), instances);
        NativePlacementTransactions.snapshots(plugin).apply(world, ground, ground.bounds().origin());
        try { NativePlacementTransactions.flush(world, ground.bounds()); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
        manager.removePlot(property);
        manager.saveIfDirty();
    }

    /**
     * Test world wipe: puts the whole plot's ground back the way it was saved when it was claimed (after levelling) (anything built on
     * it is removed) and forgets the saved ground. Columns a road protects now are left alone. Returns false when the
     * plot has no saved ground. World thread; the plot's chunks must be loaded.
     */
    public static boolean restoreGround(EterniaModPlugin plugin,World world,HubPlotRecord plot) {
        groundReady(plot.getPlotId()).join();
        try {
            var store=NativePlacementTransactions.snapshots(plugin);Path pointer=store.files().resolve("baseline-"+plot.getPlotId()+".pointer");
            if(!Files.exists(pointer))return false;
            var old=loadPointer(store,pointer);var ob=old.bounds();
            BsonDocument back=old.document().clone();back.remove("entities");
            for(String type:List.of("blocks","fluids")){
                var kept=new BsonArray();
                for(var value:old.document().getArray(type,new BsonArray())){
                    var d=value.asDocument();int x=ob.minX()+d.getInt32("x").getValue(),z=ob.minZ()+d.getInt32("z").getValue();
                    if(!plugin.getInfrastructure().protectedColumn(world.getName(),x,z))kept.add(d);
                }
                back.put(type,kept);
            }
            if(!back.getArray("blocks").isEmpty()){
                var ground=store.save(plot.getPlotId()+"-wiped-"+UUID.randomUUID()+".json",ob,old.cells(),back);
                store.apply(world,ground,ob.origin());
                NativePlacementTransactions.flush(world,ob);
            }
            Files.deleteIfExists(pointer);
            return true;
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    /** Packs the plot {@code propertyId} away (its owner's move credit pays unless {@code forced}). */
    public UUID pack(World world,UUID propertyId,UUID operation,boolean forced) {
        return pack(world,propertyId,operation,forced,null);
    }
    /** Read and verify the saved terrain on a storage worker before packing. */
    public NativeSnapshotStore.Snapshot readPackBaseline(UUID propertyId) throws IOException {
        var store=snapshots();
        var pointer=store.files().resolve("baseline-"+propertyId+".pointer");
        return Files.exists(pointer)?loadPointer(store,pointer):null;
    }
    public UUID pack(World world,UUID propertyId,UUID operation,boolean forced,NativeSnapshotStore.Snapshot preparedGround) {
        long started=System.nanoTime();
        try{return packTimed(world,propertyId,operation,forced,preparedGround,null,null);}
        finally{long ms=(System.nanoTime()-started)/1_000_000;com.hexvane.eterniamod.EterniaModPlugin.get().getLogger().atInfo().log("Housing %s took %d ms","pack",ms);com.hexvane.eterniamod.perf.PerfLog.task("Housing pack",ms);}
    }
    /** Run on the plot move worker after evacuation. Recheck ownership when reserving the move credit. */
    public UUID packForPlayer(World world, UUID propertyId, UUID operation, NativeSnapshotStore.Snapshot ground, UUID actor) {
        return packOnWorker(world, propertyId, operation, ground, Objects.requireNonNull(actor));
    }
    public UUID packForAdmin(World world, UUID propertyId) {
        return packOnWorker(world, propertyId, UUID.randomUUID(), null, null);
    }
    private UUID packOnWorker(World world, UUID propertyId, UUID operation, NativeSnapshotStore.Snapshot ground, UUID actor) {
        if (world.isInThread()) throw new IllegalStateException("Plot packing needs a storage worker");
        for (int attempt = 1; ; attempt++) {
            try { return packTimed(world, propertyId, operation, actor == null, ground, actor, null); }
            catch (PackSourceChanged changed) {
                if (attempt >= 3) throw changed;
                // The previous reservation was refunded. Its journal keeps its immutable snapshot.
                operation = UUID.randomUUID();
            }
        }
    }
    private static final class PackSourceChanged extends IllegalStateException {
        PackSourceChanged() { super("Something on your land changed while packing. Try again."); }
    }
    public void packAutomatically(World world, UUID propertyId, UUID operation, Runnable checkEligibility) {
        if (world.isInThread()) throw new IllegalStateException("Automatic packing needs a storage worker");
        packTimed(world, propertyId, operation, true, null, null, Objects.requireNonNull(checkEligibility));
    }

    static boolean evacuate(EterniaModPlugin plugin, World world, UUID propertyId) {
        return PropWork.world(world, () -> {
            var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(propertyId);
            if (plot == null) throw new IllegalStateException("The original plot could not be found");
            var players = occupants(world, plot);
            players.forEach(plugin.getTravel()::returnHub);
            return !players.isEmpty();
        });
    }

    private static List<com.hypixel.hytale.server.core.universe.PlayerRef> occupants(World world, HubPlotRecord plot) {
        return world.getPlayerRefs().stream().filter(player -> {
            var position = player.getTransform().getPosition();
            return plot.containsColumn((int)Math.floor(position.x()), (int)Math.floor(position.z()));
        }).toList();
    }

    static boolean waitForEvacuation(boolean occupied, int attempt) {
        if (occupied && attempt >= 30) throw new IllegalStateException("Automatic packing is waiting for the plot to be empty");
        return occupied;
    }

    /** Plots being packed by this server right now. A pack that is not listed here has stopped. */
    private final Set<UUID> packing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private UUID packTimed(World world,UUID propertyId,UUID operation,boolean forced,NativeSnapshotStore.Snapshot preparedGround,UUID actor,Runnable checkEligibility) {
        boolean mine = packing.add(propertyId);
        try { return packPlot(world,propertyId,operation,forced,preparedGround,actor,checkEligibility); }
        finally { if (mine) packing.remove(propertyId); }
    }
    private UUID packPlot(World world,UUID propertyId,UUID operation,boolean forced,NativeSnapshotStore.Snapshot preparedGround,UUID actor,Runnable checkEligibility) {
        groundReady(propertyId).join();
        var services=plugin.getServices();var slot=services.housing().slot(propertyId).orElseThrow();Owner owner=slot.owner();
        if(slot.state()==HousingService.State.PACKED&&slot.operationId().equals(operation))return operation;
        var manager=PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin));
        var store=snapshots();boolean began=false;
        boolean worldThreadCaller = world.isInThread();
        var lease = worldThreadCaller ? null : new PrefetchLease(world.getChunkStore());
        var mutated = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            var plot = PropWork.world(world, () -> {
                var live = manager.getPlot(propertyId);
                if (live == null || !live.getWorldName().equals(world.getName()) || !NativePlacementTransactions.owner(live).equals(owner))
                    throw new IllegalStateException("Native property projection not found");
                return live.snapshot();
            });
            NativePlacementTransactions.requireActive(plugin,plot);
            if (checkEligibility != null) checkEligibility.run();
            if (actor != null) requireMover(actor, owner);
            com.hexvane.eterniamod.guildroads.GuildRoads.beforePack(world,plot);
            var custom=com.hexvane.eterniamod.customization.CustomizationBootstrap.service();
            if(custom!=null)custom.beforePack(world,plot);
            var baselinePointer=store.files().resolve("baseline-"+plot.getPlotId()+".pointer");
            var currentGround=Files.exists(baselinePointer)?parseReference(Files.readString(baselinePointer)):null;
            var savedGround=currentGround==null?null:preparedGround!=null&&currentGround.equals(preparedGround.file())
                ?preparedGround:store.load(currentGround);
            var b=bounds(plot);var cells=plot.getCells();var mask=ColumnMask.of(cells);
            var instances=services.provenance().instances(plot.getPlotId()).stream().filter(i->i.state().equals("PLACED")).toList();
            Set<UUID> known=new HashSet<>();instances.forEach(i->known.add(i.id()));
            if(plot.hasBuilding()&&instances.stream().noneMatch(i->"HOUSE".equals(i.nativeData().get("kind")))||plot.getProps().stream().anyMatch(p->!known.contains(p.getInstanceId())))throw new IllegalStateException("Legacy object lacks proven ownership; migration required");
            var area = new PlotRect(b.minX(),b.minZ(),b.maxX()-b.minX(),b.maxZ()-b.minZ());
            if (lease != null) {
                holdLand(world, area, b, lease);
            }
            var read = worldThreadCaller ? store.readPackedProperty(world,b,mask,known)
                : com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> store.readPackedProperty(world,b,mask,known));
            // An automatic retry keeps its job ID, but may capture different terrain.
            UUID attemptId = checkEligibility == null ? operation : UUID.randomUUID();
            var current=store.save(attemptId+"-property.json",b,cells,read.get());
            for(var item:instances){var placed=store.load(new SnapshotFiles.Saved(item.nativeData().get("after"),item.nativeData().get("afterHash")));try{NativeDecorativeEntities.requireIdentity(placed.document(),current.document(),item.id());}catch(IllegalStateException moved){plugin.getLogger().atWarning().log("Plot pack: %s for %s; packing it as it is",moved.getMessage(),item.id());}}
            var baseline=fitBaseline(plot,savedGround,b,cells,current,instances,attemptId);
            BsonDocument personal=current.document();BsonArray returned=new BsonArray();
            for(var item:instances)if(!item.owner().equals(owner)) {
                if(item.owner().kind()!=Owner.Kind.GUILD)throw new IllegalStateException("Property contains foreign player-owned content");
                var before=store.load(new SnapshotFiles.Saved(item.nativeData().get("before"),item.nativeData().get("beforeHash")));
                var placedAfter=store.load(new SnapshotFiles.Saved(item.nativeData().get("after"),item.nativeData().get("afterHash")));
                var changed=difference(placedAfter.document(),before.document());
                var actual=boundsIn(current,before.bounds());try{requireSameBlocks(actual,placedAfter.document(),changed,before.bounds());}catch(ObjectEdited edited){plugin.getLogger().atWarning().log("Plot pack: guild object %s changed %s; packing it as it is",item.id(),edited.detail());}
                var sub=onlyCapturedCells(actual,changed);
                NativeDecorativeEntities.filterInstances(sub,item.id(),true);try{NativeDecorativeEntities.requireIdentity(placedAfter.document(),sub,item.id());}catch(IllegalStateException moved){plugin.getLogger().atWarning().log("Plot pack: %s for %s; packing it as it is",moved.getMessage(),item.id());}
                requireEmptyGuildContainers(sub);
                var guildSnapshot=store.save(attemptId+"-guild-"+item.id()+".json",before.bounds(),cells,sub);
                // Overlapping provenance cannot tell whose later additions should be removed.
                for(var other:instances)if(!other.id().equals(item.id())&&Long.parseLong(other.nativeData().getOrDefault("placedAt","9223372036854775807"))>=Long.parseLong(item.nativeData().getOrDefault("placedAt","0"))) {
                    var otherBefore=store.load(new SnapshotFiles.Saved(other.nativeData().get("before"),other.nativeData().get("beforeHash")));
                    if(overlaps(before.bounds(),otherBefore.bounds()))throw new IllegalStateException("Overlapping player/guild objects require ownership review");
                }
                var guildBefore=store.save(attemptId+"-guild-"+item.id()+"-before.json",before.bounds(),cells,onlyCapturedCells(before.document(),changed));
                if(personal==current.document())personal=personal.clone();
                replaceRegion(personal,b,guildBefore);
                NativeDecorativeEntities.filterInstances(personal,item.id(),false);
                returned.add(new BsonDocument("instance",new BsonString(item.id().toString())).append("snapshot",new BsonString(reference(guildSnapshot.file()))));
            }
            var delta=store.save(attemptId+"-personal.json",b,cells,difference(personal,baseline.document()));
            var manifest=new BsonDocument("format",new BsonString("eternia-property-pack-1"))
                .append("plot",BsonDocument.parse(JSON.toJson(plot)))
                .append("original",new BsonString(reference(current.file())))
                .append("baseline",new BsonString(reference(baseline.file())))
                .append("personal",new BsonString(reference(delta.file())))
                .append("instances",new BsonArray(instances.stream().filter(i->i.owner().equals(owner)).map(i->(BsonValue)new BsonString(i.id().toString())).toList()))
                .append("guildReturns",returned);
            var roles = cells == null ? null : com.hexvane.eterniamod.production.HexRoles.of(plugin,plot);
            if (roles != null) manifest.put("roles", new BsonString(roles.text()));
            var file=store.files().write(attemptId+"-pack.json",manifest.toJson().getBytes(StandardCharsets.UTF_8));
            var writes = NativeSnapshotStore.restoreBlocks(baseline.document(), difference(current.document(), baseline.document()));
            if (!worldThreadCaller) {
                loadPlotSections(world, area, b);
                groundReady(propertyId).join();
                var latest = Files.exists(baselinePointer) ? parseReference(Files.readString(baselinePointer)) : null;
                if (!Objects.equals(currentGround, latest)) throw new IllegalStateException("Your plot ground changed while packing. Try again.");
            }
            services.batch(() -> {
                if (checkEligibility != null) checkEligibility.run();
                if (actor != null) requireMover(actor, owner);
                NativePlacementTransactions.requireActive(plugin,plot);
                if (!slot.equals(services.housing().slot(propertyId).orElse(null))
                    || !Set.copyOf(instances).equals(services.provenance().instances(propertyId).stream()
                        .filter(i -> i.state().equals("PLACED")).collect(java.util.stream.Collectors.toSet())))
                    throw new IllegalStateException("Your plot changed while packing. Try again.");
                services.housing().beginRelocation(propertyId, operation, forced, plugin.getFreeMoves().on());
                var journal = services.journal().find(operation).orElseThrow();
                services.journal().attachVerifiedSnapshot(operation,journal.revision(),file.reference(),file.sha256());
                return null;
            });
            began=true;
            java.util.function.Supplier<Runnable> clearPlot = () -> {
                var live = manager.getPlot(propertyId);
                if (live == null || !JSON.toJson(live).equals(JSON.toJson(plot))) throw new IllegalStateException("Your plot changed while packing. Try again.");
                if (!worldThreadCaller) {
                    var now = store.readPackedProperty(world,b,mask,known);
                    if (!now.sameProperty(read)) {
                        plugin.getLogger().atInfo().log("Plot %s changed while packing: %s", propertyId, now.changes(read));
                        throw new PackSourceChanged();
                    }
                }
                if (checkEligibility != null && !occupants(world, live).isEmpty())
                    throw new IllegalStateException("Someone is still on the plot");
                mutated.set(true);
                try {
                    removeEntities(world,b,mask,known);
                    store.apply(world,baseline,b.origin(),writes);
                    return store.verifyMove(world,baseline,b.origin(),Set.of());
                } catch (NativeSnapshotStore.StorageBusy busyAfterMutation) {
                    throw new IllegalStateException("Storage changed while clearing the plot", busyAfterMutation);
                }
            };
            Runnable compare = worldThreadCaller ? clearPlot.get()
                : com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, clearPlot);
            compare.run();
            NativePlacementTransactions.flush(world,b);
            var guildSnapshots = new HashMap<UUID,String>();
            for (var value : returned) {
                var entry = value.asDocument();
                guildSnapshots.put(UUID.fromString(entry.getString("instance").getValue()), entry.getString("snapshot").getValue());
            }
            services.provenance().acknowledgePackedPlot(instances, reference(delta.file()), guildSnapshots);
            PropWork.world(world, () -> { manager.removePlot(propertyId); return manager.saveAsync(); }).join();
            var op=services.journal().find(operation).orElseThrow();services.journal().advance(operation,op.revision(),JournalService.State.WORLD_APPLIED);services.housing().acknowledgePacked(slot.propertyId(),operation);
            return operation;
        }catch(Throwable failure){
            if(began){if(mutated.get())NativePlacementTransactions.lock(plugin,operation);else services.housing().cancelRelocationBeforeMutation(slot.propertyId(),operation);}
            if (!mutated.get()) {
                var reason = failure;
                while (reason instanceof java.util.concurrent.CompletionException && reason.getCause()!=null) reason=reason.getCause();
                if (reason instanceof PackSourceChanged changed) throw changed;
            }
            throw new IllegalStateException(mutated.get()?"Move locked for recovery; original and packed snapshots retained":"Plot was not changed: "+failure.getMessage(),failure);
        } finally {
            if (lease != null) lease.release();
        }
    }
    private void requireMover(UUID actor, Owner owner) {
        boolean allowed = owner.kind() == Owner.Kind.PLAYER ? owner.id().equals(actor)
            : plugin.getServices().guilds().can(actor,owner.id(),"housing.move");
        if (!allowed) throw new IllegalStateException("You cannot move this plot right now.");
    }
    /**
     * Packing must always work. The saved original ground can stop matching the plot: the plot grew before its new
     * hexagon's ground was saved, the ground was saved for an older shape or is missing, or a road now protects a few
     * of its columns. Then it is rebuilt to fit the plot as it is: today's ground, with each placed object's own
     * original ground put back under it, and the saved ground wherever it is still known. Protected columns are never
     * part of it, so they are never written.
     */
    private NativeSnapshotStore.Snapshot fitBaseline(HubPlotRecord plot,NativeSnapshotStore.Snapshot saved,NativeSnapshotStore.Bounds b,PlotCells cells,NativeSnapshotStore.Snapshot current,List<ProvenanceService.Instance> instances,UUID operation)throws IOException{
        var store=snapshots();
        var keys=index(current.document().getArray("blocks")).keySet();
        if(saved!=null&&saved.bounds().equals(b)&&Objects.equals(saved.cells(),cells)&&index(saved.document().getArray("blocks")).keySet().equals(keys))return saved;
        var fitted=current.document().clone();fitted.remove("entities");
        for(var item:instances){
            var before=store.load(new SnapshotFiles.Saved(item.nativeData().get("before"),item.nativeData().get("beforeHash")));
            var after=store.load(new SnapshotFiles.Saved(item.nativeData().get("after"),item.nativeData().get("afterHash")));
            var under=onlyCapturedCells(before.document(),difference(after.document(),before.document()));under.remove("entities");
            overlay(fitted,shiftInto(under,before.bounds(),b,keys));
        }
        if(saved!=null){var known=saved.document().clone();known.remove("entities");overlay(fitted,shiftInto(known,saved.bounds(),b,keys));}
        fitted.remove("entities");
        plugin.getLogger().atInfo().log("Plot %s: saved ground refitted for packing (%s)",plot.getPlotId(),saved==null?"none saved":!saved.bounds().equals(b)||!Objects.equals(saved.cells(),cells)?"plot shape changed":"protected columns changed");
        return store.save(operation+"-baseline-fitted.json",b,cells,fitted);
    }
    /** Cells of {@code source} (relative to {@code from}) moved to be relative to {@code to}, keeping only {@code keys} (all when null). */
    private static BsonDocument shiftInto(BsonDocument source,NativeSnapshotStore.Bounds from,NativeSnapshotStore.Bounds to,Set<String> keys){
        var result=source.clone();
        for(String type:List.of("blocks","fluids")){
            var kept=new BsonArray();
            for(var value:source.getArray(type,new BsonArray())){
                var d=value.asDocument().clone();
                d.put("x",new BsonInt32(d.getInt32("x").getValue()+from.minX()-to.minX()));d.put("y",new BsonInt32(d.getInt32("y").getValue()+from.minY()-to.minY()));d.put("z",new BsonInt32(d.getInt32("z").getValue()+from.minZ()-to.minZ()));
                if(keys==null||keys.contains(key(d)))kept.add(d);
            }
            result.put(type,kept);
        }
        return result;
    }
    /** Restore centers retained or larger dimensions and translates the complete change set to the selected ground elevation. */
    public void restore(World world,UUID actor,Owner owner,UUID operation,PlotRect destination,int groundY,HousingRules.Scope scope,boolean paid) {
        restore(world,actor,owner,operation,destination,groundY,scope,paid,()->{});
    }

    /** Player submissions run on the claim worker. Only live world reads and writes enter the world queue. */
    public void restore(World world,UUID actor,Owner owner,UUID operation,PlotRect destination,int groundY,HousingRules.Scope scope,boolean paid,Runnable validateSelection) {
        var services=plugin.getServices();var slot=services.housing().byOperationNow(owner,operation).orElseThrow();
        if(slot.state()!=HousingService.State.PACKED||!slot.operationId().equals(operation))throw new IllegalStateException("No matching packed plot");
        if(owner.kind()==Owner.Kind.PLAYER&&!owner.id().equals(actor)||owner.kind()==Owner.Kind.GUILD&&!services.guilds().canNow(actor,owner.id(),"housing.claim"))throw new IllegalStateException("Owner permission required");
        var store=snapshots();boolean started=false,mine=false;PrefetchLease lease=null;
        try {
            var op=services.journal().find(operation).orElseThrow();
            var manifest=BsonDocument.parse(new String(store.files().read(new SnapshotFiles.Saved(op.snapshotRef(),op.snapshotHash())),StandardCharsets.UTF_8));
            var oldPlot=JSON.fromJson(manifest.getDocument("plot").toJson(),HubPlotRecord.class);
            if(oldPlot.isHex())throw new IllegalStateException("A packed hexagon plot is set down on hexagons");
            if(plugin.getInfrastructure().world(world.getName()).map(HousingInfrastructure.WorldPlan::hexPlots).orElse(false))throw new IllegalStateException("This world uses hexagon plots; set this plot down in a world with rectangle plots");
            var original=store.load(parseReference(manifest.getString("original").getValue()));
            var personal=store.load(parseReference(manifest.getString("personal").getValue()));
            int dy=Math.subtractExact(groundY,oldPlot.getFootprint().resolveVisualCenterY());
            var inset=PlotSnapshotTransform.centeredInset(original.bounds().maxX()-original.bounds().minX(),original.bounds().maxZ()-original.bounds().minZ(),destination.width(),destination.depth());
            var movedPersonal=PlotSnapshotTransform.translate(personal.document(),inset.x(),dy,inset.z(),0,com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y,0,destination.width(),NativeSnapshotStore.MAX_Y,destination.depth());
            var infra=plugin.getInfrastructure().world(world.getName()).orElseThrow();if(!infra.supportsHousing())throw new IllegalStateException("Use a world with housing enabled");
            UUID guild=scope==HousingRules.Scope.PUBLIC?null:services.guilds().membershipNow(actor).orElseThrow().guildId();
            if(owner.kind()==Owner.Kind.GUILD&&(scope!=HousingRules.Scope.GUILD_ROOT||!owner.id().equals(guild)))throw new IllegalStateException("Guild property owner cannot change");
            if(owner.kind()==Owner.Kind.PLAYER&&scope==HousingRules.Scope.GUILD_ROOT)throw new IllegalStateException("Player plot cannot become guild property");
            if(paid&&!services.ownership().owns(owner,owner.kind()==Owner.Kind.GUILD?"eternia:plot/guild_64":"eternia:plot/personal_32"))throw new IllegalStateException("Plot size entitlement required");
            Vector3i target=new Vector3i(destination.x(),original.bounds().minY(),destination.z());
            var movedBounds=new NativeSnapshotStore.Bounds(target.x,target.y,target.z,destination.endX(),original.bounds().maxY(),destination.endZ());
            int horizontalX=target.x-original.bounds().minX()+inset.x(),horizontalZ=target.z-original.bounds().minZ()+inset.z();
            int members=guild==null?0:services.guilds().roster(actor).size();
            var changedColumns=new HashSet<Long>();
            for(var field:List.of("blocks","fluids")) for(var entry:movedPersonal.getArray(field,new BsonArray())) {
                var cell=entry.asDocument();
                int x=target.x+cell.getInt32("x").getValue(),z=target.z+cell.getInt32("z").getValue();
                changedColumns.add(((long)x<<32)|(z&0xffffffffL));
            }
            Runnable checkLand = () -> {
                validateSelection.run();
                if (!infra.equals(plugin.getInfrastructure().world(world.getName()).orElse(null)) || infra.hexPlots()
                    || guild!=null && !services.guilds().membershipNow(actor).map(m -> guild.equals(m.guildId())).orElse(false)
                    || owner.kind()==Owner.Kind.GUILD && !services.guilds().canNow(actor,owner.id(),"housing.claim"))
                    throw new IllegalStateException("Your plot access or the destination changed.");
                if(!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())throw new IllegalStateException("Recover the interrupted public road before restoring a plot in this world");
                if(com.hexvane.eterniamod.guildroads.GuildRoads.roadRects(world.getName()).stream().anyMatch(r->r.overlaps(destination)))throw new IllegalStateException("Remove the intersecting guild road segment before restoring a plot here; rebuild it after the claim");
                var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
                var anchors=manager.listPlots().stream().map(p->new HousingRules.Anchor(p.getPlotId(),NativeHousingChecks.rect(p.getFootprint()),p.getGuildOwnerUuid()!=null?HousingRules.Scope.GUILD_ROOT:p.getAttachedGuildUuid()!=null?HousingRules.Scope.GUILD_MEMBER:HousingRules.Scope.PUBLIC,p.getGuildOwnerUuid()!=null?p.getGuildOwnerUuid():p.getAttachedGuildUuid(),p.hasBuilding())).toList();
                var result=HousingRules.claim(new HousingRules.Candidate(destination,scope,guild,paid,members),anchors,infra.roads(),infra.portals(),com.hexvane.eterniamod.pathtool.SplineRoadTool.roadNetwork(world.getName(),infra),plugin.getRuntimeConfig().local());if(!result.valid())throw new IllegalStateException(result.message());
                if(oldPlot.getBuilding()!=null){var h=oldPlot.getBuilding();var definition=plugin.getBuildingCatalog().get(h.getBuildingId());if(definition==null)throw new IllegalStateException("House catalog revision is missing");var prefab=com.hexvane.eterniamod.prefab.PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());if(prefab==null)throw new IllegalStateException("House prefab is missing");var footprint=com.hexvane.eterniamod.placement.PlotFootprintUtil.computeFootprint(new Vector3i(h.getAnchorX()+horizontalX,h.getAnchorY()+dy,h.getAnchorZ()+horizontalZ),h.resolveRotationYaw(),prefab);var structure=HousingRules.structure(destination,NativeHousingChecks.rect(footprint),plugin.getInfrastructure().structureRoads(world.getName()));if(!structure.valid())throw new IllegalStateException(structure.message());}
                for(var prop:oldPlot.getProps()){var definition=plugin.getPropCatalog().get(prop.getPropId());if(definition!=null&&definition.getCategory().equals("addition")){var prefab=com.hexvane.eterniamod.prefab.PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());if(prefab==null)throw new IllegalStateException("Addition prefab is missing");var footprint=com.hexvane.eterniamod.placement.PlotFootprintUtil.computeFootprint(new Vector3i(prop.getAnchorX()+horizontalX,prop.getAnchorY()+dy,prop.getAnchorZ()+horizontalZ),prop.resolveRotationYaw(),prefab);var structure=HousingRules.structure(destination,NativeHousingChecks.rect(footprint),plugin.getInfrastructure().structureRoads(world.getName()));if(!structure.valid())throw new IllegalStateException(structure.message());}}
                // A full-height translated snapshot must never carve a protected road/portal column.
                for(long column:changedColumns)if(plugin.getInfrastructure().protectedColumn(world.getName(),(int)(column>>32),(int)column))
                    throw new IllegalStateException("Packed content intersects a protected road or portal");
            };
            java.util.function.Supplier<NativeSnapshotStore.GroundCapture> read=()->{
                checkLand.run();
                return store.readGround(world,movedBounds,ColumnMask.ALL,true);
            };
            if(!world.isInThread()) {
                PropWork.world(world,()->{checkLand.run();return null;});
                lease=holdPlotChunks(world,destination,movedBounds);
            }
            var ground=world.isInThread()?read.get():com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world,read);
            var baselineImage=NativeSnapshotStore.encodeSnapshot(movedBounds,null,ground.get());
            var merged=baselineImage.document().clone();overlay(merged,movedPersonal);
            var afterImage=NativeSnapshotStore.encodeSnapshot(movedBounds,null,merged);
            var location=new HousingService.ClaimLocation(world.getName(),destination.x(),destination.z(),destination.width(),destination.depth(),
                guild==null?HousingService.ClaimScope.PUBLIC:HousingService.ClaimScope.GUILD,guild,oldPlot.hasBuilding());
            NativeSnapshotStore.Snapshot newBaseline,after;
            Set<UUID> ids=new HashSet<>();for(var value:manifest.getArray("instances"))ids.add(UUID.fromString(value.asString().getValue()));
            var instances=services.provenance().findAll(ids);
            if(instances.size()!=ids.size() || instances.stream().anyMatch(item -> !"PACKED".equals(item.state())
                || !owner.equals(item.owner()) || !slot.propertyId().equals(item.propertyId())))
                throw new IllegalStateException("Your packed items changed. Type /e myplots to check them.");
            var manifestRef=op.snapshotRef();var manifestHash=op.snapshotHash();
            var writes=NativeSnapshotStore.restoreBlocks(afterImage.document(),movedPersonal);
            String attempt=operation+"-"+UUID.randomUUID();
            try(var groundFile=store.files().stage(attempt+"-destination-baseline.json",baselineImage.bytes());
                var afterFile=store.files().stage(attempt+"-destination.json",afterImage.bytes())) {
                if(!placing.add(operation))throw new IllegalStateException("Your packed plot changed. Type /e myplots to check it.");
                mine=true;
                newBaseline=new NativeSnapshotStore.Snapshot(groundFile.publishForAttempt(),movedBounds,baselineImage.document());
                after=new NativeSnapshotStore.Snapshot(afterFile.publishForAttempt(),movedBounds,afterImage.document());
                services.batch(()->{
                    var latest=services.journal().find(operation).orElseThrow();
                    if(latest.state()!=JournalService.State.PACKED || !manifestRef.equals(latest.snapshotRef())
                        || !manifestHash.equals(latest.snapshotHash()) || !instances.equals(services.provenance().findAll(ids))
                        || guild!=null && !services.guilds().membership(actor).map(m -> guild.equals(m.guildId())).orElse(false)
                        || scope==HousingRules.Scope.GUILD_ROOT && services.guilds().roster(actor).size()!=members
                        || paid && !services.ownership().owns(owner,owner.kind()==Owner.Kind.GUILD?"eternia:plot/guild_64":"eternia:plot/personal_32"))
                        throw new IllegalStateException("Your packed plot or access changed. Review your land again.");
                    services.housing().reserveRestore(slot.propertyId(),operation,actor,location);
                    groundFile.retainPublication();
                    afterFile.retainPublication();
                    return null;
                });
                started=true;
            }
            java.util.function.Supplier<Runnable> apply = () -> {
                checkLand.run();
                if (!store.readGround(world,movedBounds,ColumnMask.ALL,true).sameGround(ground))
                    throw new IllegalStateException("The destination changed before your plot could be set down.");
                try {
                    store.apply(world,after,target,writes);
                    return store.verifyMove(world,after,target,ids);
                } catch (NativeSnapshotStore.StorageBusy busyAfterWriteStarted) {
                    throw new IllegalStateException("Destination storage changed during placement",busyAfterWriteStarted);
                }
            };
            // Only the pre-write read may retry. Never replay a partially applied world mutation.
            (world.isInThread()?apply.get():com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world,apply)).run();
            NativePlacementTransactions.flush(world,movedBounds);
            int dx=horizontalX,dz=horizontalZ;
            var projection=new HubPlotRecord(oldPlot.getPlotId(),world.getName(),HubPlotFootprint.forCreate(destination.x(),destination.endX()-1,destination.z(),destination.endZ()-1,groundY),owner.kind()==Owner.Kind.PLAYER?owner.id():null);
            projection.setGuildOwnerUuid(owner.kind()==Owner.Kind.GUILD?owner.id():null);projection.setAttachedGuildUuid(owner.kind()==Owner.Kind.PLAYER?guild:null);
            if(oldPlot.getBuilding()!=null&&instances.stream().anyMatch(i->"HOUSE".equals(i.nativeData().get("kind")))){var h=oldPlot.getBuilding();projection.setBuilding(new HubPlotBuilding(h.getBuildingId(),h.getAnchorX()+dx,h.getAnchorY()+dy,h.getAnchorZ()+dz,h.resolveRotationYaw(),List.of()));}
            for(var p:oldPlot.getProps())if(ids.contains(p.getInstanceId()))projection.addProp(new HubPlotProp(p.getInstanceId(),p.getPropId(),p.getAnchorX()+dx,p.getAnchorY()+dy,p.getAnchorZ()+dz,p.resolveRotationYaw()));
            PropWork.world(world,()->{var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);manager.addPlot(projection);return manager.saveAsync();}).join();writePointer(store.files().resolve("baseline-"+projection.getPlotId()+".pointer"),newBaseline.file());
            var oldBaseline=store.load(parseReference(manifest.getString("baseline").getValue()));
            var rebased=new HashMap<ProvenanceService.Instance,Map<String,String>>();
            for(var item:instances) {
                var oldBefore=store.load(new SnapshotFiles.Saved(item.nativeData().get("before"),item.nativeData().get("beforeHash")));var oldBounds=oldBefore.bounds();
                var moved=new NativeSnapshotStore.Bounds(oldBounds.minX()+dx,oldBounds.minY()+dy,oldBounds.minZ()+dz,oldBounds.maxX()+dx,oldBounds.maxY()+dy,oldBounds.maxZ()+dz);
                var beforeDocument=boundsIn(newBaseline,moved);overlay(beforeDocument,difference(oldBefore.document(),boundsIn(oldBaseline,oldBounds)));
                var before=store.save(operation+"-"+item.id()+"-before.json",moved,beforeDocument);
                var oldAfter=store.load(new SnapshotFiles.Saved(item.nativeData().get("after"),item.nativeData().get("afterHash")));
                var afterDocument=boundsIn(newBaseline,moved);overlay(afterDocument,difference(oldAfter.document(),boundsIn(oldBaseline,oldBounds)));
                var afterInstance=store.save(operation+"-"+item.id()+"-after.json",moved,afterDocument);
                var data=new HashMap<>(item.nativeData());data.put("before",before.file().reference());data.put("beforeHash",before.file().sha256());data.put("after",afterInstance.file().reference());data.put("afterHash",afterInstance.file().sha256());
                rebased.put(item,data);
            }
            services.batch(()->{
                for(var entry:rebased.entrySet()) {
                    var item=entry.getKey();
                    services.provenance().acknowledgeRestored(item.id(),item.revision(),slot.propertyId(),entry.getValue());
                }
                var current=services.journal().find(operation).orElseThrow();
                services.journal().advance(operation,current.revision(),JournalService.State.WORLD_APPLIED);
                services.housing().activate(slot.propertyId(),operation);
                return null;
            });
        }catch(Throwable failure){if(started)NativePlacementTransactions.lock(plugin,operation);throw new IllegalStateException(started?"Restore locked for recovery; destination snapshot retained":"Packed plot remains safe: "+failure.getMessage(),failure);}finally{if(mine)placing.remove(operation);if(lease!=null)lease.release();}
    }
    /** The cells of the owner's packed hex plot, or empty when nothing hex is packed. Domain read, any thread. */
    public Optional<PlotCells> packedCells(Owner owner){
        return plugin.getServices().housing().packedPropertyNow(owner)
            .map(HousingService.Property::location).map(HousingService.ClaimLocation::cells);
    }
    /**
     * Could the owner's packed plot be set down on {@code cells} right now? The preview twin of {@link #restoreCells}
     * (land rules only; the commit also checks roads, structures and the snapshot). World thread.
     */
    public HexClaimRules.Result restoreCheck(World world,Owner owner,UUID actor,HousingRules.Scope scope,Collection<HexCoord> cells){
        var packed=packedCells(owner).orElse(null);if(packed==null)return HexClaimRules.Result.of(HexClaimRules.Reason.NO_PLOT);
        var view=HexLand.view(plugin,world).orElse(null);if(view==null)return HexClaimRules.Result.of(HexClaimRules.Reason.NO_LATTICE);
        if(!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())return HexClaimRules.Result.of(HexClaimRules.Reason.ROAD_WORK);
        var biome = com.hexvane.eterniamod.housing.HousingBiomes.refusal(world, view.lattice(), cells);
        if (biome != null) return HexClaimRules.Result.of(biome);
        return HexRelocation.check(view.land(),HexClaimCheck.kind(scope),packed,cells,anchors(view,actor,scope));
    }
    /**
     * Where the owner's packed hex plot can be set down near block (x, z): every valid placement of its exact shape
     * and turn with a cell within {@code radius} hexagons, nearest first, at most {@code limit}. For the claim map and
     * any destination picker. Empty when nothing hex is packed or the world has no grid. World thread.
     */
    public List<PlotCells> restoreDestinations(World world,Owner owner,UUID actor,HousingRules.Scope scope,int x,int z,int radius,int limit){
        var packed=packedCells(owner).orElse(null);var view=HexLand.view(plugin,world).orElse(null);
        if(packed==null||view==null||!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())return List.of();
        return HexRelocation.destinations(view.land(),HexClaimCheck.kind(scope),packed,anchors(view,actor,scope),view.lattice().cellAt(x,z),radius,limit,
            com.hexvane.eterniamod.housing.HousingBiomes.preview(world,view.lattice()));
    }
    private Set<HexCoord> anchors(com.hexvane.eterniamod.hexplots.HexLandView view,UUID actor,HousingRules.Scope scope){
        if(scope!=HousingRules.Scope.GUILD_MEMBER)return Set.of();
        var membership=plugin.getServices().guilds().membershipNow(actor).orElse(null);
        return membership==null?Set.of():view.guildLand(membership.guildId());
    }
    public record PackedImages(UUID operation, SnapshotFiles.Saved manifestFile, BsonDocument manifest,
                               NativeSnapshotStore.Bounds originalBounds, PlotCells originalCells, NativeSnapshotStore.Snapshot personal,
                               NativeSnapshotStore.Snapshot baseline) {}

    record FurnishingImages(NativeSnapshotStore.Bounds bounds, NativeSnapshotStore.EncodedSnapshot before,
                            NativeSnapshotStore.EncodedSnapshot after) {}
    record PreparedFurnishing(ObjectEdits edits, SnapshotFiles.Staged before, SnapshotFiles.Staged after) {}

    record ObjectEdits(NativeSnapshotStore.Bounds bounds, BsonDocument before, BsonDocument after) {}

    private static ObjectEdits readObjectEdits(NativeSnapshotStore store, NativeSnapshotStore.Snapshot baseline,
                                                ProvenanceService.Instance item) throws IOException {
        var data = item.nativeData();
        var before = store.load(new SnapshotFiles.Saved(data.get("before"), data.get("beforeHash")));
        var after = store.load(new SnapshotFiles.Saved(data.get("after"), data.get("afterHash")));
        var ground = boundsIn(baseline, before.bounds());
        return new ObjectEdits(before.bounds(), difference(before.document(), ground), difference(after.document(), ground));
    }

    private static FurnishingImages furnishingImages(ObjectEdits edits, PackedLayout layout, int dy,
                                                    NativeSnapshotStore.Bounds destinationBounds, BsonDocument destinationGround,
                                                    PlotCells destination, ColumnMask mask) {
        var original = edits.bounds();
        var offset = layout.forObject(new PlotRect(original.minX(), original.minZ(),
            original.maxX() - original.minX(), original.maxZ() - original.minZ()));
        var moved = new NativeSnapshotStore.Bounds(original.minX() + offset.dx(), original.minY() + dy, original.minZ() + offset.dz(),
            original.maxX() + offset.dx(), original.maxY() + dy, original.maxZ() + offset.dz());
        var ground = boundsIn(destinationBounds, destinationGround, moved);
        return new FurnishingImages(moved, furnishingImage(ground, edits.before(), moved, destination, mask),
            furnishingImage(ground, edits.after(), moved, destination, mask));
    }

    private static NativeSnapshotStore.EncodedSnapshot furnishingImage(BsonDocument ground, BsonDocument edits,
            NativeSnapshotStore.Bounds moved, PlotCells destination, ColumnMask mask) {
        var document = new BsonDocument();
        document.putAll(ground);
        overlay(document, edits);
        return NativeSnapshotStore.encodeSnapshot(moved, destination, HexRelocation.keepInside(document, mask, moved.minX(), moved.minZ()));
    }

    public record PreparedRestore(PackedImages images, NativeSnapshotStore.Bounds bounds, PlotCells cells,
                                  NativeSnapshotStore.GroundCapture originalGround, BsonDocument captured, BsonDocument edits, NativeSnapshotStore.EncodedSnapshot baseline,
                                  NativeSnapshotStore.EncodedSnapshot after, BsonDocument writes,
                                  Map<ProvenanceService.Instance, PreparedFurnishing> objects,
                                  SnapshotFiles.Staged stagedBaseline, SnapshotFiles.Staged stagedAfter) implements AutoCloseable {
        void retainPublishedFiles() {
            stagedBaseline.retainPublication();
            stagedAfter.retainPublication();
            for (var furnishing : objects.values()) {
                furnishing.before().retainPublication();
                furnishing.after().retainPublication();
            }
        }
        @Override public void close() {
            closeStage(stagedBaseline);
            closeStage(stagedAfter);
            closeFurnishings(objects.values());
        }

        RestoreBlockChanges.Images destinationImages(NativeSnapshotStore.Bounds currentBounds, PlotCells currentCells,
                                                    BsonDocument ground, BsonDocument currentEdits) {
            if (!bounds.equals(currentBounds) || !cells.equals(currentCells) || !edits.equals(currentEdits)) return null;
            return RestoreBlockChanges.update(captured, ground, edits, new RestoreBlockChanges.Images(baseline, after));
        }
    }

    private static void closeStage(SnapshotFiles.Staged staged) {
        try { staged.close(); }
        catch (IOException failure) { EterniaModPlugin.get().getLogger().atWarning().withCause(failure).log("Could not remove a staged plot snapshot"); }
    }

    private static void closeFurnishings(Collection<PreparedFurnishing> objects) {
        for (var object : objects) {
            closeStage(object.before());
            closeStage(object.after());
        }
    }

    /** Terraform worker. The world supplies detached ground and its protected columns before the worker encodes either image. */
    public PreparedRestore prepareRestore(UUID operation, World world, PlotCells destination, int groundY) {
        PrefetchLease lease = null;
        try {
            var images = readPackedImages(operation);
            var oldPlot = JSON.fromJson(images.manifest().getDocument("plot").toJson(), HubPlotRecord.class);
            if (oldPlot.getCells() == null) throw new IllegalStateException("This packed plot needs a world with rectangle plots.");
            var layout = new PackedLayout(oldPlot.getCells(), destination);
            int dy = Math.subtractExact(groundY, oldPlot.getFootprint().resolveVisualCenterY());
            var bounds = destinationBounds(images.originalBounds(), destination, dy);
            var edits = layout.moveSnapshot(images.personal().document());
            var mask = ColumnMask.of(destination);
            HexRelocation.requireInside(edits, mask, bounds.minX(), bounds.minZ());
            var store = snapshots();
            lease = holdPlotChunks(world, destination.bounds(), bounds);
            clearOfPlayers(world, bounds, mask);
            var read = com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> {
                var ground = store.readGround(world, bounds, mask, true);
                excludeProtected(world, bounds, edits);
                return ground;
            });
            return stageRestore(world, images, destination, layout, dy, bounds, read, edits, oldPlot.getPlotId(), null);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            if (lease != null) lease.release();
        }
    }

    /** Worker. Moves players off the land and waits for the moves to land, a few rounds at most; the read still refuses anyone left. */
    private static void clearOfPlayers(World world, NativeSnapshotStore.Bounds bounds, ColumnMask mask) {
        for (int round = 0; round < CLEAR_ROUNDS; round++) {
            int moved = com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> StepAside.movePlayers(world, bounds, mask));
            if (moved == 0) return;
            try { Thread.sleep(CLEAR_WAIT_MS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
        }
    }

    private static final int CLEAR_ROUNDS = 6, CLEAR_WAIT_MS = 250;

    public static final class GroundChanged extends IllegalStateException {
        final NativeSnapshotStore.GroundCapture ground;
        final NativeSnapshotStore.Bounds bounds;
        final PackedLayout layout;
        final int dy;
        final BsonDocument edits;
        final UUID plot;

        GroundChanged(NativeSnapshotStore.GroundCapture ground, NativeSnapshotStore.Bounds bounds,
                      PackedLayout layout, int dy, BsonDocument edits, UUID plot) {
            super("The ground changed while setting down your plot. Try again in a moment.");
            this.ground = ground;
            this.bounds = bounds;
            this.layout = layout;
            this.dy = dy;
            this.edits = edits;
            this.plot = plot;
        }
    }

    /** Worker owns the staged files throughout. Every attempt rechecks live land and custody before publishing. */
    public <T> T commitPrepared(World world, PreparedRestore initial, java.util.function.Function<PreparedRestore,Supplier<T>> commit) {
        if (world.isInThread()) throw new IllegalStateException("Prepared restore requires a worker");
        var current = initial;
        PrefetchLease lease = null;
        try {
            lease = holdPlotChunks(world, initial.cells().bounds(), initial.bounds());
            for (int attempt = 0; ; attempt++) {
                var ready = current;
                try {
                    var reserve = com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> commit.apply(ready));
                    return reserve.get();
                } catch (java.util.concurrent.CompletionException failure) {
                    if (!(failure.getCause() instanceof GroundChanged change)) throw failure;
                    if (attempt >= 3) throw change;
                    holdLand(world, ready.cells().bounds(), change.bounds, lease);
                    current = stageRestore(world, ready.images(), ready.cells(), change.layout, change.dy, change.bounds,
                        change.ground, change.edits, change.plot, ready);
                    ready.close();
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            try { current.close(); }
            finally { if (lease != null) lease.release(); }
        }
    }

    private PreparedRestore stageRestore(World world, PackedImages images, PlotCells destination, PackedLayout layout,
            int dy, NativeSnapshotStore.Bounds bounds, NativeSnapshotStore.GroundCapture read, BsonDocument edits,
            UUID propertyId, PreparedRestore previous) throws IOException {
        var operation = images.operation();
        var store = snapshots();
        var mask = ColumnMask.of(destination);
        var captured = read.get();
        var updated = previous == null ? null : previous.destinationImages(bounds, destination, captured, edits);
        NativeSnapshotStore.EncodedSnapshot baseline, after;
        if (updated == null) {
            baseline = NativeSnapshotStore.encodeSnapshot(bounds, destination, captured);
            var merged = new BsonDocument();
            merged.putAll(baseline.document());
            overlay(merged, edits);
            after = NativeSnapshotStore.encodeSnapshot(bounds, destination, merged);
        } else {
            baseline = updated.baseline();
            after = updated.after();
        }
        var writes = NativeSnapshotStore.restoreBlocks(after.document(), edits);
        var objects = new HashMap<ProvenanceService.Instance, PreparedFurnishing>();
        var ids = packedInstanceIds(images.manifest());
        var packedItems = plugin.getServices().provenance().findAll(ids);
        if (packedItems.size()!=ids.size() || packedItems.stream().anyMatch(item ->
            !propertyId.equals(item.propertyId()) || !"PACKED".equals(item.state())))
            throw new IllegalStateException("Your packed items changed. Type /e myplots to check them.");
        String attempt = operation + "-" + UUID.randomUUID();
        var stagedBaseline = store.files().stage(attempt+"-destination-baseline.json", baseline.bytes());
        try {
            var stagedAfter = store.files().stage(attempt+"-destination.json", after.bytes());
            try {
                for (var item : packedItems) {
                    var prior = previous == null ? null : previous.objects().get(item);
                    var source = prior == null ? readObjectEdits(store, images.baseline(), item) : prior.edits();
                    var furnishing = furnishingImages(source, layout, dy, bounds, baseline.document(), destination, mask);
                    String prefix = attempt + "-" + item.id();
                    var before = store.files().stage(prefix + "-before.json", furnishing.before().bytes());
                    try {
                        var resulting = store.files().stage(prefix + "-after.json", furnishing.after().bytes());
                        objects.put(item, new PreparedFurnishing(source, before, resulting));
                    } catch (IOException | RuntimeException failure) { closeStage(before); throw failure; }
                }
                loadPlotSections(world, destination.bounds(), bounds);
                return new PreparedRestore(images, bounds, destination, read, captured, edits, baseline, after, writes,
                    Map.copyOf(objects), stagedBaseline, stagedAfter);
            } catch (IOException | RuntimeException failure) { closeFurnishings(objects.values()); closeStage(stagedAfter); throw failure; }
        } catch (IOException | RuntimeException failure) { stagedBaseline.close(); throw failure; }
    }

    /** Worker only. Hold all destination chunks through both reads, including while the database is busy. */
    public static PrefetchLease holdPlotChunks(World world,PlotRect area,NativeSnapshotStore.Bounds bounds) {
        if(world.isInThread())throw new IllegalStateException("Preparing plot chunks needs a worker");
        var lease=new PrefetchLease(world.getChunkStore());
        try {
            holdLand(world,area,bounds,lease);
            return lease;
        } catch(RuntimeException failure) {lease.release();throw failure;}
    }

    /**
     * Worker. Loads the land and keeps all of it in memory until the lease is released. The engine's prefetch holds
     * only the columns in a world of normal height, and their sections unload on their own a few seconds after the
     * last player leaves, so the sections are held here.
     */
    private static void holdLand(World world, PlotRect area, NativeSnapshotStore.Bounds bounds, PrefetchLease lease) {
        var end = new Vector3i(bounds.maxX()-1,bounds.maxY()-1,bounds.maxZ()-1);
        CompletableFuture.supplyAsync(() -> Prefetch.forArea(world,bounds.origin(),end,lease,Prefetch.Budget.DEFAULT),world)
            .thenCompose(loaded -> loaded).join();
        // A section whose time is nearly up counts as loaded and can still go a tick later, so load until all are held.
        for (int attempt = 1; ; attempt++) {
            loadPlotSections(world, area, bounds);
            if (PropWork.world(world, () -> holdSections(world, area, bounds, lease))) return;
            if (attempt >= 8) throw new IllegalStateException("Every affected vertical section must be loaded");
        }
    }

    /** World thread. Holds every section of the land; false when one is not in memory. A section held twice is released twice. */
    private static boolean holdSections(World world, PlotRect area, NativeSnapshotStore.Bounds bounds, PrefetchLease lease) {
        boolean all = true;
        for (int x = Math.floorDiv(area.x(), ChunkUtil.SIZE); x <= Math.floorDiv(area.endX()-1, ChunkUtil.SIZE); x++)
            for (int z = Math.floorDiv(area.z(), ChunkUtil.SIZE); z <= Math.floorDiv(area.endZ()-1, ChunkUtil.SIZE); z++)
                for (int y = Math.floorDiv(bounds.minY(), ChunkUtil.SIZE); y <= Math.floorDiv(bounds.maxY()-1, ChunkUtil.SIZE); y++) {
                    var section = world.getChunkStore().getChunkSectionReference(x, y, z);
                    if (section == null || !section.isValid()) all = false;
                    else lease.holdSection(section);
                }
        return all;
    }

    private static void loadPlotSections(World world, PlotRect area, NativeSnapshotStore.Bounds bounds) {
        java.util.concurrent.CompletableFuture.supplyAsync(() -> NativeClaimCoordinator.loadSections(world,
            area, bounds.minY(), bounds.maxY()), world).thenCompose(load -> load).join();
    }

    private static Set<UUID> packedInstanceIds(BsonDocument manifest) {
        var ids = new HashSet<UUID>();
        for (var value : manifest.getArray("instances")) ids.add(UUID.fromString(value.asString().getValue()));
        return ids;
    }

    private static NativeSnapshotStore.Bounds destinationBounds(NativeSnapshotStore.Bounds original, PlotCells destination, int dy) {
        int bottom = Math.addExact(original.minY(), dy), top = Math.addExact(original.maxY(), dy);
        if (bottom < com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y || top > NativeSnapshotStore.MAX_Y)
            throw new IllegalStateException("This spot is too high or too low for your plot");
        return NativeSnapshotStore.Bounds.forCells(destination,bottom,top);
    }

    private void excludeProtected(World world, NativeSnapshotStore.Bounds bounds, BsonDocument edits) {
        for (String type : List.of("blocks", "fluids")) {
            var kept = new BsonArray();
            for (var value : edits.getArray(type, new BsonArray())) {
                var cell = value.asDocument();
                int x = bounds.minX() + cell.getInt32("x").getValue(), z = bounds.minZ() + cell.getInt32("z").getValue();
                if (!plugin.getInfrastructure().protectedColumn(world.getName(), x, z)) kept.add(cell);
            }
            edits.put(type, kept);
        }
    }

    private PackedImages readPackedImages(UUID operation) throws IOException {
        var journal = plugin.getServices().journal().find(operation).orElseThrow();
        var file = new SnapshotFiles.Saved(journal.snapshotRef(),journal.snapshotHash());
        var store = snapshots();
        var manifest = BsonDocument.parse(new String(store.files().read(file), StandardCharsets.UTF_8));
        var original = store.load(parseReference(manifest.getString("original").getValue()));
        var personal = store.load(parseReference(manifest.getString("personal").getValue()));
        var baseline = store.load(parseReference(manifest.getString("baseline").getValue()));
        return new PackedImages(operation, file, manifest, original.bounds(), original.cells(), personal, baseline);
    }

    /**
     * Sets a packed hex plot down on an equal number of destination hexagons. Everything is checked before the first world write. The destination is captured,
     * written and verified only inside its cells, so neighbouring plots whose boxes overlap this one are never read or
     * touched. Same journal as {@link #restore}: an error after the first write locks the property for recovery and
     * keeps every snapshot. World thread.
     */
    public void restoreCells(World world,UUID actor,Owner owner,UUID operation,PlotCells destination,int groundY,HousingRules.Scope scope) {
        applyRestoreCells(world,actor,owner,operation,destination,groundY,scope,null,null).get().run();
    }

    /** Pack operations being set down by this server right now. A set down that is not listed here has stopped. */
    private final Set<UUID> placing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Object returning = new Object();

    /** World preflight. The worker then reserves storage and dispatches world writes, before running the final save. */
    public Supplier<Runnable> applyRestoreCells(World world, UUID actor, Owner owner, UUID operation, PlotCells destination,
                                     int groundY, HousingRules.Scope scope, PreparedRestore prepared,Integer shapedLevel) {
        var services=plugin.getServices();var slot=services.housing().byOperationNow(owner,operation).orElseThrow();
        if(slot.state()!=HousingService.State.PACKED||!slot.operationId().equals(operation))throw new IllegalStateException("No matching packed plot");
        if(!com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty())throw new IllegalStateException("Recover the interrupted public road before restoring a plot in this world");
        var lattice=destination.lattice();
        var biome = com.hexvane.eterniamod.housing.HousingBiomes.refusal(world, lattice, destination.cells());
        if (biome != null) throw new IllegalStateException(biome.message());
        if(com.hexvane.eterniamod.guildroads.GuildRoads.roadRects(world.getName()).stream().anyMatch(r->lattice.cellsTouching(r).stream().anyMatch(destination::contains)))throw new IllegalStateException("Remove the intersecting guild road segment before restoring a plot here; rebuild it after the claim");
        if(owner.kind()==Owner.Kind.PLAYER&&!owner.id().equals(actor)||owner.kind()==Owner.Kind.GUILD&&!services.guilds().canNow(actor,owner.id(),"housing.claim"))throw new IllegalStateException("Owner permission required");
        var store=snapshots();
        try {
            var images = prepared == null ? readPackedImages(operation) : prepared.images();
            if (!images.operation().equals(operation))
                throw new IllegalStateException("Your packed plot changed. Type /e myplots to try again.");
            var manifest = images.manifest();
            var oldPlot=JSON.fromJson(manifest.getDocument("plot").toJson(),HubPlotRecord.class);
            var packed=oldPlot.getCells();if(packed==null)throw new IllegalStateException("This packed plot is a rectangle; set it down in a world with rectangle plots");
            var infra=plugin.getInfrastructure().world(world.getName()).orElseThrow();if(!infra.supportsHousing())throw new IllegalStateException("Use a world with housing enabled");
            if(!infra.hexPlots()||!infra.hexLattice().map(lattice::equals).orElse(false))throw new IllegalStateException("Pick hexagons in a world that uses this hexagon grid");
            var layout=new PackedLayout(packed,destination);
            var original=images.originalBounds();
            var personal=images.personal();
            if(!Objects.equals(images.originalCells(),packed)||!Objects.equals(personal.cells(),packed))throw new IllegalStateException("Packed snapshots do not match the plot's hexagons");
            int width=original.maxX()-original.minX(),depth=original.maxZ()-original.minZ();
            if(packed.bounds().width()!=width||packed.bounds().depth()!=depth||original.minX()!=packed.bounds().x()||original.minZ()!=packed.bounds().z()||!personal.bounds().equals(original))throw new IllegalStateException("Packed snapshot box does not match its hexagons");
            int dy=Math.subtractExact(groundY,oldPlot.getFootprint().resolveVisualCenterY());
            // Coordinates in the snapshot are relative to its box; the box follows the ground vertically.
            var movedPersonal=layout.moveSnapshot(personal.document());
            UUID guild=scope==HousingRules.Scope.PUBLIC?null:services.guilds().membershipNow(actor).orElseThrow().guildId();
            if(owner.kind()==Owner.Kind.GUILD&&(scope!=HousingRules.Scope.GUILD_ROOT||!owner.id().equals(guild)))throw new IllegalStateException("Guild property owner cannot change");
            if(owner.kind()==Owner.Kind.PLAYER&&scope==HousingRules.Scope.GUILD_ROOT)throw new IllegalStateException("Player plot cannot become guild property");
            var view=HexLand.view(plugin,world).orElseThrow(()->new IllegalStateException("This world has no hexagon grid"));
            var verdict=HexRelocation.check(view.land(),HexClaimCheck.kind(scope),packed,destination.cells(),anchors(view,actor,scope));
            if(!verdict.valid())throw new IllegalStateException(verdict.message());
            var movedBounds=destinationBounds(original,destination,dy);
            var target=movedBounds.origin();
            var mask=ColumnMask.of(destination);
            HexRelocation.requireInside(movedPersonal,mask,target.x,target.z);
            var settings=com.hexvane.eterniamod.hexplots.HexPlotSettings.current();var roads=plugin.getInfrastructure().structureRoads(world.getName());
            if(oldPlot.getBuilding()!=null){var h=oldPlot.getBuilding();var offset=layout.at(h.getAnchorX(),h.getAnchorZ());var definition=plugin.getBuildingCatalog().get(h.getBuildingId());if(definition==null)throw new IllegalStateException("House catalog revision is missing");var prefab=com.hexvane.eterniamod.prefab.PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());if(prefab==null)throw new IllegalStateException("House prefab is missing");var footprint=com.hexvane.eterniamod.placement.PlotFootprintUtil.computeFootprint(new Vector3i(h.getAnchorX()+offset.dx(),h.getAnchorY()+dy,h.getAnchorZ()+offset.dz()),h.resolveRotationYaw(),prefab);var structure=HexClaimRules.structure(destination,NativeHousingChecks.rect(footprint),roads,settings);if(!structure.valid())plugin.getLogger().atInfo().log("Plot %s set down closer to a road than a new house may stand: %s",oldPlot.getPlotId(),structure.message());}
            for(var prop:oldPlot.getProps()){var definition=plugin.getPropCatalog().get(prop.getPropId());if(definition!=null&&definition.getCategory().equals("addition")){var offset=layout.at(prop.getAnchorX(),prop.getAnchorZ());var prefab=com.hexvane.eterniamod.prefab.PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());if(prefab==null)throw new IllegalStateException("Addition prefab is missing");var footprint=com.hexvane.eterniamod.placement.PlotFootprintUtil.computeFootprint(new Vector3i(prop.getAnchorX()+offset.dx(),prop.getAnchorY()+dy,prop.getAnchorZ()+offset.dz()),prop.resolveRotationYaw(),prefab);var structure=HexClaimRules.structure(destination,NativeHousingChecks.rect(footprint),roads,settings);if(!structure.valid())plugin.getLogger().atInfo().log("Plot %s addition set down closer to a road than usual: %s",oldPlot.getPlotId(),structure.message());}}
            // A full-height translated snapshot must never carve a protected road/portal column.
            // Columns a road or portal protects at the destination are left as they are; the rest of the plot is set down.
            excludeProtected(world, movedBounds, movedPersonal);
            var currentGround = store.readGround(world, movedBounds, mask, true);
            NativeSnapshotStore.Snapshot newBaseline, after;
            if (prepared != null) {
                if (!prepared.bounds().equals(movedBounds) || !prepared.cells().equals(destination)
                    || !prepared.edits().equals(movedPersonal) || !currentGround.sameGround(prepared.originalGround()))
                    throw new GroundChanged(currentGround, movedBounds, layout, dy, movedPersonal, oldPlot.getPlotId());
                newBaseline = new NativeSnapshotStore.Snapshot(prepared.stagedBaseline().publishForAttempt(), movedBounds, prepared.baseline().document(), destination);
                after = new NativeSnapshotStore.Snapshot(prepared.stagedAfter().publishForAttempt(), movedBounds, prepared.after().document(), destination);
            } else {
                newBaseline = store.save(operation+"-destination-baseline.json", movedBounds, destination, currentGround.get());
                var merged = new BsonDocument();
                merged.putAll(newBaseline.document());
                overlay(merged, movedPersonal);
                after = store.save(operation+"-destination.json", movedBounds, destination, merged);
            }
            var ids = packedInstanceIds(manifest);
            // Object before/after images are written before the first world change, so a bad image refuses instead of locking.
            var oldBaseline=images.baseline();
            var rebased=new ArrayList<Map.Entry<ProvenanceService.Instance,Map<String,String>>>();
            var instances = prepared == null ? services.provenance().findAll(ids) : prepared.objects().keySet();
            if (instances.size()!=ids.size() || instances.stream().anyMatch(item -> !"PACKED".equals(item.state())
                || !owner.equals(item.owner()) || !slot.propertyId().equals(item.propertyId()) || !ids.contains(item.id())))
                throw new IllegalStateException("Your packed items changed. Type /e myplots to check them.");
            for(var item:instances) {
                var object = prepared == null ? null : prepared.objects().get(item);
                SnapshotFiles.Saved before, afterInstance;
                if (object != null) {
                    before = object.before().publishForAttempt();
                    afterInstance = object.after().publishForAttempt();
                } else {
                    var edits = readObjectEdits(store, oldBaseline, item);
                    var furnishing = furnishingImages(edits, layout, dy, movedBounds, newBaseline.document(), destination, mask);
                    before = store.saveEncoded(operation+"-"+item.id()+"-before.json", furnishing.bounds(), destination, furnishing.before()).file();
                    afterInstance = store.saveEncoded(operation+"-"+item.id()+"-after.json", furnishing.bounds(), destination, furnishing.after()).file();
                }
                var data=new HashMap<>(item.nativeData());data.put("before",before.reference());data.put("beforeHash",before.sha256());data.put("after",afterInstance.reference());data.put("afterHash",afterInstance.sha256());
                rebased.add(Map.entry(item,data));
            }
            var projection=new HubPlotRecord(oldPlot.getPlotId(),world.getName(),HubPlotFootprint.forCells(destination,groundY),owner.kind()==Owner.Kind.PLAYER?owner.id():null);
            projection.setTerrainLevel(shapedLevel);
            projection.setGuildOwnerUuid(owner.kind()==Owner.Kind.GUILD?owner.id():null);projection.setAttachedGuildUuid(owner.kind()==Owner.Kind.PLAYER?guild:null);
            if(oldPlot.getBuilding()!=null&&instances.stream().anyMatch(i->ids.contains(i.id())&&"HOUSE".equals(i.nativeData().get("kind")))){var h=oldPlot.getBuilding();var offset=layout.at(h.getAnchorX(),h.getAnchorZ());projection.setBuilding(new HubPlotBuilding(h.getBuildingId(),h.getAnchorX()+offset.dx(),h.getAnchorY()+dy,h.getAnchorZ()+offset.dz(),h.resolveRotationYaw(),List.of()));}
            for(var p:oldPlot.getProps())if(ids.contains(p.getInstanceId())){var offset=layout.at(p.getAnchorX(),p.getAnchorZ());projection.addProp(new HubPlotProp(p.getInstanceId(),p.getPropId(),p.getAnchorX()+offset.dx(),p.getAnchorY()+dy,p.getAnchorZ()+offset.dz(),p.resolveRotationYaw()));}
            var location = HousingService.ClaimLocation.ofCells(world.getName(),destination,guild==null?HousingService.ClaimScope.PUBLIC:HousingService.ClaimScope.GUILD,guild,oldPlot.hasBuilding());
            return () -> {
                if (prepared != null && world.isInThread()) throw new IllegalStateException("Restore reservation requires a worker");
                if (!placing.add(operation)) throw new IllegalStateException("Your packed plot changed. Type /e myplots to check it.");
                JournalService.Operation op;
                try { op = services.batch(() -> {
                    var journal = services.journal().find(operation).orElseThrow();
                    if (journal.state()!=JournalService.State.PACKED || !owner.equals(journal.owner())
                        || !images.manifestFile().equals(new SnapshotFiles.Saved(journal.snapshotRef(),journal.snapshotHash())))
                        throw new IllegalStateException("Your packed plot changed. Type /e myplots to check it.");
                    if (!services.provenance().findAll(ids).equals(instances))
                        throw new IllegalStateException("Your packed items changed. Type /e myplots to check them.");
                    services.housing().reserveRestore(slot.propertyId(),operation,actor,location);
                    // A lost commit reply can leave the reservation durable. Keep the verified files
                    // once all checks and writes have succeeded, before the database attempts commit.
                    if (prepared != null) prepared.retainPublishedFiles();
                    return journal;
                }); }
                catch (RuntimeException | Error failure) { placing.remove(operation); throw failure; }
                Runnable compare;
                var wrote = new java.util.concurrent.atomic.AtomicBoolean();
                try {
                    compare = PropWork.world(world, () -> {
                        if (prepared != null) {
                            var live = HexLand.view(plugin,world).orElseThrow();
                            var land = live.land();
                            var reserved = services.housing().byOperationNow(owner,operation).orElseThrow();
                            // The transaction excluded competing reservations. Ignore only this restore's own cells.
                            var otherReservations = new HashSet<>(land.reserved());
                            otherReservations.removeAll(destination.asSet());
                            var unreserved = new HexClaimRules.Land(land.lattice(),land.street(),land.owners(),land.blocked(),otherReservations);
                            if (reserved.state()!=HousingService.State.RESTORING || !reserved.propertyId().equals(slot.propertyId())
                                || !infra.equals(plugin.getInfrastructure().world(world.getName()).orElse(null))
                                || guild!=null && !services.guilds().membershipNow(actor).map(m -> guild.equals(m.guildId())).orElse(false)
                                || owner.kind()==Owner.Kind.GUILD && !services.guilds().canNow(actor,owner.id(),"housing.claim")
                                || !com.hexvane.eterniamod.pathtool.SplineRoadTool.pendingRects(world.getName()).isEmpty()
                                || !HexRelocation.check(unreserved,HexClaimCheck.kind(scope),packed,destination.cells(),anchors(live,actor,scope)).valid()
                                || !store.readGround(world,movedBounds,mask,true).sameGround(currentGround))
                                throw new IllegalStateException("The destination changed before your plot could be set down.");
                            wrote.set(true);
                            store.apply(world, after, target, prepared.writes());
                        } else {
                            wrote.set(true);
                            store.applyRestore(world, after, target, movedPersonal);
                        }
                        return store.verifyMove(world,after,target,ids);
                    });
                } catch (RuntimeException | Error failure) {
                    if (!wrote.get()) {
                        // Nothing touched the world yet, so the plot simply stays packed.
                        try { services.housing().returnRestoreToPacked(slot.propertyId(),operation); }
                        finally { placing.remove(operation); }
                        var reason = failure instanceof java.util.concurrent.CompletionException && failure.getCause()!=null ? failure.getCause() : failure;
                        throw new IllegalStateException(reason.getMessage(),failure);
                    }
                    throw restoreStopped(world,slot.propertyId(),operation,failure);
                }
                return () -> {
                    try {
                        compare.run();
                        NativePlacementTransactions.flush(world,movedBounds);
                        PropWork.world(world, () -> {
                            var manager=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
                            com.hexvane.eterniamod.production.HexRoles.restore(projection,packed,manifest.containsKey("roles")?manifest.getString("roles").getValue():null);
                            manager.addPlot(projection);
                            return manager.saveAsync();
                        }).join();
                        writePointer(store.files().resolve("baseline-"+projection.getPlotId()+".pointer"),newBaseline.file());
                        services.batch(() -> {
                            for(var entry:rebased)services.provenance().acknowledgeRestored(entry.getKey().id(),entry.getKey().revision(),slot.propertyId(),entry.getValue());
                            services.journal().advance(operation,op.revision(),JournalService.State.WORLD_APPLIED);
                            services.housing().activate(slot.propertyId(),operation);
                            return null;
                        });
                        placing.remove(operation);
                    } catch (Exception | Error failure) {
                        throw restoreStopped(world,slot.propertyId(),operation,failure);
                    }
                };
            };
        }catch(Throwable failure){
            if (failure instanceof GroundChanged changed) throw changed;
            if (failure instanceof NativeSnapshotStore.StorageBusy busy) throw busy;
            throw new IllegalStateException("Packed plot remains safe: "+failure.getMessage(),failure);
        }
    }
    /** Locks a set down that stopped partway, then puts it straight back to packed when this thread may wait for that. */
    private IllegalStateException restoreStopped(World world, UUID propertyId, UUID operation, Throwable failure) {
        try { NativePlacementTransactions.lock(plugin,operation); }
        finally { placing.remove(operation); }
        if (!world.isInThread()) try {
            if (returnToPacked(world,propertyId)) return new IllegalStateException("The plot is packed again after its set down stopped",failure);
        } catch (Exception stillStuck) {
            plugin.getLogger().atWarning().withCause(stillStuck).log("Plot %s could not be put back to packed yet",propertyId);
        }
        return new IllegalStateException("Restore locked for recovery; destination snapshot retained",failure);
    }

    /**
     * Storage worker. Ends a set down that stopped partway: takes back whatever part of the plot reached the world and
     * leaves the plot packed, with everything in it, so its owner can place it again. The packed copy is never touched
     * until a set down completes, so nothing is lost. A set down still running is left alone. False when there was
     * nothing to end.
     */
    public boolean returnToPacked(World world, UUID propertyId) throws IOException {
        if (world.isInThread()) throw new IllegalStateException("Ending a set down needs a storage worker");
        synchronized (returning) { return endSetDown(world, propertyId); }
    }

    private boolean endSetDown(World world, UUID propertyId) throws IOException {
        var services = plugin.getServices();
        var property = services.housing().property(propertyId).orElseThrow();
        var slot = property.slot();
        if (slot.state() != HousingService.State.RESTORING || property.location() == null || !world.getName().equals(property.location().worldId())) return false;
        UUID operation = slot.operationId();
        if (placing.contains(operation)) return false;
        var store = snapshots();
        var ids = packedInstanceIds(readPackedImages(operation).manifest());
        var items = services.provenance().findAll(ids);
        if (items.size() != ids.size() || items.stream().anyMatch(item -> !"PACKED".equals(item.state())))
            throw new IllegalStateException("Some of its belongings are no longer packed");
        // Both pictures of the destination are kept from before the set down could start. Without them it never did.
        var before = store.files().newest(operation.toString(), "-destination-baseline.json");
        if (before != null) {
            var ground = store.load(before);
            var placed = store.load(store.files().existing(before.reference().replace("-destination-baseline.json", "-destination.json")));
            var b = ground.bounds();
            var mask = ground.mask();
            var area = new PlotRect(b.minX(),b.minZ(),b.maxX()-b.minX(),b.maxZ()-b.minZ());
            var lease = holdPlotChunks(world, area, b);
            try {
                loadPlotSections(world, area, b);
                var now = index(com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, 
                    () -> store.readGround(world, b, mask)).get().getArray("blocks"));
                // Only blocks the set down itself wrote go back; anything built there since is left alone.
                var ours = difference(placed.document(), ground.document());
                var written = new BsonArray();
                for (var value : ours.getArray("blocks")) {
                    var there = now.get(key(value.asDocument()));
                    if (there instanceof BsonDocument live && Objects.equals(live.get("name"), value.asDocument().get("name"))
                        && Objects.equals(live.get("rotation"), value.asDocument().get("rotation"))) written.add(value);
                }
                ours.put("blocks", written);
                ours.put("fluids", new BsonArray());
                var writes = NativeSnapshotStore.restoreBlocks(ground.document(), ours);
                com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world, () -> {
                    removeEntities(world, b, mask, ids);
                    if (!written.isEmpty()) store.apply(world, ground, b.origin(), writes);
                    return null;
                });
                NativePlacementTransactions.flush(world, b);
            } finally { lease.release(); }
        }
        PropWork.world(world, () -> {
            var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
            if (manager.getPlot(propertyId) != null) manager.removePlot(propertyId);
            return manager.saveAsync();
        }).join();
        services.housing().returnRestoreToPacked(propertyId, operation);
        plugin.getLogger().atInfo().log("Plot %s in %s did not finish being set down. It is packed again.", propertyId, world.getName());
        return true;
    }

    private static boolean overlaps(NativeSnapshotStore.Bounds a,NativeSnapshotStore.Bounds b){return a.minX()<b.maxX()&&b.minX()<a.maxX()&&a.minY()<b.maxY()&&b.minY()<a.maxY()&&a.minZ()<b.maxZ()&&b.minZ()<a.maxZ();}
    /** Retain metadata and field order without copying large tables that the caller replaces. */
    private static BsonDocument copyWithoutCells(BsonDocument source) {
        var metadata = new BsonDocument();
        source.forEach((field,value) -> metadata.put(field,
            field.equals("blocks") || field.equals("fluids") ? new BsonArray() : value));
        return metadata.clone();
    }

    static BsonDocument difference(BsonDocument current,BsonDocument baseline) {
        var original=index(baseline.getArray("blocks"));
        var oldFluids=index(baseline.getArray("fluids",new BsonArray()));
        var newFluids=index(current.getArray("fluids",new BsonArray()));
        var changed=new BsonArray();
        var changedFluids=new BsonArray();
        for(var value:current.getArray("blocks")){
            var block=value.asDocument();
            String cell=key(block);
            var fluid=newFluids.get(cell);
            if(!block.equals(original.get(cell)) || !Objects.equals(oldFluids.get(cell),fluid)){
                changed.add(block);
                if(fluid!=null)changedFluids.add(fluid);
            }
        }
        var result=copyWithoutCells(current);
        result.put("blocks",changed);
        result.put("fluids",changedFluids);
        return result;
    }

    static BsonDocument onlyCapturedCells(BsonDocument source,BsonDocument mask) {
        var keys=index(mask.getArray("blocks")).keySet();
        var result=copyWithoutCells(source);
        for(String type:List.of("blocks","fluids")){
            var selected=new BsonArray();
            for(var value:source.getArray(type,new BsonArray()))
                if(keys.contains(key(value.asDocument())))selected.add(value);
            result.put(type,selected);
        }
        return result;
    }
    static void requireSameBlocks(BsonDocument actual,BsonDocument expected,BsonDocument mask){requireSameBlocks(actual,expected,mask,null);}
    /**
     * Refuses when a block an object placed was replaced since. A block switching between its own states (a door
     * opened, a fireplace lit, a crop grown, stairs turning a corner) is the same block, not an edit. {@code where}
     * (the snapshot's bounds) turns the refusal into a world position the player can find.
     */
    static void requireSameBlocks(BsonDocument actual,BsonDocument expected,BsonDocument mask,NativeSnapshotStore.Bounds where){
        var current=index(actual.getArray("blocks"));var prior=index(expected.getArray("blocks"));
        for(var value:mask.getArray("blocks")){
            String k=key(value.asDocument());var a=current.get(k);var e=prior.get(k);
            if(a!=null&&e!=null&&sameBlock(a.asDocument(),e.asDocument()))continue;
            var cell=value.asDocument();int x=cell.getInt32("x").getValue(),y=cell.getInt32("y").getValue(),z=cell.getInt32("z").getValue();
            if(where!=null){x+=where.minX();y+=where.minY();z+=where.minZ();}
            String now=a==null?"nothing":a.asDocument().getString("name",new BsonString("?")).getValue(),was=e==null?"nothing":e.asDocument().getString("name",new BsonString("?")).getValue();
            throw new ObjectEdited(x,y,z,where!=null,was,now);
        }
    }
    /** A placed block was replaced; the message tells the player where. */
    public static final class ObjectEdited extends IllegalStateException {
        public final int x,y,z;public final String placed,now;
        ObjectEdited(int x,int y,int z,boolean inWorld,String placed,String now){super(inWorld
            ?"A block of this was changed after it was placed, at "+x+" "+y+" "+z+". Put the original block back there and try again."
            :"A block of this was changed after it was placed. Put the original block back and try again.");this.x=x;this.y=y;this.z=z;this.placed=placed;this.now=now;}
        /** For the server log: where, and what was placed against what stands there now. */
        public String detail(){return "at "+x+" "+y+" "+z+": placed "+placed+", now "+now;}
    }
    static boolean sameBlock(BsonDocument a,BsonDocument e){
        a=a.clone();e=e.clone();for(var d:List.of(a,e)){d.remove("components");d.remove("support");}
        if(a.equals(e))return true;
        String an=a.getString("name",new BsonString("")).getValue(),en=e.getString("name",new BsonString("")).getValue();
        if(an.equals(en)||!baseBlock(an).equals(baseBlock(en)))return false;
        // States of one block: the name and possibly the turn change (a stair corner), never the filler cell.
        return a.getInt32("filler",new BsonInt32(0)).equals(e.getInt32("filler",new BsonInt32(0)));
    }
    /** The block a state belongs to: "*Door_State_Definitions_Open" is a state of "Door". */
    static String baseBlock(String name){
        if(name.startsWith("*")){int i=name.indexOf("_State_Definitions_");if(i>1)return name.substring(1,i);}
        return name;
    }
    static void requireEmptyGuildContainers(BsonDocument snapshot) {
        if (NativePlacementTransactions.holdsItems(snapshot))
            throw new IllegalStateException("Guild container has items without individual ownership provenance; segregate them before returning the property");
    }
    static BsonDocument translateElevation(BsonDocument source,int dy,int minY,int maxY){var result=source.clone();for(String type:List.of("blocks","fluids"))for(var value:result.getArray(type,new BsonArray())){var cell=value.asDocument();int y=Math.addExact(cell.getInt32("y").getValue(),dy);if(y<minY||y>=maxY)throw new IllegalStateException("Moved content would cross the world height limit");cell.put("y",new BsonInt32(y));}if(result.containsKey("entities")){var entities=new BsonArray();for(var value:result.getArray("entities")){var holder=com.hypixel.hytale.server.core.universe.world.storage.EntityStore.REGISTRY.deserialize(value.asDocument());var p=holder.getComponent(com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType()).getPosition();p.y+=dy;if(p.y<minY||p.y>=maxY)throw new IllegalStateException("Moved entity would cross the world height limit");entities.add(com.hypixel.hytale.server.core.universe.world.storage.EntityStore.REGISTRY.serialize(holder));}result.put("entities",entities);}return result;}
    static void overlay(BsonDocument base,BsonDocument overlay){var cells=index(base.getArray("blocks"));var fluids=index(base.getArray("fluids",new BsonArray()));for(var v:overlay.getArray("blocks")){var d=v.asDocument();cells.put(key(d),d);fluids.remove(key(d));}for(var v:overlay.getArray("fluids",new BsonArray())){var d=v.asDocument();fluids.put(key(d),d);}base.put("blocks",new BsonArray(new ArrayList<>(cells.values())));base.put("fluids",new BsonArray(new ArrayList<>(fluids.values())));if(overlay.containsKey("entities"))base.put("entities",overlay.getArray("entities"));else base.remove("entities");}
    private static Map<String,BsonValue> index(BsonArray cells){Map<String,BsonValue> map=new TreeMap<>();for(var v:cells)map.put(key(v.asDocument()),v);return map;}
    private static String key(BsonDocument d){return d.getInt32("x").getValue()+","+d.getInt32("y").getValue()+","+d.getInt32("z").getValue();}
    private static BsonDocument boundsIn(NativeSnapshotStore.Snapshot full,NativeSnapshotStore.Bounds region) {
        return boundsIn(full.bounds(), full.document(), region);
    }
    private static BsonDocument boundsIn(NativeSnapshotStore.Bounds bounds, BsonDocument document, NativeSnapshotStore.Bounds region) {
        var result=copyWithoutCells(document);
        for(String type:List.of("blocks","fluids")){
            var selected=new BsonArray();
            for(var value:document.getArray(type,new BsonArray())){
                var cell=value.asDocument();
                int x=bounds.minX()+cell.getInt32("x").getValue();
                int y=bounds.minY()+cell.getInt32("y").getValue();
                int z=bounds.minZ()+cell.getInt32("z").getValue();
                if(!region.contains(x,y,z))continue;
                var moved=cell.clone();
                moved.put("x",new BsonInt32(x-region.minX()));
                moved.put("y",new BsonInt32(y-region.minY()));
                moved.put("z",new BsonInt32(z-region.minZ()));
                selected.add(moved);
            }
            result.put(type,selected);
        }
        if(result.containsKey("entities")){
            var selected=new BsonArray();
            var registry=com.hypixel.hytale.server.core.universe.world.storage.EntityStore.REGISTRY;
            for(var entity:result.getArray("entities")){
                var holder=registry.deserialize(entity.asDocument());
                var position=holder.getComponent(com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType()).getPosition();
                double x=bounds.minX()+position.x,y=bounds.minY()+position.y,z=bounds.minZ()+position.z;
                if(!region.contains(x,y,z))continue;
                position.set(x-region.minX(),y-region.minY(),z-region.minZ());
                selected.add(registry.serialize(holder));
            }
            if(selected.isEmpty())result.remove("entities");
            else result.put("entities",selected);
        }
        return result;
    }
    private static void replaceRegion(BsonDocument full,NativeSnapshotStore.Bounds bounds,NativeSnapshotStore.Snapshot replacement){
        var shifted=replacement.document().clone();
        for(String type:List.of("blocks","fluids"))for(var v:shifted.getArray(type,new BsonArray())){var d=v.asDocument();d.put("x",new BsonInt32(d.getInt32("x").getValue()+replacement.bounds().minX()-bounds.minX()));d.put("y",new BsonInt32(d.getInt32("y").getValue()+replacement.bounds().minY()-bounds.minY()));d.put("z",new BsonInt32(d.getInt32("z").getValue()+replacement.bounds().minZ()-bounds.minZ()));}
        // Cell restoration must not erase unrelated player entities; the caller removes the exact guild instance separately.
        var retainedEntities=full.get("entities");overlay(full,shifted);if(retainedEntities!=null)full.put("entities",retainedEntities);
    }
    private static void removeEntities(World world,NativeSnapshotStore.Bounds b,ColumnMask mask,Set<UUID> known){var store=world.getEntityStore().getStore();for(var ref:NativeSnapshotStore.entities(world,b,mask)){var link=store.getComponent(ref,EterniaPlacedInstance.getComponentType());if(link==null||!known.contains(link.getInstanceId()))continue;NativeDecorativeEntities.remove(world,ref);}}
    public static String reference(SnapshotFiles.Saved file){return file.reference()+"#"+file.sha256();}
    public static SnapshotFiles.Saved parseReference(String value){int split=value.lastIndexOf('#');if(split<1)throw new IllegalArgumentException("Snapshot reference needs SHA-256");return new SnapshotFiles.Saved(value.substring(0,split),value.substring(split+1));}
    private static NativeSnapshotStore.Snapshot loadPointer(NativeSnapshotStore store,Path file)throws IOException{return store.load(parseReference(Files.readString(file)));}
    private static void writePointer(Path path,SnapshotFiles.Saved saved)throws IOException{var temp=path.resolveSibling(path.getFileName()+".pending");byte[] data=reference(saved).getBytes(StandardCharsets.UTF_8);try(var channel=FileChannel.open(temp,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE)){var bytes=ByteBuffer.wrap(data);while(bytes.hasRemaining())channel.write(bytes);channel.force(true);}Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
}

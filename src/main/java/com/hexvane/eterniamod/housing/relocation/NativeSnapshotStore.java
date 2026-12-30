package com.hexvane.eterniamod.housing.relocation;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hub.EterniaPlacedInstance;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.fluid.Fluid;
import com.hypixel.hytale.server.core.blocktype.component.BlockPhysics;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.prefab.config.SelectionPrefabSerializer;
import com.hypixel.hytale.server.core.prefab.selection.standard.BlockSelection;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockComponentSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.bson.*;
import org.joml.Vector3i;

/** World-thread-only native adapter. Strict component round trips reject lossy snapshots before mutation. */
public final class NativeSnapshotStore {
    private static final WorkerPools.Key<ExecutorService> MOVE_CHECKS = new WorkerPools.Key<>(
        "Plot move verification", WorkerPools.Phase.STORAGE, () -> new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>(),
            Thread.ofPlatform().daemon().name("eternia-plot-verification").factory()));
    /** Top of every plot and snapshot, exclusive. Saved baselines carry this bound, so it is this mod's own rule;
     * Hytale 0.7.0 no longer has a fixed world height to read it from. A missing section is still refused cell by cell. */
    /**
     * Eternia's build band. Its worlds use column generators, whose sections span y 0 to 319; Update 8 can also make
     * unbounded (cubic) worlds, which the snapshot code refuses. So Eternia never builds, scans or searches outside it.
     */
    public static final int MIN_Y=0;
    public static final int MAX_Y=320;
    public record Bounds(int minX,int minY,int minZ,int maxX,int maxY,int maxZ,long maskedColumns) {
        public Bounds(int minX,int minY,int minZ,int maxX,int maxY,int maxZ) {
            this(minX,minY,minZ,maxX,maxY,maxZ,0);
        }
        public Bounds {
            long width=(long)maxX-minX, depth=(long)maxZ-minZ, height=(long)maxY-minY;
            // Capture scans the horizontal envelope but reads height only for selected columns.
            if(width<=0 || depth<=0 || height<=0 || width>3_000_000L/depth)
                throw new IllegalArgumentException("Invalid or oversized snapshot bounds");
            long columns=width*depth;
            if(columns<=3_000_000L/height) maskedColumns=0;
            else if(maskedColumns<=0 || maskedColumns>columns || maskedColumns>6_000_000L/height)
                throw new IllegalArgumentException("Invalid or oversized snapshot bounds");
        }
        public static Bounds forCells(com.hexvane.eterniamod.hexplots.PlotCells cells,int bottom,int top) {
            var box=cells.bounds();
            var grid=cells.lattice();
            long columns=(long)cells.size()*grid.cellWidth()*grid.rowPitch();
            return new Bounds(box.x(),bottom,box.z(),box.endX(),top,box.endZ(),columns);
        }
        Bounds at(Vector3i destination) {
            return new Bounds(destination.x,destination.y,destination.z,
                Math.toIntExact((long)destination.x+maxX-minX),Math.toIntExact((long)destination.y+maxY-minY),
                Math.toIntExact((long)destination.z+maxZ-minZ),maskedColumns);
        }
        public boolean contains(double x,double y,double z){return x>=minX&&x<maxX&&y>=minY&&y<maxY&&z>=minZ&&z<maxZ;}
        public Vector3i origin(){return new Vector3i(minX,minY,minZ);}
    }
    /** {@code cells}: the hex plot cells this snapshot was cut to (world frame of {@code bounds}), or null for a whole box. */
    public record Snapshot(SnapshotFiles.Saved file,Bounds bounds,BsonDocument document,com.hexvane.eterniamod.hexplots.PlotCells cells) {
        public Snapshot(SnapshotFiles.Saved file,Bounds bounds,BsonDocument document){this(file,bounds,document,null);}
        /** Columns this snapshot covers in its own frame. */
        public ColumnMask mask(){return ColumnMask.of(cells);}
    }
    /** The world is writing an affected chunk, section or entity to disk; the same capture can be tried again later. */
    /** The land was put away between loading and reading it. Load it again and retry. */
    public static final class LandNotLoaded extends IllegalStateException { LandNotLoaded(String message) { super(message); } }
    public static final class StorageBusy extends IllegalStateException {StorageBusy(String message){super(message);}}
    private final SnapshotFiles files;
    public NativeSnapshotStore(Path directory){files=new SnapshotFiles(directory);}
    public SnapshotFiles files(){return files;}

    public BsonDocument capture(World world,Bounds bounds,Set<UUID> allowedInstances,boolean captureEntities,boolean rejectPlayers) {
        return capture(world,bounds,ColumnMask.ALL,allowedInstances,captureEntities,rejectPlayers);
    }
    /** Captures only the columns inside {@code mask}; columns outside it (a neighbour's corner of a hex box) are never read. */
    public BsonDocument capture(World world,Bounds bounds,ColumnMask mask,Set<UUID> allowedInstances,boolean captureEntities,boolean rejectPlayers) {
        long started=System.nanoTime();
        try{return encode(readSelection(world,bounds,mask,allowedInstances,captureEntities,rejectPlayers));}
        finally{timing("read",bounds,started);}
    }
    /** Logs how long a snapshot step took on a big box, so slow housing steps can be found. */
    static void timing(String step,Bounds bounds,long started){
        long ms=(System.nanoTime()-started)/1_000_000;
        if(ms>=50)EterniaModPlugin.get().getLogger().atInfo().log("Plot snapshot %s took %d ms (box %d x %d x %d)",step,ms,bounds.maxX()-bounds.minX(),bounds.maxY()-bounds.minY(),bounds.maxZ()-bounds.minZ());
        if(ms>=50)com.hexvane.eterniamod.perf.PerfLog.task("Plot snapshot "+step,ms);
    }
    /** Copies the baseline on its owning thread. The writer can then encode those detached blocks and holders. */
    GroundCapture readGround(World world, Bounds bounds, ColumnMask mask) {
        return readGround(world, bounds, mask, false);
    }
    GroundCapture readGround(World world, Bounds bounds, ColumnMask mask, boolean rejectPlayers) {
        long started = System.nanoTime();
        try {
            var selection = readSelection(world, bounds, mask, Set.of(), true, rejectPlayers);
            return new GroundCapture(selection);
        } finally {
            timing("read ground", bounds, started);
        }
    }
    GroundCapture readPackedProperty(World world, Bounds bounds, ColumnMask mask, Set<UUID> instances) {
        return readObject(world,bounds,mask,instances,true);
    }

    GroundCapture readObject(World world,Bounds bounds,ColumnMask mask,Set<UUID> instances,boolean rejectPlayers) {
        wakeFurnishings(world,bounds);
        return new GroundCapture(readSelection(world,bounds,mask,instances,true,rejectPlayers));
    }

    static void wakeFurnishings(World world, Bounds bounds) {
        var chunks = world.getChunkStore().getStore();
        for (int cx=ChunkUtil.chunkCoordinate(bounds.minX()); cx<=ChunkUtil.chunkCoordinate(bounds.maxX()-1); cx++)
            for (int cz=ChunkUtil.chunkCoordinate(bounds.minZ()); cz<=ChunkUtil.chunkCoordinate(bounds.maxZ()-1); cz++)
                for (int cy=ChunkUtil.chunkCoordinate(bounds.minY()); cy<=ChunkUtil.chunkCoordinate(bounds.maxY()-1); cy++) {
                    var ref = ChunkSectionBlockUtil.sectionRefAt(world,ChunkUtil.minBlock(cx),ChunkUtil.minBlock(cy),ChunkUtil.minBlock(cz));
                    if (ref == null) continue;
                    var section = chunks.getComponent(ref,com.hypixel.hytale.server.core.universe.world.chunk.section.EntitySection.getComponentType());
                    if (section != null && !section.getEntityHolders().isEmpty()) {
                        // Wake parked furnishings before enumerating occupants, including when nobody is near the plot.
                        chunks.tryRemoveComponent(ref,ChunkStore.REGISTRY.getNonTickingComponentType());
                        if (!section.getEntityHolders().isEmpty()) throw new StorageBusy("Waiting for the plot furnishings to load");
                    }
                }
    }

    record GroundCapture(BlockSelection selection) implements java.util.function.Supplier<BsonDocument> {
        public BsonDocument get() { return encode(selection); }

        boolean sameProperty(GroundCapture previous) {
            if (!sameGround(previous) || selection.getEntityCount() != previous.selection.getEntityCount()) return false;
            // Compare by persistent identity: entities at the same position can be enumerated in either order.
            var originals = new HashMap<UUID,BsonDocument>();
            previous.selection.forEachEntity(holder -> originals.put(
                holder.getComponent(com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType()).getUuid(),
                EntityStore.REGISTRY.serialize(holder)));
            boolean[] equal = {true};
            selection.forEachEntity(holder -> {
                UUID id = holder.getComponent(com.hypixel.hytale.server.core.entity.UUIDComponent.getComponentType()).getUuid();
                if (!EntityStore.REGISTRY.serialize(holder).equals(originals.remove(id))) equal[0] = false;
            });
            return equal[0] && originals.isEmpty();
        }

        // Ground reads share the same origin and anchor and omit entities and tints. A holder can
        // contain arbitrary component data, so compare its complete serialized contents.
        /** Campfires and furnaces save the time they last ticked, so it differs on every read even when nobody touched them. */
        static BsonDocument withoutClock(BsonDocument block) {
            var components = block.isDocument("Components") ? block.getDocument("Components") : block;
            if (components.isDocument("ProcessingBenchBlock")) components.getDocument("ProcessingBenchBlock").remove("LastTickGameTime");
            return block;
        }

        /** Plain description of what differs from {@code previous}: how many of each kind, with a few places. For the log. */
        String changes(GroundCapture previous) {
            var old = previous.selection;
            var kinds = new TreeMap<String,Integer>();
            var places = new ArrayList<String>();
            int ox = old.getX(), oy = old.getY(), oz = old.getZ();
            java.util.function.BiConsumer<String,String> note = (kind, where) -> {
                if (kinds.merge(kind, 1, Integer::sum) <= 3 && places.size() < 12) places.add(where);
            };
            selection.compare((x, y, z, block) -> {
                var prior = old.getBlockHolderAtWorldPos(ox + x, oy + y, oz + z);
                String at = " at " + (ox + x) + " " + (oy + y) + " " + (oz + z);
                if (prior == null) { note.accept("new block", name(block.blockId()) + at); return true; }
                if (block.blockId() != prior.blockId()) note.accept("block", name(prior.blockId()) + " to " + name(block.blockId()) + at);
                else if (block.rotation() != prior.rotation() || block.filler() != prior.filler()) note.accept("rotation", name(block.blockId()) + at);
                else if (block.supportValue() != prior.supportValue())
                    note.accept("support", name(block.blockId()) + " " + prior.supportValue() + " to " + block.supportValue() + at);
                var now = block.holder() == null ? null : withoutClock(ChunkStore.REGISTRY.serialize(block.holder()));
                var then = prior.holder() == null ? null : withoutClock(ChunkStore.REGISTRY.serialize(prior.holder()));
                if (!Objects.equals(now, then)) note.accept("block data", name(block.blockId()) + " " + then + " to " + now + at);
                return true;
            });
            selection.forEachFluid((x, y, z, fluid, level) -> {
                int was = old.getFluidAtWorldPos(ox + x, oy + y, oz + z), had = old.getFluidLevelAtWorldPos(ox + x, oy + y, oz + z);
                if (was != fluid || had != level) note.accept("fluid", "fluid " + was + ":" + had + " to " + fluid + ":" + level
                    + " at " + (ox + x) + " " + (oy + y) + " " + (oz + z));
            });
            if (selection.getFluidCount() != old.getFluidCount()) kinds.put("fluid count " + old.getFluidCount() + " to " + selection.getFluidCount(), 1);
            if (selection.getEntityCount() != old.getEntityCount()) kinds.put("decorations " + old.getEntityCount() + " to " + selection.getEntityCount(), 1);
            return kinds + " " + places;
        }
        private static String name(int block) {
            var type = BlockType.getAssetMap().getAsset(block);
            return type == null ? "block " + block : type.getId();
        }

        /** Covered grass turns to dirt, and dirt beside grass turns to grass, all the time and with nobody near. */
        static boolean turnsByItself(String block) {
            return block.startsWith("Soil_Grass") || block.startsWith("Soil_Dirt") || block.startsWith("Soil_Leaves");
        }

        /** Whether the ground is as it was, apart from grass and dirt turning into each other. */
        boolean sameGround(GroundCapture previous) {
            var old = previous.selection;
            if (selection.getX() != old.getX() || selection.getY() != old.getY() || selection.getZ() != old.getZ()
                || selection.getBlockCount() != old.getBlockCount() || selection.getFluidCount() != old.getFluidCount())
                return false;
            int ox = old.getX(), oy = old.getY(), oz = old.getZ();
            if (!selection.compare((x, y, z, block) -> {
                var prior = old.getBlockHolderAtWorldPos(ox + x, oy + y, oz + z);
                if (block.holder() == null) return block.equals(prior) || prior != null && prior.holder() == null
                    && block.rotation() == prior.rotation() && block.filler() == prior.filler() && turnsByItself(name(block.blockId())) && turnsByItself(name(prior.blockId()));
                return prior != null && prior.holder() != null && block.blockId() == prior.blockId()
                    && block.rotation() == prior.rotation() && block.filler() == prior.filler() && block.supportValue() == prior.supportValue()
                    && withoutClock(ChunkStore.REGISTRY.serialize(block.holder())).equals(withoutClock(ChunkStore.REGISTRY.serialize(prior.holder())));
            })) return false;
            boolean[] same = {true};
            selection.forEachFluid((x, y, z, fluid, level) -> {
                if (old.getFluidAtWorldPos(ox + x, oy + y, oz + z) != fluid ||
                    old.getFluidLevelAtWorldPos(ox + x, oy + y, oz + z) != level) same[0] = false;
            });
            return same[0];
        }
    }

    private BlockSelection readSelection(World world,Bounds bounds,ColumnMask mask,Set<UUID> allowedInstances,boolean captureEntities,boolean rejectPlayers) {
        world.getEntityStore().getStore().assertThread();
        if(world.getChunkStore().supportsCubicSections()||bounds.minY()<MIN_Y||bounds.maxY()>MAX_Y) throw new IllegalStateException("Cubic or out-of-band sections need a dedicated snapshot adapter");
        var occupants=captureEntities?entities(world,bounds,mask):List.<Ref<EntityStore>>of();
        var entityStore=world.getEntityStore().getStore();
        if(rejectPlayers)for(var occupant:occupants){
            if(entityStore.getComponent(occupant,Player.getComponentType())!=null)
                throw new IllegalStateException("Everyone must step outside the selected area. Then try again.");
        }
        BlockSelection selection=new BlockSelection();selection.setPosition(bounds.minX(),bounds.minY(),bounds.minZ());selection.setAnchor(0,0,0);
        selection.beginHolderInterning();
        for(int x=bounds.minX();x<bounds.maxX();x++)for(int z=bounds.minZ();z<bounds.maxZ();z++) {
            if(!mask.contains(x,z)||EterniaModPlugin.get().getInfrastructure().protectedColumn(world.getName(),x,z)) continue;
            var chunk=ChunkSectionBlockUtil.worldChunkIfInMemory(world,x,z);
            if(chunk==null) throw new LandNotLoaded("Every affected chunk must be loaded");
            if(chunk.isSaving())throw new StorageBusy("Affected chunk storage is in flight; retry after it completes");
            for(int bottom=bounds.minY();bottom<bounds.maxY();) {
                int top=Math.min(bounds.maxY(), (Math.floorDiv(bottom,ChunkUtil.SIZE)+1)*ChunkUtil.SIZE);
                var section=ChunkSectionBlockUtil.sectionRefAt(world,x,bottom,z);
                if(section==null) throw new LandNotLoaded("Every affected vertical section must be loaded");
                requireStorageIdle(world,section,captureEntities);
                var store=world.getChunkStore().getStore();
                var blocks=store.getComponent(section,BlockSection.getComponentType());
                if(blocks==null)throw new IllegalStateException("Loaded section has no block data");
                var fluids=store.getComponent(section,FluidSection.getComponentType());
                var components=store.getComponent(section,BlockComponentSection.getComponentType());
                var physics=store.getComponent(section,BlockPhysics.getComponentType());
                for(int y=bottom;y<top;y++) {
                    int blockId=blocks.get(x,y,z),fluidId=fluids==null?Fluid.EMPTY_ID:fluids.getFluidId(x,y,z);
                    if(BlockType.getAssetMap().getAsset(blockId)==null||fluidId>0&&Fluid.getAssetMap().getAsset(fluidId)==null) throw new IllegalStateException("Unknown native block/fluid asset");
                    Holder<ChunkStore> holder=ChunkSectionBlockUtil.copyBlockEntityHolder(components,x,y,z);
                    if(holder!=null) {
                        // Native BlockEntity.setBlockEntity always reconstructs this location/ref cache at the destination.
                        holder.tryRemoveComponent(BlockModule.BlockStateInfo.getComponentType());
                        assertLossless(holder,ChunkStore.REGISTRY);
                    }
                    selection.addBlockAtWorldPos(x,y,z,blockId,blocks.getRotationIndex(x,y,z),blocks.getFiller(x,y,z),physics==null?BlockPhysics.NULL_SUPPORT:physics.get(x,y,z),holder);
                    if(fluidId>0)selection.addFluidAtWorldPos(x,y,z,fluidId,fluids.getFluidLevel(x,y,z));
                }
                bottom=top;
            }
        }
        selection.endHolderInterning();
        for(var ref:occupants) {
            var store=entityStore;
            if(store.getComponent(ref,Player.getComponentType())!=null)continue;
            // Packing Wand highlights are temporary copies, never part of a plot.
            if(store.getComponent(ref,com.hexvane.eterniamod.placement.PropPackHighlight.Ghost.getComponentType())!=null)continue;
            var link=store.getComponent(ref,EterniaPlacedInstance.getComponentType());
            // Creatures, dropped items and anything else that is not one of this plot's decorations stay where they are.
            if(link==null||!allowedInstances.contains(link.getInstanceId()))continue;
            var dirty=store.getComponent(ref,com.hypixel.hytale.server.core.entity.Dirty.getComponentType());if(dirty!=null&&dirty.isSaving())throw new StorageBusy("Decorative entity storage is in flight; retry after it completes");
            Holder<EntityStore> holder=NativeDecorativeEntities.capture(store.copyEntity(ref));selection.addEntityFromWorld(holder);
        }
        selection.sortEntitiesByPosition();
        return selection;
    }
    private static BsonDocument encode(BlockSelection selection) {
        return canonicalEmptyFluids(SelectionPrefabSerializer.serialize(selection));
    }
    public Snapshot save(String name,Bounds bounds,BsonDocument document) throws IOException {return save(name,bounds,null,document);}
    /** Saves a snapshot cut to hex {@code cells} (null: the whole box). Content outside the cells is refused, never saved. */
    public Snapshot save(String name,Bounds bounds,com.hexvane.eterniamod.hexplots.PlotCells cells,BsonDocument document) throws IOException {
        long started=System.nanoTime();
        try{return saveTimed(name,bounds,cells,document);}finally{timing("save",bounds,started);}
    }
    private Snapshot saveTimed(String name,Bounds bounds,com.hexvane.eterniamod.hexplots.PlotCells cells,BsonDocument document) throws IOException {
        var encoded=encodeSnapshot(bounds,cells,document);
        return saveEncoded(name,bounds,cells,encoded);
    }
    Snapshot saveEncoded(String name,Bounds bounds,com.hexvane.eterniamod.hexplots.PlotCells cells,EncodedSnapshot encoded) throws IOException {
        return new Snapshot(files.write(name,encoded.bytes()),bounds,encoded.document(),cells);
    }
    record EncodedSnapshot(BsonDocument document,byte[] bytes) {}
    static EncodedSnapshot encodeSnapshot(Bounds bounds,com.hexvane.eterniamod.hexplots.PlotCells cells,BsonDocument document) {
        document=canonicalEmptyFluids(SelectionPrefabSerializer.serialize(SelectionPrefabSerializer.deserialize(document)));
        HexRelocation.requireInside(document,ColumnMask.of(cells),bounds.minX(),bounds.minZ());
        var envelope=new BsonDocument("format",new BsonString("eternia-native-snapshot-1"));
        envelope.put("bounds",new BsonArray(List.of(new BsonInt32(bounds.minX()),new BsonInt32(bounds.minY()),new BsonInt32(bounds.minZ()),new BsonInt32(bounds.maxX()),new BsonInt32(bounds.maxY()),new BsonInt32(bounds.maxZ()))));
        // Optional cell mask: rectangle snapshots and every snapshot saved before hex plots have no "cells". The hash covers it.
        if(cells!=null)envelope.put("cells",new BsonDocument("lattice",new BsonString(cells.latticeId())).append("cells",new BsonString(cells.text())));
        envelope.put("clearFluidAtEveryBlock",BsonBoolean.TRUE);envelope.put("prefab",document);
        return new EncodedSnapshot(document,envelope.toJson().getBytes(StandardCharsets.UTF_8));
    }
    public Snapshot load(SnapshotFiles.Saved file) throws IOException {
        long started=System.nanoTime();
        var loaded=loadTimed(file);
        timing("load",loaded.bounds(),started);
        return loaded;
    }
    private Snapshot loadTimed(SnapshotFiles.Saved file) throws IOException {
        var envelope=BsonDocument.parse(new String(files.read(file),StandardCharsets.UTF_8));
        if(!envelope.getString("format").getValue().equals("eternia-native-snapshot-1")||!envelope.getBoolean("clearFluidAtEveryBlock").getValue())throw new IOException("Unsupported snapshot format");
        var b=envelope.getArray("bounds");
        var cells=readCells(envelope);
        int x=b.get(0).asInt32().getValue(), y=b.get(1).asInt32().getValue(), z=b.get(2).asInt32().getValue();
        int endX=b.get(3).asInt32().getValue(), endY=b.get(4).asInt32().getValue(), endZ=b.get(5).asInt32().getValue();
        var box=cells==null?null:cells.bounds();
        var bounds=box!=null && x==box.x() && z==box.z() && endX==box.endX() && endZ==box.endZ()
            ? Bounds.forCells(cells,y,endY) : new Bounds(x,y,z,endX,endY,endZ);
        var document=canonicalEmptyFluids(envelope.getDocument("prefab"));
        try{HexRelocation.requireInside(document,ColumnMask.of(cells),bounds.minX(),bounds.minZ());}catch(IllegalStateException outside){throw new IOException("Snapshot content lies outside its saved hexagons",outside);}
        return new Snapshot(file,bounds,document,cells);
    }
    /** The optional saved cell mask of a snapshot envelope; an unreadable mask fails loudly rather than widening to the box. */
    static com.hexvane.eterniamod.hexplots.PlotCells readCells(BsonDocument envelope) throws IOException {
        if(!envelope.containsKey("cells"))return null;
        try{var c=envelope.getDocument("cells");return com.hexvane.eterniamod.hexplots.PlotCells.parse(c.getString("lattice").getValue(),c.getString("cells").getValue());}
        catch(RuntimeException corrupt){throw new IOException("Snapshot hexagon mask is unreadable",corrupt);}
    }
    public void apply(World world,Snapshot snapshot,Vector3i destination) {
        apply(world, snapshot, destination, snapshot.document());
    }

    /** During restore the destination was just captured on this world tick. Only the packed edits need applying. */
    void applyRestore(World world, Snapshot snapshot, Vector3i destination, BsonDocument edits) {
        apply(world, snapshot, destination, restoreBlocks(snapshot.document(), edits));
    }

    private record LocalCell(int x, int y, int z) {
        static LocalCell of(BsonValue value) {
            var row = value.asDocument();
            return new LocalCell(row.getInt32("x").getValue(), row.getInt32("y").getValue(), row.getInt32("z").getValue());
        }
    }

    static BsonDocument restoreBlocks(BsonDocument saved, BsonDocument edits) {
        var changed = new HashSet<LocalCell>();
        for (String field : List.of("blocks", "fluids"))
            for (var value : edits.getArray(field, new BsonArray())) changed.add(LocalCell.of(value));
        var selected = new BsonDocument();
        selected.putAll(saved);
        for (String field : List.of("blocks", "fluids")) {
            var rows = new BsonArray();
            if (!changed.isEmpty()) for (var value : saved.getArray(field, new BsonArray()))
                if (changed.contains(LocalCell.of(value))) rows.add(value);
            selected.put(field, rows);
        }
        return selected;
    }

    void apply(World world, Snapshot snapshot, Vector3i destination, BsonDocument blocks) {
        long started=System.nanoTime();
        try{applyTimed(world,snapshot,destination,blocks);}finally{timing("write",snapshot.bounds(),started);}
    }
    private void applyTimed(World world,Snapshot snapshot,Vector3i destination,BsonDocument blocks) {
        var mask=snapshot.mask().shifted(destination.x-snapshot.bounds().minX(),destination.z-snapshot.bounds().minZ());
        NativeDecorativeEntities.preflightRestore(world,snapshot.document(),destination);
        var blockDoc=new BsonDocument();blockDoc.putAll(blocks);blockDoc.remove("entities");
        // Only blocks that differ from the world are written: writing is the slow part, and most of a plot is unchanged.
        blockDoc=onlyChanged(world,blockDoc,destination);
        if(blockDoc.getArray("blocks",new BsonArray()).isEmpty()&&blockDoc.getArray("fluids",new BsonArray()).isEmpty()){spawnEntities(world,snapshot,destination);return;}
        var selection=SelectionPrefabSerializer.deserialize(blockDoc);
        selection.forEachBlock((x,y,z,b)->{
            int wx=Math.addExact(destination.x,x),wy=Math.addExact(destination.y,y),wz=Math.addExact(destination.z,z);
            if(EterniaModPlugin.get().getInfrastructure().protectedColumn(world.getName(),wx,wz)||ChunkSectionBlockUtil.sectionRefAt(world,wx,wy,wz)==null)throw new IllegalStateException("Snapshot destination became protected or unavailable");
            if(!mask.contains(wx,wz))throw new IllegalStateException("Snapshot content lies outside its hexagons");
        });
        // Native serializers omit empty fluids; reconstruct explicit clearing for EVERY captured block.
        // BlockSelection iteration holds its read lock; writing its fluids inside that callback deadlocks.
        var clearFluids=new ArrayList<Vector3i>();selection.forEachBlock((x,y,z,b)->clearFluids.add(new Vector3i(x,y,z)));
        for(var cell:clearFluids)selection.addFluidAtLocalPos(cell.x,cell.y,cell.z,Fluid.EMPTY_ID,(byte)0);
        if(blockDoc.containsKey("fluids"))SelectionPrefabSerializer.deserialize(blockDoc).forEachFluid(selection::addFluidAtLocalPos);
        selection.place(null,world,destination,null);
        spawnEntities(world,snapshot,destination);
    }
    private static void spawnEntities(World world,Snapshot snapshot,Vector3i destination){
        if(snapshot.document().containsKey("entities"))for(var value:snapshot.document().getArray("entities")) {
            Holder<EntityStore> holder=EntityStore.REGISTRY.deserialize(value.asDocument());
            holder.getComponent(TransformComponent.getComponentType()).getPosition().add(destination.x,destination.y,destination.z);
            var ref=world.getEntityStore().getStore().addEntity(holder,AddReason.LOAD);
            if(ref==null||!ref.isValid())throw new IllegalStateException("Native decorative entity spawn failed; recovery required");
            var dirty=world.getEntityStore().getStore().getComponent(ref,com.hypixel.hytale.server.core.entity.Dirty.getComponentType());if(dirty!=null)dirty.forceMarkDirty();
        }
    }
    /**
     * The cells of {@code doc} (relative to {@code destination}) whose block, rotation or filler differ from the world,
     * or that carry anything else (components, support, a fluid there now or in the snapshot). Fluids are kept whole.
     */
    static BsonDocument onlyChanged(World world,BsonDocument doc,Vector3i destination){
        var fluidCells=new HashSet<String>();for(var f:doc.getArray("fluids",new BsonArray()))fluidCells.add(cellKey(f.asDocument()));
        var keep=new BsonArray();
        for(var value:doc.getArray("blocks",new BsonArray())){
            var cell=value.asDocument();
            if((!fluidCells.isEmpty() && fluidCells.contains(cellKey(cell))) || !same(world,cell,destination))keep.add(cell);
        }
        var out=new BsonDocument();out.putAll(doc);out.put("blocks",keep);return out;
    }
    private static final Set<String> PLAIN=Set.of("x","y","z","name","rotation","filler");
    private static boolean same(World world,BsonDocument cell,Vector3i d){
        for(String key:cell.keySet())if(!PLAIN.contains(key))return false;
        int x=d.x+cell.getInt32("x").getValue(),y=d.y+cell.getInt32("y").getValue(),z=d.z+cell.getInt32("z").getValue();
        int want=BlockType.getAssetMap().getIndex(cell.getString("name").getValue());
        if(want<0||ChunkSectionBlockUtil.blockId(world,x,y,z)!=want)return false;
        if(ChunkSectionBlockUtil.rotationIndex(world,x,y,z)!=cell.getInt32("rotation",new BsonInt32(0)).getValue())return false;
        if(ChunkSectionBlockUtil.filler(world,x,y,z)!=cell.getInt32("filler",new BsonInt32(0)).getValue())return false;
        if(ChunkSectionBlockUtil.blockEntityHolderAt(world,x,y,z)!=null)return false;
        var section=ChunkSectionBlockUtil.sectionRefAt(world,x,y,z);if(section==null)return false;
        var fluids=world.getChunkStore().getStore().getComponent(section,com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection.getComponentType());
        return fluids==null||fluids.getFluidId(x,y,z)==Fluid.EMPTY_ID;
    }
    /** Entities still held by a section are only a concern when the capture takes custody of entities; block-only captures leave them in place. */
    private static void requireStorageIdle(World world,Ref<ChunkStore> ref,boolean captureEntities){
        var store=world.getChunkStore().getStore();
        var chunk=store.getComponent(ref,com.hypixel.hytale.server.core.universe.world.chunk.section.ChunkSection.getComponentType());
        var entities=store.getComponent(ref,com.hypixel.hytale.server.core.universe.world.chunk.section.EntitySection.getComponentType());
        var blocks=store.getComponent(ref,com.hypixel.hytale.server.core.universe.world.chunk.section.BlockComponentSection.getComponentType());
        if(chunk!=null&&chunk.isSaving()||entities!=null&&entities.isSaving()||blocks!=null&&blocks.isSaving())throw new StorageBusy("Affected section storage is in flight; retry after it completes");
        if(captureEntities&&entities!=null&&!entities.getEntityHolders().isEmpty())throw new IllegalStateException("Affected section contains unloaded entities; fully load it before taking custody");
    }
    /** Empty fluids at captured block cells are represented by the envelope's explicit clear-every-block contract. */
    static BsonDocument canonicalEmptyFluids(BsonDocument source){
        var emptyCells = new HashSet<String>();
        var fluids = new BsonArray();
        for (var value : source.getArray("fluids", new BsonArray())) {
            var fluid = value.asDocument();
            if ("Empty".equals(fluid.getString("name").getValue())) {
                if (fluid.getNumber("level").intValue() != 0)
                    throw new IllegalStateException("Empty fluid snapshot requires zero level");
                emptyCells.add(cellKey(fluid));
            } else {
                fluids.add(value);
            }
        }
        for (var value : source.getArray("blocks", new BsonArray())) {
            var block = value.asDocument();
            // Also validate the coordinates of legacy snapshots without a hex mask.
            int x = block.getInt32("x").getValue();
            int y = block.getInt32("y").getValue();
            int z = block.getInt32("z").getValue();
            if (!emptyCells.isEmpty()) emptyCells.remove(x + "," + y + "," + z);
        }
        if (!emptyCells.isEmpty()) throw new IllegalStateException("Empty fluid snapshot requires a captured block cell");
        // Each caller supplies a freshly parsed or serialized prefab. Only its fluid list changes.
        var result = new BsonDocument();
        result.putAll(source);
        result.put("fluids", fluids);
        return result;
    }
    private static String cellKey(BsonDocument cell){return cell.getInt32("x").getValue()+","+cell.getInt32("y").getValue()+","+cell.getInt32("z").getValue();}
    public void verify(World world,Snapshot snapshot,Vector3i destination,Set<UUID> instances,boolean entities) {
        placementCheck(world,snapshot,destination,instances,entities).run();
    }

    /** Capture immediately after the write. The placement worker compares and reports before completing custody. */
    Runnable placementCheck(World world,Snapshot snapshot,Vector3i destination,Set<UUID> instances,boolean entities) {
        try {
            var compare=readForVerification(world,snapshot,destination,instances,entities);
            return () -> {
                long started=System.nanoTime();
                try { compare.run(); }
                catch (RuntimeException differs) { warnPlacementCheck(differs); }
                finally { timing("check",snapshot.bounds(),started); }
            };
        } catch (RuntimeException failure) { warnPlacementCheck(failure); return ()->{}; }
    }

    private static void warnPlacementCheck(RuntimeException failure) {
        com.hexvane.eterniamod.EterniaModPlugin.get().getLogger().atWarning().log("World write check found a difference; carrying on: %s",failure.getMessage());
    }
    /** Record the world exactly as written, then compare the detached blocks and entities off-thread. */
    Runnable verifyMove(World world,Snapshot snapshot,Vector3i destination,Set<UUID> instances) {
        try {
            var capture=readForVerification(world,snapshot,destination,instances,true);
            Runnable compare=()->{
                long started=System.nanoTime();
                try{capture.run();}
                catch(RuntimeException failure){warnMoveCheck(snapshot,failure);}
                finally{timing("move comparison",snapshot.bounds(),started);}
            };
            return scheduleMoveCheck(MOVE_CHECKS.get(),compare);
        } catch(RuntimeException failure){warnMoveCheck(snapshot,failure);return ()->{};}
    }

    /** A busy verifier hands its detached capture back to the move worker without blocking the world or queuing another capture. */
    static Runnable scheduleMoveCheck(Executor verifier,Runnable compare) {
        try {
            verifier.execute(compare);
            return ()->{};
        } catch(RejectedExecutionException busy) {
            return compare;
        }
    }

    private static void warnMoveCheck(Snapshot snapshot,RuntimeException failure) {
        EterniaModPlugin.get().getLogger().atWarning().withCause(failure)
            .log("Could not verify moved plot terrain against %s",snapshot.file().reference());
    }

    /** Throws on a mismatch so recovery can retain custody until the world is verified. */
    public void verifyExact(World world,Snapshot snapshot,Vector3i destination,Set<UUID> instances,boolean entities){verifyTimed(world,snapshot,destination,instances,entities);}
    private void verifyTimed(World world,Snapshot snapshot,Vector3i destination,Set<UUID> instances,boolean entities) {
        readForVerification(world,snapshot,destination,instances,entities).run();
    }

    /** Capture the written cells now. Comparing their detached copies needs no further access to the world. */
    Runnable readForVerification(World world,Snapshot snapshot,Vector3i destination,Set<UUID> instances,boolean entities) {
        Bounds b=snapshot.bounds();Bounds moved=b.at(destination);
        var selection=readSelection(world,moved,snapshot.mask().shifted(destination.x-b.minX(),destination.z-b.minZ()),instances,entities,false);
        var origin=new Vector3i(destination);
        return () -> compareCapture(snapshot,origin,entities,encode(selection));
    }

    private void compareCapture(Snapshot snapshot,Vector3i destination,boolean entities,BsonDocument actual) {
        BsonDocument expected=snapshot.document().clone();if(!entities)expected.remove("entities");
        actual=NativeRelocationCoordinator.onlyCapturedCells(actual,expected);
        actual=canonicalEmptyFluids(SelectionPrefabSerializer.serialize(SelectionPrefabSerializer.deserialize(actual)));
        if(!turnedSoilIgnored(comparisonDocument(expected,destination),comparisonDocument(actual,destination))){
            String diagnostic="unavailable";
            try{var saved=files.write("verify-"+UUID.randomUUID()+".json",new BsonDocument("expected",expected).append("actual",actual).toJson().getBytes(StandardCharsets.UTF_8));diagnostic=saved.reference();}catch(IOException ignored){}
            throw new IllegalStateException("Native world write did not match verified snapshot; recovery required; diagnostic="+diagnostic+"; "+differenceSummary(expected,actual));
        }
    }
    /** Equal, apart from plain ground where grass and dirt turned into each other. Both documents may be changed. */
    static boolean turnedSoilIgnored(BsonDocument expected,BsonDocument actual) {
        var before=expected.getArray("blocks",new BsonArray());var after=actual.getArray("blocks",new BsonArray());
        if(before.size()!=after.size())return false;
        for(int i=0;i<before.size();i++) {
            var was=before.get(i).asDocument();var now=after.get(i).asDocument();
            if(was.equals(now)||!was.isString("name")||!now.isString("name"))continue;
            if(GroundCapture.turnsByItself(was.getString("name").getValue())&&GroundCapture.turnsByItself(now.getString("name").getValue()))
                now.put("name",was.get("name"));
        }
        return expected.equals(actual);
    }
    /** Compare native initialization defaults without changing the saved snapshot. */
    static BsonDocument comparisonDocument(BsonDocument source) {
        var copy=source.clone();
        for(var value:copy.getArray("blocks",new BsonArray())) {
            var block=value.asDocument();var holder=block.getDocument("components",new BsonDocument());
            var components=holder.getDocument("Components",new BsonDocument());
            // Reading a plain chest creates an empty SimpleItemContainer of the declared capacity.
            // Keep filled slots, extra metadata and loot container state significant.
            var chest=components.get("ItemContainerBlock");
            if(chest instanceof BsonDocument c && c.size()==2 && c.isInt32("Capacity")
                && c.getInt32("Capacity").getValue()>0 && c.isDocument("ItemContainer")) {
                var inventory=c.getDocument("ItemContainer");
                if(inventory.size()==2 && c.get("Capacity").equals(inventory.get("Capacity"))
                    && inventory.isDocument("Items") && inventory.getDocument("Items").isEmpty())
                    c.remove("ItemContainer");
            }
            var farming=components.getDocument("FarmingBlock",null);
            if(farming!=null){
                farming.remove("LastTickGameTime");
                // Native chunk reload omits a FarmingBlock with no persisted crop state.
                // Empty/timestamp-only defaults are equivalent; growth, inventory and other data are not.
                if(farming.isEmpty())components.remove("FarmingBlock");
            }
            if(components.isEmpty())holder.remove("Components");
            if(holder.isEmpty())block.remove("components");
        }
        return copy;
    }
    /** Apply the exact local -> world -> local arithmetic used by entity placement/capture.
     * This tolerates only precision lost at this destination, not an arbitrary position epsilon.
     * Snapshots, UUIDs, rotations, items and every other persisted field remain unchanged. */
    static BsonDocument comparisonDocument(BsonDocument source,Vector3i destination) {
        var copy=comparisonDocument(source);
        for(var value:copy.getArray("entities",new BsonArray())) {
            var position=value.asDocument().getDocument("Components").getDocument("Transform").getDocument("Position");
            for(String axis:List.of("X","Y","Z")) {
                double local=position.getNumber(axis).doubleValue();
                int origin=switch(axis){case "X"->destination.x;case "Y"->destination.y;default->destination.z;};
                if(!Double.isFinite(local))throw new IllegalStateException("Invalid saved decoration position");
                position.put(axis,new BsonDouble((local+origin)-origin));
            }
        }
        return copy;
    }
    private static String differenceSummary(BsonDocument expected,BsonDocument actual){
        for(String field:List.of("version","blockIdVersion","anchorX","anchorY","anchorZ"))if(!Objects.equals(expected.get(field),actual.get(field)))return field+" differs";
        for(String field:List.of("blocks","fluids","entities")){
            var e=expected.getArray(field,new BsonArray());var a=actual.getArray(field,new BsonArray());if(e.size()!=a.size())return field+" count "+e.size()+" expected / "+a.size()+" actual";
            for(int i=0;i<e.size();i++)if(!e.get(i).equals(a.get(i))){var ed=e.get(i).asDocument();var ad=a.get(i).asDocument();var keys=new TreeSet<String>();keys.addAll(ed.keySet());keys.addAll(ad.keySet());keys.removeIf(k->Objects.equals(ed.get(k),ad.get(k)));return field+" entry "+i+" differs in "+keys;}
        }
        return "document fields differ";
    }
    public static List<Ref<EntityStore>> entities(World world,Bounds bounds) {return entities(world,bounds,ColumnMask.ALL);}
    /** Entities standing in the box and in a column inside {@code mask}. */
    public static List<Ref<EntityStore>> entities(World world,Bounds bounds,ColumnMask mask) {
        List<Ref<EntityStore>> refs=new ArrayList<>();
        world.getEntityStore().getStore().forEachChunk(TransformComponent.getComponentType(),(chunk,commands)->{
            for(int i=0;i<chunk.size();i++){
                if(com.hexvane.eterniamod.collections.CosmeticPet.getComponentType()!=null&&chunk.getComponent(i,com.hexvane.eterniamod.collections.CosmeticPet.getComponentType())!=null)continue;
                var p=chunk.getComponent(i,TransformComponent.getComponentType()).getPosition();
                if(bounds.contains(p.x,p.y,p.z)&&mask.contains((int)Math.floor(p.x),(int)Math.floor(p.z))&&!EterniaModPlugin.get().getInfrastructure().protectedColumn(world.getName(),(int)Math.floor(p.x),(int)Math.floor(p.z)))refs.add(chunk.getReferenceTo(i));
            }
        });return refs;
    }
    public static <T> void assertLossless(Holder<T> holder,ComponentRegistry<T> registry) {
        if(holder.getComponent(registry.getUnknownComponentType())!=null)throw new IllegalStateException("Unresolved component data requires migration before movement");
        var serializable=holder.cloneSerializable(registry.getData());
        if(!holder.getArchetype().equals(serializable.getArchetype()))throw new IllegalStateException("Snapshot contains unsupported transient components: "+holder.getArchetype());
        var doc=registry.serialize(holder);
        if(!doc.equals(registry.serialize(registry.deserialize(doc))))throw new IllegalStateException("Component codec cannot round trip its contents");
    }
}

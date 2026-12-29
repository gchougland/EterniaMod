package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.housing.relocation.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.prefab.PrefabResolveUtil;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.math.util.FastRandom;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.prefab.PrefabRotation;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferCall;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.world.World;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.bson.*;

/** World-thread customization with exact preview masks, durable snapshots and custody-preserving updates. */
public final class CustomizationService implements AutoCloseable {
    public record Preview(UUID operation,UUID actor,UUID property,String world,String content,String capability,String kind,String description,
        ProvenanceService.Instance instance,NativeSnapshotStore.Snapshot before,NativeSnapshotStore.Snapshot after,NativeSnapshotStore.Snapshot instanceAfter,Map<String,String> descriptor,Instant expires){}
    private final EterniaModPlugin plugin;private final CustomizationCatalog catalog;private volatile boolean closed;
    public CustomizationService(EterniaModPlugin plugin){this.plugin=plugin;catalog=new CustomizationCatalog(plugin.getDataDirectory());}
    public CustomizationCatalog catalog(){return catalog;}
    private NativeSnapshotStore snapshots(){return NativePlacementTransactions.snapshots(plugin);}
    private HubPlotRecord plotSnapshot(World world,UUID property){
        return PropWork.world(world,()->{
            var current=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property);
            return current==null?null:current.snapshot();
        });
    }
    private void requireAccess(HubPlotRecord plot,UUID actor,String content,String capability){
        if(closed)throw new IllegalStateException("Customization is unavailable");
        if(plot==null||!HousingAccess.can(plugin,plot,actor,capability))throw new IllegalStateException("Housing permission required");
        NativePlacementTransactions.requireActive(plugin,plot);
        if(content!=null&&!plugin.getServices().ownership().owns(HousingAccess.owner(plot),content))throw new IllegalStateException("This customization is not owned");
    }
    public Preview terrain(World world,UUID property,UUID actor,int x,int y,int z,int width,boolean raise)throws IOException {
        if(width!=1 && width!=3) throw new IllegalArgumentException("Choose a small or wide brush.");
        int r=width/2;
        return brush(world,property,actor,x-r,y,z-r,width,width,raise,null);
    }

    public Preview brush(World world, UUID property, UUID actor, int x, int y, int z, int width, int depth,
                  boolean raise, CustomizationCatalog.PathStyle material) throws IOException {
        if(width<1 || depth<1 || width>16 || depth>16 || y<1 || y+3>NativeSnapshotStore.MAX_Y)
            throw new IllegalArgumentException("Choose a smaller patch of ground.");
        var plot=plotSnapshot(world,property);
        String content=material==null?null:"eternia:path/"+material.id();
        String capability=material!=null?"housing.road.manage":raise?"housing.block.build":"housing.block.break";
        requireAccess(plot,actor,content,capability);
        if(material!=null) simpleBlock(material.blockId());
        var bounds=new NativeSnapshotStore.Bounds(x,y-1,z,x+width,y+3,z+depth);
        checkBrushStructures(plot,bounds);
        var files=snapshots();
        var current=com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world,()->{
            checkBrushLand(world,plot,bounds);
            return files.capture(world,bounds,Set.of(),true,true);
        });
        var changed=TerrainBrush.shape(current,width,depth,raise,material==null?null:material.blockId(),catalog.paths().stream().map(CustomizationCatalog.PathStyle::blockId).collect(java.util.stream.Collectors.toSet()));
        var id=UUID.randomUUID();
        var before=files.save(id+"-before.json",bounds,current);
        var after=files.save(id+"-after.json",bounds,changed);
        String verb=material!=null?"Paint":raise?"Raise":"Lower";
        return new Preview(id,actor,property,world.getName(),content,capability,"TERRAIN",
            verb+" this "+width+" by "+depth+" patch",null,before,after,after,Map.of(),Instant.now().plusSeconds(90));
    }

    private final Map<SnapshotFiles.Saved,NativeSnapshotStore.Bounds> brushBounds = new LinkedHashMap<>();

    private void checkBrushStructures(HubPlotRecord plot,NativeSnapshotStore.Bounds brush)throws IOException {
        var area=new PlotRect(brush.minX(),brush.minZ(),brush.maxX()-brush.minX(),brush.maxZ()-brush.minZ());
        if(brushStructures(plot).stream().anyMatch(area::overlaps))
            throw new IllegalStateException("Move the brush away from your house, paths and decorations.");
    }

    private record HouseSurfaceKey(SnapshotFiles.Saved before, SnapshotFiles.Saved after, String catalog, int x, int z, int turn) {}
    private final Map<HouseSurfaceKey,List<PlotRect>> houseSurfaces = new LinkedHashMap<>();

    private List<PlotRect> houseSurface(HubPlotBuilding building, ProvenanceService.Instance instance) throws IOException {
        var before = pointer(instance.nativeData(), "before");
        var after = pointer(instance.nativeData(), "after");
        var key = new HouseSurfaceKey(before, after, building.getBuildingId(), building.getAnchorX(), building.getAnchorZ(), building.resolveRotationYaw().ordinal());
        synchronized (houseSurfaces) {
            var cached = houseSurfaces.get(key);
            if (cached != null) return cached;
        }
        var saved = snapshots().load(after);
        var box = saved.bounds();
        var def = plugin.getBuildingCatalog().get(building.getBuildingId());
        var prefab = def == null ? null : PrefabResolveUtil.resolvePrefabBuffer(def.getPrefabPath());
        if (prefab == null) return List.of(new PlotRect(box.minX(),box.minZ(),box.maxX()-box.minX(),box.maxZ()-box.minZ()));
        var occupied = new TreeMap<Integer,TreeSet<Integer>>();
        java.util.function.BiConsumer<Integer,Integer> protect = (x,z) -> occupied.computeIfAbsent(z,k -> new TreeSet<>()).add(x);
        prefab.forEach(IPrefabBuffer.iterateAllColumns(),(x,y,z,id,h,s,r,f,t,fluid,level) -> {
            if (id != 0 || f != 0 || fluid > 0) protect.accept(building.getAnchorX()+x,building.getAnchorZ()+z);
        },(x,z,entities,t) -> { if (entities != null && entities.length > 0) protect.accept(building.getAnchorX()+x,building.getAnchorZ()+z); },
            null,new PrefabBufferCall(new FastRandom(),PrefabRotation.fromRotation(building.resolveRotationYaw())));
        // Packed and older houses can contain edits absent from today's prefab. Keep every column pickup will restore.
        var original = snapshots().load(before).document();
        for (String group : List.of("blocks","fluids")) {
            var old = CellEdits.index(original,group);
            var placed = CellEdits.index(saved.document(),group);
            var keys = new HashSet<>(old.keySet());
            keys.addAll(placed.keySet());
            for (String cell : keys) {
                if (Objects.equals(old.get(cell),placed.get(cell))) continue;
                var data = placed.getOrDefault(cell,old.get(cell));
                protect.accept(box.minX()+data.getInt32("x").getValue(),box.minZ()+data.getInt32("z").getValue());
            }
        }
        var rows = new ArrayList<PlotRect>();
        occupied.forEach((z,xs) -> {
            int first=xs.first(), last=first;
            for (int x : xs) {
                if (x > last+1) { rows.add(new PlotRect(first,z,last-first+1,1)); first=x; }
                last=x;
            }
            rows.add(new PlotRect(first,z,last-first+1,1));
        });
        var result=List.copyOf(rows);
        synchronized (houseSurfaces) {
            if(houseSurfaces.size()>=128) houseSurfaces.remove(houseSurfaces.keySet().iterator().next());
            houseSurfaces.put(key,result);
        }
        return result;
    }

    private List<PlotRect> brushStructures(HubPlotRecord plot)throws IOException {
        var protectedAreas=new ArrayList<PlotRect>();
        var instances=plugin.getServices().provenance().instances(plot.getPlotId());
        Set<UUID> verified = new HashSet<>();
        var houses = new ArrayList<>(plot.getBuildings());
        for(var placed:instances){
            if(!placed.state().equals("PLACED")) continue;
            verified.add(placed.id());
            var building = "HOUSE".equals(placed.nativeData().get("kind")) ? plot.building(placed.id()) : null;
            if (building != null) {
                houses.remove(building);
                protectedAreas.addAll(houseSurface(building,placed));
                continue;
            }
            var file=pointer(placed.nativeData(),"after");
            NativeSnapshotStore.Bounds box;
            synchronized(brushBounds) { box=brushBounds.get(file); }
            if(box==null) {
                box=snapshots().load(file).bounds();
                synchronized(brushBounds) {
                    if(brushBounds.size()>=1024) brushBounds.remove(brushBounds.keySet().iterator().next());
                    brushBounds.put(file,box);
                }
            }
            protectedAreas.add(new PlotRect(box.minX(),box.minZ(),box.maxX()-box.minX(),box.maxZ()-box.minZ()));
        }
        for(var old:houses) {
            var def=plugin.getBuildingCatalog().get(old.getBuildingId());
            protectedAreas.add(legacyFootprint(def==null?null:def.getPrefabPath(),old.getAnchorX(),old.getAnchorY(),old.getAnchorZ(),old.resolveRotationYaw(),true));
        }
        for(var prop:plot.getProps()) if(!verified.contains(prop.getInstanceId())) {
            var def=plugin.getPropCatalog().get(prop.getPropId());
            protectedAreas.add(legacyFootprint(def==null?null:def.getPrefabPath(),prop.getAnchorX(),prop.getAnchorY(),prop.getAnchorZ(),prop.resolveRotationYaw(),false));
        }
        return protectedAreas;
    }

    private PlotRect legacyFootprint(String path,int x,int y,int z,
                                      com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation rotation,boolean house) {
        var prefab=path==null?null:PrefabResolveUtil.resolvePrefabBuffer(path);
        if(prefab==null) throw new IllegalStateException("A building or decoration needs to be checked before editing this plot.");
        var origin=new org.joml.Vector3i(x,y,z);
        var footprint=house
            ? com.hexvane.eterniamod.placement.PlotFootprintUtil.computeFootprint(origin,rotation,prefab)
            : com.hexvane.eterniamod.placement.PlotFootprintUtil.computePropFootprint(origin,rotation,prefab);
        return new PlotRect(footprint.getMinX(),footprint.getMinZ(),footprint.getMaxX()-footprint.getMinX()+1,footprint.getMaxZ()-footprint.getMinZ()+1);
    }

    /** Each surface edit is one ordinary block change, saved with its chunk like a player's block edits. */
    public int paintGround(World world, UUID property, UUID actor, CustomizationCatalog.PathStyle material,
                           List<org.joml.Vector3i> cells, java.util.function.BooleanSupplier current) throws IOException {
        return editGround(world,property,actor,material,null,cells,current);
    }

    public int editGround(World world, UUID property, UUID actor, CustomizationCatalog.PathStyle material,
                          Boolean raise, List<org.joml.Vector3i> cells, java.util.function.BooleanSupplier current) throws IOException {
        if(world.isInThread() || cells.size()>64) throw new IllegalArgumentException("Invalid brush batch");
        if(!current.getAsBoolean()) return 0;
        var plot=plotSnapshot(world,property);
        String capability=Boolean.TRUE.equals(raise)?"housing.block.build":material==null?"housing.block.break":"housing.road.manage";
        var services=plugin.getServices();
        services.batch(()->{
            requireAccess(plot,actor,material==null?null:"eternia:path/"+material.id(),capability);
            return null;
        });
        if(material!=null) simpleBlock(material.blockId());
        var structures=brushStructures(plot);
        var paths=catalog.paths().stream().map(CustomizationCatalog.PathStyle::blockId).collect(java.util.stream.Collectors.toSet());
        var replacement=material==null?null:BlockType.getAssetMap().getAsset(material.blockId());
        boolean paintingGrass = material != null && "Soil_Grass".equals(material.blockId());
        return PropWork.world(world,()->{
            var live=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property);
            if(!current.getAsBoolean() || live==null || !Objects.equals(HousingAccess.owner(live),HousingAccess.owner(plot))
                || !live.getBuildings().equals(plot.getBuildings()) || !live.getProps().equals(plot.getProps())
                || !HousingAccess.canNow(plugin,live,actor,capability)) return 0;
            var roads=plugin.getInfrastructure().structureRoads(world.getName());
            int changed=0;
            for(var cell:cells) {
                int x=cell.x,y=cell.y,z=cell.z;
                if(!live.containsColumn(x,z) || plugin.getInfrastructure().protectedColumn(world.getName(),x,z)
                    || roads.stream().anyMatch(r->r.contains(x,z)) || structures.stream().anyMatch(r->r.contains(x,z))) continue;
                // The mouse supplies one height for the footprint. Resolve each column's exposed surface.
                int top=Math.min(NativeSnapshotStore.MAX_Y-3,y+2);
                for(;top>=Math.max(1,y-2);top--) {
                    var candidate=ChunkSectionBlockUtil.blockType(world,x,top,z);
                    if(candidate==null || (candidate!=BlockType.EMPTY && !TerraformBlocks.isKeptGrass(candidate.getId()) && !(paintingGrass && lightPlant(candidate)))) break;
                }
                if(top<Math.max(1,y-2)) continue;
                y=top;
                var ground=ChunkSectionBlockUtil.blockType(world,x,y,z);
                if(ground==null || (!paths.contains(ground.getId()) && !brushSoil(ground))) continue;
                if(raise!=null) {
                    if(shapeColumn(world,x,y,z,ground,raise,paths)) changed++;
                    continue;
                }
                if(!plainDry(world,x,y+1,z)) continue;
                var above=ChunkSectionBlockUtil.blockType(world,x,y+1,z);
                boolean grass=above!=null && com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks.isKeptGrass(above.getId());
                if(replacement==null) {
                    if(grass && ChunkSectionBlockUtil.setBlockEmpty(world,x,y+1,z,0)) changed++;
                    continue;
                }
                if((above!=BlockType.EMPTY && !grass && !(paintingGrass && lightPlant(above))) || !plainDry(world,x,y,z)) continue;
                if(ground==replacement) continue;
                if(ChunkSectionBlockUtil.setBlock(world,x,y,z,replacement,0)) {
                    if(grass) ChunkSectionBlockUtil.setBlockEmpty(world,x,y+1,z,0);
                    changed++;
                }
            }
            return changed;
        });
    }

    private static boolean lightPlant(BlockType type) {
        if (type == null || type.getBlockEntity() != null) return false;
        String id = type.getId();
        return id.startsWith("Plant_Fern") || id.startsWith("Plant_Flower_");
    }

    private static boolean brushSoil(BlockType block) {
        return block!=null && !block.getId().startsWith("Ore_") && TerraformBlocks.isGround(block.getId()) && !TerraformBlocks.isTilled(block.getId());
    }

    private static boolean shapeColumn(World world,int x,int y,int z,BlockType surface,boolean raise,Set<String> paths) {
        if(!brushSoil(surface) && !paths.contains(surface.getId())) return false;
        for(int h=y-1;h<=y+2;h++) if(!plainDry(world,x,h,z)) return false;
        var below=ChunkSectionBlockUtil.blockType(world,x,y-1,z);
        var above=ChunkSectionBlockUtil.blockType(world,x,y+1,z);
        if(!brushSoil(below) || above==null || (above!=BlockType.EMPTY && !TerraformBlocks.isKeptGrass(above.getId()))
            || ChunkSectionBlockUtil.blockType(world,x,y+2,z)!=BlockType.EMPTY) return false;
        if(raise) {
            if(!ChunkSectionBlockUtil.setBlock(world,x,y+1,z,surface,0)) return false;
            if(surface!=below) ChunkSectionBlockUtil.setBlock(world,x,y,z,below,0);
        } else {
            if(!ChunkSectionBlockUtil.setBlockEmpty(world,x,y,z,0)) return false;
            if(above!=BlockType.EMPTY) ChunkSectionBlockUtil.setBlockEmpty(world,x,y+1,z,0);
            if(surface!=below) ChunkSectionBlockUtil.setBlock(world,x,y-1,z,surface,0);
        }
        return true;
    }

    private static boolean plainDry(World world,int x,int y,int z) {
        var section=ChunkSectionBlockUtil.sectionRefAt(world,x,y,z);
        if(section==null || !section.isValid() || ChunkSectionBlockUtil.filler(world,x,y,z)!=0) return false;
        var store=section.getStore();
        var fluid=store.getComponent(section,com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection.getComponentType());
        if(fluid!=null && fluid.getFluidId(x,y,z)!=0) return false;
        var entities=ChunkSectionBlockUtil.blockComponentSectionAt(world,x,y,z);
        int index=com.hypixel.hytale.math.util.ChunkUtil.indexBlock(x,y,z);
        return entities==null || (entities.getBlockReference(index)==null && entities.getBlockHolder(index)==null);
    }

    private void checkBrushLand(World world,HubPlotRecord plot,NativeSnapshotStore.Bounds bounds){
        var roads=plugin.getInfrastructure().structureRoads(world.getName());
        for(int x=bounds.minX();x<bounds.maxX();x++) for(int z=bounds.minZ();z<bounds.maxZ();z++){
            if(!plot.containsColumn(x,z)||plugin.getInfrastructure().protectedColumn(world.getName(),x,z))
                throw new IllegalStateException("Keep the whole brush on open ground inside your plot.");
            for(var road:roads) if(road.contains(x,z)) throw new IllegalStateException("Choose ground away from the road.");
        }
    }

    public Preview palette(World world,UUID property,UUID actor,CustomizationCatalog.Palette palette)throws IOException {
        return palette(world,property,actor,palette,null);
    }
    /** Repaints the plot's house of the palette's style. With several of them, the one closest to {@code near}. */
    public Preview palette(World world,UUID property,UUID actor,CustomizationCatalog.Palette palette,org.joml.Vector3i near)throws IOException {
        String content="eternia:palette/"+palette.id();var plot=plotSnapshot(world,property);
        requireAccess(plot,actor,content,"housing.palette");
        var house=plot.getBuildings().stream().filter(h->palette.houseId().equals(h.getBuildingId()))
            .min(Comparator.comparingLong(h->near==null?0:h.anchor().distanceSquared(near))).orElseThrow(()->new IllegalStateException("This palette requires its matching house style"));
        var instance=plugin.getServices().provenance().instances(property).stream().filter(i->i.state().equals("PLACED")&&"HOUSE".equals(i.nativeData().get("kind"))&&plot.building(i.id())==house).findFirst().orElseThrow(()->new IllegalStateException("House provenance is missing"));
        if(!instance.owner().equals(HousingAccess.owner(plot)))throw new IllegalStateException("House custody does not match plot");
        var files=snapshots();var expected=files.load(pointer(instance.nativeData(),"after"));
        var base=instance.nativeData().containsKey("paletteBase")?files.load(pointer(instance.nativeData(),"paletteBase")):expected;
        var expectedCells=CellEdits.index(expected.document(),"blocks");var mask=new BsonArray();
        var bounds=expected.bounds();var roads=plugin.getInfrastructure().structureRoads(world.getName());
        var definition=plugin.getBuildingCatalog().get(house.getBuildingId());
        var buffer=definition==null?null:PrefabResolveUtil.resolvePrefabBuffer(definition.getPrefabPath());
        if(buffer==null)throw new IllegalStateException("The house style could not be loaded.");
        var original=base==expected?expectedCells:CellEdits.index(base.document(),"blocks");
        var surfaces=new TreeMap<String,String>();
        buffer.forEach(IPrefabBuffer.iterateAllColumns(),(x,y,z,blockId,holder,support,rotation,filler,t,fluidId,fluidLevel)->{
            if(blockId==0||filler!=0)return;
            var block=BlockType.getAssetMap().getAsset(blockId);
            if(block==null||!palette.blocks().containsKey(block.getId()))return;
            String key=(house.getAnchorX()+x-bounds.minX())+","+(house.getAnchorY()+y-bounds.minY())+","+(house.getAnchorZ()+z-bounds.minZ());
            var cell=original.get(key);
            if(cell!=null&&block.getId().equals(cell.getString("name").getValue()))surfaces.put(key,block.getId());
        },null,null,new PrefabBufferCall(new FastRandom(),PrefabRotation.fromRotation(house.resolveRotationYaw())));
        for(var entry:surfaces.entrySet()) {
            String name=entry.getValue();String replacement=palette.blocks().get(name);
            var current=expectedCells.get(entry.getKey());if(current==null||current.containsKey("components")||current.getInt32("filler",new BsonInt32(0)).getValue()!=0)throw new IllegalStateException("Palette surfaces must be simple blocks");
            checkPaletteBlocks(name, replacement);
            int x=bounds.minX()+current.getInt32("x").getValue(),z=bounds.minZ()+current.getInt32("z").getValue();
            if(!clearOfEdges(plot,x,z,roads)||plugin.getInfrastructure().protectedColumn(world.getName(),x,z))throw new IllegalStateException("A palette surface crosses protected setbacks");
            var changed=current.clone();changed.put("name",new BsonString(replacement));if(!CellEdits.sameCell(current,changed))mask.add(changed);
        }
        if(mask.isEmpty())throw new IllegalStateException("This palette is already applied or has no matching authored surfaces");
        var changes=CellEdits.paletteChanges(expected.document(),mask);
        var keys=CellEdits.index(changes,"blocks").keySet();
        var expectedSurface=CellEdits.select(expected.document(),keys);
        var current=PropWork.world(world,()->files.capture(world,bounds,Set.of(),false,false));
        CellEdits.requireSame(current,expectedSurface);
        var afterDocument=expected.document().clone();CellEdits.overlay(afterDocument,changes);
        UUID operation=UUID.randomUUID();var before=files.save(operation+"-before.json",bounds,CellEdits.select(current,keys));var after=files.save(operation+"-after.json",bounds,changes);
        var instanceAfter=files.save(operation+"-house-after.json",bounds,afterDocument);Map<String,String> data=new HashMap<>(instance.nativeData());
        if(!data.containsKey("paletteBase")){data.put("paletteBase",expected.file().reference());data.put("paletteBaseHash",expected.file().sha256());}
        data.put("after",instanceAfter.file().reference());data.put("afterHash",instanceAfter.file().sha256());data.put("palette",palette.id());
        return new Preview(operation,actor,property,world.getName(),content,"housing.palette","PALETTE",palette.name()+": "+mask.size()+" authored masonry blocks",instance,before,after,instanceAfter,Map.copyOf(data),Instant.now().plusSeconds(90));
    }
    public Preview path(World world,UUID property,UUID actor,CustomizationCatalog.PathStyle style,int startX,int startY,int startZ)throws IOException {
        return path(world,property,actor,style,startX,startY,startZ,1);
    }
    public Preview path(World world,UUID property,UUID actor,CustomizationCatalog.PathStyle style,int startX,int startY,int startZ,int width)throws IOException {
        return path(world,property,actor,style,startX,startY,startZ,width,null);
    }
    Preview path(World world,UUID property,UUID actor,CustomizationCatalog.PathStyle style,int startX,int startY,int startZ,int width,List<PathPlanner.Cell> painted)throws IOException {
        String content="eternia:path/"+style.id();
        var plot=plotSnapshot(world,property);
        requireAccess(plot,actor,content,"housing.road.manage");
        simpleBlock(style.blockId());
        if(painted==null&&!plot.hasBuilding())throw new IllegalStateException("Place your house before building its path");
        if(painted!=null&&!plot.containsColumn(startX,startZ))throw new IllegalArgumentException("Start the path inside your plot.");
        var instances=plugin.getServices().provenance().instances(property);if(instances.stream().anyMatch(i->i.state().equals("PLACED")&&"PATH".equals(i.nativeData().get("kind"))))throw new IllegalStateException("Remove the current path before changing its route");
        if((painted==null||plot.hasBuilding())&&instances.stream().noneMatch(i->i.state().equals("PLACED")&&"HOUSE".equals(i.nativeData().get("kind"))))throw new IllegalStateException("House provenance is missing");
        // Every block a house or decoration put down is left alone: the path goes around it rather than paving over it.
        Set<Long> taken=new HashSet<>();
        for(var placed:instances)if(placed.state().equals("PLACED")){
            var after=snapshots().load(pointer(placed.nativeData(),"after"));
            BsonDocument beforeDoc=null;try{beforeDoc=snapshots().load(pointer(placed.nativeData(),"before")).document();}catch(Exception missing){}
            var was=beforeDoc==null?Map.<String,BsonDocument>of():CellEdits.index(beforeDoc,"blocks");var ab=after.bounds();
            for(var value:after.document().getArray("blocks")){var c=value.asDocument();String name=c.getString("name",new BsonString("Empty")).getValue();
                if(name.equals("Empty")||CellEdits.sameCell(was.get(CellEdits.key(c)),c))continue;
                taken.add(packCell(ab.minX()+c.getInt32("x").getValue(),ab.minY()+c.getInt32("y").getValue(),ab.minZ()+c.getInt32("z").getValue()));}
        }
        var terrain=PropWork.world(world,()->capturePath(world,plot,startX,startY,startZ,width,painted,taken));
        var files=snapshots();
        var bounds=terrain.bounds();
        var above=terrain.above();
        BsonDocument beforeDocument=CellEdits.select(terrain.capture(),terrain.cells());var afterDocument=beforeDocument.clone();
        if(!beforeDocument.getArray("fluids",new BsonArray()).isEmpty())throw new IllegalStateException("Paths cannot replace fluid cells");
        for(var value:afterDocument.getArray("blocks")){var cell=value.asDocument();if(cell.containsKey("components")||cell.getInt32("filler",new BsonInt32(0)).getValue()!=0)throw new IllegalStateException("A path cannot replace a multiblock or functional block");
            cell.put("name",new BsonString(above.contains(CellEdits.key(cell))?"Empty":style.blockId()));}
        UUID operation=UUID.randomUUID();var before=files.save(operation+"-before.json",bounds,beforeDocument);var after=files.save(operation+"-after.json",bounds,afterDocument);
        var packed=plugin.getServices().provenance().ownedInstances(HousingAccess.owner(plot)).stream().filter(i->i.state().equals("PACKED")&&i.contentId().equals(content)&&"PATH".equals(i.nativeData().get("kind"))).findFirst().orElse(null);
        Map<String,String> descriptor=Map.of("before",before.file().reference(),"beforeHash",before.file().sha256(),"after",after.file().reference(),"afterHash",after.file().sha256(),"kind","PATH","catalog",style.id(),"width",Integer.toString(width),"yaw","None","placedAt",Long.toString(System.currentTimeMillis()));
        return new Preview(operation,actor,property,world.getName(),content,"housing.road.manage","PATH",style.name()+" · "+width+" block"+(width==1?"":"s")+" wide · "+terrain.blockCount()+" paving blocks. Leaves room beside your home and decorations.",packed,before,after,after,descriptor,Instant.now().plusSeconds(90));
    }
    private record PathTerrain(NativeSnapshotStore.Bounds bounds,BsonDocument capture,Set<String> cells,Set<String> above,int blockCount){}
    private PathTerrain capturePath(World world,HubPlotRecord plot,int startX,int startY,int startZ,int width,
                                    List<PathPlanner.Cell> painted,Set<Long> taken){
        int ground=surface(world,startX,startZ,startY);
        // Standing on a doorstep or a block of the house: start from the open ground beside it instead.
        for(int d=1;ground==Integer.MIN_VALUE&&d<=3;d++)for(int dx=-d;dx<=d&&ground==Integer.MIN_VALUE;dx++)for(int dz=-d;dz<=d&&ground==Integer.MIN_VALUE;dz++)ground=surface(world,startX+dx,startZ+dz,startY);
        if(ground==Integer.MIN_VALUE)throw new IllegalStateException("Choose open ground for the start of your path");
        // Only the blocks a house or decoration really placed are in the way (see taken), not the whole box around it.
        List<PlotRect> obstacles=List.of();
        // The path may cross the plot's own hexagons, however far, and the public road hexagons beside them to reach the road.
        var view=com.hexvane.eterniamod.hexplots.HexLand.view(plugin,world).orElse(null);
        PathPlanner.Area land=(x,z)->plot.containsColumn(x,z)||view!=null&&view.isStreet(view.lattice().cellAt(x,z));
        var start=new PathPlanner.Cell(startX,startZ);var near=new PlotRect(startX,startZ,1,1);
        var roads=plugin.getInfrastructure().structureRoads(world.getName()).stream().filter(road->near.gap(road)<=PATH_SEARCH).toList();
        Map<PathPlanner.Cell,Integer> heights=new HashMap<>();final int around=ground;
        java.util.function.ToIntFunction<PathPlanner.Cell> height=cell->heights.computeIfAbsent(cell,c->{
            if(Math.abs(c.x()-startX)>PATH_SEARCH||Math.abs(c.z()-startZ)>PATH_SEARCH||plugin.getInfrastructure().protectedColumn(world.getName(),c.x(),c.z()))return PathPlanner.NO_GROUND;
            int y=pathGround(world,c.x(),c.z(),around);return y==Integer.MIN_VALUE||taken.contains(packCell(c.x(),y,c.z()))?PathPlanner.NO_GROUND:y;});
        var route=(painted==null ? PathPlanner.planOnGround(land,start,roads,width,height,obstacles) : PathPlanner.painted(plot::containsColumn,land,painted,roads,width,height)).blocks();
        int minX=route.stream().mapToInt(PathPlanner.Cell::x).min().orElseThrow(),maxX=route.stream().mapToInt(PathPlanner.Cell::x).max().orElseThrow()+1;
        int minZ=route.stream().mapToInt(PathPlanner.Cell::z).min().orElseThrow(),maxZ=route.stream().mapToInt(PathPlanner.Cell::z).max().orElseThrow()+1;
        int minY=route.stream().mapToInt(height::applyAsInt).min().orElseThrow(),maxY=route.stream().mapToInt(height::applyAsInt).max().orElseThrow()+2;
        var bounds=new NativeSnapshotStore.Bounds(minX,minY,minZ,maxX,maxY,maxZ);var files=snapshots();
        if(painted!=null&&(long)(maxX-minX)*(maxZ-minZ)*(maxY-minY)>32768)
            throw new IllegalArgumentException("Choose a shorter or flatter route.");
        var capture=files.capture(world,bounds,Set.of(),false,false);
        // Each path block is paved at its own ground height; a grass tuft or flower on top of it is cleared.
        Set<String> keys=new HashSet<>();Set<String> above=new HashSet<>();
        for(var cell:route){int y=height.applyAsInt(cell);keys.add((cell.x()-minX)+","+(y-minY)+","+(cell.z()-minZ));
            var top=ChunkSectionBlockUtil.blockType(world,cell.x(),y+1,cell.z());if(top!=null&&top!=BlockType.EMPTY&&!top.getId().equals("Empty")&&!taken.contains(packCell(cell.x(),y+1,cell.z())))above.add((cell.x()-minX)+","+(y+1-minY)+","+(cell.z()-minZ));}
        Set<String> all=new HashSet<>(keys);all.addAll(above);
        return new PathTerrain(bounds,capture,all,above,route.size());
    }
    public Preview removePath(World world,UUID property,UUID actor)throws IOException {
        var item=plugin.getServices().provenance().instances(property).stream().filter(i->i.state().equals("PLACED")&&"PATH".equals(i.nativeData().get("kind"))).findFirst().orElseThrow(()->new IllegalStateException("There is no placed path"));
        var plot=plotSnapshot(world,property);requireAccess(plot,actor,item.contentId(),"housing.road.manage");if(!item.owner().equals(HousingAccess.owner(plot)))throw new IllegalStateException("Path owner differs from plot owner");
        var files=snapshots();var placed=files.load(pointer(item.nativeData(),"after"));var original=files.load(pointer(item.nativeData(),"before"));
        var current=PropWork.world(world,()->files.capture(world,placed.bounds(),Set.of(),false,false));UUID operation=UUID.randomUUID();
        var before=files.save(operation+"-before.json",placed.bounds(),CellEdits.select(current,CellEdits.index(placed.document(),"blocks").keySet()));
        return new Preview(operation,actor,property,world.getName(),item.contentId(),"housing.road.manage","REMOVE_PATH","Remove this path and restore its saved ground",item,before,original,placed,item.nativeData(),Instant.now().plusSeconds(90));
    }
    public void confirm(World world,Preview preview)throws IOException {
        if(!world.getName().equals(preview.world)||Instant.now().isAfter(preview.expires))throw new IllegalStateException("Preview expired. Open a fresh preview.");
        var plot=plotSnapshot(world,preview.property);
        requireAccess(plot,preview.actor,preview.content,preview.capability);
        var services=plugin.getServices();var files=snapshots();
        if(preview.instance!=null){var current=services.provenance().find(preview.instance.id()).orElseThrow();if(current.revision()!=preview.instance.revision())throw new IllegalStateException("House or path changed after preview");}
        if(preview.kind.equals("PALETTE")) {
            for(var existing:services.provenance().instances(preview.property)) {
                if(!existing.state().equals("PLACED")||existing.id().equals(preview.instance.id()))continue;
                var bounds=files.load(pointer(existing.nativeData(),"after")).bounds();
                for(var value:preview.after.document().getArray("blocks")) {
                    var cell=value.asDocument();int x=preview.after.bounds().minX()+cell.getInt32("x").getValue(),y=preview.after.bounds().minY()+cell.getInt32("y").getValue(),z=preview.after.bounds().minZ()+cell.getInt32("z").getValue();
                    if(bounds.contains(x,y,z))throw new IllegalStateException("A catalog decoration overlaps a palette surface; pack it before applying this palette");
                }
            }
        }
        if(preview.kind.equals("PATH")) {
            var placed=services.provenance().instances(preview.property).stream().filter(i->i.state().equals("PLACED")).toList();
            if(placed.stream().anyMatch(i->"PATH".equals(i.nativeData().get("kind"))))throw new IllegalStateException("A path was placed after this preview");
        }
        if(preview.kind.equals("TERRAIN")) checkBrushStructures(plot,preview.after.bounds());
        var journal=services.journal();var op=journal.prepare(preview.operation,"CUSTOMIZE_"+preview.kind,HousingAccess.owner(plot),preview.property.toString());
        UUID instance=preview.instance==null?UUID.randomUUID():preview.instance.id();var manifest=new BsonDocument("before",new BsonString(preview.before.file().reference())).append("beforeHash",new BsonString(preview.before.file().sha256())).append("after",new BsonString(preview.after.file().reference())).append("afterHash",new BsonString(preview.after.file().sha256())).append("instance",new BsonString(instance.toString())).append("kind",new BsonString(preview.kind));
        manifest.put("world",new BsonString(world.getName()));
        if(preview.instance!=null){BsonDocument previous=new BsonDocument();preview.instance.nativeData().forEach((key,value)->previous.put(key,new BsonString(value)));manifest.put("previousDescriptor",previous);manifest.put("previousState",new BsonString(preview.instance.state()));manifest.put("previousSnapshot",new BsonString(preview.instance.snapshotRef()));manifest.put("previousProperty",new BsonString(preview.instance.propertyId().toString()));}
        try{var saved=files.files().write(preview.operation+"-customization.json",manifest.toJson().getBytes(StandardCharsets.UTF_8));op=journal.attachVerifiedSnapshot(op.id(),op.revision(),saved.reference(),saved.sha256());}
        catch(IOException|RuntimeException failure){journal.advance(op.id(),op.revision(),JournalService.State.CANCELLED);throw failure;}
        var applying=new java.util.concurrent.atomic.AtomicBoolean();
        try {
            PropWork.world(world,()->{
                var live=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(preview.property);
                if(live==null||!Objects.equals(HousingAccess.owner(plot),HousingAccess.owner(live)))
                    throw new IllegalStateException("Your plot changed. Open a fresh preview.");
                validateTerrain(world,live,preview,files);
                applying.set(true);
                files.apply(world,preview.after,preview.after.bounds().origin());
                files.verifyExact(world,preview.after,preview.after.bounds().origin(),Set.of(),false);
                return null;
            });
            NativePlacementTransactions.flush(world,preview.after.bounds());
            if(preview.kind.equals("PALETTE"))services.provenance().acknowledgeCustomization(instance,preview.instance.revision(),preview.descriptor);
            else if(preview.kind.equals("REMOVE_PATH"))services.provenance().acknowledgePacked(instance,preview.instance.revision(),NativeRelocationCoordinator.reference(preview.instanceAfter.file()));
            else if(preview.instance!=null)services.provenance().acknowledgeRestored(instance,preview.instance.revision(),preview.property,preview.descriptor);
            else if(!preview.kind.equals("TERRAIN")) services.provenance().recordVerifiedPlacement(instance,HousingAccess.owner(plot),preview.actor,preview.property,preview.content,"unlock:"+preview.content,preview.descriptor,"customization:"+preview.operation);
            op=journal.advance(op.id(),op.revision(),JournalService.State.WORLD_APPLIED);journal.advance(op.id(),op.revision(),JournalService.State.COMPLETED);
        }catch(Throwable failure){
            if(!applying.get()){
                journal.advance(op.id(),op.revision(),JournalService.State.CANCELLED);
                throw failure;
            }
            NativePlacementTransactions.lock(plugin,op.id());throw new IllegalStateException("Customization is locked for recovery; before and after snapshots are retained",failure);}
    }
    private void validateTerrain(World world,HubPlotRecord plot,Preview preview,NativeSnapshotStore files){
        if(preview.kind.equals("TERRAIN")){
            checkBrushLand(world,plot,preview.after.bounds());
            CellEdits.requireSame(files.capture(world,preview.before.bounds(),Set.of(),true,true),preview.before.document());
            return;
        }
        var currentRoads=plugin.getInfrastructure().structureRoads(world.getName());
        for(var cell:preview.after.document().getArray("blocks")){
            var c=cell.asDocument();int x=preview.after.bounds().minX()+c.getInt32("x").getValue(),z=preview.after.bounds().minZ()+c.getInt32("z").getValue();
            if(preview.kind.equals("REMOVE_PATH"))continue;
            if(!plot.containsColumn(x,z)&&!(preview.kind.equals("PATH")&&street(world,x,z))||plugin.getInfrastructure().protectedColumn(world.getName(),x,z))throw new IllegalStateException("Protected columns changed after preview");
            if(preview.kind.equals("PALETTE")&&!clearOfEdges(plot,x,z,currentRoads))throw new IllegalStateException("Road or border setbacks changed after preview");
        }
        if(!preview.kind.equals("REMOVE_PATH"))CellEdits.requireSame(files.capture(world,preview.before.bounds(),Set.of(),false,false),preview.before.document());
    }
    /** Operator recovery hook. Never restores over a third value or silently discards component/fluid edits. */
    public void rollback(World world,UUID operation)throws IOException {
        var services=plugin.getServices();var journal=services.journal();var op=journal.find(operation).orElseThrow();
        if(!op.kind().startsWith("CUSTOMIZE_")||Set.of(JournalService.State.COMPLETED,JournalService.State.CANCELLED).contains(op.state()))throw new IllegalStateException("This is not an unfinished customization");
        var files=snapshots();var manifest=BsonDocument.parse(new String(files.files().read(new SnapshotFiles.Saved(op.snapshotRef(),op.snapshotHash())),StandardCharsets.UTF_8));
        if(!world.getName().equals(manifest.getString("world").getValue()))throw new IllegalStateException("Recovery belongs to another world");
        var before=files.load(new SnapshotFiles.Saved(manifest.getString("before").getValue(),manifest.getString("beforeHash").getValue()));
        var after=files.load(new SnapshotFiles.Saved(manifest.getString("after").getValue(),manifest.getString("afterHash").getValue()));
        var actual=files.capture(world,before.bounds(),Set.of(),false,false);var currentCells=CellEdits.index(actual,"blocks");var beforeCells=CellEdits.index(before.document(),"blocks");var afterCells=CellEdits.index(after.document(),"blocks");
        var currentFluids=CellEdits.index(actual,"fluids");var beforeFluids=CellEdits.index(before.document(),"fluids");var afterFluids=CellEdits.index(after.document(),"fluids");
        UUID instance=UUID.fromString(manifest.getString("instance").getValue());var record=services.provenance().find(instance).orElse(null);
        if(record!=null&&(!record.owner().equals(op.owner())||!record.propertyId().toString().equals(op.detail())&&!record.propertyId().toString().equals(manifest.getString("previousProperty",new BsonString(op.detail())).getValue())))throw new IllegalStateException("Customization provenance changed ownership");
        if(op.state()!=JournalService.State.RECOVERY_REQUIRED)op=journal.advance(operation,op.revision(),JournalService.State.RECOVERY_REQUIRED);
        files.apply(world,before,before.bounds().origin());files.verify(world,before,before.bounds().origin(),Set.of(),false);NativePlacementTransactions.flush(world,before.bounds());
        if(record!=null) {
            Map<String,String> previous=new HashMap<>();manifest.getDocument("previousDescriptor",new BsonDocument()).forEach((key,value)->previous.put(key,value.asString().getValue()));
            String previousState=manifest.getString("previousState",new BsonString("ABSENT")).getValue();
            if(previousState.equals("PLACED")) {
                if(record.state().equals("PACKED"))record=services.provenance().acknowledgeRestored(instance,record.revision(),record.propertyId(),previous);
                else services.provenance().acknowledgeCustomization(instance,record.revision(),previous);
            }else if(record.state().equals("PLACED")) {
                if(!previous.isEmpty())record=services.provenance().acknowledgeCustomization(instance,record.revision(),previous);
                String snapshot=manifest.getString("previousSnapshot",new BsonString("")).getValue();if(snapshot.isBlank())snapshot=NativeRelocationCoordinator.reference(after.file());
                services.provenance().acknowledgePacked(instance,record.revision(),snapshot);
            }
        }
        op=journal.find(operation).orElseThrow();journal.advance(operation,op.revision(),JournalService.State.CANCELLED);
    }
    private static SnapshotFiles.Saved pointer(Map<String,String> data,String key){return new SnapshotFiles.Saved(data.get(key),data.get(key+"Hash"));}
    /** Palette blocks follow the house rules: inside the plot, with any setback set for hex plots, and off the roads. */
    private static boolean clearOfEdges(HubPlotRecord plot,int x,int z,java.util.List<PlotRect> roads){
        if(plot.isHex())return com.hexvane.eterniamod.placement.HexPlacement.structure(plot.getCells(),new PlotRect(x,z,1,1),roads,com.hexvane.eterniamod.hexplots.HexPlotSettings.current().houseSetback())==null;
        return HousingRules.structure(rect(plot),new PlotRect(x,z,1,1),roads).valid();
    }
    private static PlotRect rect(HubPlotRecord plot){var p=plot.getFootprint();return new PlotRect(p.getMinX(),p.getMinZ(),p.getMaxX()-p.getMinX()+1,p.getMaxZ()-p.getMinZ()+1);}
    private static void checkPaletteBlocks(String from, String to) {
        var assets = BlockType.getAssetMap();
        var original = assets.getAsset(from);
        var replacement = assets.getAsset(to);
        if (original != null && replacement != null && from.endsWith("_Stairs") && to.endsWith("_Stairs")
                && original.getBlockEntity() == null && replacement.getBlockEntity() == null
                && original.getCustomModel() != null && original.getCustomModel().equals(replacement.getCustomModel())
                && Objects.equals(original.getHitboxType(), replacement.getHitboxType())) return;
        simpleBlock(from);
        simpleBlock(to);
    }
    private static void simpleBlock(String id){var block=BlockType.getAssetMap().getAsset(id);if(block==null||!block.isCubeDrawType()||block.getBlockEntity()!=null)throw new IllegalStateException("Customization requires a valid plain cube block: "+id);}
    /**
     * Before a plot is packed, the stretch of its path that runs outside the plot (across the road hexagon to the road) is
     * put back to its saved ground, so moving the plot never leaves a strip of path behind.
     */
    public void beforePack(World world,com.hexvane.eterniamod.hub.HubPlotRecord plot){
        for(var item:plugin.getServices().provenance().instances(plot.getPlotId())){
            if(!item.state().equals("PLACED")||!"PATH".equals(item.nativeData().get("kind")))continue;
            try{
                var files=snapshots();var before=files.load(pointer(item.nativeData(),"before"));var b=before.bounds();
                Set<String> outside=new HashSet<>();
                for(var value:before.document().getArray("blocks")){var c=value.asDocument();int x=b.minX()+c.getInt32("x").getValue(),z=b.minZ()+c.getInt32("z").getValue();if(!plot.containsColumn(x,z))outside.add(CellEdits.key(c));}
                if(outside.isEmpty())continue;
                var saved=files.save(UUID.randomUUID()+"-path-outside.json",b,CellEdits.select(before.document(),outside));
                com.hexvane.eterniamod.placement.PropWork.world(world, () -> { files.apply(world,saved,b.origin()); return null; });NativePlacementTransactions.flush(world,b);
            }catch(Exception e){plugin.getLogger().atWarning().withCause(e).log("Could not put back the path outside plot %s",plot.getPlotId());}
        }
    }
    /** Public road hexagon land, where a path may run on to meet the road. */
    private boolean street(World world,int x,int z){var view=com.hexvane.eterniamod.hexplots.HexLand.view(plugin,world).orElse(null);return view!=null&&view.isStreet(view.lattice().cellAt(x,z));}
    private static long packCell(int x,int y,int z){return ((long)x&0x3FFFFFL)<<42|((long)z&0x3FFFFFL)<<20|((long)y&0xFFFFFL);}
    /** How far, in blocks, a path may wander from where it starts. */
    static final int PATH_SEARCH=320;
    /** The ground a path block can sit on near height {@code around}: natural ground with only air or plants above it. */
    private int pathGround(World world,int x,int z,int around){
        if(!ChunkSectionBlockUtil.isChunkInMemory(world,x,z))return Integer.MIN_VALUE;
        for(int y=around+6;y>=around-6;y--){if(y<0||y>316)continue;var block=ChunkSectionBlockUtil.blockType(world,x,y,z);if(block==null||!block.isCubeDrawType()||block.getBlockEntity()!=null)continue;
            String id=block.getId();if(!(id.startsWith("Soil_")||id.startsWith("Grass_")||id.startsWith("Sand_")||id.equals("Rock_Stone_Cobble")||id.equals("Rock_Stone")))return Integer.MIN_VALUE;
            if(clear(world,x,y+1,z)&&clear(world,x,y+2,z))return y;return Integer.MIN_VALUE;
        }return Integer.MIN_VALUE;
    }
    /** Air, or a plant a path may clear (grass, flowers, small bushes). */
    private boolean clear(World world,int x,int y,int z){if(empty(world,x,y,z))return true;var block=ChunkSectionBlockUtil.blockType(world,x,y,z);
        return block!=null&&block.getBlockEntity()==null&&com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks.isGrowth(block.getId())&&!com.hexvane.eterniamod.hexplots.terraform.TerraformBlocks.isTreeWood(block.getId());}
    private int surface(World world,int x,int z,int baseline){
        if(!ChunkSectionBlockUtil.isChunkInMemory(world,x,z))return Integer.MIN_VALUE;
        for(int y=baseline+1;y>=baseline-3;y--){if(y<0||y>316)continue;var block=ChunkSectionBlockUtil.blockType(world,x,y,z);if(block==null||!block.isCubeDrawType()||block.getBlockEntity()!=null)continue;
            String id=block.getId();if(!(id.startsWith("Soil_")||id.startsWith("Grass_")||id.startsWith("Sand_")||id.equals("Rock_Stone_Cobble")||id.equals("Rock_Stone")))continue;
            if(empty(world,x,y+1,z)&&empty(world,x,y+2,z))return y;
        }return Integer.MIN_VALUE;
    }
    private boolean empty(World world,int x,int y,int z){if(ChunkSectionBlockUtil.sectionRefAt(world,x,y,z)==null)return false;var block=ChunkSectionBlockUtil.blockType(world,x,y,z);return block==null||block==BlockType.EMPTY||block.getMaterial()==com.hypixel.hytale.protocol.BlockMaterial.Empty;}
    @Override public void close(){closed=true;CustomizationBootstrap.stop();}
}

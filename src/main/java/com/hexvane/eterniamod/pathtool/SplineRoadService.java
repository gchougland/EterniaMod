package com.hexvane.eterniamod.pathtool;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.customization.CustomizationCatalog;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.housing.relocation.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.setup.*;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.bson.*;
import static com.hexvane.eterniamod.pathtool.SplineRoadStore.*;

/** One durable road operation covers exact terrain cells and exact public-infrastructure row runs. */
final class SplineRoadService {
    record Plan(List<SplineGeometry.Cell> cells,List<SplineGeometry.Cell> connections,Map<SplineGeometry.Column,String> invalid,List<SplineGeometry.Cell> above){boolean valid(){return !cells.isEmpty()&&invalid.isEmpty();}List<SplineGeometry.Cell> previewCells(){var all=new ArrayList<>(cells);all.addAll(connections);return List.copyOf(all);}}
    record Review(UUID actor,Road expected,Road pending,HousingInfrastructure.Snapshot infrastructure,HousingInfrastructure.WorldPlan nextPlan,Instant expires){}
    record Write(String world,UUID road,Set<String> areas,Set<SplineGeometry.Column> cells){}
    private static final ThreadLocal<Write> WRITING=new ThreadLocal<>();
    private final EterniaModPlugin plugin;private final SplineRoadStore registry;private final CustomizationCatalog catalog;private final RoadStyleStore styleStore;
    private volatile Map<UUID,Road> emergency=Map.of();
    private record PendingIndex(Map<UUID,Road> authority,Map<UUID,Road> emergency,Map<String,Map<SplineGeometry.Column,Set<UUID>>> columns,Map<String,List<PlotRect>> rectangles){}
    private volatile PendingIndex pendingIndex;
    SplineRoadService(EterniaModPlugin plugin)throws IOException{
        this.plugin=plugin;registry=new SplineRoadStore(plugin.getDataDirectory().resolve("spline-roads"));catalog=new CustomizationCatalog(plugin.getDataDirectory());styleStore=new RoadStyleStore(plugin.getDataDirectory().resolve("road-styles.json"),catalog.paths().stream().map(s->RoadStyle.uniform(s.id(),s.name(),s.blockId())).toList());
        for(var road:registry.all()){
            if(road.current()!=null)verifyVersion(road.id(),road.current());
            if(road.change()!=null){metadata(road.change().before(),road.change().cells(),null);metadata(road.change().after(),road.change().cells(),null);if(road.change().next()!=null)verifyVersion(road.id(),road.change().next());}
            if(road.state()==State.ACTIVE){
                // A world that was deleted and set up again keeps none of its old road areas: leave its old roads for
                // /e admin setup forget instead of refusing to start. A partial match is still a broken save.
                var world=plugin.getInfrastructure().world(road.world()).orElse(null);
                if(world==null||!road.current().areas().isEmpty()&&road.current().areas().keySet().stream().noneMatch(world.areas()::containsKey)){
                    plugin.getLogger().atWarning().log("Road %s belongs to world %s, which no longer has its road areas. If that world was deleted on purpose, /e admin setup forget %s clears its old records.",road.id(),road.world(),road.world());
                    continue;
                }
                for(var area:road.current().areas().entrySet())if(!Objects.equals(world.areas().get(area.getKey()),new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,area.getValue())))throw new IOException("Authored road infrastructure differs from its saved footprint; preserve road generations and restore matching infrastructure before startup");}
        }
    }
    private NativeSnapshotStore files(){return NativePlacementTransactions.snapshots(plugin);}
    /** Every saved road record for one world, whatever its state. */
    int count(String world){return (int)roads().stream().filter(r->r.world().equals(world)).count();}
    /** True while a road in the world is mid write and needs recovery first. */
    boolean pending(String world){return roads().stream().anyMatch(r->r.world().equals(world)&&r.state()==State.PENDING);}
    /** Admin forget: drops every saved road of a world. Terrain and infrastructure are left alone. */
    synchronized int forget(String world)throws IOException{
        if(pending(world))throw new IllegalStateException("A road in "+world+" was left unfinished. Stand in "+world+" and run /e admin town roads recover first.");
        int removed=registry.removeWorld(world);
        var remaining=new HashMap<>(emergency);remaining.values().removeIf(r->r.world().equals(world));emergency=Map.copyOf(remaining);
        return removed;
    }
    List<Road> roads(){var all=new TreeMap<UUID,Road>();registry.all().forEach(r->all.put(r.id(),r));all.putAll(emergency);return List.copyOf(all.values());}
    Road find(UUID id){var r=emergency.get(id);return r!=null?r:registry.get(id);}
    List<RoadStyle> styles(){return styleStore.all();}
    void saveStyle(UUID actor,RoadStyle style,long expected)throws IOException{SetupAccess.require(actor);style.blocks().forEach(SplineRoadService::plain);styleStore.save(style,expected);}
    PublicRoadNetwork network(String world,HousingInfrastructure.WorldPlan plan,Version extra){
        if(plan==null)return PublicRoadNetwork.rectangles(List.of());
        var versions=new ArrayList<Version>();if(extra!=null)versions.add(extra);
        for(var r:roads())if(r.world().equals(world)){if(r.current()!=null)versions.add(r.current());if(r.change()!=null&&r.change().next()!=null)versions.add(r.change().next());}
        var covered=new HashSet<String>();var routes=new ArrayList<PublicRoadNetwork.Route>();
        for(var v:versions)if(v.areas().entrySet().stream().allMatch(e->Objects.equals(plan.areas().get(e.getKey()),new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,e.getValue())))&&Collections.disjoint(covered,v.areas().keySet())){
            covered.addAll(v.areas().keySet());var surface=new ArrayList<>(v.areas().values());for(var c:v.connections())surface.add(new PlotRect(c.x(),c.z(),1,1));
            routes.add(new PublicRoadNetwork.Route(surface,SplineGeometry.sample(v.nodes()).stream().map(n->new PublicRoadNetwork.Point(n.x(),n.z())).toList()));
        }
        plan.areas().forEach((id,a)->{if(a.kind()==HousingInfrastructure.AreaKind.ROAD&&!covered.contains(id))routes.add(PublicRoadNetwork.rectangle(a.rect()));});
        return new PublicRoadNetwork(routes);
    }
    void validateConnections(String world,HousingInfrastructure.WorldPlan after,UUID ignored){RoadConnectionRules.preserveProtection(after,connections(world,ignored));}
    private List<SplineGeometry.Cell> connections(String world,UUID ignored){return roads().stream().filter(r->r.world().equals(world)&&r.state()!=State.REMOVED&&!r.id().equals(ignored)).flatMap(r->RoadConnectionRules.connections(r).stream()).toList();}
    static boolean mayWriteArea(String world,String area,int x,int z){var scope=WRITING.get();return scope!=null&&scope.world.equals(world)&&scope.areas.contains(area)&&scope.cells.contains(new SplineGeometry.Column(x,z));}
    boolean pendingColumn(String world,int x,int z){var owners=index().columns().getOrDefault(world,Map.of()).get(new SplineGeometry.Column(x,z));if(owners==null)return false;var scope=WRITING.get();return scope==null||!scope.world().equals(world)||owners.size()!=1||!owners.contains(scope.road());}
    List<PlotRect> pendingRects(String world){return index().rectangles().getOrDefault(world,List.of());}
    private PendingIndex index(){
        var authority=registry.projection();var overrides=emergency;var current=pendingIndex;if(current!=null&&current.authority()==authority&&current.emergency()==overrides)return current;
        var merged=new HashMap<>(authority);merged.putAll(overrides);var mutable=new HashMap<String,Map<SplineGeometry.Column,Set<UUID>>>();
        for(var road:merged.values())if(road.state()==State.PENDING){var columns=mutable.computeIfAbsent(road.world(),ignored->new HashMap<>());for(var cell:road.protectedCells())columns.computeIfAbsent(cell.column(),ignored->new HashSet<>()).add(road.id());}
        var columns=new HashMap<String,Map<SplineGeometry.Column,Set<UUID>>>();var rectangles=new HashMap<String,List<PlotRect>>();
        mutable.forEach((world,cells)->{var immutable=new HashMap<SplineGeometry.Column,Set<UUID>>();cells.forEach((column,owners)->immutable.put(column,Set.copyOf(owners)));columns.put(world,Map.copyOf(immutable));rectangles.put(world,SplineGeometry.rectangles(immutable.keySet()));});
        current=new PendingIndex(authority,overrides,Map.copyOf(columns),Map.copyOf(rectangles));pendingIndex=current;return current;
    }
    Plan plan(World world,List<SplineGeometry.Node> nodes,int width,UUID editing){
        return plan(world,nodes,width,editing,true);
    }
    Plan preview(World world,List<SplineGeometry.Node> nodes,int width,UUID editing){return plan(world,nodes,width,editing,false);}
    private Plan plan(World world,List<SplineGeometry.Node> nodes,int width,UUID editing,boolean authoritative){
        requireWorld(world);
        var materials=pavingMaterials();var hints=SplineGeometry.footprint(nodes,width);var cells=new ArrayList<SplineGeometry.Cell>();var connections=new ArrayList<SplineGeometry.Cell>();var invalid=new LinkedHashMap<SplineGeometry.Column,String>();var forbidden=forbidden(world,authoritative);var publicRoads=connectionRoads(world,editing);
        for(var hint:hints){var c=hint.column();boolean shared=publicRoads.contains(c.x(),c.z(),null);Integer y=ground(world,c.x(),c.z(),hint.y(),shared,materials);if(y==null){int middle=(int)Math.floor(Math.max(0,Math.min(316,hint.y())));boolean loaded=ChunkSectionBlockUtil.sectionRefAt(world,c.x(),middle,c.z())!=null&&ChunkSectionBlockUtil.sectionRefAt(world,c.x(),Math.max(0,middle-24),c.z())!=null;invalid.put(c,loaded?"There is no solid ground for the road near "+c.x()+", "+c.z():"Load the ground under every part of the road");continue;}var cell=new SplineGeometry.Cell(c.x(),y,c.z());if(shared)connections.add(cell);else cells.add(cell);String problem=cellProblem(world,cell,forbidden,shared,materials);if(problem!=null)invalid.put(c,problem);}
        // This is a WorldEditor tool: follow each terrain column without imposing a slope limit,
        // including across the road's width. Only placed props obstruct entity clearance.
        var all=new ArrayList<>(cells);all.addAll(connections);var heights=new HashMap<SplineGeometry.Column,Integer>();all.forEach(c->heights.put(c.column(),c.y()));
        world.getEntityStore().getStore().forEachChunk(TransformComponent.getComponentType(),(chunk,commands)->{for(int i=0;i<chunk.size();i++){if(chunk.getComponent(i,Player.getComponentType())!=null||chunk.getComponent(i,com.hypixel.hytale.server.npc.components.NPCComponent.getComponentType())!=null||chunk.getComponent(i,com.hypixel.hytale.server.core.modules.entity.item.ItemComponent.getComponentType())!=null&&chunk.getComponent(i,com.hypixel.hytale.server.core.entity.entities.BlockEntity.getComponentType())==null)continue;var p=chunk.getComponent(i,TransformComponent.getComponentType()).getPosition();var column=new SplineGeometry.Column((int)Math.floor(p.x),(int)Math.floor(p.z));var floor=heights.get(column);if(floor!=null&&p.y>=floor)invalid.put(column,"Move placed props out of the road");}});
        if(cells.isEmpty()&&!connections.isEmpty())invalid.put(connections.getFirst().column(),"Extend beyond the existing road to create new ground");if(!authoritative)return new Plan(List.copyOf(cells),List.copyOf(connections),Map.copyOf(invalid),List.of());var clearance=RoadClearance.scan(world,cells);invalid.putAll(clearance.invalid());return new Plan(List.copyOf(cells),List.copyOf(connections),Map.copyOf(invalid),clearance.blocks());
    }
    synchronized Review review(World world,UUID actor,List<SplineGeometry.Node> nodes,int width,String styleId,UUID editing)throws Exception{
        return review(world,actor,nodes,width,styleId,editing,null);
    }
    synchronized Review review(World world,UUID actor,List<SplineGeometry.Node> nodes,int width,String styleId,UUID editing,UUID initialId)throws Exception{
        SetupAccess.require(actor);world.getEntityStore().getStore().assertThread();requireWorld(world);
        var style=styles().stream().filter(s->s.id().equals(styleId)).findFirst().orElseThrow(()->new IllegalStateException("Unknown road style"));style.blocks().forEach(SplineRoadService::plain);
        Road current=editing==null?null:find(editing);if(editing!=null&&(current==null||current.state()!=State.ACTIVE||!current.world().equals(world.getName())))throw new IllegalStateException("The selected road changed; reopen it");
        var plan=plan(world,nodes,width,editing);if(!plan.valid())throw new IllegalStateException(plan.invalid().values().stream().findFirst().orElse("Add at least two nodes"));
        UUID id=current==null?(initialId==null?UUID.randomUUID():initialId):current.id();if(current==null&&find(id)!=null)throw new IllegalStateException("This road receipt already exists");long rev=current==null?0:current.revision();var floors=new HashMap<SplineGeometry.Column,Integer>();plan.cells().forEach(c->floors.put(c.column(),c.y()));var retained=current==null?List.<SplineGeometry.Cell>of():current.current().snapshotCells().stream().filter(c->floors.containsKey(c.column())&&c.y()>floors.get(c.column())+2).toList();var above=union(plan.above(),retained).stream().filter(c->c.y()>floors.get(c.column())+2).toList();var nextCells=union(SparseRoadSnapshots.withClearance(plan.cells(),2),above);var union=union(current==null?List.of():current.current().snapshotCells(),nextCells);var bounds=SparseRoadSnapshots.bounds(union);
        var scope=scope(world,id,current==null?Set.of():current.current().areas().keySet(),union);
        RoadClearance.requireLoaded(world,union);BsonDocument actual=scoped(scope,()->SparseRoadSnapshots.capture(files(),world,union));plainSnapshot(actual);plainGround(actual,bounds,plan.cells());
        if(current!=null){var expected=files().load(current.current().after());SparseRoadSnapshots.requireSame(SparseRoadSnapshots.select(actual,bounds,current.current().snapshotCells()),expected.document(),null);}
        var original=actual.clone();if(current!=null)SparseRoadSnapshots.overlay(original,bounds,files().load(current.current().before()));
        RoadClearance.validateSavedObjects(original,bounds,plan.cells());var nextOriginal=SparseRoadSnapshots.select(original,bounds,nextCells);var painted=nextOriginal.clone();paint(painted,SparseRoadSnapshots.bounds(nextCells),plan.cells(),RoadStyle.surface(nodes,width,plan.cells(),style.columns(),style.blockId()),RoadSlabs.available(style.blocks()));
        String operation=UUID.randomUUID().toString();var nextBounds=SparseRoadSnapshots.bounds(nextCells);var savedOriginal=files().save(operation+"-original.json",nextBounds,nextOriginal);var savedPainted=files().save(operation+"-painted.json",nextBounds,painted);
        var next=new Version(nodes,width,style.id(),style.blockId(),plan.cells(),areas(id,plan.cells()),savedOriginal.file(),savedPainted.file(),plan.connections(),2,above,style.columns(),RoadSlabs.available(style.blocks()));
        var desired=original.clone();SparseRoadSnapshots.overlay(desired,bounds,savedPainted);
        var before=files().save(operation+"-before.json",bounds,actual);var after=files().save(operation+"-after.json",bounds,desired);
        var pending=new Road(id,actor,world.getName(),rev+1,State.PENDING,current==null?null:current.current(),new Change(before.file(),after.file(),union,next));
        var snapshot=plugin.getInfrastructure().snapshot();var nextPlan=infrastructure(world,current==null?null:current.current(),next,snapshot,id);return new Review(actor,current,pending,snapshot,nextPlan,Instant.now().plusSeconds(90));
    }
    synchronized Review reviewRemoval(World world,UUID actor,UUID id)throws Exception{
        SetupAccess.require(actor);var current=find(id);if(current==null||!current.world().equals(world.getName())||current.state()==State.REMOVED)throw new IllegalStateException("The road is no longer available");
        if(current.state()==State.PENDING)throw new IllegalStateException("Use Recover to restore the interrupted road first");
        var snapshot=plugin.getInfrastructure().snapshot();var nextPlan=infrastructure(world,current.current(),null,snapshot,id);var v=current.current();RoadClearance.requireLoaded(world,v.snapshotCells());
        var pending=new Road(id,actor,world.getName(),current.revision()+1,State.PENDING,v,new Change(v.after(),v.before(),v.snapshotCells(),null));return new Review(actor,current,pending,snapshot,nextPlan,Instant.now().plusSeconds(90));
    }
    synchronized void confirm(World world,Review review)throws Exception{
        SetupAccess.require(review.actor());world.getEntityStore().getStore().assertThread();var pending=review.pending();if(Instant.now().isAfter(review.expires())||!world.getName().equals(pending.world())||!Objects.equals(find(pending.id()),review.expected()))throw new IllegalStateException("Road preview expired or changed. Review again");
        var snapshot=plugin.getInfrastructure().snapshot();if(snapshot.revision()!=review.infrastructure().revision())throw new IllegalStateException("World infrastructure changed; review again");
        var nextPlan=infrastructure(world,pending.current(),pending.change().next(),snapshot,pending.id());
        if(pending.change().next()!=null){var next=pending.change().next();plain(next.block());next.palette().stream().flatMap(Collection::stream).filter(s->!s.isEmpty()).distinct().forEach(SplineRoadService::plain);var fresh=plan(world,next.nodes(),next.width(),pending.current()==null?null:pending.id());if(!fresh.valid()||!fresh.cells().equals(next.cells())||!fresh.connections().equals(next.connections())||!new HashSet<>(next.snapshotCells()).containsAll(fresh.above()))throw new IllegalStateException("Ground or protected areas changed after preview");}
        RoadClearance.requireLoaded(world,pending.change().cells());var before=files().load(pending.change().before());var after=files().load(pending.change().after());var allowed=areaIds(pending);var scope=scope(world,pending.id(),allowed,pending.change().cells());
        boolean removing=pending.change().next()==null;
        if(!removing)scoped(scope,()->{SparseRoadSnapshots.requireSame(SparseRoadSnapshots.capture(files(),world,pending.change().cells()),before.document(),null);return null;});
        registry.put(pending.revision()-1,pending);
        try{scoped(scope,()->{files().apply(world,after,after.bounds().origin());if(removing)check(world,after,pending.change().cells(),pending.id());else verify(world,after,pending.change().cells());flush(world,pending.change().cells());return null;});
            plugin.getInfrastructure().saveWorld(snapshot.revision(),world.getName(),nextPlan);
            var completed=new Road(pending.id(),pending.actor(),pending.world(),pending.revision()+1,pending.change().next()==null?State.REMOVED:State.ACTIVE,pending.change().next(),null);registry.put(pending.revision(),completed);
        }catch(Throwable failure){retain(pending);throw new IllegalStateException("Road edit was interrupted. Its exact cells stay protected; use Recover in the road tool",failure);}
    }
    synchronized void recover(World world,UUID actor,UUID id)throws Exception{
        SetupAccess.require(actor);world.getEntityStore().getStore().assertThread();var road=find(id);if(road==null||road.state()!=State.PENDING||!road.world().equals(world.getName()))throw new IllegalStateException("This road has no pending recovery");
        RoadClearance.requireLoaded(world,road.change().cells());var before=files().load(road.change().before());var after=files().load(road.change().after());var snapshot=plugin.getInfrastructure().snapshot();var currentPlan=snapshot.worlds().get(world.getName());var desired=rollbackInfrastructure(world,road,snapshot);
        var scope=scope(world,road.id(),areaIds(road),road.change().cells());
        try{scoped(scope,()->{files().apply(world,before,before.bounds().origin());check(world,before,road.change().cells(),road.id());flush(world,road.change().cells());return null;});
            if(!desired.equals(currentPlan))plugin.getInfrastructure().saveWorld(snapshot.revision(),world.getName(),desired);
            var restored=new Road(road.id(),actor,road.world(),road.revision()+1,road.current()==null?State.REMOVED:State.ACTIVE,road.current(),null);registry.put(road.revision(),restored);var remaining=new HashMap<>(emergency);remaining.remove(id);emergency=Map.copyOf(remaining);
        }catch(Throwable failure){retain(road);throw new IllegalStateException("Recovery retained the road lock: "+failure.getMessage(),failure);}
    }
    /**
     * Last resort for a road whose build stopped halfway and whose ground has changed since, so it can no longer be put
     * back: lifts its lock and drops its half finished registration (an edited road keeps its earlier version), leaving
     * the ground exactly as it is. Nothing is overwritten.
     */
    synchronized void release(World world,UUID actor,UUID id)throws Exception{
        SetupAccess.require(actor);world.getEntityStore().getStore().assertThread();
        var road=find(id);
        if(road==null||road.state()!=State.PENDING||!road.world().equals(world.getName()))throw new IllegalStateException("This road has no unfinished work to release");
        var snapshot=plugin.getInfrastructure().snapshot();var current=snapshot.worlds().get(world.getName());
        if(current!=null){
            var areas=new TreeMap<>(current.areas());
            for(String area:areaIds(road))areas.remove(area);
            if(road.current()!=null)road.current().areas().forEach((name,rect)->areas.put(name,new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,rect)));
            var desired=current.withAreas(areas);
            if(!desired.equals(current))plugin.getInfrastructure().saveWorld(snapshot.revision(),world.getName(),desired);
        }
        registry.put(road.revision(),new Road(road.id(),actor,road.world(),road.revision()+1,road.current()==null?State.REMOVED:State.ACTIVE,road.current(),null));
        var remaining=new HashMap<>(emergency);remaining.remove(id);emergency=Map.copyOf(remaining);
        plugin.getLogger().atWarning().log("Administrator %s released unfinished road %s in %s; its ground was left as it was",actor,id,world.getName());
    }
    /**
     * Takes a set of roads away together when they cannot be removed one at a time: their junctions rest on each other,
     * or one road's ground was changed since it was built. Their registrations go in one save, then each road's original
     * ground is written back over it, newest first, without first checking the ground still matches. Roads outside the
     * set must not join onto them. Returns how many roads' ground could not be written back.
     */
    synchronized int forceRemove(World world,UUID actor,List<UUID> newestFirst)throws Exception{
        SetupAccess.require(actor);world.getEntityStore().getStore().assertThread();
        var ids=new HashSet<>(newestFirst);var roads=new ArrayList<Road>();
        for(var id:newestFirst){var road=find(id);if(road!=null&&road.state()!=State.REMOVED&&road.world().equals(world.getName()))roads.add(road);}
        if(roads.isEmpty())return 0;
        var snapshot=plugin.getInfrastructure().snapshot();var current=snapshot.worlds().get(world.getName());
        if(current!=null){
            var areas=new TreeMap<>(current.areas());
            for(var road:roads)for(String area:areaIds(road))areas.remove(area);
            var desired=current.withAreas(areas);
            var outside=roads().stream().filter(r->r.world().equals(world.getName())&&r.state()!=State.REMOVED&&!ids.contains(r.id())).flatMap(r->RoadConnectionRules.connections(r).stream()).toList();
            RoadConnectionRules.preserveProtection(desired,outside);
            if(!desired.equals(current))plugin.getInfrastructure().saveWorld(snapshot.revision(),world.getName(),desired);
        }
        var remaining=new HashMap<>(emergency);
        for(var road:roads){registry.put(road.revision(),new Road(road.id(),actor,road.world(),road.revision()+1,State.REMOVED,null,null));remaining.remove(road.id());}
        emergency=Map.copyOf(remaining);
        int missed=0;
        for(var road:roads){
            var v=road.current();if(v==null)continue;
            try{var before=files().load(v.before());files().apply(world,before,before.bounds().origin());flush(world,v.snapshotCells());}
            catch(Exception e){missed++;plugin.getLogger().atWarning().withCause(e).log("Could not write back the ground under removed road %s",road.id());}
        }
        plugin.getLogger().atWarning().log("Administrator %s took away %d joined roads in %s directly",actor,roads.size(),world.getName());
        return missed;
    }
    private void retain(Road road){var next=new HashMap<>(emergency);next.put(road.id(),road);emergency=Map.copyOf(next);}
    private HousingInfrastructure.WorldPlan infrastructure(World world,Version old,Version next,HousingInfrastructure.Snapshot snapshot,UUID id){
        RoadConnectionRules.preserveSurface(old,next,connections(world.getName(),id));
        var before=Objects.requireNonNull(snapshot.worlds().get(world.getName()),"Configure this world first");var areas=new TreeMap<>(before.areas());
        if(old!=null)for(var entry:old.areas().entrySet()){if(!Objects.equals(areas.get(entry.getKey()),new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,entry.getValue())))throw new IllegalStateException("An authored road area changed outside the tool; operator review is required");areas.remove(entry.getKey());}
        if(next!=null)next.areas().forEach((name,rect)->{if(areas.putIfAbsent(name,new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,rect))!=null)throw new IllegalStateException("Authored road area name is already in use");});
        var after=before.withAreas(areas);validateConnections(world.getName(),after,id);validateInfrastructure(world,before,after,id,next);return after;
    }
    private HousingInfrastructure.WorldPlan rollbackInfrastructure(World world,Road road,HousingInfrastructure.Snapshot snapshot){
        var before=snapshot.worlds().get(world.getName());var areas=new TreeMap<>(before.areas());var ids=areaIds(road);var old=road.current()==null?Map.<String,PlotRect>of():road.current().areas();var next=road.change().next()==null?Map.<String,PlotRect>of():road.change().next().areas();
        for(String id:ids){var found=areas.get(id);var oldValue=old.containsKey(id)?new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,old.get(id)):null;var newValue=next.containsKey(id)?new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,next.get(id)):null;if(!Objects.equals(found,oldValue)&&!Objects.equals(found,newValue))throw new IllegalStateException("Road infrastructure contains an unrecognized edit");areas.remove(id);}
        old.forEach((name,rect)->areas.put(name,new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.ROAD,rect)));var after=before.withAreas(areas);validateConnections(world.getName(),after,road.id());validateInfrastructure(world,before,after,road.id(),road.current());return after;
    }
    private void validateInfrastructure(World world,HousingInfrastructure.WorldPlan before,HousingInfrastructure.WorldPlan after,UUID ignore,Version next){
        // Rectangle anchors and hex plots (cell exact), the same collection the setup review uses.
        var claimSet=com.hexvane.eterniamod.setup.InfrastructureSetup.claims(plugin,world);
        var pending=new ArrayList<>(com.hexvane.eterniamod.guildroads.GuildRoads.roadRects(world.getName()));pending.addAll(com.hexvane.eterniamod.setup.paving.RoadPaving.protectedRects(world.getName()));for(var r:roads())if(r.state()==State.PENDING&&!r.id().equals(ignore)&&r.world().equals(world.getName()))pending.addAll(SplineGeometry.rectangles(r.protectedCells().stream().map(SplineGeometry.Cell::column).toList()));
        InfrastructureRules.validate(before,after,claimSet.rects(),claimSet.hex(),pending,network(world.getName(),before,null),network(world.getName(),after,next));ManagedHubServices.validateInfrastructure(world,after);
    }
    private List<PlotRect> forbidden(World world,boolean authoritative){
        var result=new ArrayList<PlotRect>();
        result.addAll(com.hexvane.eterniamod.guildroads.GuildRoads.roadRects(world.getName()));result.addAll(com.hexvane.eterniamod.setup.paving.RoadPaving.protectedRects(world.getName()));result.addAll(pendingRects(world.getName()));
        // Hex plots are checked cell by cell in cellProblem: their boxes overlap their neighbours' free hexagons.
        EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).listPlots().forEach(p->{if(!p.isHex())result.add(NativeHousingChecks.rect(p.getFootprint()));});
        if (authoritative) {
            for (var property : plugin.getServices().housing().reservedPropertiesNow(world.getName())) {
                var location = property.location();
                if (!location.isHex()) result.add(location.box());
            }
        }
        return result;
    }
    /** Every registered road and plaza except the edited road's own, indexed by place. */
    private com.hexvane.eterniamod.housing.AreaIndex connectionRoads(World world,UUID editing){var edited=editing==null?null:find(editing);Set<String> own=edited==null||edited.current()==null?Set.of():edited.current().areas().keySet();
        var areas=new HashMap<>(plugin.getInfrastructure().world(world.getName()).orElseThrow().areas());areas.keySet().removeAll(own);return new com.hexvane.eterniamod.housing.AreaIndex(areas);}
    private String cellProblem(World world,SplineGeometry.Cell cell,List<PlotRect> forbidden,boolean shared,Set<String> materials){
        if(!shared&&ManagedHubServices.intersectsManaged(world.getName(),new PlotRect(cell.x(),cell.z(),1,1)))return "Move the road around the portal or service NPC";
        if(forbidden.stream().anyMatch(r->r.contains(cell.x(),cell.z())))return "Road crosses a plot, reserved claim or another protected road";
        if(com.hexvane.eterniamod.hexplots.HexLand.isHexWorld(world.getName())&&(EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).plotAtColumn(cell.x(),cell.z())!=null||plugin.getServices().housing().hasReservedGround(world.getName(),cell.x(),cell.z())))return "Road crosses a claimed hexagon; roads may only touch free hexagons";
        var block=ChunkSectionBlockUtil.blockType(world,cell.x(),cell.y(),cell.z());if(block==null||!block.isCubeDrawType()||block.getBlockEntity()!=null||!shared&&!natural(block.getId(),materials))return "Road needs natural plain ground; move the node around structures ("+(block==null?"nothing":block.getId())+" at "+cell.x()+", "+cell.y()+", "+cell.z()+(shared?", on a road)":")");
        var section=ChunkSectionBlockUtil.sectionRefAt(world,cell.x(),cell.y(),cell.z());if(section==null)return "Load every ground section";var fluids=section.getStore().getComponent(section,com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection.getComponentType());if(fluids!=null&&fluids.getFluidId(cell.x(),cell.y(),cell.z())!=0)return "Move the road around water or lava";
        return null;
    }
    /** The block a road rests on. On an existing road that is its full block, below any half block step or bridge rail. */
    private Integer ground(World world,int x,int z,double hint,boolean shared,Set<String> materials){for(int y=Math.min(316,(int)Math.floor(hint)+6);y>=Math.max(0,(int)Math.floor(hint)-24);y--){if(ChunkSectionBlockUtil.sectionRefAt(world,x,y,z)==null)return null;var block=ChunkSectionBlockUtil.blockType(world,x,y,z);if(block!=null&&block.getMaterial()==BlockMaterial.Solid&&(shared?block.isCubeDrawType():natural(block.getId(),materials))&&!surfaceDebris(block))return y;}return null;}
    private void requireWorld(World world){if(!plugin.getInfrastructure().world(world.getName()).map(p->!p.role().equals("adventure")).orElse(false))throw new IllegalStateException("Configure this world as Hub or Housing before authoring public roads");}
    private Set<String> pavingMaterials(){var blocks=new HashSet<String>();styles().forEach(s->blocks.addAll(s.blocks()));for(var road:roads())if(road.current()!=null){blocks.add(road.current().block());road.current().palette().forEach(c->c.stream().filter(b->!b.isEmpty()).forEach(blocks::add));}return blocks;}
    private static boolean natural(String id,Set<String> materials){return id.startsWith("Soil_")||id.startsWith("Grass_")||id.startsWith("Sand_")||id.equals("Rock_Stone")||materials.contains(id);}
    private static boolean surfaceDebris(BlockType block){
        return block.getId().startsWith("Plant_")||block.getId().startsWith("Rubble_")||block.getId().startsWith("Wood_")&&!block.isCubeDrawType();
    }
    /**
     * Writes the road surface into its snapshot: each ground cell gets its material, all headroom is cleared. With
     * {@code slabs}, a cell whose neighbour along the road is one block higher gets a half block of its material on
     * top, so the road steps up smoothly.
     */
    private static void paint(BsonDocument document,NativeSnapshotStore.Bounds bounds,List<SplineGeometry.Cell> ground,Map<SplineGeometry.Column,String> materials,boolean slabs){
        var surface=new HashMap<String,String>();
        ground.forEach(c->surface.put(SparseRoadSnapshots.key(c.x()-bounds.minX(),c.y()-bounds.minY(),c.z()-bounds.minZ()),materials.get(c.column())));
        var steps=new HashSet<String>();
        if(slabs)RoadSlabs.steps(ground,materials).forEach((cell,block)->{var k=SparseRoadSnapshots.key(cell.x()-bounds.minX(),cell.y()-bounds.minY(),cell.z()-bounds.minZ());surface.put(k,block);steps.add(k);});
        for(var value:document.getArray("blocks")){
            var cell=value.asDocument();
            cell.put("name",new BsonString(surface.getOrDefault(SparseRoadSnapshots.key(cell),BlockType.EMPTY.getId())));
            if(!surface.containsKey(SparseRoadSnapshots.key(cell))||steps.contains(SparseRoadSnapshots.key(cell))){cell.remove("components");cell.remove("filler");cell.remove("rotation");}
        }
    }
    private void verifyPainted(Version version)throws IOException{
        // Startup precedes native asset registration. Validate names/masks without
        // deserializing a prefab against the still-empty native asset maps.
        var document=BsonDocument.parse(new String(files().files().read(version.after()),StandardCharsets.UTF_8)).getDocument("prefab");
        var expected=document.clone();paint(expected,SparseRoadSnapshots.bounds(version.snapshotCells()),version.cells(),RoadStyle.surface(version.nodes(),version.width(),version.cells(),version.palette(),version.block()),version.slabs());
        if(!document.equals(expected))throw new IOException("Road surface or cleared headroom differs from its saved cells");
    }
    static void plain(String id){var block=BlockType.getAssetMap().getAsset(id);if(block==null||!block.isCubeDrawType()||block.getBlockEntity()!=null)throw new IllegalStateException("Road styles require plain cube blocks");}
    private static void plainSnapshot(BsonDocument doc){if(!doc.getArray("fluids",new BsonArray()).isEmpty()||!doc.getArray("entities",new BsonArray()).isEmpty())throw new IllegalStateException("Road snapshot contains unsupported fluids or entities");}

    private static void plainGround(BsonDocument doc,NativeSnapshotStore.Bounds bounds,List<SplineGeometry.Cell> ground){
        var index=SparseRoadSnapshots.index(doc);for(var c:ground){var b=index.get(SparseRoadSnapshots.key(c.x()-bounds.minX(),c.y()-bounds.minY(),c.z()-bounds.minZ()));if(b==null||b.containsKey("components")||b.getInt32("filler",new BsonInt32(0)).getValue()!=0)throw new IllegalStateException("Road ground cannot replace a container, component or multiblock");}
    }
    private void verifyVersion(UUID id,Version version)throws IOException{metadata(version.before(),version.snapshotCells(),null);metadata(version.after(),version.snapshotCells(),null);verifyPainted(version);if(!version.areas().equals(areas(id,version.cells())))throw new IOException("Road area registration differs from its exact footprint");var all=new HashSet<>(version.cells().stream().map(SplineGeometry.Cell::column).toList());all.addAll(version.connections().stream().map(SplineGeometry.Cell::column).toList());if(!all.equals(new HashSet<>(SplineGeometry.footprint(version.nodes(),version.width()).stream().map(SplineGeometry.Hint::column).toList())))throw new IOException("Road cells differ from its saved spline geometry");}
    private void metadata(SnapshotFiles.Saved saved,List<SplineGeometry.Cell> cells,String painted)throws IOException{try{var envelope=BsonDocument.parse(new String(files().files().read(saved),StandardCharsets.UTF_8));if(!envelope.getString("format").getValue().equals("eternia-native-snapshot-1")||!envelope.getBoolean("clearFluidAtEveryBlock").getValue())throw new IllegalArgumentException("Unknown road snapshot");var bounds=SparseRoadSnapshots.bounds(cells);if(!envelope.getArray("bounds").stream().map(v->v.asInt32().getValue()).toList().equals(List.of(bounds.minX(),bounds.minY(),bounds.minZ(),bounds.maxX(),bounds.maxY(),bounds.maxZ())))throw new IllegalArgumentException("Road snapshot bounds differ");var doc=envelope.getDocument("prefab");plainSnapshot(doc);Set<String> expected=new HashSet<>();cells.forEach(c->expected.add(SparseRoadSnapshots.key(c.x()-bounds.minX(),c.y()-bounds.minY(),c.z()-bounds.minZ())));if(!SparseRoadSnapshots.index(doc).keySet().equals(expected)||doc.getArray("blocks").size()!=cells.size())throw new IllegalArgumentException("Road snapshot mask differs");if(painted!=null)for(var value:doc.getArray("blocks"))if(!painted.equals(value.asDocument().getString("name").getValue()))throw new IllegalArgumentException("Road style differs from its saved cells");}catch(RuntimeException e){throw new IOException("Invalid road snapshot metadata",e);}}
    private static Map<String,PlotRect> areas(UUID id,List<SplineGeometry.Cell> cells){var rects=SplineGeometry.rectangles(cells.stream().map(SplineGeometry.Cell::column).toList());if(rects.size()>512)throw new IllegalArgumentException("This road footprint needs too many registration runs; shorten or simplify it");var map=new TreeMap<String,PlotRect>();for(int i=0;i<rects.size();i++)map.put("spline-"+id.toString().replace("-","")+"-"+i,rects.get(i));return Map.copyOf(map);}
    private static List<SplineGeometry.Cell> union(List<SplineGeometry.Cell> a,List<SplineGeometry.Cell> b){var cells=new HashSet<SplineGeometry.Cell>(a);cells.addAll(b);return cells.stream().sorted(Comparator.comparingInt(SplineGeometry.Cell::y).thenComparingInt(SplineGeometry.Cell::z).thenComparingInt(SplineGeometry.Cell::x)).toList();}
    private static Set<String> areaIds(Road road){var ids=new HashSet<String>();if(road.current()!=null)ids.addAll(road.current().areas().keySet());if(road.change()!=null&&road.change().next()!=null)ids.addAll(road.change().next().areas().keySet());return Set.copyOf(ids);}
    private static Write scope(World world,UUID id,Set<String> areas,List<SplineGeometry.Cell> cells){return new Write(world.getName(),id,Set.copyOf(areas),Set.copyOf(cells.stream().map(SplineGeometry.Cell::column).toList()));}
    private static <T>T scoped(Write scope,java.util.concurrent.Callable<T> action)throws Exception{if(WRITING.get()!=null)throw new IllegalStateException("Nested spline road write");WRITING.set(scope);try{return action.call();}finally{WRITING.remove();}}
    /** Like verify, but only logs a difference: removing or recovering a road must always finish. */
    private void check(World world,NativeSnapshotStore.Snapshot expected,List<SplineGeometry.Cell> cells,UUID id){try{verify(world,expected,cells);}catch(RuntimeException e){plugin.getLogger().atWarning().log("Road %s ground differs after it was put back: %s",id,e.getMessage());}}
    private void verify(World world,NativeSnapshotStore.Snapshot expected,List<SplineGeometry.Cell> cells){SparseRoadSnapshots.requireSame(SparseRoadSnapshots.capture(files(),world,cells),expected.document(),null);}
    private static void flush(World world,List<SplineGeometry.Cell> cells)throws IOException{var chunks=new HashSet<String>();for(var cell:cells){String key=(cell.x()>>5)+":"+(cell.z()>>5);if(chunks.add(key))NativePlacementTransactions.flush(world,new NativeSnapshotStore.Bounds(cell.x(),cell.y(),cell.z(),cell.x()+1,cell.y()+1,cell.z()+1));}}
    void nativeSmoke(World world)throws Exception{
        var tool=com.hypixel.hytale.server.core.asset.type.item.config.Item.getAssetMap().getAsset(SplineRoadTool.ITEM);if(tool==null||!tool.getInteractions().keySet().containsAll(Set.of(com.hypixel.hytale.protocol.InteractionType.Primary,com.hypixel.hytale.protocol.InteractionType.Secondary,com.hypixel.hytale.protocol.InteractionType.Use,com.hypixel.hytale.protocol.InteractionType.Ability1,com.hypixel.hytale.protocol.InteractionType.Ability4,com.hypixel.hytale.protocol.InteractionType.Pick)))throw new IllegalStateException("Road Designer item or native input bindings did not load");
        var actor=UUID.randomUUID();var permissions=com.hypixel.hytale.server.core.permissions.PermissionsModule.get();var builder=Set.of(com.hypixel.hytale.server.core.permissions.HytalePermissions.BUILDER_TOOLS_EDITOR.getId());
        var nodes=List.of(new SplineGeometry.Node(-26.5,1,-22.5),new SplineGeometry.Node(-20.5,1,-10.5),new SplineGeometry.Node(-10.5,1,-22.5));
        boolean denied=false;try{review(world,actor,nodes,3,"cobblestone",null);}catch(DomainException expected){denied=true;}if(!denied)throw new IllegalStateException("Spline road accepted an unauthorized actor");
        permissions.addUserPermission(actor,builder);
        try{
            var clutter=Map.of(1,"Plant_Grass_Wet_Short",2,"Rubble_Stone",4,"Plant_Seaweed_Grass_Short",40,"Rubble_Stone_Medium");
            for(var entry:clutter.entrySet()){var block=BlockType.getAssetMap().getAsset(entry.getValue());if(block==null||!ChunkSectionBlockUtil.setBlock(world,-27,entry.getKey(),-23,block,0))throw new IllegalStateException("Could not seed native road clutter: "+entry.getValue());}
            var initial=review(world,actor,nodes,3,"cobblestone",null);permissions.removeUserPermission(actor,builder);boolean revoked=false;try{confirm(world,initial);}catch(DomainException expected){revoked=true;}if(!revoked||find(initial.pending().id())!=null)throw new IllegalStateException("Revoked road authority wrote a journal");permissions.addUserPermission(actor,builder);confirm(world,initial);
            for(int y:clutter.keySet())if(ChunkSectionBlockUtil.blockId(world,-27,y,-23)!=BlockType.EMPTY_ID)throw new IllegalStateException("Road did not clear native clutter at height "+y);
            var id=initial.pending().id();var first=find(id);for(var cell:first.current().cells())if(!plugin.getInfrastructure().publicProtectedColumn(world.getName(),cell.x(),cell.z()))throw new IllegalStateException("Built spline lost exact public protection");
            if(plugin.getInfrastructure().protectedColumn(world.getName(),-18,-20))throw new IllegalStateException("The empty inside of the curve was protected as a bounding rectangle");
            var branch=review(world,actor,List.of(nodes.getFirst(),new SplineGeometry.Node(-29.5,1,-12.5)),3,"cobblestone",null);if(branch.pending().change().next().connections().isEmpty())throw new IllegalStateException("Endpoint junction did not retain read-only connection cells");confirm(world,branch);boolean parentLocked=false;try{reviewRemoval(world,actor,id);}catch(IllegalStateException expected){parentLocked=true;}if(!parentLocked||find(id).state()!=State.ACTIVE)throw new IllegalStateException("Parent road removal ignored a retained branch junction");var branchVersion=find(branch.pending().id()).current();if(branchVersion.cells().stream().anyMatch(c->first.current().cells().stream().anyMatch(a->a.column().equals(c.column()))))throw new IllegalStateException("A junction took terrain custody from its earlier road");confirm(world,reviewRemoval(world,actor,branch.pending().id()));scoped(scope(world,id,first.current().areas().keySet(),first.current().cells()),()->{SparseRoadSnapshots.requireSame(SparseRoadSnapshots.capture(files(),world,first.current().snapshotCells()),files().load(first.current().after()).document(),null);return null;});
            boolean duplicate=false;try{confirm(world,initial);}catch(IllegalStateException expected){duplicate=true;}if(!duplicate)throw new IllegalStateException("Spline confirmation replay succeeded");
            var moved=List.of(nodes.getFirst(),new SplineGeometry.Node(-20.5,1,-6.5),nodes.getLast());var edit=review(world,actor,moved,3,"cobblestone",id);confirm(world,edit);
            var current=find(id);if(current.current().nodes().equals(nodes))throw new IllegalStateException("Saved road nodes did not update");
            // Real crash boundary: new native cells are durable while infrastructure still holds the old version.
            var interrupted=review(world,actor,nodes,3,"cobblestone",id);registry.put(interrupted.pending().revision()-1,interrupted.pending());var change=interrupted.pending().change();scoped(scope(world,id,areaIds(interrupted.pending()),change.cells()),()->{var after=files().load(change.after());files().apply(world,after,after.bounds().origin());verify(world,after,change.cells());flush(world,change.cells());return null;});
            if(new SplineRoadStore(plugin.getDataDirectory().resolve("spline-roads")).get(id).state()!=State.PENDING)throw new IllegalStateException("Spline journal lost pending recovery after restart");
            var claim=plugin.getClaims().validate(world,actor,new PlotRect(-31,30,24,24),HousingRules.Scope.PUBLIC,false);if(claim.valid()||!claim.code().equals("splineRoad"))throw new IllegalStateException("A claim could depend on interrupted road infrastructure");
            recover(world,actor,id);if(!find(id).current().nodes().equals(moved)||!pendingRects(world.getName()).isEmpty())throw new IllegalStateException("Road recovery did not restore its previous version");
            confirm(world,reviewRemoval(world,actor,id));var removed=find(id);if(removed.state()!=State.REMOVED||!removed.protectedCells().isEmpty())throw new IllegalStateException("Road undo retained active road protection");
            SparseRoadSnapshots.requireSame(SparseRoadSnapshots.capture(files(),world,initial.pending().change().cells()),files().load(initial.pending().change().before()).document(),null);
            for(var entry:clutter.entrySet())if(!entry.getValue().equals(ChunkSectionBlockUtil.blockType(world,-27,entry.getKey(),-23).getId()))throw new IllegalStateException("Undo did not restore original road clutter at height "+entry.getKey());
            // Paved plaza cells are borrowed, never repainted or included in road undo.
            var plaza=new PlotRect(-18,-30,4,3);String plazaBlock="Rock_Stone_Brick";
            for(int x=plaza.x();x<plaza.x()+plaza.width();x++)for(int z=plaza.z();z<plaza.z()+plaza.depth();z++)if(!ChunkSectionBlockUtil.setBlock(world,x,0,z,BlockType.getAssetMap().getAsset(plazaBlock),0))throw new IllegalStateException("Could not pave the plaza fixture");
            var plazaSnapshot=plugin.getInfrastructure().snapshot();var plazaAreas=new TreeMap<>(plazaSnapshot.worlds().get(world.getName()).areas());plazaAreas.put("smoke-road-plaza",new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.PORTAL,plaza));plugin.getInfrastructure().saveWorld(plazaSnapshot.revision(),world.getName(),plazaSnapshot.worlds().get(world.getName()).withAreas(plazaAreas));
            var palette=new ArrayList<List<String>>();for(int i=0;i<9;i++)palette.add(List.of(i%2==0?"Rock_Stone_Cobble":plazaBlock,"","","","",""));
            var pattern=new RoadStyle("smoke_pattern","Smoke paving",1,palette);saveStyle(actor,pattern,0);
            var joinNodes=List.of(new SplineGeometry.Node(-16.5,1,-28.5),new SplineGeometry.Node(-5.5,1,-28.5));
            var joined=review(world,actor,joinNodes,3,pattern.id(),null);var joinedVersion=joined.pending().change().next();if(joinedVersion.connections().isEmpty()||joinedVersion.cells().stream().anyMatch(c->plaza.contains(c.x(),c.z())))throw new IllegalStateException("Plaza junction did not preserve its borrowed paving");confirm(world,joined);
            var paintedBlocks=new HashSet<String>();for(var c:joinedVersion.cells())paintedBlocks.add(ChunkSectionBlockUtil.blockType(world,c.x(),c.y(),c.z()).getId());if(!paintedBlocks.containsAll(Set.of("Rock_Stone_Cobble",plazaBlock)))throw new IllegalStateException("Mixed road palette did not paint both materials");
            saveStyle(actor,new RoadStyle(pattern.id(),pattern.name(),2,RoadStyle.uniform("uniform","Uniform","Rock_Stone_Cobble").columns()),1);
            new SplineRoadService(plugin); // Previously placed pattern still verifies after its palette changes.
            var currentInfrastructure=plugin.getInfrastructure().world(world.getName()).orElseThrow();var withoutPlaza=new TreeMap<>(currentInfrastructure.areas());withoutPlaza.remove("smoke-road-plaza");boolean plazaLocked=false;try{validateConnections(world.getName(),currentInfrastructure.withAreas(withoutPlaza),null);}catch(IllegalStateException expected){plazaLocked=true;}if(!plazaLocked)throw new IllegalStateException("Plaza could be unregistered underneath a joined road");
            confirm(world,reviewRemoval(world,actor,joined.pending().id()));
            for(int x=plaza.x();x<plaza.x()+plaza.width();x++)for(int z=plaza.z();z<plaza.z()+plaza.depth();z++)if(!plazaBlock.equals(ChunkSectionBlockUtil.blockType(world,x,0,z).getId()))throw new IllegalStateException("Road building or undo damaged plaza paving");
            var endSnapshot=plugin.getInfrastructure().snapshot();var endPlan=endSnapshot.worlds().get(world.getName());var endAreas=new TreeMap<>(endPlan.areas());endAreas.remove("smoke-road-plaza");plugin.getInfrastructure().saveWorld(endSnapshot.revision(),world.getName(),endPlan.withAreas(endAreas));
            var editorCommands=new com.hypixel.hytale.server.core.ui.builder.UICommandBuilder();var editorEvents=new com.hypixel.hytale.server.core.ui.builder.UIEventBuilder();new SplineRoadStylePage(null,new SplineRoadTool.Session(world.getName()),pattern,false).build(null,editorCommands,editorEvents,null);
            if(Arrays.stream(editorEvents.getEvents()).filter(e->e.selector!=null&&e.selector.startsWith("#Palette[")).count()!=54)throw new IllegalStateException("Road style editor did not expose every palette slot");
            var settingsCommands=new com.hypixel.hytale.server.core.ui.builder.UICommandBuilder();var settingsEvents=new com.hypixel.hytale.server.core.ui.builder.UIEventBuilder();new SplineRoadSettingsPage(null,new SplineRoadTool.Session(world.getName())).build(null,settingsCommands,settingsEvents,null);
            if(!Arrays.stream(settingsEvents.getEvents()).map(e->e.selector).toList().containsAll(List.of("#Narrower","#Wider","#Previous","#Next","#EditStyle","#NewStyle","#SavedStyles","#Done")))throw new IllegalStateException("Road settings menu did not bind width and style controls");
            nativeSlopeSmoke(world,actor);
            nativeRoadAccessSmoke(world,actor);
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_ROAD_WORKSHOP_PASS: mixed palette placement, independent saved style edits, restart snapshot verification, paved plaza junction, plaza protection and unchanged paving after road removal; 54 editor slots serialized");
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_SPLINE_ROAD_SMOKE_PASS: full-height plants/rubble clearance and restoration (including Y=40), native curve, empty interior, read-only junction and independent undo, revoked permission, saved-node edit, interrupted write recovery, claim lock and exact original terrain undo");
        }finally{permissions.removeUserPermission(actor,builder);}
    }
    private void nativeRoadAccessSmoke(World world,UUID actor)throws Exception {
        var store=world.getEntityStore().getStore();
        var npcs=com.hypixel.hytale.server.npc.NPCPlugin.get();
        int role=npcs.getIndex("Skeleton_Fighter");if(role<0)throw new IllegalStateException("Road smoke NPC role is unavailable");
        var npc=npcs.spawnEntity(store,role,new org.joml.Vector3d(170.5,1,140.5),new com.hypixel.hytale.math.vector.Rotation3f(0,0,0),null,(entity,holder,accessor)->{},null);
        if(npc==null)throw new IllegalStateException("Could not spawn road smoke NPC");
        var holder=com.hypixel.hytale.server.core.modules.entity.item.ItemComponent.generateItemDrop(store,new com.hypixel.hytale.server.core.inventory.ItemStack("Rock_Stone_Cobble",2),new org.joml.Vector3d(190.5,1,140.5),new com.hypixel.hytale.math.vector.Rotation3f(0,0,0),0,0,0);
        if(holder==null)throw new IllegalStateException("Could not create road smoke dropped item");
        var item=store.addEntity(holder,com.hypixel.hytale.component.AddReason.SPAWN);
        try {
            var nodes=List.of(new SplineGeometry.Node(160.5,1,140.5),new SplineGeometry.Node(200.5,1,140.5));
            if(!preview(world,nodes,5,null).valid())throw new IllegalStateException("NPC or dropped item blocked road preview");
            var parent=review(world,actor,nodes,5,"cobblestone",null);confirm(world,parent);
            var plan=plugin.getInfrastructure().world(world.getName()).orElseThrow();
            var candidate=new HousingRules.Candidate(new PlotRect(170,145,24,24),HousingRules.Scope.PUBLIC,null,false,0);
            if(!HousingRules.claim(candidate,List.of(),plan.roads(),List.of(),network(world.getName(),plan,null)).valid())throw new IllegalStateException("A disconnected authored road did not support a housing claim");
            var crossing=review(world,actor,List.of(new SplineGeometry.Node(180.5,1,120.5),new SplineGeometry.Node(180.5,1,160.5)),3,"cobblestone",null);
            if(crossing.pending().change().next().connections().isEmpty())throw new IllegalStateException("Crossing missed the middle of the existing road");
            confirm(world,crossing);
            var side=review(world,actor,List.of(new SplineGeometry.Node(165.5,1,143.5),new SplineGeometry.Node(195.5,1,143.5)),3,"cobblestone",null);
            if(side.pending().change().next().connections().size()<20)throw new IllegalStateException("Side overlap did not exercise a long shared edge");
            confirm(world,side);new SplineRoadService(plugin);
            if(SavedRoadSelection.aimed(roads(),world.getName(),170,140)==null||SavedRoadSelection.edges(find(parent.pending().id()),180,140).isEmpty())throw new IllegalStateException("Saved road could not be selected or outlined");
            confirm(world,reviewRemoval(world,actor,side.pending().id()));
            confirm(world,reviewRemoval(world,actor,crossing.pending().id()));
            confirm(world,reviewRemoval(world,actor,parent.pending().id()));
            SparseRoadSnapshots.requireSame(SparseRoadSnapshots.capture(files(),world,parent.pending().change().cells()),files().load(parent.pending().change().before()).document(),null);
            if(!npc.first().isValid()||item==null||!item.isValid()||store.getComponent(item,com.hypixel.hytale.server.core.modules.entity.item.ItemComponent.getComponentType()).getItemStack().getQuantity()!=2)throw new IllegalStateException("Road construction or deletion changed an NPC or dropped item");
            plugin.getLogger().atInfo().log("ETERNIA_NATIVE_ROAD_ACCESS_PASS: disconnected public road supports claims; middle crossing and long one-block edge overlap survive reload; saved road selection, outline and exact deletion; NPC and dropped item retained");
        } finally {
            if(npc.first().isValid())store.removeEntity(npc.first(),com.hypixel.hytale.component.RemoveReason.REMOVE);
            if(item!=null&&item.isValid())store.removeEntity(item,com.hypixel.hytale.component.RemoveReason.REMOVE);
        }
    }
    private void nativeSlopeSmoke(World world,UUID actor)throws Exception {
        // A gradual climb along the curve and a four-block bank across its width must both work.
        var nodes=List.of(new SplineGeometry.Node(-29.5,2,-3.5),new SplineGeometry.Node(-19.5,7,-3.5));
        var ground=BlockType.getAssetMap().getAsset("Soil_Dirt");
        var seeded=new ArrayList<SplineGeometry.Cell>();
        for(var hint:SplineGeometry.footprint(nodes,3)) {
            var column=hint.column();int height=1+Math.max(0,(column.x()+30)/2)+(column.z()<-4?4:0);
            for(int y=1;y<=height;y++) {
                if(!ChunkSectionBlockUtil.setBlock(world,column.x(),y,column.z(),ground,0))throw new IllegalStateException("Could not seed sloping road ground");
                seeded.add(new SplineGeometry.Cell(column.x(),y,column.z()));
            }
        }
        var preview=preview(world,nodes,3,null);
        if(!preview.valid())throw new IllegalStateException("Admin slope preview rejected: "+preview.invalid());
        var review=review(world,actor,nodes,3,"cobblestone",null);var version=review.pending().change().next();
        var heights=new HashMap<SplineGeometry.Column,Integer>();version.cells().forEach(c->heights.put(c.column(),c.y()));
        if(version.cells().stream().noneMatch(c->Math.abs(c.y()-heights.getOrDefault(new SplineGeometry.Column(c.x(),c.z()+1),c.y()))>1))throw new IllegalStateException("Slope fixture did not exercise a steep bank");
        confirm(world,review);
        for(var cell:version.cells())if(!"Rock_Stone_Cobble".equals(ChunkSectionBlockUtil.blockType(world,cell.x(),cell.y(),cell.z()).getId()))throw new IllegalStateException("Road did not follow sloping ground");
        confirm(world,reviewRemoval(world,actor,review.pending().id()));
        SparseRoadSnapshots.requireSame(SparseRoadSnapshots.capture(files(),world,review.pending().change().cells()),files().load(review.pending().change().before()).document(),null);
        for(var cell:seeded)if(!ChunkSectionBlockUtil.setBlock(world,cell.x(),cell.y(),cell.z(),BlockType.EMPTY,0))throw new IllegalStateException("Could not restore slope fixture");
        plugin.getLogger().atInfo().log("ETERNIA_NATIVE_ROAD_SLOPE_PASS: admin preview, placement and exact undo on a gradual climb with a steep bank; held tool settings use Ability4 and serialize all width/style buttons");
    }
}

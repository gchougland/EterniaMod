package com.hexvane.eterniamod.guildroads;

import com.google.gson.Gson;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.customization.CustomizationCatalog;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.housing.relocation.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.universe.world.World;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.bson.*;
import static com.hexvane.eterniamod.guildroads.GuildRoadRegistry.*;

/** Native road edits are independent guild custody, never player grants or plot anchors. */
final class GuildRoadService {
    static final String CAPABILITY="housing.road.manage";
    private static final Gson JSON=new Gson();
    record Preview(UUID actor,Road road,boolean remove,Instant expires){}
    private record PlotData(HousingService.Slot slot,boolean member,boolean locked,List<ProvenanceService.Instance> instances){}
    private final EterniaModPlugin plugin;private final GuildRoadRegistry registry;private final CustomizationCatalog catalog;
    private volatile Map<UUID,Road> emergency=Map.of();
    private final java.util.concurrent.atomic.AtomicBoolean editing = new java.util.concurrent.atomic.AtomicBoolean();
    private void beginEdit() {
        if (!editing.compareAndSet(false,true)) throw new IllegalStateException("Another guild road change is in progress. Try again.");
    }
    GuildRoadService(EterniaModPlugin plugin)throws IOException{
        this.plugin=plugin;registry=new GuildRoadRegistry(plugin.getDataDirectory().resolve("guild-roads"));catalog=new CustomizationCatalog(plugin.getDataDirectory());
        for(var road:registry.all()){files().files().read(road.before());files().files().read(road.after());}
        // The journal is written before the registry and the world. Reconcile that crash boundary conservatively.
        for(var op:plugin.getServices().journal().unfinished())if(op.kind().startsWith("GUILD_ROAD_")){
            if(op.snapshotRef().isBlank()){
                if(op.state()!=JournalService.State.PREPARED)throw new IOException("Road operation lacks its verified manifest");
                plugin.getServices().journal().advance(op.id(),op.revision(),JournalService.State.CANCELLED);continue;
            }
            var road=JSON.fromJson(new String(files().files().read(new SnapshotFiles.Saved(op.snapshotRef(),op.snapshotHash())),StandardCharsets.UTF_8),Road.class);
            if(!road.operation().equals(op.id())||!Owner.guild(road.guild()).equals(op.owner()))throw new IOException("Road journal identity differs from its manifest");
            var current=registry.find(road.id()).orElse(null);
            if(current!=null&&!current.operation().equals(op.id())&&!RoadRecovery.removalPredecessor(current,road,op,plugin.getServices().journal().find(current.operation()).orElse(null)))throw new IOException("Road journal conflicts with a later registry operation");
            files().files().read(road.before());files().files().read(road.after());
            registry.put(road.state(State.RECOVERY,op.id()));
        }
    }
    private NativeSnapshotStore files(){return NativePlacementTransactions.snapshots(plugin);}
    int count(String world){var all=new HashMap<UUID,Road>();registry.all().forEach(r->all.put(r.id(),r));all.putAll(emergency);return (int)all.values().stream().filter(r->r.world().equals(world)).count();}
    /** True when a road of the world is mid change, or a road change for it is still open in the journal. Storage read: worker only. */
    boolean unfinished(String world)throws IOException{
        var all=new ArrayList<>(registry.all());all.addAll(emergency.values());
        if(all.stream().anyMatch(r->r.world().equals(world)&&r.state()!=State.ACTIVE&&r.state()!=State.REMOVED))return true;
        for(var op:plugin.getServices().journal().unfinished()){
            if(!op.kind().startsWith("GUILD_ROAD_")||op.snapshotRef().isBlank())continue;
            var road=JSON.fromJson(new String(files().files().read(new SnapshotFiles.Saved(op.snapshotRef(),op.snapshotHash())),StandardCharsets.UTF_8),Road.class);
            if(road!=null&&world.equals(road.world()))return true;
        }
        return false;
    }
    /** Admin forget: drops every saved road of a world. Terrain, easements and journal rows are left alone. Worker only. */
    int forget(String world)throws IOException{
        beginEdit();
        try{
            if(unfinished(world))throw new IllegalStateException("A guild road in "+world+" is still being built or removed. Let it finish first.");
            int removed=registry.removeWorld(world);
            var remaining=new HashMap<>(emergency);remaining.values().removeIf(r->r.world().equals(world));emergency=Map.copyOf(remaining);
            return removed;
        }finally{editing.set(false);}
    }
    private record ProtectedRoads(List<Road> source,Map<UUID,Road> overrides,List<Road> roads,Map<String,List<PlotRect>> byWorld) {}
    private volatile ProtectedRoads protection;
    private ProtectedRoads protection() {
        var source=registry.all();
        var overrides=emergency;
        var previous=protection;
        if(previous!=null && previous.source()==source && previous.overrides()==overrides)return previous;
        var roads=RoadRecovery.protectedRoads(source,overrides);
        var byWorld=roads.stream().collect(java.util.stream.Collectors.groupingBy(Road::world,
            java.util.stream.Collectors.mapping(Road::rectangle,java.util.stream.Collectors.toUnmodifiableList())));
        var current=new ProtectedRoads(source,overrides,roads,Map.copyOf(byWorld));
        protection=current;
        return current;
    }
    List<Road> roads(){return protection().roads();}
    List<PlotRect> roadRects(String world){return protection().byWorld().getOrDefault(world,List.of());}
    private Road find(UUID id){return emergency.containsKey(id)?emergency.get(id):registry.find(id).orElseThrow();}
    UUID membership(UUID actor){return plugin.getServices().guilds().membership(actor).map(GuildService.Membership::guildId).orElse(null);}
    record MenuAccess(UUID guild, boolean manage, List<CustomizationCatalog.PathStyle> styles) {}
    MenuAccess menuAccess(UUID actor) {
        var services = plugin.getServices();
        var guild = services.guilds().membershipNow(actor).map(GuildService.Membership::guildId).orElse(null);
        if (guild == null || !services.guilds().canNow(actor,guild,CAPABILITY)) return new MenuAccess(guild,false,List.of());
        var paths = services.ownership().guildPathsNow(guild);
        return new MenuAccess(guild,true,catalog.paths().stream()
            .filter(style -> style.id().equals("cobblestone") || paths.contains("eternia:path/"+style.id())).toList());
    }
    boolean canManage(UUID actor,UUID guild){return guild!=null&&plugin.getServices().guilds().can(actor,guild,CAPABILITY);}
    HubPlotRecord personalPlot(World world,UUID actor,int x,int z){return EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).listPlots().stream().filter(p->actor.equals(p.getOwnerUuid())&&p.getGuildOwnerUuid()==null&&p.getAttachedGuildUuid()!=null&&p.getFootprint().containsHorizontal(x,z)).findFirst().orElse(null);}
    boolean easement(HubPlotRecord plot){return registry.easement(plot.getPlotId(),plot.getAttachedGuildUuid());}
    java.util.concurrent.CompletableFuture<Void> submitEasement(World world,UUID actor,UUID property,UUID guild,boolean allow) {
        return PropWork.submit(actor,property,() -> {
            setEasement(world,actor,property,guild,allow);
            return null;
        });
    }
    void setEasement(World world,UUID actor,UUID property,UUID guild,boolean allow)throws IOException{
        beginEdit();
        try { changeEasement(world, actor, property, guild, allow); } finally { editing.set(false); }
    }
    private void changeEasement(World world,UUID actor,UUID property,UUID guild,boolean allow)throws IOException{
        PropWork.world(world, () -> {
            var live = EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(property);
            if (live == null || !actor.equals(live.getOwnerUuid()) || live.getGuildOwnerUuid()!=null || !guild.equals(live.getAttachedGuildUuid()))
                throw new IllegalStateException("Only the current attached plot owner can change its road easement");
            if (!allow && roads().stream().anyMatch(r -> r.world().equals(world.getName()) && PlotAreas.overlaps(live,r.rectangle())))
                throw new IllegalStateException("Remove intersecting road segments before revoking this easement");
            return null;
        });
        var services = plugin.getServices();
        services.batch(() -> {
            var slot = services.housing().slot(property).orElseThrow();
            if (!slot.owner().equals(Owner.player(actor)) || !guild.equals(slot.attachedGuild()) || !guild.equals(membership(actor)))
                throw new IllegalStateException("The plot or your guild membership changed");
            if (HousingAccess.locked(services,slot.owner(),property)) throw new IllegalStateException("The plot is locked by another operation");
            return null;
        });
        registry.easement(property,guild,allow);
    }
    private boolean canRemoveNow(World world,UUID actor,Road road){
        if(plugin.getServices().guilds().canNow(actor,road.guild(),CAPABILITY))return true;
        return EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).listPlots().stream().anyMatch(p->actor.equals(p.getOwnerUuid())&&p.getGuildOwnerUuid()==null&&road.guild().equals(p.getAttachedGuildUuid())&&com.hexvane.eterniamod.housing.PlotAreas.overlaps(p,road.rectangle()));
    }
    List<CustomizationCatalog.PathStyle> styles(UUID guild){return plugin.getServices().batch(()->catalog.paths().stream().filter(s->s.id().equals("cobblestone")||plugin.getServices().ownership().owns(Owner.guild(guild),"eternia:path/"+s.id())).toList());}
    UUID guild(UUID actor){UUID guild=plugin.getServices().guilds().membership(actor).orElseThrow(()->new IllegalStateException("Join a guild to manage its roads")).guildId();if(!plugin.getServices().guilds().can(actor,guild,CAPABILITY))throw new IllegalStateException("Guild road permission is required");return guild;}
    private HubPlotRecord root(World world,UUID guild,boolean active){
        var slot=plugin.getServices().housing().home(Owner.guild(guild)).orElseThrow(()->new IllegalStateException("Place the guild estate first"));
        var plot=PropWork.world(world, () -> {
            var current=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(slot.propertyId());
            return current==null ? null : current.snapshot();
        });
        if(plot==null||!guild.equals(plot.getGuildOwnerUuid())||!world.getName().equals(plot.getWorldName())||slot.state()!=HousingService.State.ACTIVE)throw new IllegalStateException("The guild estate must be active in this world");
        if(active)NativePlacementTransactions.requireActive(plugin,plot);return plot;
    }
    java.util.concurrent.CompletableFuture<Preview> submitPreview(World world, UUID actor, UUID expectedGuild,
            GuildRoadPlanner.Cell start, GuildRoadPlanner.Cell end, int groundY, String style) {
        return PropWork.submit(actor,expectedGuild,() -> {
            var preview = preview(world,actor,start,end,groundY,style);
            if (!expectedGuild.equals(preview.road().guild())) throw new IllegalStateException("Your guild changed");
            return preview;
        });
    }
    Preview preview(World world,UUID actor,GuildRoadPlanner.Cell start,GuildRoadPlanner.Cell end,int groundY,String styleId)throws Exception{
        UUID guild=guild(actor);var root=root(world,guild,true);
        var style=styles(guild).stream().filter(s->s.id().equals(styleId)).findFirst().orElseThrow(()->new IllegalStateException("Road style is unavailable"));plainBlock(style.blockId());
        var route=validateRoute(world,guild,actor,start,end,groundY,null);var rect=GuildRoadPlanner.rectangle(route);var bounds=bounds(rect,groundY);
        java.util.function.Supplier<BsonDocument> capture=() -> files().capture(world,bounds,Set.of(),false,false);
        var beforeDoc=world.isInThread() ? capture.get() : com.hexvane.eterniamod.hexplots.terraform.PlotTerraformer.readWhenReady(world,capture);
        requireGround(beforeDoc,route.size());
        var afterDoc=beforeDoc.clone();for(var value:afterDoc.getArray("blocks"))value.asDocument().put("name",new BsonString(style.blockId()));
        UUID operation=UUID.randomUUID();var before=files().save(operation+"-road-before.json",bounds,beforeDoc);var after=files().save(operation+"-road-after.json",bounds,afterDoc);
        return new Preview(actor,new Road(UUID.randomUUID(),guild,root.getPlotId(),world.getName(),rect,groundY,style.blockId(),before.file(),after.file(),operation,State.ADDING),false,Instant.now().plusSeconds(90));
    }
    Preview previewRemoval(World world,UUID actor,UUID id){
        var road=find(id);if(!canRemoveNow(world,actor,road)||!road.world().equals(world.getName())||road.state()==State.REMOVED)throw new IllegalStateException("Guild road permission or ownership of an intersected attached plot is required");
        return new Preview(actor,road,true,Instant.now().plusSeconds(90));
    }
    void confirm(World world,Preview preview)throws Exception{
        beginEdit();
        try { applyPreview(world, preview); } finally { editing.set(false); }
    }
    private void applyPreview(World world,Preview preview)throws Exception{
        if(Instant.now().isAfter(preview.expires())||!world.getName().equals(preview.road().world()))throw new IllegalStateException("Road preview expired or belongs to another world");
        var road=preview.road();
        if(preview.remove()){
            confirmRemoval(world,preview);return;
        }
        var services = plugin.getServices();
        if (!guild(preview.actor()).equals(road.guild()) || !root(world,road.guild(),true).getPlotId().equals(road.rootProperty()))
            throw new IllegalStateException("Your guild estate changed.");
        plainBlock(road.blockId());
        if (styles(road.guild()).stream().noneMatch(s -> s.blockId().equals(road.blockId())))
            throw new IllegalStateException("Road style ownership changed");
        var plotsRevision = PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getRevision());
        var instancesRevision = services.provenance().instancesVersion();
        var route = validateRoute(world,road.guild(),preview.actor(),start(road),end(road),road.groundY(),null);
        var before = files().load(road.before());
        var after = files().load(road.after());
        var journal = services.journal();
        var op = prepare(road,"GUILD_ROAD_ADD");
        var touched = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            registry.put(road);
            PropWork.world(world, () -> {
                var plots = EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin);
                var access = menuAccess(preview.actor());
                if (Instant.now().isAfter(preview.expires()) || plots.getRevision()!=plotsRevision
                        || services.provenance().instancesVersion()!=instancesRevision || !road.guild().equals(access.guild())
                        || access.styles().stream().noneMatch(style -> style.blockId().equals(road.blockId())))
                    throw new IllegalStateException("The road or your building permission changed. Preview it again.");
                var properties = new HashSet<>(intersecting(world,road));
                properties.add(road.rootProperty());
                for (var id : properties) {
                    var slot = services.housing().slotNow(id).orElseThrow();
                    var owner = HousingAccess.owner(plots.getPlot(id));
                    if (!slot.owner().equals(owner) || slot.state()!=HousingService.State.ACTIVE
                            || (owner.kind()==Owner.Kind.GUILD ? !owner.equals(Owner.guild(road.guild()))
                                : !road.guild().equals(slot.attachedGuild()) || services.guilds().membershipNow(owner.id())
                                    .filter(m -> m.guildId().equals(road.guild())).isEmpty()
                                    || !preview.actor().equals(owner.id()) && !registry.easement(id,road.guild())))
                        throw new IllegalStateException("A plot on the road changed. Preview it again.");
                    if (owner.kind()==Owner.Kind.GUILD ? journal.hasOtherHousingLockNow(owner,road.operation()) : journal.hasHousingLockNow(owner))
                        throw new IllegalStateException("A plot on the road is busy. Preview it again.");
                }
                requireClearTerrain(world,route,road.groundY());
                try { return scoped(world,road,() -> {
                    requireSame(files().capture(world,before.bounds(),Set.of(),false,false),before.document());
                    touched.set(true);
                    files().apply(world,after,after.bounds().origin());
                    files().verify(world,after,after.bounds().origin(),Set.of(),false);
                    return null;
                }); } catch(RuntimeException failure) { throw failure; } catch(Exception failure) { throw new IllegalStateException("Could not build the road",failure); }
            });
            NativePlacementTransactions.flush(world,after.bounds());
            op=journal.advance(op.id(),op.revision(),JournalService.State.WORLD_APPLIED);
            registry.put(road.state(State.ACTIVE,op.id()));
            journal.advance(op.id(),op.revision(),JournalService.State.COMPLETED);
        } catch(Throwable failure) {
            if (!touched.get()) {
                try {
                    registry.put(road.state(State.REMOVED,op.id()));
                    journal.advance(op.id(),op.revision(),JournalService.State.CANCELLED);
                } catch(Throwable cleanup) {
                    failure.addSuppressed(cleanup);
                    retainRecovery(road,op.id(),failure);
                }
                throw failure;
            }
            retainRecovery(road,op.id(),failure);
            throw new IllegalStateException("Road operation needs recovery. Its snapshots and protected columns are retained.",failure);
        }
    }
    /** Complete intersecting segments are returned to terrain before any plot baseline is compared. */
    void beforePack(World world,HubPlotRecord plot)throws Exception{
        beginEdit();
        try {
            for (var road : roads()) {
                if (road.world().equals(world.getName()) && (com.hexvane.eterniamod.housing.PlotAreas.overlaps(plot,road.rectangle())
                    || road.guild().equals(plot.getGuildOwnerUuid()))) remove(world,road,null);
            }
            if(plot.getGuildOwnerUuid()==null&&plot.getAttachedGuildUuid()!=null&&registry.easement(plot.getPlotId(),plot.getAttachedGuildUuid()))registry.easement(plot.getPlotId(),plot.getAttachedGuildUuid(),false);
        } finally {
            editing.set(false);
        }
    }
    private Set<UUID> intersecting(World world,Road road) {
        publicClear(world,road.rectangle());
        var ids = new HashSet<UUID>();
        for (var plot : EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).listPlots()) {
            if (!com.hexvane.eterniamod.housing.PlotAreas.overlaps(plot,road.rectangle())) continue;
            if (HousingAccess.owner(plot) == null) throw new IllegalStateException("An intersecting plot has no known owner");
            ids.add(plot.getPlotId());
        }
        return Set.copyOf(ids);
    }
    java.util.concurrent.CompletableFuture<Void> submitConfirmation(World world, Preview preview) {
        return PropWork.submit(preview.actor(),preview.road().rootProperty(), () -> {
            confirm(world,preview);
            return null;
        });
    }
    private void confirmRemoval(World world, Preview preview) throws Exception {
        var road = preview.road();
        if (!preview.remove() || Instant.now().isAfter(preview.expires()) || !road.world().equals(world.getName())
                || !find(road.id()).equals(road)) throw new IllegalStateException("The road preview has changed. Open it again.");
        remove(world,road,preview.actor());
    }
    private void remove(World world,Road current,UUID actor)throws Exception{
        boolean recovering=current.state()!=State.ACTIVE;
        var plots = PropWork.world(world, () -> intersecting(world,current));
        var services = plugin.getServices();
        var slots = services.batch(() -> {
            var active = plots.stream().map(id -> services.housing().slot(id)
                .filter(s -> s.state()==HousingService.State.ACTIVE).orElseThrow(() -> new IllegalStateException("An intersecting plot is moving or requires recovery"))).toList();
            if (actor != null && !canManage(actor,current.guild()) && active.stream().noneMatch(s ->
                    s.owner().equals(Owner.player(actor)) && current.guild().equals(s.attachedGuild())))
                throw new IllegalStateException("You no longer have permission to remove this road.");
            return active;
        });
        var before=files().load(current.before());var after=files().load(current.after());
        var journal=plugin.getServices().journal();var road=current.state(State.REMOVING,recovering?current.operation():UUID.randomUUID());
        var op=recovering?journal.find(current.operation()).orElseThrow():prepare(road,"GUILD_ROAD_REMOVE");
        try{
            if(recovering&&op.state()!=JournalService.State.RECOVERY_REQUIRED)op=journal.advance(op.id(),op.revision(),JournalService.State.RECOVERY_REQUIRED);
            registry.put(road);
            PropWork.world(world, () -> {
                if (!plots.equals(intersecting(world,road)) || slots.stream().anyMatch(s -> services.housing().slotNow(s.propertyId()).filter(s::equals).isEmpty())
                        || actor != null && !canRemoveNow(world,actor,road))
                    throw new IllegalStateException("An intersecting plot changed during road removal");
                try { return scoped(world,road,()->{files().apply(world,before,before.bounds().origin());files().verify(world,before,before.bounds().origin(),Set.of(),false);return null;}); }
                catch (Exception failure) { throw new IllegalStateException("Could not restore the road terrain",failure); }
            });
            NativePlacementTransactions.flush(world,before.bounds());
            if(recovering){registry.put(road.state(State.REMOVED,op.id()));journal.advance(op.id(),op.revision(),JournalService.State.CANCELLED);}
            else{op=journal.advance(op.id(),op.revision(),JournalService.State.WORLD_APPLIED);registry.put(road.state(State.REMOVED,op.id()));journal.advance(op.id(),op.revision(),JournalService.State.COMPLETED);}
            var remaining=new HashMap<>(emergency);remaining.remove(road.id());emergency=Map.copyOf(remaining);
        }catch(Throwable failure){retainRecovery(road,op.id(),failure);throw new IllegalStateException("Road removal needs recovery; the saved terrain and protected road are retained",failure);}
    }
    private JournalService.Operation prepare(Road road,String kind)throws IOException{
        var journal=plugin.getServices().journal();var op=journal.prepare(road.operation(),kind,Owner.guild(road.guild()),road.rootProperty().toString());
        try{var manifest=files().files().write(op.id()+"-road.json",JSON.toJson(road).getBytes(StandardCharsets.UTF_8));return journal.attachVerifiedSnapshot(op.id(),op.revision(),manifest.reference(),manifest.sha256());}
        catch(IOException|RuntimeException failure){try{var current=journal.find(op.id()).orElseThrow();journal.advance(current.id(),current.revision(),JournalService.State.CANCELLED);}catch(Throwable cancellation){failure.addSuppressed(cancellation);}throw failure;}
    }
    private void retainRecovery(Road road,UUID operation,Throwable failure){
        var recovery=road.state(State.RECOVERY,operation);var protectedNow=new HashMap<>(emergency);protectedNow.put(road.id(),recovery);emergency=Map.copyOf(protectedNow);
        try{registry.put(recovery);}catch(Throwable persistenceFailure){failure.addSuppressed(persistenceFailure);}
        try{NativePlacementTransactions.lock(plugin,operation);}catch(Throwable journalFailure){failure.addSuppressed(journalFailure);}
    }
    private List<GuildRoadPlanner.Cell> validateRoute(World world,UUID guild,UUID actor,GuildRoadPlanner.Cell start,GuildRoadPlanner.Cell end,int y,UUID ignore)throws IOException{
        if(!plugin.getInfrastructure().isHousing(world.getName())||y<0||y>316)throw new IllegalStateException("Roads require a configured housing world and supported height");
        var zone=new ArrayList<PlotRect>();var forbidden=new ArrayList<PlotRect>();var structures=new ArrayList<PlotRect>();
        var infrastructure=plugin.getInfrastructure().world(world.getName()).orElseThrow();forbidden.addAll(infrastructure.roads());forbidden.addAll(infrastructure.portals());
        for(var road:roads())if(road.world().equals(world.getName())&&!road.id().equals(ignore))forbidden.add(road.rectangle());
        var plots=PropWork.world(world, () -> EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).listPlots().stream().map(HubPlotRecord::snapshot).toList());
        var services=plugin.getServices();
        var data=services.batch(()->{var result=new HashMap<UUID,PlotData>();
            // The plot metadata belongs to this world thread and is captured before file/terrain work.
            for(var plot:plots){var owner=HousingAccess.owner(plot);var slot=owner==null?null:services.housing().slot(plot.getPlotId()).orElse(null);
                boolean member=guild.equals(plot.getGuildOwnerUuid())||guild.equals(plot.getAttachedGuildUuid())&&plot.getOwnerUuid()!=null&&services.guilds().membership(plot.getOwnerUuid()).map(m->guild.equals(m.guildId())).orElse(false);
                result.put(plot.getPlotId(),new PlotData(slot,member,HousingAccess.locked(plugin,plot),services.provenance().instances(plot.getPlotId())));}
            return Map.copyOf(result);
        });
        for(var plot:plots){
            var rects=com.hexvane.eterniamod.housing.PlotAreas.rects(plot);var state=data.get(plot.getPlotId());var slot=state.slot();boolean member=state.member();
            boolean consent=guild.equals(plot.getGuildOwnerUuid())||actor.equals(plot.getOwnerUuid())||registry.easement(plot.getPlotId(),guild);
            boolean usable=member&&consent&&slot!=null&&slot.state()==HousingService.State.ACTIVE&&slot.propertyId().equals(plot.getPlotId())&&!state.locked();
            if(usable)zone.addAll(rects);else forbidden.addAll(rects);
            for(var item:state.instances())if(item.state().equals("PLACED")){
                var image=files().load(new SnapshotFiles.Saved(item.nativeData().get("after"),item.nativeData().get("afterHash")));var b=image.bounds();var objectRect=new PlotRect(b.minX(),b.minZ(),b.maxX()-b.minX(),b.maxZ()-b.minZ());
                boolean structure="HOUSE".equals(item.nativeData().get("kind"));var prop=plugin.getPropCatalog().get(item.nativeData().get("catalog"));structure|=prop!=null&&"addition".equals(prop.getCategory());
                if(structure)structures.add(objectRect);else forbidden.add(objectRect);
            }
        }
        var route=GuildRoadPlanner.route(start,end,zone,forbidden,structures);
        return PropWork.world(world, () -> {
            requireClearTerrain(world,route,y);
            return route;
        });
    }
    private static void requireClearTerrain(World world,List<GuildRoadPlanner.Cell> route,int y) {
        for(var cell:route){if(!naturalGround(world,cell.x(),y,cell.z())||!empty(world,cell.x(),y+1,cell.z())||!empty(world,cell.x(),y+2,cell.z()))throw new IllegalStateException("Roads need level natural ground with two clear, dry blocks above every cell");}
    }
    private void publicClear(World world,PlotRect rect){var plan=plugin.getInfrastructure().world(world.getName()).orElseThrow();if(plan.roads().stream().anyMatch(r->r.overlaps(rect))||plan.portals().stream().anyMatch(r->r.overlaps(rect)))throw new IllegalStateException("Public infrastructure now overlaps this road; operator review is required");}
    private <T>T scoped(World world,Road road,java.util.concurrent.Callable<T> action)throws Exception{
        world.getEntityStore().getStore().assertThread();publicClear(world,road.rectangle());
        if(roads().stream().anyMatch(r->!r.id().equals(road.id())&&r.world().equals(world.getName())&&r.rectangle().overlaps(road.rectangle())))throw new IllegalStateException("Road registry overlap needs operator review");
        return plugin.getInfrastructure().withGuildRoadWrite(world.getName(),road.rectangle(),action);
    }
    private static NativeSnapshotStore.Bounds bounds(PlotRect r,int y){return new NativeSnapshotStore.Bounds(r.x(),y,r.z(),r.endX(),y+1,r.endZ());}
    private static GuildRoadPlanner.Cell start(Road r){return new GuildRoadPlanner.Cell(r.rectangle().x(),r.rectangle().z());}
    private static GuildRoadPlanner.Cell end(Road r){return new GuildRoadPlanner.Cell(r.rectangle().endX()-1,r.rectangle().endZ()-1);}
    private static void plainBlock(String id){var block=BlockType.getAssetMap().getAsset(id);if(block==null||!block.isCubeDrawType()||block.getBlockEntity()!=null)throw new IllegalStateException("Road style must be a plain cube block");}
    private static boolean naturalGround(World w,int x,int y,int z){if(ChunkSectionBlockUtil.sectionRefAt(w,x,y,z)==null)return false;var block=ChunkSectionBlockUtil.blockType(w,x,y,z);if(block==null||!block.isCubeDrawType()||block.getBlockEntity()!=null)return false;String id=block.getId();return id.startsWith("Soil_")||id.startsWith("Grass_")||id.startsWith("Sand_")||id.equals("Rock_Stone_Cobble")||id.equals("Rock_Stone");}
    private static boolean empty(World w,int x,int y,int z){var ref=ChunkSectionBlockUtil.sectionRefAt(w,x,y,z);if(ref==null)return false;var block=ChunkSectionBlockUtil.blockType(w,x,y,z);var fluid=w.getChunkStore().getStore().getComponent(ref,com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection.getComponentType());return (block==null||block==BlockType.EMPTY||block.getMaterial()==com.hypixel.hytale.protocol.BlockMaterial.Empty)&&(fluid==null||fluid.getFluidId(x,y,z)==0);}
    private static void requireGround(BsonDocument doc,int count){if(doc.getArray("blocks").size()!=count||!doc.getArray("fluids",new BsonArray()).isEmpty())throw new IllegalStateException("Road ground has missing or fluid cells");for(var v:doc.getArray("blocks")){var b=v.asDocument();if(b.containsKey("components")||b.getInt32("filler",new BsonInt32(0)).getValue()!=0)throw new IllegalStateException("Road cannot replace a functional or multiblock cell");}}
    private static Map<String,BsonDocument> cells(BsonDocument doc,String field){var result=new HashMap<String,BsonDocument>();for(var v:doc.getArray(field,new BsonArray())){var b=v.asDocument().clone();String key=b.getInt32("x")+","+b.getInt32("y")+","+b.getInt32("z");b.remove("support");result.put(key,b);}return result;}
    private static void requireSame(BsonDocument actual,BsonDocument expected){if(!cells(actual,"blocks").equals(cells(expected,"blocks"))||!cells(actual,"fluids").equals(cells(expected,"fluids")))throw new IllegalStateException("Road cells changed; make a new preview or request recovery review");}
    private static void requireKnown(BsonDocument actual,BsonDocument before,BsonDocument after){Map<String,BsonDocument> a=cells(actual,"blocks"),b=cells(before,"blocks"),c=cells(after,"blocks");if(!a.keySet().equals(b.keySet())||!cells(actual,"fluids").equals(cells(before,"fluids")))throw new IllegalStateException("Road recovery has unknown cells or fluids");for(String key:a.keySet())if(!a.get(key).equals(b.get(key))&&!a.get(key).equals(c.get(key)))throw new IllegalStateException("Road recovery found an unrecognized edit; retain snapshots for review");}
}

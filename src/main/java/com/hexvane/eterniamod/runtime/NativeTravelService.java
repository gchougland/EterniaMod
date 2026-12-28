package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.building.PrefabLocalOffset;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.housing.*;
import com.hexvane.eterniamod.hub.*;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.math.vector.Transform;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.teleport.Teleport;
import com.hypixel.hytale.server.core.universe.*;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.joml.Vector3d;

public final class NativeTravelService {
    private static final WorkerPools.Key<ExecutorService> HOME_LOOKUPS = new WorkerPools.Key<>("Home travel",
        () -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
            Thread.ofPlatform().daemon().name("eternia-home").factory()));
    private final Set<UUID> pendingHome = ConcurrentHashMap.newKeySet();
    private final EterniaModPlugin plugin;
    public NativeTravelService(EterniaModPlugin plugin){this.plugin=plugin;}
    public boolean canUseTravel(Ref<EntityStore> ref,Store<EntityStore> store,UUID player) {
        var origin=travelOrigin(ref,store,player);
        if(origin==null || origin.publicPortal())return origin!=null;
        var owner=origin.owner();
        return (owner.kind()!=Owner.Kind.GUILD || plugin.getServices().guilds().canNow(player,owner.id(),"convenience.use"))
            && plugin.getServices().ownership().ownsWaygateNow(owner);
    }

    private record TravelOrigin(boolean publicPortal, Owner owner) {}

    private TravelOrigin travelOrigin(Ref<EntityStore> ref, Store<EntityStore> store, UUID player) {
        var world = store.getExternalData().getWorld();
        var plan = plugin.getInfrastructure().world(world.getName()).orElse(null);
        var transform = store.getComponent(ref, TransformComponent.getComponentType());
        if (plan == null || transform == null) return null;
        var pos = transform.getPosition();
        var point = new PlotRect((int)Math.floor(pos.x), (int)Math.floor(pos.z), 1, 1);
        if (plan.allowsPublicTravelFrom(point)) return new TravelOrigin(true, null);
        var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).findPlotContainingHorizontal(point.x(), point.z());
        if (plot == null) return null;
        if (plot.isOwnedBy(player)) return new TravelOrigin(false, Owner.player(player));
        var guild = plot.getGuildOwnerUuid();
        return guild == null ? null : new TravelOrigin(false, Owner.guild(guild));
    }

    private boolean permitsTravel(TravelOrigin origin, UUID player) {
        if (origin == null || origin.publicPortal()) return origin != null;
        var owner = origin.owner();
        return (owner.kind() != Owner.Kind.GUILD || plugin.getServices().guilds().can(player, owner.id(), "convenience.use"))
            && plugin.getServices().ownership().owns(owner, "eternia:convenience/teleporter");
    }

    public CompletableFuture<Boolean> canUseTravelAsync(Ref<EntityStore> ref, Store<EntityStore> store, UUID player) {
        var world = store.getExternalData().getWorld();
        var origin = travelOrigin(ref, store, player);
        if (origin == null || origin.publicPortal()) return CompletableFuture.completedFuture(origin != null);
        var services = plugin.getServices();
        return com.hexvane.eterniamod.socialui.SocialUiBootstrap.supply(services, () -> services.batch(() -> permitsTravel(origin, player)))
            .thenApplyAsync(allowed -> allowed && ref.isValid() && origin.equals(travelOrigin(ref, store, player)), world);
    }
    public void selectWorld(PlayerRef player,String worldName) {
        var ref=player.getReference();if(ref==null||!ref.isValid())return;var store=ref.getStore();
        if(!canUseTravel(ref,store,player.getUuid())){player.sendMessage(Message.raw("Use a public portal or an unlocked home teleporter."));return;}
        var plan=plugin.getInfrastructure().world(worldName).orElseThrow(()->new IllegalArgumentException("Unknown destination"));
        World target=Universe.get().getWorld(worldName);
        if(target!=null&&plan.role().equals("adventure")){enterAdventure(player,ref,store,target,plan);return;}
        if(target!=null&&plan.role().equals("housing")){
            travel(player,housingLanding(player.getUuid(),target)).thenAccept(ok->{if(!ok)player.sendMessage(Message.raw("This destination is not available right now. Try again in a moment."));});
            return;
        }
        if(target==null||plan.arrival()==null){player.sendMessage(Message.raw("This destination is not available yet."));return;}
        arrive(player,target,new Vector3d(plan.arrival().x(),plan.arrival().y(),plan.arrival().z()),null).thenAccept(ok->{if(!ok)player.sendMessage(Message.raw("The destination is obstructed. An administrator needs to clear its arrival point."));});
    }
    /**
     * Takes a player to the Hub's arrival from anywhere, for {@code /hub}. Unlike {@link #selectWorld} it needs no portal:
     * going home to the Hub is always allowed. Returns a message for the player when it cannot.
     */
    public Optional<String> goToHub(PlayerRef player) {
        var hub=plugin.getInfrastructure().worlds().entrySet().stream().filter(e->e.getValue().role().equals("hub")).findFirst().orElse(null);
        if(hub==null)return Optional.of("The Hub has not been set up yet.");
        World target=Universe.get().getWorld(hub.getKey());var arrival=hub.getValue().arrival();
        if(target==null||arrival==null)return Optional.of("The Hub is not available right now. Try again in a moment.");
        arrive(player,target,new Vector3d(arrival.x(),arrival.y(),arrival.z()),null).thenAccept(ok->{if(!ok)player.sendMessage(Message.raw("The Hub arrival is blocked. Please tell an administrator."));});
        return Optional.empty();
    }
    /** Where a housing world receives a player: their plot there, or its first portal town, or the world's own arrival. */
    public CompletableFuture<Landing> housingLanding(UUID player,World world) {
        var home=plugin.getServices().housing().travelHome(player,Set.of(world.getName())).orElse(null);
        return or(or(propertyLanding(player,home),()->com.hexvane.eterniamod.town.TownRoadNetwork.firstPortalTown(world.getName())
            .map(town->landing(world,new Vector3d(town.x(),town.y(),town.z()),null,new Rotation3f())).orElseGet(()->CompletableFuture.completedFuture(null))),()->{
            var arrival=plugin.getInfrastructure().world(world.getName()).map(HousingInfrastructure.WorldPlan::arrival).orElse(null);
            return arrival==null?CompletableFuture.completedFuture(null):landing(world,new Vector3d(arrival.x(),arrival.y(),arrival.z()),null,new Rotation3f());
        });
    }
    /** A world visited before resumes where the player left it; a first visit starts at the world's spawn. */
    private void enterAdventure(PlayerRef player,Ref<EntityStore> ref,Store<EntityStore> store,World target,HousingInfrastructure.WorldPlan plan) {
        var component=store.getComponent(ref,Player.getComponentType());
        // The engine writes this whenever the player leaves the world, by travel or by logging out there.
        var visited=component==null?null:component.getPlayerConfigData().getPerWorldData().get(target.getName());
        var last=visited==null?null:visited.getLastPosition();
        if(last!=null){teleport(player,target,new Transform(new Vector3d(last.getPosition()),new Rotation3f(last.getRotation())));return;}
        if(plan.arrival()!=null){arrive(player,target,new Vector3d(plan.arrival().x(),plan.arrival().y(),plan.arrival().z()),null).thenAccept(ok->{if(!ok)player.sendMessage(Message.raw("The destination is obstructed. An administrator needs to clear its arrival point."));});return;}
        target.getWorldConfig().getSpawnProvider().getSpawnPointAsync(target,player.getUuid()).thenAccept(spawn->{
            if(spawn==null){player.sendMessage(Message.raw("This destination is not available yet."));return;}
            var point=new Vector3d(spawn.getPosition());var facing=new Rotation3f(spawn.getRotation());
            arrive(player,target,point,null,facing).thenAccept(ok->{if(!ok)teleport(player,target,new Transform(point,facing));});
        }).exceptionally(error->{plugin.getLogger().atWarning().withCause(error).log("Could not resolve world spawn");return null;});
    }
    /** Exact placement on a known spot such as a portal pad, after its chunks are loaded. */
    public CompletableFuture<Boolean> place(PlayerRef player,World world,Transform transform){return teleport(player,world,transform);}
    /** Exact placement for a spot the player already stood on; only the chunks are prepared. */
    private CompletableFuture<Boolean> teleport(PlayerRef player,World world,Transform transform) {
        return TravelLanding.load(world,transform.getPosition(),1).thenCompose(loaded->{
            var result=new CompletableFuture<Boolean>();var ref=player.getReference();
            if(ref==null||!ref.isValid()){result.complete(false);return result;}
            var source=ref.getStore();source.getExternalData().getWorld().execute(()->{
                if(!ref.isValid()){result.complete(false);return;}
                source.putComponent(ref,Teleport.getComponentType(),Teleport.createForPlayer(world,transform));result.complete(true);
            });return result;
        }).exceptionally(error->{plugin.getLogger().atWarning().withCause(error).log("Could not return to the last position");return false;});
    }
    /** Destination chunks are already loaded. Check origin and portal access again on the original world. */
    boolean placePreparedRandom(PlayerRef player, Ref<EntityStore> original, World world, Vector3d point) {
        if (player.getReference() != original || !original.isValid() || original.getStore().getExternalData().getWorld() != world
            || !RandomTeleport.available(plugin,world.getName()) || !canUseTravel(original,original.getStore(),player.getUuid())) return false;
        original.getStore().putComponent(original,Teleport.getComponentType(),Teleport.createForPlayer(world,new Transform(point,new Rotation3f())));
        return true;
    }
    /** Travels to the owner's home plot. */
    public void visitPlot(PlayerRef player,Owner owner) {
        plugin.getServices().housing().journalHome(owner, housingWorlds()).ifPresent(property -> visitPlot(player, property));
    }
    /** Travels to the edge of one plot the player owns or whose guild they may visit. */
    public void visitPlot(PlayerRef player,UUID propertyId) {
        plugin.getServices().housing().propertyNow(propertyId).ifPresent(property -> visitPlot(player, property));
    }

    private boolean mayVisit(UUID visitor, Owner owner) {
        return owner.kind() == Owner.Kind.GUILD
            ? plugin.getServices().guilds().canNow(visitor, owner.id(), "housing.visit")
            : owner.id().equals(visitor) || plugin.getServices().friends().allowsNow(owner.id(), visitor, "housing.visit");
    }

    private void visitPlot(PlayerRef player, HousingService.Property property) {
        var ref = player.getReference();
        var slot = property.slot();
        var visitor = player.getUuid();
        if (ref == null || !ref.isValid() || slot.state() != HousingService.State.ACTIVE
            || property.location() == null || !mayVisit(visitor, slot.owner())) return;
        var destination = Universe.get().getWorld(property.location().worldId());
        if (destination == null) return;
        var source = ref.getStore();
        var sourceWorld = source.getExternalData().getWorld();
        var origin = travelOrigin(ref, source, visitor);
        String portalHint = "Use Locate plot from the Hub or a public portal. The plot coordinates are shown in My plots.";
        if (origin == null) { player.sendMessage(Message.raw(portalHint)); return; }
        CompletableFuture.supplyAsync(() -> {
            var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(destination, plugin).getPlot(slot.propertyId());
            return plot == null ? null : PlotAreas.arrival(plot);
        }, destination).thenCompose(edge -> edge == null ? CompletableFuture.completedFuture(null) : plotEdgeLanding(destination, edge))
            .thenComposeAsync(landing -> {
                if (!ref.isValid() || !ref.equals(player.getReference())) return CompletableFuture.completedFuture(null);
                if (landing == null) {
                    player.sendMessage(Message.raw("The plot arrival is obstructed. Use the coordinates in My plots to reach it."));
                    return CompletableFuture.completedFuture(null);
                }
                if (!origin.equals(travelOrigin(ref, source, visitor))) {
                    player.sendMessage(Message.raw(portalHint));
                    return CompletableFuture.completedFuture(null);
                }
                return canUseTravelAsync(ref, source, visitor).thenAcceptAsync(allowed -> {
                    if (!ref.isValid() || !ref.equals(player.getReference())) return;
                    if (!allowed || !origin.equals(travelOrigin(ref, source, visitor))) { player.sendMessage(Message.raw(portalHint)); return; }
                    if (!mayVisit(visitor, slot.owner()) || plugin.getServices().housing().slotNow(slot.propertyId()).filter(slot::equals).isEmpty()) {
                        player.sendMessage(Message.raw("This plot is no longer available to visit."));
                        return;
                    }
                    source.putComponent(ref, Teleport.getComponentType(), Teleport.createForPlayer(destination, landing.point(), landing.facing()));
                    player.sendMessage(Message.raw(slot.owner().equals(Owner.player(visitor))
                        ? "Your plot. Open /e housing to choose a house or decoration." : "Welcome to the plot."));
                }, sourceWorld);
            }, sourceWorld).exceptionally(error -> {
                plugin.getLogger().atWarning().withCause(error).log("Could not visit plot %s", slot.propertyId());
                player.sendMessage(Message.raw("Plot travel is busy. Try again in a moment."));
                return null;
            });
    }
    public enum JoinTarget { FIRST_JOIN, NEWCOMER, HOME }
    /** A checked place to stand: the world, a safe cell and the way to face. */
    public record Landing(World world,Vector3d point,Rotation3f facing) {
        public Transform transform(){return new Transform(new Vector3d(point),new Rotation3f(facing));}
    }
    /** Players with a plot always come home; others meet the Hub NPCs first, then wait in the housing area to claim. */
    public static JoinTarget joinTarget(boolean introduced,boolean activePlot){return activePlot?JoinTarget.HOME:introduced?JoinTarget.NEWCOMER:JoinTarget.FIRST_JOIN;}
    /**
     * Where a connecting player should appear, resolved before they enter any world so the engine spawns them there.
     * That avoids a visible hop after loading in.
     */
    public CompletableFuture<Landing> joinLanding(UUID player) {
        return homeLanding(player);
    }
    /** Home first, then the empty plot, then wherever a player without a plot belongs. */
    public void returnHome(PlayerRef player){travel(player,homeLanding(player.getUuid()));}
    public void returnHub(PlayerRef player){travel(player,hubLanding());}
    /** Steps a player to the nearest safe spot by {@code point} in {@code world} (no world change). */
    public CompletableFuture<Boolean> stepTo(PlayerRef player,World world,Vector3d point){return arrive(player,world,point,null);}
    private CompletableFuture<Landing> homeLanding(UUID player) {
        var property=plugin.getServices().housing().journalHome(Owner.player(player), housingWorlds()).orElse(null);
        return or(propertyLanding(player, property), () -> withoutHomeLanding(player));
    }

    public void goToOwnPlot(PlayerRef player) {
        goToOwnPlot(player, null);
    }

    public void goToOwnPlot(PlayerRef player, UUID selectedPlot) {
        UUID id = player.getUuid();
        var property = plugin.getServices().housing().travelHome(id, housingWorlds(), selectedPlot);
        if (property.isEmpty()) {
            player.sendMessage(Message.raw(selectedPlot == null ? "Claim a plot in a housing world first with /e claim."
                : "That plot is no longer available for travel."));
            return;
        }
        if (!pendingHome.add(id)) return;
        travel(player, propertyLanding(id, property.get())).whenComplete((ok, error) -> {
            pendingHome.remove(id);
            if (player.getReference() != null) player.sendMessage(Message.raw(Boolean.TRUE.equals(ok)
                ? "Welcome home." : "Your plot could not be reached. Try again in a moment."));
        });
    }

    public Set<String> housingWorlds() {
        var worlds = new HashSet<String>();
        plugin.getInfrastructure().worlds().forEach((name, plan) -> {
            if (plan.supportsHousing()) worlds.add(name);
        });
        return Set.copyOf(worlds);
    }

    /** Whether plots can be claimed and set down in a world now. Memory only. */
    public boolean takesPlots(String world) {
        return !plugin.getClaimClosures().isClosed(world) && plugin.getInfrastructure().world(world).map(plan -> plan.supportsHousing()).orElse(false);
    }

    /** The housing worlds that take plots now. */
    public Set<String> openHousingWorlds() {
        return housingWorlds().stream().filter(world -> !plugin.getClaimClosures().isClosed(world)).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** Makes a plot the one /home goes to. False when it is not theirs to choose. */
    public CompletableFuture<Boolean> setTravelHome(PlayerRef player, UUID propertyId) {
        var worlds = housingWorlds();
        var id = player.getUuid();
        try {
            return CompletableFuture.supplyAsync(() -> plugin.getServices().housing().setTravelHome(id, propertyId, worlds), HOME_LOOKUPS.get());
        } catch (RejectedExecutionException busy) {
            return CompletableFuture.failedFuture(new IllegalStateException("Plot travel is busy. Try again in a moment."));
        }
    }

    private CompletableFuture<Landing> propertyLanding(UUID player, HousingService.Property property) {
        var slot=property==null?null:property.slot();var location=property==null?null:property.location();
        World world=location==null?null:Universe.get().getWorld(location.worldId());
        if(slot==null||slot.state()!=HousingService.State.ACTIVE||world==null)return CompletableFuture.completedFuture(null);
        var points=new CompletableFuture<HomePoints>();
        world.execute(()->{
            try{
                var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(slot.propertyId());
                if(plot==null||!plot.isOwnedBy(player)){points.complete(null);return;}
                var fp=plot.getFootprint();var arrival=PlotAreas.arrival(plot);
                var building=plot.hasBuilding()?plot.getBuilding():null;var def=building==null?null:plugin.getBuildingCatalog().get(building.getBuildingId());
                Vector3d house=null;
                if(def!=null&&def.getSpawnLocalPos()!=null){int[] spawn=def.getSpawnLocalPos();var offset=PrefabLocalOffset.rotate(building.resolveRotationYaw(),spawn[0],spawn[1],spawn[2]);
                    house=new Vector3d(building.getAnchorX()+offset.x+.5,building.getAnchorY()+offset.y,building.getAnchorZ()+offset.z+.5);}
                points.complete(new HomePoints(house,arrival,NativeHousingChecks.rect(fp)));
            }catch(RuntimeException failure){points.completeExceptionally(failure);}
        });
        return points.thenCompose(found->{
            if(found==null)return CompletableFuture.completedFuture(null);
            java.util.function.Supplier<CompletableFuture<Landing>> edge = () -> plotEdgeLanding(world,found.edge());
            return found.house()==null?edge.get():or(landing(world,found.house(),found.area(),new Rotation3f()),edge);
        });
    }
    private record HomePoints(Vector3d house,PlotAreas.Arrival edge,PlotRect area) {}

    private CompletableFuture<Landing> plotEdgeLanding(World world, PlotAreas.Arrival edge) {
        var original = new Vector3d(edge.x(), edge.originalY(), edge.z());
        if (edge.terrainLevel() == null)
            return landing(world, original, edge.area(), new Rotation3f());
        var shaped = new Vector3d(edge.x(), edge.terrainLevel() + 1, edge.z());
        var area = edge.area();
        var centre = new Vector3d(area.x() + area.width() / 2.0, shaped.y, area.z() + area.depth() / 2.0);
        var edgeSearch = landing(world, shaped, area, new Rotation3f());
        if (shaped.y != original.y)
            edgeSearch = or(edgeSearch, () -> landing(world, original, area, new Rotation3f()));
        var interiorSearch = or(edgeSearch, () -> landing(world, centre, area, new Rotation3f()));
        return interiorSearch.thenComposeAsync(found -> {
            if (found != null) return CompletableFuture.completedFuture(found);
            // The centre column has been loaded by the interior search. A hillside can rise
            // well above the saved grade, even in the middle of the claimed hexagon.
            int floor = ChunkSectionBlockUtil.columnHeight(world, (int)Math.floor(centre.x), (int)Math.floor(centre.z));
            if (floor < 0) return CompletableFuture.completedFuture(null);
            return or(landing(world, new Vector3d(centre.x, floor + 1, centre.z), area, new Rotation3f()),
                () -> waterArrival(world, area.centerX(), floor, area.centerZ()));
        }, world);
    }

    /** Some claimed hexagons are underwater. Arrive at the open surface above ordinary water. */
    private CompletableFuture<Landing> waterArrival(World world, int x, int floor, int z) {
        int top = com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MAX_Y;
        if (floor + 3 >= top) return CompletableFuture.completedFuture(null);
        return com.hexvane.eterniamod.housing.NativeClaimCoordinator.loadSections(world,
            new PlotRect(x,z,1,1),floor+1,top).thenApplyAsync(ignored -> {
                if (plugin.getInfrastructure().protectedColumn(world.getName(),x,z)) return null;
                for (int y=floor+1; y+1<top; y++) {
                    if (ChunkSectionBlockUtil.blockId(world,x,y,z)!=0) return null;
                    var section=ChunkSectionBlockUtil.sectionRefAt(world,x,y,z);
                    if (section==null) return null;
                    var fluids=section.getStore().getComponent(section,FluidSection.getComponentType());
                    int id=fluids==null?0:fluids.getFluidId(x,y,z);
                    if (id==0) {
                        if (y==floor+1 || !clearAndDry(world,x,y+1,z)) return null;
                        return new Landing(world,new Vector3d(x+.5,y,z+.5),new Rotation3f());
                    }
                    var fluid=com.hypixel.hytale.server.core.asset.type.fluid.Fluid.getAssetMap().getAsset(id);
                    if (fluid==null || !("Water_Source".equals(fluid.getId()) || "Water".equals(fluid.getId()))) return null;
                }
                return null;
            },world);
    }
    private CompletableFuture<Landing> withoutHomeLanding(UUID player) {
        return plugin.getServices().accounts().introducedNow(player) ? newcomerLanding() : firstJoinLanding();
    }
    private CompletableFuture<Landing> firstJoinLanding(){return or(spotLanding(JoinSpawns.Kind.FIRST_JOIN),this::hubLanding);}
    private CompletableFuture<Landing> newcomerLanding() {
        return or(spotLanding(JoinSpawns.Kind.NEWCOMER),()->{
            var housing=housingArrival().orElse(null);World world=housing==null?null:Universe.get().getWorld(housing.getKey());
            if(world==null)return hubLanding();var p=housing.getValue().arrival();
            return or(landing(world,new Vector3d(p.x(),p.y(),p.z()),null,new Rotation3f()),this::hubLanding);
        });
    }
    private CompletableFuture<Landing> spotLanding(JoinSpawns.Kind kind) {
        var spot=plugin.getJoinSpawns().get(kind).orElse(null);World world=spot==null?null:Universe.get().getWorld(spot.world());
        if(world==null)return CompletableFuture.completedFuture(null);
        return landing(world,new Vector3d(spot.x(),spot.y(),spot.z()),null,new Rotation3f(0,spot.yaw(),0));
    }
    private CompletableFuture<Landing> hubLanding() {
        var hub=plugin.getInfrastructure().worlds().entrySet().stream().filter(e->e.getValue().role().equals("hub")&&e.getValue().arrival()!=null).findFirst().orElse(null);
        World world=hub==null?null:Universe.get().getWorld(hub.getKey());
        if(world==null)return CompletableFuture.completedFuture(null);
        var p=hub.getValue().arrival();return landing(world,new Vector3d(p.x(),p.y(),p.z()),null,new Rotation3f());
    }
    private static CompletableFuture<Landing> or(CompletableFuture<Landing> first,java.util.function.Supplier<CompletableFuture<Landing>> fallback) {
        return first.thenCompose(found->found!=null?CompletableFuture.completedFuture(found):fallback.get());
    }
    /** A separate housing world wins over a Hub that also hosts housing. */
    private Optional<Map.Entry<String,HousingInfrastructure.WorldPlan>> housingArrival() {
        return plugin.getInfrastructure().worlds().entrySet().stream().filter(e->e.getValue().supportsHousing()&&e.getValue().arrival()!=null&&Universe.get().getWorld(e.getKey())!=null)
            .min(Comparator.comparing((Map.Entry<String,HousingInfrastructure.WorldPlan> e)->e.getValue().role().equals("housing")?0:1).thenComparing(Map.Entry::getKey));
    }
    public CompletableFuture<Boolean> returnFromShop(PlayerRef player,String worldName,Vector3d point){
        var world=Universe.get().getWorld(worldName);if(world==null)return CompletableFuture.completedFuture(false);
        return arrive(player,world,point,null);
    }
    private CompletableFuture<Boolean> arrive(PlayerRef player,World world,Vector3d point,PlotRect allowed) {return arrive(player,world,point,allowed,new Rotation3f());}
    private CompletableFuture<Boolean> arrive(PlayerRef player,World world,Vector3d point,PlotRect allowed,Rotation3f facing) {return travel(player,landing(world,point,allowed,facing));}
    private CompletableFuture<Boolean> travel(PlayerRef player,CompletableFuture<Landing> landing) {
        return landing.thenCompose(found->{
            var result=new CompletableFuture<Boolean>();var ref=player.getReference();
            if(found==null||ref==null||!ref.isValid()){result.complete(false);return result;}
            var source=ref.getStore();source.getExternalData().getWorld().execute(()->{
                if(!ref.isValid()){result.complete(false);return;}
                source.putComponent(ref,Teleport.getComponentType(),Teleport.createForPlayer(found.world(),found.point(),found.facing()));result.complete(true);
            });return result;
        }).exceptionally(error->{plugin.getLogger().atWarning().withCause(error).log("Could not resolve safe travel destination");return false;});
    }
    /** Solid ground below and two free, dry cells at and above: a spot a player can stand on. World thread only. */
    public boolean standable(World world,int x,int y,int z){return safe(world,x,y,z,false);}
    /** Places the player exactly at a spot already checked, loading its chunks first. */
    public CompletableFuture<Boolean> place(PlayerRef player,World world,Vector3d point){return teleport(player,world,new Transform(point,new Rotation3f()));}
    /** Search a few cells around the point for solid ground with two free cells above; null when none is safe. */
    private CompletableFuture<Landing> landing(World world,Vector3d point,PlotRect allowed,Rotation3f facing) {
        return TravelLanding.load(world,point,2).thenCompose(chunk->{
            var result=new CompletableFuture<Landing>();world.execute(()->{
                try{
                    Vector3d target=null;
                    for(int radius=0;radius<=2&&target==null;radius++)for(int dx=-radius;dx<=radius&&target==null;dx++)for(int dz=-radius;dz<=radius&&target==null;dz++) {
                        int x=(int)Math.floor(point.x)+dx,z=(int)Math.floor(point.z)+dz,y=(int)Math.floor(point.y);
                        for(int dy:new int[]{0,1,-1,2,-2,3,-3})if((allowed==null||allowed.contains(x,z))&&safe(world,x,y+dy,z,allowed!=null)){target=new Vector3d(x+.5,y+dy,z+.5);break;}
                    }
                    result.complete(target==null?null:new Landing(world,target,facing));
                }catch(RuntimeException failure){result.completeExceptionally(failure);}
            });return result;
        });
    }
    private boolean safe(World w,int x,int y,int z,boolean homeInterior) {
        // Authored world arrivals may be on protected public pads; only home spawns must avoid infrastructure.
        if(homeInterior&&plugin.getInfrastructure().isHousing(w.getName())&&plugin.getInfrastructure().protectedColumn(w.getName(),x,z))return false;
        var floor=ChunkSectionBlockUtil.blockType(w,x,y-1,z);
        if(floor==null||!floor.getMaterial().name().equals("Solid"))return false;
        return clearAndDry(w,x,y,z) && clearAndDry(w,x,y+1,z);
    }
    private static boolean clearAndDry(World w,int x,int y,int z) {
        var section=ChunkSectionBlockUtil.sectionRefAt(w,x,y,z);
        if(section==null||ChunkSectionBlockUtil.blockId(w,x,y,z)!=0)return false;
        var fluids=section.getStore().getComponent(section,FluidSection.getComponentType());
        return fluids==null||fluids.getFluidId(x,y,z)==0;
    }
}

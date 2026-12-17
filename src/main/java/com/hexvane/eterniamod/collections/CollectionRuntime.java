package com.hexvane.eterniamod.collections;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.BlockMaterial;
import com.hypixel.hytale.protocol.AnimationSlot;
import com.hypixel.hytale.protocol.PlayerSkin;
import com.hypixel.hytale.protocol.packets.interface_.AddToServerPlayerList;
import com.hypixel.hytale.server.core.io.adapter.PacketAdapters;
import com.hypixel.hytale.server.core.io.adapter.PacketFilter;
import com.hypixel.hytale.server.core.io.adapter.PlayerPacketFilter;
import com.hypixel.hytale.server.core.modules.serverplayerlist.ServerPlayerListModule;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import com.hypixel.hytale.server.core.cosmetics.CosmeticsModule;
import com.hypixel.hytale.server.core.entity.AnimationUtils;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.event.events.player.RemovedPlayerFromWorldEvent;
import com.hypixel.hytale.server.core.modules.entity.component.*;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.modules.entity.player.PlayerSkinComponent;
import com.hypixel.hytale.server.core.modules.entity.tracker.NetworkId;
import com.hypixel.hytale.server.core.universe.*;
import com.hypixel.hytale.server.core.universe.world.ParticleUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3d;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Domain snapshots are read on one worker; every native read/write runs on its owning world. */
public final class CollectionRuntime implements AutoCloseable {
    private static final int WORLD_PET_BUDGET = 128;
    private final EterniaModPlugin plugin;
    private final EterniaServices services;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> { var thread = new Thread(task,"Eternia-collections"); thread.setDaemon(true); return thread; });
    private final Map<UUID,Appearance> appearances = new ConcurrentHashMap<>();
    private final Map<UUID,String> displayNames = new ConcurrentHashMap<>();
    private final Map<UUID,TitleLook> looks = new ConcurrentHashMap<>();
    private final Map<UUID,String> statuses = new ConcurrentHashMap<>();
    private final Set<UUID> skinless = ConcurrentHashMap.newKeySet();
    /** The last appearance problem written to the server log per player, so each one is logged once and not every two seconds. */
    private final Map<UUID,String> logged = new ConcurrentHashMap<>();
    private final Map<String,Map<UUID,VisiblePet>> worldPets = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private final AtomicBoolean refreshQueued=new AtomicBoolean();

    private final PacketFilter rosterFilter;
    CollectionRuntime(EterniaModPlugin plugin,EterniaServices services) {
        this.plugin=plugin;
        this.services=services;
        rosterFilter = PacketAdapters.registerOutbound((PlayerPacketFilter) (viewer, packet) -> {
            if (!(packet instanceof AddToServerPlayerList roster)) return false;
            var titled = MapPlayerList.titled(roster, displayNames, viewer.getHiddenPlayersManager()::isPlayerHidden);
            if (titled == roster) return false;
            viewer.getPacketHandler().write(titled);
            return true;
        });
        executor.scheduleWithFixedDelay(this::reconcile,2,RECONCILE_SECONDS,TimeUnit.SECONDS);
    }
    /** The timed check catches changes made elsewhere (grants, purchases). Collection page actions and players
     * arriving in a world ask for an update straight away, so this can run slowly and spare the database. */
    static final long RECONCILE_SECONDS=10;
    public String status(UUID player) { return closed?"Collection renderer is unavailable.":statuses.getOrDefault(player,"Collection changes apply in a few seconds."); }
    public String displayName(PlayerRef player) { return displayNames.getOrDefault(player.getUuid(),player.getUsername()); }
    /** The titles an online player wears and the colour they give, as text shown to players. Empty fields when none. */
    /** {@code rank} is the rank whose badge the nameplate shows (the highest held), or null. */
    public record TitleLook(String prefix,String suffix,String colour,String chatMark,String prefixId,String suffixId,String rank) {
        public static final TitleLook NONE=new TitleLook("","",null,null,null,null,null);
    }
    public TitleLook look(UUID player) { return looks.getOrDefault(player,TitleLook.NONE); }
    public void refresh() {
        if(closed||!refreshQueued.compareAndSet(false,true))return;
        try{executor.execute(()->{refreshQueued.set(false);reconcile();});}
        catch(RejectedExecutionException ignored){refreshQueued.set(false);}
    }

    private void reconcile() {
        if(closed||Universe.get()==null)return;
        try {
            var actors=Universe.get().getPlayers().stream().map(PlayerRef::getUuid).collect(java.util.stream.Collectors.toUnmodifiableSet());
            if(actors.isEmpty()){for(World world:List.copyOf(Universe.get().getWorlds().values()))if(world.isAlive())world.execute(()->{if(!closed&&world.isAlive())apply(world,Map.of(),List.of());});return;}
            var snapshot=services.readView(new RenderKey(actors),java.time.Duration.ofSeconds(10),()->{
                var data=services.collection().renderState(actors);var properties=new HashMap<UUID,Property>();
                for(var slot:services.housing().allSlots())if(slot.state()==HousingService.State.ACTIVE)
                    services.housing().property(slot.propertyId()).map(HousingService.Property::location).ifPresent(location->properties.put(slot.propertyId(),new Property(slot.propertyId(),location)));
                return new RenderSnapshot(data,Map.copyOf(properties));
            });
            var data=snapshot.data();
            if(data.needsRepair())services.collection().reconcileEntitlements();
            Map<String,CollectionService.Definition> catalog=new HashMap<>();data.definitions().forEach(definition->catalog.put(definition.id(),definition));
            Map<UUID,Selection> selections=new HashMap<>();
            for(PlayerRef player:List.copyOf(Universe.get().getPlayers())) {
                UUID actor=player.getUuid();
                var selected=data.selections().get(actor);if(selected==null)continue;
                try {
                    String prefix=title(catalog.get(selected.prefix())),suffix=title(catalog.get(selected.suffix()));
                    Map<String,String> outfit=Map.of();var outfitDefinition=catalog.get(selected.outfit());
                    if(outfitDefinition!=null)outfit=SkinComposer.outfit(plugin.getDataDirectory(),outfitDefinition.assetId());
                    Map<String,CollectionService.Definition> wearables=new HashMap<>();selected.wearables().forEach((slot,id)->{var definition=catalog.get(id);if(definition!=null)wearables.put(slot,definition);});
                    String chatMark = !prefix.isEmpty() && Titles.hasFounderBadge(selected.prefix()) ? "founder" : null;
                    String prefixId=prefix.isEmpty()?null:selected.prefix(),suffixId=suffix.isEmpty()?null:selected.suffix();
                    String rank=com.hexvane.eterniamod.nameplate.NameplatePlan.topRank(data.ranks().getOrDefault(actor,Set.of()),com.hexvane.eterniamod.ranks.RankPermissions.staffRanks(actor));
                    selections.put(actor,new Selection(prefix,suffix,TitleColors.get().forWorn(prefixId,suffixId),chatMark,prefixId,suffixId,rank,outfit,Map.copyOf(wearables)));
                } catch(RuntimeException failure) {
                    String status="Collection asset unavailable: "+safe(failure.getMessage());
                    statuses.put(actor,status);if(!status.equals(logged.put(actor,status)))plugin.getLogger().atWarning().log("Collection look for %s could not be read: %s",actor,safe(failure.getMessage()));
                }
            }
            var properties=snapshot.properties();
            List<PetPlan> pets=new ArrayList<>();
            for(var pet:data.pets()) {
                Owner owner=pet.owner();
                var definition=catalog.get(pet.contentId());if(definition==null||definition.kind()!=CollectionService.Kind.PET)continue;
                if(pet.assignment().equals("FOLLOWER")&&owner.kind()==Owner.Kind.PLAYER&&selections.containsKey(owner.id())) pets.add(new PetPlan(pet,definition,null));
                else if(pet.assignment().equals("PROPERTY")&&properties.containsKey(pet.propertyId()))pets.add(new PetPlan(pet,definition,properties.get(pet.propertyId())));
            }
            pets.sort(Comparator.comparingInt((PetPlan plan)->plan.property==null?0:1).thenComparing(plan->plan.pet.id()));
            for(World world:List.copyOf(Universe.get().getWorlds().values()))if(world.isAlive())world.execute(()->{if(!closed&&world.isAlive())apply(world,selections,pets);});
        }catch(RuntimeException failure) {
            plugin.getLogger().atWarning().log("Collection reconciliation failed: %s",safe(failure.getMessage()));
            // Fail closed: stale cached ownership never leaves appearance or pets active indefinitely.
            for(World world:List.copyOf(Universe.get().getWorlds().values()))if(world.isAlive())world.execute(()->{if(!closed)apply(world,Map.of(),List.of());});
        }
    }

    private record RenderKey(Set<UUID> actors) {}
    private record RenderSnapshot(CollectionService.RenderState data,Map<UUID,Property> properties) {}
    private static String title(CollectionService.Definition definition) {
        if(definition==null)return "";
        if(definition.kind()!=CollectionService.Kind.PREFIX_TITLE&&definition.kind()!=CollectionService.Kind.SUFFIX_TITLE)return "";
        return definition.assetId().replaceAll("[\\p{Cntrl}\\r\\n]","").strip();
    }

    private void apply(World world,Map<UUID,Selection> selections,List<PetPlan> plans) {
        Store<EntityStore> store=world.getEntityStore().getStore();
        Map<UUID,PlayerRef> players=new HashMap<>();
        var viewers = new ArrayList<Vector3d>();
        var nearbyPlots = new HashMap<UUID,Boolean>();
        for(PlayerRef player:List.copyOf(world.getPlayerRefs())) {
            var ref=player.getReference();if(ref==null||!ref.isValid()||ref.getStore()!=store)continue;
            var transform = store.getComponent(ref,TransformComponent.getComponentType());
            if (transform != null) viewers.add(transform.getPosition());
            players.put(player.getUuid(),player);applyAppearance(player,ref,store,selections.get(player.getUuid()));
        }
        Map<UUID,VisiblePet> visible=worldPets.computeIfAbsent(world.getName(),ignored->new HashMap<>());
        Set<UUID> desired=new HashSet<>();Map<UUID,Integer> residents=new HashMap<>();Set<UUID> followers=new HashSet<>();
        for(PetPlan plan:plans) {
            if(desired.size()>=WORLD_PET_BUDGET)break;
            Vector3d target;PetMotion.Bounds bounds=null;
            if(plan.property==null) {
                PlayerRef player=players.get(plan.pet.owner().id());if(player==null||!followers.add(player.getUuid()))continue;
                var ref=player.getReference();if(store.getComponent(ref,DeathComponent.getComponentType())!=null)continue;
                var transform=store.getComponent(ref,TransformComponent.getComponentType());if(transform==null)continue;
                var last=visible.get(plan.pet.id());var lastTransform=last!=null&&last.ref.isValid()?store.getComponent(last.ref,TransformComponent.getComponentType()):null;
                var position=transform.getPosition();var point=lastTransform==null?PetMotion.behind(position.x,position.z,transform.getRotation().yaw()):PetMotion.follow(lastTransform.getPosition().x,lastTransform.getPosition().z,position.x,position.z,transform.getRotation().yaw());
                target=walker(plan)?ground(world,point.x(),point.z(),position.y):new Vector3d(point.x(),position.y+.85,point.z());
            }else {
                var location=plan.property.location;if(!location.worldId().equals(world.getName()))continue;
                if(residents.merge(plan.property.id,1,Integer::sum)>12)continue;
                var locationBounds=new PetMotion.Bounds(location.minX(),location.minZ(),(double)location.minX()+location.width(),(double)location.minZ()+location.depth());
                bounds=locationBounds;
                double x=(bounds.minX()+bounds.maxX())*.5,z=(bounds.minZ()+bounds.maxZ())*.5;
                if (!nearbyPlots.computeIfAbsent(plan.property.id, ignored -> viewers.stream().anyMatch(viewer -> locationBounds.nearViewer(viewer.x,viewer.z)))) continue;
                var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(plan.property.id);
                if(plot==null||plot.getFootprint()==null)continue;
                if (walker(plan)) {
                    // Resident walkers stroll to a spot, stay a while, then pick another, instead of drifting without pause.
                    var current=visible.get(plan.pet.id());long now=System.nanoTime();
                    if(current!=null&&Objects.equals(current.plan.pet.propertyId(),plan.pet.propertyId())&&current.target!=null&&now<current.nextWander)target=current.target;
                    else {
                        var random=ThreadLocalRandom.current();
                        target=surface(world,bounds.x(x+(random.nextDouble()*2-1)*location.width()*.32),bounds.z(z+(random.nextDouble()*2-1)*location.depth()*.32),plot.getFootprint().resolveVisualCenterY(),1);
                        if(target!=null&&!plot.containsColumn((int)Math.floor(target.x),(int)Math.floor(target.z)))target=null;
                        if(current!=null)current.nextWander=now+(long)((6+random.nextDouble()*10)*1e9);
                    }
                } else {
                    double seed=(plan.pet.id().getLeastSignificantBits()&0xffff)*.001;
                    x=bounds.x(x+Math.sin(seed+System.nanoTime()/1e10)*(location.width()*.32));
                    z=bounds.z(z+Math.cos(seed+System.nanoTime()/1.3e10)*(location.depth()*.32));
                    target=surface(world,x,z,plot.getFootprint().resolveVisualCenterY(),1.4);
                    if(target!=null&&!plot.containsColumn((int)Math.floor(target.x),(int)Math.floor(target.z)))target=null;
                }
            }
            VisiblePet existing=visible.get(plan.pet.id());
            if(target==null||!clear(world,target)) {
                if(existing==null||!existing.ref.isValid()||!existing.plan.definition.assetId().equals(plan.definition.assetId())
                    ||!Objects.equals(existing.plan.pet.propertyId(),plan.pet.propertyId()))continue;
                var current=store.getComponent(existing.ref,TransformComponent.getComponentType());
                if(current==null||bounds!=null&&!bounds.contains(current.getPosition().x,current.getPosition().z))continue;
                target=new Vector3d(current.getPosition());
            }
            if(existing!=null&&(!existing.ref.isValid()||!existing.plan.definition.assetId().equals(plan.definition.assetId())
                ||!Objects.equals(existing.plan.pet.propertyId(),plan.pet.propertyId()))) {remove(store,existing);visible.remove(plan.pet.id());existing=null;}
            if(existing==null) {
                var asset=ModelAsset.getAssetMap().getAsset(plan.definition.assetId());if(asset==null)continue;
                Model model=Model.createScaledModel(asset,Math.min(.65f,asset.getMaxScale()));var box=model.getBoundingBox();
                if(box==null||box.min.x<-.35||box.max.x>.35||box.min.z<-.35||box.max.z>.35||box.min.y<0||box.max.y>.8) {
                    if(plan.pet.owner().kind()==Owner.Kind.PLAYER)statuses.put(plan.pet.owner().id(),"Pet model exceeds the supported cosmetic size.");
                    continue;
                }
                var holder=EntityStore.REGISTRY.newHolder();
                holder.addComponent(NetworkId.getComponentType(),new NetworkId(store.getExternalData().takeNextNetworkId()));
                holder.addComponent(EntityStore.REGISTRY.getNonSerializedComponentType(),NonSerialized.get());
                holder.addComponent(CosmeticPet.getComponentType(),new CosmeticPet(plan.pet.id(),plan.pet.owner(),plan.pet.sourceGrant()));
                holder.addComponent(TransformComponent.getComponentType(),new TransformComponent(target,new Rotation3f()));
                holder.addComponent(HeadRotation.getComponentType(),new HeadRotation(new Rotation3f()));
                holder.addComponent(ModelComponent.getComponentType(),new ModelComponent(model));
                // Pets with a Pet clip can be petted with the use key (the client aims at the model's own hitbox).
                if(asset.getAnimationSetMap()!=null&&asset.getAnimationSetMap().containsKey(PET_CLIP)) {
                    holder.ensureComponent(Interactable.getComponentType());
                    var use=new com.hypixel.hytale.server.core.modules.interaction.Interactions(Map.of(com.hypixel.hytale.protocol.InteractionType.Use,EterniaPetPat.ROOT));
                    use.setInteractionHint("eternia_customization.pet.hint");
                    holder.addComponent(com.hypixel.hytale.server.core.modules.interaction.Interactions.getComponentType(),use);
                }
                var animations=new ActiveAnimationComponent();animations.setPlayingAnimation(AnimationSlot.Movement,"Idle");
                holder.addComponent(ActiveAnimationComponent.getComponentType(),animations);
                var ref=store.addEntity(holder,AddReason.SPAWN);if(ref==null)continue;
                // ModelSpawned installs a server collider. Purely cosmetic followers must not absorb projectiles or block movement.
                if(store.getComponent(ref,BoundingBox.getComponentType())!=null)store.removeComponent(ref,BoundingBox.getComponentType());
                existing=new VisiblePet(ref,plan,target,bounds);visible.put(plan.pet.id(),existing);
                if(walker(plan)){existing.behavior="Eternia_Pet_Red_Cactee".equals(plan.definition.assetId())?new PetBehavior(4):new PetBehavior();existing.nextWander=System.nanoTime()+6_000_000_000L;}
            }else {existing.plan=plan;existing.target=target;existing.bounds=bounds;}
            desired.add(plan.pet.id());
        }
        var iterator=visible.entrySet().iterator();while(iterator.hasNext()){var entry=iterator.next();if(!desired.contains(entry.getKey())){remove(store,entry.getValue());iterator.remove();}}
        removeStrays(store,visible);
    }

    /**
     * A pet that walks or jumps into a sleeping chunk section is parked there by the engine, even though it is never saved,
     * and returns when that section wakes. By then its ref is dead and a replacement exists, so anything untracked is a stray.
     */
    private void removeStrays(Store<EntityStore> store,Map<UUID,VisiblePet> visible) {
        store.forEachChunk(CosmeticPet.getComponentType(),(chunk,commands)->{
            for(int i=0;i<chunk.size();i++) {
                var ref=chunk.getReferenceTo(i);var tracked=visible.get(chunk.getComponent(i,CosmeticPet.getComponentType()).getPetId());
                if(tracked==null||!tracked.ref.equals(ref))commands.removeEntity(ref,RemoveReason.REMOVE);
            }
        });
    }

    private void applyAppearance(PlayerRef player,Ref<EntityStore> ref,Store<EntityStore> store,Selection selection) {
        UUID actor=player.getUuid();var component=store.getComponent(ref,PlayerSkinComponent.getComponentType());
        if(selection==null)looks.remove(actor);else looks.put(actor,new TitleLook(selection.prefix,selection.suffix,selection.colour,selection.chatMark,selection.prefixId,selection.suffixId,selection.rank));
        String name = selection == null ? player.getUsername()
            : (selection.prefix + " " + player.getUsername() + " " + selection.suffix).strip().replaceAll(" {2,}", " ");
        String previousName = displayNames.put(actor, name);
        boolean renamed = !name.equals(previousName);
        if (renamed && (previousName != null || !name.equals(player.getUsername())) && ServerPlayerListModule.get() != null)
            ServerPlayerListModule.get().broadcastListEntry(player);
        if(component==null){
            // Login gave no skin, so there is nothing to dress or restore. Logged once per world stay for "missing clothes" reports.
            if(skinless.add(actor))plugin.getLogger().atWarning().log("Player %s has no skin component; Collection appearance skipped",actor);
            return;
        }
        Appearance state=appearances.computeIfAbsent(actor,ignored->new Appearance(new PlayerSkin(component.getPlayerSkin()),store.getComponent(ref,DisplayNameComponent.getComponentType())));
        if(state.lastApplied!=null&&!state.lastApplied.equals(component.getPlayerSkin()))state.original=new PlayerSkin(component.getPlayerSkin());
        PlayerSkin desired=new PlayerSkin(state.original);
        List<String> meshes=List.of();
        if(selection!=null) {
            try {desired=SkinComposer.compose(state.original,selection.outfit,selection.wearables);CosmeticsModule.get().validateSkin(desired);meshes=CustomWearables.selected(selection.wearables.values().stream().map(d->d.assetId()).toList());statuses.put(actor,"Collection appearance and titles applied.");logged.remove(actor);}
            catch(Exception failure){
                String status="Appearance could not be applied: "+safe(failure.getMessage());
                // Only the status map saw these before, which left alpha reports with nothing in the server log.
                statuses.put(actor,status);if(!status.equals(logged.put(actor,status)))plugin.getLogger().atWarning().log("Collection appearance for %s fell back to their own skin: %s",actor,safe(failure.getMessage()));
                desired=new PlayerSkin(state.original);
            }
        }
        // The wardrobe model itself omits covered layers. Do not also send a stripped default
        // skin: a competing skin update can redraw the ordinary avatar without the replacements.
        PlayerSkin nativeSkin=meshes.isEmpty()?desired:state.original;
        if(!component.getPlayerSkin().equals(nativeSkin))store.putComponent(ref,PlayerSkinComponent.getComponentType(),new PlayerSkinComponent(nativeSkin));
        CustomWearables.apply(ref,store,meshes,actor,desired);
        if(renamed || state.lastApplied == null)store.putComponent(ref,DisplayNameComponent.getComponentType(),new DisplayNameComponent(Message.raw(name)));
        state.lastApplied=new PlayerSkin(nativeSkin);
    }

    /** Called during the owning world tick. Cosmetic transforms never grant collision, combat or pickup behavior. */
    void tick(float dt,Store<EntityStore> store) {
        if(closed||dt<=0||!Float.isFinite(dt))return;
        World world=store.getExternalData().getWorld();var visible=worldPets.get(world.getName());if(visible==null)return;
        for(VisiblePet pet:visible.values()) {
            if(!pet.ref.isValid())continue;
            var transform=store.getComponent(pet.ref,TransformComponent.getComponentType());if(transform==null)continue;
            if(pet.behavior!=null){walk(world,store,pet,transform,dt);continue;}
            // A floater's Pet clip is stopped by hand when it ends, so its held last key never sits over Idle.
            if(pet.petEnd!=0&&System.nanoTime()>pet.petEnd){pet.petEnd=0;AnimationUtils.stopAnimation(pet.ref,AnimationSlot.Action,store);}
            Vector3d target=new Vector3d(pet.target),lookAt=null;
            if(pet.plan.property==null) {
                PlayerRef owner=null;for(var player:world.getPlayerRefs())if(player.getUuid().equals(pet.plan.pet.owner().id())){owner=player;break;}
                if(owner==null||owner.getReference()==null||!owner.getReference().isValid())continue;
                if(store.getComponent(owner.getReference(),DeathComponent.getComponentType())!=null)continue;
                var position=store.getComponent(owner.getReference(),TransformComponent.getComponentType());if(position==null)continue;
                lookAt=new Vector3d(position.getPosition()).add(0,1.4,0);
                var p=position.getPosition();var point=PetMotion.follow(transform.getPosition().x,transform.getPosition().z,p.x,p.z,position.getRotation().yaw());
                target.set(point.x(),p.y+.85,point.z());
            }
            if(lookAt!=null) {
                var direction=lookAt.sub(transform.getPosition());
                float[] swing=swing(transform.getRotation().yaw(),pet.yawSpeed,(float)Math.atan2(-direction.x,-direction.z),dt);
                float yaw=swing[0];pet.yawSpeed=swing[1];
                float pitch=(float)Math.atan2(direction.y,Math.hypot(direction.x,direction.z));
                transform.setRotation(new Rotation3f(0,yaw,0));
                var head=store.getComponent(pet.ref,HeadRotation.getComponentType());
                if(head!=null)head.setRotation(new Rotation3f(pitch,yaw,0));
            }
            var current=transform.getPosition();boolean recover=PetMotion.catchUp(pet.plan.property==null,current.distanceSquared(target));
            double fraction=PetMotion.floatStep(current.distance(target),dt);
            Vector3d next=recover?target:new Vector3d(current).lerp(target,fraction);
            if(pet.bounds!=null){next.x=pet.bounds.x(next.x);next.z=pet.bounds.z(next.z);}
            if(clear(world,next)&& (recover||clear(world,new Vector3d(current).add(next).mul(.5))))transform.setPosition(next);
        }
    }

    /** Walking pets: steady pace over the ground, stepping up single blocks, facing where they go and playing their mood. */
    private void walk(World world,Store<EntityStore> store,VisiblePet pet,TransformComponent transform,float dt) {
        Vector3d current=new Vector3d(transform.getPosition()),target=new Vector3d(pet.target),owner=null;
        if(pet.plan.property==null) {
            PlayerRef player=null;for(var candidate:world.getPlayerRefs())if(candidate.getUuid().equals(pet.plan.pet.owner().id())){player=candidate;break;}
            if(player==null||player.getReference()==null||!player.getReference().isValid())return;
            if(store.getComponent(player.getReference(),DeathComponent.getComponentType())!=null)return;
            var position=store.getComponent(player.getReference(),TransformComponent.getComponentType());if(position==null)return;
            owner=new Vector3d(position.getPosition());
            var point=PetMotion.follow(current.x,current.z,owner.x,owner.z,position.getRotation().yaw());
            target=ground(world,point.x(),point.z(),owner.y);
            if (target == null) target = current;
        }
        boolean ownerMoves=owner!=null&&pet.lastOwner!=null&&owner.distanceSquared(pet.lastOwner)>1e-4;
        if(owner!=null)pet.lastOwner=owner;
        boolean recover=PetMotion.catchUp(pet.plan.property==null,current.distanceSquared(target));
        if(owner!=null&&Math.hypot(owner.x-current.x,owner.z-current.z)>4&&(pet.hold||pet.behavior.asleep())) {
            pet.behavior.interrupt();pet.hold=false;AnimationUtils.stopAnimation(pet.ref,AnimationSlot.Action,store);
        }
        Vector3d next=current;
        if(recover){if(clear(world,target))next=target;}
        else if(!pet.hold) {
            var point=PetMotion.walk(current.x,current.z,target.x,target.z,dt);
            double x=pet.bounds==null?point.x():pet.bounds.x(point.x()),z=pet.bounds==null?point.z():pet.bounds.z(point.z());
            // Hop straight up a single block; settle down slopes and ledges a little at a time.
            var floor = ground(world,x,z,current.y);
            if (floor != null) {
                double rise = floor.y-current.y;
                var step = new Vector3d(x,current.y+(rise>0?rise:Math.max(rise,-8*Math.min(dt,.1))),z);
                if (rise<=1.01 && clear(world,step)) next=step;
            }
        }
        double moved=Math.hypot(next.x-current.x,next.z-current.z);
        if(next!=current)transform.setPosition(next);
        if(!recover&&moved>1e-3)walkEffect(store,pet,next);
        boolean hadAction=pet.behavior.actionPlaying();
        var step=pet.behavior.update(dt,recover?0:moved/dt,recover,ownerMoves,ThreadLocalRandom.current().nextDouble());
        if(hadAction && !pet.behavior.actionPlaying())AnimationUtils.stopAnimation(pet.ref,AnimationSlot.Action,store);
        pet.hold=step.hold();
        float yaw=transform.getRotation().yaw();
        if(moved>1e-3){yaw=turn(yaw,(float)Math.atan2(-(next.x-current.x),-(next.z-current.z)),WALK_TURN,dt);pet.yawSpeed=0;}
        else if(owner!=null&&!pet.behavior.asleep()){float[] swing=swing(yaw,pet.yawSpeed,(float)Math.atan2(-(owner.x-next.x),-(owner.z-next.z)),dt);yaw=swing[0];pet.yawSpeed=swing[1];}
        transform.setRotation(new Rotation3f(0,yaw,0));
        var head=store.getComponent(pet.ref,HeadRotation.getComponentType());if(head!=null)head.setRotation(new Rotation3f(0,yaw,0));
        if(!step.movement().equals(pet.movement)) {
            pet.movement=step.movement();
            AnimationUtils.playAnimation(pet.ref,AnimationSlot.Movement,pet.movement,store);
            var animations=store.getComponent(pet.ref,ActiveAnimationComponent.getComponentType());if(animations!=null)animations.setPlayingAnimation(AnimationSlot.Movement,pet.movement);
        }
        if(step.emote()!=null)AnimationUtils.playAnimation(pet.ref,AnimationSlot.Action,step.emote().clip,store);
    }
    /** How fast a walking pet turns to face where it walks, in radians per second. */
    private static final float WALK_TURN=(float)Math.toRadians(300);
    /** Floating pets turn on a spring: they speed up into the turn, ease out and overshoot a touch, like something
     * drifting in the air rather than a turret (Gibson, 2026-11-24). */
    private static final float SWING_PULL=10f,SWING_DAMP=4.4f,SWING_MAX=(float)Math.toRadians(220);
    /** One step of the spring turn: returns the new yaw and turning speed. */
    static float[] swing(float yaw,float speed,float target,float dt) {
        float step=Math.min(dt,.1f);
        double diff=Math.IEEEremainder(target-yaw,2*Math.PI);
        float next=(float)Math.max(-SWING_MAX,Math.min(SWING_MAX,speed+(SWING_PULL*diff-SWING_DAMP*speed)*step));
        return new float[]{(float)Math.IEEEremainder(yaw+next*step,2*Math.PI),next};
    }
    /** Turns from one yaw towards another the short way round, by at most speed times dt. */
    static float turn(float from,float to,float speed,float dt) {
        double diff=Math.IEEEremainder(to-from,2*Math.PI);
        double step=speed*Math.min(dt,.25);
        return (float)(Math.abs(diff)<=step?to:from+Math.signum(diff)*step);
    }
    static final String PET_CLIP="Pet";
    private static final long PET_NANOS=1_600_000_000L;
    /** Someone pressed the use key on a pet: it plays its Pet clip and a few hearts float up. Presses during the clip are ignored. */
    void pat(World world,Ref<EntityStore> ref,Ref<EntityStore> by) {
        if(closed||ref==null||!ref.isValid())return;
        var visible=worldPets.get(world.getName());if(visible==null)return;
        VisiblePet pet=null;for(var candidate:visible.values())if(candidate.ref.equals(ref)){pet=candidate;break;}
        if(pet==null)return;
        long now=System.nanoTime();if(pet.petEnd!=0&&now<pet.petEnd)return;
        var store=world.getEntityStore().getStore();
        var transform=store.getComponent(ref,TransformComponent.getComponentType());if(transform==null)return;
        pet.petEnd=now+PET_NANOS;
        if(pet.behavior!=null)pet.behavior.petted();
        else AnimationUtils.playAnimation(ref,AnimationSlot.Action,PET_CLIP,store);
        ParticleUtil.spawnParticleEffect("Eternia_Pet_Hearts",new Vector3d(transform.getPosition()).add(0,.55,0),store);
    }
    /** Effects a walking pet leaves at its feet every few steps, by model asset: popcorn for the Corn King. */
    private static final Map<String,String> WALK_EFFECTS=Map.of("Eternia_Pet_Corn_Buddy_Crowned","Eternia_Pet_Popcorn");
    private static final long WALK_EFFECT_GAP=280_000_000L;
    private static void walkEffect(Store<EntityStore> store,VisiblePet pet,Vector3d at) {
        String effect=WALK_EFFECTS.get(pet.plan.definition.assetId());long now=System.nanoTime();
        if(effect==null||now<pet.nextEffect)return;
        pet.nextEffect=now+WALK_EFFECT_GAP;
        ParticleUtil.spawnParticleEffect(effect,new Vector3d(at),store);
    }
    private static boolean walker(PetPlan plan) {
        var asset=ModelAsset.getAssetMap().getAsset(plan.definition.assetId());
        return asset!=null&&asset.getAnimationSetMap()!=null&&asset.getAnimationSetMap().containsKey(PetBehavior.WALK);
    }
    /** Standing spot at x,z: the top of the first solid block from a little above y downwards, else y itself. */
    private static Vector3d ground(World world,double x,double z,double y) {
        int bx=(int)Math.floor(x), bz=(int)Math.floor(z);
        if (!ChunkSectionBlockUtil.isChunkInMemory(world,bx,bz)) return null;
        int feet = PetMotion.groundHeight(y, by -> {
            var block = ChunkSectionBlockUtil.blockType(world,bx,by,bz);
            return block!=null && block!=BlockType.EMPTY && block.getMaterial()!=BlockMaterial.Empty;
        });
        return feet < 0 ? null : new Vector3d(x,feet,z);
    }
    private Vector3d surface(World world,double x,double z,int baseline,double lift) {
        if(!ChunkSectionBlockUtil.isChunkInMemory(world,(int)Math.floor(x),(int)Math.floor(z)))return null;
        for(int d=0;d<=8;d++)for(int sign:new int[]{-1,1}) {
            int y=baseline+d*sign;if(y<0||y>316)continue;
            var block=ChunkSectionBlockUtil.blockType(world,(int)Math.floor(x),y,(int)Math.floor(z));
            if(block!=null&&block!=BlockType.EMPTY&&block.getMaterial()!=BlockMaterial.Empty) {
                var position=new Vector3d(x,y+lift,z);if(clear(world,position))return position;
            }
        }
        return null;
    }
    private static boolean clear(World world,Vector3d position) {
        if(!Double.isFinite(position.x+position.y+position.z)||position.y<1||position.y>317)return false;
        for(double dx:new double[]{-.35,.35})for(double dz:new double[]{-.35,.35})for(double dy:new double[]{0,.8}) {
            int x=(int)Math.floor(position.x+dx),z=(int)Math.floor(position.z+dz),y=(int)Math.floor(position.y+dy);
            if(!ChunkSectionBlockUtil.isChunkInMemory(world,x,z)||ChunkSectionBlockUtil.sectionRefAt(world,x,y,z)==null)return false;
            var block=ChunkSectionBlockUtil.blockType(world,x,y,z);if(block!=null&&block!=BlockType.EMPTY&&block.getMaterial()!=BlockMaterial.Empty)return false;
        }
        return true;
    }
    private static void remove(Store<EntityStore> store,VisiblePet pet){if(pet.ref.isValid()&&pet.ref.getStore()==store)store.removeEntity(pet.ref,RemoveReason.REMOVE);}

    void departed(RemovedPlayerFromWorldEvent event) {
        var player=event.getHolder().getComponent(PlayerRef.getComponentType());if(player==null)return;
        CustomWearables.departed(event.getHolder());
        UUID actor=player.getUuid();Appearance state=appearances.remove(actor);displayNames.remove(actor);looks.remove(actor);statuses.remove(actor);skinless.remove(actor);logged.remove(actor);
        if(state!=null){
            var skinType = PlayerSkinComponent.getComponentType();
            var restored = state.restoreSkin(event.getHolder().getComponent(skinType));
            if (restored != null) event.getHolder().putComponent(skinType, restored);
            event.getHolder().putComponent(DisplayNameComponent.getComponentType(),state.originalName==null?new DisplayNameComponent(Message.raw(player.getUsername())):state.originalName);}
        World world=event.getWorld();world.execute(()->{var pets=worldPets.get(world.getName());if(pets==null)return;var iterator=pets.values().iterator();while(iterator.hasNext()){var pet=iterator.next();if(pet.plan.property==null&&pet.plan.pet.owner().equals(Owner.player(actor))){remove(world.getEntityStore().getStore(),pet);iterator.remove();}}});
    }
    void removedWorld(World world){worldPets.remove(world.getName());}
    @Override public void close() {
        closed=true;PacketAdapters.deregisterOutbound(rosterFilter);executor.shutdownNow();
        if(Universe.get()!=null)for(World world:List.copyOf(Universe.get().getWorlds().values()))if(world.isAlive())world.execute(()->{
            var store=world.getEntityStore().getStore();var pets=worldPets.remove(world.getName());if(pets!=null)pets.values().forEach(pet->remove(store,pet));
            for(PlayerRef player:world.getPlayerRefs()){var ref=player.getReference();Appearance state=appearances.remove(player.getUuid());if(ref==null||!ref.isValid()||state==null)continue;
                CustomWearables.apply(ref,store,List.of(),player.getUuid(),null);
                var skinType = PlayerSkinComponent.getComponentType();
                var restored = state.restoreSkin(store.getComponent(ref, skinType));
                if (restored != null) store.putComponent(ref, skinType, restored);
                store.putComponent(ref,DisplayNameComponent.getComponentType(),state.originalName==null?new DisplayNameComponent(Message.raw(player.getUsername())):state.originalName);}
        });
        displayNames.clear();looks.clear();statuses.clear();skinless.clear();logged.clear();
    }
    private static String safe(String text){return text==null?"Invalid content":text.length()>180?text.substring(0,180):text;}
    private record Selection(String prefix,String suffix,String colour,String chatMark,String prefixId,String suffixId,String rank,Map<String,String> outfit,Map<String,CollectionService.Definition> wearables){}
    private record Property(UUID id,HousingService.ClaimLocation location){}
    private record PetPlan(CollectionService.Pet pet,CollectionService.Definition definition,Property property){}
    static final class Appearance {
        PlayerSkin original, lastApplied;
        final DisplayNameComponent originalName;

        Appearance(PlayerSkin original, DisplayNameComponent name) {
            this.original = original;
            this.originalName = name;
        }

        PlayerSkinComponent restoreSkin(PlayerSkinComponent current) {
            // Only undo a Wardrobe change that is still on the player at departure.
            if (current == null || lastApplied == null || original.equals(lastApplied)
                    || !lastApplied.equals(current.getPlayerSkin())) return null;
            return new PlayerSkinComponent(new PlayerSkin(original));
        }
    }
    private static final class VisiblePet {final Ref<EntityStore> ref;PetPlan plan;Vector3d target;PetMotion.Bounds bounds;PetBehavior behavior;boolean hold;long nextWander;Vector3d lastOwner;String movement=PetBehavior.IDLE;long nextEffect,petEnd;float yawSpeed;VisiblePet(Ref<EntityStore> ref,PetPlan plan,Vector3d target,PetMotion.Bounds bounds){this.ref=ref;this.plan=plan;this.target=target;this.bounds=bounds;}}
}

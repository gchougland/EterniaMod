package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.GameMode;
import com.hypixel.hytale.protocol.MovementControllerType;
import com.hypixel.hytale.protocol.MovementStates;
import com.hypixel.hytale.builtin.instances.config.InstanceWorldConfig;
import com.hypixel.hytale.builtin.mounts.MountedComponent;
import com.hypixel.hytale.server.core.entity.movement.MovementStatesComponent;
import com.hypixel.hytale.server.core.modules.entity.component.HeadRotation;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.event.events.ecs.*;
import com.hypixel.hytale.server.core.modules.entity.damage.*;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.ChunkSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import org.joml.Vector3i;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;

/** Verified native activity in adventure worlds, with explicit world and target overrides. */
public final class ActivityBootstrap implements AutoCloseable {
    private static final Logger LOG=Logger.getLogger(ActivityBootstrap.class.getName());
    private static volatile ActivityBootstrap active;
    public record Settings(Set<String> worlds,Map<String,Long> kills,Map<String,Long> mining,Map<String,Long> harvesting){
        public Settings{worlds=Set.copyOf(worlds);kills=Map.copyOf(kills);mining=Map.copyOf(mining);harvesting=Map.copyOf(harvesting);
            for(var map:List.of(kills,mining,harvesting))map.forEach((id,xp)->{if(id.isBlank()||id.length()>200||xp<0||xp>100000)throw new IllegalArgumentException("Invalid activity XP mapping");});}
    }
    private final EterniaServices services;
    private final EterniaModPlugin plugin;
    private final Settings settings;
    private final QuestToasts questToasts;
    private final ComponentType<ChunkStore, AdventurePlacementSection> placements;
    private final PinnedQuestHud.Tracker pinnedQuests = new PinnedQuestHud.Tracker();
    private final ConcurrentMap<UUID,Settings> localTrials=new ConcurrentHashMap<>();
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"eternia-activity-outbox");t.setDaemon(true);return t;});
    private final ActivityInbox<ActivitySourceService.Death> deaths = new ActivityInbox<>(4096,
        (services, death) -> services.activitySources().verifiedDeath(death));
    private final ActivityInbox<ActivitySourceService.MinedBlock> mining = new ActivityInbox<>(4096,
        (services, mined) -> services.activitySources().verifiedNaturalBreak(mined));
    private final ActivityInbox<ActivitySourceService.Harvest> harvests = new ActivityInbox<>(4096,
        (services, harvest) -> services.activitySources().verifiedHarvestCycle(harvest));
    private final ActivityInbox<ActivitySourceService.Counted> counted = countedInbox(4096);
    static ActivityInbox<ActivitySourceService.Counted> countedInbox(int capacity) {
        return new ActivityInbox<>(capacity, (services, event) -> services.activitySources().verifiedCount(event));
    }
    private final SessionEffort effort = new SessionEffort();
    private final Map<SeasonService.ActivityKind,Set<String>> coinTargets;
    private final CreatureKinds creatures = CreatureKinds.load(ActivityBootstrap.class.getClassLoader());
    private volatile boolean closed;
    /** {@code coinTargets} are the targets that pay coins; they take part even when they are no normal activity. */
    public ActivityBootstrap(EterniaModPlugin plugin,EterniaServices services,Settings settings,Map<SeasonService.ActivityKind,Set<String>> coinTargets){
        this.coinTargets=Map.copyOf(coinTargets);this.plugin=plugin;this.services=Objects.requireNonNull(services);this.settings=Objects.requireNonNull(settings);active=this;
        questToasts=new QuestToasts(services);
        placements = plugin.getChunkStoreRegistry().registerComponent(AdventurePlacementSection.class,
            "EterniaAdventurePlacements", AdventurePlacementSection.CODEC);
        var registry=plugin.getEntityStoreRegistry();registry.registerSystem(new Placement());registry.registerSystem(new Mining());registry.registerSystem(new Kills());
        registry.registerSystem(new UsedBlock());registry.registerSystem(new HitBlock());registry.registerSystem(new Crafted());
        new AnimalCare(this).register(registry);
        plugin.getCodecRegistry(Interaction.CODEC).register("EterniaUseCoop",EterniaUseCoop.class,EterniaUseCoop.CODEC);
        plugin.getCodecRegistry(Interaction.CODEC).register("EterniaHarvestCrop",EterniaHarvestCrop.class,EterniaHarvestCrop.CODEC);
        plugin.getCodecRegistry(com.hypixel.hytale.server.core.asset.type.blocktype.config.farming.FarmingStageData.CODEC).register("EterniaAwaitHarvest",EterniaAwaitHarvestStage.class,EterniaAwaitHarvestStage.CODEC);
        worker.scheduleWithFixedDelay(()->{
            if(closed)return;
            int overflow=deaths.takeOverflow();
            if(overflow>0) LOG.warning("Activity queue full: " + overflow + " kills could not be credited");
            int missedMining = mining.takeOverflow();
            if (missedMining > 0) LOG.warning("Activity queue full: " + missedMining + " mining credits could not be saved");
            try { flush(mining, 4); }
            catch (RuntimeException e) { LOG.warning("Mining credits await storage: " + e.getClass().getSimpleName()); }
            try { flush(deaths, 4); }
            catch (RuntimeException e) { LOG.warning("Kill credits await storage: "+e.getClass().getSimpleName()); }
            int missedHarvests = harvests.takeOverflow();
            if (missedHarvests > 0) LOG.warning("Activity queue full: " + missedHarvests + " harvest credits could not be saved");
            try { flush(harvests, 4); }
            catch (RuntimeException e) { LOG.warning("Harvest credits await storage: " + e.getClass().getSimpleName()); }
            int missedCounted = counted.takeOverflow();
            if (missedCounted > 0) LOG.warning("Activity queue full: " + missedCounted + " season activities had to wait or were lost");
            try { flush(counted, 4); }
            catch (RuntimeException e) { LOG.warning("Season activities await storage: " + e.getClass().getSimpleName()); }
            try {
                for (int batch = 0; batch < 4; batch++)
                    if (services.activitySources().pollPending(25) < 25) break;
            } catch (RuntimeException e) { LOG.warning("Activity outbox remains pending: " + e.getClass().getSimpleName()); }
            try{questToasts.deliver();}catch(RuntimeException e){LOG.warning("Quest notification remains pending: "+e.getClass().getSimpleName());}
            try { pinnedQuests.refresh(services.seasons()); }
            catch (RuntimeException e) { LOG.warning("Pinned quests could not refresh: " + e.getClass().getSimpleName()); }
        },1,1,TimeUnit.SECONDS);
    }
    /** The running adapter, or null before setup and after shutdown. */
    public static ActivityBootstrap active(){return active;}

    // ---- Season activities. All of these run on a world thread and only add to memory. ----

    private boolean count(UUID actor, SeasonService.ActivityKind kind, String target, long quantity, String source) {
        if (closed) return false;
        try { return counted.offer(new ActivitySourceService.Counted(actor, kind, target, quantity, source, java.time.Instant.now())); }
        catch (DomainException invalid) { LOG.warning("Ignored a " + kind + " activity: " + invalid.getMessage()); return false; }
    }
    /** One victory for each credited player: this boss, in this world, falls once. */
    public void bossDefeated(UUID player, World world, UUID boss, String role) {
        count(player, SeasonService.ActivityKind.BOSS, role, 1, death(world.getWorldConfig().getUuid(), boss, player));
    }
    static String death(UUID world, UUID entity, UUID player) { return world + ":" + entity + ":" + player; }
    /** A creature is discovered once per player, ever, so the two names are the event. */
    public void discovered(UUID player, String memory) { count(player, SeasonService.ActivityKind.DISCOVER, memory, 1, player + ":" + memory); }
    private final Set<ActivitySourceService.Block> emptiedTraps = ConcurrentHashMap.newKeySet();
    /** The game swaps a full trap for an empty one only after the tick, so a second use in that moment is the same catch. */
    void emptiedFishTrap(World world, Vector3i position, UUID player) {
        var trap = block(world, position);
        if (!emptiedTraps.add(trap)) return;
        world.execute(() -> emptiedTraps.remove(trap));
        count(player, SeasonService.ActivityKind.FISH_TRAP, ActivityXp.FISH_TRAP, 1, UUID.randomUUID().toString());
    }
    void collected(UUID player, String from) { count(player, SeasonService.ActivityKind.ANIMAL, from, 1, UUID.randomUUID().toString()); }
    void tamed(UUID player, World world, UUID animal, String role) { count(player, SeasonService.ActivityKind.TAME, role, 1, world.getWorldConfig().getUuid() + ":" + animal); }

    void acted(UUID player) { effort.acted(player, System.nanoTime()); }
    public void paused(UUID player) { effort.pause(player); }
    public void left(UUID player) { pay(effort.leave(player)); }
    /** About once a second for every player outside Creative. {@code blocks} never includes a teleport. */
    public void sampled(UUID player, Ref<EntityStore> ref, Store<EntityStore> store, org.joml.Vector3dc at, long blocks) {
        if (closed) return;
        var head = store.getComponent(ref, HeadRotation.getComponentType());
        var mount = store.getComponent(ref, MountedComponent.getComponentType());
        var ride = mount == null ? null : mount.getMountedToEntity();
        // On a mount the player steers, the mount carries the movement. A cart rolls by itself and a passenger only sits.
        boolean steering = ride != null && ride.isValid() && !mount.isPassenger() && mount.getMovementControllerType() != MovementControllerType.Minecart;
        var states = mount == null || steering ? store.getComponent(steering ? ride : ref, MovementStatesComponent.getComponentType()) : null;
        var look = head == null ? null : head.getRotation();
        pay(effort.sample(player, System.nanoTime(), new SessionEffort.Pose(at.x(), at.y(), at.z(), look == null ? 0 : look.yaw(), look == null ? 0 : look.pitch(),
            states != null && ownMovement(states.getMovementStates()), ride != null), blocks));
    }
    /** What the client reports the player's own legs doing; a push or a current sets none of these. */
    static boolean ownMovement(MovementStates s) {
        return s != null && (s.walking || s.running || s.sprinting || s.jumping || s.swimJumping || s.mantling || s.rolling
            || (s.climbing || s.swimming || s.gliding) && !s.idle && !s.horizontalIdle);
    }
    private void pay(List<SessionEffort.Earned> due) {
        for (var earned : due) {
            String target = earned.kind() == SeasonService.ActivityKind.TRAVEL ? "travel" : "playtime";
            if (!count(earned.player(), earned.kind(), target, earned.quantity(), UUID.randomUUID().toString())) effort.giveBack(earned);
        }
    }
    private void actedAt(ArchetypeChunk<EntityStore> chunk, int index) {
        var player = chunk.getComponent(index, PlayerRef.getComponentType()); if (player != null) acted(player.getUuid());
    }
    private final class UsedBlock extends EntityEventSystem<EntityStore,UseBlockEvent.Post>{
        UsedBlock(){super(UseBlockEvent.Post.class);}public Query<EntityStore> getQuery(){return PlayerRef.getComponentType();}
        public void handle(int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> buffer,UseBlockEvent.Post event){actedAt(chunk,index);}
    }
    private final class HitBlock extends EntityEventSystem<EntityStore,DamageBlockEvent>{
        HitBlock(){super(DamageBlockEvent.class);}public Query<EntityStore> getQuery(){return PlayerRef.getComponentType();}
        public void handle(int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> buffer,DamageBlockEvent event){actedAt(chunk,index);}
    }
    private final class Crafted extends EntityEventSystem<EntityStore,CraftRecipeEvent.Post>{
        Crafted(){super(CraftRecipeEvent.Post.class);}public Query<EntityStore> getQuery(){return PlayerRef.getComponentType();}
        public void handle(int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> buffer,CraftRecipeEvent.Post event){actedAt(chunk,index);}
    }
    /** Local fixture registration is tied to the saved playground world UUID, never an arbitrary name. */
    public static void registerLocalTrials(EterniaModPlugin plugin,World world,UUID actor){
        com.hexvane.eterniamod.localplayground.LocalPlayground.require(plugin,actor);
        var value=active;if(value==null||value.closed||value.plugin!=plugin)throw new IllegalStateException("Activity adapter is unavailable");
        if(!value.managedTrial(world))throw new IllegalStateException("Activity trials require the managed adventure test world");
        value.localTrials.put(world.getWorldConfig().getUuid(),com.hexvane.eterniamod.localplayground.PlaygroundActivities.settings(world));
    }
    private boolean managedTrial(World world){return plugin.getRuntimeConfig().local()&&world.getName().equals(com.hexvane.eterniamod.localplayground.LocalPlayground.TRIALS)&&plugin.getInfrastructure().world(world.getName()).map(p->p.role().equals("adventure")).orElse(false)&&com.hexvane.eterniamod.localplayground.LocalPlayground.managedWorld(plugin,world.getName());}
    private Settings settings(World world){
        // The durable playground marker authorizes re-registration after a restart.
        if(managedTrial(world))return localTrials.computeIfAbsent(world.getWorldConfig().getUuid(),id->com.hexvane.eterniamod.localplayground.PlaygroundActivities.settings(world));
        return settings;
    }
    boolean enabled(World world){return !closed&&(settings(world).worlds.contains(world.getName())||plugin.getInfrastructure().world(world.getName()).map(w->w.role().equals("adventure")).orElse(false));}
    /** A dungeon or other temporary instance. Homes, the Hub and the rest of our own worlds all have a role, so they never count. */
    boolean dungeon(World world){var instance=InstanceWorldConfig.get(world.getWorldConfig());return instance!=null&&instance.getInstanceName()!=null&&plugin.getInfrastructure().world(world.getName()).isEmpty();}
    /** Enemies and elites also count in dungeons. Ore and crops count only in adventure worlds. */
    boolean killsEnabled(World world){return enabled(world)||!closed&&dungeon(world)||!closed&&plugin.getRuntimeConfig().local()&&com.hexvane.eterniamod.localplayground.LocalPlayground.managedWorld(plugin,world.getName());}
    private Long xp(World world,SeasonService.ActivityKind kind,String target){return xp(world,kind,target,ActivityXp.Creature.PEACEFUL);}
    private Long xp(World world,SeasonService.ActivityKind kind,String target,ActivityXp.Creature creature){var rules=settings(world);var configured=switch(kind){case KILL->rules.kills;case MINE->rules.mining;case HARVEST->rules.harvesting;default->Map.<String,Long>of();};return ActivityXp.of(kind,target,creature,configured,rules==settings?coinTargets.getOrDefault(kind,Set.of()):Set.of());}
    void harvested(World world,UUID actor,Vector3i position,String target,String cycle){
        Long xp = xp(world, SeasonService.ActivityKind.HARVEST, target);
        if (enabled(world) && xp != null)
            harvests.offer(new ActivitySourceService.Harvest(actor, block(world, position), target, cycle, xp, java.time.Instant.now()));
    }
    static ActivitySourceService.Block block(World w,Vector3i p){return new ActivitySourceService.Block(w.getWorldConfig().getUuid(),p.x,p.y,p.z);}
    static BlockType blockType(World world,Vector3i p){
        var sectionRef=world.getChunkStore().getChunkSectionReferenceAtBlock(p.x,p.y,p.z);if(sectionRef==null||!sectionRef.isValid())return null;
        var section=world.getChunkStore().getStore().getComponent(sectionRef,BlockSection.getComponentType());if(section==null)return null;
        return BlockType.getAssetMap().getAsset(section.get(ChunkUtil.indexBlock(p.x,p.y,p.z)));
    }
    private static boolean adventure(Store<EntityStore> store,Ref<EntityStore> ref){var player=store.getComponent(ref,Player.getComponentType());return player!=null&&player.getGameMode()==GameMode.Adventure;}
    private final class Placement extends EntityEventSystem<EntityStore,PlaceBlockEvent>{
        Placement(){super(PlaceBlockEvent.class);}public Query<EntityStore> getQuery(){return Query.any();}
        public void handle(int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> buffer,PlaceBlockEvent event){
            actedAt(chunk,index);
            World world=store.getExternalData().getWorld();if(!enabled(world)||event.isCancelled())return;
            var chunks = world.getChunkStore();
            var pos = event.getTargetBlock();
            var ref = chunks.getChunkSectionReferenceAtBlock(pos.x, pos.y, pos.z);
            if (ref == null || !ref.isValid()) { event.setCancelled(true); return; }
            var section = chunks.getStore().getComponent(ref, ChunkSection.getComponentType());
            if (section == null) { event.setCancelled(true); return; }
            var marks = chunks.getStore().ensureAndGetComponent(ref, placements);
            if (!marks.contains(pos)) {
                marks.mark(pos);
                section.markNeedsSaving();
            }
        }
    }
    private final class Mining extends EntityEventSystem<EntityStore,BreakBlockEvent>{
        Mining(){super(BreakBlockEvent.class);}public Query<EntityStore> getQuery(){return PlayerRef.getComponentType();}
        public void handle(int index,ArchetypeChunk<EntityStore> chunk,Store<EntityStore> store,CommandBuffer<EntityStore> buffer,BreakBlockEvent event){
            actedAt(chunk,index);
            World world=store.getExternalData().getWorld();
            var blockType=event.getBlockType();
            boolean ripe=QuestTargets.matches("group:crops",blockType.getId()) && blockType.getGathering()!=null && blockType.getGathering().getHarvest()!=null;
            Long xp=xp(world,ripe?SeasonService.ActivityKind.HARVEST:SeasonService.ActivityKind.MINE,blockType.getId());if(!enabled(world)||xp==null||event.isCancelled()||!adventure(store,chunk.getReferenceTo(index)))return;
            var player=chunk.getComponent(index,PlayerRef.getComponentType());if(player==null)return;UUID actor=player.getUuid();var position=new Vector3i(event.getTargetBlock());String target=event.getBlockType().getId();
            if (!ripe) {
                var chunks = world.getChunkStore();
                var section = chunks.getChunkSectionReferenceAtBlock(position.x, position.y, position.z);
                if (section == null || !section.isValid()) return;
                var marks = chunks.getStore().getComponent(section, placements);
                if (marks != null && marks.contains(position)) return;
            }
            world.execute(()->{
                if(closed||event.isCancelled()||!position.equals(event.getTargetBlock()))return;
                BlockType after=blockType(world,position);if(after==null||!after.getId().equals(BlockType.EMPTY.getId()))return;
                if(ripe) { harvested(world,actor,position,target,UUID.randomUUID().toString()); return; }
                mining.offer(new ActivitySourceService.MinedBlock(actor, block(world, position), target, xp, java.time.Instant.now()));
            });
        }
    }
    private final class Kills extends DeathSystems.OnDeathSystem{
        public Query<EntityStore> getQuery(){return NPCComponent.getComponentType();}
        public void onComponentAdded(Ref<EntityStore> ref,DeathComponent death,Store<EntityStore> store,CommandBuffer<EntityStore> buffer){
            World world=store.getExternalData().getWorld();if(!killsEnabled(world)||death.getDeathInfo()==null||!(death.getDeathInfo().getSource() instanceof Damage.EntitySource source)||!source.getRef().isValid())return;
            var killer=store.getComponent(source.getRef(),PlayerRef.getComponentType());var npc=store.getComponent(ref,NPCComponent.getComponentType());var identity=store.getComponent(ref,UUIDComponent.getComponentType());
            if(killer==null||npc==null||identity==null||!adventure(store,source.getRef()))return;
            acted(killer.getUuid());
            var creature=creatures.of(store,ref,npc);
            if(creature==ActivityXp.Creature.ELITE)count(killer.getUuid(),SeasonService.ActivityKind.ELITE,npc.getRoleName(),1,death(world.getWorldConfig().getUuid(),identity.getUuid(),killer.getUuid()));
            Long xp=xp(world,SeasonService.ActivityKind.KILL,npc.getRoleName(),creature);if(xp==null)return;
            deaths.offer(new ActivitySourceService.Death(killer.getUuid(),world.getWorldConfig().getUuid(),identity.getUuid(),npc.getRoleName(),xp,java.time.Instant.now()));
        }
    }
    private void flush(ActivityInbox<?> inbox, int batches) {
        for(int i=0;i<batches;i++){
            int count=inbox.persistBatch(services,64);
            if(count<64)break;
        }
    }

    @Override public void close(){
        // Whole units still held for players online go into the queue before it closes.
        pay(effort.close());
        closed=true;
        counted.stopAccepting();
        deaths.stopAccepting();
        mining.stopAccepting();
        harvests.stopAccepting();
        if(active==this)active=null;
        worker.execute(()->{
            try { flush(mining, Integer.MAX_VALUE); }
            catch(RuntimeException failure){LOG.log(java.util.logging.Level.SEVERE,"Could not persist queued mining credits at shutdown",failure);}
            try { flush(deaths, Integer.MAX_VALUE); }
            catch(RuntimeException failure){LOG.log(java.util.logging.Level.SEVERE,"Could not persist queued kill credits at shutdown",failure);}
            try { flush(harvests, Integer.MAX_VALUE); }
            catch (RuntimeException failure) { LOG.log(java.util.logging.Level.SEVERE, "Could not persist queued harvest credits at shutdown", failure); }
            try { flush(counted, Integer.MAX_VALUE); }
            catch (RuntimeException failure) { LOG.log(java.util.logging.Level.SEVERE, "Could not persist queued season activities at shutdown", failure); }
        });
        worker.shutdown();
        try{if(!worker.awaitTermination(5,TimeUnit.SECONDS)){LOG.warning("Activity worker exceeded shutdown timeout");worker.shutdownNow();}}
        catch(InterruptedException e){Thread.currentThread().interrupt();worker.shutdownNow();}
    }
}

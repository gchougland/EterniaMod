package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.EntityEventSystem;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.GameMode;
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
    private volatile boolean closed;
    public ActivityBootstrap(EterniaModPlugin plugin,EterniaServices services,Settings settings){
        this.plugin=plugin;this.services=Objects.requireNonNull(services);this.settings=Objects.requireNonNull(settings);active=this;
        questToasts=new QuestToasts(services);
        placements = plugin.getChunkStoreRegistry().registerComponent(AdventurePlacementSection.class,
            "EterniaAdventurePlacements", AdventurePlacementSection.CODEC);
        var registry=plugin.getEntityStoreRegistry();registry.registerSystem(new Placement());registry.registerSystem(new Mining());registry.registerSystem(new Kills());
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
            try {
                for (int batch = 0; batch < 4; batch++)
                    if (services.activitySources().pollPending(25) < 25) break;
            } catch (RuntimeException e) { LOG.warning("Activity outbox remains pending: " + e.getClass().getSimpleName()); }
            try{questToasts.deliver();}catch(RuntimeException e){LOG.warning("Quest notification remains pending: "+e.getClass().getSimpleName());}
            try { pinnedQuests.refresh(services.seasons()); }
            catch (RuntimeException e) { LOG.warning("Pinned quests could not refresh: " + e.getClass().getSimpleName()); }
        },1,1,TimeUnit.SECONDS);
    }
    static ActivityBootstrap active(){return active;}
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
    private boolean killsEnabled(World world){return enabled(world)||!closed&&plugin.getRuntimeConfig().local()&&com.hexvane.eterniamod.localplayground.LocalPlayground.managedWorld(plugin,world.getName());}
    private Long xp(World world,SeasonService.ActivityKind kind,String target){var configured=switch(kind){case KILL->settings(world).kills;case MINE->settings(world).mining;case HARVEST->settings(world).harvesting;default->Map.<String,Long>of();};return configured.containsKey(target)?configured.get(target):QuestTargets.defaultXp(kind,target);}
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
            if(killer==null||npc==null||identity==null||!adventure(store,source.getRef()))return;Long xp=xp(world,SeasonService.ActivityKind.KILL,npc.getRoleName());if(xp==null)return;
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
        closed=true;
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
        });
        worker.shutdown();
        try{if(!worker.awaitTermination(5,TimeUnit.SECONDS)){LOG.warning("Activity worker exceeded shutdown timeout");worker.shutdownNow();}}
        catch(InterruptedException e){Thread.currentThread().interrupt();worker.shutdownNow();}
    }
}

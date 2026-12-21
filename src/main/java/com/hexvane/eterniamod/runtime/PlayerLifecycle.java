package com.hexvane.eterniamod.runtime;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.builtin.triggervolumes.component.IgnoreTriggerVolumes;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.RefChangeSystem;
import com.hypixel.hytale.server.core.event.events.player.*;
import com.hypixel.hytale.server.core.modules.entity.teleport.Teleport;
import com.hypixel.hytale.server.core.modules.time.WorldTimeResource;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.universe.world.SpawnUtil;
import com.hypixel.hytale.server.core.universe.world.events.StartWorldEvent;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.tracker.EntityTrackerSystems;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import java.util.*;
import java.time.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

public final class PlayerLifecycle implements AutoCloseable {
    private final EterniaModPlugin plugin;
    private final AccountSessions accounts;
    private static final Duration RESUME_WINDOW=Duration.ofMinutes(10);
    private static final long TRIGGER_SETTLE_SECONDS=3;
    /** Entity range while a player enters a world; the full range returns {@link #TRIGGER_SETTLE_SECONDS} after they are ready. */
    private static final int ENTRY_ENTITY_RANGE_BLOCKS=32;
    private static final int WIDEN_STEP_BLOCKS=16;
    private static final long WIDEN_STEP_MILLIS=400;
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon(true).name("eternia-join-settle").factory());
    private final Map<UUID,Long> latestSettle=new ConcurrentHashMap<>();private final AtomicLong settleTurn=new AtomicLong();
    public PlayerLifecycle(EterniaModPlugin plugin) {
        this.plugin=plugin;
        accounts = new AccountSessions((id, name) -> {
            try (var timing = stage("join account and starter grants", id)) {
                return plugin.getRuntime().welcomeAccount(id, name);
            }
        }, plugin.getServices().accounts()::recordDisconnect,
            (id, failure) -> plugin.getLogger().atSevere().withCause(failure).log("Could not save departure for %s", id),
            Clock.systemUTC());
        plugin.getEntityStoreRegistry().registerSystem(new TeleportEntityRange());
        // Caps new entities per player per tick, tighter while settling: the range limit below alone did not stop the
        // client crash (four crashes on 2026-11-17, each about 5 s after entering, as the range widened).
        plugin.getEntityStoreRegistry().registerSystem(new EntityArrivalBudget());
        // A trigger zone effect (the town square's welcome title) that fires while the 0.7.4 client is still loading in
        // crashes it. On every world entry (login and travel between worlds) zones skip the player until a moment after
        // they are ready, then fire as if they had walked in.
        plugin.getEventRegistry().registerGlobal(AddPlayerToWorldEvent.class,event->{
            try{event.getHolder().putComponent(IgnoreTriggerVolumes.getComponentType(),IgnoreTriggerVolumes.INSTANCE);}
            catch(RuntimeException unavailable){plugin.getLogger().atWarning().withCause(unavailable).log("Could not hold trigger zones off during join");}
            // The 0.7.5 client skips resizing its occlusion results for about two seconds after a spawn, and its
            // transparent entity pass then reads past their end once enough entities arrive at once (the town square's
            // three thousand decorations). Entities stay close until the client has settled; chunks load as normal.
            var joining=event.getHolder().getComponent(PlayerRef.getComponentType());if(joining!=null)EntityArrivalBudget.SETTLING.add(joining.getUuid());
            var viewer=event.getHolder().getComponent(EntityTrackerSystems.EntityViewer.getComponentType());
            if(viewer!=null)viewer.viewRadiusBlocks=Math.min(viewer.viewRadiusBlocks,ENTRY_ENTITY_RANGE_BLOCKS);
        });
        // The join spot is placed on the loaded player before any world adds them, so the engine spawns them there with no
        // hop. Hytale waits for this event before placing the player in a world.
        plugin.getEventRegistry().registerAsyncGlobal(PlayerConnectEvent.class, pending -> pending.thenCompose(event -> {
            var player = event.getPlayerRef();
            UUID id = player.getUuid();
            if (plugin.getRuntime().closedForReset()) {
                player.getPacketHandler().disconnect(com.hypixel.hytale.server.core.Message.raw("Eternia is being reset for the next test. Please come back soon."));
                return CompletableFuture.completedFuture(event);
            }
            boolean hasPosition = event.getHolder().getComponent(TransformComponent.getComponentType()) != null;
            Instant arrival = Instant.now();
            var timing = stage("join inventory recovery", id);
            return plugin.getItemEscrow().recoverLoadedInventory(event.getHolder(), player).handle((ignored, failure) -> {
                timing.close();
                if (failure != null) {
                    plugin.getLogger().atWarning().withCause(failure).log("Player inventory recovery failed for %s", id);
                    player.getPacketHandler().disconnect(com.hypixel.hytale.server.core.Message.raw("Your inventory could not be recovered. Try reconnecting. If this continues, please contact an administrator."));
                }
                return failure == null && player.getPacketHandler().stillActive();
            }).thenCompose(recovered -> {
                if (!recovered) return CompletableFuture.completedFuture(event);
                return accounts.connect(id, player.getUsername(), player).thenCompose(account -> {
                    if (!player.getPacketHandler().stillActive() || (hasPosition && resumesWhereLeft(account.lastDisconnect(), arrival)))
                        return CompletableFuture.completedFuture(event);
                    return selectLanding(event);
                });
            }).handle((done, failure) -> {
                if (failure != null) {
                    accounts.disconnect(id, player);
                    plugin.getLogger().atWarning().withCause(failure).log("Could not finish login for %s", id);
                    player.getPacketHandler().disconnect(com.hypixel.hytale.server.core.Message.raw("Your account could not be loaded. Please try again shortly."));
                } else if (!player.getPacketHandler().stillActive()) {
                    accounts.disconnect(id, player);
                }
                return event;
            });
        }));
        plugin.getEventRegistry().registerGlobal(PlayerReadyEvent.class,event->{
            var ref=event.getPlayerRef();if(ref==null||!ref.isValid())return;var store=ref.getStore();
            var player=store.getComponent(ref,PlayerRef.getComponentType());if(player==null)return;
            settle(ref,store,player.getUuid());
        });
        plugin.getEventRegistry().registerGlobal(PlayerDisconnectEvent.class,event->{
            var player=event.getPlayerRef();
            UUID id=player.getUuid();
            accounts.disconnect(id, player);
            plugin.getItemEscrow().forgetSession(player);
            com.hexvane.eterniamod.inventory.ui.NativeShopTravel.forget(id);
            latestSettle.remove(id);
            EntityArrivalBudget.forget(id);
            com.hexvane.eterniamod.socialui.BetaNoticePage.forget(id);
        });
        plugin.getEventRegistry().registerGlobal(StartWorldEvent.class,event->{
            var world=event.getWorld();
            // A new world's time settings stay blank until its first tick. A player who finishes joining before that (a
            // new instance whose world thread is busy) is sent a moon phase count of zero, and the client divides by it.
            // A tick of no time fills them in now, on the world thread, before any join can finish.
            if(world.isInThread())fillTimeSettings(world);else world.execute(()->fillTimeSettings(world));
            // Storage runs on the claim recovery worker; only the plot list comparison visits the world thread.
            var timing = stage("world claim recovery (elapsed)", world.getName());
            plugin.getClaims().recoverClaims(world).whenComplete((done, failure) -> {
                timing.close();
                if (failure != null) plugin.getLogger().atWarning().withCause(failure).log("Claim recovery for %s did not finish", world.getName());
            });
        });
    }
    private CompletableFuture<PlayerConnectEvent> selectLanding(PlayerConnectEvent event) {
        UUID id = event.getPlayerRef().getUuid();
        var timing = stage("join landing selection (elapsed)", id);
        return plugin.getTravel().joinLanding(id).orTimeout(15, TimeUnit.SECONDS).handle((landing, failure) -> {
            timing.close();
            if (failure != null) plugin.getLogger().atWarning().withCause(failure).log("Could not choose a join spot; the player keeps their saved position");
            else if (landing != null) {
                var holder = event.getHolder();
                holder.ensureAndGetComponent(TransformComponent.getComponentType());
                SpawnUtil.applyTransform(holder, landing.transform());
                event.setWorld(landing.world());
            }
            return event;
        });
    }

    private interface Timing extends AutoCloseable { @Override void close(); }

    private Timing stage(String name, Object target) {
        long start = System.nanoTime();
        return () -> {
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            com.hexvane.eterniamod.perf.PerfLog.task(name,ms);
            if (ms >= 250 || Boolean.getBoolean("eternia.profileJoins"))
                plugin.getLogger().atInfo().log("Lifecycle timing [%s] %d ms (%s)", name, ms, target);
        };
    }

    private void fillTimeSettings(com.hypixel.hytale.server.core.universe.world.World world) {
        try(var timing = stage("world time initialization", world.getName())) {var store=world.getEntityStore().getStore();store.getResource(WorldTimeResource.getResourceType()).tick(0f,store);}
        catch(RuntimeException failure){plugin.getLogger().atWarning().withCause(failure).log("Could not prepare time settings for world %s",world.getName());}
    }
    /** Lifts the entry limits after the settle delay. Only the newest call for a player counts, so a second teleport keeps its full delay. */
    private void settle(Ref<EntityStore> ref,Store<EntityStore> store,UUID id) {
        long turn=settleTurn.incrementAndGet();latestSettle.put(id,turn);EntityArrivalBudget.SETTLING.add(id);var world=store.getExternalData().getWorld();
        timer.schedule(()->world.execute(()->{
            if(!Objects.equals(latestSettle.get(id),turn)||!ref.isValid())return;
            store.tryRemoveComponent(ref,IgnoreTriggerVolumes.getComponentType());
            widen(ref,store,id,turn);
            com.hexvane.eterniamod.socialui.BetaNoticePage.offer(ref,store);
        }),TRIGGER_SETTLE_SECONDS,TimeUnit.SECONDS);
    }
    /**
     * Opens the entity range a step at a time. Restoring it in one go sends every entity in view in the same instant, and
     * the 0.7.6 client still overran its occlusion results that way (a join crash 1.5 s after the old one-step restore,
     * 2026-11-08). A newer settle for the player (a teleport) cancels the ramp by taking the turn.
     */
    private void widen(Ref<EntityStore> ref,Store<EntityStore> store,UUID id,long turn) {
        var world=store.getExternalData().getWorld();
        if(!Objects.equals(latestSettle.get(id),turn)||!ref.isValid())return;
        var viewer=store.getComponent(ref,EntityTrackerSystems.EntityViewer.getComponentType());var playerComponent=store.getComponent(ref,Player.getComponentType());
        if(viewer==null||playerComponent==null){if(latestSettle.remove(id,turn))EntityArrivalBudget.SETTLING.remove(id);return;}
        int full=playerComponent.getViewRadius()*ChunkUtil.SIZE;
        int next=Math.min(full,viewer.viewRadiusBlocks+WIDEN_STEP_BLOCKS);
        viewer.viewRadiusBlocks=next;
        if(next>=full){if(latestSettle.remove(id,turn))EntityArrivalBudget.SETTLING.remove(id);return;}
        timer.schedule(()->world.execute(()->widen(ref,store,id,turn)),WIDEN_STEP_MILLIS,TimeUnit.MILLISECONDS);
    }
    /** A teleport restarts the client's occlusion warm-up too, even inside one world, where no world entry event fires. */
    private final class TeleportEntityRange extends RefChangeSystem<EntityStore,Teleport> {
        private final Query<EntityStore> query=Query.and(PlayerRef.getComponentType(),EntityTrackerSystems.EntityViewer.getComponentType());
        @Override public Query<EntityStore> getQuery(){return query;}
        @Override public ComponentType<EntityStore,Teleport> componentType(){return Teleport.getComponentType();}
        @Override public void onComponentAdded(Ref<EntityStore> ref,Teleport teleport,Store<EntityStore> store,CommandBuffer<EntityStore> buffer){hold(ref,store,buffer);}
        @Override public void onComponentSet(Ref<EntityStore> ref,Teleport previous,Teleport teleport,Store<EntityStore> store,CommandBuffer<EntityStore> buffer){hold(ref,store,buffer);}
        @Override public void onComponentRemoved(Ref<EntityStore> ref,Teleport teleport,Store<EntityStore> store,CommandBuffer<EntityStore> buffer){}
        private void hold(Ref<EntityStore> ref,Store<EntityStore> store,CommandBuffer<EntityStore> buffer) {
            var viewer=buffer.getComponent(ref,EntityTrackerSystems.EntityViewer.getComponentType());var player=buffer.getComponent(ref,PlayerRef.getComponentType());
            if(viewer==null||player==null)return;
            viewer.viewRadiusBlocks=Math.min(viewer.viewRadiusBlocks,ENTRY_ENTITY_RANGE_BLOCKS);settle(ref,store,player.getUuid());
        }
    }
    public static boolean resumesWhereLeft(Instant disconnect,Instant now) {
        return disconnect!=null&&!disconnect.isBefore(now.minus(RESUME_WINDOW));
    }
    @Override public void close() {
        timer.shutdownNow();
        try { accounts.close(); }
        catch (IllegalStateException failure) { plugin.getLogger().atSevere().withCause(failure).log("Account writes did not drain at shutdown"); }
    }
}

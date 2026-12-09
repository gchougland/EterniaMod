package com.hexvane.eterniamod.nameplate;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.builtin.mounts.MountedComponent;
import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.ArchetypeChunk;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.NonSerialized;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.tick.EntityTickingSystem;
import com.hypixel.hytale.math.vector.Rotation3f;
import com.hypixel.hytale.protocol.Color;
import com.hypixel.hytale.protocol.CombatTextUpdate;
import com.hypixel.hytale.protocol.UIComponentsUpdate;
import com.hypixel.hytale.server.core.modules.entityui.asset.EntityUIComponent;
import com.hypixel.hytale.protocol.MovementControllerType;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.nameplate.Nameplate;
import com.hypixel.hytale.server.core.event.events.player.PlayerDisconnectEvent;
import com.hypixel.hytale.server.core.event.events.player.RemovedPlayerFromWorldEvent;
import com.hypixel.hytale.server.core.modules.entity.component.HeadRotation;
import com.hypixel.hytale.server.core.modules.entity.component.Intangible;
import com.hypixel.hytale.server.core.modules.entity.component.ModelComponent;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.tracker.EntityTrackerSystems;
import com.hypixel.hytale.server.core.modules.entity.tracker.NetworkId;
import com.hypixel.hytale.server.core.modules.entityui.UIComponentList;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Players' nameplates, drawn as coloured floating text instead of the game's plain white nameplate.
 *
 * <p>The game's nameplate is one plain white line, so each line here is a still, coloured piece of the game's floating
 * combat text, which the server can send in any colour. Each line hangs on its own invisible anchor attached above the
 * player's head (one text style per anchor: an update shows on every style an entity has). The text lasts three seconds
 * on screen, so it is sent again to everyone who can see it before it runs out. When the lines change, the anchors are
 * replaced, so old text never lingers under new text. Nothing here needs any new asset at runtime.
 */
public final class NameplateRuntime {
    static final String ANCHOR_MODEL = "Eternia_Nameplate_Anchor";
    static final String FOUNDER_MODEL = "Eternia_Nameplate_Founder";
    /** Where the anchors sit, above the player's feet. */
    private static final float HEAD_HEIGHT = 2.3f;
    /** How far apart the line anchors sit, in blocks; the lines themselves are spaced by their text styles. */
    private static final float LINE_SPACING = 0.06f;
    private static final long CHECK_MILLIS = 400;
    /** Reevaluate the viewer's scale and renew the text before the three second style expires. */
    private static final long RESEND_MILLIS = 2300;
    /** What each player's anchors show now, and where they are. */
    private record Wearer(World world, UUID player) {}
    private static final Map<Wearer, Shown> SHOWN = new ConcurrentHashMap<>();
    /** Per viewer: when each anchor's text was last sent to them. */
    private static final Map<UUID, Map<Ref<EntityStore>, Long>> SENT = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> CHECKED = new ConcurrentHashMap<>();

    private record Anchor(NameplateLines.Line line, Ref<EntityStore> ref) {}
    private record PlateOwner(Ref<EntityStore> wearer) implements Component<EntityStore> {
        @Override public PlateOwner clone() { return this; }
    }
    private static ComponentType<EntityStore, PlateOwner> ownerType;
    private record Shown(Ref<EntityStore> wearer, List<NameplateLines.Line> lines, List<Anchor> anchors) {}

    private NameplateRuntime() {}

    public static void register(EterniaModPlugin plugin) {
        ownerType = plugin.getEntityStoreRegistry().registerComponent(PlateOwner.class, () -> {
            throw new UnsupportedOperationException("A nameplate must have a wearer");
        });
        plugin.getEntityStoreRegistry().registerSystem(new Tick());
        plugin.getEntityStoreRegistry().registerSystem(new AnchorFilter());
        var ordinaryTargets = Query.and(UIComponentList.getComponentType(), Query.not(ownerType));
        plugin.getEntityStoreRegistry().registerSystem(new NameplateCombatStyles(ordinaryTargets));
        plugin.getEntityStoreRegistry().registerSystem(new NameplateCombatStyles.Spawn(ordinaryTargets));
        plugin.getEventRegistry().registerGlobal(RemovedPlayerFromWorldEvent.class, event -> {
            var player = event.getHolder().getComponent(PlayerRef.getComponentType());
            if (player != null) remove(event.getWorld(), player.getUuid());
        });
        plugin.getEventRegistry().registerGlobal(PlayerDisconnectEvent.class, event -> {
            UUID id = event.getPlayerRef().getUuid();
            SENT.remove(id);
            CHECKED.remove(id);
        });
    }

    /** An anchor can extend past the wearer's visibility range. Cull both together, including already sent models. */
    public static void filterVisibleAnchors(ComponentAccessor<EntityStore> components, Ref<EntityStore> self,
                                            EntityTrackerSystems.EntityViewer viewer) {
        for (var it = viewer.visible.iterator(); it.hasNext();) {
            var ref = it.next();
            if (ref.isValid() && anchorHidden(components, self, viewer, ref)) {
                it.remove();
                viewer.hiddenCount++;
            }
        }
    }

    /**
     * Whether a viewer must not see a nameplate anchor: it is their own, they cannot see its wearer, or it came loose.
     * Since Update 8 the engine asks this before the tick's visible set is built, so "can see the wearer" means saw them
     * last tick, and a plate follows its wearer in and out of view one tick later.
     */
    static boolean anchorHidden(ComponentAccessor<EntityStore> components, Ref<EntityStore> self,
                                EntityTrackerSystems.EntityViewer viewer, Ref<EntityStore> anchor) {
        var owner = components.getComponent(anchor, ownerType);
        if (owner == null) return false;
        var mount = components.getComponent(anchor, MountedComponent.getComponentType());
        return owner.wearer().equals(self) || !viewer.visible.contains(owner.wearer()) || mount == null
            || !owner.wearer().equals(mount.getMountedToEntity());
    }

    /** Hides anchors in the engine's own visibility scan. */
    static final class AnchorFilter extends com.hypixel.hytale.server.core.modules.entity.tracker.EntityVisibilityFilter {
        @Nonnull @Override public com.hypixel.hytale.component.query.Query<EntityStore> getQuery() { return ownerType; }

        @Override
        public boolean appliesTo(@Nonnull com.hypixel.hytale.component.ArchetypeChunk<EntityStore> viewerChunk, int viewerIndex,
                                 @Nonnull com.hypixel.hytale.component.CommandBuffer<EntityStore> commands) {
            return viewerChunk.getComponent(viewerIndex, EntityTrackerSystems.EntityViewer.getComponentType()) != null;
        }

        @Override
        public boolean isHidden(@Nonnull com.hypixel.hytale.component.ArchetypeChunk<EntityStore> viewerChunk, int viewerIndex,
                                @Nonnull Ref<EntityStore> target, @Nonnull com.hypixel.hytale.component.CommandBuffer<EntityStore> commands) {
            var viewer = viewerChunk.getComponent(viewerIndex, EntityTrackerSystems.EntityViewer.getComponentType());
            // The command buffer reads past the thread check, as the engine's own visibility filters do.
            return viewer != null && anchorHidden(commands, viewerChunk.getReferenceTo(viewerIndex), viewer, target);
        }
    }

    /** Removes every anchor, on shutdown. */
    public static void shutdown() {
        var universe = Universe.get();
        if (universe == null) return;
        for (World world : List.copyOf(universe.getWorlds().values())) {
            if (!world.isAlive()) continue;
            for (Wearer key : List.copyOf(SHOWN.keySet())) if (key.world() == world) remove(world, key.player());
        }
    }

    private static void remove(World world, UUID player) {
        var shown = SHOWN.remove(new Wearer(world, player));
        if (shown == null) return;
        try { world.execute(() -> { if (world.isInThread()) despawn(world.getEntityStore().getStore(), shown); }); } catch (RuntimeException closing) { /* The world is stopping. */ }
    }

    private static void despawn(Store<EntityStore> store, Shown shown) {
        for (var anchor : shown.anchors()) if (anchor.ref().isValid() && anchor.ref().getStore() == store) store.removeEntity(anchor.ref(), RemoveReason.REMOVE);
    }

    /** Twice a second per player: keep their anchors right, keep the old nameplate hidden, and send them what they see. */
    static final class Tick extends EntityTickingSystem<EntityStore> {
        @Nonnull @Override
        public Query<EntityStore> getQuery() { return Query.and(Player.getComponentType(), PlayerRef.getComponentType()); }

        @Override
        public void tick(float dt, int index, @Nonnull ArchetypeChunk<EntityStore> chunk, @Nonnull Store<EntityStore> store, @Nonnull CommandBuffer<EntityStore> commands) {
            var player = chunk.getComponent(index, PlayerRef.getComponentType());
            var plugin = EterniaModPlugin.get();
            if (player == null || plugin == null) return;
            UUID id = player.getUuid();
            long now = System.currentTimeMillis();
            Long last = CHECKED.get(id);
            if (last != null && now - last < CHECK_MILLIS) return;
            CHECKED.put(id, now);
            Ref<EntityStore> ref = chunk.getReferenceTo(index);
            World world = store.getExternalData().getWorld();
            world.execute(() -> { if (world.isInThread() && ref.isValid()) step(plugin, ref, store, world, player, now); });
        }
    }

    private static void step(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, World world, PlayerRef player, long now) {
        UUID id = player.getUuid();
        var collections = plugin.getCollectionRuntime();
        var look = collections == null ? null : collections.look(id);
        String guild = plugin.getServices().guilds().cachedGuildName(id);
        var lines = NameplateLines.of(player.getUsername(), look == null ? "" : look.prefix(),
            look == null ? "" : look.suffix(), look == null ? null : look.colour(), guild, look != null && "founder".equals(look.chatMark()));
        var key = new Wearer(world, id);
        var shown = SHOWN.get(key);
        if (shown == null || !shown.wearer().equals(ref)) {
            if (shown != null) despawn(store, shown);
            shown = new Shown(ref, List.of(), List.of());
        }
        var next = reconcile(ref, store, shown, lines);
        if (next != null) {
            SHOWN.put(key, next);
            if (next.anchors().stream().anyMatch(anchor -> NameplateLines.NAME_STYLE.equals(anchor.line().style()))) {
                hideGameNameplate(ref, store);
            }
        }
        send(ref, store, world, id, now);
    }

    /** The game sets the plain nameplate from the display name whenever it changes, so it is emptied again each check. */
    private static void hideGameNameplate(Ref<EntityStore> ref, Store<EntityStore> store) {
        var nameplate = store.getComponent(ref, Nameplate.getComponentType());
        if (nameplate != null && !nameplate.getText().isEmpty()) nameplate.setText("");
    }

    /**
     * Brings a player's anchors in line with {@code lines}, replacing only lines that changed: a removed line's text
     * stays on screen, fading, for a moment. Returns the new state, or null when the anchor model is missing.
     */
    private static Shown reconcile(Ref<EntityStore> player, Store<EntityStore> store, Shown shown, List<NameplateLines.Line> lines) {
        var asset = ModelAsset.getAssetMap().getAsset(ANCHOR_MODEL);
        var transform = store.getComponent(player, TransformComponent.getComponentType());
        if (asset == null || transform == null) return null;
        var kept = new java.util.ArrayList<Anchor>();
        boolean changed = false;
        for (var anchor : shown.anchors()) {
            if (lines.contains(anchor.line()) && attached(store, player, anchor)) {
                var at = transform.getPosition();
                store.getComponent(anchor.ref(), TransformComponent.getComponentType()).getPosition()
                    .set(at.x, at.y + height(anchor.line()), at.z);
                kept.add(anchor);
                continue;
            }
            if (anchor.ref().isValid() && anchor.ref().getStore() == store) store.removeEntity(anchor.ref(), RemoveReason.REMOVE);
            changed = true;
        }
        for (var line : lines) {
            if (kept.stream().anyMatch(anchor -> anchor.line().equals(line))) continue;
            var model = line.founderBadge() ? ModelAsset.getAssetMap().getAsset(FOUNDER_MODEL) : asset;
            var anchor = spawn(player, store, model == null ? asset : model, transform.getPosition(), line);
            if (anchor != null) { kept.add(anchor); changed = true; }
        }
        return changed ? new Shown(player, lines, List.copyOf(kept)) : shown;
    }

    private static boolean attached(Store<EntityStore> store, Ref<EntityStore> wearer, Anchor anchor) {
        if (!anchor.ref().isValid()) return false;
        var mount = store.getComponent(anchor.ref(), MountedComponent.getComponentType());
        return mount != null && wearer.equals(mount.getMountedToEntity());
    }

    /** Exercises real mount removal and movement on the disposable server's world thread. */
    public static void nativeAnchorSmoke(World world) {
        var store = world.getEntityStore().getStore();
        var holder = EntityStore.REGISTRY.newHolder();
        holder.addComponent(TransformComponent.getComponentType(), new TransformComponent(new Vector3d(12, 8, 12), new Rotation3f()));
        var allStyles = new UIComponentList((String[]) null);
        int[] expected = java.util.Arrays.stream(allStyles.getComponentIds()).filter(id ->
            !EntityUIComponent.getAssetMap().getAsset(id).getId().startsWith("Eternia_Nameplate_")).toArray();
        if (expected.length == allStyles.getComponentIds().length) throw new IllegalStateException("Fixture did not include nameplate styles");
        holder.addComponent(UIComponentList.getComponentType(), allStyles);
        var wearer = store.addEntity(holder, AddReason.SPAWN);
        if (!java.util.Arrays.equals(expected, store.getComponent(wearer, UIComponentList.getComponentType()).getComponentIds()))
            throw new IllegalStateException("Damage target received the wrong combat styles");
        verifyDamageStyleChanges(store, expected);
        var lines = NameplateLines.of("xxMinotaurxx", "", "", null, "");
        var shown = reconcile(wearer, store, new Shown(wearer, List.of(), List.of()), lines);
        try {
            var original = shown.anchors().getFirst();
            var collisionQuery = new com.hypixel.hytale.server.core.modules.collision.TangiableEntitySpatialSystem(
                com.hypixel.hytale.server.core.modules.collision.CollisionModule.get().getTangibleEntitySpatialResourceType()).getQuery();
            if (store.getComponent(original.ref(), Intangible.getComponentType()) == null
                    || collisionQuery.test(store.getArchetype(original.ref())))
                throw new IllegalStateException("Nameplate can intercept projectiles");
            verifyVisibilityReturn(store, shown);
            int[] anchorStyles = store.getComponent(original.ref(), UIComponentList.getComponentType()).getComponentIds();
            if (anchorStyles.length != 1 || anchorStyles[0] != EntityUIComponent.getAssetMap().getIndex(original.line().style()))
                throw new IllegalStateException("Nameplate lost its private text style");
            var moved = new Vector3d(96, 18, 85);
            store.getComponent(wearer, TransformComponent.getComponentType()).setPosition(moved);
            shown = reconcile(wearer, store, shown, lines);
            var position = store.getComponent(original.ref(), TransformComponent.getComponentType()).getPosition();
            if (!position.equals(moved.x, moved.y + height(original.line()), moved.z))
                throw new IllegalStateException("Nameplate stayed at its original position");
            store.removeComponent(original.ref(), MountedComponent.getComponentType());
            if (attached(store, wearer, original)) throw new IllegalStateException("Detached text can still be sent");
            shown = reconcile(wearer, store, shown, lines);
            if (original.ref().isValid() || !attached(store, wearer, shown.anchors().getFirst()))
                throw new IllegalStateException("Detached nameplate was not replaced");
            var founder = NameplateLines.of("xxMinotaurxx", "Founder", "", "#ffcf4a", "", true);
            shown = reconcile(wearer, store, shown, founder);
            var badge = shown.anchors().stream().filter(a -> a.line().founderBadge()).findFirst().orElseThrow();
            var model = store.getComponent(badge.ref(), ModelComponent.getComponentType()).getModel();
            if (!FOUNDER_MODEL.equals(model.getModelAssetId()) || model.getParticles().length != 1
                || !"Eternia_Founder_Badge".equals(model.getParticles()[0].getSystemId())
                || !attached(store, wearer, badge) || collisionQuery.test(store.getArchetype(badge.ref())))
                throw new IllegalStateException("Founder crown did not attach to the intangible title");
            var titleStyles = store.getComponent(badge.ref(), UIComponentList.getComponentType()).getComponentIds();
            if (titleStyles.length != 1 || titleStyles[0] != EntityUIComponent.getAssetMap().getIndex(NameplateLines.TITLE_STYLE))
                throw new IllegalStateException("Founder crown lost its title text style");
            shown = reconcile(wearer, store, shown, lines);
            if (badge.ref().isValid() || shown.anchors().size() != 1)
                throw new IllegalStateException("Founder crown remained after unequipping");
        } finally {
            despawn(store, shown);
            store.removeEntity(wearer, RemoveReason.REMOVE);
        }
    }

    private static void verifyVisibilityReturn(Store<EntityStore> store, Shown shown) {
        var tracker = new EntityTrackerSystems.EntityViewer(64, new com.hypixel.hytale.server.core.receiver.IPacketReceiver() {
            public void write(com.hypixel.hytale.protocol.ToClientPacket packet) { throw new AssertionError("Unexpected direct send"); }
            public void writeNoCache(com.hypixel.hytale.protocol.ToClientPacket packet) { throw new AssertionError("Unexpected direct send"); }
        });
        var wearer = shown.wearer();
        var anchor = shown.anchors().getFirst().ref();
        var viewpoint = store.getComponent(wearer, TransformComponent.getComponentType());
        var sent = new java.util.HashMap<Ref<EntityStore>, Long>();
        tracker.visible.add(anchor);
        filterVisibleAnchors(store, anchor, tracker);
        if (tracker.visible.contains(anchor)) throw new IllegalStateException("Hidden wearer left a visible anchor");
        tracker.visible.add(wearer);
        tracker.visible.add(anchor);
        filterVisibleAnchors(store, anchor, tracker);
        if (!tracker.visible.contains(anchor)) throw new IllegalStateException("Visible wearer's anchor was hidden");
        filterVisibleAnchors(store, wearer, tracker);
        if (tracker.visible.contains(anchor)) throw new IllegalStateException("Wearer saw their own anchor");
        var attachment = store.getComponent(anchor, MountedComponent.getComponentType());
        store.removeComponent(anchor, MountedComponent.getComponentType());
        tracker.visible.add(anchor);
        filterVisibleAnchors(store, anchor, tracker);
        if (tracker.visible.contains(anchor)) throw new IllegalStateException("Detached anchor stayed visible");
        store.addComponent(anchor, MountedComponent.getComponentType(), attachment);
        tracker.visible.remove(wearer);
        tracker.visible.add(anchor);
        sent.put(anchor, 10000L);
        sendWearer(store, tracker, viewpoint, sent, shown, 10400L);
        if (sent.containsKey(anchor) || !tracker.updates.isEmpty())
            throw new IllegalStateException("Hidden wearer retained a nameplate delivery");
        tracker.visible.add(wearer);
        sendWearer(store, tracker, viewpoint, sent, shown, 10800L);
        if (!tracker.updates.isEmpty()) throw new IllegalStateException("Text preceded the returning anchor");
        sendWearer(store, tracker, viewpoint, sent, shown, 11200L);
        if (!tracker.updates.containsKey(anchor) || !Long.valueOf(11200L).equals(sent.get(anchor)))
            throw new IllegalStateException("Returning wearer waited for the old text timer");
    }

    /** Loading, adding and replacing styles all happen independently of spawning a fresh creature. */
    private static void verifyDamageStyleChanges(Store<EntityStore> store, int[] expected) {
        var type = UIComponentList.getComponentType();
        var holder = EntityStore.REGISTRY.newHolder();
        // An entity can wear the Founder model without being a player's text anchor.
        holder.addComponent(ModelComponent.getComponentType(), new ModelComponent(
            Model.createScaledModel(ModelAsset.getAssetMap().getAsset(FOUNDER_MODEL), 1f)));
        holder.addComponent(type,new UIComponentList((String[]) null));
        var target = store.addEntity(holder,AddReason.LOAD);
        try {
            if (!java.util.Arrays.equals(expected,store.getComponent(target,type).getComponentIds()))
                throw new IllegalStateException("Loaded target inherited nameplate styles");
            store.removeComponent(target,type);
            store.addComponent(target,type,new UIComponentList(new String[]{"Healthbar",NameplateLines.NAME_STYLE + "_Far"}));
            var healthOnly = new UIComponentList(new String[]{"Healthbar"}).getComponentIds();
            if (healthOnly.length != 1 || !java.util.Arrays.equals(healthOnly,store.getComponent(target,type).getComponentIds()))
                throw new IllegalStateException("Adding a health bar restored unwanted combat text");
            store.putComponent(target,type,new UIComponentList(new String[]{NameplateLines.TITLE_STYLE,NameplateLines.GUILD_STYLE + "_Distant"}));
            if (store.getComponent(target,type).getComponentIds().length != 0)
                throw new IllegalStateException("Private-only list on a damage target must be empty");
            store.putComponent(target,type,new UIComponentList((String[]) null));
            if (!java.util.Arrays.equals(expected,store.getComponent(target,type).getComponentIds()))
                throw new IllegalStateException("Replacing a target's UI restored extra damage numbers");
        } finally { store.removeEntity(target,RemoveReason.REMOVE); }
    }

    /**
     * Where each line's anchor sits. Anchors at one point stand in each other's line of sight, and the client fades
     * floating text it cannot see (lines flickered grey as the player moved), so each line has its own height.
     */
    private static float height(NameplateLines.Line line) {
        return switch (line.style()) {
            case NameplateLines.TITLE_STYLE -> HEAD_HEIGHT + LINE_SPACING;
            case NameplateLines.GUILD_STYLE -> HEAD_HEIGHT - LINE_SPACING;
            default -> HEAD_HEIGHT;
        };
    }

    /** Each line rides the player on its own seat: since Update 8 a second rider on a taken seat is thrown off. */
    private static int seat(NameplateLines.Line line) {
        return switch (line.style()) {
            case NameplateLines.TITLE_STYLE -> 2;
            case NameplateLines.GUILD_STYLE -> 3;
            default -> 1;
        };
    }

    private static Anchor spawn(Ref<EntityStore> player, Store<EntityStore> store, ModelAsset asset, Vector3d at, NameplateLines.Line line) {
        {
            float height = height(line);
            var holder = EntityStore.REGISTRY.newHolder();
            holder.addComponent(ownerType, new PlateOwner(player));
            holder.ensureComponent(Intangible.getComponentType());
            holder.addComponent(NetworkId.getComponentType(), new NetworkId(store.getExternalData().takeNextNetworkId()));
            holder.addComponent(EntityStore.REGISTRY.getNonSerializedComponentType(), NonSerialized.get());
            holder.addComponent(TransformComponent.getComponentType(), new TransformComponent(new Vector3d(at.x, at.y + height, at.z), new Rotation3f()));
            holder.addComponent(HeadRotation.getComponentType(), new HeadRotation(new Rotation3f()));
            holder.addComponent(ModelComponent.getComponentType(), new ModelComponent(Model.createScaledModel(asset, 1f)));
            holder.addComponent(UIComponentList.getComponentType(), new UIComponentList(new String[] {line.style()}));
            holder.addComponent(MountedComponent.getComponentType(), MountedComponent.forEntity(player, seat(line), null, new Vector3f(0, height, 0), MovementControllerType.Minecart));
            var anchor = store.addEntity(holder, AddReason.SPAWN);
            return anchor == null ? null : new Anchor(line, anchor);
        }
    }

    /** Sends this viewer the text of every other player's anchors they can see, when it is new to them or nearly gone. */
    private static void send(Ref<EntityStore> viewerRef, Store<EntityStore> store, World world, UUID viewer, long now) {
        var tracker = store.getComponent(viewerRef, EntityTrackerSystems.EntityViewer.getComponentType());
        var viewpoint = store.getComponent(viewerRef, TransformComponent.getComponentType());
        if (tracker == null || viewpoint == null) return;
        var sent = SENT.computeIfAbsent(viewer, ignored -> new ConcurrentHashMap<>());
        sent.keySet().removeIf(anchor -> !tracker.visible.contains(anchor) || !anchor.isValid());
        for (PlayerRef other : world.getPlayerRefs()) {
            if (other.getUuid().equals(viewer)) continue;
            var shown = SHOWN.get(new Wearer(world, other.getUuid()));
            if (shown != null) sendWearer(store, tracker, viewpoint, sent, shown, now);
        }
    }

    private static void sendWearer(Store<EntityStore> store, EntityTrackerSystems.EntityViewer tracker,
            TransformComponent viewpoint, Map<Ref<EntityStore>, Long> sent, Shown shown, long now) {
        var wearer = shown.wearer();
        if (!tracker.visible.contains(wearer) || !wearer.isValid()) {
            for (var anchor : shown.anchors()) sent.remove(anchor.ref());
            return;
        }
        var subject = store.getComponent(wearer, TransformComponent.getComponentType());
        if (subject == null) return;
        String suffix = NameplateLines.distanceSuffix(viewpoint.getPosition().distanceSquared(subject.getPosition()));
        for (var anchor : shown.anchors()) {
            if (!tracker.visible.contains(anchor.ref()) || !attached(store, wearer, anchor)) { sent.remove(anchor.ref()); continue; }
            Long at = sent.get(anchor.ref());
            // Give the tracker one check to send a newly visible anchor and its style first.
            if (at == null) { sent.put(anchor.ref(), now - RESEND_MILLIS + CHECK_MILLIS); continue; }
            if (now - at < RESEND_MILLIS) continue;
            byte[] rgb = NameplateLines.rgb(anchor.line().colour());
            int style = EntityUIComponent.getAssetMap().getIndex(anchor.line().style() + suffix);
            if (style < 0) continue;
            tracker.queueUpdate(anchor.ref(), new UIComponentsUpdate(new int[]{style}));
            tracker.queueUpdate(anchor.ref(), new CombatTextUpdate(0f, anchor.line().text(), new Color(rgb[0], rgb[1], rgb[2])));
            sent.put(anchor.ref(), now);
        }
    }
}

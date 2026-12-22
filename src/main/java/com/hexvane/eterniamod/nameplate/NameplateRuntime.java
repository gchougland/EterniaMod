package com.hexvane.eterniamod.nameplate;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.collections.TitleColors;
import com.hexvane.eterniamod.domain.GuildBanner;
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
import com.hypixel.hytale.protocol.EntityPart;
import com.hypixel.hytale.protocol.MovementControllerType;
import com.hypixel.hytale.server.core.asset.type.model.config.Model;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAsset;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelParticle;
import com.hypixel.hytale.server.core.asset.type.particle.config.ParticleSystem;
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
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Players' nameplates: the rank badge and guild sigil as pictures, the name and the title line in the game's own
 * nameplate text (see {@link NameplatePlan}).
 *
 * <p>Each player carries two invisible anchors riding on them. The name anchor has the name as its nameplate and the
 * pictures as particles on its model; the title anchor has the title line as its nameplate. The pictures ship with the
 * mod, so nothing new is ever sent to clients at runtime. The engine sends an anchor's model and nameplate to everyone
 * who can see it, and {@link AnchorFilter} hides it from its own wearer and from anyone who can't see the wearer. When a
 * plate changes, its anchor is replaced. Everything here reads memory only: titles from the collection renderer, banners
 * from the guild rows kept in memory.
 */
public final class NameplateRuntime {
    static final String ANCHOR_MODEL = "Eternia_Nameplate_Anchor";
    /** Height of the name anchor above the wearer's feet. Calibrated in game. */
    static final float NAME_ANCHOR = 2.12f;
    /** Height of the title line's anchor below the name's. Calibrated in game. */
    static final float LINE_GAP = 0.22f;
    /** How far above an anchor the client draws the middle of its nameplate letters. Measured from Gibson's
     * screenshot of 2026-12-22 (326 pixels to a block): the badge sat 0.12 below the name instead of 0.20 above it. */
    static final float TEXT_LIFT = 0.44f;
    private static final long CHECK_MILLIS = 400;

    enum Kind { NAME, TITLE }

    private record Wearer(World world, UUID player) {}
    private record Anchor(Kind kind, NameplatePlan.Plate plate, Ref<EntityStore> ref) {}
    private record Shown(Ref<EntityStore> wearer, NameplatePlan.Plate plate, List<Anchor> anchors) {}
    private record PlateOwner(Ref<EntityStore> wearer) implements Component<EntityStore> {
        @Override public PlateOwner clone() { return this; }
    }

    private static final Map<Wearer, Shown> SHOWN = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> CHECKED = new ConcurrentHashMap<>();
    private static ComponentType<EntityStore, PlateOwner> ownerType;

    private NameplateRuntime() {}

    public static void register(EterniaModPlugin plugin) {
        ownerType = plugin.getEntityStoreRegistry().registerComponent(PlateOwner.class, () -> {
            throw new UnsupportedOperationException("A nameplate must have a wearer");
        });
        plugin.getEntityStoreRegistry().registerSystem(new Tick());
        plugin.getEntityStoreRegistry().registerSystem(new AnchorFilter());
        plugin.getEventRegistry().registerGlobal(RemovedPlayerFromWorldEvent.class, event -> {
            var player = event.getHolder().getComponent(PlayerRef.getComponentType());
            if (player != null) remove(event.getWorld(), player.getUuid());
        });
        plugin.getEventRegistry().registerGlobal(PlayerDisconnectEvent.class, event -> CHECKED.remove(event.getPlayerRef().getUuid()));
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
     * The engine asks this before the tick's visible set is built, so "can see the wearer" means saw them last tick,
     * and a plate follows its wearer in and out of view one tick later.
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
        @Nonnull @Override public Query<EntityStore> getQuery() { return ownerType; }

        @Override
        public boolean appliesTo(@Nonnull ArchetypeChunk<EntityStore> viewerChunk, int viewerIndex, @Nonnull CommandBuffer<EntityStore> commands) {
            return viewerChunk.getComponent(viewerIndex, EntityTrackerSystems.EntityViewer.getComponentType()) != null;
        }

        @Override
        public boolean isHidden(@Nonnull ArchetypeChunk<EntityStore> viewerChunk, int viewerIndex,
                                @Nonnull Ref<EntityStore> target, @Nonnull CommandBuffer<EntityStore> commands) {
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
        try { world.execute(() -> { if (world.isInThread()) despawn(world.getEntityStore().getStore(), shown.anchors()); }); } catch (RuntimeException closing) { /* The world is stopping. */ }
    }

    private static void despawn(Store<EntityStore> store, List<Anchor> anchors) {
        for (var anchor : anchors) if (anchor.ref().isValid() && anchor.ref().getStore() == store) store.removeEntity(anchor.ref(), RemoveReason.REMOVE);
    }

    /** About twice a second per player: keep their anchors right and the game's own nameplate on them empty. */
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
            world.execute(() -> { if (world.isInThread() && ref.isValid()) step(plugin, ref, store, world, player); });
        }
    }

    private static void step(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, World world, PlayerRef player) {
        UUID id = player.getUuid();
        var collections = plugin.getCollectionRuntime();
        var look = collections == null ? null : collections.look(id);
        GuildBanner banner = plugin.getServices().guilds().cachedBanner(id);
        var plate = look == null
            ? NameplatePlan.of(player.getUsername(), null, "", null, "", TitleColors.get(), banner, PlateIndex.get())
            : NameplatePlan.of(player.getUsername(), look.rank(), look.prefixId(), look.prefix(), look.suffixId(), look.suffix(), TitleColors.get(), banner, PlateIndex.get());
        var key = new Wearer(world, id);
        var shown = SHOWN.get(key);
        if (shown != null && !shown.wearer().equals(ref)) { despawn(store, shown.anchors()); shown = null; }
        var next = reconcile(ref, store, shown == null ? new Shown(ref, plate, List.of()) : shown, plate);
        if (next != null) {
            SHOWN.put(key, next);
            hideGameNameplate(ref, store);
        }
    }

    /** The game sets the plain nameplate from the display name whenever it changes, so it is emptied again each check. */
    private static void hideGameNameplate(Ref<EntityStore> ref, Store<EntityStore> store) {
        var nameplate = store.getComponent(ref, Nameplate.getComponentType());
        if (nameplate != null && !nameplate.getText().isEmpty()) nameplate.setText("");
    }

    /** The anchors a plate needs: always the name, and the title line when there is one. */
    static List<Kind> kinds(NameplatePlan.Plate plate) {
        return plate.titleLine().isEmpty() ? List.of(Kind.NAME) : List.of(Kind.NAME, Kind.TITLE);
    }

    /** Whether an anchor built for {@code old} still shows {@code plate} correctly. */
    static boolean same(Kind kind, NameplatePlan.Plate old, NameplatePlan.Plate plate) {
        return kind == Kind.NAME
            ? old.name().equals(plate.name()) && java.util.Objects.equals(old.badge(), plate.badge()) && java.util.Objects.equals(old.sigil(), plate.sigil())
            : old.titleLine().equals(plate.titleLine()) && old.titleColour().equals(plate.titleColour());
    }

    /** Brings a player's anchors in line with {@code plate}, replacing only anchors that changed. Null when the anchor model is missing. */
    @Nullable
    private static Shown reconcile(Ref<EntityStore> player, Store<EntityStore> store, Shown shown, NameplatePlan.Plate plate) {
        var asset = ModelAsset.getAssetMap().getAsset(ANCHOR_MODEL);
        var transform = store.getComponent(player, TransformComponent.getComponentType());
        if (asset == null || transform == null) return null;
        var wanted = kinds(plate);
        var kept = new ArrayList<Anchor>();
        var at = transform.getPosition();
        for (var anchor : shown.anchors()) {
            if (wanted.contains(anchor.kind()) && same(anchor.kind(), anchor.plate(), plate) && attached(store, player, anchor)) {
                store.getComponent(anchor.ref(), TransformComponent.getComponentType()).getPosition().set(at.x, at.y + height(anchor.kind()), at.z);
                kept.add(new Anchor(anchor.kind(), plate, anchor.ref()));
                continue;
            }
            if (anchor.ref().isValid() && anchor.ref().getStore() == store) store.removeEntity(anchor.ref(), RemoveReason.REMOVE);
        }
        for (var kind : wanted) {
            if (kept.stream().anyMatch(anchor -> anchor.kind() == kind)) continue;
            var ref = spawn(player, store, asset, at, kind, plate);
            if (ref != null) kept.add(new Anchor(kind, plate, ref));
        }
        return new Shown(player, plate, List.copyOf(kept));
    }

    private static boolean attached(Store<EntityStore> store, Ref<EntityStore> wearer, Anchor anchor) {
        if (!anchor.ref().isValid()) return false;
        var mount = store.getComponent(anchor.ref(), MountedComponent.getComponentType());
        return mount != null && wearer.equals(mount.getMountedToEntity());
    }

    static float height(Kind kind) { return kind == Kind.NAME ? NAME_ANCHOR : NAME_ANCHOR - LINE_GAP; }

    /** Each anchor rides the player on its own seat: since Update 8 a second rider on a taken seat is thrown off. */
    private static int seat(Kind kind) { return kind == Kind.NAME ? 1 : 3; }

    /** The anchor model with this plate's pictures attached as particles. */
    static Model model(ModelAsset asset, Kind kind, NameplatePlan.Plate plate) {
        var base = Model.createScaledModel(asset, 1f);
        if (kind != Kind.NAME) return base;
        var pieces = NameplatePlan.pieces(plate, PlateIndex.get());
        var particles = new ArrayList<ModelParticle>();
        for (var piece : pieces) {
            if (ParticleSystem.getAssetMap().getAsset(piece.systemId()) == null) continue;
            Color tint = null;
            if (piece.tint() != null) {
                byte[] rgb = NameplatePlan.rgb(piece.tint());
                tint = new Color(rgb[0], rgb[1], rgb[2]);
            }
            particles.add(new ModelParticle(piece.systemId(), EntityPart.Self, null, tint, 1f,
                new Vector3f(0, TEXT_LIFT + piece.y(), 0), null, false, true));
        }
        return new Model(base.getModelAssetId(), base.getScale(), base.getRandomAttachmentIds(), base.getAttachments(), base.getBoundingBox(),
            base.getModel(), base.getTexture(), base.getGradientSet(), base.getGradientId(), base.getEyeHeight(), base.getCrouchOffset(),
            base.getSittingOffset(), base.getSleepingOffset(), base.getAnimationSetMap(), base.getCamera(), base.getLight(),
            particles.toArray(ModelParticle[]::new), base.getTrails(), base.getBlockCollisionEffects(), base.getPhysicsValues(),
            base.getDetailBoxes(), base.getPhobia(), base.getPhobiaModelAssetId());
    }

    /** The game's nameplate for an anchor: the name in the client's own colour, or the title line in the title's. */
    static Nameplate nameplate(Kind kind, NameplatePlan.Plate plate) {
        if (kind == Kind.NAME) return new Nameplate(plate.name());
        var nameplate = new Nameplate(plate.titleLine());
        byte[] rgb = NameplatePlan.rgb(plate.titleColour());
        nameplate.setColor(new Color(rgb[0], rgb[1], rgb[2]));
        return nameplate;
    }

    @Nullable
    private static Ref<EntityStore> spawn(Ref<EntityStore> player, Store<EntityStore> store, ModelAsset asset, Vector3d at, Kind kind, NameplatePlan.Plate plate) {
        float height = height(kind);
        var holder = EntityStore.REGISTRY.newHolder();
        holder.addComponent(ownerType, new PlateOwner(player));
        holder.ensureComponent(Intangible.getComponentType());
        holder.addComponent(NetworkId.getComponentType(), new NetworkId(store.getExternalData().takeNextNetworkId()));
        holder.addComponent(EntityStore.REGISTRY.getNonSerializedComponentType(), NonSerialized.get());
        holder.addComponent(TransformComponent.getComponentType(), new TransformComponent(new Vector3d(at.x, at.y + height, at.z), new Rotation3f()));
        holder.addComponent(HeadRotation.getComponentType(), new HeadRotation(new Rotation3f()));
        holder.addComponent(ModelComponent.getComponentType(), new ModelComponent(model(asset, kind, plate)));
        holder.addComponent(Nameplate.getComponentType(), nameplate(kind, plate));
        holder.addComponent(MountedComponent.getComponentType(), MountedComponent.forEntity(player, seat(kind), null, new Vector3f(0, height, 0), MovementControllerType.Minecart));
        return store.addEntity(holder, AddReason.SPAWN);
    }

    // ---- preview for staff ----------------------------------------------------------------------------------------

    /**
     * Nobody sees their own plate, so staff can stand a copy of themselves three blocks ahead wearing it for a minute.
     * With {@code sample} it wears a full plate (Founder badge, a guild sigil, a title line) whatever they wear. Runs
     * on the world thread from memory only.
     */
    public static String preview(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, World world, PlayerRef player, boolean sample) {
        var transform = store.getComponent(ref, TransformComponent.getComponentType());
        var model = store.getComponent(ref, ModelComponent.getComponentType());
        var asset = ModelAsset.getAssetMap().getAsset(ANCHOR_MODEL);
        if (transform == null || model == null || asset == null) return "Your plate can't be shown here.";
        NameplatePlan.Plate plate;
        if (sample) {
            plate = NameplatePlan.of(player.getUsername(), "eternia:title/rank_founder", "Founder", "eternia:title/of_the_hearth", "of the Hearth",
                TitleColors.get(), new GuildBanner("crimson", "chevron", "cream", "swords", "gold"), PlateIndex.get());
        } else {
            var look = plugin.getCollectionRuntime() == null ? null : plugin.getCollectionRuntime().look(player.getUuid());
            plate = NameplatePlan.of(player.getUsername(), look == null ? null : look.rank(), look == null ? null : look.prefixId(), look == null ? "" : look.prefix(),
                look == null ? null : look.suffixId(), look == null ? "" : look.suffix(), TitleColors.get(),
                plugin.getServices().guilds().cachedBanner(player.getUuid()), PlateIndex.get());
        }
        double yaw = transform.getRotation().yaw();
        var at = new Vector3d(transform.getPosition()).add(-Math.sin(yaw) * 3, 0, -Math.cos(yaw) * 3);
        var holder = EntityStore.REGISTRY.newHolder();
        holder.ensureComponent(Intangible.getComponentType());
        holder.addComponent(NetworkId.getComponentType(), new NetworkId(store.getExternalData().takeNextNetworkId()));
        holder.addComponent(EntityStore.REGISTRY.getNonSerializedComponentType(), NonSerialized.get());
        holder.addComponent(TransformComponent.getComponentType(), new TransformComponent(at, new Rotation3f(0, (float) yaw + (float) Math.PI, 0)));
        holder.addComponent(HeadRotation.getComponentType(), new HeadRotation(new Rotation3f(0, (float) yaw + (float) Math.PI, 0)));
        holder.addComponent(ModelComponent.getComponentType(), new ModelComponent(model.getModel()));
        var standIn = store.addEntity(holder, AddReason.SPAWN);
        if (standIn == null) return "Your plate can't be shown here.";
        var shown = reconcile(standIn, store, new Shown(standIn, plate, List.of()), plate);
        java.util.concurrent.CompletableFuture.delayedExecutor(60, java.util.concurrent.TimeUnit.SECONDS, world).execute(() -> {
            if (shown != null) despawn(store, shown.anchors());
            if (standIn.isValid()) store.removeEntity(standIn, RemoveReason.REMOVE);
        });
        return "A copy of you wearing " + (sample ? "a sample plate" : "your plate") + " stands three blocks ahead for one minute.";
    }

    // ---- checks on a disposable server ---------------------------------------------------------------------------

    /** Exercises real anchors, models, nameplates and visibility on the disposable server's world thread. */
    public static void nativeAnchorSmoke(World world) {
        var store = world.getEntityStore().getStore();
        var holder = EntityStore.REGISTRY.newHolder();
        holder.addComponent(TransformComponent.getComponentType(), new TransformComponent(new Vector3d(12, 8, 12), new Rotation3f()));
        var wearer = store.addEntity(holder, AddReason.SPAWN);
        var index = PlateIndex.get();
        if (index.badges().size() != 10 || index.buckets().isEmpty()) throw new IllegalStateException("Nameplate pictures are missing from the pack");
        var banner = new GuildBanner("crimson", "chevron", "cream", "swords", "gold");
        var full = NameplatePlan.of("xxMinotaurxx", "eternia:title/rank_founder", "Founder", "eternia:title/of_the_hearth", "of the Hearth",
            TitleColors.get(), banner, index);
        var plain = NameplatePlan.of("xxMinotaurxx", null, "", null, "", TitleColors.get(), null, index);
        Shown shown = new Shown(wearer, plain, List.of());
        try {
            for (var piece : NameplatePlan.pieces(full, index))
                if (ParticleSystem.getAssetMap().getAsset(piece.systemId()) == null) throw new IllegalStateException("Missing nameplate effect " + piece.systemId());
            shown = reconcile(wearer, store, shown, full);
            if (shown == null || shown.anchors().size() != 2) throw new IllegalStateException("A full plate needs a name and a title anchor");
            var name = anchor(shown, Kind.NAME);
            var title = anchor(shown, Kind.TITLE);
            var collisionQuery = new com.hypixel.hytale.server.core.modules.collision.TangiableEntitySpatialSystem(
                com.hypixel.hytale.server.core.modules.collision.CollisionModule.get().getTangibleEntitySpatialResourceType()).getQuery();
            for (var ref : List.of(name, title))
                if (store.getComponent(ref, Intangible.getComponentType()) == null || collisionQuery.test(store.getArchetype(ref)))
                    throw new IllegalStateException("Nameplate can intercept projectiles");
            if (!"xxMinotaurxx".equals(store.getComponent(name, Nameplate.getComponentType()).getText())
                || store.getComponent(name, Nameplate.getComponentType()).getColor() != null)
                throw new IllegalStateException("The name anchor lost the name");
            var line = store.getComponent(title, Nameplate.getComponentType());
            if (!"Founder of the Hearth".equals(line.getText()) || line.getColor() == null) throw new IllegalStateException("The title line is wrong: " + line.getText());
            var particles = store.getComponent(name, ModelComponent.getComponentType()).getModel().getParticles();
            if (particles.length != 6 || !"Eternia_Badge_Founder".equals(particles[0].getSystemId()))
                throw new IllegalStateException("The badge and sigil did not attach: " + particles.length);
            verifyVisibility(store, wearer, name);
            var moved = new Vector3d(96, 18, 85);
            store.getComponent(wearer, TransformComponent.getComponentType()).setPosition(moved);
            shown = reconcile(wearer, store, shown, full);
            if (!store.getComponent(name, TransformComponent.getComponentType()).getPosition().equals(moved.x, moved.y + NAME_ANCHOR, moved.z))
                throw new IllegalStateException("Nameplate stayed at its original position");
            store.removeComponent(title, MountedComponent.getComponentType());
            shown = reconcile(wearer, store, shown, full);
            if (title.isValid() || !anchor(shown, Kind.TITLE).isValid() || !name.isValid()) throw new IllegalStateException("A loose title anchor was not replaced alone");
            var oldTitle = anchor(shown, Kind.TITLE);
            shown = reconcile(wearer, store, shown, plain);
            if (shown.anchors().size() != 1 || oldTitle.isValid() || name.isValid()) throw new IllegalStateException("Taking titles off left old anchors");
            if (store.getComponent(anchor(shown, Kind.NAME), ModelComponent.getComponentType()).getModel().getParticles().length != 0)
                throw new IllegalStateException("A plain plate kept pictures");
        } finally {
            if (shown != null) despawn(store, shown.anchors());
            store.removeEntity(wearer, RemoveReason.REMOVE);
        }
    }

    private static Ref<EntityStore> anchor(Shown shown, Kind kind) {
        return shown.anchors().stream().filter(a -> a.kind() == kind).findFirst().orElseThrow().ref();
    }

    private static void verifyVisibility(Store<EntityStore> store, Ref<EntityStore> wearer, Ref<EntityStore> anchor) {
        var tracker = new EntityTrackerSystems.EntityViewer(64, new com.hypixel.hytale.server.core.receiver.IPacketReceiver() {
            public void write(com.hypixel.hytale.protocol.ToClientPacket packet) { throw new AssertionError("Unexpected direct send"); }
            public void writeNoCache(com.hypixel.hytale.protocol.ToClientPacket packet) { throw new AssertionError("Unexpected direct send"); }
        });
        tracker.visible.add(anchor);
        filterVisibleAnchors(store, anchor, tracker);
        if (tracker.visible.contains(anchor)) throw new IllegalStateException("Hidden wearer left a visible anchor");
        tracker.visible.add(wearer);
        tracker.visible.add(anchor);
        filterVisibleAnchors(store, anchor, tracker);
        if (!tracker.visible.contains(anchor)) throw new IllegalStateException("Visible wearer's anchor was hidden");
        filterVisibleAnchors(store, wearer, tracker);
        if (tracker.visible.contains(anchor)) throw new IllegalStateException("Wearer saw their own anchor");
    }
}

package com.hexvane.eterniamod.hexmap;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.boundary.HexBorderPlanner;
import com.hexvane.eterniamod.boundary.HexViewers;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.hexplots.HexLandEvents;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.wildland.WildLandIndex;
import com.hexvane.eterniamod.wildland.WildProtection;
import com.hexvane.eterniamod.production.PlotRoles;
import com.hexvane.eterniamod.production.ProductionRuntime;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.NetworkChannel;
import com.hypixel.hytale.protocol.packets.worldmap.MapChunk;
import com.hypixel.hytale.protocol.packets.worldmap.MapImage;
import com.hypixel.hytale.protocol.packets.worldmap.UpdateWorldMap;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.universe.world.worldmap.WorldMapManager;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Paints hex plots onto each player's own world map: borders and a soft fill in the shared palette (mine, my guild,
 * other players, other guilds) and a faint stone tint on street cells. Ported from Aetherhaven's town border overlay.
 *
 * <ul>
 *   <li>Per player: tiles are painted for one viewer and sent only to that player; the shared map cache is never
 *       touched, so other players and the engine keep the plain tiles.</li>
 *   <li>Only tiles the client already has (read from the engine's map tracker), nearest first, at most
 *       {@link #MAX_TILES_PER_PLAYER_PER_TICK} per player and pass, and the whole world pass stops after
 *       {@link #MAX_TICK_BUDGET_NS} (the next pass continues with the next player). New tiles go before repeats.</li>
 *   <li>Drawn on a worker, never on the world thread, once for all viewers who see a tile the same way. A pass runs
 *       every {@link #TICK_MS} ms, and every {@link #BEAT_MS} ms while someone still waits for tiles.</li>
 *   <li>Cached: the viewer independent layout per tile and the painted tile per player are reused until
 *       {@link HexLandEvents} touches the tile, the engine regenerates the tile, or the viewer's guild changes.</li>
 *   <li>Restored: a tile whose plots are gone, or a world that stops being a hex world, gets the plain tile back.</li>
 * </ul>
 */
public final class HexMapOverlayService implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(HexMapOverlayService.class.getName());
    public static final long BEAT_MS = 250L, TICK_MS = 3 * BEAT_MS;
    public static final int MAX_TILES_PER_PLAYER_PER_TICK = 32;
    /** Repeats of tiles the client already has, per player and pass. */
    static final int MAX_RESENDS_PER_TICK = 4;
    /** Tiles waiting to be drawn for one world, and how long the worker draws before the next pass sends them. */
    static final int MAX_WAITING_PAINTS = 256;
    /** How often pictures nobody has any more are dropped. */
    private static final long PRUNE_NS = 10_000_000_000L;
    static final long PAINT_SLICE_NS = 200_000_000L;
    private static final com.hexvane.eterniamod.runtime.WorkerPools.Key<java.util.concurrent.ExecutorService> PAINTER =
        new com.hexvane.eterniamod.runtime.WorkerPools.Key<>("Map painting", () -> java.util.concurrent.Executors.newSingleThreadExecutor(
            r -> Thread.ofPlatform().daemon().name("eternia-map-painter").unstarted(r)));
    public static final long MAX_TICK_BUDGET_NS = 6_000_000L;
    /**
     * A painted tile is sent once more this long after it was painted, then every {@link #RESEND_MS}. The engine can
     * send its plain copy of a tile after ours without the cached image changing (a reload served from its cache), and
     * nothing tells us when it does. {@link #keepPainted} stops that; the repeats are only a slow safety net.
     */
    public static final long CONFIRM_MS = 3_000L, RESEND_MS = 600_000L;
    private static final int MAX_STREET_TILES = 4096;

    private final EterniaModPlugin plugin;
    private final Map<String, WorldState> worlds = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerState> players = new ConcurrentHashMap<>();
    private final Runnable stopListening;
    private volatile com.hypixel.hytale.server.core.io.adapter.PacketFilter mapFilter;
    private volatile ScheduledFuture<?> task;
    private volatile boolean closed;

    /** Live numbers for the notes and the admin log. */
    public record Stats(long tilesPainted, long tilesSent, long tilesRestored, long worstPassNanos) {}
    private long tilesPainted, tilesSent, tilesRestored, worstPassNanos;

    public HexMapOverlayService(EterniaModPlugin plugin) {
        this.plugin = plugin;
        this.stopListening = HexLandEvents.listen(change -> {
            WorldState state = worlds.get(change.world());
            if (state != null) state.stamps.apply(change, HexLand.lattice(change.world()).orElse(null));
        });
    }

    public void start() {
        mapFilter = com.hypixel.hytale.server.core.io.adapter.PacketAdapters.registerOutbound(
            (com.hypixel.hytale.server.core.io.adapter.PlayerPacketFilter) this::keepPainted);
        task = com.hexvane.eterniamod.runtime.PluginTasks.scheduleAtFixedRate(this::schedule, BEAT_MS, BEAT_MS, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        closed = true;
        ScheduledFuture<?> running = task;
        if (running != null) running.cancel(false);
        var filter = mapFilter;
        if (filter != null) { mapFilter = null; com.hypixel.hytale.server.core.io.adapter.PacketAdapters.deregisterOutbound(filter); }
        stopListening.run();
        worlds.clear();
        players.clear();
    }

    public synchronized Stats stats() { return new Stats(tilesPainted, tilesSent, tilesRestored, worstPassNanos); }

    public void forgetPlayer(UUID player) { players.remove(player); TRACED.remove(player); }

    /** Players whose map passes are written to the server log, until the given time (ms). For finding a bad tile. */
    private static final Map<UUID, Long> TRACED = new ConcurrentHashMap<>();
    static final long TRACE_MS = 180_000L, TRACE_EVERY_MS = 2_000L;

    /** Turns the map trace on or off for one player; returns true when it is now on. */
    public static boolean toggleTrace(UUID player) {
        if (TRACED.remove(player) != null) return false;
        TRACED.put(player, System.currentTimeMillis() + TRACE_MS);
        return true;
    }

    private static boolean traced(UUID player) {
        Long until = TRACED.get(player);
        if (until == null) return false;
        if (System.currentTimeMillis() < until) return true;
        TRACED.remove(player);
        return false;
    }

    /**
     * Runs on whatever thread sends a map update (the engine's map thread for its own tiles). When the engine sends a
     * tile this player sees painted, its plain copy would replace ours on the client: the same cached image is swapped
     * for our painted one here, and a newly rendered image is let through and marked for a repaint on the next pass.
     */
    private boolean keepPainted(PlayerRef viewer, com.hypixel.hytale.protocol.Packet packet) {
        if (viewer == null) return false;
        PlayerState ps = players.get(viewer.getUuid());
        if (ps == null) return false;
        if (packet instanceof com.hypixel.hytale.protocol.packets.worldmap.ClearWorldMap) { ps.trace.clears.incrementAndGet(); return false; }
        if (!(packet instanceof UpdateWorldMap update) || update.chunks == null) return false;
        ps.intercept(update.chunks);
        return false;
    }

    private int beat;

    private void schedule() {
        if (closed) return;
        boolean everyone = ++beat % 3 == 0;
        try {
            for (World world : Universe.get().getWorlds().values()) {
                if (!world.isAlive()) { worlds.remove(world.getName()); continue; }
                String name = world.getName();
                var known = worlds.get(name);
                if (!everyone && (known == null || !known.behind)) continue;
                if (HexLand.isHexWorld(name) || WildLandIndex.mapView(name) != null && WildProtection.covered(plugin,world) || worlds.containsKey(name)) world.execute(() -> tick(world));
            }
        } catch (RuntimeException failure) {
            LOG.log(Level.WARNING, "Hex map overlay pass failed", failure);
        }
    }

    // ---- per world --------------------------------------------------------------------------------------------

    static final class WorldState {
        final HexMapLandStamps stamps = new HexMapLandStamps();
        final Map<HexCoord, Integer> slots = new HashMap<>();
        final List<Set<HexCoord>> regions = new ArrayList<>();
        final Map<UUID, String> roleText = new HashMap<>();
        final Map<HexCoord, PlotRoles.Role> markers = new HashMap<>();
        final List<UUID> slotPlots = new ArrayList<>();
        final Long2ObjectOpenHashMap<CachedGeometry> geometry = new Long2ObjectOpenHashMap<>();
        HexLandView view;
        LongOpenHashSet candidates = new LongOpenHashSet();
        int cursor;
        /** Plot names on the map, rebuilt when the land or the known names change. */
        List<HexMapLabels.Spec> labels = List.of();
        final Map<HexCoord, Integer> labelSlots = new HashMap<>();
        final HexMapLabels.Placements placements = new HexMapLabels.Placements();
        /** Held while a tile is drawn and while the land, names or markers change. Fair, so the world thread waits for one tile at most. */
        final java.util.concurrent.locks.ReentrantLock drawing = new java.util.concurrent.locks.ReentrantLock(true);
        /** Finished tiles by chunk index, one image for each way viewers see the tile. */
        final Map<Long, SharedTile> shared = new ConcurrentHashMap<>();
        final java.util.concurrent.ConcurrentLinkedQueue<PaintRequest> waiting = new java.util.concurrent.ConcurrentLinkedQueue<>();
        final Set<PaintKey> asked = ConcurrentHashMap.newKeySet();
        final java.util.concurrent.atomic.AtomicBoolean painting = new java.util.concurrent.atomic.AtomicBoolean();
        /** Someone still waits for tiles: the next beat serves this world again. */
        volatile boolean behind;
        long prunedAt = System.nanoTime();
        /** The plots on each tile, by chunk index. */
        Long2ObjectOpenHashMap<List<HexLandView.PlotInfo>> tilePlots = new Long2ObjectOpenHashMap<>();
        /** What names and markers are drawn now, kept across land changes so only tiles that differ are drawn again. */
        private Set<LabelArea> labelAreas = Set.of();
        private Set<TownArea> townAreas = Set.of();
        private final Map<UUID, String> drawnRoles = new HashMap<>();
        long viewChanges;
        String labelSignature = "";
        /** Portal town names, centred just north of each town's portal and allowed anywhere on its plaza. */
        List<HexMapLabels.Spec> townLabels = List.of();
        List<com.hexvane.eterniamod.housing.PlotRect> townPlazas = List.of();
        final Set<UUID> askedNames = new HashSet<>();

        /** Land for a portal town's label: its plaza, keyed below every plot and street key. */
        int townKeyAt(int x, int z) {
            for (int i = 0; i < townPlazas.size(); i++) if (townPlazas.get(i).contains(x, z)) return -100 - i;
            return HexMapPainter.NONE;
        }

        private record LabelArea(String name, Set<HexCoord> cells) {}
        private record TownArea(String name, int x, int z, com.hexvane.eterniamod.housing.PlotRect plaza) {}

        /** Marks the tiles under every plot and street that differs between two views of the same grid. */
        private void touchChanges(HexLandView before, HexLandView next) {
            var lattice = next.lattice();
            for (var plot : before.plots().values()) {
                var now = next.plots().get(plot.plotId());
                if (plot.equals(now)) continue;
                stamps.touch(plot.cells().cells(), lattice);
                if (now != null) stamps.touch(now.cells().cells(), lattice);
            }
            for (var plot : next.plots().values()) if (!before.plots().containsKey(plot.plotId())) stamps.touch(plot.cells().cells(), lattice);
            for (HexCoord cell : before.streetCells()) if (!next.streetCells().contains(cell)) stamps.touch(List.of(cell), lattice);
            for (HexCoord cell : next.streetCells()) if (!before.streetCells().contains(cell)) stamps.touch(List.of(cell), lattice);
        }

        void setView(HexLandView next) {
            if (view != null && view.lattice().equals(next.lattice())) touchChanges(view, next);
            view = next;
            tilePlots = new Long2ObjectOpenHashMap<>();
            for (var plot : next.plots().values()) {
                var tiles = new LongOpenHashSet();
                for (HexCoord cell : plot.cells().cells()) addTiles(tiles, next.lattice().bounds(cell), 2);
                for (long index : tiles) tilePlots.computeIfAbsent(index, i -> new ArrayList<>()).add(plot);
            }
            // Always in the same order: a finished picture is found again by the look of these plots.
            for (var plots : tilePlots.values()) plots.sort(java.util.Comparator.comparing(HexLandView.PlotInfo::plotId));
            viewChanges++;
            slots.clear();
            regions.clear();
            slotPlots.clear();
            geometry.clear();
            placements.clear();
            roleText.clear();
            markers.clear();
            labelSignature = null;
            labels = List.of();
            for (var plot : next.plots().values()) {
                for (var seed : plot.cells().cells()) {
                    if (slots.containsKey(seed)) continue;
                    int slot = regions.size();
                    var cells = new HashSet<HexCoord>();
                    var queue = new java.util.ArrayDeque<HexCoord>();
                    queue.add(seed);
                    slots.put(seed, slot);
                    while (!queue.isEmpty()) {
                        var cell = queue.removeFirst();
                        cells.add(cell);
                        for (var neighbor : cell.neighbors()) {
                            if (slots.containsKey(neighbor)) continue;
                            var other = next.plotAt(neighbor);
                            if (other == null || !(plot.plotId().equals(other.plotId()) ||
                                plot.ownerId() != null && plot.ownerId().equals(other.ownerId()) &&
                                plot.ownerKind() == other.ownerKind() && Objects.equals(plot.guildId(), other.guildId()))) continue;
                            slots.put(neighbor, slot);
                            queue.add(neighbor);
                        }
                    }
                    slotPlots.add(plot.plotId());
                    regions.add(cells);
                }
            }
        }

        void refreshRoles(java.util.function.Function<UUID, String> savedRoles) {
            for (var plot : view.plots().values()) {
                String saved = savedRoles.apply(plot.plotId());
                if (Objects.equals(roleText.put(plot.plotId(), saved), saved)) continue;
                int max = com.hexvane.eterniamod.hexplots.PlotRules.current().tier(plot.ownerKind() == HexLandView.OwnerKind.GUILD).productionMax();
                markers.putAll(PlotRoles.resolve(plot.cells(), saved, Set.of(), null, max).all());
                if (!Objects.equals(drawnRoles.put(plot.plotId(), saved), saved)) stamps.touch(plot.cells().cells(), view.lattice());
            }
        }

        void refreshAdventureLabels() {
            refreshLabels(List.of(), plot -> {
                var land = WildLandIndex.byId(plot.plotId());
                return land == null ? null : land.ownerName();
            });
        }

        void refreshLabels(List<com.hexvane.eterniamod.town.TownRoadNetwork.PortalTown> portalTowns) {
            refreshLabels(portalTowns, WorldState::ownerLabel);
        }

        static String ownerLabel(HexLandView.PlotInfo plot) {
            return HexLand.nameOf(plot.ownerKind() == HexLandView.OwnerKind.GUILD && plot.guildId() != null ? plot.guildId() : plot.ownerId());
        }

        void refreshLabels(List<com.hexvane.eterniamod.town.TownRoadNetwork.PortalTown> portalTowns,
                           java.util.function.Function<HexLandView.PlotInfo,String> ownerName) {
            StringBuilder signature = new StringBuilder();
            Map<UUID,String> names = new HashMap<>();
            for (var plot : view.plots().values()) {
                String name = ownerName.apply(plot);
                names.put(plot.plotId(),name);
                signature.append(plot.plotId()).append(':').append(name == null ? -1 : name.length()).append(':').append(name).append(';');
            }
            List<HexMapLabels.Spec> towns = new ArrayList<>();
            List<com.hexvane.eterniamod.housing.PlotRect> plazas = new ArrayList<>();
            for (var town : portalTowns) {
                towns.add(new HexMapLabels.Spec(-100 - plazas.size(), town.name(), town.centerX() + .5, town.centerZ() - 14.5));
                plazas.add(town.plaza());
                signature.append("town:").append(town.name()).append(':').append(town.centerX()).append(',').append(town.centerZ()).append(':').append(town.plaza()).append(';');
            }
            String sig = signature.toString();
            if (sig.equals(labelSignature)) return;
            List<HexMapLabels.Spec> next = new ArrayList<>();
            Set<LabelArea> areas = new HashSet<>();
            labelSlots.clear();
            for (var region : regions) {
                for (var seed : region) {
                    if (labelSlots.containsKey(seed)) continue;
                    String name = names.get(view.plotAt(seed).plotId());
                    if (name == null || name.isBlank()) continue;
                    int key = next.size();
                    var cells = new HashSet<HexCoord>();
                    var queue = new java.util.ArrayDeque<HexCoord>();
                    queue.add(seed);
                    labelSlots.put(seed,key);
                    while (!queue.isEmpty()) {
                        var cell = queue.removeFirst();
                        cells.add(cell);
                        for (var neighbor : cell.neighbors()) {
                            if (!region.contains(neighbor) || labelSlots.containsKey(neighbor)
                                || !name.equals(names.get(view.plotAt(neighbor).plotId()))) continue;
                            labelSlots.put(neighbor,key);
                            queue.add(neighbor);
                        }
                    }
                    next.add(new HexMapLabels.Spec(key,name,middle(cells)));
                    areas.add(new LabelArea(name, cells));
                }
            }
            placements.clear(); labelSignature = sig; labels = List.copyOf(next); townLabels = List.copyOf(towns); townPlazas = List.copyOf(plazas);
            Set<TownArea> townsNow = new HashSet<>();
            for (var town : portalTowns) townsNow.add(new TownArea(town.name(), town.centerX(), town.centerZ(), town.plaza()));
            // A name stays inside its own land, so only the land of names that came, went or moved is drawn again.
            for (var area : labelAreas) if (!areas.contains(area)) stamps.touch(area.cells(), view.lattice());
            for (var area : areas) if (!labelAreas.contains(area)) stamps.touch(area.cells(), view.lattice());
            for (var town : townAreas) if (!townsNow.contains(town)) stamps.touch(town.plaza());
            for (var town : townsNow) if (!townAreas.contains(town)) stamps.touch(town.plaza());
            labelAreas = areas; townAreas = townsNow;
        }

        /**
         * Spots to centre a plot's name on: the middle of its cells when that is inside the plot, every cell centre, and
         * the point between two side by side cells (the widest place in most shapes). The label painter picks the best.
         */
        private List<double[]> middle(Set<HexCoord> cells) {
            var lattice = view.lattice();
            List<double[]> out = new ArrayList<>();
            double sx = 0, sz = 0;
            for (HexCoord cell : cells) { sx += lattice.centerX(cell); sz += lattice.centerZ(cell); }
            double mx = sx / cells.size(), mz = sz / cells.size();
            if (cells.contains(lattice.cellAt((int) Math.floor(mx), (int) Math.floor(mz)))) out.add(new double[] {mx, mz});
            List<HexCoord> sorted = new ArrayList<>(cells);
            sorted.sort(java.util.Comparator.comparingInt(HexCoord::r).thenComparingInt(HexCoord::q));
            for (HexCoord cell : sorted) {
                out.add(new double[] {lattice.centerX(cell), lattice.centerZ(cell)});
                HexCoord east = new HexCoord(cell.q() + 1, cell.r());
                if (cells.contains(east)) out.add(new double[] {(lattice.centerX(cell) + lattice.centerX(east)) / 2, lattice.centerZ(cell)});
            }
            return out;
        }

        int keyAt(int x, int z) {
            HexCoord cell = view.lattice().cellAt(x, z);
            Integer slot = slots.get(cell);
            if (slot != null) return slot;
            return view.isStreet(cell) ? HexMapPainter.STREET : HexMapPainter.NONE;
        }

        int labelKeyAt(int x,int z) { return labelSlots.getOrDefault(view.lattice().cellAt(x,z), HexMapPainter.NONE); }
    }

    /** One finished tile: the plain image and land it was drawn from, and a picture per way of seeing it (empty: nothing drawn). */
    record SharedTile(MapImage base, long stamp, Map<String, java.util.Optional<MapImage>> looks) {}
    record PaintKey(long index, String look) {}
    record PaintRequest(PaintKey key, MapImage base, HexLandView.Viewer viewer) {}

    /** How a viewer sees a tile: their relation to each plot on it. Viewers with the same look share one picture. */
    static String look(WorldState state, long index, Map<UUID, Character> relations, HexLandView.Viewer viewer) {
        var plots = state.tilePlots.get(index);
        if (plots == null) return "";
        char[] look = new char[plots.size()];
        for (int i = 0; i < look.length; i++) {
            var plot = plots.get(i);
            look[i] = relations.computeIfAbsent(plot.plotId(), id -> (char) ('a' + HexBorderPlanner.relation(state.view, plot, viewer).ordinal()));
        }
        return new String(look);
    }

    /** Draws one waiting tile and shares it. Any thread. */
    static void paintShared(WorldState state, PaintRequest request) {
        long index = request.key().index();
        int cx = ChunkUtil.xOfChunkIndex(index), cz = ChunkUtil.zOfChunkIndex(index);
        state.drawing.lock();
        try {
            // The land may have changed since the request: this look would then belong to other plots.
            if (!look(state, index, new HashMap<>(), request.viewer()).equals(request.key().look())) return;
            long stamp = state.stamps.stamp(cx, cz);
            var image = java.util.Optional.ofNullable(paintTile(state, request.base(), cx, cz, stamp, request.viewer()));
            state.shared.compute(index, (i, old) -> {
                var tile = old != null && old.base() == request.base() && old.stamp() == stamp ? old : new SharedTile(request.base(), stamp, new ConcurrentHashMap<>());
                tile.looks().put(request.key().look(), image);
                return tile;
            });
        } finally {
            state.drawing.unlock();
            state.asked.remove(request.key());
        }
    }

    /** Hands waiting tiles to the worker. The next beat sends what is drawn and asks for more. */
    private void startPainting(WorldState state) {
        if (closed || state.waiting.isEmpty() || !state.painting.compareAndSet(false, true)) return;
        try {
            PAINTER.get().execute(() -> {
                try {
                    long until = System.nanoTime() + PAINT_SLICE_NS;
                    PaintRequest request;
                    while (!closed && System.nanoTime() < until && (request = state.waiting.poll()) != null) {
                        try { paintShared(state, request); state.behind = true; }
                        catch (RuntimeException failure) { LOG.log(Level.FINE, "A map tile could not be drawn", failure); }
                    }
                } finally {
                    state.painting.set(false);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopping) { state.painting.set(false); }
    }

    private record CachedGeometry(long stamp, int width, int height, HexMapPainter.Geometry geometry) {}

    private void tick(World world) {
        if (closed) return;
        long start = System.nanoTime();
        String name = world.getName();
        boolean adventure = WildProtection.covered(plugin,world);
        HexLandView view = adventure ? WildLandIndex.mapView(name) : HexLand.isHexWorld(name) ? HexLand.view(plugin, world).orElse(null) : null;
        if (view == null) {
            // Not (or no longer) a hex world: give everyone their plain map back.
            boolean restored = true;
            for (PlayerRef ref : world.getPlayerRefs()) restored &= restoreAll(world,ref);
            if (restored) worlds.remove(name);
            return;
        }
        WorldState state = worlds.computeIfAbsent(name, ignored -> new WorldState());
        state.drawing.lock();
        try { refreshState(world, state, view, adventure); }
        finally { state.drawing.unlock(); }
        List<PlayerRef> refs = new ArrayList<>(world.getPlayerRefs());
        Set<UUID> here = new HashSet<>();
        for (PlayerRef ref : refs) here.add(ref.getUuid());
        players.entrySet().removeIf(e -> e.getValue().world.equals(name) && !here.contains(e.getKey()));
        int count = refs.size();
        if (count == 0) { state.shared.clear(); state.waiting.clear(); state.asked.clear(); state.behind = false; return; }
        state.behind = false;
        int first = Math.floorMod(state.cursor, count);
        int seen = 0;
        while (seen < count && System.nanoTime() - start <= MAX_TICK_BUDGET_NS) {
            try {
                updatePlayer(world, state, refs.get((first + seen) % count), start + MAX_TICK_BUDGET_NS);
            } catch (RuntimeException failure) {
                LOG.log(Level.FINE, "Hex map overlay skipped a player", failure);
            }
            seen++;
        }
        // Everyone served: start one further along next time, so the same player is not always first in the queue.
        state.cursor = seen < count ? first + seen : first + 1;
        if (seen < count) state.behind = true;
        if (start - state.prunedAt > PRUNE_NS) { state.prunedAt = start; forgetUnseen(name, state); }
        startPainting(state);
        record(start);
    }

    /** Drops finished pictures no player in this world has on their map any more. */
    private void forgetUnseen(String name, WorldState state) {
        var seen = new LongOpenHashSet();
        for (var ps : players.values()) if (ps.world.equals(name)) seen.addAll(ps.tiles.keySet());
        state.shared.entrySet().removeIf(e -> !seen.contains(e.getKey().longValue()) && !waitingFor(state, e.getKey()));
    }

    private static boolean waitingFor(WorldState state, long index) {
        for (var key : state.asked) if (key.index() == index) return true;
        return false;
    }

    private void refreshState(World world, WorldState state, HexLandView view, boolean adventure) {
        String name = world.getName();
        if (state.view != view) {
            if (state.view != null && !state.view.lattice().equals(view.lattice())) state.stamps.apply(new HexLandEvents.Change(name, Set.of(), HexLandEvents.Cause.LATTICE), null);
            state.setView(view);
            state.candidates = candidateTiles(view);
            state.shared.keySet().removeIf(index -> !state.candidates.contains(index.longValue()));
            if (adventure) state.refreshAdventureLabels();
            else requestNames(world,state);
        }
        if (!adventure) {
            var production = ProductionRuntime.get();
            state.refreshRoles(id -> production == null ? "" : production.savedRoles(id));
            var names = plugin.getServices().housing().plotNamesNow();
            state.refreshLabels(com.hexvane.eterniamod.town.TownRoadNetwork.portalTownsIn(view.world()),
                plot -> names.containsKey(plot.plotId()) ? names.get(plot.plotId()) : WorldState.ownerLabel(plot));
        }
    }

    /** Loads owner names for the map labels off the world thread; labels appear on a later pass once they arrive. */
    private void requestNames(World world, WorldState state) {
        Set<UUID> ids = new HashSet<>();
        for (HexLandView.PlotInfo plot : state.view.plots().values()) {
            for (UUID id : new UUID[] {plot.ownerId(), plot.guildId()})
                if (id != null && HexLand.nameOf(id) == null && state.askedNames.add(id)) ids.add(id);
        }
        if (ids.isEmpty()) return;
        java.util.concurrent.CompletableFuture.runAsync(() -> HexLand.loadNames(plugin.getServices(), ids))
            .whenComplete((ok, failure) -> { if (failure != null) { LOG.log(Level.FINE, "Map label names did not load", failure); world.execute(() -> state.askedNames.removeAll(ids)); } });
    }

    private synchronized double takeWorstPassMs() { double ms = worstPassNanos / 1e6; worstPassNanos = 0; return ms; }

    private synchronized void record(long start) { worstPassNanos = Math.max(worstPassNanos, System.nanoTime() - start); }

    /** Map tiles under any plot, and under street cells (capped), as chunk indices. */
    static LongOpenHashSet candidateTiles(HexLandView view) {
        LongOpenHashSet out = new LongOpenHashSet();
        for (HexLandView.PlotInfo plot : view.plots().values()) addTiles(out, plot.cells().bounds(), 2);
        int streets = 0;
        for (HexCoord cell : view.streetCells()) {
            if (streets++ > MAX_STREET_TILES) break;
            addTiles(out, view.lattice().bounds(cell), 0);
        }
        return out;
    }

    private static void addTiles(LongSet out, PlotRect r, int margin) {
        int minX = Math.floorDiv(r.x() - margin, HexMapPixels.TILE_BLOCKS), maxX = Math.floorDiv(r.endX() + margin, HexMapPixels.TILE_BLOCKS);
        int minZ = Math.floorDiv(r.z() - margin, HexMapPixels.TILE_BLOCKS), maxZ = Math.floorDiv(r.endZ() + margin, HexMapPixels.TILE_BLOCKS);
        for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++) out.add(ChunkUtil.indexChunk(x, z));
    }

    // ---- per player -------------------------------------------------------------------------------------------

    static final class PlayerState {
        final String world;
        final Long2ObjectOpenHashMap<CachedTile> tiles = new Long2ObjectOpenHashMap<>();
        final LongOpenHashSet painted = new LongOpenHashSet();
        /** What the client was last sent for each painted tile: guarded by itself, read by {@link #intercept}. */
        private final Long2ObjectOpenHashMap<Shown> shown = new Long2ObjectOpenHashMap<>();
        /** Tiles the engine replaced with a new plain image since the last pass; guarded by {@link #shown}. */
        private final LongOpenHashSet dirty = new LongOpenHashSet();

        final Trace trace = new Trace();
        long nextTraceAt;
        /** This viewer's relation to each plot, for the view and viewer below. */
        final Map<UUID, Character> relations = new HashMap<>();
        HexLandView relationsView;
        int relationsKey;

        PlayerState(String world) { this.world = world; }

        void show(long index, MapImage base, MapImage painted) {
            synchronized (shown) { shown.put(index, new Shown(base, painted)); dirty.remove(index); }
        }

        void hide(long index) {
            synchronized (shown) { shown.remove(index); dirty.remove(index); }
        }

        /** Tiles no longer on the client (cleared or unloaded): nothing painted there to protect. */
        void forgetShownExcept(LongSet onClient) {
            synchronized (shown) { shown.keySet().removeIf(index -> !onClient.contains(index)); }
        }

        void redo(long index) {
            synchronized (shown) { dirty.add(index); }
        }

        long[] takeDirty() {
            synchronized (shown) { long[] out = dirty.toLongArray(); dirty.clear(); return out; }
        }

        void intercept(MapChunk[] chunks) {
            synchronized (shown) {
                if (shown.isEmpty()) return;
                // The engine fills each packet up to its frame limit; a painted tile may be a little larger.
                long size = com.hypixel.hytale.server.core.universe.world.WorldMapTracker.EMPTY_UPDATE_WORLD_MAP_SIZE;
                for (MapChunk chunk : chunks) if (chunk != null) size += chunk.computeSize();
                for (int i = 0; i < chunks.length; i++) {
                    MapChunk chunk = chunks[i];
                    if (chunk == null) continue;
                    long index = ChunkUtil.indexChunk(chunk.chunkX, chunk.chunkZ);
                    Shown s = shown.get(index);
                    if (s == null) { if (chunk.image == null) trace.unloads.incrementAndGet(); else trace.plainUnknown.incrementAndGet(); continue; }
                    if (chunk.image == s.painted) continue;
                    if (chunk.image == null) { shown.remove(index); dirty.remove(index); trace.unloads.incrementAndGet(); continue; }
                    // A redrawn tile keeps showing our outlined copy (its ground a moment old) until it is repainted.
                    boolean redrawn = chunk.image != s.base;
                    MapChunk swap = new MapChunk(chunk.chunkX, chunk.chunkZ, s.painted);
                    long grows = swap.computeSize() - chunk.computeSize();
                    if (size + grows <= com.hypixel.hytale.server.core.universe.world.WorldMapTracker.MAX_FRAME) {
                        chunks[i] = swap;
                        size += grows;
                        if (redrawn) { dirty.add(index); trace.rerendered.incrementAndGet(); }
                        else trace.swapped.incrementAndGet();
                    } else {
                        shown.remove(index);
                        dirty.add(index);
                        trace.tooBig.incrementAndGet();
                    }
                }
            }
        }
    }

    private record Shown(MapImage base, MapImage painted) {}

    /** Counts since the last trace line. Engine side counters are written on the map thread. */
    static final class Trace {
        final java.util.concurrent.atomic.AtomicLong clears = new java.util.concurrent.atomic.AtomicLong(),
            swapped = new java.util.concurrent.atomic.AtomicLong(), rerendered = new java.util.concurrent.atomic.AtomicLong(),
            tooBig = new java.util.concurrent.atomic.AtomicLong(), unloads = new java.util.concurrent.atomic.AtomicLong(),
            plainUnknown = new java.util.concurrent.atomic.AtomicLong();
        long passes, views, painted, resent, restoredStale, restoredEmpty, noImage, dirtyRepaints, inspected;
        int lastCandidates, lastTracked, lastLoaded, lastQueue;
    }

    /** {@code image} is null when the tile has nothing to draw (the plain tile is on the client). */
    private record CachedTile(MapImage base, long stamp, int viewerKey, MapImage image, long sentAt, boolean confirmed) {
        /** When this painted tile should be sent again, or {@link Long#MAX_VALUE} for a tile with nothing drawn. */
        long resendAt() { return image == null ? Long.MAX_VALUE : sentAt + (confirmed ? RESEND_MS : CONFIRM_MS); }
    }

    private void updatePlayer(World world, WorldState state, PlayerRef playerRef, long deadline) {
        Ref<EntityStore> ref = playerRef.getReference();
        if (ref == null || !ref.isValid()) return;
        Store<EntityStore> store = ref.getStore();
        Player player = store.getComponent(ref, Player.getComponentType());
        if (player == null || !playerRef.getPacketHandler().getChannel(NetworkChannel.WorldMap).isWritable()) return;
        UUID id = playerRef.getUuid();
        PlayerState ps = players.compute(id, (k, old) -> old == null || !old.world.equals(world.getName()) ? new PlayerState(world.getName()) : old);

        LongSet tracked = MapTilesOnClient.tracked(playerRef, state.candidates, ps.painted, ps.tiles.keySet());
        var tracker = playerRef.getWorldMapTracker();
        LongSet loaded = tracker == null ? tracked : MapTilesOnClient.withoutPending(new LongOpenHashSet(tracked), tracker::isImageRequested);
        // Tiles the client dropped: forget them, the engine sends the plain tile again when it reloads one.
        ps.tiles.keySet().removeIf(index -> !loaded.contains(index));
        ps.painted.removeIf(index -> !loaded.contains(index));
        // A tile being redrawn is still on the client with our copy: keep it so the redraw is swapped too.
        ps.forgetShownExcept(tracked);

        HexLandView.Viewer viewer = HexViewers.viewer(id);
        int viewerKey = Objects.hash(viewer.player(), viewer.guild());
        if (ps.relationsView != state.view || ps.relationsKey != viewerKey) { ps.relations.clear(); ps.relationsView = state.view; ps.relationsKey = viewerKey; }
        WorldMapManager maps = world.getWorldMapManager();
        List<MapChunk> send = new ArrayList<>();

        // Tiles that were painted but have no plot or street any more: plain tile back.
        LongArrayList stale = new LongArrayList();
        for (long index : ps.painted) if (!state.candidates.contains(index)) stale.add(index);
        for (long index : stale) {
            if (send.size() >= MAX_TILES_PER_PLAYER_PER_TICK) break;
            MapImage base = maps.getImageIfInMemory(index);
            if (base != null && HexMapPixels.hasPixelData(base)) {
                ps.painted.remove(index);
                ps.tiles.remove(index);
                ps.hide(index);
                send.add(new MapChunk(ChunkUtil.xOfChunkIndex(index), ChunkUtil.zOfChunkIndex(index), HexMapPixels.cloneImage(base)));
                count(0, 0, 1);
                ps.trace.restoredStale++;
            }
        }

        var position = playerRef.getTransform().getPosition();
        long now = System.currentTimeMillis();
        long[] queue = nearest(loaded, state.candidates, ChunkUtil.chunkCoordinate((int) Math.floor(position.x)), ChunkUtil.chunkCoordinate((int) Math.floor(position.z)));
        // Nearest first, every pass: tiles already up to date cost a lookup and are skipped. A tile the engine redrew
        // still shows our outlined copy, so it waits for the repaints below.
        int inspected = 0;
        long[] dirty = ps.takeDirty();
        LongOpenHashSet redrawn = new LongOpenHashSet(dirty);
        while (inspected < queue.length && send.size() < MAX_TILES_PER_PLAYER_PER_TICK && System.nanoTime() < deadline) {
            long index = queue[inspected++];
            if (redrawn.contains(index) && outlined(ps, state, index, viewerKey)) continue;
            sendTile(state, ps, maps, index, viewerKey, viewer, now, send);
        }
        // Tiles the engine redrew still show our older outlined copy: bring their ground up to date with what is left.
        for (long index : dirty) {
            if (!tracked.contains(index) || !state.candidates.contains(index)) continue;
            if (!loaded.contains(index) || send.size() >= MAX_TILES_PER_PLAYER_PER_TICK || System.nanoTime() >= deadline) { ps.redo(index); continue; }
            if (sendTile(state, ps, maps, index, viewerKey, viewer, now, send)) ps.trace.dirtyRepaints++;
            else ps.redo(index);
        }
        if (send.size() >= MAX_TILES_PER_PLAYER_PER_TICK || inspected < queue.length) state.behind = true;
        // Repeats only once nothing new is left to send, and only a few.
        int resent = 0;
        if (send.isEmpty()) for (int i = 0; i < inspected && resent < MAX_RESENDS_PER_TICK && System.nanoTime() < deadline; i++) {
            CachedTile cached = ps.tiles.get(queue[i]);
            if (cached == null || now < cached.resendAt()) continue;
            if (redrawn.contains(queue[i]) || maps.getImageIfInMemory(queue[i]) != cached.base) continue;
            ps.tiles.put(queue[i], new CachedTile(cached.base, cached.stamp, cached.viewerKey, cached.image, now, true));
            send.add(new MapChunk(ChunkUtil.xOfChunkIndex(queue[i]), ChunkUtil.zOfChunkIndex(queue[i]), cached.image));
            count(0, 1, 0);
            ps.trace.resent++;
            resent++;
        }
        if (!send.isEmpty()) playerRef.getPacketHandler().writeNoCache(new UpdateWorldMap(send.toArray(MapChunk[]::new), null, null));
        if (traced(id)) {
            Trace t = ps.trace;
            t.passes++; t.inspected += inspected;
            t.lastCandidates = state.candidates.size(); t.lastLoaded = loaded.size(); t.lastQueue = queue.length;
            if (now >= ps.nextTraceAt) {
                ps.nextTraceAt = now + TRACE_EVERY_MS;
                var generator = maps.getGenerator();
                var settings = maps.getWorldMapSettings();
                int shown;
                synchronized (ps.shown) { shown = ps.shown.size(); }
                plugin.getLogger().atInfo().log(
                    "Map trace %s in %s (%s, area %s, scale %s): passes %d, view changes %d, candidates %d, on client %d, queue %d, inspected %d, shown %d | ours: painted %d, resent %d, plain for gone plots %d, plain for empty tiles %d, no image %d, repainted after engine %d | engine: clears %d, swapped %d, new renders %d, too big %d, unloads %d, plain on tiles we never painted %d | slowest pass %.1f ms",
                    playerRef.getUsername(), world.getName(), generator == null ? "none" : generator.getClass().getSimpleName(),
                    settings.getWorldMapArea() != null, settings.getImageScale(),
                    t.passes, state.viewChanges, t.lastCandidates, t.lastLoaded, t.lastQueue, t.inspected, shown,
                    t.painted, t.resent, t.restoredStale, t.restoredEmpty, t.noImage, t.dirtyRepaints,
                    t.clears.getAndSet(0), t.swapped.getAndSet(0), t.rerendered.getAndSet(0), t.tooBig.getAndSet(0),
                    t.unloads.getAndSet(0), t.plainUnknown.getAndSet(0), takeWorstPassMs());
                t.passes = 0; t.inspected = 0; t.painted = 0; t.resent = 0; t.restoredStale = 0; t.restoredEmpty = 0; t.noImage = 0; t.dirtyRepaints = 0;
                state.viewChanges = 0;
            }
        }
    }

    /** The client shows our outline on this tile for the current land and viewer (its ground may be older). */
    private static boolean outlined(PlayerState ps, WorldState state, long index, int viewerKey) {
        CachedTile cached = ps.tiles.get(index);
        return cached != null && cached.image != null && cached.viewerKey == viewerKey
            && cached.stamp == state.stamps.stamp(ChunkUtil.xOfChunkIndex(index), ChunkUtil.zOfChunkIndex(index));
    }

    /**
     * Adds one tile to {@code send} when this player's copy is out of date and the new one is drawn; asks the worker
     * for it otherwise. False while the new copy is still to come.
     */
    private boolean sendTile(WorldState state, PlayerState ps, WorldMapManager maps, long index, int viewerKey,
                          HexLandView.Viewer viewer, long now, List<MapChunk> send) {
        int cx = ChunkUtil.xOfChunkIndex(index), cz = ChunkUtil.zOfChunkIndex(index);
        MapImage base = maps.getImageIfInMemory(cx, cz);
        if (base == null || !HexMapPixels.hasPixelData(base)) { ps.trace.noImage++; return true; }
        long stamp = state.stamps.stamp(cx, cz);
        CachedTile cached = ps.tiles.get(index);
        if (cached != null && cached.base == base && cached.stamp == stamp && cached.viewerKey == viewerKey) return true;
        String look = look(state, index, ps.relations, viewer);
        SharedTile shared = state.shared.get(index);
        var ready = shared != null && shared.base() == base && shared.stamp() == stamp ? shared.looks().get(look) : null;
        if (ready == null) {
            var key = new PaintKey(index, look);
            if (state.asked.size() < MAX_WAITING_PAINTS && state.asked.add(key)) state.waiting.add(new PaintRequest(key, base, viewer));
            return false;
        }
        MapImage painted = ready.orElse(null);
        ps.tiles.put(index, new CachedTile(base, stamp, viewerKey, painted, now, false));
        if (painted != null) {
            ps.painted.add(index);
            ps.show(index, base, painted);
            send.add(new MapChunk(cx, cz, painted));
            count(1, 1, 0);
            ps.trace.painted++;
        } else {
            ps.hide(index);
            if (ps.painted.remove(index)) {
                send.add(new MapChunk(cx, cz, HexMapPixels.cloneImage(base)));
                count(0, 0, 1);
                ps.trace.restoredEmpty++;
            }
        }
        return true;
    }

    private synchronized void count(long painted, long sent, long restored) {
        tilesPainted += painted;
        tilesSent += sent + restored;
        tilesRestored += restored;
    }

    /**
     * One tile painted for one viewer exactly as players get it, without a server: for the pictures in the notes
     * and tests. Returns null when nothing on the tile is drawn.
     */
    public static MapImage render(HexLandView view, MapImage base, int chunkX, int chunkZ, HexLandView.Viewer viewer) {
        WorldState state = new WorldState();
        state.setView(view);
        var production = ProductionRuntime.get();
        state.refreshRoles(id -> production == null ? "" : production.savedRoles(id));
        state.refreshLabels(com.hexvane.eterniamod.town.TownRoadNetwork.portalTownsIn(view.world()));
        return paintTile(state, base, chunkX, chunkZ, 0L, viewer);
    }

    static MapImage paintTile(WorldState state, MapImage base, int cx, int cz, long stamp, HexLandView.Viewer viewer) {
        long index = ChunkUtil.indexChunk(cx, cz);
        CachedGeometry cached = state.geometry.get(index);
        if (cached == null || cached.stamp != stamp || cached.width != base.width || cached.height != base.height) {
            cached = new CachedGeometry(stamp, base.width, base.height, HexMapPainter.geometry(cx, cz, base.width, base.height, state::keyAt));
            state.geometry.put(index, cached);
        }
        if (cached.geometry.isEmpty()) return null;
        int[] pixels = HexMapPixels.unpack(base);
        if (pixels == null) return null;
        HexLandView view = state.view;
        int[] out = HexMapPainter.paint(pixels, cached.geometry, key -> {
            if (key < 0 || key >= state.slotPlots.size()) return null;
            HexLandView.PlotInfo plot = view.plots().get(state.slotPlots.get(key));
            return plot == null ? null : HexMapPainter.Style.of(HexBorderPlanner.relation(view, plot, viewer));
        });
        HexMapRoleMarkers.draw(out, base.width, base.height, cx, cz, state.view.lattice(), state.markers);
        HexMapLabels.draw(out, base.width, base.height, cx, cz, state.labels, state::labelKeyAt, state.placements);
        HexMapLabels.draw(out, base.width, base.height, cx, cz, state.townLabels, state::townKeyAt, state.placements);
        return HexMapPixels.pack(base.width, base.height, out);
    }

    /** Candidate tiles the client has, nearest to the player first, with stable ties for the bounded scan. */
    static long[] nearest(LongSet loaded, LongSet candidates, int playerChunkX, int playerChunkZ) {
        LongArrayList both = new LongArrayList();
        LongSet small = loaded.size() < candidates.size() ? loaded : candidates, big = small == loaded ? candidates : loaded;
        for (long index : small) if (big.contains(index)) both.add(index);
        long[] all = both.toLongArray();
        it.unimi.dsi.fastutil.longs.LongArrays.quickSort(all, (a, b) -> {
            int nearer = Long.compare(distance(a, playerChunkX, playerChunkZ), distance(b, playerChunkX, playerChunkZ));
            return nearer != 0 ? nearer : Long.compare(a, b);
        });
        return all;
    }

    private static long distance(long index, int x, int z) {
        long dx = ChunkUtil.xOfChunkIndex(index) - x, dz = ChunkUtil.zOfChunkIndex(index) - z;
        return dx * dx + dz * dz;
    }

    private boolean restoreAll(World world, PlayerRef playerRef) {
        PlayerState ps = players.get(playerRef.getUuid());
        if (ps == null || !ps.world.equals(world.getName())) return true;
        if (traced(playerRef.getUuid()) && !ps.painted.isEmpty())
            plugin.getLogger().atInfo().log("Map trace %s: %s has no plot map right now, putting %d plain tiles back",
                playerRef.getUsername(), world.getName(), ps.painted.size());
        if (!playerRef.getPacketHandler().getChannel(NetworkChannel.WorldMap).isWritable()) return false;
        var ref = playerRef.getReference();
        if (ref == null || !ref.isValid()) return false;
        var player = ref.getStore().getComponent(ref,Player.getComponentType());
        if (player == null) return false;
        var loaded = MapTilesOnClient.of(playerRef, ps.painted);
        ps.painted.removeIf(index -> !loaded.contains(index));
        WorldMapManager maps = world.getWorldMapManager();
        List<MapChunk> send = new ArrayList<>();
        var remaining = ps.painted.iterator();
        while (remaining.hasNext() && send.size() < MAX_TILES_PER_PLAYER_PER_TICK) {
            long index = remaining.nextLong();
            MapImage base = maps.getImageIfInMemory(index);
            if (base != null && HexMapPixels.hasPixelData(base)) {
                send.add(new MapChunk(ChunkUtil.xOfChunkIndex(index), ChunkUtil.zOfChunkIndex(index), HexMapPixels.cloneImage(base)));
                remaining.remove();
                ps.tiles.remove(index);
                ps.hide(index);
            }
        }
        if (!send.isEmpty()) playerRef.getPacketHandler().writeNoCache(new UpdateWorldMap(send.toArray(MapChunk[]::new), null, null));
        count(0, 0, send.size());
        if (!ps.painted.isEmpty()) return false;
        players.remove(playerRef.getUuid(),ps);
        return true;
    }
}

package com.hexvane.eterniamod.hexplots.terraform;

import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.world.ChunkSectionBlockUtil;
import com.hypixel.hytale.builtin.buildertools.tooloperations.SculptOperation;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.asset.type.fluid.Fluid;
import com.hypixel.hytale.server.core.prefab.selection.standard.BlockSelection;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.storage.GetChunkFlags;
import com.hypixel.hytale.server.core.util.FillerBlockUtil;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.joml.Vector3i;

/**
 * Shapes the ground of hexagons that are about to be claimed or added to a plot (docs/implementation/plot-terraform.md).
 *
 * <p>Runs before the claim commits, so the plot's saved terrain baseline already holds the shaped ground: packing up
 * puts back the shaped land, and nothing the shaping did ever counts as a player's edit. Only natural blocks are ever
 * changed (ground, plants, trees, snow): a column holding anything else, or water, is left exactly as it is, and so is
 * every road, plaza, other plot and the owner's older hexagons. Every column is checked again in the tick it is written.
 *
 * <p>Jobs run one at a time on a background thread. Reading the land and writing it happen on the world thread in
 * slices of at most {@link TerraformSettings#maxColumnsPerTick()} columns, one slice per tick, so the world never stalls.
 * A failed or refused shaping never blocks the claim: the claim goes ahead on the land as it is.
 */
public final class PlotTerraformer {
    private static final WorkerPools.Key<ExecutorService> JOBS =
        new WorkerPools.Key<>("PlotTerraformer", () -> Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "Eternia plot terraform");
        t.setDaemon(true);
        return t;
    }));
    /** How far above a column's ground natural growth (plants, trees) is read and cleared. */
    static final int GROWTH = 20;
    /** How far below the highest block the natural ground is looked for. */
    static final int GROUND_SEARCH = 64;

    private final EterniaModPlugin plugin;

    public PlotTerraformer(EterniaModPlugin plugin) { this.plugin = plugin; }

    /** Run the entire expansion on the serial terrain worker. The caller invokes shaping only after the cell is paid for. */
    public <T> CompletableFuture<T> expand(World world, Request request, Supplier<Boolean> stillReserved,
            java.util.function.Function<Supplier<Outcome>, T> job) {
        return CompletableFuture.supplyAsync(() -> job.apply(() -> {
            var settings = TerraformSettings.current();
            try {
                return shape(world, request, settings, stillReserved, null);
            } catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Paid expansion %s could not finish shaping; keeping the hexagon", request.cells());
                return Outcome.none(settings.mode(), "shaping failed");
            }
        }), JOBS.get());
    }

    /**
     * What to shape: {@code cells} for an owner. {@code growing} is the plot being grown (its owner group is read from the
     * world), or null for a fresh claim, whose owner group {@code group} gives (asked on the background thread, as it
     * may read the guild roster).
     */
    public record Request(String world, HexLattice lattice, Set<HexCoord> cells, Supplier<String> group, UUID growing) {
        public Request { cells = Set.copyOf(cells); }
    }

    /** What happened. {@code level} is the shaped ground height (top block y), or UNKNOWN when nothing was shaped. */
    public record Outcome(TerraformSettings.Mode mode, int level, TerraformLevel.Source source, int changed, int skipped, String note) {
        static Outcome none(TerraformSettings.Mode mode, String note) { return new Outcome(mode, TerraformLevel.UNKNOWN, TerraformLevel.Source.NONE, 0, 0, note); }
        public boolean shaped() { return level != TerraformLevel.UNKNOWN; }
    }

    /**
     * Shapes {@code request} with the current settings, then runs {@code commit} on the world thread. The shaping and the
     * commit run as one job, so two claims never shape the same land at once. {@code commit} runs even when shaping is
     * off or fails; the returned future completes with its result. The shaped land is always kept.
     */
    public <T> CompletableFuture<T> shapeThen(World world, Request request, Supplier<Boolean> stillWanted, java.util.function.Function<Outcome, T> commit) {
        return shapeThen(world, request, TerraformSettings.current(), stillWanted, commit, null);
    }

    public <T> CompletableFuture<T> shapeThen(World world, Request request, TerraformSettings settings, Supplier<Boolean> stillWanted, java.util.function.Function<Outcome, T> commit) {
        return shapeThen(world, request, settings, stillWanted, commit, null);
    }

    /** Like the others, but when {@code kept} says the commit did not go through, the land is put back as it was. */
    public <T> CompletableFuture<T> shapeThen(World world, Request request, Supplier<Boolean> stillWanted, java.util.function.Function<Outcome, T> commit, java.util.function.Predicate<T> kept) {
        return shapeThen(world, request, TerraformSettings.current(), stillWanted, commit, kept);
    }

    /** A commit that cannot run yet (its chunks are still being saved) and has changed nothing; it is tried again shortly. */
    public static final class RetryLater extends RuntimeException {
        public RetryLater(Throwable cause) { super(cause.getMessage(), cause); }
    }

    public <T> CompletableFuture<T> shapeThen(World world, Request request, TerraformSettings settings, Supplier<Boolean> stillWanted,
            java.util.function.Function<Outcome, T> commit, java.util.function.Predicate<T> kept) {
        return shapeThen(world, request, settings, stillWanted, outcome -> outcome, prepared -> prepared, commit, kept);
    }

    /**
     * Three steps after shaping: {@code prepare} on the world thread (reading the ground), {@code background} on this
     * job's own thread (saving it, never on the world thread), then {@code commit} on the world thread. Shaping, the
     * three steps and putting the land back when {@code kept} says no all run as one job.
     */
    public <P, Q, T> CompletableFuture<T> shapeThen(World world, Request request, Supplier<Boolean> stillWanted,
            java.util.function.Function<Outcome, P> prepare, java.util.function.Function<P, Q> background,
            java.util.function.Function<Q, T> commit, java.util.function.Predicate<T> kept) {
        return shapeThen(world, request, TerraformSettings.current(), stillWanted, prepare, background, commit, kept);
    }

    public <P, Q, T> CompletableFuture<T> shapeThen(World world, Request request, TerraformSettings settings, Supplier<Boolean> stillWanted,
            java.util.function.Function<Outcome, P> prepare, java.util.function.Function<P, Q> background,
            java.util.function.Function<Q, T> commit, java.util.function.Predicate<T> kept) {
        return shapeOnWorker(world, request, settings, stillWanted, outcome -> {
            P prepared = commitWhenReady(world, () -> prepare.apply(outcome));
            Q ready = background.apply(prepared);
            return commitWhenReady(world, () -> commit.apply(ready));
        }, kept);
    }

    /** Holds the shaping job through all worker and world steps of a packed restore. */
    public <T> CompletableFuture<T> shapeOnWorker(World world, Request request, TerraformSettings settings,
            Supplier<Boolean> stillWanted, java.util.function.Function<Outcome, T> finish,
            java.util.function.Predicate<T> kept) {
        return CompletableFuture.supplyAsync(() -> {
            Outcome outcome;
            // A copy of the land is only taken when the commit may not go through ({@code kept} given).
            NativeSnapshotStore.Snapshot[] undo = kept == null ? null : new NativeSnapshotStore.Snapshot[1];
            try { outcome = shape(world, request, settings, stillWanted, undo); }
            catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Plot terraform for %s did not finish; the claim goes ahead on the land as it is", request.cells());
                outcome = Outcome.none(settings.mode(), "failed: " + failure.getMessage());
            }
            Outcome done = outcome;
            NativeSnapshotStore.Snapshot copy = undo == null ? null : undo[0];
            boolean discardCopy = true;
            try {
                T result;
                try {
                    result = finish.apply(done);
                }
                catch (RuntimeException failure) { discardCopy = putBack(world, request, copy); throw failure; }
                if (kept != null && !kept.test(result)) discardCopy = putBack(world, request, copy);
                return result;
            } finally { if (discardCopy) forget(copy); }
        }, JOBS.get());
    }


    /** Called by a worker to capture live ground. The worker waits between attempts while a chunk is saving. */
    public static <T> T readWhenReady(World world, Supplier<T> read) {
        return commitWhenReady(world, () -> {
            try { return read.get(); }
            catch (NativeSnapshotStore.StorageBusy busy) { throw new RetryLater(busy); }
        });
    }

    /** Runs the commit on the world thread; a commit that asks to wait ({@link RetryLater}) is tried again, for up to a minute. */
    private static <T> T commitWhenReady(World world, Supplier<T> commit) {
        for (int attempt = 1; ; attempt++) {
            try { return CompletableFuture.supplyAsync(commit, world).join(); }
            catch (java.util.concurrent.CompletionException e) {
                if (!(e.getCause() instanceof RetryLater) || attempt >= COMMIT_RETRIES) throw e;
            }
            sleep(COMMIT_WAIT_MS);
        }
    }

    /** Puts the land back from the copy taken just before shaping, when the claim did not go through. Background thread. */
    private boolean putBack(World world, Request request, NativeSnapshotStore.Snapshot undo) {
        if (undo == null) return true;
        try {
            var store = com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.snapshots(plugin);
            on(world, () -> { store.apply(world, undo, undo.bounds().origin()); return null; });
            plugin.getLogger().atInfo().log("Plot terraform for %s was put back, because the claim did not go through", request.cells());
            return true;
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Could not restore terrain in %s for %s. Kept the recovery copy %s", world.getName(), request.cells(), undo.file().reference());
            return false;
        }
    }

    /** Deletes a copy after a successful claim or restore. */
    private void forget(NativeSnapshotStore.Snapshot copy) {
        if (copy == null) return;
        try {
            var store = com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.snapshots(plugin);
            java.nio.file.Files.deleteIfExists(store.files().resolve(copy.file().reference()));
        } catch (java.io.IOException | RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("A terraform land copy could not be deleted");
        }
    }

    private static void sleep(int ms) {
        try { Thread.sleep(ms); }
        catch (InterruptedException stop) { Thread.currentThread().interrupt(); throw new java.util.concurrent.CompletionException(stop); }
    }

    /** How long a commit or the land copy waits for chunks still being saved: up to a minute, a quarter second at a time. */
    static final int COMMIT_RETRIES = 240, COMMIT_WAIT_MS = 250;

    /** Background thread. Reads, plans and writes; never commits anything. */
    Outcome shape(World world, Request request, TerraformSettings settings, Supplier<Boolean> stillWanted, NativeSnapshotStore.Snapshot[] undo) {
        long started = System.nanoTime();
        try { return shapeTimed(world, request, settings, stillWanted, undo); }
        finally { long ms = (System.nanoTime() - started) / 1_000_000; plugin.getLogger().atInfo().log("Housing terraform took %d ms", ms); com.hexvane.eterniamod.perf.PerfLog.task("Housing terraform", ms); }
    }

    private Outcome shapeTimed(World world, Request request, TerraformSettings settings, Supplier<Boolean> stillWanted, NativeSnapshotStore.Snapshot[] undo) {
        if (settings.mode() == TerraformSettings.Mode.OFF) return Outcome.none(settings.mode(), "off");
        if (request.cells().isEmpty()) return Outcome.none(settings.mode(), "no hexagons");
        boolean smooth = settings.mode() == TerraformSettings.Mode.SMOOTH;
        int margin = (smooth ? settings.skirtWidth() : 0) + TerraformField.KERNEL_REACH + 2;
        PlotRect box = request.lattice().bounds(request.cells());
        var grid = new TerraformField.Grid(box.x() - margin, box.z() - margin, box.width() + 2 * margin, box.depth() + 2 * margin);
        load(world, grid);
        if (!on(world, stillWanted)) return Outcome.none(settings.mode(), "no longer wanted");

        // Survey, a slice of columns per tick.
        var survey = new Survey(grid);
        String freshGroup = request.growing() == null ? request.group().get() : null;
        var context = on(world, () -> Context.read(plugin, world, request, freshGroup));
        for (var slice : slices(grid, settings.maxColumnsPerTick())) on(world, () -> { for (int i : slice) survey.read(world, plugin, context, request, i); return null; });
        // The road this land connects to: road or plaza columns inside the street hexagons its frontage touches.
        List<int[]> roadColumns = new ArrayList<>();
        for (HexCoord street : context.streets) {
            load(world, request.lattice().bounds(street));
            on(world, () -> { roadColumns.addAll(roadColumns(world, plugin, request, street)); return null; });
        }

        // Plan off the world thread.
        int level = level(request, context, survey, roadColumns);
        if (level == TerraformLevel.UNKNOWN) return Outcome.none(settings.mode(), "no ground found");
        TerraformLevel.Source source = context.decision.source();
        boolean[] road = new boolean[grid.size()];
        for (int i = 0; i < grid.size(); i++) road[i] = survey.kind[i] == Survey.ROAD;
        grid.fixNear(road, settings.roadClearance());
        int[] target = smooth
            ? TerraformField.smooth(grid, level, settings.skirtWidth(), settings.blendWidth(), settings.smoothPasses(), SculptOperation.NORMAL_HEIGHTMAP)
            : TerraformField.plateau(grid, level);
        String surface = survey.commonSurface();
        int fill = blockIndex(smooth ? settings.fillBlock() : settings.plateauBlock(), "Rock_Stone");

        // Write, a slice per tick; every column is checked again just before it changes.
        int[] counts = new int[2];
        List<Integer> changing = new ArrayList<>();
        // Columns that change height, and claimed columns with plants or rubble to clear even where the height stays.
        for (int i = 0; i < grid.size(); i++) if (target[i] != TerraformField.UNKNOWN && (target[i] != grid.natural[i] || grid.role[i] == TerraformField.OWN && survey.growth[i])) changing.add(i);
        if (!on(world, stillWanted)) return Outcome.none(settings.mode(), "no longer wanted");
        if (undo != null) {
            if (changing.isEmpty()) return Outcome.none(settings.mode(), "no terrain changes");
            undo[0] = copyBeforeWriting(world, grid, target, changing);
        }
        for (var slice : slices(changing, settings.maxColumnsPerTick())) on(world, () -> {
            var sel = new BlockSelection();
            sel.setPosition(0, 0, 0);
            sel.setAnchor(0, 0, 0);
            for (int i : slice) {
                if (survey.write(world, plugin, context, request, i, target[i], surface, fill, sel)) counts[0]++; else counts[1]++;
            }
            sel.placeNoReturn(world, new Vector3i(0, 0, 0), world.getEntityStore().getStore());
            return null;
        });
        int felled = fellTrees(world, request, context, survey);
        clearFloating(world, request, context, survey, target);
        plugin.getLogger().atInfo().log("Plot terraform (%s) shaped %d columns to y=%d from %s for %s; %d left as they were",
            settings.mode().displayName(), counts[0], level, source, request.cells(), counts[1]);
        if (felled > 0) plugin.getLogger().atInfo().log("Plot terraform removed %d tree blocks left hanging outside %s", felled, request.cells());
        return new Outcome(settings.mode(), level, source, counts[0], counts[1], "");
    }

    /**
     * A copy of the land about to change (the shaped box, from just under the lowest changed ground to above the plants on
     * the highest), taken once its chunks are idle, so a claim that does not go through can put it back. Trees felled
     * outside the box are not in it. Background thread.
     */
    private NativeSnapshotStore.Snapshot copyBeforeWriting(World world, TerraformField.Grid grid, int[] target, List<Integer> changing) {
        if (changing.isEmpty()) return null;
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int i : changing) {
            int natural = grid.natural[i] == TerraformField.UNKNOWN ? target[i] : grid.natural[i];
            low = Math.min(low, Math.min(natural, target[i]));
            high = Math.max(high, Math.max(natural, target[i]));
        }
        var bounds = new NativeSnapshotStore.Bounds(grid.minX, Math.max(com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y, low - 2), grid.minZ,
            grid.minX + grid.width, Math.min(NativeSnapshotStore.MAX_Y, high + GROWTH + 1), grid.minZ + grid.depth);
        var store = com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.snapshots(plugin);
        for (int attempt = 1; ; attempt++) {
            try {
                var terrain = on(world, () -> store.capture(world, bounds, Set.of(), false, false));
                return store.save("terraform-undo-" + UUID.randomUUID() + ".json", bounds, terrain);
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException("Could not save the terrain before shaping", failure);
            } catch (RuntimeException e) {
                Throwable cause = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
                if (!(cause instanceof NativeSnapshotStore.StorageBusy) || attempt >= COMMIT_RETRIES) {
                    throw e;
                }
            }
            sleep(COMMIT_WAIT_MS);
        }
    }

    /** How far from the shaped land the rest of a cleared tree, and any tree joined to it, is followed. */
    static final int TREE_REACH = 48;
    /** At most this many blocks are removed per job, so a whole forest is never felled. */
    static final int TREE_BUDGET = 60_000;
    /** A clump of loose natural blocks this small, touching nothing else, counts as floating. */
    static final int FLOAT_LIMIT = 64;

    /**
     * Removes the rest of every tree the shaping cut, whole: wood and leaves joined to anything cleared, corners
     * included, so trees whose leaves touch go together even past the hexagon. Roads, plazas and other plots are never
     * touched. Background thread.
     */
    private int fellTrees(World world, Request request, Context context, Survey survey) {
        if (survey.clearedWood.isEmpty() && survey.clearedLeaves.isEmpty()) return 0;
        PlotRect box = request.lattice().bounds(request.cells());
        int margin = Math.max(0, box.x() - survey.grid.minX) + TREE_REACH;
        var reach = new TerraformField.Grid(box.x() - margin, box.z() - margin, box.width() + 2 * margin, box.depth() + 2 * margin);
        load(world, reach);
        var seen = new HashSet<Vector3i>(survey.clearedWood);
        seen.addAll(survey.clearedLeaves);
        var queue = new ArrayDeque<Vector3i>(seen);
        List<Vector3i> out = new ArrayList<>();
        while (!queue.isEmpty() && out.size() < TREE_BUDGET) {
            on(world, () -> {
                for (int i=0; i<96 && !queue.isEmpty() && out.size()<TREE_BUDGET; i++) {
                    var at=queue.removeFirst();
                    for (int dx=-1; dx<=1; dx++) for (int dy=-1; dy<=1; dy++) for (int dz=-1; dz<=1; dz++) {
                        var next=new Vector3i(at.x+dx,at.y+dy,at.z+dz);
                        if (!inside(reach,next) || !seen.add(next) || !free(context,request,next.x,next.z)) continue;
                        String name=Column.id(ChunkSectionBlockUtil.blockId(world,next.x,next.y,next.z));
                        if (TerraformBlocks.isTreeWood(name) || TerraformBlocks.isLeaves(name)) queue.addLast(next);
                        else if (!TerraformBlocks.isTreeAttachment(name)) continue;
                        out.add(next);
                    }
                }
                return null;
            });
        }
        if (!queue.isEmpty()) plugin.getLogger().atWarning().log("Plot terraform stopped felling trees after %d blocks near %s",out.size(),request.cells());
        int count = 0;
        for (var slice : chunks(out, 512)) {
            count += slice.size();
            on(world, () -> { clear(world, slice); return null; });
        }
        return count;
    }

    /**
     * Clears what the shaping left floating on and around the shaped land: plants, sticks or rubble with nothing under
     * them, and small clumps of ground, leaves or wood that no longer touch anything. Background thread.
     */
    private int clearFloating(World world, Request request, Context context, Survey survey, int[] target) {
        var g = survey.grid;
        List<Integer> columns = new ArrayList<>();
        for (int i = 0; i < g.size(); i++) if (survey.kind[i] == Survey.LAND) columns.add(i);
        int count = 0;
        for (var slice : slices(columns, 256)) count += on(world, () -> {
            var gone = new HashSet<Vector3i>();
            for (int i : slice) {
                int x = g.x(i), z = g.z(i);
                if (!free(context, request, x, z)) continue;
                int low = Math.max(com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y + 1, Math.min(survey.height[i], target[i] == TerraformField.UNKNOWN ? survey.height[i] : target[i]) - 2);
                int high = Math.min(NativeSnapshotStore.MAX_Y - 1, Math.max(survey.top[i], Math.max(survey.height[i], target[i])) + GROWTH);
                if (survey.height[i] == TerraformLevel.UNKNOWN) continue;
                for (int y = low; y <= high; y++) {
                    var at = new Vector3i(x, y, z);
                    if (gone.contains(at)) continue;
                    int id = ChunkSectionBlockUtil.blockId(world, x, y, z);
                    if (id == 0) continue;
                    var below = new Vector3i(x, y - 1, z);
                    if (ChunkSectionBlockUtil.blockId(world, x, y - 1, z) != 0 && !gone.contains(below)) continue;
                    String name = Column.id(id);
                    if (TerraformBlocks.isGroundCover(name)) {
                        // Vines hang from what is above them; a stack of plants or sticks with nothing under or over it floats.
                        int up = y;
                        while (up < NativeSnapshotStore.MAX_Y - 1 && TerraformBlocks.isGroundCover(Column.id(ChunkSectionBlockUtil.blockId(world, x, up, z)))) up++;
                        if (ChunkSectionBlockUtil.blockId(world, x, up, z) == 0) for (int k = y; k < up; k++) gone.add(new Vector3i(x, k, z));
                        y = up - 1;
                        continue;
                    }
                    var clump = floatingClump(world, context, request, at, gone);
                    if (clump != null) gone.addAll(clump);
                }
            }
            clear(world, new ArrayList<>(gone));
            return gone.size();
        });
        if (count > 0) plugin.getLogger().atInfo().log("Plot terraform cleared %d floating blocks around %s", count, request.cells());
        return count;
    }

    /** The loose natural blocks joined to {@code start}, or null when they reach anything solid, built or protected. */
    private List<Vector3i> floatingClump(World world, Context context, Request request, Vector3i start, Set<Vector3i> gone) {
        var seen = new HashSet<Vector3i>();
        var queue = new ArrayDeque<Vector3i>();
        seen.add(start); queue.add(start);
        int[][] faces = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!queue.isEmpty()) {
            var at = queue.poll();
            if (seen.size() > FLOAT_LIMIT || at.y <= com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y + 1 || at.y >= NativeSnapshotStore.MAX_Y - 1) return null;
            String name = Column.id(ChunkSectionBlockUtil.blockId(world, at.x, at.y, at.z));
            if (!(TerraformBlocks.isGround(name) || TerraformBlocks.isGrowth(name)) || !free(context, request, at.x, at.z)) return null;
            for (int[] f : faces) {
                var next = new Vector3i(at.x + f[0], at.y + f[1], at.z + f[2]);
                if (seen.contains(next) || gone.contains(next) || ChunkSectionBlockUtil.blockId(world, next.x, next.y, next.z) == 0) continue;
                seen.add(next); queue.add(next);
            }
        }
        return new ArrayList<>(seen);
    }

    private static void clear(World world, List<Vector3i> cells) {
        if (cells.isEmpty()) return;
        var sel = new BlockSelection();
        sel.setPosition(0, 0, 0);
        sel.setAnchor(0, 0, 0);
        for (var at : cells) sel.addEmptyAtWorldPos(at.x, at.y, at.z);
        sel.placeNoReturn(world, new Vector3i(0, 0, 0), world.getEntityStore().getStore());
    }

    private static boolean inside(TerraformField.Grid g, Vector3i at) {
        return at.x >= g.minX && at.x < g.minX + g.width && at.z >= g.minZ && at.z < g.minZ + g.depth && at.y > com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y && at.y < NativeSnapshotStore.MAX_Y;
    }

    /** Public land the shaping may clear: not a road, plaza or plot. World thread. */
    private boolean free(Context context, Request request, int x, int z) {
        return !plugin.getInfrastructure().protectedColumn(request.world(), x, z) && context.view.plotAtColumn(x, z) == null;
    }

    static <T> List<List<T>> chunks(List<T> items, int size) {
        List<List<T>> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i += size) out.add(new ArrayList<>(items.subList(i, Math.min(items.size(), i + size))));
        return out;
    }

    /** The level by the group, road and ground rules. Off the world thread. */
    private static int level(Request request, Context context, Survey survey, List<int[]> roadColumns) {
        var g = survey.grid;
        List<Integer> ground = new ArrayList<>();
        Map<UUID, List<Integer>> plotGround = new HashMap<>();
        for (int i = 0; i < g.size(); i++) {
            if (g.role[i] == TerraformField.OWN) ground.add(g.natural[i]);
            UUID plot = survey.plot[i];
            if (plot != null && g.natural[i] != TerraformLevel.UNKNOWN) plotGround.computeIfAbsent(plot, k -> new ArrayList<>()).add(g.natural[i]);
        }
        List<int[]> realRoad = TerraformLevel.roadNearGround(roadColumns, ints(ground), ROAD_RISE);
        int[] roads = TerraformLevel.nearestRoad(realRoad, request.lattice(), request.cells(), ROAD_BAND);
        context.decision = TerraformLevel.decide(context.group, request.cells(), request.growing(), context.plots,
            p -> TerraformLevel.median(ints(plotGround.get(p.plotId()))), roads, ints(ground));
        return context.decision.level();
    }

    /** A road column more than this many blocks above the land's own ground is a building on a plaza, not road. */
    static final int ROAD_RISE = 8;

    /** Road columns further than this past the nearest one are not part of the road the land faces. */
    static final int ROAD_BAND = 4;

    /**
     * {x, z, surface y} of every road column in {@code street}. Portal and plaza areas are left out: they hold buildings
     * (the Hub castle), whose roofs are no guide to the road's height. World thread.
     */
    static List<int[]> roadColumns(World world, EterniaModPlugin plugin, Request request, HexCoord street) {
        List<int[]> out = new ArrayList<>();
        List<PlotRect> plazas = plugin.getInfrastructure().world(request.world()).map(p -> p.portals()).orElse(List.of());
        for (var span : request.lattice().spans(street)) for (int x = span.fromX(); x < span.toX(); x++) {
            if (!plugin.getInfrastructure().protectedColumn(request.world(), x, span.z())) continue;
            int column = x, row = span.z();
            if (plazas.stream().anyMatch(r -> r.contains(column, row))) continue;
            int y = Column.solidTop(world, x, span.z());
            if (y != TerraformLevel.UNKNOWN) out.add(new int[] {x, span.z(), y});
        }
        return out;
    }

    private static int[] ints(List<Integer> values) { return values == null ? new int[0] : values.stream().mapToInt(Integer::intValue).toArray(); }

    /** World facts read once per job on the world thread. */
    static final class Context {
        final HexLandView view;
        final List<TerraformLevel.GroupPlot> plots = new ArrayList<>();
        final String group;
        /** Street hexagons the new land touches. */
        final List<HexCoord> streets = new ArrayList<>();
        TerraformLevel.Decision decision;

        Context(HexLandView view, String group) { this.view = view; this.group = group; }

        static Context read(EterniaModPlugin plugin, World world, Request request, String freshGroup) {
            var view = HexLand.view(plugin, world).orElseThrow(() -> new IllegalStateException("This world has no hexagon plots"));
            String group = freshGroup;
            if (request.growing() != null) {
                var growing = view.plots().get(request.growing());
                if (growing == null) throw new IllegalStateException("The plot being grown is not in this world");
                group = TerraformLevel.group(growing);
            }
            var context = new Context(view, group);
            var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
            for (var info : view.plots().values()) {
                var record = manager.getPlot(info.plotId());
                Integer level = record == null ? null : record.getTerrainLevel();
                context.plots.add(new TerraformLevel.GroupPlot(info.plotId(), TerraformLevel.group(info), info.cells().asSet(), level, info.ownerKind() == HexLandView.OwnerKind.GUILD));
            }
            for (HexCoord cell : request.cells()) if (view.plotAt(cell) != null) throw new IllegalStateException("Hexagon " + cell + " already belongs to a plot");
            for (HexCoord cell : request.cells()) for (HexCoord n : cell.neighbors())
                if (!request.cells().contains(n) && view.isStreet(n) && !context.streets.contains(n)) context.streets.add(n);
            return context;
        }
    }

    /** Per column facts: what it is, its ground, the growth above it and the blocks to reuse on top. World thread only. */
    static final class Survey {
        static final byte LAND = 0, ROAD = 1, PLOT = 2, LOCKED = 3;
        final TerraformField.Grid grid;
        final byte[] kind;
        final int[] height, top, surfaceId, subId;
        final UUID[] plot;
        final boolean[] growth;
        /** Tree wood and leaves the write cleared, where the rest of each tree is looked for. World thread only. */
        final List<Vector3i> clearedWood = new ArrayList<>(), clearedLeaves = new ArrayList<>();

        Survey(TerraformField.Grid grid) {
            this.grid = grid;
            int n = grid.size();
            kind = new byte[n]; height = new int[n]; top = new int[n]; surfaceId = new int[n]; subId = new int[n]; plot = new UUID[n]; growth = new boolean[n];
        }

        void read(World world, EterniaModPlugin plugin, Context context, Request request, int i) {
            int x = grid.x(i), z = grid.z(i);
            var column = Column.read(world, x, z);
            height[i] = column.ground; top[i] = column.top; surfaceId[i] = column.surface; subId[i] = column.sub; growth[i] = column.growth;
            if (plugin.getInfrastructure().protectedColumn(request.world(), x, z)) {
                kind[i] = ROAD;
                height[i] = Column.solidTop(world, x, z);
                grid.set(x, z, TerraformField.FIXED, height[i]);
                return;
            }
            var owner = context.view.plotAtColumn(x, z);
            if (owner != null) {
                kind[i] = PLOT; plot[i] = owner.plotId();
                grid.set(x, z, TerraformField.FIXED, column.ground);
                return;
            }
            boolean mine = request.cells().contains(request.lattice().cellAt(x, z));
            if (!column.editable) { kind[i] = LOCKED; grid.set(x, z, TerraformField.FIXED, column.ground); return; }
            kind[i] = LAND;
            grid.set(x, z, mine ? TerraformField.OWN : TerraformField.FREE, column.ground);
        }

        /** Most common natural top block (grass, sand, snow) of the hexagons being shaped; grass when there is none. */
        String commonSurface() {
            Map<Integer, Integer> counts = new HashMap<>();
            for (int i = 0; i < grid.size(); i++) if (grid.role[i] == TerraformField.OWN && Column.isTopsoil(surfaceId[i])) counts.merge(surfaceId[i], 1, Integer::sum);
            return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(e -> Column.id(e.getKey())).orElse("Soil_Grass");
        }

        /** Writes column {@code i} to height {@code t} if it is still exactly as surveyed. Returns false when left alone. */
        boolean write(World world, EterniaModPlugin plugin, Context context, Request request, int i, int t, String surface, int fill, BlockSelection sel) {
            int x = grid.x(i), z = grid.z(i);
            if (plugin.getInfrastructure().protectedColumn(request.world(), x, z) || context.view.plotAtColumn(x, z) != null) return false;
            var now = Column.read(world, x, z);
            if (!now.editable || now.ground != grid.natural[i]) return false;
            int n = now.ground;
            // A natural hill can cover a cellar. Check the entire cut, including its new subsoil,
            // before queuing any edits to this column.
            for (int y = Math.max(com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y, t - 1); y < n; y++) {
                int block = ChunkSectionBlockUtil.blockId(world, x, y, z);
                if ((block != 0 && !Column.isNatural(block)) || Column.hasFluid(world, x, y, z)) return false;
            }
            boolean mine = grid.role[i] == TerraformField.OWN;
            // The ground block on top stays what it was (grass, gravel, sand, stone); raised columns get it too.
            int topBlock = Column.isGround(now.surface) ? now.surface : blockIndex(mine ? surface : "Soil_Grass", "Soil_Grass");
            String subId = Column.id(now.sub);
            int subBlock = Column.isGround(now.sub) && TerraformBlocks.isGround(subId) && !subId.startsWith("Soil_Grass")
                ? now.sub : Column.subsoilFor(topBlock);
            // Natural growth above the new ground goes; it would float or be buried otherwise.
            for (int y = t + 1; y <= Math.max(now.top, n) + GROWTH && y < NativeSnapshotStore.MAX_Y; y++) {
                int id = ChunkSectionBlockUtil.blockId(world, x, y, z);
                if (id == 0) continue;
                // Grass blades stay on ground that keeps its height.
                String name = Column.id(id);
                if (y == t + 1 && t == n && TerraformBlocks.isKeptGrass(name)) continue;
                sel.addEmptyAtWorldPos(x, y, z);
                if (TerraformBlocks.isTreeWood(name)) clearedWood.add(new Vector3i(x, y, z));
                else if (TerraformBlocks.isLeaves(name)) clearedLeaves.add(new Vector3i(x, y, z));
            }
            if (t > n) for (int y = n + 1; y < t; y++) sel.addBlockAtWorldPos(x, y, z, y >= t - 2 ? subBlock : fill, 0, FillerBlockUtil.NO_FILLER, 0);
            else if (t < n && t - 1 > com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y) sel.addBlockAtWorldPos(x, t - 1, z, subBlock, 0, FillerBlockUtil.NO_FILLER, 0);
            sel.addBlockAtWorldPos(x, t, z, topBlock, 0, FillerBlockUtil.NO_FILLER, 0);
            return true;
        }
    }

    /** One column as it is now. */
    record Column(int ground, int top, int surface, int sub, boolean editable, boolean growth) {
        static Column read(World world, int x, int z) {
            int top = Math.min(ChunkSectionBlockUtil.columnHeight(world, x, z), NativeSnapshotStore.MAX_Y - 1);
            if (top < com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y) return new Column(TerraformLevel.UNKNOWN, top, 0, 0, false, false);
            int ground = TerraformLevel.UNKNOWN;
            for (int y = top; y > Math.max(com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y, top - GROUND_SEARCH); y--) {
                if (isGround(ChunkSectionBlockUtil.blockId(world, x, y, z))) { ground = y; break; }
            }
            if (ground == TerraformLevel.UNKNOWN) return new Column(ground, top, 0, 0, false, false);
            int surface = ChunkSectionBlockUtil.blockId(world, x, ground, z);
            boolean editable = TerraformBlocks.isGround(id(surface)) && !hasFluid(world, x, ground + 1, z)
                && !hasFluid(world, x, ground, z), growth = false;
            // Crops on tilled soil are someone's farm; wild crops (wheat, berry bushes) are growth like any plant.
            boolean farmed = TerraformBlocks.isTilled(id(ChunkSectionBlockUtil.blockId(world, x, ground, z)));
            for (int y = ground + 1; editable && y <= Math.min(top + GROWTH, NativeSnapshotStore.MAX_Y - 1); y++) {
                int id = ChunkSectionBlockUtil.blockId(world, x, y, z);
                if (id == 0) continue;
                String name = id(id);
                if (!TerraformBlocks.isGrowth(name) || farmed && TerraformBlocks.isCrop(name)) editable = false;
                else if (!(y == ground + 1 && TerraformBlocks.isKeptGrass(name))) growth = true;
            }
            return new Column(ground, top, surface, ChunkSectionBlockUtil.blockId(world, x, ground - 1, z), editable, growth);
        }

        /** Highest full cube block (road paving under lamps and fences). */
        static int solidTop(World world, int x, int z) {
            int top = Math.min(ChunkSectionBlockUtil.columnHeight(world, x, z), NativeSnapshotStore.MAX_Y - 1);
            for (int y = top; y > Math.max(com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y, top - 16); y--) {
                var type = ChunkSectionBlockUtil.blockType(world, x, y, z);
                if (type != null && type.isCubeDrawType()) return y;
            }
            return TerraformLevel.UNKNOWN;
        }

        static boolean hasFluid(World world, int x, int y, int z) {
            if (y < com.hexvane.eterniamod.housing.relocation.NativeSnapshotStore.MIN_Y || y >= NativeSnapshotStore.MAX_Y) return false;
            var section = ChunkSectionBlockUtil.sectionRefAt(world, x, y, z);
            if (section == null) return true;
            var fluids = world.getChunkStore().getStore().getComponent(section, FluidSection.getComponentType());
            return fluids != null && fluids.getFluidId(x, y, z) != Fluid.EMPTY_ID;
        }

        static String id(int index) {
            var type = BlockType.getAssetMap().getAsset(index);
            return type == null ? "" : type.getId();
        }

        /** Any full solid block that is not a plant, tree or rubble: grass, dirt, gravel, sand, stone, ore. */
        static boolean isGround(int index) {
            if (index == 0) return false;
            var type = BlockType.getAssetMap().getAsset(index);
            return type != null && type.isCubeDrawType() && type.getMaterial().name().equals("Solid") && !TerraformBlocks.isGrowth(type.getId());
        }
        static boolean isNatural(int index) { return TerraformBlocks.isNatural(id(index)); }
        static boolean isTopsoil(int index) { return index != 0 && TerraformBlocks.isTopsoil(id(index)); }
        static int subsoilFor(int topIndex) { return blockIndex(TerraformBlocks.subsoilFor(id(topIndex)), "Soil_Dirt"); }
    }

    static int blockIndex(String id, String fallback) {
        int index = BlockType.getAssetMap().getIndex(id);
        if (index < 0) index = BlockType.getAssetMap().getIndex(fallback);
        if (index < 0) throw new IllegalStateException("Unknown block " + id);
        return index;
    }

    /** Groups of at most {@code size} column indices, in row order. */
    static List<List<Integer>> slices(TerraformField.Grid grid, int size) {
        List<Integer> all = new ArrayList<>(grid.size());
        for (int i = 0; i < grid.size(); i++) all.add(i);
        return slices(all, size);
    }

    static List<List<Integer>> slices(Collection<Integer> indices, int size) {
        List<List<Integer>> out = new ArrayList<>();
        List<Integer> current = new ArrayList<>(size);
        for (int i : indices) { current.add(i); if (current.size() == size) { out.add(current); current = new ArrayList<>(size); } }
        if (!current.isEmpty()) out.add(current);
        return out;
    }

    /** Loads every chunk and section under the grid. Background thread. */
    static void load(World world, TerraformField.Grid g) {
        load(world, new PlotRect(g.minX, g.minZ, g.width, g.depth));
    }

    private static void load(World world, PlotRect area) {
        if (world.isInThread()) throw new IllegalStateException("Terrain chunks must be prepared off the world thread");
        PlotRect chunks = coveringChunks(area);
        var loads = new ArrayList<CompletableFuture<?>>();
        for (int x = chunks.x(); x < chunks.endX(); x++) for (int z = chunks.z(); z < chunks.endZ(); z++) loads.add(world.getChunkStore().getChunkReferenceAsync(ChunkUtil.indexChunk(x, z), GetChunkFlags.SET_TICKING));
        CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).join();
        loads.clear();
        int sy1 = Math.floorDiv(NativeSnapshotStore.MAX_Y - 1, ChunkUtil.SIZE);
        for (int x = chunks.x(); x < chunks.endX(); x++) for (int z = chunks.z(); z < chunks.endZ(); z++) for (int y = 0; y <= sy1; y++) loads.add(world.getChunkStore().getChunkSectionReferenceAsync(x, y, z, GetChunkFlags.SET_TICKING));
        CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).join();
    }

    static PlotRect coveringChunks(PlotRect blocks) {
        int x = Math.floorDiv(blocks.x(), ChunkUtil.SIZE), z = Math.floorDiv(blocks.z(), ChunkUtil.SIZE);
        return new PlotRect(x, z, Math.floorDiv(blocks.endX() - 1, ChunkUtil.SIZE) - x + 1,
            Math.floorDiv(blocks.endZ() - 1, ChunkUtil.SIZE) - z + 1);
    }

    /** Runs {@code work} on the world thread and waits for it. Background thread only. */
    static <T> T on(World world, Supplier<T> work) {
        if (world.isInThread()) throw new IllegalStateException("Plot terraform must not wait on the world thread");
        return CompletableFuture.supplyAsync(work, world).join();
    }
}

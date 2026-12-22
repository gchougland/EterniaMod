package com.hexvane.eterniamod.hexmap;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.protocol.packets.worldmap.MapImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A claim redraws only the tiles it touches, and viewers who see a tile the same way share one picture. */
class HexMapSharedTilesTest {
    private static final HexLattice L = HexLattice.DEFAULT;

    private static HexLandView.PlotInfo plot(UUID owner, int q, int r) {
        return new HexLandView.PlotInfo(UUID.randomUUID(), HexLandView.OwnerKind.PLAYER, owner, null, PlotCells.of(L, List.of(new HexCoord(q, r))));
    }

    private static HexLandView view(List<HexLandView.PlotInfo> plots) { return new HexLandView("housing", L, Set.of(), Set.of(), Set.of(), plots); }

    private static MapImage ground(long seed) {
        int[] p = new int[96 * 96];
        for (int i = 0; i < p.length; i++) { seed = seed * 6364136223846793005L + 1442695040888963407L; p[i] = (0x40 + (int) (seed >>> 60)) << 24 | (0x80 + (int) (seed >>> 59 & 31)) << 16 | 0x3CFF; }
        return HexMapPixels.pack(96, 96, p);
    }

    private static void show(HexMapOverlayService.WorldState state, HexLandView view, Map<UUID, String> names) {
        state.setView(view);
        state.candidates = HexMapOverlayService.candidateTiles(view);
        state.refreshLabels(List.of(), p -> names.get(p.plotId()));
    }

    private static Map<Long, Long> stamps(HexMapOverlayService.WorldState state, HexLandView view) {
        Map<Long, Long> out = new HashMap<>();
        for (long i : HexMapOverlayService.candidateTiles(view)) out.put(i, state.stamps.stamp(ChunkUtil.xOfChunkIndex(i), ChunkUtil.zOfChunkIndex(i)));
        return out;
    }

    @Test
    void aClaimOrANameRedrawsOnlyItsOwnLand() {
        UUID owner = UUID.randomUUID();
        var home = plot(owner, 0, 0);
        var far = plot(UUID.randomUUID(), 12, 0);
        var names = new HashMap<UUID, String>(Map.of(home.plotId(), "HOME"));
        var state = new HexMapOverlayService.WorldState();
        show(state, view(List.of(home)), names);
        var before = stamps(state, state.view);

        show(state, view(List.of(home, far)), names);
        var claimed = stamps(state, state.view);
        before.forEach((tile, stamp) -> assertEquals(stamp, claimed.get(tile), "a claim far away leaves this home's tiles alone"));

        names.put(far.plotId(), "FAR");
        show(state, view(List.of(home, far)), names);
        var named = stamps(state, state.view);
        before.forEach((tile, stamp) -> assertEquals(stamp, named.get(tile)));
        assertNotEquals(claimed, named, "the named plot is drawn again");

        // A sold plot, and one that changed hands.
        var sold = new HexLandView.PlotInfo(home.plotId(), home.ownerKind(), UUID.randomUUID(), null, home.cells());
        show(state, view(List.of(sold, far)), names);
        var changed = stamps(state, state.view);
        before.forEach((tile, stamp) -> assertNotEquals(stamp, changed.get(tile), "a new owner is drawn on every tile of the plot"));
    }

    @Test
    void strangersShareAPictureAndItMatchesTheirOwn() {
        UUID owner = UUID.randomUUID();
        List<HexLandView.PlotInfo> plots = new ArrayList<>();
        plots.add(plot(owner, 0, 0));
        var names = new HashMap<UUID, String>();
        for (int q = 1; q < 12; q++) for (int r = 0; r < 12; r++) plots.add(plot(UUID.randomUUID(), q, r));
        for (var p : plots) names.put(p.plotId(), "NAME " + (p.plotId().hashCode() & 511));
        var state = new HexMapOverlayService.WorldState();
        show(state, view(plots), names);
        var base = ground(7);
        var mine = HexLandView.Viewer.browsing(owner, null);
        var one = HexLandView.Viewer.browsing(UUID.randomUUID(), null);
        var two = HexLandView.Viewer.browsing(UUID.randomUUID(), null);
        long[] tiles = state.candidates.toLongArray();
        int differ = 0, bytes = 0;
        long started = System.nanoTime();
        for (long tile : tiles) {
            String a = HexMapOverlayService.look(state, tile, new HashMap<>(), one), b = HexMapOverlayService.look(state, tile, new HashMap<>(), two);
            assertEquals(a, b);
            for (var viewer : List.of(mine, one)) {
                var key = new HexMapOverlayService.PaintKey(tile, HexMapOverlayService.look(state, tile, new HashMap<>(), viewer));
                HexMapOverlayService.paintShared(state, new HexMapOverlayService.PaintRequest(key, base, viewer));
            }
            if (!a.equals(HexMapOverlayService.look(state, tile, new HashMap<>(), mine))) differ++;
        }
        double ms = (System.nanoTime() - started) / 1e6;
        assertTrue(differ > 0 && differ < tiles.length / 4, "only tiles near your own plot look different to you: " + differ + " of " + tiles.length);
        for (long tile : tiles) {
            int x = ChunkUtil.xOfChunkIndex(tile), z = ChunkUtil.zOfChunkIndex(tile);
            for (var viewer : List.of(mine, two)) {
                var alone = new HexMapOverlayService.WorldState();
                if ((tile & 7) != 0) continue;   // a fresh drawing of an eighth of the tiles is plenty
                show(alone, state.view, names);
                var expected = HexMapOverlayService.paintTile(alone, base, x, z, 0, viewer);
                var shared = state.shared.get(tile).looks().get(HexMapOverlayService.look(state, tile, new HashMap<>(), viewer)).orElse(null);
                if (expected == null) assertNull(shared);
                else { assertArrayEquals(HexMapPixels.unpack(expected), HexMapPixels.unpack(shared)); bytes = Math.max(bytes, shared.computeSize()); }
            }
        }
        System.out.printf("MAP %d tiles, %.2f ms each, %d differ for the owner, largest %d bytes%n", tiles.length, ms / tiles.length / 2, differ, bytes);
    }

    @Test
    void aRequestFromBeforeTheLandChangedIsNotShared() {
        UUID owner = UUID.randomUUID();
        var home = plot(owner, 0, 0);
        var state = new HexMapOverlayService.WorldState();
        show(state, view(List.of(home)), Map.of());
        long tile = state.candidates.iterator().nextLong();
        var viewer = HexLandView.Viewer.browsing(owner, null);
        var request = new HexMapOverlayService.PaintRequest(new HexMapOverlayService.PaintKey(tile, HexMapOverlayService.look(state, tile, new HashMap<>(), viewer)), ground(1), viewer);
        state.asked.add(request.key());
        show(state, view(List.of(new HexLandView.PlotInfo(home.plotId(), home.ownerKind(), UUID.randomUUID(), null, home.cells()))), Map.of());
        HexMapOverlayService.paintShared(state, request);
        assertNull(state.shared.get(tile));
        assertTrue(state.asked.isEmpty(), "it can be asked for again");
    }

    @Test
    void aPictureNeverReachesSomeoneWhoSeesTheTileDifferently() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), guild = UUID.randomUUID();
        var left = plot(a, 0, 0);
        var right = plot(b, 1, 0);
        var estate = new HexLandView.PlotInfo(UUID.randomUUID(), HexLandView.OwnerKind.GUILD, guild, guild, PlotCells.of(L, List.of(new HexCoord(0, 1))));
        var viewers = List.of(HexLandView.Viewer.browsing(a, null), HexLandView.Viewer.browsing(b, null),
            HexLandView.Viewer.browsing(UUID.randomUUID(), guild), HexLandView.Viewer.browsing(UUID.randomUUID(), null));
        var state = new HexMapOverlayService.WorldState();
        show(state, view(List.of(left, right, estate)), Map.of());
        var base = ground(3);
        for (long tile : state.candidates) for (var viewer : viewers)
            HexMapOverlayService.paintShared(state, new HexMapOverlayService.PaintRequest(new HexMapOverlayService.PaintKey(tile, HexMapOverlayService.look(state, tile, new HashMap<>(), viewer)), base, viewer));

        // A claim elsewhere keeps these pictures, whatever order the plots are listed in afterwards.
        show(state, view(List.of(plot(UUID.randomUUID(), 14, 0), estate, right, left)), Map.of());
        int kept = 0;
        for (long tile : state.shared.keySet()) {
            int x = ChunkUtil.xOfChunkIndex(tile), z = ChunkUtil.zOfChunkIndex(tile);
            var shared = state.shared.get(tile);
            if (shared.stamp() != state.stamps.stamp(x, z)) continue;
            kept++;
            for (var viewer : viewers) {
                var expected = HexMapOverlayService.paintTile(state, base, x, z, shared.stamp(), viewer);
                var stored = shared.looks().get(HexMapOverlayService.look(state, tile, new HashMap<>(), viewer));
                assertNotNull(stored);
                if (expected == null) assertTrue(stored.isEmpty());
                else assertArrayEquals(HexMapPixels.unpack(expected), HexMapPixels.unpack(stored.orElseThrow()));
            }
        }
        assertTrue(kept > 4, "pictures are kept: " + kept);
    }
}

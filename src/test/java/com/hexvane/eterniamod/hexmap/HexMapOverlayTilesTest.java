package com.hexvane.eterniamod.hexmap;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.boundary.HexBorderRelation;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hypixel.hytale.math.util.ChunkUtil;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Every map tile a plot's outline crosses is painted with that outline, for the owner and for a neighbour. */
class HexMapOverlayTilesTest {
    private static final int GRASS = 0x5A8A3CFF;

    @Test void everyTileUnderAPlotOutlineCarriesTheOutline() {
        HexLattice lattice = HexLattice.DEFAULT;
        UUID owner = UUID.randomUUID(), neighbour = UUID.randomUUID();
        var home = new HexLandView.PlotInfo(UUID.randomUUID(), HexLandView.OwnerKind.PLAYER, owner, null,
            PlotCells.of(lattice, List.of(HexCoord.ORIGIN, new HexCoord(1, 0), new HexCoord(0, 1))));
        var next = new HexLandView.PlotInfo(UUID.randomUUID(), HexLandView.OwnerKind.PLAYER, neighbour, null,
            PlotCells.of(lattice, List.of(new HexCoord(-2, 0))));
        var view = new HexLandView("housing", lattice, Set.of(new HexCoord(-1, 0)), Set.of(), Set.of(), List.of(home, next));
        var state = new HexMapOverlayService.WorldState();
        state.setView(view);
        state.refreshLabels(List.of(), plot -> null);

        for (int size : new int[] {16, 32}) {
            int[] grass = new int[size * size];
            Arrays.fill(grass, GRASS);
            var base = HexMapPixels.pack(size, size, grass);
            int outlined = 0;
            for (long index : HexMapOverlayService.candidateTiles(view)) {
                int cx = ChunkUtil.xOfChunkIndex(index), cz = ChunkUtil.zOfChunkIndex(index);
                var geometry = HexMapPainter.geometry(cx, cz, size, size, state::keyAt);
                boolean crossed = false;
                for (byte kind : geometry.kinds()) crossed |= kind == HexMapPainter.KIND_BORDER;
                if (!crossed) continue;
                outlined++;
                var tile = HexMapOverlayService.paintTile(state, base, cx, cz, 0, HexLandView.Viewer.browsing(owner, null));
                assertNotNull(tile, "tile " + cx + "," + cz + " is painted");
                int[] pixels = HexMapPixels.unpack(tile);
                for (int i = 0; i < pixels.length; i++) {
                    if (geometry.kinds()[i] != HexMapPainter.KIND_BORDER) continue;
                    int key = geometry.keys()[i];
                    var plot = view.plots().get(state.slotPlots.get(key));
                    int rgb = (plot.plotId().equals(home.plotId()) ? HexBorderRelation.MINE : HexBorderRelation.OTHER_PLAYER).color();
                    assertEquals((rgb << 8) | 0xFF, pixels[i], "border pixel " + i + " of tile " + cx + "," + cz + " at " + size + " px");
                }
            }
            assertTrue(outlined > 8, "the outlines cross many tiles: " + outlined);
        }
    }
}

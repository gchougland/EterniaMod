package com.hexvane.eterniamod.housing.relocation;

import static org.junit.jupiter.api.Assertions.*;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotCells;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class StepAsideTest {
    private static final HexLattice L = HexLattice.DEFAULT;

    private static NativeSnapshotStore.Bounds box(PlotCells cells) {
        var r = cells.bounds();
        return new NativeSnapshotStore.Bounds(r.x(), 0, r.z(), r.endX() + 1, 1, r.endZ() + 1);
    }

    private static void assertClearOutside(PlotCells cells, int[] spot) {
        assertNotNull(spot);
        for (int dx = -StepAside.MARGIN; dx <= StepAside.MARGIN; dx++)
            for (int dz = -StepAside.MARGIN; dz <= StepAside.MARGIN; dz++)
                assertFalse(cells.containsColumn(spot[0] + dx, spot[1] + dz), "spot touches the land");
    }

    @Test
    void someoneInTheMiddleOfOneHexIsPutJustPastItsEdge() {
        var cells = PlotCells.of(L, List.of(HexCoord.ORIGIN));
        int x = (int) Math.floor(L.centerX(HexCoord.ORIGIN)), z = (int) Math.floor(L.centerZ(HexCoord.ORIGIN));
        var spot = StepAside.spotOutside(ColumnMask.of(cells), box(cells), x, z);
        assertClearOutside(cells, spot);
        double distance = Math.hypot(spot[0] - x, spot[1] - z);
        assertTrue(distance < 30, "moved " + distance + " blocks, more than a hex");
    }

    @Test
    void someoneNearAnEdgeMovesOnlyAFewBlocks() {
        var cells = PlotCells.of(L, List.of(HexCoord.ORIGIN));
        int z = (int) Math.floor(L.centerZ(HexCoord.ORIGIN)), x = (int) Math.floor(L.centerX(HexCoord.ORIGIN));
        while (cells.containsColumn(x + 1, z)) x++;
        var spot = StepAside.spotOutside(ColumnMask.of(cells), box(cells), x, z);
        assertClearOutside(cells, spot);
        assertTrue(Math.hypot(spot[0] - x, spot[1] - z) <= StepAside.MARGIN + 2);
    }

    @Test
    void theLargestPlotStillHasASpotForSomeoneAtItsMiddle() {
        List<HexCoord> blob = new ArrayList<>();
        for (int q = -5; q <= 5 && blob.size() < PlotCells.MAX_CELLS; q++)
            for (int r = -5; r <= 5 && blob.size() < PlotCells.MAX_CELLS; r++)
                if (Math.abs(q + r) <= 5) blob.add(new HexCoord(q, r));
        var cells = PlotCells.of(L, blob);
        int x = (int) Math.floor(L.centerX(HexCoord.ORIGIN)), z = (int) Math.floor(L.centerZ(HexCoord.ORIGIN));
        assertClearOutside(cells, StepAside.spotOutside(ColumnMask.of(cells), box(cells), x, z));
    }

    @Test
    void aRectanglePlotUsesItsBox() {
        var bounds = new NativeSnapshotStore.Bounds(0, 0, 0, 40, 64, 40);
        var spot = StepAside.spotOutside(ColumnMask.ALL, bounds, 20, 5);
        assertNotNull(spot);
        assertTrue(spot[0] < -StepAside.MARGIN || spot[0] >= 40 + StepAside.MARGIN || spot[1] < -StepAside.MARGIN || spot[1] >= 40 + StepAside.MARGIN);
        assertEquals(20, spot[0]);
    }
}

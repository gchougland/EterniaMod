package com.hexvane.eterniamod.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlotRolesTest {
    private static final HexCoord HOME = new HexCoord(0, 0), EAST = new HexCoord(1, 0), WEST = new HexCoord(-1, 0), FAR = new HexCoord(2, 0);
    private static final int MAX_HOUSE = 4;

    private static PlotCells cells(HexCoord... cells) { return PlotCells.of(HexLattice.DEFAULT, List.of(cells)); }

    private static PlotRoles fresh(HexCoord... cells) { return PlotRoles.resolve(cells(cells), "", Set.of(), null); }

    /** WEST and HOME are house hexagons, EAST is a production hexagon. */
    private static PlotRoles mixed() {
        return PlotRoles.resolve(cells(HOME, EAST, WEST), fresh(HOME).text(), Set.of(), Map.of(EAST, Role.PRODUCTION, WEST, Role.HOUSE));
    }

    @Test
    void aHexChangesKindWhileThereIsRoomAndTheHouseHexesStayTogether() {
        var plot = mixed();
        assertNull(plot.canChange(WEST, MAX_HOUSE));
        var after = plot.changed(WEST);
        assertEquals(Role.PRODUCTION, after.of(WEST));
        assertEquals(after.all(), PlotRoles.resolve(cells(HOME, EAST, WEST), after.text(), Set.of(), null).all(), "the kinds are saved");
        assertEquals(plot.all(), after.changed(WEST).all(), "and back again");
        assertEquals("roleLastHouse", after.canChange(HOME, MAX_HOUSE));
        assertEquals("swapNotOwn", plot.canChange(FAR, MAX_HOUSE));
        assertEquals("swapNotOwn", plot.canChange(null, MAX_HOUSE));
        assertEquals("roleHouseFull", plot.canChange(EAST, 2));
        var line = plot.changed(EAST);
        assertEquals("swapHouseTouch", line.canChange(HOME, MAX_HOUSE), "WEST and EAST would no longer touch");
    }

    @Test
    void aHexIsPickedUpUnlessTheHouseHexesWouldComeApart() {
        var plot = mixed();
        assertNull(plot.canPickUp(EAST));
        assertNull(plot.canPickUp(WEST));
        var left = plot.without(WEST);
        assertEquals(Role.HOUSE, left.of(HOME));
        assertEquals(Role.PRODUCTION, left.of(EAST));
        assertEquals("roleLastHouse", left.canPickUp(HOME));
        assertEquals("houseApart", plot.changed(EAST).canPickUp(HOME));
        assertEquals("swapNotOwn", plot.canPickUp(FAR));
    }

    @Test
    void aNewPlotIsAllHouseHexagons() {
        var one = fresh(HOME);
        assertEquals(1, one.count(Role.HOUSE));
        assertEquals(0, one.count(Role.PRODUCTION));
        var three = fresh(HOME, EAST, WEST);
        assertEquals(3, three.count(Role.HOUSE));
    }

    @Test
    void aNewHexMayBeEitherKindAndIsProductionUnlessChosen() {
        var plot = fresh(HOME);
        assertNull(plot.canAddAs(EAST, Role.PRODUCTION, MAX_HOUSE));
        assertNull(plot.canAddAs(EAST, Role.HOUSE, MAX_HOUSE));
        assertEquals(Role.PRODUCTION, plot.suggested(EAST, MAX_HOUSE));
        var grown = PlotRoles.resolve(cells(HOME, EAST), plot.text(), Set.of(), null);
        assertEquals(Role.HOUSE, grown.of(HOME));
        assertEquals(Role.PRODUCTION, grown.of(EAST));
    }

    @Test
    void anAddedHexagonBecomesWhatThePlayerChoseAndStaysThat() {
        var two = PlotRoles.resolve(cells(HOME, EAST), fresh(HOME).text(), Set.of(), null);
        assertNull(two.canAddAs(WEST, Role.HOUSE, MAX_HOUSE));
        var three = PlotRoles.resolve(cells(HOME, EAST, WEST), two.text(), Set.of(), Map.of(WEST, Role.HOUSE));
        assertEquals(Role.HOUSE, three.of(WEST));
        assertEquals(Role.PRODUCTION, three.of(EAST));
        // Read again later, with nothing chosen: every hexagon keeps its kind.
        var again = PlotRoles.resolve(cells(HOME, EAST, WEST), three.text(), Set.of(), null);
        assertEquals(three.all(), again.all());
        var recovered = PlotRoles.resolve(three.cells(), two.withAddedCell(WEST, Role.HOUSE).text(), Set.of(), null);
        assertEquals(three.all(), recovered.all());
    }

    @Test
    void aHouseHexagonMustTouchAHouseHexagon() {
        var two = PlotRoles.resolve(cells(HOME, EAST), fresh(HOME).text(), Set.of(), null);
        // FAR touches the production hexagon at EAST only.
        assertEquals("roleHouseTouch", two.canAddAs(FAR, Role.HOUSE, MAX_HOUSE));
        assertNull(two.canAddAs(FAR, Role.PRODUCTION, MAX_HOUSE));
    }

    @Test
    void theTwoKindsHaveTheirOwnLimits() {
        // A house hexagon with six production hexagons in a row east of it.
        var list = new ArrayList<HexCoord>();
        for (int q = 0; q <= 6; q++) list.add(new HexCoord(q, 0));
        var full = PlotRoles.resolve(PlotCells.of(HexLattice.DEFAULT, list), fresh(HOME).text(), Set.of(), null);
        assertEquals(6, full.count(Role.PRODUCTION));
        assertEquals(1, full.count(Role.HOUSE));
        assertEquals("roleProductionFull", full.canAddAs(new HexCoord(7, 0), Role.PRODUCTION, MAX_HOUSE));
        // Production being full does not stop a house hexagon, and it is what gets suggested.
        assertNull(full.canAddAs(WEST, Role.HOUSE, MAX_HOUSE));
        assertEquals(Role.HOUSE, full.suggested(WEST, MAX_HOUSE));
        assertEquals("roleHouseFull", full.canAddAs(WEST, Role.HOUSE, 1));
    }

    @Test
    void rolesFollowAPlotThatMoved() {
        var before = PlotRoles.resolve(cells(HOME, EAST, WEST), fresh(HOME).text(), Set.of(), Map.of(EAST, Role.PRODUCTION, WEST, Role.HOUSE));
        HexCoord shift = new HexCoord(10, -4);
        var after = PlotRoles.resolve(cells(HOME.plus(shift), EAST.plus(shift), WEST.plus(shift)), before.text(), Set.of(), null);
        for (HexCoord cell : List.of(HOME, EAST, WEST)) assertEquals(before.of(cell), after.of(cell.plus(shift)));
    }

    @Test
    void sellingEitherStartingHexagonPreservesTheOtherRoleAndAllowsRebuilding() {
        var two = PlotRoles.resolve(cells(HOME, EAST), fresh(HOME).text(), Set.of(), null);
        var justHouse = PlotRoles.resolve(cells(HOME), two.text(), Set.of(), null);
        assertEquals(Role.HOUSE, justHouse.of(HOME));
        assertNull(justHouse.canAddAs(EAST, Role.PRODUCTION, MAX_HOUSE));
        var justProduction = PlotRoles.resolve(cells(EAST), two.text(), Set.of(), null);
        var reloaded = PlotRoles.resolve(cells(EAST), justProduction.text(), Set.of(), null);
        assertEquals(Role.PRODUCTION, reloaded.of(EAST));
        assertEquals(0, reloaded.count(Role.HOUSE));
        assertNull(reloaded.canAddAs(HOME, Role.HOUSE, MAX_HOUSE));
        assertEquals("roleHouseTouch", reloaded.canAddAs(WEST, Role.HOUSE, MAX_HOUSE));
        var restored = PlotRoles.resolve(cells(HOME, EAST), reloaded.text(), Set.of(), Map.of(HOME, Role.HOUSE));
        assertEquals(two.all(), restored.all());
    }

    @Test
    void movingOverTheOldSiteOrReshapingPreservesTheProductionHexagon() {
        var source = PlotRoles.resolve(cells(HOME,EAST,FAR), fresh(HOME).text(), Set.of(), Map.of(EAST,Role.HOUSE,FAR,Role.PRODUCTION));
        var overlapping = source.movedTo(cells(WEST,HOME,EAST));
        assertEquals(Role.PRODUCTION,overlapping.of(EAST));
        assertEquals(Role.HOUSE,overlapping.of(HOME));
        var third = new HexCoord(0,1);
        var bent = source.movedTo(cells(HOME,EAST,third));
        var reloaded = PlotRoles.resolve(bent.cells(),bent.text(),Set.of(),null);
        assertEquals(Role.PRODUCTION,reloaded.of(third));
        assertEquals(2,reloaded.count(Role.HOUSE));
    }

    @Test
    void whereTheHouseStandsIsAlwaysAHouseHexagon() {
        var two = PlotRoles.resolve(cells(HOME, EAST), fresh(HOME).text(), Set.of(), null);
        var healed = PlotRoles.resolve(cells(HOME, EAST), two.text(), Set.of(EAST), null);
        assertEquals(Role.HOUSE, healed.of(EAST));
    }
}

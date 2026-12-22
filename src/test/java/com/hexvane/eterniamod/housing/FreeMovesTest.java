package com.hexvane.eterniamod.housing;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FreeMovesTest {
    @Test void theSwitchIsRememberedAfterARestart(@TempDir Path folder) throws Exception {
        var marker = folder.resolve("data").resolve("free-plot-moves");
        var moves = new FreeMoves(marker);
        assertFalse(moves.on());
        assertTrue(moves.set(true));
        assertFalse(moves.set(true));
        assertTrue(new FreeMoves(marker).on());
        assertTrue(moves.set(false));
        assertFalse(new FreeMoves(marker).on());
    }
}

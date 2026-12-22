package com.hexvane.eterniamod.housing;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClaimClosuresTest {
    @Test void aClosedWorldStaysClosedAfterARestart(@TempDir Path folder) throws Exception {
        var file = folder.resolve("data").resolve("closed-claims.json");
        var closures = new ClaimClosures(file);
        closures.load();
        assertFalse(closures.isClosed("hub"));
        assertTrue(closures.set("hub", true));
        assertFalse(closures.set("hub", true));
        var restarted = new ClaimClosures(file);
        restarted.load();
        assertTrue(restarted.isClosed("hub"));
        assertFalse(restarted.isClosed("housing1"));
        assertTrue(restarted.set("hub", false));
        assertFalse(restarted.isClosed("hub"));
    }

    @Test void aFailedSaveChangesNothing(@TempDir Path folder) throws Exception {
        var blocker = Files.writeString(folder.resolve("data"), "not a folder");
        var closures = new ClaimClosures(blocker.resolve("closed-claims.json"));
        assertThrows(java.io.IOException.class, () -> closures.set("hub", true));
        assertFalse(closures.isClosed("hub"));
    }
}

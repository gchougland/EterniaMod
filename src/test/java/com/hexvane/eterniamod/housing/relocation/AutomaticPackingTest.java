package com.hexvane.eterniamod.housing.relocation;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AutomaticPackingTest {
    @Test void aPlayerStillOnThePlotAtTimeoutPreventsPacking() {
        for (int attempt = 0; attempt < 30; attempt++)
            assertTrue(NativeRelocationCoordinator.waitForEvacuation(true, attempt));
        assertThrows(IllegalStateException.class, () -> NativeRelocationCoordinator.waitForEvacuation(true, 30));
        assertFalse(NativeRelocationCoordinator.waitForEvacuation(false, 30));
    }
}

package com.hexvane.eterniamod.activities;

import com.hypixel.hytale.codec.ExtraInfo;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdventurePlacementSectionTest {
    @Test void savingAndLaterEditsKeepIndependentSectionPositions() {
        var section = new AdventurePlacementSection();
        var first = new Vector3i(-32, 64, 96);
        var last = new Vector3i(-1, 95, 127);
        section.mark(first);
        section.mark(first);
        var snapshot = section.clone();
        section.mark(last);
        assertFalse(snapshot.contains(last));
        var saved = AdventurePlacementSection.CODEC.encode(section, new ExtraInfo());
        var restored = AdventurePlacementSection.CODEC.decode(saved, new ExtraInfo());
        assertTrue(restored.contains(first));
        assertTrue(restored.contains(last));
        assertFalse(restored.contains(new Vector3i(last).sub(1, 0, 0)));
        assertFalse(new AdventurePlacementSection().contains(first));
    }
}

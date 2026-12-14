package com.hexvane.eterniamod.wildland;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hypixel.hytale.server.core.asset.type.attitude.Attitude;
import org.junit.jupiter.api.Test;

class ClaimedAnimalsTest {
    @Test
    void onlyCreaturesHostileToPlayersCanBeFoughtOnSomeoneElsesLand() {
        assertFalse(ClaimedAnimals.guarded(Attitude.HOSTILE));
        for (Attitude attitude : Attitude.values()) if (attitude != Attitude.HOSTILE) assertTrue(ClaimedAnimals.guarded(attitude), attitude.name());
    }
}

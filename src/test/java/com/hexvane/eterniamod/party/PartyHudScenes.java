package com.hexvane.eterniamod.party;

import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import java.util.List;
import java.util.UUID;

/** The party HUD's real commands for the render check: a leader, two hurt members and one away. */
public final class PartyHudScenes {
    private PartyHudScenes() {}

    public static UICommandBuilder hud() {
        UUID world = UUID.randomUUID();
        long now = System.currentTimeMillis();
        return PartyHud.commands(List.of(
            new PartyHud.Mate("Gibson", true, new PartyRuntime.Health(100, 100, world, now)),
            new PartyHud.Mate("Mira", false, new PartyRuntime.Health(42, 100, world, now)),
            new PartyHud.Mate("Tobble", false, new PartyRuntime.Health(17, 100, world, now)),
            new PartyHud.Mate("Wren", false, null)));
    }
}

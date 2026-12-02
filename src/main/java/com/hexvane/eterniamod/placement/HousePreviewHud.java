package com.hexvane.eterniamod.placement;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;

/** Return instructions stay visible for the whole walk around a house preview. */
public final class HousePreviewHud extends CustomUIHud {
    private static final String ID = "eternia:house-preview";

    private HousePreviewHud(PlayerRef player) { super(player, ID, 0); }

    public static void show(Player component, PlayerRef player) {
        component.getHudManager().addCustomHud(player, new HousePreviewHud(player));
    }

    public static void hide(Player component, PlayerRef player) {
        if (component != null && component.getHudManager().getCustomHud(ID) != null)
            component.getHudManager().removeCustomHud(player, ID);
    }

    @Override protected void build(UICommandBuilder commands) {
        commands.append("EterniaMod/HousePreviewHud.ui");
        commands.set("#ReturnHint.TextSpans", Message.translation("eterniamod_ui.eterniamod.ui.buildingplacement.walkHint"));
    }
}

package com.hexvane.eterniamod.placement;

import com.hexvane.eterniamod.ui.ToolHudHotkeyRows;
import com.hexvane.eterniamod.ui.ToolKeybindSlot;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import javax.annotation.Nonnull;

final class PackagingWandHud extends CustomUIHud {
    private static final String ID = "eternia:packagingwand";
    private final PlayerRef viewer;

    private PackagingWandHud(PlayerRef viewer) {
        super(viewer, ID, 0);
        this.viewer = viewer;
    }

    static void setVisible(Player player, PlayerRef viewer, boolean visible) {
        var hud = player.getHudManager();
        if (visible == (hud.getCustomHud(ID) != null)) return;
        if (visible) hud.addCustomHud(viewer, new PackagingWandHud(viewer));
        else hud.removeCustomHud(viewer, ID);
    }

    @Override
    protected void build(@Nonnull UICommandBuilder commands) {
        commands.append("EterniaMod/PackagingWandHud.ui");
        ToolHudHotkeyRows.appendRow(commands, "#ControlRows", 0, ToolKeybindSlot.PRIMARY, Message.raw("Move decoration"), viewer);
        ToolHudHotkeyRows.appendRow(commands, "#ControlRows", 1, ToolKeybindSlot.SECONDARY, Message.raw("Pack decoration away"), viewer);
    }
}

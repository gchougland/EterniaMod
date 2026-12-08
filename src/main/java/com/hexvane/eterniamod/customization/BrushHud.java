package com.hexvane.eterniamod.customization;

import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;

final class BrushHud extends CustomUIHud {
    private static final String ID = "eternia:ground-brush";
    private final String title;
    private final boolean terrain;
    private final boolean mowing;
    private final boolean smooth;
    private int width = 1;

    BrushHud(PlayerRef player, CustomizationCatalog.PathStyle material, boolean mowing, boolean smooth) {
        super(player, ID, 0);
        this.mowing = mowing;
        this.smooth = smooth;
        terrain = material == null && !mowing && !smooth;
        title = smooth ? "Smooth terrain" : terrain ? "Shape ground" : mowing ? "Cut grass" : "Paint " + material.name();
    }

    @Override protected void build(UICommandBuilder commands) {
        commands.append("EterniaMod/GroundBrushHud.ui");
        commands.set("#Title.Text", title);
        commands.set("#Size.Text", sizeLabel());
        commands.set("#Left.Text", smooth ? "Left drag to smooth" : terrain ? "Left drag to raise" : mowing ? "Left drag to cut grass" : "Left drag to paint");
        commands.set("#Right.Text", terrain ? "Right drag to lower" : "Right click to finish");
        commands.set("#Finish.Visible", terrain);
    }

    void size(int width) {
        this.width = width;
        var commands = new UICommandBuilder();
        commands.set("#Size.Text", sizeLabel());
        update(false, commands);
    }

    private String sizeLabel() { return "Diameter: " + width + (width == 1 ? " block" : " blocks"); }

    static void hide(Player component, PlayerRef player) {
        if (component != null && component.getHudManager().getCustomHud(ID) != null)
            component.getHudManager().removeCustomHud(player, ID);
    }
}

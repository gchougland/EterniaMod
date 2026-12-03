package com.hexvane.eterniamod.tutorial;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import java.util.Objects;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/** The walkthrough panel in the Hub: which step this is, who to talk to and why, and an arrow pointing the way. */
final class TutorialHud extends CustomUIHud {
    static final String ID = "eternia:tutorial";

    /** Where the arrow points and how far away the NPC is; null when the NPC is not placed in this world. */
    record Pointer(int frame, int distance) {}

    private TutorialStep shownStep;
    private Pointer shownPointer;
    private java.util.List<String> shownStops = java.util.List.of();
    private boolean drawn;

    TutorialHud(PlayerRef player) { super(player, ID, 0); }

    @Override
    protected void build(@Nonnull UICommandBuilder commands) { commands.append("EterniaMod/TutorialHud.ui"); }

    void refresh(TutorialStep step, @Nullable Pointer pointer, java.util.List<String> stops) {
        if (drawn && step.equals(shownStep) && Objects.equals(pointer, shownPointer) && stops.equals(shownStops)) return;
        boolean sameStep = drawn && step.equals(shownStep) && stops.equals(shownStops);
        shownStops = stops;
        shownStep = step;
        shownPointer = pointer;
        drawn = true;
        update(false, sameStep ? pointerCommands(new UICommandBuilder(), pointer) : commands(step, pointer, stops));
    }

    /** The panel's commands for a step. Package private for the render check in tests. */
    static UICommandBuilder commands(TutorialStep step, @Nullable Pointer pointer, java.util.List<String> stops) {
        var c = new UICommandBuilder();
        var panel = com.hexvane.eterniamod.ui.UiAnchors.size(248, 54 + stops.size() * 18);
        panel.setRight(Value.of(24));
        panel.setBottom(Value.of(240));
        c.setObject("#Tour.Anchor", panel);
        c.clear("#Stops");
        for (int i = 0; i < stops.size(); i++) {
            c.append("#Stops", "EterniaMod/TutorialStop.ui");
            c.set("#Stops[" + i + "] #Name.Text", stops.get(i));
        }
        c.set("#Count.TextSpans", Message.translation(HubDialogue.text("hud.step"))
            .param("number", String.valueOf(step.number())).param("total", String.valueOf(step.total())));
        Message instruction = switch (step.kind()) {
            case MEET_GUIDE -> Message.translation(HubDialogue.text("hud.meetGuide"));
            case MEET_NPC -> Message.translation(HubDialogue.text("hud.visit"))
                .param("name", HubDialogue.name(step.npc()));
            case RETURN_GUIDE -> Message.translation(HubDialogue.text("hud.returnGuide"));
        };
        c.set("#Step.TextSpans", instruction);
        return pointerCommands(c, pointer);
    }

    private static UICommandBuilder pointerCommands(UICommandBuilder c, @Nullable Pointer pointer) {
        c.set("#Pointer.Visible", pointer != null);
        if (pointer == null) return c;
        c.setObject("#Arrow.Background", new PatchStyle(Value.of(arrowTexture(pointer.frame()))));
        c.set("#Distance.TextSpans", pointer.distance() <= 3
            ? Message.translation(HubDialogue.text("hud.here"))
            : Message.translation(HubDialogue.text("hud.distance")).param("distance", String.valueOf(pointer.distance())));
        return c;
    }

    static String arrowTexture(int frame) { return String.format("EterniaMod/Tutorial/Arrow%02d.png", Math.floorMod(frame, TutorialStep.FRAMES)); }
}

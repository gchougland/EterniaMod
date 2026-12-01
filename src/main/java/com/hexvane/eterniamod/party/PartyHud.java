package com.hexvane.eterniamod.party;

import com.hexvane.eterniamod.ui.UiAnchors;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.ui.PatchStyle;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;

/**
 * The small party panel on the left: the other members with a health bar each, greyed with "Away" when they are offline
 * or in another world. Shown only while the player is in a party with someone else. World thread only.
 */
final class PartyHud extends CustomUIHud {
    static final String ID = "eternia:party";
    static final int SLOTS = 7, BAR = 196;
    private static final Set<UUID> SHOWING = ConcurrentHashMap.newKeySet();
    private String sent = "";

    /** One row: a name, whether they lead, and their health when they are here (null means away). */
    record Mate(String name, boolean leader, PartyRuntime.Health health) {
        String signature() { return name + (leader ? "*" : "") + (health == null ? "|away" : "|" + Math.round(health.value()) + "/" + Math.round(health.max())); }
    }

    private PartyHud(PlayerRef player) { super(player, ID, 0); }

    @Override
    protected void build(@Nonnull UICommandBuilder commands) { commands.append("EterniaMod/PartyHud.ui"); }

    static boolean showing(UUID player) { return SHOWING.contains(player); }

    static void forget(UUID player) { SHOWING.remove(player); }

    /** Shows, updates or removes the panel. Sends nothing when nothing changed. */
    static void push(PlayerRef player, List<Mate> mates) {
        var ref = player.getReference();
        if (ref == null || !ref.isValid()) return;
        Player component = ref.getStore().getComponent(ref, Player.getComponentType());
        if (component == null) return;
        var huds = component.getHudManager();
        PartyHud hud = huds.getCustomHud(ID) instanceof PartyHud existing ? existing : null;
        if (mates.isEmpty()) {
            if (hud != null) huds.removeCustomHud(player, ID);
            SHOWING.remove(player.getUuid());
            return;
        }
        if (hud == null) { hud = new PartyHud(player); huds.addCustomHud(player, hud); SHOWING.add(player.getUuid()); }
        var signature = new StringBuilder();
        for (Mate m : mates) signature.append(m.signature()).append(';');
        if (signature.toString().equals(hud.sent)) return;
        hud.sent = signature.toString();
        hud.update(false, commands(mates));
    }

    /** The panel's commands for these rows. Package private for the render check. */
    static UICommandBuilder commands(List<Mate> mates) {
        var c = new UICommandBuilder();
        for (int i = 0; i < SLOTS; i++) {
            String slot = "#Mate" + i;
            boolean on = i < mates.size();
            c.set(slot + ".Visible", on);
            if (!on) continue;
            Mate m = mates.get(i);
            boolean here = m.health() != null;
            c.set(slot + " #MateCrown.Visible", m.leader());
            c.set(slot + " #MateName.TextSpans", Message.raw(m.name()).color(here ? "#f0e8d5" : "#7f8f88"));
            c.set(slot + " #MateState.TextSpans", here
                ? Message.raw(Math.round(m.health().value()) + " / " + Math.round(m.health().max())).color("#b5c3b8")
                : Message.raw("Away").color("#7f8f88"));
            float fraction = here ? m.health().fraction() : 0;
            c.setObject(slot + " #MateFill.Anchor", UiAnchors.size(Math.round(BAR * fraction), 6));
            c.setObject(slot + " #MateFill.Background", new PatchStyle().setColor(Value.of(colour(fraction))));
        }
        return c;
    }

    static String colour(float fraction) { return fraction > 0.5f ? "#6fd08c" : fraction > 0.25f ? "#e3a83a" : "#e0604f"; }
}

package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.SeasonService;
import com.hexvane.eterniamod.ui.UiPresentation;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class PinnedQuestHud extends CustomUIHud {
    private static final String ID = "eternia:pinnedQuest";
    private List<SeasonService.QuestProgress> shown = List.of();

    private PinnedQuestHud(PlayerRef player) { super(player, ID, 0); }
    @Override protected void build(UICommandBuilder c) { c.append("EterniaMod/PinnedQuestHud.ui"); }

    /** One bulk read on the activity worker. Each player can have at most one outstanding world update. */
    static final class Tracker {
        private final Set<UUID> pending = ConcurrentHashMap.newKeySet();
        private final Set<UUID> visible = ConcurrentHashMap.newKeySet();
        private long nextRead;

        void refresh(SeasonService seasons) {
            long now = System.nanoTime();
            if (now < nextRead) return;
            nextRead = now + java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
            var universe = Universe.get();
            if (universe == null) return;
            var online = new HashMap<UUID,PlayerRef>();
            for (var p : universe.getPlayers()) if (p.getWorldUuid() != null) online.put(p.getUuid(), p);
            visible.retainAll(online.keySet());
            var pins = seasons.visiblePinnedQuests(online.keySet());
            online.forEach((id,player) -> {
                var pin = pins.get(id);
                if (pin == null && !visible.contains(id)) return;
                var worldId = player.getWorldUuid();
                var world = worldId == null ? null : universe.getWorld(worldId);
                if (world == null || !world.isAlive() || !pending.add(id)) return;
                try {
                    world.execute(() -> {
                        try {
                            var ref = player.getReference();
                            if (!world.isInThread() || ref == null || !ref.isValid() || ref.getStore() != world.getEntityStore().getStore()) return;
                            var component = ref.getStore().getComponent(ref, Player.getComponentType());
                            if (component == null) return;
                            var huds = component.getHudManager();
                            var hud = huds.getCustomHud(ID) instanceof PinnedQuestHud existing ? existing : null;
                            if (pin == null) {
                                if (hud != null) huds.removeCustomHud(player, ID);
                                visible.remove(id);
                                return;
                            }
                            if (hud == null) { hud = new PinnedQuestHud(player); huds.addCustomHud(player, hud); }
                            visible.add(id);
                            if (!pin.equals(hud.shown)) {
                                var c = new UICommandBuilder();
                                int columns = pin.size() > 3 ? 2 : 1;
                                int lines = Math.ceilDiv(pin.size(), columns);
                                var anchor = com.hexvane.eterniamod.ui.UiAnchors.size(columns * 324, lines * 64);
                                anchor.setRight(com.hypixel.hytale.server.core.ui.Value.of(24));
                                anchor.setBottom(com.hypixel.hytale.server.core.ui.Value.of(160));
                                c.setObject("#TrackedRows.Anchor", anchor);
                                c.clear("#TrackedRows");
                                for (int i = 0; i < pin.size(); i++) {
                                    var progress = pin.get(i);
                                    String line = "#TrackedRows[" + i / columns + "]";
                                    if (i % columns == 0) c.append("#TrackedRows", "EterniaMod/PinnedQuestLine.ui");
                                    c.append(line, "EterniaMod/PinnedQuestRow.ui");
                                    String row = line + "[" + i % columns + "]";
                                    c.set(row + " #QuestName.Text", UiPresentation.questTitle(progress.quest()));
                                    c.set(row + " #Goal.Text", UiPresentation.questGoal(progress.quest()));
                                    c.set(row + " #Count.Text", progress.count() + " / " + progress.quest().required());
                                }
                                hud.update(false, c);
                                hud.shown = pin;
                            }
                        } finally { pending.remove(id); }
                    });
                } catch (RuntimeException closing) { pending.remove(id); }
            });
        }
    }
}

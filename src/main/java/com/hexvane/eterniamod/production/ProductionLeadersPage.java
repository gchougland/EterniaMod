package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;

/**
 * The production leaderboards: one board per profession, each player or guild ranked by their best station's earnings
 * this season. Reads the runtime's in-memory standings, which the production worker refreshes every few seconds.
 */
final class ProductionLeadersPage extends EterniaInteractiveCustomUIPage<ProductionLeadersPage.Data> {
    private static final String[] LABELS = {"Miner", "Farmer", "Fisher", "Lumberjack"};
    private final ProductionRuntime runtime;
    private int board;

    private ProductionLeadersPage(ProductionRuntime runtime, PlayerRef player) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, Data.CODEC);
        this.runtime = runtime;
    }

    /** World thread. */
    static void open(ProductionRuntime runtime, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        Player component = store.getComponent(ref, Player.getComponentType());
        if (component != null) component.getPageManager().openCustomPage(ref, store, new ProductionLeadersPage(runtime, player));
    }

    @Override protected Object shownPart() { return board; }
    @Override
    public void draw(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        c.append("EterniaMod/ProductionLeaders.ui");
        bindHome(e);
        showWallet(c, ref, store);
        // The same tabs as the Journal across the top, with Production lit.
        var sections = com.hexvane.eterniamod.socialui.EterniaServicesPage.journalSections();
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            String tab = com.hexvane.eterniamod.ui.JournalChrome.navTab(c, i, com.hexvane.eterniamod.socialui.EterniaServicesPage.journalTabLabel(section),
                com.hexvane.eterniamod.socialui.EterniaServicesPage.journalTabIcon(section), false, false);
            e.addEventBinding(CustomUIEventBindingType.Activating, tab, new EventData().append("Action", "nav:" + section.name()), false);
        }
        e.addEventBinding(CustomUIEventBindingType.Activating, com.hexvane.eterniamod.ui.JournalChrome.navTab(c, sections.size(), "Records", "board", false, false),
            new EventData().append("Action", "records"), false);
        e.addEventBinding(CustomUIEventBindingType.Activating, com.hexvane.eterniamod.ui.JournalChrome.navTab(c, sections.size() + 1, "Production", "storage", true, false),
            new EventData().append("Action", "Back"), false);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#Close", new EventData().append("Action", "Close"), false);
        e.addEventBinding(CustomUIEventBindingType.Activating, "#LbBack", new EventData().append("Action", "Back"), false);
        for (int i = 0; i < LABELS.length; i++) {
            e.addEventBinding(CustomUIEventBindingType.Activating, "#LbOff" + i, new EventData().append("Action", "Board:" + i), false);
            boolean shown = Professions.offered(ProductionStore.RANKED_PROFESSIONS.get(i));
            c.set("#LbChip" + i + ".Visible", shown);
            if (!shown) continue;
            var profession = runtime.professions.get(ProductionStore.RANKED_PROFESSIONS.get(i));
            if (profession != null) c.set("#LbIcon" + i + ".ItemId", profession.good(0).item());
        }
        c.set("#LbSeason.TextSpans", Message.raw("Season " + runtime.season + "  ·  best station per player"));
        c.set("#LbNote.TextSpans", Message.raw("Scores count everything made this season, bonuses included. Spending never lowers them."));
        rows(c);
    }

    private void rows(UICommandBuilder c) {
        for (int i = 0; i < LABELS.length; i++) {
            c.set("#LbOn" + i + ".Visible", i == board);
            c.set("#LbOff" + i + ".Visible", i != board);
        }
        var standings = runtime.standings().getOrDefault(ProductionStore.RANKED_PROFESSIONS.get(board), List.of());
        var lines = BoardLines.lines(standings, Owner.player(playerRef.getUuid()).key());
        c.clear("#LbRows");
        c.set("#LbEmpty.Visible", lines.isEmpty());
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            var s = line.standing();
            String row = "#LbRows[" + i + "]";
            c.append("#LbRows", "EterniaMod/ProductionLeaderRow.ui");
            c.set(row + " #LrPlace.TextSpans", Message.raw(Integer.toString(line.place())));
            c.set(row + " #LrItem.ItemId", s.item());
            c.set(row + " #LrWho.Visible", !line.you());
            c.set(row + " #LrYou.Visible", line.you());
            c.set(row + " #LrWho.TextSpans", Message.raw(s.owner().startsWith("GUILD:") ? s.name() + " (guild)" : s.name()));
            c.set(row + " #LrSub.TextSpans", Message.raw(s.station() + "  ·  level " + s.level()
                + (s.renown() > 0 ? "  ·  " + s.renown() + (s.renown() == 1 ? " star" : " stars") : "")));
            c.set(row + " #LrScore.TextSpans", Message.raw(ProductionMath.format(s.goods())));
        }
    }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, Data data) {
        if (data.action == null || isDismissed()) return;
        store.getExternalData().getWorld().execute(() -> {
            if (isDismissed() || !ref.isValid()) return;
            String action = data.action;
            if (action.equals("Close")) { close(); return; }
            if (action.equals("Back")) { ProductionJournalPage.open(ref, store, playerRef); return; }
            if (action.equals("records")) { com.hexvane.eterniamod.socialui.SocialUiBootstrap.openJournalTab(ref, store, playerRef, "RECORDS"); return; }
            if (action.startsWith("nav:")) {
                try { com.hexvane.eterniamod.socialui.SocialUiBootstrap.openJournal(ref, store, playerRef, com.hexvane.eterniamod.socialui.EterniaServicesPage.Section.valueOf(action.substring(4))); }
                catch (IllegalArgumentException unknown) { /* not a Journal section */ }
                return;
            }
            if (action.startsWith("Board:")) {
                int picked;
                try { picked = Math.clamp(Integer.parseInt(action.substring(6)), 0, LABELS.length - 1); }
                catch (NumberFormatException bad) { return; }
                if (!Professions.offered(ProductionStore.RANKED_PROFESSIONS.get(picked))) return;
                board = picked;
                var update = new UICommandBuilder();
                rows(update);
                sendUpdate(update, null, false);
            }
        });
    }

    public static final class Data {
        public String action;
        public static final BuilderCodec<Data> CODEC = BuilderCodec.builder(Data.class, Data::new)
            .append(new KeyedCodec<>("Action", Codec.STRING), (d, v) -> d.action = v, d -> d.action).add().build();
    }
}

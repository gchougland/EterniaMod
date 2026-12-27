package com.hexvane.eterniamod.stats;

import com.hexvane.eterniamod.ui.ChoicePage;
import com.hexvane.eterniamod.ui.EterniaInteractiveCustomUIPage;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.ui.builder.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;
import java.util.function.BiConsumer;

public final class LeaderboardPage extends EterniaInteractiveCustomUIPage<ChoicePage.Data> {
    private record Board(String key, String title, String prize) {
        Board(String key, String title) { this(key, title, ""); }
    }
    private static final List<Board> RECORDS = List.of(new Board(StatsFields.BLOCKS, "Blocks travelled"),
        new Board(StatsFields.KILLS, "Creatures defeated"), new Board(StatsFields.BOSSES, "Boss victories"),
        new Board(StatsFields.CHESTS, "Chests opened"), new Board(StatsFields.LOOT_CHESTS, "Loot chests opened"),
        new Board(StatsFields.DEATHS, "Deaths"), new Board(StatsFields.PLAYTIME, "Time played"));
    private static final List<Board> STATIONS = List.of(
        new Board("miner", "Mine Shaft earnings", "Champion Miner"),
        new Board("farmer", "Crop Plot earnings", "Champion Farmer"),
        new Board("fisher", "Fishing Pond earnings", "Champion Fisher"),
        new Board("lumberjack", "Lumber Yard earnings", "Champion Lumberjack")).stream()
        .filter(b -> com.hexvane.eterniamod.production.Professions.offered(b.key())).toList();
    private final List<Board> boards;
    private final BiConsumer<Ref<EntityStore>, Store<EntityStore>> back;
    private int index, request;

    private LeaderboardPage(PlayerRef player, boolean production, BiConsumer<Ref<EntityStore>, Store<EntityStore>> back) {
        super(player, CustomPageLifetime.CanDismissOrCloseThroughInteraction, ChoicePage.Data.CODEC);
        var runtime = StatsRuntime.active();
        if (!production && runtime != null && runtime.hasTownBoards()) {
            var records = new java.util.ArrayList<>(RECORDS);
            records.add(new Board(TownEconomyBoards.TREASURY, "Town treasury"));
            records.add(new Board(TownEconomyBoards.GOODS, "Goods in storage"));
            this.boards = List.copyOf(records);
        } else this.boards = production ? STATIONS : RECORDS;
        this.back = back;
    }

    public static void open(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef viewer, boolean production,
                            BiConsumer<Ref<EntityStore>, Store<EntityStore>> back) {
        var player = store.getComponent(ref, Player.getComponentType());
        if (player == null) return;
        var page = new LeaderboardPage(viewer, production, back);
        player.getPageManager().openCustomPage(ref, store, page);
        page.load(ref, store);
    }

    @Override protected Object shownPart() { return index; }
    @Override public void draw(Ref<EntityStore> ref, UICommandBuilder c, UIEventBuilder e, Store<EntityStore> store) {
        c.append("EterniaMod/ChoicePage.ui");
        bindHome(e);
        showWallet(c, ref, store);
        c.set("#BoardHeader.Visible", true);
        c.set("#Back.Visible", true);
        c.set("#SinglePageSpacer.Visible", false);
        for (String action : List.of("Previous", "Next", "Back", "Close"))
            e.addEventBinding(CustomUIEventBindingType.Activating, "#" + action, new EventData().append("Action", action), false);
        controls(c);
    }

    private void controls(UICommandBuilder c) {
        Board board = boards.get(index);
        boolean treasury = TownEconomyBoards.TREASURY.equals(board.key());
        boolean town = treasury || TownEconomyBoards.GOODS.equals(board.key());
        c.set("#Title.Text", town ? "Aetherhaven town leaderboards" : boards == STATIONS ? "Production leaderboards" : "Player leaderboards");
        c.set("#BoardScope.Text", town ? "TOP 10 TOWNS" : boards == STATIONS ? "THIS SEASON · TOP 10 PLOTS" : "TOP 10 PLAYERS");
        c.set("#BoardTitle.Text", board.title());
        String description = "The top 10 players in each record.";
        if (town) description = treasury ? "Gold Coins held in each town treasury." : "Crafted goods currently stored in each town warehouse.";
        if (boards == STATIONS) {
            description = "Each plot is ranked by Silver Coins earned this season. First place earns the "
                + board.prize() + " title. Tied plots all win. For guild plots, members receive the title at season end.";
        }
        c.set("#Description.Text", description);
        c.set("#Pagination.Text", "Board " + (index + 1) + " of " + boards.size());
        c.set("#Previous.Disabled", index == 0);
        c.set("#Next.Disabled", index == boards.size() - 1);
    }

    private void rows(List<String> lines) {
        var c = new UICommandBuilder();
        controls(c);
        c.clear("#Rows");
        for (int i = 0; i < lines.size(); i++) {
            c.append("#Rows", "EterniaMod/LeaderboardRow.ui");
            c.set("#Rows[" + i + "].Text", lines.get(i));
        }
        sendUpdate(c, null, false);
    }

    private void load(Ref<EntityStore> ref, Store<EntityStore> store) {
        int generation = ++request;
        var runtime = StatsRuntime.active();
        if (runtime == null) { rows(List.of("Scores are unavailable right now.")); return; }
        rows(List.of("Loading scores…"));
        var world = store.getExternalData().getWorld();
        runtime.leaderboard(boards.get(index).key()).whenCompleteAsync((scores, error) -> {
            if (!ref.isValid() || isDismissed() || generation != request) return;
            rows(error != null ? List.of("Scores could not be loaded.") : scores.isEmpty() ? List.of("No scores yet.") : scores);
        }, world);
    }

    @Override public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, ChoicePage.Data data) {
        if (data.action == null) return;
        store.getExternalData().getWorld().execute(() -> {
            if (!ref.isValid() || isDismissed()) return;
            switch (data.action) {
                case "Back" -> back.accept(ref, store);
                case "Close" -> close();
                case "Previous" -> { if (index > 0) { index--; load(ref, store); } }
                case "Next" -> { if (index + 1 < boards.size()) { index++; load(ref, store); } }
            }
        });
    }
}

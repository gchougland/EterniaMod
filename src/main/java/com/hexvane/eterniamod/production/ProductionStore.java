package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.OwnershipService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Durable production records: one row per station (keyed by the placed object's id, which survives packing and
 * placing again) and one row per plot. The runtime keeps everything in memory and writes changed rows here.
 */
public final class ProductionStore {
    static final String STATIONS = "production_station", PLOTS = "production_plot", OWNERS = "production_owner";
    public static final List<String> RANKED_PROFESSIONS = List.of("miner", "farmer", "fisher", "lumberjack");
    /** The ranked professions players can see: boards and champion titles skip stations that are coming soon. */
    public static final List<String> SHOWN_PROFESSIONS = RANKED_PROFESSIONS.stream().filter(Professions::offered).toList();
    private final TransactionalStore store;

    public ProductionStore(TransactionalStore store) { this.store = store; }

    /** Display names for owner keys (PLAYER: or GUILD:), from accounts and guilds in one read. Missing ones are left out. */
    Map<String, String> names(java.util.Collection<String> keys) {
        return store.transaction(tx -> {
            var out = new java.util.HashMap<String, String>();
            for (String kind : List.of("PLAYER:", "GUILD:")) {
                var ids = keys.stream().filter(k -> k.startsWith(kind)).map(k -> k.substring(kind.length())).distinct().toList();
                if (ids.isEmpty()) continue;
                tx.findAll(kind.equals("PLAYER:") ? "account" : "guild", ids).forEach((id, row) -> {
                    if (!row.value("name").isBlank()) out.put(kind + id, row.value("name"));
                });
            }
            return out;
        });
    }

    /** The production season now running: 1 until the first season change. */
    long season() {
        return store.transaction(tx -> tx.find("production_season", "current").map(row -> row.number("season")).orElse(1L));
    }

    /** Called at startup, before the simulation loads its rows. Existing databases begin in season one. */
    static void startSeason(EterniaServices services, int requested) {
        services.batch(() -> {
            var prizes = services.store().transaction(tx -> rollSeason(tx, requested));
            prizes.forEach(services.ownership()::grant);
            return null;
        });
    }

    private static List<OwnershipService.GrantRequest> rollSeason(TransactionalStore.Transaction tx, int requested) {
        var marker = tx.find("production_season", "current");
        long current = marker.map(row -> row.number("season")).orElse(1L);
        if (requested == current) return List.of();
        if (requested != current + 1) throw new IllegalArgumentException("Production season must be " + current + " or " + (current + 1));
        var stations = tx.scan(STATIONS);
        var prizes = seasonPrizes(tx, current, stations);
        for (var row : stations) {
            var old = station(row);
            var fresh = new StationRow();
            fresh.id = old.id;
            fresh.owner = old.owner;
            fresh.plot = old.plot;
            fresh.world = old.world;
            fresh.placed = old.placed;
            fresh.tierShown = old.tierShown;
            fresh.progress.profession = old.progress.profession;
            fresh.progress.finds.addAll(old.progress.finds);
            tx.save("production_station_archive", current + "/" + row.key(), 0, row.fields());
            tx.save(STATIONS, row.key(), row.revision(), fields(fresh));
        }
        for (var row : tx.scan(PLOTS)) {
            var fresh = new PlotRow();
            fresh.id = UUID.fromString(row.key());
            fresh.plot.roles = row.value("roles");
            tx.save("production_plot_archive", current + "/" + row.key(), 0, row.fields());
            tx.save(PLOTS, row.key(), row.revision(), fields(fresh));
        }
        tx.save("production_season", "current", marker.map(TransactionalStore.Row::revision).orElse(0L),
            Map.of("season", Integer.toString(requested)));
        return prizes;
    }

    private record PlotScore(String owner, String plot) {
        String field() { return "score." + owner + "/" + plot; }
    }

    private static void addScore(Map<PlotScore, Double> totals, PlotScore plot, double value) {
        if (Double.isFinite(value) && value > 0 && (plot.owner().startsWith("PLAYER:") || plot.owner().startsWith("GUILD:")))
            totals.merge(plot, value, Double::sum);
    }

    /** A legacy station without a recorded plot keeps a separate score until its first known placement. */
    private static PlotScore scoringPlot(String owner, String plot, String station) {
        return new PlotScore(owner, plot.isEmpty() ? "station:" + station : plot);
    }

    private static Map<PlotScore, Double> pastScores(TransactionalStore.Row row) {
        var scores = new java.util.HashMap<PlotScore, Double>();
        for (var field : row.fields().keySet()) {
            if (!field.startsWith("score.")) continue;
            int split = field.indexOf('/', 6);
            if (split > 6) addScore(scores, new PlotScore(field.substring(6, split), field.substring(split + 1)), real(row, field));
        }
        return scores;
    }

    /**
     * One profession's season standings: each player or guild is scored by their best station, its earnings this
     * season (the season start clears every station's lifetime). The boards and the champion titles both use this.
     */
    private static Map<PlotScore, Double> scores(List<TransactionalStore.Row> stations, String profession) {
        var best = new java.util.HashMap<PlotScore, Double>();
        for (var row : stations) {
            if (!profession.equals(row.value("profession"))) continue;
            double goods = real(row, "lifetime");
            String owner = row.value("owner");
            if (Double.isFinite(goods) && goods > 0 && (owner.startsWith("PLAYER:") || owner.startsWith("GUILD:")))
                best.merge(new PlotScore(owner, ""), goods, Math::max);
        }
        return best;
    }

    private static List<OwnershipService.GrantRequest> seasonPrizes(TransactionalStore.Transaction tx, long season,
                                    List<TransactionalStore.Row> stations) {
        var prizes = new ArrayList<OwnershipService.GrantRequest>();
        Map<String, List<UUID>> guilds = null;
        for (var profession : SHOWN_PROFESSIONS) {
            var totals = scores(stations, profession);
            double best = totals.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
            var recipients = new java.util.HashSet<UUID>();
            for (var entry : totals.entrySet()) {
                if (entry.getValue() != best) continue;
                var owner = Owner.parse(entry.getKey().owner());
                if (owner.kind() == Owner.Kind.PLAYER) recipients.add(owner.id());
                else {
                    if (guilds == null) {
                        guilds = new java.util.HashMap<>();
                        for (var member : tx.scan("guild_member"))
                            if ("true".equals(member.value("active"))) guilds.computeIfAbsent(member.value("guild"),
                                ignored -> new ArrayList<>()).add(UUID.fromString(member.key()));
                    }
                    recipients.addAll(guilds.getOrDefault(owner.id().toString(), List.of()));
                }
            }
            for (var player : recipients) prizes.add(new OwnershipService.GrantRequest(
                "production-champion:" + season + ":" + profession + ":" + player, Owner.player(player),
                "eternia:title/champion_" + profession, OwnershipService.Kind.UNLOCK, 1, null));
        }
        return prizes;
    }

    private record Score(String owner, String plot, double goods) {}

    /** Both pages use the same standings and owner names from one read transaction. */
    public Map<String,List<String>> leaderboards() {
        return store.transaction(tx -> {
            var stations = tx.scan(STATIONS);
            var leaders = new TreeMap<String,List<Score>>();
            for (var profession : RANKED_PROFESSIONS) {
                var totals = scores(stations, profession);
                leaders.put(profession, totals.entrySet().stream().map(e -> new Score(e.getKey().owner(), e.getKey().plot(), e.getValue()))
                    .sorted(java.util.Comparator.comparingDouble(Score::goods).reversed().thenComparing(Score::plot).thenComparing(Score::owner))
                    .limit(10).toList());
            }
            var top = leaders.values().stream().flatMap(List::stream).toList();
            var names = new java.util.HashMap<String,String>();
            for (String kind : List.of("PLAYER:", "GUILD:")) {
                var ids = top.stream().map(Score::owner).filter(k -> k.startsWith(kind))
                    .map(k -> k.substring(kind.length())).distinct().toList();
                if (!ids.isEmpty()) tx.findAll(kind.equals("PLAYER:") ? "account" : "guild", ids)
                    .forEach((id,row) -> names.put(kind + id, row.value("name")));
            }
            var plots = top.stream().map(Score::plot).filter(id -> !id.isEmpty()).distinct().toList();
            var plotRows = plots.isEmpty() ? Map.<String,TransactionalStore.Row>of() : tx.findAll("housing_slot",plots);
            var boards = new TreeMap<String,List<String>>();
            leaders.forEach((profession, rows) -> boards.put(profession, format(rows, names, plotRows)));
            return Map.copyOf(boards);
        });
    }

    private static List<String> format(List<Score> top, Map<String,String> names, Map<String,TransactionalStore.Row> plotRows) {
        var lines = new ArrayList<String>();
        int rank = 0;
        double previous = -1;
        for (var score : top) {
            if (score.goods() != previous) rank = lines.size() + 1;
            previous = score.goods();
            String owner = names.getOrDefault(score.owner(), "Unknown owner");
            if (score.owner().startsWith("GUILD:")) owner += " (guild)";
            var plot = plotRows.get(score.plot());
            if (plot != null && plot.value("owner").equals(score.owner()) && !plot.value("plotName").isEmpty())
                owner = plot.value("plotName") + " (" + owner + ")";
            lines.add(rank + ".  " + owner + "     " + ProductionMath.format(score.goods()));
        }
        return List.copyOf(lines);
    }

    /** A station row: who and where it is, and its progress. {@code revision} is 0 until it has been saved once. */
    public static final class StationRow {
        public UUID id;
        public String owner = "";
        public UUID plot;
        public String world = "";
        public volatile boolean placed;
        public int tierShown = 1;
        public final StationProgress progress = new StationProgress();
        private final Map<PlotScore, Double> past = new java.util.HashMap<>();
        private double scoreAtPlacement;

        void placeOn(String newOwner, UUID newPlot) {
            if (newOwner.equals(owner) && newPlot.equals(plot)) return;
            if (!owner.isEmpty()) {
                addScore(past, scoringPlot(owner, plot == null ? "" : plot.toString(), id.toString()), progress.lifetime - scoreAtPlacement);
                scoreAtPlacement = progress.lifetime;
            }
            owner = newOwner;
            plot = newPlot;
        }

        long revision;
    }

    public static final class PlotRow {
        public UUID id;
        public final PlotProduction plot = new PlotProduction();
        long revision;
    }

    /** One owner's visits and Vacation: a player, or a guild whose members' logins all count as visits. */
    public static final class OwnerRow {
        public String key = "";
        public long lastVisitAt, vacationUntil, vacationCooldownUntil;
        /** The owner's name as last seen online, for screens other players open. Empty until they are seen. */
        public String name = "";
        /** The season in which this owner reached the season goal, or 0. */
        public long goalSeason;
        /** Players who spied on this owner and have not been told about yet, oldest first. */
        public final List<String> visitors = new ArrayList<>();
        long revision;
    }

    public List<OwnerRow> owners() {
        return store.transaction(tx -> {
            var out = new ArrayList<OwnerRow>();
            for (var row : tx.scan(OWNERS)) {
                try { out.add(owner(row)); } catch (RuntimeException broken) { /* one unreadable row must not stop the rest */ }
            }
            // Owners not seen online on this build (and every guild) are named from their accounts, in this one read.
            for (String kind : List.of("PLAYER:", "GUILD:")) {
                var unnamed = out.stream().filter(o -> o.name.isBlank() && o.key.startsWith(kind)).map(o -> o.key.substring(kind.length())).toList();
                if (unnamed.isEmpty()) continue;
                var names = tx.findAll(kind.equals("PLAYER:") ? "account" : "guild", unnamed);
                for (var o : out) {
                    var named = o.key.startsWith(kind) ? names.get(o.key.substring(kind.length())) : null;
                    if (o.name.isBlank() && named != null) o.name = named.value("name");
                }
            }
            return out;
        });
    }

    void save(OwnerRow o) {
        String key = o.key;
        Map<String, String> snapshot;
        synchronized (o) { snapshot = fields(o); }
        o.revision = store.transaction(tx -> tx.save(OWNERS, key,
            tx.find(OWNERS, key).map(TransactionalStore.Row::revision).orElse(0L), snapshot)).revision();
    }

    static Map<String, String> fields(OwnerRow o) {
        var f = new TreeMap<String, String>();
        f.put("lastVisitAt", Long.toString(o.lastVisitAt));
        f.put("vacationUntil", Long.toString(o.vacationUntil));
        f.put("vacationCooldownUntil", Long.toString(o.vacationCooldownUntil));
        f.put("name", o.name);
        f.put("goalSeason", Long.toString(o.goalSeason));
        f.put("visitors", String.join("\n", o.visitors));
        return f;
    }

    static OwnerRow owner(TransactionalStore.Row row) {
        var o = new OwnerRow();
        o.key = row.key();
        o.revision = row.revision();
        o.lastVisitAt = Math.max(0, number(row, "lastVisitAt", 0));
        o.vacationUntil = Math.max(0, number(row, "vacationUntil", 0));
        o.vacationCooldownUntil = Math.max(0, number(row, "vacationCooldownUntil", 0));
        o.name = row.value("name");
        o.goalSeason = Math.max(0, number(row, "goalSeason", 0));
        for (String visitor : row.value("visitors").split("\n")) if (!visitor.isBlank()) o.visitors.add(visitor);
        return o;
    }

    public List<StationRow> stations() {
        return store.transaction(tx -> {
            var out = new ArrayList<StationRow>();
            for (var row : tx.scan(STATIONS)) {
                try { out.add(station(row)); } catch (RuntimeException broken) { /* one unreadable row must not stop the rest */ }
            }
            return out;
        });
    }

    public List<PlotRow> plots() {
        return store.transaction(tx -> {
            var out = new ArrayList<PlotRow>();
            for (var row : tx.scan(PLOTS)) {
                try { out.add(plot(row)); } catch (RuntimeException broken) { /* skip */ }
            }
            return out;
        });
    }

    public void save(StationRow s) {
        s.revision = saveFields(STATIONS, s.id, fields(s));
    }

    public void save(PlotRow p) {
        p.revision = saveFields(PLOTS, p.id, fields(p));
    }

    /** The runtime is the only writer, so a stale revision means an earlier save's answer was lost: take the stored one. */
    private long saveFields(String namespace, UUID id, Map<String,String> snapshot) {
        String key = id.toString();
        return store.transaction(tx -> tx.save(namespace, key,
            tx.find(namespace, key).map(TransactionalStore.Row::revision).orElse(0L), snapshot)).revision();
    }

    /** The single writer snapshots under the simulation lock and releases it before database I/O. */
    void saveDirty(ProductionRuntime.Station station) {
        Map<String,String> snapshot;
        synchronized (station) {
            if (!station.dirty) return;
            snapshot = fields(station.row);
            station.dirty = false;
        }
        try { station.row.revision = saveFields(STATIONS, station.id(), snapshot); }
        catch (RuntimeException failure) { station.dirty = true; throw failure; }
    }

    void saveDirty(ProductionRuntime.PlotState plot) {
        Map<String,String> snapshot;
        synchronized (plot) {
            if (!plot.dirty) return;
            snapshot = fields(plot.row);
            plot.dirty = false;
        }
        try { plot.row.revision = saveFields(PLOTS, plot.row.id, snapshot); }
        catch (RuntimeException failure) { plot.dirty = true; throw failure; }
    }

    // ---- rows to objects and back ----

    static Map<String, String> fields(StationRow s) {
        var p = s.progress;
        var f = new TreeMap<String, String>();
        f.put("owner", s.owner); f.put("plot", s.plot == null ? "" : s.plot.toString()); f.put("world", s.world);
        f.put("placed", Boolean.toString(s.placed)); f.put("tierShown", Integer.toString(s.tierShown));
        f.put("profession", p.profession); f.put("level", Integer.toString(p.level)); f.put("peak", Integer.toString(p.peakLevel));
        s.past.forEach((plot, goods) -> f.put(plot.field(), Double.toString(goods)));
        f.put("scoreAtPlacement", Double.toString(s.scoreAtPlacement));
        f.put("renown", Integer.toString(p.renown)); f.put("purse", Double.toString(p.purse)); f.put("stockpile", Double.toString(p.stockpile));
        f.put("lifetime", Double.toString(p.lifetime)); f.put("best", Double.toString(p.bestHaul));
        if ("miner".equals(p.profession)) {
            f.put("oreSchema", "2");
            for (int i = 0; i < p.oreValue.length; i++) {
                f.put("oreValue" + i, Double.toString(p.oreValue[i]));
                f.put("oreRank" + i, Integer.toString(p.oreRanks[i]));
            }
        }
        f.put("tools", java.util.Arrays.stream(p.tools).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining(",")));
        f.put("energyFullAt", Long.toString(p.energyFullAt));
        f.put("nextHandAt", Long.toString(p.nextHandAt));
        f.put("talents", String.join(",", p.talents)); f.put("reshuffles", Integer.toString(p.reshuffles));
        f.put("finds", String.join(",", p.finds)); f.put("waiting", String.join(",", p.waitingFinds));
        f.put("cycles", Long.toString(p.cycles)); f.put("vein", Integer.toString(p.veinLeft));
        f.put("workDay", Long.toString(p.workDay)); f.put("dailyPresses", Integer.toString(p.dailyPresses));
        f.put("harvest", Integer.toString(p.harvestLeft));
        f.put("ranAt", Long.toString(p.ranAt));
        f.put("bankedAt", Long.toString(p.bankedAt)); f.put("bucket", Double.toString(p.bucket));
        f.put("seasonPeak", Integer.toString(p.seasonPeak)); f.put("upgradeEndsAt", Long.toString(p.upgradeEndsAt));
        f.put("queued", Integer.toString(p.queuedLevels));
        f.put("onlineDay", Long.toString(p.onlineDay)); f.put("onlineMs", Long.toString(p.onlineMsToday));
        f.put("awayLife", Double.toString(p.awayLifetime)); f.put("awayLevel", Integer.toString(p.awayLevel));
        return f;
    }

    static StationRow station(TransactionalStore.Row row) {
        var s = new StationRow();
        var p = s.progress;
        s.id = UUID.fromString(row.key());
        s.revision = row.revision();
        s.past.putAll(pastScores(row));
        s.scoreAtPlacement = real(row, "scoreAtPlacement");
        s.owner = row.value("owner");
        s.plot = row.value("plot").isEmpty() ? null : UUID.fromString(row.value("plot"));
        s.world = row.value("world");
        s.placed = Boolean.parseBoolean(row.value("placed"));
        s.tierShown = (int) number(row, "tierShown", 1);
        p.profession = row.value("profession");
        p.level = (int) number(row, "level", 1); p.peakLevel = (int) number(row, "peak", p.level); p.renown = (int) number(row, "renown", 0);
        p.purse = real(row, "purse"); p.stockpile = real(row, "stockpile"); p.lifetime = real(row, "lifetime"); p.bestHaul = real(row, "best");
        if ("miner".equals(p.profession)) {
            int offset = number(row, "oreSchema", 1) == 1 ? 1 : 0;
            for (int i = 0; i < p.oreValue.length; i++) {
                p.oreValue[i] = real(row, "oreValue" + (i + offset));
                p.oreRanks[i] = (int) number(row, "oreRank" + (i + offset), 0);
            }
            if (offset == 1) {
                // Carry stored stone and its purchased output ranks over to copper.
                p.oreValue[0] += real(row, "oreValue0");
                p.oreRanks[0] = (int) Math.min(Integer.MAX_VALUE, p.oreRanks[0] + number(row, "oreRank0", 0));
            }
            if (row.value("oreValue0").isEmpty()) p.oreValue[0] = p.stockpile;
        }
        String[] tools = row.value("tools").split(",");
        p.energyFullAt = number(row, "energyFullAt", 0);
        p.nextHandAt = number(row, "nextHandAt", 0);
        for (int i = 0; i < p.tools.length && i < tools.length; i++) if (!tools[i].isEmpty()) p.tools[i] = Integer.parseInt(tools[i]);
        p.talents.addAll(list(row.value("talents"))); p.reshuffles = (int) number(row, "reshuffles", 0);
        p.finds.addAll(list(row.value("finds"))); p.waitingFinds.addAll(list(row.value("waiting")));
        p.cycles = number(row, "cycles", 0); p.veinLeft = (int) number(row, "vein", 0);
        p.workDay = number(row, "workDay", 0);
        p.dailyPresses = (int) Math.clamp(number(row, "dailyPresses", 0), 0, ProductionRules.DEFAULT.dailyEnergy());
        p.harvestLeft = (int) number(row, "harvest", 0);
        p.ranAt = Math.max(0, number(row, "ranAt", 0));
        p.bankedAt = Math.max(0, number(row, "bankedAt", 0)); p.bucket = real(row, "bucket");
        p.seasonPeak = (int) number(row, "seasonPeak", 0); p.upgradeEndsAt = Math.max(0, number(row, "upgradeEndsAt", 0));
        p.queuedLevels = (int) Math.clamp(number(row, "queued", 0), 0, 1);
        p.onlineDay = number(row, "onlineDay", 0); p.onlineMsToday = Math.max(0, number(row, "onlineMs", 0));
        p.awayLifetime = real(row, "awayLife"); p.awayLevel = (int) number(row, "awayLevel", 0);
        return s;
    }

    static Map<String, String> fields(PlotRow r) {
        var p = r.plot;
        var f = new TreeMap<String, String>();
        f.put("streak", Integer.toString(p.streak)); f.put("collectDay", Long.toString(p.lastCollectDay));
        f.put("ordersDay", Long.toString(p.ordersDay)); f.put("golden", Integer.toString(p.goldenCaught));
        f.put("roles", p.roles);
        var orders = new StringBuilder();
        for (var o : p.orders) orders.append(o.kind).append(':').append(o.goal).append(':').append(o.done).append(';');
        f.put("orders", orders.toString());
        f.put("spyBoosts", p.spyBoosts.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
        var spied = new StringBuilder();
        p.spied.forEach((player, day) -> spied.append(player).append(':').append(day).append(';'));
        f.put("spied", spied.toString());
        f.put("spiesDay", Long.toString(p.spiesDay)); f.put("spiesToday", Integer.toString(p.spiesToday));
        return f;
    }

    static PlotRow plot(TransactionalStore.Row row) {
        var r = new PlotRow();
        var p = r.plot;
        r.id = UUID.fromString(row.key());
        r.revision = row.revision();
        p.streak = (int) number(row, "streak", 0); p.lastCollectDay = number(row, "collectDay", 0);
        p.ordersDay = number(row, "ordersDay", 0); p.goldenCaught = (int) number(row, "golden", 0);
        p.roles = row.value("roles");
        for (String part : row.value("orders").split(";")) {
            String[] o = part.split(":");
            if (o.length != 3 && o.length != 5) continue;
            var order = new PlotProduction.Order(o[0], Double.parseDouble(o[1]));
            if (order.kind.equals("hand")) order.goal = Math.min(order.goal, ProductionRules.DEFAULT.dailyEnergy());
            // Legacy orders also stored the Seal reward and whether it had been paid.
            order.done = o.length == 5 && Boolean.parseBoolean(o[4]) ? order.goal : Double.parseDouble(o[2]);
            p.orders.add(order);
        }
        for (String end : list(row.value("spyBoosts"))) p.spyBoosts.add(Long.parseLong(end));
        for (String part : row.value("spied").split(";")) {
            int colon = part.indexOf(':');
            if (colon > 0) p.spied.put(UUID.fromString(part.substring(0, colon)), Long.parseLong(part.substring(colon + 1)));
        }
        p.spiesDay = number(row, "spiesDay", 0); p.spiesToday = (int) number(row, "spiesToday", 0);
        return r;
    }

    private static long number(TransactionalStore.Row row, String name, long fallback) {
        String v = row.value(name);
        return v.isEmpty() ? fallback : Long.parseLong(v);
    }

    private static double real(TransactionalStore.Row row, String name) {
        String v = row.value(name);
        return v.isEmpty() ? 0 : Double.parseDouble(v);
    }

    private static List<String> list(String csv) {
        var out = new ArrayList<String>();
        for (String part : csv.split(",")) if (!part.isEmpty()) out.add(part);
        return out;
    }
}

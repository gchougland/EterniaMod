package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.production.ProductionMath.Haul;
import com.hexvane.eterniamod.production.ProductionMath.Mods;
import com.hexvane.eterniamod.production.ProductionMath.Tick;
import com.hexvane.eterniamod.production.ProductionStore.PlotRow;
import com.hexvane.eterniamod.production.ProductionStore.StationRow;
import com.hexvane.eterniamod.prop.PropDefinition;
import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Production while the server runs. Every station lives in memory here; a worker lets time pass for the stations whose
 * owner is online (in any world), saves what changed, and asks each housing world to refresh what players can see.
 * A station's numbers are guarded by its own lock, so the worker and a player's click never interleave.
 */
public final class ProductionRuntime implements AutoCloseable {
    public static final String PROP_PREFIX = "station_";
    static final double STEP_SECONDS = 0.25;
    private static volatile ProductionRuntime active;

    final EterniaModPlugin plugin;
    final ProductionRules rules = ProductionRules.DEFAULT;
    final IdleRules idle = IdleRules.DEFAULT;
    final Professions professions;
    final StationVisuals visuals;
    private final ProductionStore store;
    private final StationLocations locations = new StationLocations();
    private final PlotStations plotStations = new PlotStations();
    private final Map<UUID, Station> stations = new ConcurrentHashMap<>();
    private final Map<UUID, PlotState> plots = new ConcurrentHashMap<>();
    /** Each owner's last visit and Vacation, by owner key. Lock the row to read or change it. */
    private final Map<String, ProductionStore.OwnerRow> owners = new ConcurrentHashMap<>();
    private final Set<ProductionStore.OwnerRow> queuedOwners = ConcurrentHashMap.newKeySet();
    /** Online stations are saved this often, so a crash loses little of their online bonus. */
    static final long ONLINE_SAVE_MILLIS = 10 * 60_000L;
    private final Random random = new Random();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-production").factory());
    private long lastStep = System.nanoTime();
    private int steps;
    /** The production season now running, read once at load. */
    final long season;
    private volatile Map<String, List<Standing>> standings = Map.of();
    /** Moves the stations' moving parts many times a second, apart from the slower step that does the sums. */
    private final ScheduledExecutorService mover = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-production-motion").factory());
    private volatile Set<String> motionWorlds = Set.of();
    private final ProductionUpdates<World> motionUpdates = new ProductionUpdates<>();
    private final ProductionUpdates<World> visualUpdates = new ProductionUpdates<>();
    final ProductionMenus menus = new ProductionMenus();
    final StationHudAccess hudAccess = new StationHudAccess();
    private final ScheduledExecutorService accessWorker = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon(true).name("eternia-station-access").factory());
    private final Set<Station> queuedStations = ConcurrentHashMap.newKeySet();
    private final Object spyLock = new Object();
    private final Set<PlotState> queuedPlots = ConcurrentHashMap.newKeySet();

    boolean running() {
        return active == this && !HytaleServer.get().isShuttingDown();
    }

    /** Asks each housing world with players in it to move its stations' parts, unless it has not done the last one yet. */
    private void motion() {
        try {
            Universe universe = Universe.get();
            if (universe == null || !running()) return;
            for (String name : motionWorlds) {
                World world = universe.getWorld(name);
                if (world != null && visuals.hasVisible(world)) motionUpdates.submit(world, world, () -> running() && world.isAlive(),
                    () -> { if (world.isInThread()) visuals.motion(world); });
            }
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Production motion failed");
        }
    }

    /** One station: its saved row plus what only matters while the server runs. Lock it to read or change progress. */
    public static final class Station {
        public final StationRow row;
        volatile boolean dirty;
        /** Where it stands, filled in by the world it is in. */
        volatile int x, y, z;
        volatile Rotation yaw = Rotation.None;
        volatile boolean located;
        /** Seconds a golden moment still has to run, 0 for none. */
        volatile double golden;
        volatile boolean toldFull;
        /** Set when a cycle finished since the visuals last looked, so the bucket tips and ore pops. */
        volatile boolean pulse, veinFlash;
        volatile boolean running;
        volatile boolean busy;
        /** When this station was last saved while its owner was online. */
        long onlineSavedAt;
        /** A build finished: the owning world should check the station's look. */
        volatile boolean tierCheck;

        Station(StationRow row) { this.row = row; }

        public UUID id() { return row.id; }
        public StationProgress progress() { return row.progress; }
    }

    /** A plot's production record plus its golden moment timer. Lock it to read or change. */
    public static final class PlotState {
        public final PlotRow row;
        volatile boolean dirty;
        double goldenIn;

        PlotState(PlotRow row) { this.row = row; }

        public PlotProduction plot() { return row.plot; }
    }

    ProductionRuntime(EterniaModPlugin plugin) {
        this(plugin, new ProductionStore(plugin.getServices().store()), System.getenv("ETERNIA_PRODUCTION_SEASON"));
        start();
    }

    ProductionRuntime(EterniaModPlugin plugin, ProductionStore store, String season) {
        this.plugin = plugin;
        this.professions = new Professions(ProductionRuntime.class.getClassLoader());
        this.store = store;
        if (season != null && !season.isBlank()) ProductionStore.startSeason(plugin.getServices(), Integer.parseInt(season.trim()));
        this.visuals = new StationVisuals(this);
        for (var owner : store.owners()) owners.put(owner.key, owner);
        long loadedAt = System.currentTimeMillis();
        for (StationRow row : store.stations()) {
            Station station = new Station(row);
            if (migrate(station, loadedAt)) station.dirty = true;
            stations.put(row.id, station);
            if (row.placed) plotStations.assign(station, row.plot);
        }
        for (PlotRow row : store.plots()) plots.put(row.id, new PlotState(row));
        this.season = store.season();
        nameOwners(true);
        rankStations();
    }

    private void start() {
        active = this;
        accessWorker.scheduleWithFixedDelay(() -> {
            if (!running()) return;
            try { hudAccess.refresh(plugin.getServices()); }
            catch (RuntimeException failure) { plugin.getLogger().atWarning().withCause(failure).log("Station HUD access refresh failed"); }
        }, 1, 2, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(this::step, 1000, (long) (STEP_SECONDS * 1000), TimeUnit.MILLISECONDS);
        mover.scheduleAtFixedRate(this::motion, 1500, StationVisuals.MOTION_MILLIS, TimeUnit.MILLISECONDS);
    }

    public static ProductionRuntime get() { return active; }

    public ProductionRules rules() { return rules; }

    // ---- lookups ----

    public static String professionOf(String propId) {
        return propId != null && propId.startsWith(PROP_PREFIX) ? propId.substring(PROP_PREFIX.length()) : null;
    }

    public Profession profession(Station s) { return professions.get(s.row.progress.profession); }

    public List<Station> stations() { return List.copyOf(stations.values()); }

    public List<Station> stationsOf(UUID plotId) {
        return plotStations.stationsOf(plotId);
    }

    List<Station> stationsInWorld(String world) { return plotStations.inWorld(world); }
    List<Station> stationsForOwner(String owner) { return plotStations.forOwner(owner); }

    private void updatePlotMembership(Station station) {
        stations.computeIfPresent(station.id(), (id, current) -> {
            if (current == station) plotStations.assign(station, station.row.placed ? station.row.plot : null);
            return current;
        });
    }

    /** A map refresh only reads already loaded role data. It must never create or persist a plot. */
    public String savedRoles(UUID plotId) {
        var state = plots.get(plotId);
        if (state == null) return "";
        synchronized (state) { return state.plot().roles; }
    }

    /** The production record of a plot, or null when there is none. Unlike {@link #plot} it never makes one. */
    public PlotState existingPlot(UUID plotId) {
        return plotId == null ? null : plots.get(plotId);
    }

    public PlotState plot(UUID plotId) {
        return plots.computeIfAbsent(plotId, id -> { var row = new PlotRow(); row.id = id; return new PlotState(row); });
    }

    /** The placed station whose space holds this block, or null. */
    public Station at(World world, int x, int y, int z) {
        return locations.at(world.getName(), x, y, z);
    }

    void indexLocation(Station located) {
        stations.computeIfPresent(located.id(), (id, current) -> {
            if (current == located && current.located && current.row.placed)
                locations.place(current, profession(current).layout());
            return current;
        });
    }

    /** Permanent multipliers only. The day's presses are added by {@link IdleMath#bank}. */
    public Mods mods(Station s) {
        return Professions.mods(rules, profession(s), s.row.progress, 1);
    }

    // ---- Idle-Tale Lite banking ----

    /**
     * A station saved before Idle-Tale Lite: the time it was last left running is caught up the old way first (to its
     * old full mark), then its stockpile becomes the bonus bucket. Returns true when it changed.
     */
    private boolean migrate(Station s, long now) {
        var p = s.row.progress;
        if (p.bankedAt > 0 || professions.get(p.profession) == null) return false;
        if (s.row.placed && p.ranAt > 0 && now > p.ranAt)
            ProductionMath.catchUp(rules, profession(s), p, mods(s), (now - p.ranAt) / 1000.0);
        IdleMath.migrate(p, now);
        p.awayLifetime = p.lifetime;
        p.awayLevel = p.level;
        mirror(s);
        // Nobody had a recorded visit before Idle-Tale Lite: count the conversion as one, so stations keep earning.
        if (!s.row.owner.isEmpty()) {
            var o = owner(s.row.owner);
            synchronized (o) { if (o.lastVisitAt < now) o.lastVisitAt = now; }
            if (plugin != null) save(o);
        }
        return true;
    }

    ProductionStore.OwnerRow owner(String key) {
        return owners.computeIfAbsent(key, k -> { var o = new ProductionStore.OwnerRow(); o.key = k; return o; });
    }

    private IdleMath.Visit visit(Station s, boolean online) {
        var o = owner(s.row.owner);
        synchronized (o) { return new IdleMath.Visit(o.lastVisitAt, o.vacationUntil, online); }
    }

    private long[] spyEnds(Station s) {
        if (s.row.plot == null) return new long[0];
        PlotState plot = plot(s.row.plot);
        synchronized (plot) { return plot.row.plot.spyBoosts.stream().mapToLong(Long::longValue).toArray(); }
    }

    public IdleMath.Rates rates(Station s) { return IdleMath.rates(rules, profession(s), s.row.progress, mods(s)); }

    /** Goods an hour at the station's current level, its quirk's average included. */
    public double perHour(Station s) { return IdleMath.perHour(rules, profession(s), s.row.progress, mods(s)); }

    /**
     * Brings a station up to now in memory. Only what a later bank could not work out again is worth saving: the
     * online bonus and the live bonus, so this does not mark it dirty. Call with the station locked; {@code spies}
     * read beforehand, since the plot lock comes first.
     */
    IdleMath.Banked bank(Station s, long[] spies, long now) {
        var banked = IdleMath.bank(idle, rules, s.row.progress, visit(s, s.running), spies, rates(s), now);
        mirror(s);
        if (banked.levelsFinished() > 0) { s.dirty = true; s.tierCheck = true; }
        return banked;
    }

    /** What a screen shows: the station brought up to now in a copy, and its rate this moment. Nothing is changed or saved. */
    record View(StationProgress progress, IdleMath.Rate rate, long stopsAt, double cap) {}

    View view(Station s) {
        long[] spies = spyEnds(s);
        long now = System.currentTimeMillis();
        synchronized (s) {
            var v = visit(s, s.running);
            var rates = rates(s);
            var p = IdleMath.at(idle, rules, s.row.progress, v, spies, rates, now);
            return new View(p, IdleMath.rate(idle, p, v, spies, rates, now), IdleMath.stopsAt(idle, v), IdleMath.bucketCap(idle, rates, p.level));
        }
    }

    /** Brings a station up to now before a player changes it. Takes and releases its locks. */
    void bankNow(Station s) {
        long[] spies = spyEnds(s);
        synchronized (s) { if (s.row.placed) bank(s, spies, System.currentTimeMillis()); }
    }

    /** Keeps the old fields screens and visuals read in step: the stockpile is the bucket, full is a full bucket. */
    private void mirror(Station s) {
        var p = s.row.progress;
        p.stockpile = p.bucket;
        p.full = p.bucket > 0 && p.bucket >= ProductionMath.cap(rules, profession(s), p, mods(s)) * 0.999;
    }

    private void touch(String ownerKey, long now) {
        var o = owner(ownerKey);
        synchronized (o) {
            if (now - o.lastVisitAt < 60_000) return;
            o.lastVisitAt = now;
        }
        save(o);
    }

    // ---- Vacation ----

    /** What a Vacation would cost and do for this player now. Memory only, safe on any thread. */
    record VacationQuote(long price, long until, long activeUntil, long nextAt, int stations) {
        boolean available(long now) { return activeUntil <= now && nextAt <= now; }
    }

    VacationQuote vacationQuote(UUID player) {
        String key = Owner.player(player).key();
        long now = System.currentTimeMillis();
        var o = owner(key);
        long active, next;
        synchronized (o) { active = o.vacationUntil; next = o.vacationCooldownUntil; }
        int count = (int) stations.values().stream().filter(s -> s.row.placed && key.equals(s.row.owner)).count();
        return new VacationQuote(idle.vacationCoins(), now + Math.round(idle.vacationDays() * IdleMath.DAY), active, next, count);
    }

    /**
     * Buys a Vacation on the production worker: {@code pay} takes the Coins (a storage call) with the receipt it is
     * given, which is the same for every try on one day, so a second click never pays twice. Completes with null when
     * it started, or the reason it did not.
     */
    CompletableFuture<String> startVacation(UUID player, java.util.function.Predicate<String> pay) {
        String key = Owner.player(player).key();
        return CompletableFuture.supplyAsync(() -> {
            long now = System.currentTimeMillis();
            var o = owner(key);
            long oldUntil, oldCooldown;
            synchronized (o) {
                if (o.vacationUntil > now) return "You are already on vacation.";
                if (o.vacationCooldownUntil > now) return "Your next vacation can start in " + ProductionMath.duration((o.vacationCooldownUntil - now) / 1000.0) + ".";
                oldUntil = o.vacationUntil;
                oldCooldown = o.vacationCooldownUntil;
            }
            // The receipt names the last vacation, which only changes once this one is saved: a retry after a failed
            // save or a crash pays with the same receipt, so the Coins are taken once however often it is tried.
            try {
                pay.test("production-vacation:" + key + ":" + oldCooldown);
            } catch (com.hexvane.eterniamod.domain.DomainException refused) {
                return refused.code() == com.hexvane.eterniamod.domain.DomainException.Code.INSUFFICIENT_BALANCE
                    ? "A vacation costs " + ProductionMath.format(idle.vacationCoins()) + " Coins." : "The vacation could not be bought. Try again soon.";
            }
            synchronized (o) {
                o.vacationUntil = now + Math.round(idle.vacationDays() * IdleMath.DAY);
                o.vacationCooldownUntil = now + Math.round(idle.vacationCooldownDays() * IdleMath.DAY);
            }
            try {
                store.save(o);
            } catch (RuntimeException failure) {
                synchronized (o) { o.vacationUntil = oldUntil; o.vacationCooldownUntil = oldCooldown; }
                throw failure;
            }
            return null;
        }, worker);
    }

    // ---- leaderboards and the season goal ----

    /** One line of a profession's board: an owner's best station and what it earned this season. */
    record Standing(String owner, String name, String station, String item, int level, int renown, double goods) {}

    /** Every profession's board, best first, as of the last ranking. Memory only, safe on any thread. */
    Map<String, List<Standing>> standings() { return standings; }

    /** Ranks every owner by their best station on each profession's board. Worker (and load); memory only. */
    void rankStations() {
        var best = new java.util.HashMap<String, Map<String, Standing>>();
        for (Station s : stations.values()) {
            String owner = s.row.owner;
            if (!owner.startsWith("PLAYER:") && !owner.startsWith("GUILD:")) continue;
            try { rank(best, s, owner); }
            catch (RuntimeException broken) { if (plugin != null) plugin.getLogger().atWarning().withCause(broken).log("Station %s was left off the boards", s.row.id); }
        }
        var out = new java.util.HashMap<String, List<Standing>>();
        for (String profession : ProductionStore.RANKED_PROFESSIONS)
            out.put(profession, best.getOrDefault(profession, Map.of()).values().stream()
                .sorted(java.util.Comparator.comparingDouble(Standing::goods).reversed().thenComparing(Standing::name)).toList());
        standings = Map.copyOf(out);
    }

    private void rank(Map<String, Map<String, Standing>> best, Station s, String owner) {
        StationProgress p;
        if (s.row.placed && professions.get(s.row.progress.profession) != null) p = view(s).progress();
        else synchronized (s) { p = s.row.progress.copy(); }
        if (!ProductionStore.RANKED_PROFESSIONS.contains(p.profession) || !(p.lifetime > 0)) return;
        Profession profession = profession(s);
        var standing = new Standing(owner, ownerName(owner), profession.station(),
            profession.good(ProductionMath.tier(rules, p.level)).item(), p.level, p.renown, p.lifetime);
        best.computeIfAbsent(p.profession, k -> new java.util.HashMap<>()).merge(owner, standing, (a, b) -> b.goods() > a.goods() ? b : a);
    }

    /**
     * Names owners from their accounts and guilds in one short read: every unnamed owner, and with {@code guilds}
     * every guild too, so a renamed guild catches up. Worker or load only, never a world thread.
     */
    void nameOwners(boolean guilds) {
        var keys = new ArrayList<String>();
        for (Station s : stations.values()) if (!s.row.owner.isEmpty()) owner(s.row.owner);
        for (var o : owners.values()) synchronized (o) {
            if (o.name.isBlank() || (guilds && o.key.startsWith("GUILD:"))) keys.add(o.key);
        }
        if (keys.isEmpty()) return;
        var names = store.names(keys);
        names.forEach((key, name) -> {
            var o = owners.get(key);
            if (o == null || name.isBlank()) return;
            boolean changed;
            synchronized (o) { changed = !name.equals(o.name); if (changed) o.name = name; }
            if (changed && plugin != null) save(o);
        });
    }

    /** The highest level any of this player's stations reached this season. Memory only. */
    int seasonBest(UUID player) {
        String key = Owner.player(player).key();
        int best = 0;
        for (Station s : stations.values()) {
            if (!key.equals(s.row.owner)) continue;
            // peakLevel survives a Renown rebuild and is cleared with the season, so it covers stations rebuilt before
            // seasonPeak existed.
            synchronized (s) { var p = s.row.progress; best = Math.max(best, Math.max(Math.max(p.seasonPeak, p.peakLevel), p.level)); }
        }
        return best;
    }

    /** Players whose station reached the season goal and who have not been given the title this season. Memory only. */
    List<UUID> goalReached() {
        var out = new ArrayList<UUID>();
        var checked = new HashSet<String>();
        for (Station s : stations.values()) {
            String key = s.row.owner;
            if (!key.startsWith("PLAYER:") || !checked.add(key)) continue;
            var o = owners.get(key);
            if (o != null) synchronized (o) { if (o.goalSeason == season) continue; }
            UUID player;
            try { player = UUID.fromString(key.substring(7)); } catch (IllegalArgumentException bad) { continue; }
            if (seasonBest(player) >= idle.goalLevel()) out.add(player);
        }
        return out;
    }

    /** Records that {@code player} has the season title, so it is not given again this season. */
    void goalGiven(UUID player) {
        var o = owner(Owner.player(player).key());
        synchronized (o) { o.goalSeason = season; }
        if (plugin != null) save(o);
    }

    static final String GOAL_TITLE = "eternia:title/tireless";

    /** Worker: gives the season title to everyone who reached the goal, and tells those online. */
    private void seasonGoals(Set<UUID> online) {
        for (UUID player : giveSeasonTitles(plugin.getServices().ownership(),
                (player, failure) -> plugin.getLogger().atWarning().withCause(failure).log("Season title for %s was not given yet", player)))
            if (online.contains(player)) ProductionFeedback.seasonGoal(player, idle.goalLevel());
    }

    /**
     * Grants the season title to everyone who reached the goal and returns them. The receipt names the season and the
     * player, so a retry never grants twice; a refusal that cannot change is recorded as done, anything else is tried
     * again on the next pass. Worker only: this calls storage.
     */
    List<UUID> giveSeasonTitles(com.hexvane.eterniamod.domain.OwnershipService ownership, java.util.function.BiConsumer<UUID, RuntimeException> failed) {
        var given = new ArrayList<UUID>();
        for (UUID player : goalReached()) {
            try {
                ownership.grant(new com.hexvane.eterniamod.domain.OwnershipService.GrantRequest(
                    "production-goal:" + season + ":" + player, Owner.player(player), GOAL_TITLE,
                    com.hexvane.eterniamod.domain.OwnershipService.Kind.UNLOCK, 1, null));
            } catch (com.hexvane.eterniamod.domain.DomainException refused) {
                failed.accept(player, refused);
                goalGiven(player);
                continue;
            } catch (RuntimeException failure) {
                failed.accept(player, failure);
                continue;
            }
            goalGiven(player);
            given.add(player);
        }
        return given;
    }

    // ---- spying ----

    /** What spying on {@code target} would give {@code spy} now, or why it cannot happen. Memory only. */
    record SpyQuote(String targetName, int left, int boosts, double bonus, String refusal) {}

    SpyQuote spyQuote(UUID spy, Station target) {
        long now = System.currentTimeMillis(), today = IdleMath.day(now);
        String name = ownerName(target.row.owner);
        var home = homePlots(spy);
        int used = 0, boosts = 0;
        Long lastSpied = null;
        for (PlotState plot : home) synchronized (plot) {
            var p = plot.row.plot;
            if (p.spiesDay == today) used = Math.max(used, p.spiesToday);
            boosts = Math.max(boosts, (int) p.spyBoosts.stream().filter(end -> end > now).count());
            Long day = p.spied.get(targetPlayer(target));
            if (day != null && (lastSpied == null || day > lastSpied)) lastSpied = day;
        }
        int left = Math.max(0, idle.spiesDaily() - used);
        String refusal = null;
        if (targetPlayer(target) == null || targetPlayer(target).equals(spy)) refusal = "Only stations of other players can be spied on.";
        else if (home.isEmpty()) refusal = "Place a station of your own first.";
        else if (left == 0) refusal = "You have spied " + idle.spiesDaily() + " times today. More tomorrow.";
        else if (lastSpied != null && today - lastSpied < Math.round(idle.spyWeekDays()))
            refusal = "You spied on " + name + " this week. Try again in " + plural(Math.round(idle.spyWeekDays()) - (today - lastSpied), "day") + ".";
        return new SpyQuote(name, left, boosts, boosts * idle.spyBonus(), refusal);
    }

    /**
     * {@code spy} spies on the owner of {@code target}: every plot holding the spy's own stations gains a boost for
     * {@link IdleRules#spyHours()}, and the owner is told the next time they are online. Memory first, saved by the
     * worker. Returns null when it worked, or the reason it did not.
     */
    String spy(UUID spy, String spyName, Station target) {
        // Checking the limits and spending a spy is one step, so two visits landing together count once. Only spying
        // takes this lock, and nothing holds a station, plot or owner lock while waiting for it.
        synchronized (spyLock) { return spyOnce(spy, spyName, target); }
    }

    private String spyOnce(UUID spy, String spyName, Station target) {
        var quote = spyQuote(spy, target);
        if (quote.refusal() != null) return quote.refusal();
        long now = System.currentTimeMillis(), today = IdleMath.day(now);
        UUID targetPlayer = targetPlayer(target);
        String spyKey = Owner.player(spy).key();
        // The spy's stations earn at the old rate until now, then at the new one.
        for (Station s : stations.values()) {
            if (!s.row.placed || !spyKey.equals(s.row.owner)) continue;
            long[] spies = spyEnds(s);
            synchronized (s) { bank(s, spies, now); }
        }
        for (PlotState plot : homePlots(spy)) {
            synchronized (plot) {
                var p = plot.row.plot;
                p.spyBoosts.removeIf(end -> end <= now);
                p.spyBoosts.add(now + Math.round(idle.spyHours() * IdleMath.HOUR));
                if (p.spiesDay != today) { p.spiesDay = today; p.spiesToday = 0; }
                p.spiesToday++;
                p.spied.put(targetPlayer, today);
                p.spied.values().removeIf(day -> today - day >= Math.round(idle.spyWeekDays()));
                plot.dirty = true;
            }
        }
        var owner = owner(target.row.owner);
        synchronized (owner) {
            owner.visitors.remove(spyName);
            owner.visitors.add(spyName);
            while (owner.visitors.size() > 20) owner.visitors.remove(0);
        }
        if (plugin != null) save(owner);
        return null;
    }

    /** Spies the owner has not been told about yet, emptied once read. For the notice when they are online. */
    List<String> takeVisitors(UUID player) {
        var owner = owners.get(Owner.player(player).key());
        if (owner == null) return List.of();
        List<String> names;
        synchronized (owner) {
            if (owner.visitors.isEmpty()) return List.of();
            names = List.copyOf(owner.visitors);
            owner.visitors.clear();
        }
        if (plugin != null) save(owner);
        return names;
    }

    /** Remembers an owner's name while they are online, so other players' screens never ask storage for it. */
    void seen(UUID player, String name) {
        var owner = owners.get(Owner.player(player).key());
        if (owner == null || name == null || name.isBlank()) return;
        boolean changed;
        synchronized (owner) { changed = !name.equals(owner.name); if (changed) owner.name = name; }
        if (changed && plugin != null) save(owner);
    }

    String ownerName(String ownerKey) {
        var owner = owners.get(ownerKey);
        if (owner == null) return "Another player";
        synchronized (owner) { return owner.name.isBlank() ? "Another player" : owner.name; }
    }

    private List<PlotState> homePlots(UUID player) {
        String key = Owner.player(player).key();
        return stations.values().stream().filter(s -> s.row.placed && key.equals(s.row.owner) && s.row.plot != null)
            .map(s -> s.row.plot).distinct().sorted().map(this::plot).toList();
    }

    private static UUID targetPlayer(Station s) {
        if (!s.row.owner.startsWith("PLAYER:")) return null;
        try { return UUID.fromString(s.row.owner.substring(7)); } catch (IllegalArgumentException bad) { return null; }
    }

    private static String plural(long n, String word) { return n + " " + word + (n == 1 ? "" : "s"); }

    void save(ProductionStore.OwnerRow o) {
        if (queuedOwners.add(o)) worker.execute(() -> {
            queuedOwners.remove(o);
            try { store.save(o); }
            catch (RuntimeException failure) { plugin.getLogger().atWarning().withCause(failure).log("Production owner %s was not saved", o.key); }
        });
    }

    public static long today() { return Math.floorDiv(System.currentTimeMillis(), 86_400_000L); }

    /** Check each interaction against the committed plot and role on the owning world thread. */
    void checkUse(World world, Station s, PlayerRef player, java.util.function.Consumer<Boolean> result) {
        checkUse(world, s, player, "housing.prop.place", result);
    }

    void checkUse(World world, Station s, PlayerRef player, String guildCapability, java.util.function.Consumer<Boolean> result) {
        if (!running() || !s.row.placed) return;
        result.accept(canUse(world, s, player.getUuid(), guildCapability));
    }

    boolean canUse(World world, Station s, UUID actor, String capability) {
        if (!s.row.placed || s.row.plot == null) return false;
        UUID property = s.row.plot;
        var personal = Owner.player(actor);
        if (personal.key().equals(s.row.owner) && "housing.prop.place".equals(capability))
            return HousingAccess.canUseStationNow(plugin.getServices(), personal, property, actor, capability);
        if (!world.getName().equals(s.row.world)) return false;
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var plot = manager.getPlot(property);
        Owner owner = plot == null ? null : HousingAccess.owner(plot);
        return owner != null && owner.key().equals(s.row.owner)
            && HousingAccess.canUseStationNow(plugin.getServices(), owner, property, actor, capability);
    }

    // ---- placing and packing ----

    /** World thread, from the placement code once a station stands. */
    public static java.util.concurrent.CompletableFuture<Boolean> placed(EterniaModPlugin plugin, World world, HubPlotRecord plot, UUID instanceId, PropDefinition def, PlayerRef actor) {
        ProductionRuntime runtime = active;
        String profession = professionOf(def.getId());
        if (runtime == null || profession == null || runtime.professions.get(profession) == null) return java.util.concurrent.CompletableFuture.completedFuture(false);
        Station s = runtime.stations.computeIfAbsent(instanceId, id -> { var row = new StationRow(); row.id = id; row.progress.profession = profession; return new Station(row); });
        synchronized (s) {
            s.row.placeOn(HousingAccess.owner(plot) == null ? "" : HousingAccess.owner(plot).key(), plot.getPlotId());
            s.row.world = world.getName();
            s.row.placed = true;
            // Time spent packed away does not count: it starts earning from now.
            s.row.progress.ranAt = System.currentTimeMillis();
            if (s.row.progress.bankedAt > 0) s.row.progress.bankedAt = s.row.progress.ranAt;
            else IdleMath.migrate(s.row.progress, s.row.progress.ranAt);
            runtime.updatePlotMembership(s);
            s.row.tierShown = 1;
            runtime.locations.remove(s);
            s.located = false;
            s.dirty = true;
        }
        runtime.visuals.locate(world, s);
        runtime.save(s);
        // A station that was packed at a higher tier and placed turned comes back as the first look: put its own back.
        runtime.visuals.placedEffect(world, s);
        return runtime.showTier(world, s, actor == null ? null : actor.getUuid());
    }

    /** World thread, once a station has been packed away. Its progress is kept for when it is placed again. */
    public static void packed(World world, UUID instanceId) {
        ProductionRuntime runtime = active;
        Station s = runtime == null || instanceId == null ? null : runtime.stations.get(instanceId);
        if (s == null) return;
        long[] spies = runtime.spyEnds(s);
        synchronized (s) {
            if (!world.getName().equals(s.row.world)) return;
            if (s.row.placed) runtime.bank(s, spies, System.currentTimeMillis());
            runtime.locations.remove(s);
            s.row.placed = false;
            s.row.progress.ranAt = 0;
            runtime.updatePlotMembership(s);
            s.located = s.running = s.pulse = s.veinFlash = false;
            s.golden = 0;
            s.dirty = true;
        }
        runtime.save(s);
        runtime.visuals.hide(world, s);
    }

    // ---- the worker ----

    private void step() {
        try {
            if (!running()) return;
            long now = System.nanoTime();
            double seconds = Math.min(5, (now - lastStep) / 1e9);
            lastStep = now;
            Universe universe = Universe.get();
            if (universe == null) return;
            var online = new HashSet<UUID>();
            var busyWorlds = new HashSet<String>();
            for (PlayerRef player : universe.getPlayers()) {
                if (player.getWorldUuid() == null) continue;
                online.add(player.getUuid());
                World world = universe.getWorld(player.getWorldUuid());
                if (world != null) busyWorlds.add(world.getName());
            }
            long nowMillis = System.currentTimeMillis();
            var away = advance(online, busyWorlds, nowMillis, seconds, steps % 4 == 0);
            away.forEach((owner, summary) -> ProductionFeedback.away(owner, summary));
            for (PlayerRef player : universe.getPlayers()) {
                if (player.getWorldUuid() == null) continue;
                seen(player.getUuid(), player.getUsername());
                var visitors = takeVisitors(player.getUuid());
                if (!visitors.isEmpty()) ProductionFeedback.spied(player, visitors);
            }
            golden(seconds, online);
            var moving = new java.util.HashSet<String>();
            for (String name : busyWorlds) {
                if (!plugin.getInfrastructure().isHousing(name)) continue;
                World world = universe.getWorld(name);
                if (world != null) {
                    moving.add(name);
                    visualUpdates.submit(world, world, () -> running() && world.isAlive(),
                        () -> { if (world.isInThread()) visuals.refresh(world, seconds); });
                }
            }
            // Give the last visitor's world one empty refresh to retire its visible entities.
            for (String previous : motionWorlds) {
                if (moving.contains(previous)) continue;
                var world = universe.getWorld(previous);
                if (world != null && visuals.hasVisible(world)) {
                    visualUpdates.submit(world,world,() -> running() && world.isAlive(),
                        () -> {
                            if (world.getPlayerRefs().isEmpty()) visuals.refreshVisible(world,seconds,List.of());
                        });
                    moving.add(previous);
                }
            }
            motionWorlds = Set.copyOf(moving);
            if (steps % 4 == 0) {
                menus.tick();
            }
            if (steps % 40 == 0) {
                try {
                    if (steps % 2400 == 0) nameOwners(true);
                    else nameOwners(false);
                    rankStations();
                    seasonGoals(online);
                } catch (RuntimeException failure) {
                    plugin.getLogger().atWarning().withCause(failure).log("Production boards were not refreshed");
                }
            }
            if (++steps % 120 == 0) flush();
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Production step failed");
        }
    }

    /**
     * One step for every placed station: bank those whose owner came or went (and all of them when {@code bankAll}),
     * play out loads where someone watches, and record visits. Returns what each returning owner's stations made.
     */
    java.util.Map<String, Away> advance(Set<UUID> online, Set<String> busyWorlds, long nowMillis, double seconds, boolean bankAll) {
        var away = new java.util.HashMap<String, Away>();
        var visited = new HashSet<String>();
        for (Station s : stations.values()) {
            if (!s.row.placed) continue;
            boolean runs = runs(s, online, busyWorlds);
            boolean changed = runs != s.running;
            long[] spies = bankAll || changed ? spyEnds(s) : null;
            Tick tick = null;
            double cameBack = 0;
            int levelsBack = 0;
            synchronized (s) {
                if (!s.row.placed) continue;
                if (changed) {
                    // The time since the last bank is paid at the old state: online until they left, away until they came.
                    bank(s, spies, nowMillis);
                    var p = s.row.progress;
                    if (runs) {
                        cameBack = p.lifetime - p.awayLifetime;
                        levelsBack = p.level - p.awayLevel;
                    } else {
                        p.awayLifetime = p.lifetime;
                        p.awayLevel = p.level;
                    }
                    s.running = runs;
                    s.dirty = true;
                    s.onlineSavedAt = nowMillis;
                } else if (bankAll) {
                    bank(s, spies, nowMillis);
                    if (runs && nowMillis - s.onlineSavedAt >= ONLINE_SAVE_MILLIS) { s.dirty = true; s.onlineSavedAt = nowMillis; }
                }
                if (s.golden > 0) s.golden = Math.max(0, s.golden - seconds);
                if (runs && visuals.playersNear(s)) tick = live(s, seconds);
                else if (runs) idle(s, seconds);
            }
            if (runs) visited.add(s.row.owner);
            if (s.tierCheck) { s.tierCheck = false; refreshTier(s); }
            if (cameBack >= 1 || levelsBack > 0) {
                away.computeIfAbsent(s.row.owner, owner -> new Away()).add(this, s, Math.max(0, cameBack), levelsBack);
                s.toldFull = s.row.progress.full;
            }
            if (tick != null) {
                if (tick.cycles() > 0) s.pulse = true;
                if (tick.veinStruck()) s.veinFlash = true;
            }
            if (runs && s.row.progress.full && !s.toldFull) ProductionFeedback.full(this, s);
            if (!s.row.progress.full) s.toldFull = false;
        }
        // Visits are recorded after every station has banked, so none of an owner's stations is paid against this one.
        for (String owner : visited) touch(owner, nowMillis);
        return away;
    }

    /**
     * Someone is near the station: its loads play out for real, with their veins, harvests and big catches, Rush and
     * frenzy. How far that differs from the average the bank already pays is the live bonus. Call with it locked.
     */
    private Tick live(Station s, double seconds) {
        var p = s.row.progress;
        double stock = p.stockpile;
        double[] ores = p.oreValue.clone();
        boolean full = p.full;
        Tick tick = ProductionMath.advance(rules, profession(s), p, mods(s), seconds, random);
        p.stockpile = stock;
        System.arraycopy(ores, 0, p.oreValue, 0, ores.length);
        p.full = full;
        p.live += tick.made() - perHour(s) * seconds / 3600;
        if (!tick.finds().isEmpty()) s.dirty = true;
        return tick;
    }

    /** The owner is online but nobody is near: rare finds still turn up, and Rush and frenzy run out. Call with it locked. */
    private void idle(Station s, double seconds) {
        var p = s.row.progress;
        Profession prof = profession(s);
        p.rush = Math.max(0, p.rush - seconds / Math.max(1, rules.rushSeconds() + mods(s).rushSeconds));
        p.frenzySeconds = Math.max(0, p.frenzySeconds - seconds);
        if (prof.finds().isEmpty()) return;
        double perHour = rules.findsPerHour() * (prof.bigCatch() ? 2 : 1) * mods(s).luck;
        if (random.nextDouble() < perHour * seconds / 3600) {
            p.waitingFinds.add(prof.finds().get(random.nextInt(prof.finds().size())).id());
            s.dirty = true;
        }
    }

    /** What one owner's stations made while they were away, for a single notice when they come back. */
    static final class Away {
        double made;
        int stations, full;
        String station = "", unit = "";

        int levels;

        void add(ProductionRuntime runtime, Station s, double goods, int levelsFinished) {
            made += goods;
            levels += levelsFinished;
            stations++;
            if (s.row.progress.full) full++;
            var profession = runtime.profession(s);
            station = profession.station();
            unit = profession.unit();
        }
    }

    /** A player's station runs while they are online anywhere. A guild's runs while anyone is in its world. */
    private boolean runs(Station s, Set<UUID> online, Set<String> busyWorlds) {
        String owner = s.row.owner;
        if (owner.startsWith("PLAYER:")) {
            try { return online.contains(UUID.fromString(owner.substring(7))); } catch (IllegalArgumentException bad) { return false; }
        }
        return busyWorlds.contains(s.row.world);
    }

    /** Golden moments: while a plot's owner is online, now and then one of its stations sparkles for a short while. */
    private void golden(double seconds, Set<UUID> online) {
        var byPlot = new java.util.HashMap<UUID, List<Station>>();
        for (Station s : stations.values()) if (s.row.placed && s.running && s.located) byPlot.computeIfAbsent(s.row.plot, id -> new ArrayList<>()).add(s);
        for (var entry : byPlot.entrySet()) {
            PlotState plot = plot(entry.getKey());
            synchronized (plot) {
                if (plot.goldenIn <= 0) plot.goldenIn = nextGolden();
                if (entry.getValue().stream().anyMatch(s -> s.golden > 0)) continue;
                plot.goldenIn -= seconds;
                if (plot.goldenIn > 0) continue;
                plot.goldenIn = nextGolden();
            }
            Station lucky = entry.getValue().get(random.nextInt(entry.getValue().size()));
            if (visuals.playersNear(lucky)) lucky.golden = rules.goldenWindowSeconds();
        }
    }

    private double nextGolden() {
        return rules.goldenMinSeconds() + random.nextDouble() * (rules.goldenMaxSeconds() - rules.goldenMinSeconds());
    }

    // ---- what players do (world thread) ----

    public record Collected(Haul haul, int streak, int ordersCompleted) {}

    public Collected collect(Station s) { return collect(s, -1); }

    Collected collect(Station s, int ore) {
        bankNow(s);
        PlotState plot = plot(s.row.plot);
        boolean first;
        int streak, completed;
        Haul haul;
        synchronized (plot) {
            synchronized (s) {
                if (s.row.progress.bucket < 1 && s.row.progress.waitingFinds.isEmpty()) return null;
                if (ore != -1 && (!"miner".equals(s.row.progress.profession) || ore < 0 ||
                    ore >= s.row.progress.oreValue.length || s.row.progress.oreValue[ore] < 1)) return null;
                first = plot.row.plot.lastCollectDay != today();
                if (first) plot.row.plot.countCollect(today());
                streak = plot.row.plot.streak;
                haul = IdleMath.collect(idle, rules, s.row.progress, mods(s), rates(s), streak, first, ore, random.nextDouble());
                mirror(s);
                s.toldFull = false;
                s.dirty = true;
            }
            deal(plot, s);
            completed = plot.row.plot.progress("collect", haul.base() + haul.amount());
            plot.dirty = true;
        }
        save(s);
        save(plot);
        return new Collected(haul, streak, completed);
    }

    /**
     * One hand press: up to 20 a day per station. It pays a share of a load, adds Rush, and raises the station's
     * output for the rest of the day, so the time before it is banked first. Returns the goods, 0 when refused.
     */
    public double work(Station s) {
        bankNow(s);
        PlotState plot = plot(s.row.plot);
        double goods;
        synchronized (plot) {
            synchronized (s) {
                long now = System.currentTimeMillis();
                var p = s.progress();
                if (now < p.nextHandAt || !p.recordWork(rules, today())) return 0;
                p.nextHandAt = now + p.handInterval();
                goods = ProductionMath.handWork(rules, p, mods(s));
                s.dirty = true;
            }
            deal(plot, s);
            plot.row.plot.progress("hand", 1);
            plot.dirty = true;
        }
        return goods;
    }

    /** Hand presses left today. */
    public int energyLeft(Station s) {
        synchronized (s) { return Math.max(0, rules.dailyEnergy() - s.progress().pressesOn(today())); }
    }

    /** A build finished in the background: the station's own world checks whether its look should change. */
    private void refreshTier(Station s) {
        if (plugin == null) return;
        String location = s.row.world;
        World world = location == null ? null : Universe.get().getWorld(location);
        if (world == null || !world.isAlive()) return;
        world.execute(() -> {
            if (!running() || !s.row.placed || !location.equals(s.row.world)) return;
            if (!s.located) visuals.locate(world, s);
            visuals.showTier(world, s, null);
        });
    }

    /** Apply a changed station tier from its owning world, completing after the saved replacement. */
    public CompletableFuture<Boolean> showTier(World world, Station station, UUID actor) {
        String location;
        UUID property;
        synchronized (station) {
            if (!station.row.placed) return CompletableFuture.completedFuture(false);
            location = station.row.world;
            property = station.row.plot;
        }
        if (world.getName().equals(location)) return visuals.showTier(world, station, actor);
        World destination = Universe.get().getWorld(location);
        if (destination == null || !destination.isAlive()) return CompletableFuture.completedFuture(false);
        return CompletableFuture.supplyAsync(() -> {
            if (!running() || !destination.isInThread() || !station.row.placed
                || !location.equals(station.row.world) || !property.equals(station.row.plot))
                return CompletableFuture.completedFuture(false);
            if (!station.located) visuals.locate(destination, station);
            return visuals.showTier(destination, station, actor);
        }, destination).thenCompose(result -> result);
    }

    /**
     * Pays for levels: one starts building at once, one more can wait behind it. Returns {levels paid for, milestones
     * crossed}; milestones are crossed when a build finishes, so the second is always 0 here.
     */
    public int[] upgrade(Station s, int count) {
        bankNow(s);
        PlotState plot = plot(s.row.plot);
        int bought, crossed;
        synchronized (plot) {
            synchronized (s) {
                bought = 0;
                long now = System.currentTimeMillis();
                while (bought < count && IdleMath.buyLevel(idle, rules, s.row.progress, now)) bought++;
                if (bought == 0) return new int[] {0, 0};
                crossed = 0;
                s.dirty = true;
            }
            deal(plot, s);
            plot.row.plot.progress("levels", bought);
            plot.dirty = true;
        }
        save(s);
        save(plot);
        return new int[] {bought, crossed};
    }

    /** Hands back the waiting level's price. */
    public boolean cancelQueued(Station s) {
        bankNow(s);
        boolean ok;
        synchronized (s) { ok = IdleMath.cancelQueued(rules, s.row.progress); if (ok) s.dirty = true; }
        if (ok) save(s);
        return ok;
    }

    boolean upgradeOre(Station s, int index) {
        bankNow(s);
        synchronized (s) {
            if (!ProductionMath.upgradeOre(rules, s.progress(), index)) return false;
            s.dirty = true;
        }
        save(s);
        return true;
    }

    public boolean tool(Station s, int tool) {
        bankNow(s);
        boolean ok;
        synchronized (s) { ok = ProductionMath.buyTool(rules, s.row.progress, tool); if (ok) s.dirty = true; }
        if (ok) save(s);
        return ok;
    }

    /** Keeps one of the cards dealt for the oldest milestone still owed. */
    public boolean pick(Station s, String cardId) {
        bankNow(s);
        synchronized (s) {
            if (ProductionMath.talentPicksOwed(rules, s.row.progress) <= 0) return false;
            int milestone = s.row.progress.talents.size() + 1;
            var card = profession(s).card(cardId);
            if (card == null || card.milestone() != milestone) return false;
            s.row.progress.talents.add(cardId);
            s.dirty = true;
        }
        save(s);
        return true;
    }

    public double reshuffleCost(Station s) {
        synchronized (s) { return Math.ceil(ProductionMath.perCycle(rules, s.row.progress, mods(s)) * rules.reshuffleCostCycles() * (1 + s.row.progress.reshuffles)); }
    }

    /** Hands every card back for a fee, so they can be chosen again. */
    public boolean reshuffle(Station s) {
        bankNow(s);
        synchronized (s) {
            double cost = reshuffleCost(s);
            if (s.row.progress.talents.isEmpty() || cost > s.row.progress.purse) return false;
            s.row.progress.purse -= cost;
            s.row.progress.talents.clear();
            s.row.progress.reshuffles++;
            s.dirty = true;
        }
        save(s);
        return true;
    }

    public boolean rebuild(Station s) {
        bankNow(s);
        boolean ok;
        synchronized (s) {
            // A level being built would finish on the rebuilt station, so Renown waits for it.
            ok = s.row.progress.upgradeEndsAt == 0 && ProductionMath.rebuild(rules, s.row.progress);
            if (ok) { s.dirty = true; mirror(s); }
        }
        if (ok) save(s);
        return ok;
    }

    /** The surprise a sparkling station gives when touched: "windfall", "frenzy" or "find". Null when it is not sparkling. */
    public String catchGolden(Station s) {
        if (s.golden <= 0) return null;
        s.golden = 0;
        String kind;
        Profession p = profession(s);
        synchronized (s) {
            int roll = random.nextInt(3);
            if (roll == 0) {
                s.row.progress.live += perHour(s) / 60 * rules.windfallMinutes();
                kind = "windfall";
            } else if (roll == 1 || p.finds().isEmpty()) {
                s.row.progress.frenzySeconds = rules.frenzySeconds();
                kind = "frenzy";
            } else {
                var missing = p.finds().stream().filter(f -> !s.row.progress.finds.contains(f.id())).toList();
                var pool = missing.isEmpty() ? p.finds() : missing;
                s.row.progress.waitingFinds.add(pool.get(random.nextInt(pool.size())).id());
                kind = "find";
            }
            s.dirty = true;
        }
        PlotState plot = plot(s.row.plot);
        synchronized (plot) { deal(plot, s); plot.row.plot.goldenCaught++; plot.row.plot.progress("golden", 1); plot.dirty = true; }
        return kind;
    }

    /** Makes sure today's orders are dealt. Call with the plot locked. */
    private void deal(PlotState plot, Station s) {
        long day = today();
        if (plot.row.plot.ordersDay == day && !plot.row.plot.orders.isEmpty()) return;
        double best = 0;
        for (Station other : stationsOf(s.row.plot)) best = Math.max(best, ProductionMath.perMinute(rules, profession(other), other.row.progress, mods(other)));
        plot.row.plot.dealOrders(day, best);
    }

    public void dealOrders(Station s) {
        PlotState plot = plot(s.row.plot);
        synchronized (plot) { deal(plot, s); }
    }

    // ---- saving ----

    void save(Station s) {
        s.dirty = true;
        if (queuedStations.add(s)) worker.execute(() -> { queuedStations.remove(s); persist(s); });
    }

    void save(PlotState plot) {
        plot.dirty = true;
        if (queuedPlots.add(plot)) worker.execute(() -> { queuedPlots.remove(plot); persist(plot); });
    }

    /** Install the paid layout before the world publishes the new hexagon. The journal waits for its save. */
    public java.util.concurrent.CompletableFuture<Void> saveExpansionRoles(UUID plotId, String roles) {
        var state = plot(plotId);
        synchronized (state) {
            state.plot().roles = roles;
            state.dirty = true;
        }
        return java.util.concurrent.CompletableFuture.runAsync(() -> store.saveDirty(state), worker);
    }

    private void persist(Station station) {
        if (stations.get(station.id()) != station) return;
        try { store.saveDirty(station); }
        catch (RuntimeException failure) { plugin.getLogger().atWarning().withCause(failure).log("Station %s was not saved", station.id()); }
    }

    private void persist(PlotState plot) {
        if (plots.get(plot.row.id) != plot) return;
        try { store.saveDirty(plot); }
        catch (RuntimeException failure) { plugin.getLogger().atWarning().withCause(failure).log("Plot production %s was not saved", plot.row.id); }
    }

    public java.util.concurrent.CompletableFuture<Void> forgetPlayer(UUID player, Set<UUID> properties) {
        String owner = Owner.player(player).key();
        return java.util.concurrent.CompletableFuture.runAsync(() -> {
            stations.forEach((id, station) -> {
                if (owner.equals(station.row.owner)) stations.computeIfPresent(id, (key, current) -> {
                    if (current != station || !owner.equals(current.row.owner)) return current;
                    locations.remove(current);
                    plotStations.assign(current, null);
                    return null;
                });
            });
            properties.forEach(plots::remove);
        }, worker);
    }

    /** At shutdown: stations still running remember now, so the downtime is caught up when their owner is next on. */
    void markStopped(long nowMillis) {
        for (Station s : stations.values()) {
            if (!s.row.placed) continue;
            long[] spies = spyEnds(s);
            synchronized (s) {
                if (!s.row.placed) continue;
                bank(s, spies, nowMillis);
                s.row.progress.ranAt = nowMillis;
                s.running = false;
                s.dirty = true;
            }
        }
    }

    private void flush() {
        for (Station s : stations.values()) if (s.dirty) persist(s);
        for (PlotState p : plots.values()) if (p.dirty) persist(p);
    }

    /** Finds stations standing in a world's plots that this runtime does not know to be placed (a plot moved or restored). */
    void reconcile(World world) {
        var manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        var seen = new HashSet<UUID>();
        for (HubPlotRecord plot : manager.listPlots()) {
            for (HubPlotProp prop : plot.getProps()) {
                String profession = professionOf(prop.getPropId());
                if (profession == null || professions.get(profession) == null || prop.getInstanceId() == null) continue;
                seen.add(prop.getInstanceId());
                Station s = stations.computeIfAbsent(prop.getInstanceId(), id -> { var row = new StationRow(); row.id = id; row.progress.profession = profession; return new Station(row); });
                if (!s.row.placed || !world.getName().equals(s.row.world) || !plot.getPlotId().equals(s.row.plot)) {
                    synchronized (s) {
                        if (!s.row.placed) {
                            s.row.progress.ranAt = System.currentTimeMillis();
                            if (s.row.progress.bankedAt > 0) s.row.progress.bankedAt = s.row.progress.ranAt;
                            else IdleMath.migrate(s.row.progress, s.row.progress.ranAt);
                        }
                        s.row.placed = true; s.row.world = world.getName();
                        s.row.placeOn(HousingAccess.owner(plot) == null ? "" : HousingAccess.owner(plot).key(), plot.getPlotId());
                        updatePlotMembership(s);
                        s.located = false; s.dirty = true;
                    }
                }
                boolean firstLocation = !s.located;
                visuals.place(s, prop);
                if (firstLocation && plot.getOwnerUuid() != null)
                    visuals.showTier(world, s, plot.getOwnerUuid());
            }
        }
        for (Station s : stationsInWorld(world.getName())) {
            if (s.row.placed && world.getName().equals(s.row.world) && !seen.contains(s.row.id)) {
                packed(world, s.id());
            }
        }
    }

    @Override public void close() {
        if (active == this) active = null;
        menus.close();
        accessWorker.shutdownNow();
        mover.shutdown();
        worker.execute(() -> { markStopped(System.currentTimeMillis()); flush(); });
        worker.shutdown();
        try {
            if (!worker.awaitTermination(30, TimeUnit.SECONDS)) plugin.getLogger().atSevere().log("Production saves still pending at shutdown");
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        visuals.close();
    }
}

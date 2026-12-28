package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.hexvane.eterniamod.domain.DomainException.Code.*;

/**
 * Personal teleporters: every placed Teleporter pad has an owner, a name, a note, a type, a picture and a rule for who
 * may use it. There is no list of every pad on the server: a player reaches a pad because it is theirs, because its owner
 * is a friend or in their guild, because the owner chose them, or because they stood on it once ({@link Link}). That one
 * rule ({@link Portal#link}) answers the travel list, the map, stepping onto a pad and both ends of a trip.
 *
 * <p>Methods ending in {@code Now} read committed rows kept in memory and are for display. Anything that changes a
 * record or sends a player somewhere reads storage inside a transaction, on a worker.
 */
public final class PortalService extends DomainSupport {
    /** Who may use a pad. Pads saved before this existed were public ({@code FOUND}) or private ({@code CHOSEN}). */
    public enum Who { FOUND, FRIENDS, CHOSEN }
    /** Why a player can travel to a pad, the strongest reason first. */
    public enum Link { OWN, FRIEND, GUILD, INVITED, FOUND, NONE }
    public enum Kind { SHOP, FARM, TOWN, BUILD, HUNT, MINE }

    /** Whose friend and whose guild mate a player is. May hold only the owners that matter to the question asked. */
    public record Ties(UUID player, Set<UUID> friends, Set<UUID> guildMates) {
        public Ties { friends = Set.copyOf(friends); guildMates = Set.copyOf(guildMates); }
    }

    /** A placed pad. {@code owner} is null for an old pad nobody could be traced to; {@code kind} is null until chosen. */
    public record Portal(String id, String world, int x, int y, int z, UUID owner, String ownerName, String name,
                         Who who, Set<UUID> allowed, Instant placed, String note, Kind kind, String item, String land) {
        public Portal { allowed = Set.copyOf(allowed); }
        public boolean ownedBy(UUID player) { return owner != null && owner.equals(player); }
        /** Why this player can travel here. {@code found} is whether they have stood on it. */
        public Link link(Ties ties, boolean found) {
            if (ownedBy(ties.player())) return Link.OWN;
            if (who != Who.CHOSEN && owner != null) {
                if (ties.friends().contains(owner)) return Link.FRIEND;
                if (ties.guildMates().contains(owner)) return Link.GUILD;
            }
            if (allowed.contains(ties.player())) return Link.INVITED;
            return found && who == Who.FOUND ? Link.FOUND : Link.NONE;
        }
        /** Whether it works for a player standing on it. */
        public boolean opensFor(Ties ties) { return who == Who.FOUND || link(ties, false) != Link.NONE; }
    }
    /** A pad on a player's list. */
    public record Seen(Portal portal, Link link, boolean saved, int visitsThisWeek) {}
    public record Visitor(UUID player, Instant at) {}
    /** Visits to a pad on each of the last seven days, oldest first, and who came last, newest first. */
    public record Visits(LocalDate today, List<Integer> days, List<Visitor> last) {
        public int total() { return days.stream().mapToInt(Integer::intValue).sum(); }
    }
    public record Report(String portal, String name, String ownerName, String world, int x, int y, int z, int count, List<UUID> by, Instant latest) {}
    /** What happened when a player stood at a portal. */
    public enum Visit { OWN, ADDED, KNOWN, PRIVATE }

    public static final int NAME_MAX = 24;
    public static final int KNOWN_MAX = 200;
    public static final int ALLOWED_MAX = 50;
    public static final int NOTE_MAX = 80;
    public static final int SAVED_MAX = 60;
    /** Coming back within this time is the same visit. */
    static final Duration SAME_VISIT = Duration.ofMinutes(30);
    static final int LAST_VISITORS = 12, DAYS = 7;
    private static final String GONE = "That teleporter is gone.", NOT_YOURS = "You can no longer travel to that teleporter.";
    static final String PORTAL = "portal", KNOWN = "portal_known", VISITS = "portal_visits", REPORT = "portal_report";

    private final FriendService friends;
    private final GuildService guilds;
    private final com.hexvane.eterniamod.persistence.BatchedStore batched;
    private final MemoryTable portalRows, knownRows, visitRows;

    PortalService(com.hexvane.eterniamod.persistence.BatchedStore s, Clock c, Supplier<UUID> i, FriendService friends, GuildService guilds) {
        super(s, c, i);
        this.batched = s; this.friends = friends; this.guilds = guilds;
        portalRows = new MemoryTable(s, PORTAL); knownRows = new MemoryTable(s, KNOWN); visitRows = new MemoryTable(s, VISITS);
    }

    /** The player's ties to these owners, from memory. For display only. */
    public Ties tiesNow(UUID player, Collection<UUID> owners) {
        var mine = friends.friendsNow(player).stream().map(FriendService.Friend::id).filter(owners::contains).toList();
        var me = guilds.membershipNow(player).orElse(null);
        var mates = new HashSet<UUID>();
        if (me != null) guilds.membershipsNow(owners).values().forEach(m -> { if (m.guildId().equals(me.guildId())) mates.add(m.playerId()); });
        return new Ties(player, Set.copyOf(mine), mates);
    }

    /** A pad, who the player is to its owner, and whether they have stood on it: read together from storage. */
    private record Met(Portal portal, Ties ties, boolean found) { Link link() { return portal.link(ties, found); } }

    /** Reads a pad and the player's ties to it, then does the work, all in one database transaction. */
    private <T> T meet(UUID player, String id, String gone, java.util.function.BiFunction<TransactionalStore.Transaction, Met, T> work) {
        return batched.batch(() -> {
            var p = find(id).orElseThrow(() -> new DomainException(NOT_FOUND, gone));
            var ties = ties(player, p.owner());
            return store.transaction(tx -> work.apply(tx, new Met(p, ties, knownIds(tx, player).contains(entry(p)))));
        });
    }

    /** The player's ties to one owner, from storage. */
    private Ties ties(UUID player, UUID owner) {
        if (owner == null || owner.equals(player)) return new Ties(player, Set.of(), Set.of());
        var members = guilds.memberships(List.of(player, owner));
        var me = members.get(player); var them = members.get(owner);
        return new Ties(player, friends.areFriends(player, owner) ? Set.of(owner) : Set.of(),
            me != null && them != null && me.guildId().equals(them.guildId()) ? Set.of(owner) : Set.of());
    }

    public static String id(String world, int x, int y, int z) { return world + "@" + x + "," + y + "," + z; }

    // ------------------------------------------------------------------------------------------------ pads

    /** When a pad goes down. Always later than the one it replaces, because the time is what tells the two apart. */
    private Instant after(Portal old) {
        var now = clock.instant();
        return old == null || now.isAfter(old.placed()) ? now : old.placed().plusMillis(1);
    }

    /** Records a newly placed pad, replacing anything left at that spot. The owner learns it at once. */
    public Portal place(UUID owner, String ownerName, String world, int x, int y, int z) {
        Objects.requireNonNull(owner); text(world, "world", 200);
        String id = id(world, x, y, z);
        return store.transaction(tx -> {
            String name = defaultName(tx, owner, ownerName);
            var old = tx.find(PORTAL, id);
            var saved = tx.save(PORTAL, id, old.map(TransactionalStore.Row::revision).orElse(0L), fields("world", world, "x", x, "y", y, "z", z,
                "owner", owner, "ownerName", ownerName == null ? "" : ownerName, "name", name, "private", false, "who", Who.FOUND, "allowed", "", "placed", after(old.map(PortalService::portal).orElse(null)), "state", "ACTIVE"));
            var made = portal(saved);
            learn(tx, owner, made);
            return made;
        });
    }

    /**
     * A pad placed before portals were tracked. Adopted by whoever placed it when the game still knows; otherwise it has
     * no owner and stays public. Returns the existing record when there is one.
     */
    public Portal adopt(String world, int x, int y, int z, UUID placedBy, String placerName) {
        String id = id(world, x, y, z);
        var existing = find(id);
        if (existing.isPresent()) return existing.get();
        if (placedBy != null) return place(placedBy, placerName, world, x, y, z);
        return store.transaction(tx -> portal(tx.save(PORTAL, id, tx.find(PORTAL, id).map(TransactionalStore.Row::revision).orElse(0L), fields("world", world, "x", x, "y", y, "z", z,
            "owner", "", "ownerName", "", "name", "Old teleporter", "private", false, "who", Who.FOUND, "allowed", "", "placed", clock.instant(), "state", "ACTIVE"))));
    }

    /** The pad is gone. Lists that held it no longer show it. */
    public void remove(String id) {
        store.transaction(tx -> { tx.find(PORTAL, id).filter(PortalService::active).ifPresent(r -> save(tx, r, "state", "REMOVED")); return null; });
    }

    public Optional<Portal> find(String id) {
        return store.transaction(tx -> tx.find(PORTAL, id).filter(PortalService::active).map(PortalService::portal));
    }

    /** Every pad in one world, for the map index. */
    public List<Portal> inWorld(String world) {
        return store.transaction(tx -> tx.scan(PORTAL).stream().filter(PortalService::active).filter(r -> r.value("world").equals(world)).map(PortalService::portal).toList());
    }

    /** Every pad, for loading the map index at start. */
    public List<Portal> all() {
        return store.transaction(tx -> tx.scan(PORTAL).stream().filter(PortalService::active).map(PortalService::portal).toList());
    }

    // ------------------------------------------------------------------------------------------------ lists

    /** A player stands at a pad. It joins their list unless they may not use it. */
    public Visit visit(UUID player, String id) {
        return meet(player, id, "This teleporter is not set up yet.", (tx, met) -> {
            var p = met.portal();
            if (p.ownedBy(player)) { learn(tx, player, p); return Visit.OWN; }
            if (!p.opensFor(met.ties())) return Visit.PRIVATE;
            count(tx, player, p);
            if (met.found()) return Visit.KNOWN;
            learn(tx, player, p);
            return Visit.ADDED;
        });
    }

    /** Checks a trip between two pads against storage and returns the destination. */
    public Portal trip(UUID player, String fromId, String toId) {
        return batched.batch(() -> {
            var from = meet(player, fromId, "This teleporter is gone.", (tx, met) -> {
                require(met.portal().opensFor(met.ties()), FORBIDDEN, "You can no longer use this teleporter.");
                return met.portal();
            });
            return meet(player, toId, GONE, (tx, met) -> {
                require(met.link() != Link.NONE, FORBIDDEN, NOT_YOURS);
                require(met.portal().world().equals(from.world()), INVALID_INPUT, "That teleporter is in another world. Go there first.");
                return met.portal();
            });
        });
    }

    /** A player travelled to a pad. The owner's own trips are not visits. */
    public void arrived(UUID player, String id) {
        store.transaction(tx -> { tx.find(PORTAL, id).filter(PortalService::active).map(PortalService::portal).ifPresent(p -> count(tx, player, p)); return null; });
    }

    /** Every pad this player can travel to in any world, their own first, then by name. From memory, for display. */
    public List<Seen> listNow(UUID player) {
        var mine = knownRows.find(player.toString()).orElse(null);
        var found = new HashSet<>(lines(mine, "ids")); var saved = new HashSet<>(lines(mine, "saved"));
        var all = portalRows.rows().stream().filter(PortalService::active).map(PortalService::portal).toList();
        var ties = tiesNow(player, all.stream().map(Portal::owner).filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet()));
        var out = new ArrayList<Seen>();
        for (var p : all) {
            var link = p.link(ties, found.contains(entry(p)));
            if (link != Link.NONE) out.add(new Seen(p, link, saved.contains(entry(p)), visitsNow(p).total()));
        }
        out.sort(Comparator.comparing((Seen s) -> s.link() != Link.OWN).thenComparing(s -> s.portal().name().toLowerCase(Locale.ROOT)).thenComparing(s -> s.portal().id()));
        return List.copyOf(out);
    }

    /** {@link #listNow} as plain pads. */
    public List<Portal> known(UUID player) { return listNow(player).stream().map(Seen::portal).toList(); }

    public Optional<Portal> findNow(String id) { return portalRows.find(id).filter(PortalService::active).map(PortalService::portal); }

    /** This week's visits to a pad, from memory. */
    public Visits visitsNow(Portal p) { return visits(visitRows.find(p.id()).orElse(null), p, LocalDate.now(clock)); }

    /** Takes a pad the player found off their list. Pads they reach another way stay. */
    public void forget(UUID player, String id) {
        store.transaction(tx -> {
            tx.find(PORTAL, id).map(PortalService::portal).ifPresent(p -> require(!p.ownedBy(player), INVALID_INPUT, "Your own teleporters stay on your list."));
            var ids = knownIds(tx, player); var saved = savedIds(tx, player);
            if (ids.removeIf(e -> idOf(e).equals(id)) | saved.removeIf(e -> idOf(e).equals(id))) saveKnown(tx, player, ids, saved);
            return null;
        });
    }

    /** Keeps a pad close at hand. */
    public void save(UUID player, String id) {
        meet(player, id, GONE, (tx, met) -> {
            require(met.link() != Link.NONE, FORBIDDEN, NOT_YOURS);
            var saved = liveOnly(tx, savedIds(tx, player)); String entry = entry(met.portal());
            if (saved.contains(entry)) return null;
            require(saved.size() < SAVED_MAX, CAPACITY, "You can save up to " + SAVED_MAX + " teleporters. Remove one first.");
            saved.add(entry);
            saveKnown(tx, player, knownIds(tx, player), saved);
            return null;
        });
    }

    public void unsave(UUID player, String id) {
        store.transaction(tx -> {
            var saved = savedIds(tx, player);
            if (saved.removeIf(e -> idOf(e).equals(id))) saveKnown(tx, player, knownIds(tx, player), saved);
            return null;
        });
    }

    // ------------------------------------------------------------------------------------------------ reports

    /** Tells staff about a pad. False when this player already has. */
    public boolean report(UUID player, String id) {
        return meet(player, id, GONE, (tx, met) -> {
            var p = met.portal();
            require(!p.ownedBy(player), INVALID_INPUT, "This is your own teleporter.");
            require(met.link() != Link.NONE, FORBIDDEN, NOT_YOURS);
            var old = tx.find(REPORT, id).orElse(null);
            var by = old == null || !old.value("placed").equals(p.placed().toString()) ? new ArrayList<String>() : lines(old, "by");
            if (by.contains(player.toString())) return false;
            if (by.size() < 50) by.add(player.toString());
            tx.save(REPORT, id, old == null ? 0L : old.revision(), fields("by", String.join("\n", by), "placed", p.placed(), "at", clock.instant()));
            return true;
        });
    }

    /** Reported pads that still stand, newest report first. */
    public List<Report> reports() {
        return store.transaction(tx -> {
            var rows = tx.scan(REPORT); var pads = tx.findAll(PORTAL, rows.stream().map(TransactionalStore.Row::key).toList());
            var out = new ArrayList<Report>();
            for (var r : rows) {
                var row = pads.get(r.key());
                if (row == null || !active(row)) continue;
                var p = portal(row); if (!p.placed().toString().equals(r.value("placed"))) continue;
                var by = lines(r, "by").stream().map(UUID::fromString).toList();
                out.add(new Report(p.id(), p.name(), p.ownerName(), p.world(), p.x(), p.y(), p.z(), by.size(), by, Instant.parse(r.value("at"))));
            }
            out.sort(Comparator.comparing(Report::latest).reversed());
            return List.copyOf(out);
        });
    }

    /** Staff have dealt with a pad's reports. False when it had none. */
    public boolean clearReports(String id) {
        return store.transaction(tx -> { var r = tx.find(REPORT, id); r.ifPresent(row -> tx.delete(REPORT, id, row.revision())); return r.isPresent(); });
    }

    // ------------------------------------------------------------------------------------------------ owner settings

    /** How a pad looks to others. An empty item means the plain Teleporter picture. */
    public Portal describe(UUID actor, boolean staff, String id, String name, String note, Kind kind, String item) {
        String cleanName = cleanName(name), cleanNote = cleanNote(note), cleanItem = item == null ? "" : item;
        require(cleanItem.length() <= 120 && cleanItem.matches("[A-Za-z0-9_.:-]*"), INVALID_INPUT, "Pick another picture.");
        return edit(actor, staff, id, r -> fields("name", cleanName, "note", cleanNote, "kind", kind, "item", cleanItem));
    }

    public Portal setWho(UUID actor, boolean staff, String id, Who who) {
        return edit(actor, staff, id, r -> fields("who", who, "private", who != Who.FOUND));
    }

    /** What the land around a pad looks like. Kept the first time it is seen. */
    public Portal noticeLand(String id, String land) {
        return store.transaction(tx -> {
            var row = tx.find(PORTAL, id).filter(PortalService::active).orElseThrow(() -> new DomainException(NOT_FOUND, "This teleporter is gone."));
            return land == null || land.isEmpty() || !row.value("land").isEmpty() ? portal(row) : portal(save(tx, row, "land", land));
        });
    }

    /** Lets one player use this pad whatever its rule is. They see it right away. */
    public Portal allow(UUID actor, boolean staff, String id, UUID other) {
        return edit(actor, staff, id, r -> {
            var allowed = new LinkedHashSet<>(parse(r.value("allowed")));
            require(!other.toString().equals(r.value("owner")), INVALID_INPUT, "The owner can always use this teleporter.");
            require(allowed.contains(other) || allowed.size() < ALLOWED_MAX, CAPACITY, "This teleporter already allows " + ALLOWED_MAX + " players.");
            allowed.add(other);
            return fields("allowed", join(allowed));
        });
    }

    public Portal disallow(UUID actor, boolean staff, String id, UUID other) {
        return edit(actor, staff, id, r -> {
            var allowed = new LinkedHashSet<>(parse(r.value("allowed"))); allowed.remove(other);
            return fields("allowed", join(allowed));
        });
    }

    /** Owner or staff. An ownerless old pad can be changed by staff only. */
    public static boolean mayManage(Portal p, UUID actor, boolean staff) { return staff || p.ownedBy(actor); }

    private Portal edit(UUID actor, boolean staff, String id, java.util.function.Function<TransactionalStore.Row, Map<String, String>> change) {
        return store.transaction(tx -> {
            var row = tx.find(PORTAL, id).filter(PortalService::active).orElseThrow(() -> new DomainException(NOT_FOUND, "This teleporter is gone."));
            require(mayManage(portal(row), actor, staff), FORBIDDEN, "Only the owner can change this teleporter.");
            var merged = new TreeMap<>(row.fields()); merged.putAll(change.apply(row));
            return portal(tx.save(PORTAL, id, row.revision(), merged));
        });
    }

    /** Trims and checks a name: 1 to 24 letters, digits, spaces and simple punctuation. */
    public static String cleanName(String name) {
        String clean = name == null ? "" : name.strip().replaceAll("\\s+", " ");
        require(!clean.isEmpty(), INVALID_INPUT, "Give the teleporter a name.");
        require(clean.length() <= NAME_MAX, INVALID_INPUT, "Teleporter names can be up to " + NAME_MAX + " characters.");
        require(clean.matches("[\\p{L}\\p{N} '.,!?&()#:+]+"), INVALID_INPUT, "Use letters, numbers and spaces in the name.");
        return clean;
    }

    /** Trims and checks a note: up to 80 characters, empty allowed. */
    public static String cleanNote(String note) {
        String clean = note == null ? "" : note.strip().replaceAll("\\s+", " ");
        require(clean.length() <= NOTE_MAX, INVALID_INPUT, "Notes can be up to " + NOTE_MAX + " characters.");
        require(clean.matches("[\\p{L}\\p{N}\\p{P}\\p{Sc}+=~ ]*"), INVALID_INPUT, "Use letters, numbers and simple punctuation in the note.");
        return clean;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private String defaultName(TransactionalStore.Transaction tx, UUID owner, String ownerName) {
        String base = (ownerName == null || ownerName.isBlank() ? "My" : ownerName + "'s") + " teleporter";
        if (base.length() > NAME_MAX - 3) base = "Teleporter";
        long mine = tx.scan(PORTAL).stream().filter(PortalService::active).filter(r -> r.value("owner").equals(owner.toString())).count();
        return mine == 0 ? base : base + " " + (mine + 1);
    }

    /** Adds a pad to a player's found list. Pads that are gone make way first. */
    private void learn(TransactionalStore.Transaction tx, UUID player, Portal p) {
        var ids = knownIds(tx, player);
        if (ids.contains(entry(p))) return;
        ids.removeIf(e -> idOf(e).equals(p.id()));
        if (ids.size() >= KNOWN_MAX) ids = liveOnly(tx, ids);
        require(p.ownedBy(player) || ids.size() < KNOWN_MAX, CAPACITY, "Your teleporter list is full. Forget one first.");
        ids.add(entry(p));
        saveKnown(tx, player, ids, savedIds(tx, player));
    }

    private static List<String> liveOnly(TransactionalStore.Transaction tx, List<String> entries) {
        var rows = tx.findAll(PORTAL, entries.stream().map(PortalService::idOf).distinct().toList());
        var out = new ArrayList<>(entries);
        out.removeIf(e -> { var row = rows.get(idOf(e)); return row == null || !active(row) || !entry(portal(row)).equals(e); });
        return out;
    }

    private void count(TransactionalStore.Transaction tx, UUID player, Portal p) {
        if (p.ownedBy(player)) return;
        var row = tx.find(VISITS, p.id()).orElse(null);
        Instant now = clock.instant(); var today = LocalDate.now(clock);
        var before = visits(row, p, today);
        var last = new ArrayList<>(before.last());
        boolean same = last.stream().anyMatch(v -> v.player().equals(player) && v.at().plus(SAME_VISIT).isAfter(now));
        if (same) return;
        last.removeIf(v -> v.player().equals(player)); last.addFirst(new Visitor(player, now));
        var days = new ArrayList<>(before.days()); days.set(DAYS - 1, days.getLast() + 1);
        tx.save(VISITS, p.id(), row == null ? 0L : row.revision(), fields("placed", p.placed(), "today", today,
            "days", String.join(",", days.stream().map(String::valueOf).toList()),
            "last", String.join("\n", last.stream().limit(LAST_VISITORS).map(v -> v.player() + "|" + v.at()).toList())));
    }

    private static Visits visits(TransactionalStore.Row row, Portal p, LocalDate today) {
        var days = new ArrayList<>(Collections.nCopies(DAYS, 0));
        if (row == null || !row.value("placed").equals(p.placed().toString())) return new Visits(today, List.copyOf(days), List.of());
        long shift = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(row.value("today")), today);
        String[] saved = row.value("days").split(",");
        for (int i = 0; i < DAYS; i++) { long from = i + shift; if (from >= 0 && from < saved.length) days.set(i, Integer.parseInt(saved[(int) from])); }
        var last = lines(row, "last").stream().map(l -> l.split("\\|", 2)).map(l -> new Visitor(UUID.fromString(l[0]), Instant.parse(l[1]))).toList();
        return new Visits(today, List.copyOf(days), last);
    }

    /** A list entry: the portal and when it was placed, so a pad placed again on the same spot starts unknown. */
    private static String entry(Portal p) { return p.id() + "|" + p.placed(); }
    private static String idOf(String entry) { int bar = entry.lastIndexOf('|'); return bar < 0 ? entry : entry.substring(0, bar); }

    private static List<String> knownIds(TransactionalStore.Transaction tx, UUID player) { return lines(tx.find(KNOWN, player.toString()).orElse(null), "ids"); }
    private static List<String> savedIds(TransactionalStore.Transaction tx, UUID player) { return lines(tx.find(KNOWN, player.toString()).orElse(null), "saved"); }

    private static List<String> lines(TransactionalStore.Row row, String field) {
        String text = row == null ? "" : row.value(field);
        return text.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(text.split("\n")));
    }

    private static void saveKnown(TransactionalStore.Transaction tx, UUID player, List<String> ids, List<String> saved) {
        var old = tx.find(KNOWN, player.toString());
        tx.save(KNOWN, player.toString(), old.map(TransactionalStore.Row::revision).orElse(0L), fields("ids", String.join("\n", ids), "saved", String.join("\n", saved)));
    }

    private static boolean active(TransactionalStore.Row r) { return r.value("state").equals("ACTIVE"); }

    private static Portal portal(TransactionalStore.Row r) {
        String owner = r.value("owner");
        return new Portal(r.key(), r.value("world"), (int) r.number("x"), (int) r.number("y"), (int) r.number("z"),
            owner.isEmpty() ? null : UUID.fromString(owner), r.value("ownerName"), r.value("name"), who(r),
            parse(r.value("allowed")), Instant.parse(r.value("placed")), r.value("note"), kind(r),
            r.value("item"), r.value("land"));
    }

    private static Who who(TransactionalStore.Row r) {
        String who = r.value("who");
        // Pads saved before the choice existed. Public ones had to be found, and still do.
        return who.isEmpty() ? r.value("private").equals("true") ? Who.CHOSEN : Who.FOUND : Who.valueOf(who);
    }

    private static Kind kind(TransactionalStore.Row r) { String kind = r.value("kind"); return kind.isEmpty() ? null : Kind.valueOf(kind); }

    private static Set<UUID> parse(String text) {
        var out = new LinkedHashSet<UUID>();
        if (text != null) for (String s : text.split(",")) if (!s.isBlank()) out.add(UUID.fromString(s.trim()));
        return out;
    }

    private static String join(Collection<UUID> ids) { return String.join(",", ids.stream().map(UUID::toString).toList()); }
}

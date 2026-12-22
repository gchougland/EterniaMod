package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;

/**
 * The houses and decorations every player gets free, chosen by admins in the starter and shop menu. One
 * {@code starter_content} row per content id ({@code state} is {@code free} or {@code off}), so turning an item off
 * keeps its row and the defaults are never brought back. Rows start from {@link #DEFAULTS} the first time the list is
 * read. Players receive the free items when they join, each once ({@code starter-v1} receipts).
 */
public final class StarterContentService extends DomainSupport {
    static final String NAMESPACE = "starter_content";
    /** The free starter items before an admin changes anything. */
    public static final List<String> DEFAULTS = List.of(
        "eternia:house/darkwood_cabin", "eternia:house/lightwood_cabin", "eternia:house/log_cabin", "eternia:house/autumns_nook", "eternia:house/ember_cottage", "eternia:house/grays_cottage",
        "eternia:prop/aqua_lamp", "eternia:prop/station_miner", "eternia:prop/station_farmer", "eternia:prop/station_fisher", "eternia:prop/station_lumberjack", "eternia:prop/log_cabin_porch");
    /**
     * Defaults added after servers had already written theirs: each is made free once on such a server too, then left
     * to the admins like the rest. Marker row per item.
     */
    static final List<String> ADDED_LATER = List.of("eternia:house/autumns_nook", "eternia:house/ember_cottage", "eternia:house/grays_cottage", "eternia:prop/station_farmer", "eternia:prop/station_fisher", "eternia:prop/station_lumberjack", "eternia:prop/log_cabin_porch");

    private static final List<String> STARTER_FURNITURE = List.of(
        "eternia:prop/lumberjack_bed",
        "eternia:prop/lumberjack_chair",
        "eternia:prop/lumberjack_lamp",
        "eternia:prop/lumberjack_shelf",
        "eternia:prop/lumberjack_table",
        "eternia:prop/lumberjack_wardrobe",
        "eternia:prop/tavern_bed",
        "eternia:prop/tavern_chair",
        "eternia:prop/tavern_shelf",
        "eternia:prop/tavern_stool",
        "eternia:prop/tavern_table",
        "eternia:prop/tavern_wardrobe",
        "eternia:prop/tavern_bench",
        "eternia:prop/village_bed",
        "eternia:prop/village_chair",
        "eternia:prop/village_shelf_full",
        "eternia:prop/village_stool",
        "eternia:prop/village_table",
        "eternia:prop/village_wardrobe",
        "eternia:prop/village_bench");

    StarterContentService(TransactionalStore store, Clock clock, Supplier<UUID> ids) { super(store, clock, ids); }

    /** Content ids that are free at the start, in id order. */
    public List<String> free() { return store.transaction(StarterContentService::freeIn); }

    /** Content ids that are free at the start, read inside an open transaction. */
    public static List<String> freeIn(TransactionalStore.Transaction tx) {
        seed(tx);
        var out = new ArrayList<String>();
        for (var row : tx.scan(NAMESPACE)) if (row.value("state").equals("free")) out.add(row.key());
        out.sort(null);
        return List.copyOf(out);
    }

    /** Makes an item free at the start or not. Returns true when anything changed. */
    public boolean setFree(String contentId, boolean free) {
        require(contentId != null && (contentId.startsWith("eternia:house/") || contentId.startsWith("eternia:prop/")),
            DomainException.Code.INVALID_INPUT, "Only houses and decorations can be starter items");
        content(contentId);
        return store.transaction(tx -> {
            seed(tx);
            String state = free ? "free" : "off";
            var row = tx.find(NAMESPACE, contentId);
            if (row.isPresent() && row.get().value("state").equals(state)) return false;
            if (row.isEmpty()) tx.save(NAMESPACE, contentId, 0, fields("state", state));
            else tx.save(NAMESPACE, contentId, row.get().revision(), changed(row.get(), "state", state));
            return true;
        });
    }

    /** Writes the defaults once, the first time the list is used; a marker row remembers it was done. */
    private static void seed(TransactionalStore.Transaction tx) {
        if (tx.find(NAMESPACE, "~starter-furniture-v1").isEmpty()) {
            for (String id : STARTER_FURNITURE) {
                if (tx.find(NAMESPACE, id).isEmpty()) tx.save(NAMESPACE, id, 0, fields("state", "free"));
            }
            tx.save(NAMESPACE, "~starter-furniture-v1", 0, fields("state", "marker"));
        }
        if (tx.find(NAMESPACE, "~seeded").isEmpty()) {
            for (String id : DEFAULTS) if (tx.find(NAMESPACE, id).isEmpty()) tx.save(NAMESPACE, id, 0, fields("state", "free"));
            tx.save(NAMESPACE, "~seeded", 0, fields("state", "marker"));
            for (String id : ADDED_LATER) tx.save(NAMESPACE, "~seeded:" + id, 0, fields("state", "marker"));
            return;
        }
        for (String id : ADDED_LATER) {
            if (tx.find(NAMESPACE, "~seeded:" + id).isPresent()) continue;
            if (tx.find(NAMESPACE, id).isEmpty()) tx.save(NAMESPACE, id, 0, fields("state", "free"));
            tx.save(NAMESPACE, "~seeded:" + id, 0, fields("state", "marker"));
        }
    }
}

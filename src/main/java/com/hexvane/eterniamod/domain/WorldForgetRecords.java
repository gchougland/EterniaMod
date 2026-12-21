package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.TransactionalStore.Row;
import com.hexvane.eterniamod.persistence.TransactionalStore.Transaction;
import java.util.*;

/**
 * Database side of /e admin setup forget: the rows a deleted world leaves behind. Only what stood in that world goes.
 * Packed homes and packed furnishings are the players' own and stay, as do ranks, grants, purchases and receipts of
 * anything else. Callers run this on a storage worker, never on a world or tick thread.
 */
public final class WorldForgetRecords {
    private WorldForgetRecords() {}

    /** Home plots standing in the world, furnishings placed on them, portal pads, and wild land claims. */
    public record Counts(int homes, int placed, int portals, int wildClaims, List<String> portalIds) {
        public Counts { portalIds = List.copyOf(portalIds); }
        public boolean any() { return homes + placed + portals + wildClaims > 0; }
    }

    /** Reads what {@link #wipe} would remove. */
    public static Counts count(EterniaServices services, String world) {
        return services.batch(() -> services.store().transaction(tx -> scan(tx, world, false)));
    }

    /** Removes every row {@link #count} reports, in one transaction. Safe to run again: a second run finds nothing. */
    public static Counts wipe(EterniaServices services, String world) {
        return services.batch(() -> services.store().transaction(tx -> scan(tx, world, true)));
    }

    private static Counts scan(Transaction tx, String world, boolean remove) {
        Objects.requireNonNull(world);
        // Plots standing in the world. A packed home is the player's to set down again elsewhere, so it stays.
        var homes = new ArrayList<Row>();
        var properties = new HashSet<String>();
        for (Row r : tx.scan("housing_slot")) {
            if (!world.equals(r.value("world")) || "PACKED".equals(r.value("state"))) continue;
            homes.add(r);
            properties.add(r.value("property"));
        }
        // Furnishings that stood on those plots went with the world. Packed ones are still the player's.
        var placed = new ArrayList<Row>();
        var instances = new HashSet<String>();
        for (Row r : tx.scan("placed_instance")) {
            if (!properties.contains(r.value("property")) || !"PLACED".equals(r.value("state"))) continue;
            placed.add(r);
            instances.add(r.key());
        }
        var portals = new ArrayList<Row>();
        for (Row r : tx.scan(PortalService.PORTAL))
            if (world.equals(r.value("world")) && "ACTIVE".equals(r.value("state"))) portals.add(r);
        var claims = new ArrayList<Row>();
        for (Row r : tx.scan(WildLandService.CLAIMS))
            if (world.equals(r.value("world")) && "LIVE".equals(r.value("state"))) claims.add(r);
        var portalIds = portals.stream().map(Row::key).toList();
        if (remove) {
            for (Row r : homes) tx.delete("housing_slot", r.key(), r.revision());
            for (Row r : placed) tx.delete("placed_instance", r.key(), r.revision());
            for (Row r : tx.scan("instance_receipt"))
                if (instances.contains(r.value("instance"))) tx.delete("instance_receipt", r.key(), r.revision());
            for (String property : properties)
                tx.find("production_plot", property).ifPresent(r -> tx.delete("production_plot", r.key(), r.revision()));
            // Pads and claims end the way their own removals end them, so ids stay reusable and lists drop them.
            for (Row r : portals) DomainSupport.save(tx, r, "state", "REMOVED");
            for (Row r : claims) DomainSupport.save(tx, r, "state", "ENDED", "paid", "");
            if (!claims.isEmpty()) {
                var touched = tx.find(WildLandService.WORLD, world);
                tx.save(WildLandService.WORLD, world, touched.map(Row::revision).orElse(0L),
                    DomainSupport.fields("changed", System.currentTimeMillis()));
            }
        }
        return new Counts(homes.size(), placed.size(), portals.size(), claims.size(), portalIds);
    }
}

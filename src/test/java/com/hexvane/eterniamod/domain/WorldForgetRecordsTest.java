package com.hexvane.eterniamod.domain;

import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Forgetting a deleted world removes only what stood in it; what players still hold stays. */
class WorldForgetRecordsTest {
    private final EterniaServices services = new EterniaServices(new InMemoryStore());

    private void row(String namespace, String key, String... fields) {
        var map = new TreeMap<String,String>();
        for (int i = 0; i < fields.length; i += 2) map.put(fields[i], fields[i + 1]);
        services.store().transaction(tx -> tx.save(namespace, key, 0, map));
    }
    private Optional<String> value(String namespace, String key, String field) {
        return services.store().transaction(tx -> tx.find(namespace, key).map(r -> r.value(field)));
    }
    private boolean present(String namespace, String key) { return services.store().transaction(tx -> tx.find(namespace, key).isPresent()); }

    @Test void onlyWhatStoodInTheWorldGoesAndASecondRunFindsNothing() {
        row("housing_slot", "p1", "property", "p1", "world", "lands", "state", "ACTIVE");
        row("housing_slot", "p2", "property", "p2", "world", "lands", "state", "PACKED");
        row("housing_slot", "p3", "property", "p3", "world", "hub", "state", "ACTIVE");
        row("placed_instance", "i1", "property", "p1", "state", "PLACED");
        row("placed_instance", "i2", "property", "p1", "state", "PACKED");
        row("placed_instance", "i3", "property", "p2", "state", "PACKED");
        row("placed_instance", "i4", "property", "p3", "state", "PLACED");
        row("instance_receipt", "r1", "instance", "i1", "property", "p1");
        row("instance_receipt", "r2", "instance", "i2", "property", "p1");
        row("instance_receipt", "r4", "instance", "i4", "property", "p3");
        row("production_plot", "p1", "x", "1");
        row("production_plot", "p3", "x", "1");
        row(PortalService.PORTAL, "lands@1,2,3", "world", "lands", "state", "ACTIVE");
        row(PortalService.PORTAL, "lands@4,5,6", "world", "lands", "state", "REMOVED");
        row(PortalService.PORTAL, "hub@1,2,3", "world", "hub", "state", "ACTIVE");
        row(WildLandService.CLAIMS, "c1", "world", "lands", "state", "LIVE", "paid", "x");
        row(WildLandService.CLAIMS, "c2", "world", "hub", "state", "LIVE", "paid", "x");

        var expected = new WorldForgetRecords.Counts(1, 1, 1, 1, List.of("lands@1,2,3"));
        assertEquals(expected, WorldForgetRecords.count(services, "lands"));
        assertTrue(present("housing_slot", "p1"), "Counting changes nothing");
        assertEquals(expected, WorldForgetRecords.wipe(services, "lands"));

        assertFalse(present("housing_slot", "p1"));
        assertTrue(present("housing_slot", "p2"), "A packed home is the player's and stays");
        assertTrue(present("housing_slot", "p3"));
        assertFalse(present("placed_instance", "i1"));
        assertTrue(present("placed_instance", "i2"), "Packed furnishings stay");
        assertTrue(present("placed_instance", "i3"));
        assertTrue(present("placed_instance", "i4"));
        assertFalse(present("instance_receipt", "r1"));
        assertTrue(present("instance_receipt", "r2"));
        assertTrue(present("instance_receipt", "r4"));
        assertFalse(present("production_plot", "p1"));
        assertTrue(present("production_plot", "p3"));
        assertEquals(Optional.of("REMOVED"), value(PortalService.PORTAL, "lands@1,2,3", "state"));
        assertEquals(Optional.of("ACTIVE"), value(PortalService.PORTAL, "hub@1,2,3", "state"));
        assertEquals(Optional.of("ENDED"), value(WildLandService.CLAIMS, "c1", "state"));
        assertEquals(Optional.of(""), value(WildLandService.CLAIMS, "c1", "paid"));
        assertEquals(Optional.of("LIVE"), value(WildLandService.CLAIMS, "c2", "state"));
        assertTrue(present(WildLandService.WORLD, "lands"), "Ending a claim touches its world so a racing claim retries");
        assertTrue(services.portals().inWorld("lands").isEmpty());

        var none = new WorldForgetRecords.Counts(0, 0, 0, 0, List.of());
        assertEquals(none, WorldForgetRecords.wipe(services, "lands"));
        assertFalse(none.any());
        assertEquals(none, WorldForgetRecords.count(services, "never"));
    }
}

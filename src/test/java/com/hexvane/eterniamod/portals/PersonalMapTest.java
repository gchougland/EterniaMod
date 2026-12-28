package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.domain.PortalService;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PersonalMapTest {
    private static PortalService.Portal portal(String world, int x) {
        return new PortalService.Portal(PortalService.id(world, x, 64, 0), world, x, 64, 0, UUID.randomUUID(), "Aria", "P" + x, PortalService.Who.FOUND, Set.of(), Instant.EPOCH, "", null, "", "");
    }

    @Test void mapShowsOnlyThisWorldsPortalsFromTheViewersOwnList() {
        var list = List.of(portal("Orbis", 1), portal("Hub", 2), portal("Orbis", 3));
        assertEquals(List.of("P1", "P3"), PortalIndex.visible(list, "Orbis").stream().map(PortalService.Portal::name).toList());
        assertTrue(PortalIndex.visible(List.of(), "Orbis").isEmpty());
    }

    @Test void portalReadsAreCoalescedPerSessionAndBackOffOnFailure() {
        var reads = new ArrayList<java.util.concurrent.CompletableFuture<List<PortalService.Portal>>>();
        var clock = new AtomicLong(1000);
        var index = new PortalIndex(null, id -> {
            var result = new java.util.concurrent.CompletableFuture<List<PortalService.Portal>>();
            reads.add(result);
            return result;
        }, clock::get);
        UUID player = UUID.randomUUID(), other = UUID.randomUUID();
        for (int i = 0; i < 100; i++) {
            assertTrue(index.inWorld(player, "Hub").isEmpty());
            assertTrue(index.inWorld(other, "Hub").isEmpty());
        }
        assertEquals(2, reads.size());
        index.forget(player);
        index.inWorld(player, "Hub");
        var fresh = portal("Hub", 3);
        reads.get(2).complete(List.of(fresh));
        reads.get(0).complete(List.of(portal("Hub", 1)));
        assertEquals(List.of(fresh), index.inWorld(player, "Hub"));
        reads.get(1).completeExceptionally(new IllegalStateException("Storage unavailable"));
        for (int i = 0; i < 100; i++) index.inWorld(other, "Hub");
        assertEquals(3, reads.size());
        clock.addAndGet(5000);
        index.inWorld(other, "Hub");
        assertEquals(4, reads.size());
    }

    @Test void padsCountForTheirOwnerInTheirWorldOnly() {
        var index = new PortalIndex(null, id -> new java.util.concurrent.CompletableFuture<>(), () -> 1000L);
        UUID aria = UUID.randomUUID(), bram = UUID.randomUUID();
        var saved = new PortalService.Portal("Orbis@1,64,0", "Orbis", 1, 64, 0, aria, "Aria", "P", PortalService.Who.FOUND, Set.of(), Instant.EPOCH, "", null, "", "");
        var broken = new PortalService.Portal("Orbis@2,64,0", "Orbis", 2, 64, 0, aria, "Aria", "P", PortalService.Who.FOUND, Set.of(), Instant.EPOCH, "", null, "", "");
        var old = new PortalService.Portal("Orbis@3,64,0", "Orbis", 3, 64, 0, null, "", "Old portal", PortalService.Who.FOUND, Set.of(), Instant.EPOCH, "", null, "", "");
        index.removed(broken.id());
        index.placed("Orbis@9,64,0", aria);
        index.loaded(List.of(saved, broken, old));
        assertTrue(index.ownersReady());
        assertEquals(2, index.count(aria, "Orbis"), "one saved, one just placed; the broken one stays gone");
        assertEquals(0, index.count(aria, "Orbis Two"));
        assertEquals(0, index.count(bram, "Orbis"));
        index.removed(saved.id());
        assertEquals(1, index.count(aria, "Orbis"));
    }

    @Test void sharedMarkersShowToTheirMakerOnly() {
        UUID me = UUID.randomUUID(), them = UUID.randomUUID();
        assertTrue(PersonalMapMarkers.sharedVisibleTo(me, me));
        assertFalse(PersonalMapMarkers.sharedVisibleTo(me, them));
        assertFalse(PersonalMapMarkers.sharedVisibleTo(me, null));
    }

    @Test void newMarkersAreAlwaysSavedPersonal() {
        var packet = new com.hypixel.hytale.protocol.packets.worldmap.CreateUserMarker(1, 2, "Camp", "User1.png", null, true);
        assertFalse(PersonalMapMarkers.personalOnly(null, packet), "the packet still goes through");
        assertFalse(packet.shared);
    }

    @Test void arrivingOnAPadIgnoresTheFirstStepOnly() {
        var now = new AtomicLong(1000);
        var guard = new PortalArrivals(now::get);
        UUID p = UUID.randomUUID();
        var pad = new Vector3i(5, 64, 5);
        assertFalse(guard.justArrived(p, "Orbis", pad));
        guard.arrived(p, "Orbis", pad);
        assertFalse(guard.justArrived(p, "Orbis", new Vector3i(6, 64, 5)), "another pad opens as usual");
        assertTrue(guard.justArrived(p, "Orbis", pad));
        assertFalse(guard.justArrived(p, "Orbis", pad), "stepping back on opens the menu");
        guard.arrived(p, "Orbis", pad);
        now.addAndGet(PortalArrivals.WINDOW_MILLIS + 1);
        assertFalse(guard.justArrived(p, "Orbis", pad), "it wears off");
    }

    @Test void closingTheMenuAtTheDepartureDoesNotWakeTheArrivalPad() {
        var guard = new PortalArrivals(() -> 1000);
        UUID p = UUID.randomUUID();
        var from = new Vector3i(0, 64, 0); var to = new Vector3i(300, 70, 10);
        guard.arrived(p, "Orbis", to);      // sent to the destination
        guard.arrived(p, "Orbis", from);    // then the menu closed at the departure pad
        assertTrue(guard.justArrived(p, "Orbis", to), "landing on the destination stays quiet");
        assertTrue(guard.justArrived(p, "Orbis", from));
    }

    @Test void portalBlockIds() {
        assertTrue(PortalBootstrap.isPortalBlock("Teleporter"));
        assertTrue(PortalBootstrap.isPortalBlock("*Teleporter_State_Definitions_Active"));
        assertFalse(PortalBootstrap.isPortalBlock("GoblinLab_Teleporter"));
        assertFalse(PortalBootstrap.isPortalBlock(null));
    }

    @Test void distanceText() {
        assertEquals("12 blocks", PortalText.blocks(12.2));
        assertEquals("1.5k blocks", PortalText.blocks(1499.6));
    }
}

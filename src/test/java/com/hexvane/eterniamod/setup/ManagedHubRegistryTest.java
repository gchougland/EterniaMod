package com.hexvane.eterniamod.setup;

import com.google.gson.Gson;
import com.hexvane.eterniamod.housing.relocation.SnapshotFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static com.hexvane.eterniamod.setup.ManagedHubRegistry.*;

class ManagedHubRegistryTest {
    @TempDir Path directory;
    private final UUID builder=UUID.randomUUID();
    private final Pose start=new Pose(12,70,12,0);

    @Test void publicLocationsUseTheTownPlazaAndPortalsUseTheirOwnWorld() throws Exception {
        var plan = com.hexvane.eterniamod.town.TownPlan.load();
        var landmarks = new TownLandmarks(plan);
        var plaza = new com.hexvane.eterniamod.housing.PlotRect(500, -400,
            plan.plaza.max[0] - plan.plaza.min[0] + 1, plan.plaza.max[1] - plan.plaza.min[1] + 1);
        assertTrue(landmarks.matches(plaza));
        assertFalse(landmarks.matches(start.footprint()));
        var names = landmarks.places.stream().map(TownLandmarks.Place::name).toList();
        assertTrue(names.containsAll(List.of("Builders Hall", "Town Center", "Crown Store", "Bakery", "East Gate")));
        var stalls = landmarks.places.stream().filter(place -> place.name().equals("Market Stall")).toList();
        assertEquals(4, stalls.size());
        for (var piece : plan.features) {
            if (!piece.prefab.contains("/Eternia_Stall_")) continue;
            assertTrue(stalls.contains(new TownLandmarks.Place("Market Stall", "Eternia_Shop.png",
                piece.at[0] - plan.plaza.min[0], piece.at[1] - plan.plaza.min[1])));
        }
        var cells = new HashSet<String>();
        for (var place : landmarks.places) {
            assertTrue(plaza.contains(plaza.x() + place.x(), plaza.z() + place.z()));
            assertTrue(cells.add(place.x() + "," + place.z()), place.name());
        }
        var registry = new ManagedHubRegistry(directory);
        var portal = registry.create(Kind.PORTAL, "hub", "Eternia_World_Portal", start, builder);
        assertTrue(registry.activeServices("hub").isEmpty());
        var placed = registry.complete(portal.id(), portal.revision());
        var restarted = new ManagedHubRegistry(directory);
        assertEquals(List.of(placed), restarted.activeServices("hub"));
        assertTrue(restarted.activeServices("adventure").isEmpty());
    }

    @Test void interruptedNpcMovesRetainBothFootprintsAndStableIdentityAcrossRestart()throws Exception {
        var registry=new ManagedHubRegistry(directory);
        var placing=registry.create(Kind.NPC,"hub","Eternia_Greeter",start,builder);
        assertTrue(registry.activeServices("hub").isEmpty());
        assertEquals(placing,new ManagedHubRegistry(directory).find(placing.id()).orElseThrow());
        var active=registry.complete(placing.id(),placing.revision());
        assertEquals(List.of(active),registry.activeServices("hub"));
        assertTrue(registry.activeServices("housing").isEmpty());
        var destination=new Pose(20,70,16,1.5f);
        var moving=registry.begin(active.id(),active.revision(),State.MOVING,destination,builder);
        var restarted=new ManagedHubRegistry(directory);
        var pending=restarted.find(active.id()).orElseThrow();
        assertTrue(restarted.activeServices("hub").isEmpty());
        assertEquals(moving,pending);
        assertEquals(List.of(destination.footprint(),start.footprint()),pending.footprints());
        var moved=restarted.complete(pending.id(),pending.revision());
        assertEquals(List.of(moved),new ManagedHubRegistry(directory).activeServices("hub"));
        assertEquals(active.id(),moved.id());
        assertEquals("Eternia_Greeter",moved.role());
        assertEquals(State.ACTIVE,moved.state());
        assertNull(moved.source());
        assertEquals(List.of(destination.footprint()),moved.footprints());
        var removing=restarted.begin(moved.id(),moved.revision(),State.REMOVING,null,builder);
        var afterRemovalRestart=new ManagedHubRegistry(directory);
        assertEquals(removing,afterRemovalRestart.find(moved.id()).orElseThrow());
        var removed=afterRemovalRestart.complete(removing.id(),removing.revision());
        assertTrue(afterRemovalRestart.activeServices("hub").isEmpty());
        assertFalse(removed.live());
        assertEquals(removed,new ManagedHubRegistry(directory).find(removed.id()).orElseThrow());
    }

    @Test void everyHubServiceHasItsOwnPackagedMapIcon() throws IOException {
        var icons = new HashSet<String>();
        for (var npc : HubNpcIdentity.values()) {
            try (var stream = getClass().getResourceAsStream("/Common/UI/WorldMap/MapMarkers/" + npc.role() + ".png")) {
                assertNotNull(stream, npc.role());
                byte[] bytes = stream.readAllBytes();
                assertNotNull(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes)));
                assertTrue(icons.add(Base64.getEncoder().encodeToString(bytes)), npc.role());
            }
        }
    }

    @Test void staleOrRepeatedConfirmationsCannotReplacePendingWorkOrReviveRemovedServices()throws Exception {
        var registry=new ManagedHubRegistry(directory);
        var placing=registry.create(Kind.NPC,"hub","Eternia_Housing",start,builder);
        assertThrows(IllegalStateException.class,()->registry.begin(placing.id(),placing.revision(),State.REMOVING,null,builder));
        var active=registry.complete(placing.id(),placing.revision());
        assertThrows(IllegalStateException.class,()->registry.complete(placing.id(),placing.revision()));
        assertThrows(IllegalStateException.class,()->registry.complete(active.id(),active.revision()));
        assertThrows(IllegalStateException.class,()->registry.begin(active.id(),placing.revision(),State.REMOVING,null,builder));
        var removing=registry.begin(active.id(),active.revision(),State.REMOVING,null,builder);
        assertThrows(IllegalStateException.class,()->registry.begin(removing.id(),removing.revision(),State.MOVING,new Pose(30,70,30,0),builder));
        var removed=registry.complete(removing.id(),removing.revision());
        assertThrows(IllegalStateException.class,()->registry.begin(removed.id(),removed.revision(),State.MOVING,start,builder));
        assertEquals(removed,new ManagedHubRegistry(directory).find(removed.id()).orElseThrow());
    }

    @Test void corruptedSnapshotOrMissingHeadFailsWithoutInventingAnEmptyRegistry()throws Exception {
        var registry=new ManagedHubRegistry(directory);
        registry.create(Kind.PORTAL,"hub","Eternia_World_Portal",start,builder);
        Path pointer=directory.resolve("current.pointer");
        var saved=new Gson().fromJson(Files.readString(pointer),SnapshotFiles.Saved.class);
        Files.writeString(directory.resolve(saved.reference()),"{}");
        assertThrows(IOException.class,()->new ManagedHubRegistry(directory));
        Files.delete(pointer);
        assertThrows(IOException.class,()->new ManagedHubRegistry(directory));
    }

    @Test void invalidServiceMetadataAndDuplicateDurableIdentitiesAreRejected()throws Exception {
        var registry=new ManagedHubRegistry(directory);
        assertThrows(IllegalArgumentException.class,()->registry.create(Kind.NPC,"hub","Unmanaged_Role",start,builder));
        assertThrows(IllegalArgumentException.class,()->new Pose(0,0,0,0));
        assertThrows(IllegalArgumentException.class,()->new Pose(0,70,0,Float.NaN));
        var portal=registry.create(Kind.PORTAL,"hub","Eternia_World_Portal",start,builder);
        var active=registry.complete(portal.id(),portal.revision());
        assertThrows(IllegalArgumentException.class,()->registry.begin(active.id(),active.revision(),State.MOVING,new Pose(20,70,20,0),builder));
        assertEquals(active,new ManagedHubRegistry(directory).find(active.id()).orElseThrow());
        var json=new Gson();var snapshots=new SnapshotFiles(directory);
        var duplicate=snapshots.write("duplicate-identities.json",json.toJson(new Document(1,List.of(active,active))).getBytes(StandardCharsets.UTF_8));
        Files.writeString(directory.resolve("current.pointer"),json.toJson(duplicate));
        assertThrows(IOException.class,()->new ManagedHubRegistry(directory));
    }
}

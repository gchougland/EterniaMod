package com.hexvane.eterniamod.housing;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HousingInfrastructureTest {
    @TempDir Path temp;
    @Test void worldEconomyDesignationSurvivesEditsAndReload() throws Exception {
        var infrastructure = infrastructure();
        assertNull(infrastructure.world("housing").orElseThrow().economyAge());
        var world = new HousingInfrastructure.WorldPlan("adventure", List.of(), List.of(), null,
            false, null, "Wilds", null, null, "tenured");
        var edited = world.withDescription("Northern wilds").withAreas(world.areas()).withArrival(null);
        infrastructure.saveWorld(infrastructure.snapshot().revision(), "wilds", edited);
        infrastructure.load();
        assertEquals("tenured", infrastructure.world("wilds").orElseThrow().economyAge());
    }
    @Test void mountsWorkInEveryWorldThatIsSetUpButNotInDungeons() throws Exception {
        var infrastructure = infrastructure();
        for (String role : List.of("hub", "housing", "adventure")) {
            infrastructure.saveWorld(infrastructure.snapshot().revision(), "a_" + role,
                new HousingInfrastructure.WorldPlan(role, List.of(), List.of(), null));
            assertTrue(infrastructure.allowsMounts("a_" + role), role);
        }
        assertFalse(infrastructure.allowsMounts("instance-goblin-lair"));
    }
    @Test void editingHousingKeepsAdventureProtectionIndex() throws Exception {
        var infrastructure = infrastructure();
        var road = new PlotRect(12,14,2,3);
        var wilds = new HousingInfrastructure.WorldPlan("adventure",List.of(road,road),List.of(),null);
        infrastructure.saveWorld(infrastructure.snapshot().revision(),"wilds",wilds);
        var index = infrastructure.index("wilds");
        var housing = infrastructure.world("housing").orElseThrow();
        infrastructure.saveWorld(infrastructure.snapshot().revision(),"housing",housing.withDescription("Village"));
        assertSame(index,infrastructure.index("wilds"));
        assertTrue(infrastructure.protectedColumn("wilds",12,14));
        assertFalse(infrastructure.protectedColumn("wilds",11,14));
        assertThrows(IllegalArgumentException.class, () -> new HousingInfrastructure.WorldPlan("adventure",
            List.of(road,new PlotRect(30,30,1,1)),List.of(),null,false,wilds.areas()));
    }
    @Test void namedAreaEditsPersistAtomicallyAndStaleReviewsCannotOverwriteThem() throws Exception {
        var infrastructure=infrastructure();var before=infrastructure.snapshot();var plan=before.worlds().get("housing");
        var legacyNames=plan.areas().keySet();assertEquals(2,legacyNames.size());
        var areas=new java.util.TreeMap<>(plan.areas());areas.put("village-square",new HousingInfrastructure.Area(HousingInfrastructure.AreaKind.PORTAL,new PlotRect(40,40,10,10)));
        infrastructure.saveWorld(before.revision(),"housing",plan.withAreas(areas));
        assertEquals(before.revision()+1,infrastructure.snapshot().revision());
        assertThrows(IOException.class,()->infrastructure.saveWorld(before.revision(),"housing",plan));
        infrastructure.load();var saved=infrastructure.world("housing").orElseThrow();assertTrue(saved.areas().keySet().containsAll(legacyNames));
        assertEquals(new PlotRect(40,40,10,10),saved.areas().get("village-square").rect());
        assertTrue(infrastructure.publicPortalColumn("housing",45,45));
        try(var files=Files.list(temp)){assertEquals(0,files.filter(path->path.getFileName().toString().contains(".pending-")).count());}
    }
    @Test void externalFileChangesRequireReloadInsteadOfBeingOverwritten() throws Exception {
        var infrastructure=infrastructure();var before=infrastructure.snapshot();Path file=temp.resolve("infrastructure.json");
        Files.writeString(file,Files.readString(file)+"\n");
        assertThrows(IOException.class,()->infrastructure.saveWorld(before.revision(),"housing",before.worlds().get("housing")));
        assertEquals(before,infrastructure.snapshot());
        infrastructure.load();infrastructure.saveWorld(before.revision(),"housing",before.worlds().get("housing"));
    }
    @Test void malformedNamedAreaReloadRetainsLastWorkingRegistry() throws Exception {
        var infrastructure=infrastructure();var before=infrastructure.snapshot();
        Files.writeString(temp.resolve("infrastructure.json"),"""
            {"version":1,"worlds":{"default":{"role":"hub","roads":[],"portals":[],
              "areas":{"plaza":{"kind":"PORTAL","rect":{"x":1,"z":1,"width":2,"depth":2}}}}}}
            """);
        assertThrows(IOException.class,infrastructure::load);assertEquals(before,infrastructure.snapshot());
        assertThrows(IllegalArgumentException.class,()->HousingInfrastructure.requireAreaId("../world"));
    }
    @Test void aHubCanHostHousingWithoutLosingItsHubIdentityOrInfrastructure() throws Exception {
        Path file=temp.resolve("combined.json");
        Files.writeString(file,"""
            {"version":1,"worlds":{"default":{"role":"hub","housingEnabled":true,
              "roads":[{"x":0,"z":0,"width":4,"depth":100}],
              "portals":[{"x":4,"z":0,"width":4,"depth":4}],
              "arrival":{"x":5.5,"y":70,"z":1.5}}}}
            """);
        var infrastructure=new HousingInfrastructure(file,w->List.of());infrastructure.load();
        var plan=infrastructure.world("default").orElseThrow();
        assertEquals("hub",plan.role());
        assertTrue(infrastructure.isHousing("default"));
        assertEquals(new HousingInfrastructure.Point(5.5,70,1.5),plan.arrival());
        assertTrue(infrastructure.publicProtectedColumn("default",0,50));
        assertTrue(infrastructure.publicPortalColumn("default",5,1));
        var candidate=new HousingRules.Candidate(new PlotRect(7,8,24,24),HousingRules.Scope.PUBLIC,null,false,0);
        assertTrue(HousingRules.claim(candidate,List.of(),plan.roads(),plan.portals()).valid());
        assertTrue(plan.allowsPublicTravelFrom(new PlotRect(5,1,1,1)));
        assertFalse(plan.allowsPublicTravelFrom(new PlotRect(24,24,1,1)),"A distant house must not inherit the old whole-hub free teleport permission");
    }
    @Test void legacyWorldRolesKeepTheirBehaviorWhenTheOptionalHousingFlagIsMissing() throws Exception {
        Path file=temp.resolve("legacy.json");
        Files.writeString(file,"""
            {"version":1,"worlds":{
              "Hub":{"role":"hub","roads":[],"portals":[]},
              "Housing":{"role":"housing","roads":[],"portals":[]},
              "Wilds":{"role":"adventure","roads":[],"portals":[]}}}
            """);
        var infrastructure=new HousingInfrastructure(file,w->List.of());infrastructure.load();
        assertFalse(infrastructure.isHousing("Hub"));
        assertTrue(infrastructure.isHousing("Housing"));
        assertFalse(infrastructure.isHousing("Wilds"));
        assertTrue(infrastructure.isHubOrHousing("Hub"));
        assertTrue(infrastructure.isHubOrHousing("Housing"));
        assertFalse(infrastructure.isHubOrHousing("Wilds"));
        assertFalse(infrastructure.isHubOrHousing("Unregistered"));
        assertTrue(infrastructure.world("Hub").orElseThrow().allowsPublicTravelFrom(new PlotRect(1000,1000,1,1)));
        assertFalse(infrastructure.world("Housing").orElseThrow().allowsPublicTravelFrom(new PlotRect(1000,1000,1,1)));
        assertThrows(IllegalArgumentException.class,()->new HousingInfrastructure.WorldPlan("adventure",List.of(),List.of(),null,true));
    }
    @Test void worldDescriptionSurvivesReloadAndOtherSetupChanges() throws Exception {
        var infrastructure = infrastructure();
        var plan = infrastructure.world("housing").orElseThrow();
        assertEquals("", plan.description(), "Legacy files need no migration");
        var described = plan.withDescription("  Explore the hills.\nMeet the villagers.  ");
        assertEquals("Explore the hills. Meet the villagers.", described.description());
        described = described.withRole("hub", true).withArrival(new HousingInfrastructure.Point(5, 80, 5)).withAreas(described.areas());
        infrastructure.saveWorld(infrastructure.snapshot().revision(), "housing", described);
        infrastructure.load();
        var loaded = infrastructure.world("housing").orElseThrow();
        assertEquals("Explore the hills. Meet the villagers.", loaded.description());
        assertEquals(plan.areas(), loaded.areas());
        assertThrows(IllegalArgumentException.class, () -> loaded.withDescription("x".repeat(161)));
        assertThrows(IllegalArgumentException.class, () -> loaded.withDescription("bad\u0000text"));
        infrastructure.saveWorld(infrastructure.snapshot().revision(), "housing", loaded.withDescription("  "));
        infrastructure.load();
        assertEquals("", infrastructure.world("housing").orElseThrow().description());
    }
    private HousingInfrastructure infrastructure() throws IOException {
        Path file=temp.resolve("infrastructure.json");
        Files.writeString(file,"""
            {"version":1,"worlds":{"housing":{"role":"housing","roads":[{"x":0,"z":0,"width":2,"depth":1}],
            "portals":[{"x":4,"z":0,"width":1,"depth":1}],"arrival":{"x":4,"y":1,"z":0}}}}
            """);
        var result=new HousingInfrastructure(file,w->w.equals("housing")?List.of(new PlotRect(0,0,10,1),new PlotRect(20,0,5,1)):List.of());
        result.load();return result;
    }
    @Test void dynamicRoadsProtectColumnsAndStructureSetbacksWithoutCreatingPublicClaimAnchors() throws Exception {
        var infrastructure=infrastructure();
        assertTrue(infrastructure.protectedColumn("housing",8,0));
        assertTrue(infrastructure.intersectsProtected("housing",new PlotRect(22,-2,1,4)));
        assertFalse(infrastructure.protectedColumn("adventure",8,0));
        assertEquals(List.of(new PlotRect(0,0,2,1)),infrastructure.world("housing").orElseThrow().roads());
        assertEquals(3,infrastructure.structureRoads("housing").size());
        assertFalse(infrastructure.publicProtectedColumn("housing",8,0));
        assertTrue(infrastructure.publicPortalColumn("housing",4,0));
        var plot=new PlotRect(0,0,32,32);var house=new PlotRect(5,5,14,14);
        assertTrue(HousingRules.structure(plot,house,infrastructure.world("housing").orElseThrow().roads()).valid());
        assertEquals("roadSetback",HousingRules.structure(plot,house,infrastructure.structureRoads("housing")).code());
    }
    @Test void aRoadJournalCanEditOnlyItsExactDynamicColumnsAndCannotBypassPublicInfrastructure() throws Exception {
        var infrastructure=infrastructure();
        infrastructure.withGuildRoadWrite("housing",new PlotRect(0,0,10,1),()->{
            assertTrue(infrastructure.protectedColumn("housing",0,0));
            assertTrue(infrastructure.protectedColumn("housing",4,0));
            assertFalse(infrastructure.protectedColumn("housing",8,0));
            assertTrue(infrastructure.protectedColumn("housing",20,0));
            assertFalse(infrastructure.intersectsProtected("housing",new PlotRect(8,0,2,1)));
            assertTrue(infrastructure.intersectsProtected("housing",new PlotRect(8,0,13,1)));
            assertTrue(infrastructure.intersectsProtected("housing",new PlotRect(3,0,2,1)));
            assertEquals(3,infrastructure.structureRoads("housing").size());
            assertTrue(CompletableFuture.supplyAsync(()->infrastructure.protectedColumn("housing",8,0)).get());
            return null;
        });
        assertTrue(infrastructure.protectedColumn("housing",8,0));
        assertThrows(IllegalArgumentException.class,()->infrastructure.withGuildRoadWrite("housing",new PlotRect(0,0,2,2),()->null));
    }
    @Test void nestedRoadScopesAndExceptionalReturnsRestoreTheirPreviousProtection() throws Exception {
        var infrastructure=infrastructure();
        assertThrows(IOException.class,()->infrastructure.withGuildRoadWrite("housing",new PlotRect(8,0,1,1),()->{
            assertFalse(infrastructure.protectedColumn("housing",8,0));
            infrastructure.withGuildRoadWrite("housing",new PlotRect(20,0,1,1),()->{
                assertTrue(infrastructure.protectedColumn("housing",8,0));
                assertFalse(infrastructure.protectedColumn("housing",20,0));
                return null;
            });
            assertFalse(infrastructure.protectedColumn("housing",8,0));
            assertTrue(infrastructure.protectedColumn("housing",20,0));
            throw new IOException("Interrupted road mutation");
        }));
        assertTrue(infrastructure.protectedColumn("housing",8,0));
        assertTrue(infrastructure.protectedColumn("housing",20,0));
    }
    @Test void forgettingAWorldRemovesOnlyItsEntryAndSurvivesReload() throws Exception {
        var infrastructure = infrastructure();
        var lands = new HousingInfrastructure.WorldPlan("housing", List.of(new PlotRect(0,0,4,4)), List.of(), null, true);
        infrastructure.saveWorld(infrastructure.snapshot().revision(), "lands", lands);
        long revision = infrastructure.snapshot().revision();
        assertNotNull(infrastructure.index("lands"));
        assertThrows(IOException.class, () -> infrastructure.removeWorld(revision - 1, "lands"), "A stale review cannot remove a world");
        assertTrue(infrastructure.removeWorld(revision, "lands"));
        assertTrue(infrastructure.world("lands").isEmpty());
        assertNull(infrastructure.index("lands"));
        assertTrue(infrastructure.world("housing").isPresent());
        assertEquals(revision + 1, infrastructure.snapshot().revision());
        assertFalse(infrastructure.removeWorld(revision + 1, "lands"), "Nothing to remove is not an error");
        assertEquals(revision + 1, infrastructure.snapshot().revision());
        infrastructure.load();
        assertTrue(infrastructure.world("lands").isEmpty());
        assertTrue(infrastructure.world("housing").isPresent());
    }
}

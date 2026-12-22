package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.activities.ActivityXp.Creature;
import com.hexvane.eterniamod.domain.SeasonService.ActivityKind;
import com.hexvane.eterniamod.stats.BossCatalog;
import com.hexvane.eterniamod.stats.EliteCatalog;
import java.io.StringReader;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActivityXpTest {
    private final CreatureKinds kinds = CreatureKinds.load(getClass().getClassLoader());

    private static Long kill(String role, Creature creature, Map<String, Long> configured, String... coins) {
        return ActivityXp.of(ActivityKind.KILL, role, creature, configured, Set.of(coins));
    }

    @Test void aTargetListedOnlyForCoinsKeepsItsNormalXp() {
        assertEquals(100L, kill("Spider_Cave", Creature.HOSTILE, Map.of(), "Spider_Cave"));
        assertEquals(40L, ActivityXp.of(ActivityKind.MINE, "Ore_Iron_Stone", Creature.PEACEFUL, Map.of(), Set.of("Ore_Iron_Stone")));
        assertEquals(30L, ActivityXp.of(ActivityKind.HARVEST, "*Plant_Crop_Wheat_Block_State_Definitions_StageFinal", Creature.PEACEFUL, Map.of(),
            Set.of("*Plant_Crop_Wheat_Block_State_Definitions_StageFinal")));
    }
    @Test void aCoinTargetThatIsNoNormalActivityPaysCoinsOnly() {
        assertEquals(0L, kill("Cow", Creature.PEACEFUL, Map.of(), "Cow"));
        assertEquals(0L, ActivityXp.of(ActivityKind.MINE, "Rock_Stone", Creature.PEACEFUL, Map.of(), Set.of("Rock_Stone")));
        assertNull(kill("Cow", Creature.PEACEFUL, Map.of()));
        assertNull(ActivityXp.of(ActivityKind.MINE, "Rock_Stone", Creature.PEACEFUL, Map.of(), Set.of()));
    }
    @Test void configuredXpWinsIncludingZero() {
        assertEquals(0L, kill("Skeleton", Creature.HOSTILE, Map.of("Skeleton", 0L), "Skeleton"));
        assertEquals(250L, kill("Skeleton", Creature.HOSTILE, Map.of("Skeleton", 250L)));
        assertEquals(0L, ActivityXp.of(ActivityKind.MINE, "Ore_Iron_Stone", Creature.PEACEFUL, Map.of("Ore_Iron_Stone", 0L), Set.of("Ore_Iron_Stone")));
    }
    @Test void bossesAndElitesNeverPayKillXpAndPhasesNeverCount() {
        for (var kind : List.of(Creature.BOSS, Creature.ELITE)) {
            assertEquals(0L, kill("Goblin_Glutton", kind, Map.of("Goblin_Glutton", 500L), "Goblin_Glutton"));
            assertEquals(0L, kill("Goblin_Glutton", kind, Map.of()));
        }
        assertNull(kill("Goblin_Gobliterator_Phase1", Creature.PHASE, Map.of("Goblin_Gobliterator_Phase1", 5L), "Goblin_Gobliterator_Phase1"));
    }

    @Test void theListsDecideBeforeTheAttitude() {
        assertEquals(Creature.BOSS, kinds.of("Goblin_Gobliterator_Phase3", true, false, false));
        assertEquals(Creature.PHASE, kinds.of("Goblin_Gobliterator_Phase1", true, false, false));
        assertEquals(Creature.PHASE, kinds.of("Goblin_Gobliterator_Phase2_HM", true, false, false));
        assertEquals(Creature.ELITE, kinds.of("Skeleton_Elite_Phase_2", true, false, false));
        assertEquals(Creature.PHASE, kinds.of("Skeleton_Elite", true, false, false));
        assertEquals(Creature.ELITE, kinds.of("Scarak_Broodmother", false, true, false));
        assertEquals(Creature.BOSS, kinds.of("Dungeon_Scarak_Broodmother", false, true, false));
    }
    @Test void attitudeDecidesTheRestAndTheGroupsCorrectIt() {
        assertEquals(Creature.HOSTILE, kinds.of("Spider", true, false, false));
        assertEquals(Creature.PEACEFUL, kinds.of("Cow", false, false, true));
        assertEquals(Creature.PEACEFUL, kinds.of("Sparrow", true, false, true));
        assertEquals(Creature.HOSTILE, kinds.of("Scarak_Defender", false, true, false));
        assertEquals(Creature.HOSTILE, kinds.of("Goblin_Launcher", false, false, false));
        assertEquals(Creature.PEACEFUL, kinds.of("Kweebec_Sapling", false, false, false));
        assertEquals(0L, kill("Goblin_Spectator", kinds.of("Goblin_Spectator", true, false, true), Map.of()));
    }
    @Test void noRoleIsBothABossAndAnElite() {
        var bosses = BossCatalog.load(getClass().getClassLoader()); var elites = EliteCatalog.load(getClass().getClassLoader());
        assertFalse(elites.elites().isEmpty());
        for (var elite : elites.elites()) for (var role : elite.roles()) {
            assertTrue(bosses.match(role).isEmpty(), role); assertFalse(bosses.phase(role), role);
        }
        for (var boss : bosses.bosses()) for (var role : boss.phases()) assertTrue(elites.match(role).isEmpty(), role);
        assertThrows(IllegalArgumentException.class, () -> EliteCatalog.parse(new StringReader(
            "{\"Elites\":[{\"Id\":\"a\",\"Name\":\"A\",\"Roles\":[\"X\"],\"Phases\":[\"X\"]}]}")));
        assertThrows(IllegalArgumentException.class, () -> EliteCatalog.parse(new StringReader(
            "{\"Elites\":[{\"Id\":\"a\",\"Name\":\"A\",\"Roles\":[\"X\"]},{\"Id\":\"b\",\"Name\":\"B\",\"Roles\":[\"X\"]}]}")));
    }
    @Test void onlyTheFishTrapIsAFishTrap() {
        assertTrue(ActivityXp.isFishTrap("*Tool_Fishing_Trap_State_Definitions_StageFinal"));
        assertTrue(ActivityXp.isFishTrap("*Tool_Fishing_Trap_State_Definitions_Baited_StageFinal"));
        assertFalse(ActivityXp.isFishTrap("*Plant_Crop_Wheat_Block_State_Definitions_StageFinal"));
    }

    @Test void tamingIsCreditedOnceToTheLastPlayerWhoUsedTheAnimal() {
        long second = 1_000_000_000L; var uses = new AnimalCare.Uses();
        UUID cow = UUID.randomUUID(), first = UUID.randomUUID(), feeder = UUID.randomUUID();
        uses.used(cow, first, "Cow", 0); uses.used(cow, feeder, "Cow", second);
        assertEquals(Optional.empty(), uses.tamed(cow, "Cow", second));
        assertEquals(Optional.empty(), uses.tamed(UUID.randomUUID(), "Tamed_Cow", second));
        assertEquals(Optional.of(feeder), uses.tamed(cow, "Tamed_Cow", second));
        assertEquals(Optional.empty(), uses.tamed(cow, "Tamed_Cow", second));
        // A tame animal loading back in, a late change and a Creative player's use are nobody's taming.
        uses.used(cow, feeder, "Tamed_Cow", second); assertEquals(Optional.empty(), uses.tamed(cow, "Tamed_Cow", second));
        uses.used(cow, feeder, "Cow", second); assertEquals(Optional.empty(), uses.tamed(cow, "Tamed_Cow", 4 * second));
        uses.used(cow, first, "Cow", second); uses.used(cow, null, "Cow", second); assertEquals(Optional.empty(), uses.tamed(cow, "Tamed_Cow", second));
        for (int i = 0; i < 100; i++) uses.used(UUID.randomUUID(), feeder, "Cow", i * 3 * second);
        assertEquals(1, uses.size());
    }
}

package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.hexvane.eterniamod.goblins.GoblinProgress.*;
import static org.junit.jupiter.api.Assertions.*;

class GoblinProgressTest {
    private static final String ORBIS="world:Orbis",OTHER="world:Orbis Two";
    @Test void onlyTheVeryNextStepCounts() {
        assertTrue(nextStep(Map.of(),POWER,1),"the generator comes first");
        assertFalse(nextStep(Map.of(),RECIPE_A,1),"no recipes before the lab has power");
        assertTrue(nextStep(Map.of(POWER,1),RECIPE_A,1));
        assertFalse(nextStep(Map.of(POWER,1),BREACH_DURATION,2),"console levels go in order");
        assertFalse(nextStep(Map.of(POWER,1,BREACH_DURATION,2),BREACH_DURATION,2),"a step already made");
        assertTrue(nextStep(Map.of(),GENERATOR_FOUND,1));
        assertFalse(nextStep(Map.of(POWER,1),"some_other_flag",1),"only goblin steps");
    }
    @Test void theBenchStartsAtItsFirstTier() {
        assertFalse(nextStep(Map.of(POWER,1),BENCH,1),"the bench's first tier is already there");
        assertTrue(nextStep(Map.of(POWER,1),BENCH,2));
        assertTrue(nextStep(Map.of(POWER,1,BENCH,2),BENCH,3));
    }

    @Test void creditGoesToEachMemberForWhomItIsNext() {
        var services=new EterniaServices(new InMemoryStore());UUID host=UUID.randomUUID(),ahead=UUID.randomUUID(),behind=UUID.randomUUID();
        services.goblins().set(ahead,ORBIS,POWER,1);services.goblins().set(ahead,ORBIS,RECIPE_A,1);
        var after=services.goblins().credit(List.of(host,ahead,behind),ORBIS,POWER,1);
        assertEquals(1,after.get(host).get(POWER));assertEquals(1,after.get(behind).get(POWER));
        assertEquals(Map.of(POWER,1,RECIPE_A,1),after.get(ahead),"a member ahead keeps what they had");
        after=services.goblins().credit(List.of(host,behind),ORBIS,RECIPE_A,1);
        assertEquals(1,after.get(host).get(RECIPE_A));
        assertEquals(after,services.goblins().credit(List.of(host,behind),ORBIS,RECIPE_A,1),"repeating a credit changes nothing");
        var other=UUID.randomUUID();
        assertTrue(services.goblins().credit(List.of(other),ORBIS,RECIPE_A,1).get(other).isEmpty(),"a player with no power skips nothing");
    }
    @Test void staffCanSetAndClearSteps() {
        var services=new EterniaServices(new InMemoryStore());UUID p=UUID.randomUUID();
        services.goblins().set(p,ORBIS,BREACH_DURATION,3);services.goblins().set(p,ORBIS,POWER,1);
        assertEquals(Map.of(POWER,1,BREACH_DURATION,3),services.goblins().levels(p,ORBIS));
        services.goblins().set(p,ORBIS,BREACH_DURATION,0);assertEquals(Map.of(POWER,1),services.goblins().levels(p,ORBIS));
        services.goblins().reset(p,ORBIS);assertTrue(services.goblins().levels(p,ORBIS).isEmpty());
        assertThrows(RuntimeException.class,()->services.goblins().set(p,ORBIS,"housing_plot",1));
    }

    @Test void eachAdventureWorldKeepsItsOwnSteps() {
        var services=new EterniaServices(new InMemoryStore());UUID p=UUID.randomUUID();
        services.goblins().credit(List.of(p),ORBIS,POWER,1);
        assertEquals(Map.of(POWER,1),services.goblins().levels(p,ORBIS));
        assertTrue(services.goblins().levels(p,OTHER).isEmpty());
        assertTrue(services.goblins().credit(List.of(p),OTHER,RECIPE_A,1).get(p).isEmpty(),"power in one world does not count in another");
        services.goblins().credit(List.of(p),OTHER,POWER,1);services.goblins().reset(p,ORBIS);
        assertEquals(Map.of(POWER,1),services.goblins().levels(p,OTHER));
    }
    @Test void stepsFromBeforeWorldsWereSeparateGoToTheFirstAdventureWorldOnce() {
        var store=new InMemoryStore();var services=new EterniaServices(store);UUID p=UUID.randomUUID();
        store.transaction(tx->tx.save("goblin_ledger",p.toString(),0,Map.of(POWER,"1",RECIPE_A,"1")));
        assertTrue(services.goblins().levels(p,"shared").isEmpty(),"the Hub does not take them");
        assertEquals(Map.of(POWER,1,RECIPE_A,1),services.goblins().levels(p,ORBIS));
        assertTrue(services.goblins().levels(p,OTHER).isEmpty());
        assertEquals(Map.of(POWER,1,RECIPE_A,1),services.goblins().levels(p,ORBIS),"kept on the next read");
        services.goblins().reset(p,ORBIS);assertTrue(services.goblins().levels(p,ORBIS).isEmpty(),"a cleared record does not come back");
    }

    @Test void templeCopiesKnowTheirHost() {
        UUID host=UUID.randomUUID();
        for(String set:List.of(ORBIS,OTHER,"world:west-side@2")) {
            String name=TempleCopies.worldName(host,set);
            assertEquals(host,TempleCopies.host(name));assertEquals(set,TempleCopies.set(name));
        }
        String old="eternia-temple-"+host;
        assertEquals(host,TempleCopies.host(old),"a copy named before worlds were part of the name");assertNull(TempleCopies.set(old));
        assertEquals(old,TempleCopies.worldName(host,"shared"));
        assertNull(TempleCopies.host(old+"x"));
        assertNull(TempleCopies.host("instance-forgotten-temple-goblins"));
        assertNull(TempleCopies.host("eternia-temple-not-a-player"));
        assertNull(TempleCopies.host((String)null));
    }
    @Test void partiesShareTheLeadersTempleFirst() {
        UUID me=UUID.randomUUID(),leader=UUID.randomUUID(),friend=UUID.randomUUID();
        var party=new com.hexvane.eterniamod.domain.PartyService.Party(UUID.randomUUID(),leader,List.of(leader,me,friend));
        assertEquals(me,TempleCopies.chooseHost(me,null,h->true),"no party, own temple");
        assertEquals(me,TempleCopies.chooseHost(me,party,h->false),"nobody's open, open my own");
        assertEquals(friend,TempleCopies.chooseHost(me,party,friend::equals));
        assertEquals(leader,TempleCopies.chooseHost(me,party,h->true),"the leader's comes first");
    }
    @Test void theWholePartyIsCredited() {
        var services=new EterniaServices(new InMemoryStore());UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID(),stranger=UUID.randomUUID();
        for(UUID id:List.of(a,b,c,stranger))services.accounts().recordAuthenticatedLogin(id,id.toString());
        services.parties().create(a);services.parties().invite(a,b);services.parties().accept(b,a);services.parties().invite(a,c);services.parties().accept(c,a);
        GoblinCampaign.install(services,null);
        assertEquals(Set.of(a,b,c),GoblinCampaign.recipients(a,null),"members away from the temple too");
        assertEquals(Set.of(a,b,c,stranger),GoblinCampaign.recipients(a,stranger),"whoever made the step");
    }

    @Test void vanillaFlagReadersAreReplacedInTheOverrides() throws Exception {
        var root=Path.of("src/main/resources/Server");
        var files=List.of("Item/Items/Puzzles/Goblins/Lab/GoblinLab_Generator.json","Item/RootInteractions/Forgotten_Temple_Persistance_Resync.json",
            "NPC/Roles/Intelligent/Temple/Templates/Template_Goblin_Scientist.json","Item/Items/Portal/Forgotten_Temple/Forgotten_Temple_Portal_Enter.json");
        for(String file:files) {
            String text=Files.readString(root.resolve(file));
            for(String vanilla:List.of("\"GameFlagCondition\"","\"SetGameFlag\"","\"GameFlag\"","\"TeleportInstance\"","GlobalEventStartInteraction","\"Universe\""))
                assertFalse(text.contains(vanilla),file+" still uses "+vanilla);
        }
        assertTrue(Files.readString(root.resolve(files.get(3))).contains("\"EterniaTempleEntry\""));
    }

    @Test void onlyTheOwnersPartyFollowsThroughAPortal() {
        UUID owner=UUID.randomUUID(),friend=UUID.randomUUID(),stranger=UUID.randomUUID();
        var party=new com.hexvane.eterniamod.domain.PartyService.Party(UUID.randomUUID(),owner,List.of(owner,friend));
        assertTrue(TempleCopies.mayFollow(owner,owner,null));
        assertTrue(TempleCopies.mayFollow(owner,friend,party));
        assertFalse(TempleCopies.mayFollow(owner,stranger,party));
        assertFalse(TempleCopies.mayFollow(owner,friend,null),"no party, only the owner");
    }
}

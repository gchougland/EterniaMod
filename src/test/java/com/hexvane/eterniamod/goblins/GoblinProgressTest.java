package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.persistence.InMemoryStore;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.hexvane.eterniamod.goblins.GoblinProgress.*;
import static org.junit.jupiter.api.Assertions.*;

class GoblinProgressTest {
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
        services.goblins().set(ahead,POWER,1);services.goblins().set(ahead,RECIPE_A,1);
        var after=services.goblins().credit(List.of(host,ahead,behind),POWER,1);
        assertEquals(1,after.get(host).get(POWER));assertEquals(1,after.get(behind).get(POWER));
        assertEquals(Map.of(POWER,1,RECIPE_A,1),after.get(ahead),"a member ahead keeps what they had");
        after=services.goblins().credit(List.of(host,behind),RECIPE_A,1);
        assertEquals(1,after.get(host).get(RECIPE_A));
        assertEquals(after,services.goblins().credit(List.of(host,behind),RECIPE_A,1),"repeating a credit changes nothing");
        var other=UUID.randomUUID();
        assertTrue(services.goblins().credit(List.of(other),RECIPE_A,1).get(other).isEmpty(),"a player with no power skips nothing");
    }
    @Test void staffCanSetAndClearSteps() {
        var services=new EterniaServices(new InMemoryStore());UUID p=UUID.randomUUID();
        services.goblins().set(p,BREACH_DURATION,3);services.goblins().set(p,POWER,1);
        assertEquals(Map.of(POWER,1,BREACH_DURATION,3),services.goblins().levels(p));
        services.goblins().set(p,BREACH_DURATION,0);assertEquals(Map.of(POWER,1),services.goblins().levels(p));
        services.goblins().reset(p);assertTrue(services.goblins().levels(p).isEmpty());
        assertThrows(RuntimeException.class,()->services.goblins().set(p,"housing_plot",1));
        var both=services.goblins().levels(List.of(p,UUID.randomUUID()));assertEquals(2,both.size());
    }

    @Test void templeCopiesKnowTheirHost() {
        UUID host=UUID.randomUUID();
        assertEquals(host,TempleCopies.host(TempleCopies.worldName(host)));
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

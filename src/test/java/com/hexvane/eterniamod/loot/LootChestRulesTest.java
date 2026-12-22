package com.hexvane.eterniamod.loot;

import org.junit.jupiter.api.Test;
import static com.hexvane.eterniamod.loot.LootChestRules.*;
import static org.junit.jupiter.api.Assertions.*;

class LootChestRulesTest {
    @Test void onlyOneOfFourRollsAddsGoldAndOnlyIfThereIsRoom(){
        for(int i=0;i<4;i++){
            final int outcome=i;
            var random=new java.util.Random(){@Override public int nextInt(int bound){assertEquals(4,bound);return outcome;}};
            assertEquals(i==0,rollGold(3,4,random));
            assertFalse(rollGold(4,4,random));
            assertFalse(rollGold(6,4,random));
        }
    }
    @Test void anUnrolledLootChestBecomesPersonal(){
        assertTrue(becomesPersonal("Drop",true,false,true,true));
    }
    @Test void everythingElseStaysShared(){
        assertFalse(becomesPersonal(null,true,false,true,true),"placed chests and chests rolled before this change have no droplist");
        assertFalse(becomesPersonal("Drop",false,false,true,true),"prefab editing worlds keep their droplists");
        assertFalse(becomesPersonal("Drop",true,true,true,true),"housing and guild worlds are untouched");
        assertFalse(becomesPersonal("Drop",true,false,false,true),"items already inside are not lost");
        assertFalse(becomesPersonal("Drop",true,false,true,false),"pots and other blocks that do not open keep the engine's loot");
    }
    @Test void markedChestsOpenPersonallyOutsideHousingOnly(){
        assertTrue(opensPersonally(true,false));
        assertFalse(opensPersonally(true,true));
        assertFalse(opensPersonally(false,false));
    }
    @Test void aLootChestOnOpenLandOnlyBreaksInCreative(){
        assertTrue(breakDenied(true,false,false,()->false));
        assertFalse(breakDenied(true,false,true,()->false));
        assertFalse(breakDenied(true,true,false,()->false),"housing rules decide there");
    }
    @Test void aLootChestOnYourOwnClaimBreaks(){
        assertFalse(breakDenied(true,false,false,()->true));
    }
    @Test void ordinaryChestsBreakWithoutAskingWhoseLandItIs(){
        assertFalse(breakDenied(false,false,false,()->{throw new AssertionError("The claim map was read for an ordinary block");}));
    }
}

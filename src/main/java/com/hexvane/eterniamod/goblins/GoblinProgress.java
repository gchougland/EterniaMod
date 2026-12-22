package com.hexvane.eterniamod.goblins;

import java.util.List;
import java.util.Map;

/**
 * The goblin campaign's steps as each player records them. They are vanilla's own game flag names, kept per player
 * instead of once for the whole server, so a player who arrives later still repairs the lab themself.
 */
public final class GoblinProgress {
    public static final String GENERATOR_FOUND="goblin_lab_generator_found";
    public static final String POWER="goblin_lab_power";
    public static final String BENCH="goblin_lab_bench";
    public static final String RECIPE_A="goblin_lab_recipe_a",RECIPE_B="goblin_lab_recipe_b",RECIPE_C="goblin_lab_recipe_c";
    public static final String GATE="goblin_lab_gate";
    public static final String TELEPORTER="goblin_lab_teleporter";
    public static final String BREACH_DURATION="goblin_breach_duration";
    /** Every step in campaign order, for display. */
    public static final List<String> KEYS=List.of(GENERATOR_FOUND,POWER,BENCH,RECIPE_A,RECIPE_B,RECIPE_C,GATE,TELEPORTER,BREACH_DURATION);
    private GoblinProgress(){}

    /** Flags this ledger owns. Anything else stays with the server's own flags. */
    public static boolean campaignKey(String key){return key!=null&&key.startsWith("goblin_");}

    /** The bench's record starts at its first tier, level 1, as vanilla's ProgressionLevelOffset says. */
    static int floor(String key){return BENCH.equals(key)?1:0;}

    /**
     * Whether reaching {@code level} on {@code key} is this player's very next step: one above what they have, and,
     * past the generator, with their own lab powered. A party member who is behind never skips ahead.
     */
    public static boolean nextStep(Map<String,Integer> levels,String key,int level) {
        if(!campaignKey(key))return false;
        int have=Math.max(levels.getOrDefault(key,0),floor(key));
        if(level!=have+1)return false;
        return key.equals(POWER)||key.equals(GENERATOR_FOUND)||levels.getOrDefault(POWER,0)>=1;
    }
}

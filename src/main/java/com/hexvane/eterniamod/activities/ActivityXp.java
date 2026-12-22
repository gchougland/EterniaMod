package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.QuestTargets;
import com.hexvane.eterniamod.domain.SeasonService.ActivityKind;
import java.util.Map;
import java.util.Set;

/** What one kill, ore or crop is worth. Null means it is not an activity at all; 0 means it counts for quests and coins only. */
final class ActivityXp {
    static final long HOSTILE_KILL = 100;
    /** What a creature's death stands for. */
    enum Creature {
        /** Ends a boss fight: its own BOSS event pays. */ BOSS,
        /** A listed elite: its own ELITE event pays. */ ELITE,
        /** An earlier stage or a prop of a boss or elite fight: never counts. */ PHASE,
        HOSTILE, PEACEFUL
    }
    private ActivityXp() {}

    /** Either full trap: "*Tool_Fishing_Trap_State_Definitions_StageFinal" and its baited twin. */
    static boolean isFishTrap(String blockId) { return blockId.startsWith(FISH_TRAP) || blockId.startsWith("*" + FISH_TRAP); }
    static final String FISH_TRAP="Tool_Fishing_Trap";

    static Long of(ActivityKind kind, String target, Creature creature, Map<String, Long> configured, Set<String> coinOnly) {
        if (kind == ActivityKind.KILL) {
            if (creature == Creature.PHASE) return null;
            if (creature == Creature.BOSS || creature == Creature.ELITE) return 0L;
        }
        Long set = configured.get(target);
        if (set != null) return set;
        Long normal = QuestTargets.defaultXp(kind, target);
        // A spectator or prop named like an enemy still counts for quests that name it.
        if (kind == ActivityKind.KILL) normal = creature == Creature.HOSTILE ? Long.valueOf(HOSTILE_KILL) : normal == null ? null : Long.valueOf(0);
        return normal != null ? normal : coinOnly.contains(target) ? 0L : null;
    }
}

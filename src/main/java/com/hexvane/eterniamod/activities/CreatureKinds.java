package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.activities.ActivityXp.Creature;
import com.hexvane.eterniamod.domain.QuestTargets;
import com.hexvane.eterniamod.stats.BossCatalog;
import com.hexvane.eterniamod.stats.EliteCatalog;
import com.hypixel.hytale.builtin.tagset.TagSetPlugin;
import com.hypixel.hytale.builtin.tagset.config.NPCGroup;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.asset.type.attitude.Attitude;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.components.NPCComponent;
import com.hypixel.hytale.server.npc.role.support.WorldSupport;

/**
 * Tells enemies from peaceful creatures. The role's own attitude toward players decides, corrected by two creature
 * groups: a role that sets no attitude is hostile to the engine, birds and fish included, and a few that fight say neutral.
 */
final class CreatureKinds {
    static final String HOSTILE = "Eternia_Hostile", NOT_HOSTILE = "Eternia_Not_Hostile";
    private final BossCatalog bosses;
    private final EliteCatalog elites;
    CreatureKinds(BossCatalog bosses, EliteCatalog elites) { this.bosses = bosses; this.elites = elites; }

    static CreatureKinds load(ClassLoader loader) { return new CreatureKinds(BossCatalog.load(loader), EliteCatalog.load(loader)); }

    Creature of(Store<EntityStore> store, Ref<EntityStore> ref, NPCComponent npc) {
        var world = store.getComponent(ref, WorldSupport.getComponentType());
        return of(npc.getRoleName(), world != null && world.getDefaultPlayerAttitude() == Attitude.HOSTILE,
            inGroup(HOSTILE, npc.getRoleIndex()), inGroup(NOT_HOSTILE, npc.getRoleIndex()));
    }

    Creature of(String role, boolean attacksPlayers, boolean listedHostile, boolean listedPeaceful) {
        if (bosses.match(role).isPresent()) return Creature.BOSS;
        if (elites.match(role).isPresent()) return Creature.ELITE;
        if (bosses.phase(role) || elites.phase(role)) return Creature.PHASE;
        if (listedPeaceful) return Creature.PEACEFUL;
        return attacksPlayers || listedHostile || QuestTargets.matches("group:enemies", role) ? Creature.HOSTILE : Creature.PEACEFUL;
    }

    static boolean inGroup(String group, int role) {
        int index = NPCGroup.getAssetMap().getIndexOrDefault(group, -1);
        if (index < 0) return false;
        var members = TagSetPlugin.get(NPCGroup.class).getSet(index);
        return members != null && members.contains(role);
    }
}

package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hexvane.eterniamod.domain.PartyService;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * Forgotten Temple copies, one per party. A copy's world is named after its host, the player whose progress its lab
 * shows, so a copy the game spawns again on a return still knows its host.
 */
public final class TempleCopies {
    public static final String INSTANCE="Forgotten_Temple_Goblins";
    public static final String PREFIX="eternia-temple-";
    /** Temple copies open at once. Past this the portal asks players to try again shortly. */
    public static final int CAP=8;
    private TempleCopies(){}

    public static String worldName(UUID host){return PREFIX+host;}
    @Nullable public static UUID host(@Nullable String worldName) {
        if(worldName==null||!worldName.startsWith(PREFIX))return null;
        try{return UUID.fromString(worldName.substring(PREFIX.length()));}catch(IllegalArgumentException notOurs){return null;}
    }
    @Nullable public static UUID host(@Nullable World world){return world==null?null:host(world.getName());}
    public static List<World> open(){return Universe.get().getWorlds().values().stream().filter(w->host(w)!=null).toList();}
    @Nullable public static World of(UUID host){return Universe.get().getWorld(worldName(host));}
    /** The leader's open temple, else any member's, else the player's own. */
    static UUID chooseHost(UUID me,@Nullable PartyService.Party party,Predicate<UUID> open) {
        if(party!=null) {
            if(open.test(party.leader()))return party.leader();
            for(UUID member:party.members())if(open.test(member))return member;
        }
        return me;
    }

}

package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hexvane.eterniamod.domain.PartyService;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * Forgotten Temple copies, one per party and adventure world. A copy's world is named after its host, the player
 * whose progress its lab shows, and the adventure world it was entered from, so a copy the game spawns again on a return
 * still knows both.
 */
public final class TempleCopies {
    public static final String INSTANCE="Forgotten_Temple_Goblins";
    public static final String PREFIX="eternia-temple-";
    /** Temple copies open at once. Past this the portal asks players to try again shortly. */
    public static final int CAP=8;
    private TempleCopies(){}

    /** Whose lab a copy shows, in which adventure world's set. */
    public record Copy(UUID host,String set) {}
    private static final String ADVENTURE="world:";
    private static final int ID_LENGTH=36;

    public static String worldName(UUID host,String set){return PREFIX+host+(set.startsWith(ADVENTURE)?"-"+set.substring(ADVENTURE.length()):"");}
    @Nullable public static UUID host(@Nullable String worldName) {
        if(worldName==null||!worldName.startsWith(PREFIX))return null;
        String rest=worldName.substring(PREFIX.length());
        if(rest.length()<ID_LENGTH||rest.length()>ID_LENGTH&&rest.charAt(ID_LENGTH)!='-')return null;
        try{return UUID.fromString(rest.substring(0,ID_LENGTH));}catch(IllegalArgumentException notOurs){return null;}
    }
    /** The set named by a copy, or null for a copy with no adventure world in its name. */
    @Nullable static String set(String worldName) {
        int from=PREFIX.length()+ID_LENGTH+1;
        return host(worldName)==null||worldName.length()<=from?null:ADVENTURE+worldName.substring(from);
    }
    /** A copy from before names held the world follows the world its host's own things are in. */
    @Nullable public static Copy copy(@Nullable World world) {
        UUID host=host(world);if(host==null)return null;
        String set=set(world.getName());
        return new Copy(host,set==null?com.hexvane.eterniamod.inventory.WorldInventories.currentGroup(host):set);
    }
    @Nullable public static UUID host(@Nullable World world){return world==null?null:host(world.getName());}
    /** Copies asked for but not open yet. A party member stepping in meanwhile joins the same one. */
    private static final Map<String,CompletableFuture<World>> OPENING=new ConcurrentHashMap<>();

    @Nullable static CompletableFuture<World> opening(String name){var f=OPENING.get(name);return f==null||f.isDone()?null:f;}
    static void opening(String name,CompletableFuture<World> spawning){OPENING.put(name,spawning);spawning.whenComplete((w,e)->OPENING.remove(name,spawning));}
    static boolean busy(UUID host,String set){return of(host,set)!=null||opening(worldName(host,set))!=null;}
    /** Copies open or opening, for the cap. */
    static int count(){var names=new HashSet<String>();open().forEach(w->names.add(w.getName()));OPENING.forEach((n,f)->{if(!f.isDone())names.add(n);});return names.size();}

    public static List<World> open(){return Universe.get().getWorlds().values().stream().filter(w->host(w)!=null).toList();}
    @Nullable public static World of(UUID host,String set){return Universe.get().getWorld(worldName(host,set));}
    /** The leader's open temple, else any member's, else the player's own. */
    static UUID chooseHost(UUID me,@Nullable PartyService.Party party,Predicate<UUID> open) {
        if(party!=null) {
            if(open.test(party.leader()))return party.leader();
            for(UUID member:party.members())if(open.test(member))return member;
        }
        return me;
    }

    /** Who may follow a portal's owner through it: the owner and their party. */
    static boolean mayFollow(UUID owner,UUID me,@Nullable PartyService.Party ownersParty) {
        return owner.equals(me)||ownersParty!=null&&ownersParty.members().contains(me);
    }
}

package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.domain.EterniaServices;
import com.hypixel.hytale.builtin.gameflags.GameFlagsResource;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import javax.annotation.Nullable;

/**
 * Where goblin progress is read and written. Inside a temple copy it is the host's own ledger; a step made there goes
 * to every member of the party for whom it is the next step. Everywhere else the server's own flags still answer,
 * and nothing in the campaign writes them any more.
 */
public final class GoblinCampaign {
    private static volatile GoblinLedgers ledgers;
    private static volatile EterniaServices services;
    private GoblinCampaign(){}

    static void install(EterniaServices owner,GoblinLedgers active){services=owner;ledgers=active;}
    @Nullable public static GoblinLedgers ledgers(){return ledgers;}

    /** The level a lab, gate or condition in this world should see. Any thread, no storage. */
    public static int level(World world,String key) {
        var copy=TempleCopies.copy(world);
        if(copy==null||!GoblinProgress.campaignKey(key))return GameFlagsResource.get().getLevel(key);
        var active=ledgers;var levels=active==null?null:active.now(copy.host(),copy.set());
        return levels==null?0:levels.getOrDefault(key,0);
    }

    /** Whether this world's host's steps are in memory, so a restore or a condition can be trusted. */
    public static boolean ready(World world){var copy=TempleCopies.copy(world);var active=ledgers;return copy==null||active!=null&&active.known(copy.host(),copy.set());}
    // known() also starts loading a host that is not in memory, so a reader that has to wait asks again shortly.

    /**
     * A step was made in a temple copy. The host, the player who made it and every member of their parties get it if
     * it is their next step in the adventure world the temple was entered from. Party membership is read from memory here and the step itself is decided on the worker
     * against each player's current record. Outside a temple copy nothing is recorded.
     */
    public static void credit(World world,@Nullable UUID actor,String key,int level) {
        var copy=TempleCopies.copy(world);var active=ledgers;
        if(copy==null||active==null||!GoblinProgress.campaignKey(key))return;
        active.credit(recipients(copy.host(),actor),copy.set(),key,level);
    }

    /** The player's party, read from memory. */
    @Nullable public static com.hexvane.eterniamod.domain.PartyService.Party partyNow(UUID player) {
        var owner=services;return owner==null?null:owner.parties().findAllNow(List.of(player)).get(player);
    }

    static Set<UUID> recipients(UUID host,@Nullable UUID actor) {
        var players=new LinkedHashSet<UUID>();players.add(host);if(actor!=null)players.add(actor);
        var owner=services;
        if(owner!=null)for(var party:owner.parties().findAllNow(List.copyOf(players)).values())players.addAll(party.members());
        return players;
    }
}

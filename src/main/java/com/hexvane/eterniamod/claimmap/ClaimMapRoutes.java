package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.UUID;

/**
 * Every way into claiming land: the deed, Bramble's "Claim a plot", the Architect's Ledger, the Journal and My Plots.
 * Housing claims always use the hex map. Adventure land has its own map. World thread.
 */
public final class ClaimMapRoutes {
    private ClaimMapRoutes() {}

    /** True when the player stands in a world whose plots are hexagons. */
    public static boolean inHexWorld(Store<EntityStore> store) {
        return HexLand.isHexWorld(store.getExternalData().getWorld().getName());
    }

    /** Open the appropriate land map for the current world. */
    public static void claim(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        // Adventure worlds have plain land claims instead of housing plots.
        if (com.hexvane.eterniamod.wildland.WildMapPage.open(plugin, ref, store, player, false)) return;
        claimNew(plugin, ref, store, player, false);
    }

    /** Start a fresh claim: personal, or the guild estate when {@code guild}. */
    public static void claimNew(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, boolean guild) {
        HousingRules.Scope scope = guild ? HousingRules.Scope.GUILD_ROOT : HousingRules.Scope.PUBLIC;
        if (!inHexWorld(store)) {
            player.sendMessage(Message.raw("Visit a housing world, then open Home and choose a plot on the hexagon map."));
            return;
        }
        if (!ClaimMapPage.open(plugin,ref,store,player,ClaimMapLogic.Mode.CLAIM,scope,null))
            player.sendMessage(com.hypixel.hytale.server.core.Message.raw("The Claim Map is unavailable. Press O, open Home, then My plots to try again."));
    }

    /** Restore the selected packing operation, including when the owner has several packed plots. */
    public static void restore(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, boolean guild, UUID operation) {
        HousingRules.Scope scope = guild ? HousingRules.Scope.GUILD_ROOT : HousingRules.Scope.PUBLIC;
        if (inHexWorld(store) && ClaimMapPage.open(plugin, ref, store, player, ClaimMapLogic.Mode.PACKED, scope, operation)) return;
        player.sendMessage(com.hypixel.hytale.server.core.Message.raw("Go to a housing world and open My Plots to place this hexagon plot."));
    }

    /** "Sell a hexagon" of a plot in the player's current world. Returns false when that is not possible here. */
    public static boolean sell(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, UUID plotId) {
        return inHexWorld(store) && ClaimMapPage.open(plugin, ref, store, player, ClaimMapLogic.Mode.SELL, HousingRules.Scope.PUBLIC, plotId);
    }

    /** "Add a hexagon" to a plot in the player's current world. Returns false when that is not possible here. */
    public static boolean expand(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, UUID plotId) {
        return inHexWorld(store) && ClaimMapPage.open(plugin, ref, store, player, ClaimMapLogic.Mode.EXPAND, HousingRules.Scope.PUBLIC, plotId);
    }
}

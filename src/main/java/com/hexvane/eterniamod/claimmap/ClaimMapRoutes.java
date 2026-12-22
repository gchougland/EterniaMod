package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexLand;
import com.hexvane.eterniamod.housing.HousingRules;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hexvane.eterniamod.hexplots.HexLandView;
import com.hexvane.eterniamod.ui.ChoicePage;
import java.util.ArrayList;
import java.util.Comparator;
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

    /** A deed can start another plot or expand any personal plot in this housing world. */
    public static void deed(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player) {
        var view = HexLand.view(plugin, store.getExternalData().getWorld());
        if (view.isEmpty()) {
            claim(plugin, ref, store, player);
            return;
        }
        var choices = new ArrayList<ChoicePage.Choice>();
        var plots = view.get().plots().values().stream()
            .filter(plot -> plot.ownerKind() == HexLandView.OwnerKind.PLAYER && player.getUuid().equals(plot.ownerId()))
            .sorted(Comparator.comparing(HexLandView.PlotInfo::plotId)).toList();
        for (var plot : plots) {
            var bounds = plot.cells().bounds();
            String label = "Add a house or production hexagon to your plot at X " + bounds.x() + ", Z " + bounds.z();
            choices.add(new ChoicePage.Choice(label, "Add a hexagon", (r,s) -> {
                if (!expand(plugin,r,s,player,plot.plotId())) player.sendMessage(Message.raw("Reopen your deed to choose a plot."));
            }));
        }
        if (choices.isEmpty()) {
            claimNew(plugin, ref, store, player, false);
            return;
        }
        choices.add(new ChoicePage.Choice("Choose land for a new personal plot", "New plot", (r,s) -> claimNew(plugin,r,s,player,false)));
        ChoicePage.open(ref,store,player,"Housing deed","To expand a plot, choose Add a hexagon and pick a neighboring hexagon on the map.",choices);
    }

    /** Start a fresh claim: personal, or the guild estate when {@code guild}. */
    public static void claimNew(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, boolean guild) {
        HousingRules.Scope scope = guild ? HousingRules.Scope.GUILD_ROOT : HousingRules.Scope.PUBLIC;
        if (!inHexWorld(store)) {
            player.sendMessage(Message.raw("Visit a housing world, then open Home and choose a plot on the hexagon map."));
            return;
        }
        if (closed(plugin, store, player)) return;
        if (!ClaimMapPage.open(plugin,ref,store,player,ClaimMapLogic.Mode.CLAIM,scope,null))
            player.sendMessage(com.hypixel.hytale.server.core.Message.raw("The Claim Map is unavailable. Press J, open Home, then My plots to try again."));
    }

    /** Restore the selected packing operation, including when the owner has several packed plots. */
    public static void restore(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, boolean guild, UUID operation) {
        HousingRules.Scope scope = guild ? HousingRules.Scope.GUILD_ROOT : HousingRules.Scope.PUBLIC;
        if (closed(plugin, store, player)) return;
        if (inHexWorld(store) && ClaimMapPage.open(plugin, ref, store, player, ClaimMapLogic.Mode.PACKED, scope, operation)) return;
        player.sendMessage(com.hypixel.hytale.server.core.Message.raw("Go to a housing world and open My Plots to place this hexagon plot."));
    }

    /** "Add a hexagon" to a plot in the player's current world. Returns false when that is not possible here. */
    public static boolean expand(EterniaModPlugin plugin, Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef player, UUID plotId) {
        if (closed(plugin, store, player)) return true; // answered: the player was told why
        return inHexWorld(store) && ClaimMapPage.open(plugin, ref, store, player, ClaimMapLogic.Mode.EXPAND, HousingRules.Scope.PUBLIC, plotId);
    }

    /** Tells the player when staff closed claiming in this world. The commit checks the same thing again. */
    private static boolean closed(EterniaModPlugin plugin, Store<EntityStore> store, PlayerRef player) {
        if (!plugin.getClaimClosures().isClosed(store.getExternalData().getWorld().getName())) return false;
        player.sendMessage(com.hexvane.eterniamod.hexplots.HexLand.message(com.hexvane.eterniamod.hexplots.HexClaimRules.Result.of(
            com.hexvane.eterniamod.hexplots.HexClaimRules.Reason.CLAIMS_CLOSED)));
        return true;
    }
}

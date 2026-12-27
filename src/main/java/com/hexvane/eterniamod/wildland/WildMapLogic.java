package com.hexvane.eterniamod.wildland;

import com.hexvane.eterniamod.claimmap.ClaimMapGeometry;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandView.CellState;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The rules behind the land map in an adventure world, free of the world and the page: the colour of every hexagon and
 * what may be done with the one picked. One map serves your own land and, on the guild tab, your guild's.
 */
public final class WildMapLogic {
    private WildMapLogic() {}

    /** What may be done with the picked hexagon. */
    public enum Action { NONE, ADD, RELEASE }

    /**
     * Everything the map needs. {@code land} is every claimed hexagon here; {@code balance} the Coins of whoever pays
     * (you, or your guild); {@code blocked} land kept free for everyone.
     */
    public record View(UUID me, UUID guild, boolean guildTab, boolean mayManageGuild, Set<String> memberOwners,
                       Map<HexCoord, WildLandIndex.Land> land, WildLandSettings settings, long balance,
                       Predicate<HexCoord> blocked, HexCoord selected) {
        /** Whose land the page is about. */
        public Owner owner() { return guildTab && guild != null ? Owner.guild(guild) : Owner.player(me); }

        public WildLandIndex.Land mine() {
            Owner owner = owner();
            for (var l : land.values()) if (l.owner().equals(owner)) return l;
            return null;
        }

        Map<HexCoord, String> owners() {
            Map<HexCoord, String> out = new HashMap<>();
            land.forEach((cell, l) -> out.put(cell, l.owner().key()));
            return out;
        }

        /** Personal claims may border their guild. Guild claims may border any current member. */
        Predicate<String> friendly() {
            String meKey = Owner.player(me).key(), guildKey = guild == null ? null : Owner.guild(guild).key();
            Set<String> neighbors = new java.util.HashSet<>();
            if (!guildTab) for (var claim : new java.util.HashSet<>(land.values())) {
                var trust = claim.trust();
                if (trust.getOrDefault(me.toString(), Set.of()).contains(WildPerm.NEIGHBOR)
                    || trust.getOrDefault(com.hexvane.eterniamod.domain.WildLandService.EVERYONE, Set.of()).contains(WildPerm.NEIGHBOR))
                    neighbors.add(claim.owner().key());
            }
            return o -> o.equals(guildKey) || (guildTab ? memberOwners.contains(o) : o.equals(meKey) || neighbors.contains(o));
        }
    }

    /** Colour of every visible hexagon. */
    public static Map<HexCoord, CellState> states(View v, ClaimMapGeometry g) {
        Map<HexCoord, CellState> out = new HashMap<>();
        var owners = v.owners();
        var friendly = v.friendly();
        for (HexCoord cell : g.visibleCells()) {
            WildLandIndex.Land l = v.land().get(cell);
            if (l != null) out.put(cell, state(v, l));
            else if (v.blocked().test(cell) || WildRules.blockedBy(owners, cell, v.settings().bufferRings(), friendly) != null) out.put(cell, CellState.RESERVED);
            else out.put(cell, CellState.FREE);
        }
        return out;
    }

    /** The claim id of every visible claimed hexagon, so borders are drawn around each patch. */
    public static Map<HexCoord, UUID> plots(View v, ClaimMapGeometry g) {
        Map<HexCoord, UUID> out = new HashMap<>();
        for (HexCoord cell : g.visibleCells()) { var l = v.land().get(cell); if (l != null) out.put(cell, l.id()); }
        return out;
    }

    private static CellState state(View v, WildLandIndex.Land l) {
        if (l.owner().kind() == Owner.Kind.PLAYER) return l.owner().id().equals(v.me()) ? CellState.MINE : CellState.OTHER_PLAYER;
        return l.owner().id().equals(v.guild()) ? CellState.MY_GUILD : CellState.OTHER_GUILD;
    }

    /** What pressing the main button would do now. */
    public static Action action(View v) {
        if (v.selected() == null) return Action.NONE;
        WildLandIndex.Land l = v.land().get(v.selected());
        WildLandIndex.Land mine = v.mine();
        if (l != null) return mine != null && l.id().equals(mine.id()) ? Action.RELEASE : Action.NONE;
        return Action.ADD;
    }

    /** Why adding the picked hexagon would be refused, or null. */
    public static WildRules.Reason addReason(View v) {
        if (v.guildTab() && v.guild() == null) return WildRules.Reason.NO_GUILD;
        if (v.guildTab() && !v.mayManageGuild()) return WildRules.Reason.FORBIDDEN;
        WildLandIndex.Land mine = v.mine();
        Set<HexCoord> cells = mine == null ? Set.of() : mine.cells();
        var tier = v.settings().tier(v.guildTab());
        WildRules.Reason r = WildRules.add(v.owners(), cells, v.selected(), v.owner().key(), v.settings().bufferRings(), v.friendly(), tier.maxCells(), v.blocked());
        if (r != null) return r;
        if (price(v) > v.balance()) return v.guildTab() ? WildRules.Reason.GUILD_COINS : WildRules.Reason.COINS;
        return null;
    }

    /** What the picked hexagon costs to add (or, giving it up, gives back). */
    public static long price(View v) {
        WildLandIndex.Land mine = v.mine();
        return v.settings().tier(v.guildTab()).price(mine == null ? 0 : mine.cells().size());
    }

    public static String nearName(View v, HexCoord cell) {
        String key = WildRules.blockedBy(v.owners(), cell, v.settings().bufferRings(), v.friendly());
        if (key == null) return null;
        for (var l : v.land().values()) if (l.owner().key().equals(key)) return l.ownerName();
        return null;
    }

    public static String coins(long amount) { return String.format(Locale.ROOT, "%,d", amount) + (amount == 1 ? " Coin" : " Coins"); }

}

package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.claimmap.HomeLogic.Side;
import com.hexvane.eterniamod.claimmap.HomeLogic.State;
import com.hexvane.eterniamod.claimmap.HomeLogic.Step;
import com.hexvane.eterniamod.claimmap.HomeView.*;
import com.hexvane.eterniamod.domain.WildLandService;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.wildland.WildLandIndex;
import com.hexvane.eterniamod.wildland.WildLandSettings;
import com.hexvane.eterniamod.wildland.WildMapLogic;
import com.hexvane.eterniamod.wildland.WildPerm;
import com.hexvane.eterniamod.wildland.WildRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The Home screen in an adventure world, where land is claimed hex by hex with Coins and shared with friends. */
final class HomeWild {
    private HomeWild() {}

    /** Names for the friends of the land and for people who could be added, by player id; {@code editing} is whose rights are open. */
    record People(Map<String, String> friends, Map<String, String> others, String editing) {
        static final People NONE = new People(Map.of(), Map.of(), null);
        People edit(String who) { return new People(friends, others, who); }
        String name(String who) {
            return WildLandService.EVERYONE.equals(who) ? "Everyone" : friends.getOrDefault(who, others.getOrDefault(who, "A player"));
        }
    }

    static WildMapLogic.View land(State s) {
        var own = s.owned();
        return new WildMapLogic.View(s.account().player(), s.account().guildId(), s.guildPlots(), own.mayWild(), s.account().memberOwners(),
            s.land().claims(), WildLandSettings.current(), own.coins(), s.land().kept()::contains, s.selected());
    }

    static WildLandIndex.Land mine(State s) { return land(s).mine(); }

    static ClaimMapRenderer.Scene scene(State s, Double x, Double z) {
        var v = land(s);
        return new ClaimMapRenderer.Scene(s.land().map(), WildMapLogic.states(v, s.land().map()), WildMapLogic.plots(v, s.land().map()), List.of(), x, z);
    }

    static Marks marks(State s) {
        var v = land(s);
        boolean add = WildMapLogic.action(v) == WildMapLogic.Action.ADD;
        var names = new ArrayList<Chip>();
        for (var claim : Set.copyOf(s.land().claims().values())) {
            boolean mine = claim.owner().equals(v.owner());
            if (mine || claim.owner().id().equals(s.account().guildId())) names.add(new Chip(claim.owner().id().equals(s.account().player()) ? "Your land" : claim.ownerName(),
                claim.cells(), mine));
        }
        return new Marks(add ? Set.of(s.selected()) : Set.of(), !add || WildMapLogic.addReason(v) == null, add ? null : s.selected(), Map.of(), names);
    }

    static void side(State s, Side side) {
        side.green = "Open land";
        switch (s.step()) {
            case FRIENDS -> friends(s, side);
            case FRIEND -> friend(s, side);
            case ADD_FRIEND -> addFriend(s, side);
            case GIVE_UP -> giveUp(s, side);
            default -> hexes(s, side);
        }
    }

    private static void hexes(State s, Side side) {
        var v = land(s);
        var mine = v.mine();
        boolean guild = s.guildPlots();
        var tier = v.settings().tier(guild);
        int have = mine == null ? 0 : mine.cells().size();
        String owner = guild ? s.account().guildName() : "Your land";
        long price = WildMapLogic.price(v), coins = s.owned().coins();
        switch (WildMapLogic.action(v)) {
            case NONE -> {
                var other = s.selected() == null ? null : v.land().get(s.selected());
                if (other != null) {
                    side.add(new Head("On the map", other.ownerName() + "'s land", null));
                    side.add(new Text("Only " + other.ownerName() + " and their friends can build here."));
                    break;
                }
                side.add(new Head(s.land().worldName(), mine == null ? "Claim some land" : owner, null));
                side.add(new Text(mine == null ? guild ? "Press an open hex to claim it for your guild. Only guild members and the friends you add can build, open chests or use things there."
                    : "Press an open hex to make it yours. Only you and the friends you choose can build, open chests or use things there."
                    : "Press an open hex beside your land to add it, or one of yours to give it up."));
                side.add(new Fact("Your hexes here", have + " of " + tier.maxCells()));
                side.add(new Fact("Next hex", price == 0 ? "Free" : WildMapLogic.coins(price), HomeScreen.GOLD));
                side.add(new Fact(guild ? "Guild Coins" : "Your Coins", HomeLogic.number(coins)));
                if (mine != null) {
                    int shared = (int) mine.trust().keySet().stream().filter(who -> !who.equals(WildLandService.EVERYONE)).count();
                    boolean may = s.owned().mayWild();
                    side.add(new Thing("EterniaMod/Icons/members.png", "Friends on this land", shared == 0 ? "Not shared yet" : "Shared with " + shared,
                        new Button("Share", "Friends", may && !s.working())));
                    side.add(new Thing("EterniaMod/Icons/coins.png", "Give it all up", "You get back part of what it cost", new Button("Give up", "GiveUp", may && !s.working())));
                }
            }
            case RELEASE -> {
                long back = v.settings().refund(mine.paid().getOrDefault(s.selected(), 0L));
                var splits = WildRules.release(mine.cells(), s.selected());
                side.add(new Head(owner, "One of your hexes", null));
                side.add(new Text(have == 1 ? "This is your last hex here. Giving it up ends your claim." : "You can give this hex up. Someone else may claim it after."));
                side.add(new Fact("Gives back", back == 0 ? "Nothing" : WildMapLogic.coins(back), HomeScreen.GOLD));
                side.add(new Fact("Your hexes here", have + " now, " + (have - 1) + " after this"));
                String why = !s.owned().mayWild() ? WildRules.Reason.FORBIDDEN.text(0, null) : splits == null ? null : splits.text(0, null);
                if (why != null) side.add(new Text(why));
                side.main = new Button("Give up this hex", "Release", why == null);
                side.more("Keep it", "Back");
            }
            case ADD -> {
                var why = WildMapLogic.addReason(v);
                side.add(new Head(s.land().worldName(), mine == null ? "Open land" : "Add to your land", null));
                side.add(new Text(mine == null ? "Claim this hex to start your land here." : "Add this hex to your land. Each new one costs a little more."));
                side.add(new Fact("Cost", price == 0 ? "Free" : WildMapLogic.coins(price), HomeScreen.GOLD));
                side.add(new Fact(guild ? "Guild Coins" : "Your Coins", coins >= price ? HomeLogic.number(coins) + " now, " + HomeLogic.number(coins - price) + " after this"
                    : HomeLogic.number(coins), coins >= price ? HomeScreen.TEXT : HomeScreen.ALERT));
                side.add(new Fact("Your hexes here", have + " of " + tier.maxCells()));
                if (why != null) side.add(new Text(why.text(why == WildRules.Reason.MAX_CELLS ? tier.maxCells() : price, why == WildRules.Reason.TOO_CLOSE ? WildMapLogic.nearName(v, s.selected()) : null)));
                side.main = new Button(price == 0 ? "Claim this hex for free" : "Claim for " + WildMapLogic.coins(price), "Add", why == null);
                side.more("Not now", "Back");
            }
        }
    }

    private static void friends(State s, Side side) {
        var mine = mine(s);
        if (mine == null) { hexes(s, side); return; }
        side.add(new Head(s.guildPlots() ? s.account().guildName() : "Your land", "Friends on this land", null));
        side.add(new Text("Friends can build, open chests or use doors and benches here, as you choose." + (s.guildPlots() ? " Guild roles decide what members may do." : "")));
        var everyone = mine.trust().getOrDefault(WildLandService.EVERYONE, Set.of());
        side.add(new Thing("EterniaMod/Icons/worlds.png", "Everyone", describe(everyone), new Button("Change", "Person:" + WildLandService.EVERYONE)));
        mine.trust().entrySet().stream().filter(e -> !e.getKey().equals(WildLandService.EVERYONE))
            .sorted(java.util.Comparator.comparing(e -> s.people().name(e.getKey()), String.CASE_INSENSITIVE_ORDER))
            .forEach(e -> side.add(new Thing("EterniaMod/Icons/members.png", s.people().name(e.getKey()), describe(e.getValue()), new Button("Change", "Person:" + e.getKey()))));
        side.main = new Button("Add someone", "AddFriend");
        side.more("Back to your land", "Back");
    }

    private static void friend(State s, Side side) {
        var mine = mine(s);
        String who = s.people().editing();
        if (mine == null || who == null) { friends(s, side); return; }
        var has = mine.trust().getOrDefault(who, Set.of());
        String name = s.people().name(who);
        side.add(new Head("Friends on this land", name, null));
        side.add(new Text("What " + (who.equals(WildLandService.EVERYONE) ? "everyone" : name) + " may do on this land."));
        for (var perm : WildPerm.values()) {
            boolean on = has.contains(perm);
            side.add(new Thing("EterniaMod/Icons/" + switch (perm) { case BUILD -> "toolkit"; case CONTAINERS -> "storage"; case USE -> "housing"; case NEIGHBOR -> "plot"; } + ".png",
                perm.label(), on ? "Allowed" : "Not allowed", new Button(on ? "Take away" : "Allow", "Perm:" + perm.name(), !s.working())));
        }
        if (!who.equals(WildLandService.EVERYONE) && !has.isEmpty()) side.more("Stop sharing with " + name, "Unshare");
        side.more("Back to your friends", "Friends");
    }

    private static void addFriend(State s, Side side) {
        var mine = mine(s);
        if (mine == null) { hexes(s, side); return; }
        side.add(new Head("Friends on this land", "Add someone", null));
        side.add(new Text("They start with building, doors and chests. You can change that after."));
        boolean any = false;
        for (var other : s.people().others().entrySet()) {
            if (mine.trust().containsKey(other.getKey())) continue;
            any = true;
            side.add(new Thing("EterniaMod/Icons/members.png", other.getValue(), "Not sharing yet", new Button("Add", "Share:" + other.getKey(), !s.working())));
        }
        if (!any) side.add(new Text("No friends to add and nobody else is online. Type /e land friend and a name to add anyone."));
        side.more("Back to your friends", "Friends");
    }

    private static void giveUp(State s, Side side) {
        var mine = mine(s);
        if (mine == null) { hexes(s, side); return; }
        var settings = WildLandSettings.current();
        long back = mine.cells().stream().mapToLong(cell -> settings.refund(mine.paid().getOrDefault(cell, 0L))).sum();
        side.add(new Head(s.land().worldName(), "Give up all of this land?", null));
        side.add(new Text("Anyone may claim it after. Your blocks stay where they are."));
        side.add(new Fact("Gives back", back == 0 ? "Nothing" : WildMapLogic.coins(back), HomeScreen.GOLD));
        side.add(new Fact("Hexes", Integer.toString(mine.cells().size())));
        side.main = new Button("Give it all up", "Abandon");
        side.more("Keep your land", "Back");
    }

    static String describe(Set<WildPerm> perms) {
        if (perms.isEmpty()) return "Nothing";
        var out = new StringBuilder();
        for (WildPerm p : WildPerm.values()) if (perms.contains(p)) out.append(out.isEmpty() ? "" : ", ").append(out.isEmpty() ? p.label() : p.label().toLowerCase(java.util.Locale.ROOT));
        return out.toString();
    }
}

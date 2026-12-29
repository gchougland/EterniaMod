package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.domain.*;
import com.hexvane.eterniamod.hexplots.PlotRules;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** What a player and their guild own and may do, read together on the storage worker. {@code guild} is null without one. */
public record HomeAccount(UUID player, Owned mine, Owned guild, String guildName, int members, UUID travelHome, Set<String> memberOwners) {

    public Owned owned(boolean guildTab) { return guildTab && guild != null ? guild : mine; }

    public UUID guildId() { return guild == null ? null : guild.owner().id(); }

    /** A house on a plot: its ownership record and its style. */
    public record House(UUID instance, String content) {}

    /**
     * One owner's plots, oldest first, and what they have to change them with. {@code houses} are the houses on each plot, first built first;
     * {@code owed} is what setting the packed guild plot down costs; the {@code may} flags are the player's guild role.
     */
    public record Owned(Owner owner, List<HousingService.Property> plots, Map<UUID, List<House>> houses, boolean unfinished, long moves,
                        long extraPlots, HexCounts.Count hexes, long crowns, long coins, long owed, boolean larger,
                        boolean mayClaim, boolean mayResize, boolean mayBuy, boolean mayMove, boolean mayWild) {
        public Owned {
            plots = List.copyOf(plots);
            houses = Map.copyOf(houses);
        }

        /** The houses on a plot, or packed with it. */
        public List<House> houses(UUID plot) { return houses.getOrDefault(plot, List.of()); }

        public boolean isGuild() { return owner.kind() == Owner.Kind.GUILD; }

        public HousingService.Property plot(UUID id) {
            for (var p : plots) if (p.slot().propertyId().equals(id)) return p;
            return null;
        }

        public int number(UUID id) {
            for (int i = 0; i < plots.size(); i++) if (plots.get(i).slot().propertyId().equals(id)) return i + 1;
            return 0;
        }

        public String name(HousingService.Property plot) {
            return plot.name() == null || plot.name().isBlank() ? (isGuild() ? "Guild plot " : "Plot ") + number(plot.slot().propertyId()) : plot.name();
        }

        /** How many plots they can have without paying: those they have, their free first one, and any more from ranks. */
        public long canHave() { return Math.max(1, plots.size()) + extraPlots; }

        /** Crowns the next plot costs, 0 while they have fewer than they can have. */
        public long plotPrice() { return extraPlots > 0 ? 0 : PlotRules.current().plotPrice(isGuild(), plots.size()); }

        public boolean packed() { return plots.stream().anyMatch(p -> p.slot().state() == HousingService.State.PACKED); }
    }

    /** Storage worker. Gives any free hexes still due first, so a player from before hexes were counted sees theirs. */
    public static HomeAccount load(EterniaServices services, UUID player, Set<String> housingWorlds) {
        return services.batch(() -> {
            Owner me = Owner.player(player);
            var standing = services.guilds().standing(player).orElse(null);
            Owner theirs = standing == null ? null : Owner.guild(standing.guildId());
            services.hexes().settleFree(me);
            if (theirs != null) services.hexes().settleFree(theirs);
            var members = theirs == null ? List.<GuildService.Membership>of() : services.guilds().members(theirs.id());
            return new HomeAccount(player, owned(services, me, me, null), theirs == null ? null : owned(services, theirs, me, standing.capabilities()),
                theirs == null ? null : services.guilds().find(theirs.id()).map(GuildService.Guild::name).orElse("Your guild"), members.size(),
                services.housing().travelHome(player, housingWorlds).map(p -> p.slot().propertyId()).orElse(null),
                members.stream().map(m -> Owner.player(m.playerId()).key()).collect(java.util.stream.Collectors.toUnmodifiableSet()));
        });
    }

    private static Owned owned(EterniaServices services, Owner owner, Owner me, Set<String> role) {
        boolean guild = role != null;
        var plots = services.housing().properties(owner);
        var states = new HashMap<UUID, HousingService.State>();
        for (var p : plots) states.put(p.slot().propertyId(), p.slot().state());
        var built = new HashMap<UUID, List<ProvenanceService.Instance>>();
        if (!plots.isEmpty()) for (var item : services.provenance().ownedInstances(owner)) {
            if (!"HOUSE".equals(item.nativeData().get("kind")) || !states.containsKey(item.propertyId())) continue;
            if ("PLACED".equals(item.state()) || states.get(item.propertyId()) == HousingService.State.PACKED) built.computeIfAbsent(item.propertyId(), id -> new ArrayList<>()).add(item);
        }
        var houses = new HashMap<UUID, List<House>>();
        built.forEach((plot, items) -> houses.put(plot, items.stream()
            .sorted(java.util.Comparator.comparingLong((ProvenanceService.Instance i) -> Long.parseLong(i.nativeData().getOrDefault("placedAt", "0"))))
            .map(i -> new House(i.id(), i.contentId())).toList()));
        var packed = new ArrayList<HousingService.Property>();
        for (var p : plots) if (p.slot().state() == HousingService.State.PACKED) packed.add(p);
        long extra = services.ownership().available(me, guild ? RankRewards.GUILD_PLOT : RankRewards.PLOT);
        long owed = guild && extra < 1 && packed.stream().anyMatch(p -> services.housing().owed(p.slot().propertyId()))
            ? Math.max(0, PlotRules.current().tier(true).extraPlotCrowns()) : 0;
        boolean spend = !guild || role.contains(GuildCrownService.SPEND);
        return new Owned(owner, plots, houses, services.journal().hasHousingLockNow(owner),
            services.ownership().available(owner, HousingService.MOVE_CREDIT), extra, services.hexes().count(owner),
            guild ? services.guildCrowns().balance(owner.id()) : services.premium().balance(owner.id()).available(),
            services.economy().balance(owner).available(), owed,
            services.ownership().owns(owner, guild ? "eternia:plot/guild_64" : "eternia:plot/personal_32"),
            !guild || role.contains("housing.claim") || !plots.isEmpty() && spend, !guild || role.contains(HousingService.RESIZE), spend,
            !guild || role.contains("housing.move"), !guild || role.contains(WildLandService.MANAGE));
    }
}

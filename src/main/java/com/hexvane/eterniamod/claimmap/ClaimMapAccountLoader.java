package com.hexvane.eterniamod.claimmap;

import com.hexvane.eterniamod.claimmap.ClaimMapLogic.Account;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.domain.GuildService;
import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.RankRewards;
import com.hexvane.eterniamod.hexplots.PlotCells;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Reads the player's claim options and prices together on the storage worker. */
public final class ClaimMapAccountLoader {
    private ClaimMapAccountLoader() {}

    public static Account load(EterniaServices services, UUID player, UUID operation) {
        return services.batch(() -> {
            UUID guild = services.guilds().membership(player).map(GuildService.Membership::guildId).orElse(null);
            Owner me = Owner.player(player);
            var rules = com.hexvane.eterniamod.hexplots.PlotRules.current();
            var personal = services.housing().slots(me);
            var estate = guild == null ? java.util.List.<HousingService.Slot>of() : services.housing().slots(Owner.guild(guild));
            // The guild's first plot is claimed by whoever may claim for it; later ones are bought with guild Crowns.
            boolean mayClaim = guild != null && (services.guilds().can(player, guild, "housing.claim")
                || !estate.isEmpty() && services.guilds().can(player, guild, com.hexvane.eterniamod.domain.GuildCrownService.SPEND));
            int members = guild == null ? 0 : services.guilds().roster(player).size();
            boolean upPersonal = services.ownership().owns(me, "eternia:plot/personal_32");
            boolean upEstate = guild != null && services.ownership().owns(Owner.guild(guild), "eternia:plot/guild_64");
            var packedPersonal = HousingService.packedSlot(personal, operation).orElse(null);
            var packedEstate = HousingService.packedSlot(estate, operation).orElse(null);
            var vouchers = new HashSet<String>();
            for (String id : List.of(RankRewards.PLOT, RankRewards.GUILD_PLOT,
                    RankRewards.HOUSE_HEX, RankRewards.PRODUCTION_HEX)) {
                if (services.ownership().available(me, id) > 0) vouchers.add(id);
            }
            return new Account(player, guild, mayClaim, members, upPersonal, upEstate,
                Account.summary(personal, rules.player().maxPlots()), guild == null ? null : Account.summary(estate, rules.guild().maxPlots()),
                packed(services, packedPersonal), packed(services, packedEstate), personal.size(), estate.size(),
                packedPersonal == null ? null : packedPersonal.operationId(), packedEstate == null ? null : packedEstate.operationId(),
                vouchers, services.ownership().owns(me, rules.productionBonus()), owedCrowns(services, packedEstate, vouchers),
                packedPersonal == null ? null : packedPersonal.propertyId(), packedEstate == null ? null : packedEstate.propertyId());
        });
    }

    /**
     * Guild Crowns that setting the packed guild home down will take: a guild plot first given free with an Eternal rank
     * that ended before it was kept is paid for again, with the player's guild plot voucher when they have one
     * ({@link HousingService#reserveRestore}).
     */
    private static long owedCrowns(EterniaServices services, HousingService.Slot packedEstate, java.util.Set<String> vouchers) {
        if (packedEstate == null || vouchers.contains(RankRewards.GUILD_PLOT) || !services.housing().owed(packedEstate.propertyId())) return 0;
        return Math.max(0, com.hexvane.eterniamod.hexplots.PlotRules.current().tier(true).extraPlotCrowns());
    }

    /** Geometry loaded alongside the packing operation for this preview. */
    private static PlotCells packed(EterniaServices services, HousingService.Slot slot) {
        if (slot == null) return null;
        return services.housing().property(slot.propertyId()).map(HousingService.Property::location).map(HousingService.ClaimLocation::cells).orElse(null);
    }

}

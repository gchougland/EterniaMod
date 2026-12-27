package com.hexvane.eterniamod.domain;

import static com.hexvane.eterniamod.domain.DomainException.Code.*;

import com.hexvane.eterniamod.hexplots.HexPlotSettings;
import com.hexvane.eterniamod.hexplots.PlotRules;
import com.hexvane.eterniamod.persistence.TransactionalStore;
import com.hexvane.eterniamod.production.PlotRoles;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The house and production hexes a player or guild has in hand: bought, given by a rank or season, or picked up from a
 * plot. Kept as ordinary quantities under {@link RankRewards#HOUSE_HEX} and {@link RankRewards#PRODUCTION_HEX}, so
 * whatever grants those grants hexes. {@link HousingService} takes and adds them in the same commit as the plot change.
 */
public final class HexCounts extends DomainSupport {
    /** The most hexes one purchase may ask for. */
    public static final int MAX_PURCHASE = 20;
    /** How many free production hexes a plot has given its owner so far, by plot. */
    static final String FREE = "plot_free_hexes";

    private final OwnershipService ownership;

    HexCounts(TransactionalStore store, Clock clock, Supplier<UUID> ids, OwnershipService ownership) {
        super(store, clock, ids);
        this.ownership = ownership;
    }

    public record Count(long house, long production) {
        public static final Count NONE = new Count(0, 0);
        public long of(boolean productionHex) { return productionHex ? production : house; }
    }

    static String content(boolean production) { return production ? RankRewards.PRODUCTION_HEX : RankRewards.HOUSE_HEX; }

    public Count count(Owner owner) {
        return store.transaction(tx -> new Count(ownership.availableIn(tx, owner, content(false)), ownership.availableIn(tx, owner, content(true))));
    }

    /** What one hex costs this owner. */
    public static long price(Owner owner, boolean production) {
        var tier = PlotRules.current().tier(owner.kind() == Owner.Kind.GUILD);
        return production ? tier.productionCrowns() : tier.houseCrowns();
    }

    /**
     * Buys {@code count} hexes of one kind for {@code owner}, once per {@code receipt}. {@code confirmed} is the total the
     * player agreed to; a different price now is refused. A guild pays with its Crowns, which {@code actor} must be
     * allowed to spend. Returns the owner's hexes afterwards.
     */
    public Count buy(Owner owner, UUID actor, boolean production, int count, long confirmed, UUID receipt) {
        require(count > 0 && count <= MAX_PURCHASE, INVALID_INPUT, "You can buy up to " + MAX_PURCHASE + " hexes at a time.");
        require(owner.kind() == Owner.Kind.GUILD || owner.id().equals(actor), FORBIDDEN, "You can only buy hexes for yourself or your guild.");
        return store.transaction(tx -> {
            var input = fields("owner", owner.key(), "actor", actor, "production", production, "count", count, "crowns", confirmed);
            if (receipt(tx, "hex_purchase", receipt.toString(), input)) {
                long total = Math.multiplyExact(price(owner, production), (long) count);
                require(total == confirmed, CONFLICT, "The price changed. Check the new price and try again.");
                GuildCrownService.requireSpenderIn(tx, owner, actor);
                require(GuildCrownService.availableIn(tx, owner) >= total, INSUFFICIENT_BALANCE,
                    owner.kind() == Owner.Kind.GUILD ? "Your guild needs more Crowns." : "You need more Crowns.");
                GuildCrownService.spendIn(tx, owner, actor, total, "hex-purchase:" + receipt);
                addIn(tx, owner, production, count);
            }
            return new Count(ownership.availableIn(tx, owner, content(false)), ownership.availableIn(tx, owner, content(true)));
        });
    }

    /**
     * Gives the owner every free production hex their plots still owe them: each plot comes with some, and the first
     * season's bonus adds one more to every plot. A plot from before hexes were counted already has the ones it placed.
     */
    public void settleFree(Owner owner) {
        store.transaction(tx -> {
            for (var row : HousingService.ownerRowsIn(tx, owner)) {
                if (row.value("cells").isEmpty()) continue;
                int placed = 0;
                if (tx.find(FREE, row.value("property")).isEmpty()) {
                    var cells = com.hexvane.eterniamod.hexplots.PlotCells.parse(row.value("lattice"), row.value("cells"));
                    String roles = tx.find("production_plot", row.value("property")).map(r -> r.value("roles")).orElse("");
                    placed = PlotRoles.resolve(cells, roles, java.util.Set.of(), java.util.Map.of(), HexPlotSettings.current().maxCells(
                        owner.kind() == Owner.Kind.GUILD ? com.hexvane.eterniamod.hexplots.HexClaimRules.Kind.GUILD_ESTATE
                            : com.hexvane.eterniamod.hexplots.HexClaimRules.Kind.PUBLIC)).count(PlotRoles.Role.PRODUCTION);
                }
                freeIn(tx, owner, UUID.fromString(row.value("property")), placed);
            }
            return null;
        });
    }

    /** One plot's part of {@link #settleFree}. {@code placed} counts production hexes a plot without a record already holds. */
    void freeIn(TransactionalStore.Transaction tx, Owner owner, UUID plot, int placed) {
        boolean guild = owner.kind() == Owner.Kind.GUILD;
        var rules = PlotRules.current();
        int due = rules.productionFree(guild, !guild && ownership.ownsIn(tx, owner, rules.productionBonus()));
        var record = tx.find(FREE, plot.toString());
        int given = record.map(r -> (int) r.number("given")).orElse(Math.min(due, placed));
        if (due > given) addIn(tx, owner, true, due - given);
        if (record.isEmpty() || due > given)
            tx.save(FREE, plot.toString(), record.map(TransactionalStore.Row::revision).orElse(0L), fields("given", Math.max(due, given)));
    }

    void addIn(TransactionalStore.Transaction tx, Owner owner, boolean production, long count) {
        ownership.addIn(tx, owner, content(production), count);
    }

    /** Takes one hex from the owner's count; false, and nothing taken, when they have none. */
    boolean takeIn(TransactionalStore.Transaction tx, Owner owner, boolean production, String receipt) {
        if (ownership.availableIn(tx, owner, content(production)) < 1) return false;
        ownership.finishReservationIn(tx, ownership.reserveIn(tx, owner, content(production), 1, receipt).id(), true);
        return true;
    }
}

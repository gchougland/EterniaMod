package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLandEvents;
import com.hexvane.eterniamod.housing.HousingAccess;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.hub.HubPlotManager;
import com.hexvane.eterniamod.hub.HubPlotProp;
import com.hexvane.eterniamod.hub.HubPlotRecord;
import com.hexvane.eterniamod.placement.HexPlacement;
import com.hexvane.eterniamod.placement.PropPackageCommit;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Swaps a house hexagon of a placed plot with one of its production hexagons, for free. Stations may only stand on
 * production hexagons, so the stations on the hexagon that becomes a house are packed up first, the same way the
 * packaging wand packs them. A house or decorations on the hexagon that becomes production stay where they are.
 *
 * <p>The plan is read on the world thread. Permission is checked against stored records on the storage worker, each
 * station pickup runs on the placement worker, and the kinds change last on the world thread after everything is
 * checked again.
 */
public final class HexSwap {
    private HexSwap() {}

    /**
     * What swapping {@code a} and {@code b} would do. {@code refused} is a reason key (see {@link PlotRoles#canSwap})
     * or null; {@code stations} are the stations standing on the hexagon that would become a house.
     */
    public record Plan(String refused, HexCoord toProduction, HexCoord toHouse, List<HubPlotProp> stations) {
        public Plan { stations = List.copyOf(stations); }
    }

    /** World thread. Null when the plot is not made of hexagons. */
    public static Plan plan(EterniaModPlugin plugin, HubPlotRecord plot, HexCoord a, HexCoord b) {
        var roles = HexRoles.of(plugin, plot);
        if (roles == null) return null;
        String refused = roles.canSwap(a, b);
        if (refused != null) return new Plan(refused, null, null, List.of());
        HexCoord toProduction = roles.of(a) == Role.HOUSE ? a : b, toHouse = toProduction == a ? b : a;
        return new Plan(null, toProduction, toHouse, stationsOn(plugin, plot, toHouse));
    }

    /** The stations standing on {@code cell}. World thread. */
    public static List<HubPlotProp> stationsOn(EterniaModPlugin plugin, HubPlotRecord plot, HexCoord cell) {
        var out = new ArrayList<HubPlotProp>();
        for (HubPlotProp prop : plot.getProps()) {
            var def = plugin.getPropCatalog().get(prop.getPropId());
            if (def != null && HexPlacement.isGenerator(def) && cell.equals(HexPlacement.standingCell(plot.getCells().lattice(), prop, def))) out.add(prop);
        }
        return out;
    }

    /**
     * Whether {@code actor} may change this plot's hexagons: its owner, or for a guild home a member allowed to resize
     * it, as adding a hexagon needs. Answered from memory, so it is safe on the world thread.
     */
    public static boolean mayChange(EterniaModPlugin plugin, HubPlotRecord plot, UUID actor) {
        var owner = HousingAccess.owner(plot);
        if (owner == null || actor == null) return false;
        // Not while a pack, move or other housing operation holds the plot: a pack records the kinds it found.
        if (HousingAccess.lockedNow(plugin, plot)) return false;
        if (owner.kind() == com.hexvane.eterniamod.domain.Owner.Kind.PLAYER) return owner.id().equals(actor);
        return plugin.getServices().guilds().canNow(actor, owner.id(), "housing.resize");
    }

    /** How a swap ended: how many stations were packed up. */
    public record Done(int packed) {}

    /**
     * Swaps the two hexagons for {@code actor}. Call on the world thread; the future completes on it, and fails with a
     * player readable message when the swap could not be made.
     */
    public static CompletableFuture<Done> run(EterniaModPlugin plugin, World world, UUID actor, UUID plotId, HexCoord a, HexCoord b) {
        HubPlotManager manager = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin);
        HubPlotRecord live = manager.getPlot(plotId);
        if (live == null) return CompletableFuture.failedFuture(new IllegalStateException("This plot is no longer here."));
        Plan plan = plan(plugin, live, a, b);
        if (plan == null || plan.refused() != null) return CompletableFuture.failedFuture(new IllegalStateException("These two hexagons cannot swap."));
        if (!mayChange(plugin, live, actor)) return CompletableFuture.failedFuture(new IllegalStateException("You cannot change the hexagons of this plot."));
        var owner = HousingAccess.owner(live);
        var packed = new java.util.concurrent.atomic.AtomicInteger();
        CompletableFuture<Void> steps = CompletableFuture.completedFuture(null);
        for (HubPlotProp station : plan.stations()) {
            steps = steps.thenComposeAsync(ignored -> {
                if (manager.getPlot(plotId) != live) throw new IllegalStateException("The plot changed. Try again.");
                if (!live.getProps().contains(station)) return CompletableFuture.completedFuture(null);
                Runnable validate = () -> {
                    if (manager.getPlot(plotId) != live || !live.getProps().contains(station))
                        throw new IllegalStateException("The plot changed. Try again.");
                };
                return PropPackageCommit.packOnPlot(plugin, world, manager, live, live.snapshot(), actor, station, validate, custody -> false)
                    .thenApply(message -> { packed.incrementAndGet(); return (Void) null; });
            }, world);
        }
        return steps.thenComposeAsync(ignored -> {
            if (manager.getPlot(plotId) != live || !Objects.equals(HousingAccess.owner(live), owner))
                throw new IllegalStateException("The plot changed. Try again.");
            if (!mayChange(plugin, live, actor)) throw new IllegalStateException("You cannot change the hexagons of this plot.");
            var roles = HexRoles.of(plugin, live);
            if (roles == null || roles.canSwap(a, b) != null) throw new IllegalStateException("These two hexagons cannot swap any more.");
            if (!stationsOn(plugin, live, plan.toHouse()).isEmpty()) throw new IllegalStateException("A station is still on that hexagon. Try again.");
            var runtime = ProductionRuntime.get();
            if (runtime == null) throw new IllegalStateException("Production is not running right now.");
            // Memory takes the new kinds at once; the page waits for the save before it says the swap is done.
            return runtime.saveExpansionRoles(plotId, roles.swapped(a, b).text());
        }, world).thenApplyAsync(saved -> {
            HexLandEvents.fire(world.getName(), Set.of(a, b), HexLandEvents.Cause.ROLES);
            return new Done(packed.get());
        }, world);
    }
}

package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.housing.relocation.FailedHouseRecovery;
import com.hexvane.eterniamod.housing.relocation.FailedPropRecovery;
import com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.placement.PropWork;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** "Fix my plot": finishes whatever stopped partway on an owner's plots, from any world, so their housing works again. */
public final class PlotRepair {
    public static final String AGAIN = "Your plot is still being sorted out. Nothing is lost. Try again in a minute.";

    private PlotRepair() {}

    /** Any thread. True once nothing is left unfinished for {@code owner}. */
    public static CompletableFuture<Boolean> fix(EterniaModPlugin plugin, Owner owner, List<UUID> plots, UUID actor) {
        var work = new ArrayList<CompletableFuture<?>>();
        for (UUID plot : plots) work.add(PropWork.submit(actor, plot, () -> { one(plugin, owner, plot, actor); return true; })
            .exceptionally(failure -> {
                plugin.getLogger().atWarning().withCause(failure).log("Plot %s could not be fixed yet", plot);
                return false;
            }));
        return CompletableFuture.allOf(work.toArray(CompletableFuture[]::new))
            .thenApply(done -> !plugin.getServices().journal().hasHousingLockNow(owner));
    }

    private static void one(EterniaModPlugin plugin, Owner owner, UUID id, UUID actor) throws Exception {
        var services = plugin.getServices();
        var property = services.housing().property(id).orElse(null);
        if (property == null || !owner.equals(property.slot().owner()) || property.location() == null) return;
        World world = Universe.get().getWorld(property.location().worldId());
        if (world == null) return;
        if (property.slot().state() == HousingService.State.PACKED) return;
        if (property.slot().state() != HousingService.State.ACTIVE) { plugin.getClaims().settle(world, property); return; }
        plugin.getClaims().settleHexChange(world, id);
        if (!services.journal().hasHousingLockNow(owner)) return;
        var snapshot = PropWork.world(world, () -> {
            var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(id);
            return plot == null ? null : plot.snapshot();
        });
        if (snapshot == null || !owner.equals(HousingAccess.owner(snapshot))) return;
        FailedPropRecovery.loadPending(plugin, world, snapshot, actor).join();
        if (NativePlacementTransactions.healPickups(plugin, world, snapshot) > 0 && !services.journal().hasHousingLockNow(owner)) return;
        boolean house = services.journal().unfinished().stream()
            .anyMatch(op -> op.owner().equals(owner) && op.detail().equals(id.toString()) && op.kind().equals("PLACE_HOUSE"));
        if (house) FailedHouseRecovery.recover(plugin, world, snapshot, actor);
        else FailedPropRecovery.recover(plugin, world, snapshot, actor);
    }
}

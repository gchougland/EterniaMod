package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.HousingService;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.domain.OwnershipService;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class PackPlotsCommand extends AbstractAsyncCommand {
    private static final WorkerPools.Key<ExecutorService> WORKER = new WorkerPools.Key<>("World plot packing",
        () -> Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().daemon().name("eternia-pack-plots").unstarted(r)));
    private final AtomicBoolean running = new AtomicBoolean();
    private final RequiredArg<String> source = withRequiredArg("world", "Source housing world", ArgTypes.STRING);
    private final RequiredArg<String> mode = withRequiredArg("action", "preview or confirm", ArgTypes.STRING);

    PackPlotsCommand() {
        super("packplots", "Pack personal and guild plots in one housing world for relocation");
        setPermissionGroups();
        requirePermission("eternia.admin.packplots");
    }

    @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
        var plugin = EterniaModPlugin.get();
        var world = Universe.get().getWorld(source.get(context));
        String action = mode.get(context);
        // A world that stopped being a housing world may still hold plots to clear.
        if (world == null) return reply(context, "Choose a loaded world.");
        boolean confirm = "confirm".equalsIgnoreCase(action);
        if (!confirm && !"preview".equalsIgnoreCase(action))
            return reply(context, "Use /e admin packplots " + world.getName() + " preview or confirm.");
        if (!running.compareAndSet(false, true)) return reply(context, "A plot packing command is already running.");
        try {
            var worker = WORKER.get();
            return CompletableFuture.runAsync(() -> run(plugin, world, context, confirm, worker), worker)
                .whenComplete((unused, error) -> running.set(false));
        } catch (RuntimeException error) {
            running.set(false);
            throw error;
        }
    }

    private static void run(EterniaModPlugin plugin, World world, CommandContext context, boolean confirm, ExecutorService worker) {
        var housing = plugin.getServices().housing();
        if (confirm) {
            for (var property : housing.properties()) {
                var slot = property.slot();
                if (property.location() == null || !world.getName().equals(property.location().worldId())
                    || slot.state() == HousingService.State.ACTIVE || slot.state() == HousingService.State.PACKED) continue;
                String name = "Plot " + slot.propertyId() + " (" + slot.state() + ")";
                try {
                    context.sendMessage(Message.raw(name + (plugin.getClaims().settle(world, property)
                        ? " was stuck and is free again." : " is still busy. Run this again in a minute.")));
                } catch (Exception failure) {
                    plugin.getLogger().atWarning().withCause(failure).log("Could not free %s in %s", name, world.getName());
                    context.sendMessage(Message.raw(name + " could not be freed. " + failure.getMessage()));
                }
            }
        }
        var plots = housing.properties().stream()
            .filter(p -> p.location() != null && world.getName().equals(p.location().worldId()))
            .map(HousingService.Property::slot)
            .filter(s -> s.owner().kind() != Owner.Kind.SERVER && s.state() != HousingService.State.PACKED)
            .toList();
        var active = plots.stream().filter(s -> s.state() == HousingService.State.ACTIVE).toList();
        long guilds = active.stream().filter(s -> s.owner().kind() == Owner.Kind.GUILD).count();
        context.sendMessage(Message.raw(world.getName() + " has " + (active.size() - guilds) + " active personal plots and "
            + guilds + " active guild plots. " + (plots.size() - active.size()) + " plots have unfinished moves or claims."));
        for (var slot : plots) {
            if (slot.state() != HousingService.State.ACTIVE) context.sendMessage(Message.raw(
                "Plot " + slot.propertyId() + " is " + slot.state() + ". Operation " + slot.operationId() + "."));
        }
        if (!confirm || active.isEmpty()) return;
        int packed = 0;
        for (var slot : active) {
            if (worker.isShutdown() || !world.isAlive()) break;
            try {
                if (housing.slot(slot.propertyId()).filter(slot::equals).isEmpty())
                    throw new IllegalStateException("The plot changed after the run started.");
                clearOccupants(plugin, world, slot);
                var operation = plugin.getRelocation().packForAdmin(world, slot.propertyId());
                packed++;
                giveMoveCredit(plugin, context, slot, operation);
            } catch (RuntimeException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not pack plot %s in %s", slot.propertyId(), world.getName());
                context.sendMessage(Message.raw("Could not pack " + slot.propertyId() + ". " + failure.getMessage()));
            }
        }
        String summary = "Packed " + packed + " of " + active.size() + " active plots in " + world.getName() + ". Each packed plot earned its owner a free move credit.";
        plugin.getLogger().atInfo().log("%s: %s", context.sender().getUsername(), summary);
        context.sendMessage(Message.raw(summary));
    }

    /** One free move credit for each plot staff packed, to its player or guild. The receipt keeps it to one per packing. */
    private static void giveMoveCredit(EterniaModPlugin plugin, CommandContext context, HousingService.Slot slot, UUID operation) {
        try {
            plugin.getServices().ownership().grant(new OwnershipService.GrantRequest("staff-pack:" + operation, slot.owner(),
                HousingService.MOVE_CREDIT, OwnershipService.Kind.QUANTITY, 1, null));
        } catch (RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Could not give a move credit for packed plot %s", slot.propertyId());
            context.sendMessage(Message.raw("Packed " + slot.propertyId() + ", but its free move credit could not be given."));
        }
    }

    private static void clearOccupants(EterniaModPlugin plugin, World world, HousingService.Slot slot) {
        Set<UUID> warned = new HashSet<>();
        for (int attempt = 0; attempt <= 15; attempt++) {
            boolean clear = PropWork.world(world, () -> {
                var plot = EterniaWorldRegistries.getOrCreateHubPlotManager(world, plugin).getPlot(slot.propertyId());
                if (plot == null) throw new IllegalStateException("The original plot could not be found.");
                boolean occupied = false;
                for (PlayerRef player : List.copyOf(world.getPlayerRefs())) {
                    var position = player.getTransform().getPosition();
                    if (!plot.containsColumn((int)Math.floor(position.x()), (int)Math.floor(position.z()))) continue;
                    occupied = true;
                    if (warned.add(player.getUuid())) {
                        player.sendMessage(Message.raw("Staff are packing this plot. You are being moved to the Hub."));
                        plugin.getTravel().returnHub(player);
                    }
                }
                return !occupied;
            });
            if (clear) return;
            try { TimeUnit.SECONDS.sleep(1); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Packing was interrupted.", e); }
        }
        throw new IllegalStateException("Someone is still on the plot. Run the command again when it is clear.");
    }

    private static CompletableFuture<Void> reply(CommandContext context, String message) {
        context.sendMessage(Message.raw(message));
        return CompletableFuture.completedFuture(null);
    }
}

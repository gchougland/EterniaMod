package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.runtime.WorldDisplayNames;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import java.util.concurrent.CompletableFuture;

/** /e admin teleporters [number]: the teleporters players reported, and clearing one from the list. */
final class TeleporterReportsCommand extends AbstractAsyncCommand {
    private static final int SHOWN = 15;

    TeleporterReportsCommand() {
        super("teleporters", "Teleporters players reported");
        setPermissionGroups("hytale:WorldEditor");
        addUsageVariant(new Clear());
    }

    @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
        var services = EterniaModPlugin.get().getServices();
        return answer(context, SocialUiBootstrap.supply(services, () -> {
            var reports = services.portals().reports();
            if (reports.isEmpty()) return "No teleporters are reported.";
            var out = new StringBuilder("Reported teleporters. Use /e admin teleporters and a number to clear one.");
            for (int i = 0; i < Math.min(SHOWN, reports.size()); i++) {
                var r = reports.get(i);
                out.append("\n").append(i + 1).append(". ").append(r.name()).append(" by ").append(r.ownerName().isBlank() ? "nobody" : r.ownerName()).append(" in ")
                    .append(WorldDisplayNames.name(r.world())).append(" at ").append(r.x()).append(" ").append(r.y()).append(" ").append(r.z())
                    .append(", reported by ").append(r.count()).append(r.count() == 1 ? " player" : " players");
            }
            if (reports.size() > SHOWN) out.append("\nAnd ").append(reports.size() - SHOWN).append(" more.");
            return out.toString();
        }));
    }

    private static CompletableFuture<Void> answer(CommandContext context, CompletableFuture<String> work) {
        return work.handle((text, error) -> {
            if (error != null) EterniaModPlugin.get().getLogger().atWarning().withCause(error).log("Could not read teleporter reports");
            context.sendMessage(Message.raw(error == null ? text : "That did not work. Try again in a moment."));
            return null;
        });
    }

    private static final class Clear extends AbstractAsyncCommand {
        private final RequiredArg<Integer> number = withRequiredArg("number", "Its number in the list", ArgTypes.INTEGER);

        Clear() {
            super("Clear one report");
            setPermissionGroups("hytale:WorldEditor");
        }

        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            int wanted = number.get(context);
            var services = EterniaModPlugin.get().getServices();
            return answer(context, SocialUiBootstrap.supply(services, () -> {
                var reports = services.portals().reports();
                if (wanted < 1 || wanted > reports.size()) return "There is no report with that number.";
                var report = reports.get(wanted - 1);
                services.portals().clearReports(report.portal());
                return "Cleared the reports about " + report.name() + ".";
            }));
        }
    }
}

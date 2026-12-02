package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.chat.*;
import com.hexvane.eterniamod.domain.EterniaServices;
import com.hexvane.eterniamod.ranks.RankPermissions;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractPlayerCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;

public final class WhisperCommand extends AbstractPlayerCommand {
    private static final WorkerPools.Key<ExecutorService> WORK = new WorkerPools.Key<>("Whispers",
        () -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
            Thread.ofPlatform().daemon().name("eternia-whispers").factory()));
    private final RequiredArg<String> player = withRequiredArg("player", "Online player name", ArgTypes.STRING)
        .suggest((sender, partial, count, result) -> EterniaCommandSuggest.suggestPrefix(
            result, partial, EterniaCommandSuggest.visibleOtherPlayerNames(sender)));
    private final RequiredArg<String> message = withRequiredArg("message", "Your private message", ArgTypes.GREEDY_STRING);

    public WhisperCommand() {
        super("msg", "Send a private message to an online player");
        addAliases("whisper");
        setPermissionGroups("hytale:Adventurer", RankPermissions.MOD_GROUP, RankPermissions.BUILDER_GROUP);
    }

    @Override
    protected void execute(CommandContext context, Store<EntityStore> store, Ref<EntityStore> ref, PlayerRef sender, World world) {
        String name = player.get(context).strip();
        String text = message.get(context).strip();
        var problem = text.isEmpty() ? Optional.of("eternia_chat.fail.empty") : ChatText.problem(text);
        if (problem.isPresent()) {
            sender.sendMessage(ChatFormat.warn(Message.translation(problem.get())));
            return;
        }
        var universe = Universe.get();
        var recipient = universe.getPlayers().stream().filter(p -> p.getUsername().equalsIgnoreCase(name)).findFirst().orElse(null);
        if (recipient == null || sender == recipient) {
            sender.sendMessage(Message.raw(recipient == null ? "That player is unavailable." : "Choose another player to whisper to."));
            return;
        }
        var plugin = EterniaModPlugin.get();
        try {
            WORK.get().execute(() -> {
                try {
                    var denied = blockReason(plugin.getServices(), sender.getUuid(), recipient.getUuid());
                    if (universe.getPlayer(sender.getUuid()) != sender) return;
                    if (denied.isPresent()) {
                        sender.sendMessage(ChatFormat.warn(denied.get()));
                        return;
                    }
                    if (universe.getPlayer(recipient.getUuid()) != recipient
                        || !EterniaCommandSuggest.visibleToEachOther(sender, recipient)) {
                        sender.sendMessage(Message.raw("That player is unavailable."));
                        return;
                    }
                    ChatDock.deliver(recipient, line("From ", sender, text));
                    ChatDock.deliver(sender, line("To ", recipient, text));
                } catch (RuntimeException error) {
                    plugin.getLogger().atWarning().withCause(error).log("Could not deliver a whisper");
                    sender.sendMessage(Message.raw("Your whisper could not be delivered."));
                }
            });
        } catch (RejectedExecutionException busy) {
            sender.sendMessage(Message.raw("Whispers are busy. Try again in a moment."));
        }
    }

    static Optional<Message> blockReason(EterniaServices services, UUID sender, UUID recipient) {
        return services.batch(() -> ChatGate.blockReason(sender).or(() ->
            services.friends().isBlocked(sender, recipient) || services.friends().isBlocked(recipient, sender)
                ? Optional.of(Message.raw("That player is unavailable.")) : Optional.empty()));
    }

    private static ChatLine line(String direction, PlayerRef other, String text) {
        return ChatLine.system(Message.join(Message.raw("[Whisper] " + direction + other.getUsername() + ": ").color("#cab2ef"),
            Message.raw(text)));
    }
}

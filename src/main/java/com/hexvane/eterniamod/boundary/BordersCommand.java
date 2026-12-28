package com.hexvane.eterniamod.boundary;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractPlayerCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/** /e borders [off, low or strong]: how plainly you see plot borders. Home has the same choice. */
public final class BordersCommand extends AbstractPlayerCommand {
    private static final String CHOICES = "Use /e borders off, /e borders low or /e borders strong.";

    public BordersCommand() {
        super("borders", "Choose how clearly you see plot borders");
        setPermissionGroups("hytale:Adventurer");
        addUsageVariant(new Choose());
    }

    @Override protected void execute(CommandContext context, Store<EntityStore> store, Ref<EntityStore> ref, PlayerRef player, World world) {
        player.sendMessage(Message.raw("Plot borders are set to " + BorderVisibility.of(ref, store).label + ". " + CHOICES));
    }

    private static final class Choose extends AbstractPlayerCommand {
        private final RequiredArg<String> choice = withRequiredArg("choice", "off, low or strong", ArgTypes.STRING);

        Choose() {
            super("Choose how clearly you see plot borders");
            setPermissionGroups("hytale:Adventurer");
        }

        @Override protected void execute(CommandContext context, Store<EntityStore> store, Ref<EntityStore> ref, PlayerRef player, World world) {
            var mode = BorderVisibility.Mode.parse(choice.get(context));
            if (mode == null) { player.sendMessage(Message.raw(CHOICES)); return; }
            BorderVisibility.set(ref, store, mode);
            player.sendMessage(Message.raw("Plot borders are now set to " + mode.label + "."));
        }
    }
}

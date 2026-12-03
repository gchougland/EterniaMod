package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.ranks.RankPermissions;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.command.system.*;
import java.util.concurrent.CompletableFuture;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractPlayerCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class EterniaMountCommand extends AbstractPlayerCommand {
    private final AbstractCommand nativeMount;

    public EterniaMountCommand() {
        super("mount", "Ride your equipped mount");
        nativeMount = CommandManager.get().resolveCommand("mount");
        requirePermission("eterniamod.command.mount");
        setPermissionGroups("hytale:Adventurer", RankPermissions.MOD_GROUP, RankPermissions.BUILDER_GROUP);
    }

    @Override
    public void putRecursivePermissionGroups(java.util.Map<String, java.util.Set<String>> groups) {
        super.putRecursivePermissionGroups(groups);
        if (nativeMount != null) nativeMount.putRecursivePermissionGroups(groups);
    }

    // Keep the native subcommands and their original permission checks.
    @Override
    public CompletableFuture<Void> acceptCall(CommandSender sender, ParserContext parser, ParseResult result) {
        if (nativeMount != null && parser.getNumPreOptionalTokens() > 1) {
            return nativeMount.acceptCall(sender, parser, result);
        }
        return super.acceptCall(sender, parser, result);
    }

    @Override
    protected void execute(CommandContext context, Store<EntityStore> store, Ref<EntityStore> ref, PlayerRef player, World world) {
        com.hexvane.eterniamod.collections.MountRuntime.summon(EterniaModPlugin.get().getServices(), player, ref, store, null);
    }
}

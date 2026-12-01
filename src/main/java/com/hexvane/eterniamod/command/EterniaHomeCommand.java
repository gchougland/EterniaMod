package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.ranks.RankPermissions;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractPlayerCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class EterniaHomeCommand extends AbstractPlayerCommand {
    public EterniaHomeCommand() {
        super("home", "Return to your own plot");
        setPermissionGroups("hytale:Adventurer", RankPermissions.MOD_GROUP, RankPermissions.BUILDER_GROUP);
    }

    @Override
    protected void execute(CommandContext context, Store<EntityStore> store, Ref<EntityStore> ref, PlayerRef player, World world) {
        EterniaModPlugin.get().getTravel().goToOwnPlot(player);
    }
}

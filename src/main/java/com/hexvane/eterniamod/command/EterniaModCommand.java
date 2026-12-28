package com.hexvane.eterniamod.command;

import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;

public final class EterniaModCommand extends AbstractCommandCollection {
    public EterniaModCommand() {
        super("eternia", "eterniamod_commands.commands.eternia.root.desc");
        this.setPermissionGroups("hytale:Adventurer");
        this.addAliases("e");
        this.addSubCommand(new EterniaPlotsCommand());
        this.addSubCommand(new EterniaBuildingCommand());
        this.addSubCommand(new EterniaPropCommand());
        this.addSubCommand(new EterniaPrefabCommand());
        this.addSubCommand(new EterniaSeasonCommand());
        this.addSubCommand(new EterniaPlayCommand("menu"));
        this.addSubCommand(new EterniaPlayCommand("claim"));
        this.addSubCommand(new EterniaPlayCommand("housing"));
        this.addSubCommand(new EterniaPlayCommand("quests"));
        this.addSubCommand(new EterniaPlayCommand("myplots"));
        this.addSubCommand(new EterniaPlayCommand("shopreturn"));
        this.addSubCommand(new EterniaPlayCommand("worlds"));
        this.addSubCommand(new EterniaAdminCommand());
        this.addSubCommand(new CreatorGuestCommand());
        this.addSubCommand(new CreatorCommand());
        this.addSubCommand(new CreatorCommand.Live());
        this.addSubCommand(new ModCommand());
        this.addSubCommand(new com.hexvane.eterniamod.ranks.RankCommand());
        this.addSubCommand(new HubBuildCommand("hytale:WorldEditor", com.hexvane.eterniamod.ranks.RankPermissions.BUILDER_GROUP));
        this.addSubCommand(new EterniaPartyCommand());
        this.addSubCommand(new com.hexvane.eterniamod.wildland.WildLandCommand());
        this.addSubCommand(new com.hexvane.eterniamod.boundary.BordersCommand());
        this.addSubCommand(new EterniaGuildChatCommand());
        this.addSubCommand(new com.hexvane.eterniamod.chat.EterniaChatCommand());
        this.addSubCommand(new EterniaPlaygroundCommand());
        this.addSubCommand(new com.hexvane.eterniamod.stats.StatsCommand());
        this.addSubCommand(new com.hexvane.eterniamod.tutorial.TutorialCommand());
    }
}

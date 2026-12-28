package com.hexvane.eterniamod.memories;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.MemoryService;
import com.hexvane.eterniamod.inventory.WorldInventories;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.builtin.adventure.memories.MemoriesGameplayConfig;
import com.hypixel.hytale.builtin.adventure.memories.MemoriesPlugin;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.OptionalArg;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;
import com.hypixel.hytale.server.core.universe.Universe;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** /e admin memories: look at or set how many memories one player has in one adventure world, which decides their teleporter places. */
public final class MemoryAdminCommand extends AbstractCommandCollection {
    private static final String PERMISSION="eternia.admin.memories";

    public MemoryAdminCommand() {
        super("memories","Look at or set how many memories a player has");
        setPermissionGroups();requirePermission(PERMISSION);
        addSubCommand(new Show());addSubCommand(new Set());
    }

    private abstract static class PlayerStep extends AbstractAsyncCommand {
        final RequiredArg<String> username=withRequiredArg("username","Exact Hytale username",ArgTypes.STRING);
        final OptionalArg<String> world=withOptionalArg("world","Adventure world, or the one the player is in",ArgTypes.STRING);
        PlayerStep(String name,String description){super(name,description);setPermissionGroups();requirePermission(PERMISSION);}
        abstract MemoryService.Set apply(UUID player,String set,CommandContext context);

        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            var plugin=EterniaModPlugin.get();String name=username.get(context);var services=plugin.getServices();
            return SocialUiBootstrap.supply(services,()->{
                UUID player=services.accounts().findByName(name).orElseThrow(()->new IllegalArgumentException("No player with that username has joined Eternia.")).id();
                String set=WorldInventories.adventureGroup(player,world.provided(context)?world.get(context):null);
                var result=apply(player,set,context);
                plugin.getMemories().replace(player,set,result.entries());
                String worldName=set.substring("world:".length());var loaded=Universe.get().getWorld(worldName);
                var config=loaded==null?null:MemoriesGameplayConfig.get(loaded.getGameplayConfig());
                if(config==null)return name+" has "+result.entries().size()+" memories in "+worldName+".";
                return PersonalMemories.describe(name,worldName,result.entries().size(),result.added(),config.getMemoriesAmountPerLevel());
            }).handle((text,error)->{
                if(error!=null){var cause=error.getCause()==null?error:error.getCause();context.sendMessage(Message.raw("Could not do that. "+cause.getMessage()));return null;}
                context.sendMessage(Message.raw(text));
                return null;
            });
        }
    }
    private static final class Show extends PlayerStep {
        Show(){super("show","Show how many memories and teleporters a player has in an adventure world");}
        @Override MemoryService.Set apply(UUID player,String set,CommandContext context){return EterniaModPlugin.get().getServices().memories().counted(player,set);}
    }
    private static final class Set extends PlayerStep {
        final RequiredArg<Integer> count=withRequiredArg("count","How many memories the player should have",ArgTypes.INTEGER);
        final OptionalArg<String> confirm=withOptionalArg("confirm","Type confirm to also delete memories the player recorded",ArgTypes.STRING);
        Set(){super("set","Set how many memories a player has in an adventure world");}
        @Override MemoryService.Set apply(UUID player,String set,CommandContext context) {
            boolean sure=confirm.provided(context)&&"confirm".equalsIgnoreCase(confirm.get(context));
            var result=EterniaModPlugin.get().getServices().memories().setCount(player,set,count.get(context),pool(),sure);
            EterniaModPlugin.get().getLogger().atInfo().log("%s set %s to %d memories in %s",context.sender().getUsername(),player,result.entries().size(),set);
            return result;
        }
        /** Every memory in the game, always in the same order. */
        private static List<MemoryService.Entry> pool() {
            return MemoriesPlugin.get().getAllMemories().values().stream().flatMap(java.util.Collection::stream).map(PersonalMemories::entry)
                .sorted(Comparator.comparing(MemoryService.Entry::id)).toList();
        }
    }
}

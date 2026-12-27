package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.inventory.WorldInventories;
import com.hexvane.eterniamod.inventory.WorldInventoryBook;
import com.hexvane.eterniamod.socialui.SocialUiBootstrap;
import com.hypixel.hytale.builtin.gameflags.GameFlagsResource;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.OptionalArg;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractAsyncCommand;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractCommandCollection;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractWorldCommand;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** /e admin goblins: look at and correct one player's goblin steps in one adventure world, and clear the old server wide steps once. */
public final class GoblinAdminCommand extends AbstractCommandCollection {
    public GoblinAdminCommand() {
        super("goblins","Look at or correct a player's goblin temple progress");
        setPermissionGroups();requirePermission("eternia.admin.goblins");
        addSubCommand(new Show());addSubCommand(new Set());addSubCommand(new Reset());addSubCommand(new ClearServer());
    }

    static String describe(String name,String world,Map<String,Integer> levels) {
        var out=new StringBuilder(name).append("'s goblin progress in ").append(world).append(":");
        for(String key:GoblinProgress.KEYS)out.append("\n  ").append(key).append(" = ").append(levels.getOrDefault(key,0));
        return out.toString();
    }

    private abstract static class PlayerStep extends AbstractAsyncCommand {
        final RequiredArg<String> username=withRequiredArg("username","Exact Hytale username",ArgTypes.STRING);
        final OptionalArg<String> world=withOptionalArg("world","Adventure world, or the one the player is in",ArgTypes.STRING);
        PlayerStep(String name,String description){super(name,description);setPermissionGroups();requirePermission("eternia.admin.goblins");}
        abstract Map<String,Integer> apply(UUID player,String set,CommandContext context);
        private record Done(UUID player,String set,Map<String,Integer> levels) {}
        /** The named adventure world's set, else the one the player's own things are in now. */
        private String set(UUID player,CommandContext context) {
            if(world.provided(context)) {
                String name=world.get(context);
                return EterniaModPlugin.get().getInfrastructure().world(name).filter(plan->plan.role().equals("adventure"))
                    .flatMap(plan->WorldInventoryBook.groupFor(name,java.util.Optional.of(plan.role())))
                    .orElseThrow(()->new IllegalArgumentException(name+" is not an adventure world."));
            }
            String now=WorldInventories.currentGroup(player);
            if(!now.startsWith("world:"))throw new IllegalArgumentException("Each adventure world keeps its own progress. That player is not in one now, so add --world=name.");
            return now;
        }
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            var plugin=EterniaModPlugin.get();String name=username.get(context);var services=plugin.getServices();
            return SocialUiBootstrap.supply(services,()->{
                var account=services.accounts().findByName(name).orElseThrow(()->new IllegalArgumentException("No player with that username has joined Eternia."));
                String set=set(account.id(),context);
                return new Done(account.id(),set,apply(account.id(),set,context));
            }).handle((result,error)->{
                if(error!=null){var cause=error.getCause()==null?error:error.getCause();context.sendMessage(Message.raw("Could not do that. "+cause.getMessage()));return null;}
                var ledgers=GoblinCampaign.ledgers();
                if(ledgers!=null)ledgers.remember(result.player(),result.set(),result.levels());
                context.sendMessage(Message.raw(describe(name,result.set().substring("world:".length()),result.levels())));
                return null;
            });
        }
    }
    private static final class Show extends PlayerStep {
        Show(){super("show","Show a player's goblin progress");}
        @Override Map<String,Integer> apply(UUID player,String set,CommandContext context){return EterniaModPlugin.get().getServices().goblins().levels(player,set);}
    }
    private static final class Set extends PlayerStep {
        final RequiredArg<String> step=withRequiredArg("step","Step name, such as goblin_lab_power",ArgTypes.STRING);
        final RequiredArg<Integer> level=withRequiredArg("level","Level, or 0 to remove",ArgTypes.INTEGER);
        Set(){super("set","Set one goblin step for a player");}
        @Override Map<String,Integer> apply(UUID player,String set,CommandContext context){return EterniaModPlugin.get().getServices().goblins().set(player,set,step.get(context),level.get(context));}
    }
    private static final class Reset extends PlayerStep {
        final OptionalArg<String> confirm=withOptionalArg("confirm","Type confirm to clear every step",ArgTypes.STRING);
        Reset(){super("reset","Clear a player's goblin progress in one adventure world");}
        @Override Map<String,Integer> apply(UUID player,String set,CommandContext context) {
            if(!confirm.provided(context)||!"confirm".equalsIgnoreCase(confirm.get(context)))throw new IllegalArgumentException("Add confirm to clear every goblin step for this player in that world.");
            EterniaModPlugin.get().getServices().goblins().reset(player,set);return Map.of();
        }
    }
    /** Removes the goblin steps vanilla once kept for the whole server. Nothing writes them any more. */
    private static final class ClearServer extends AbstractWorldCommand {
        final OptionalArg<String> confirm=withOptionalArg("confirm","Type confirm to clear the old shared steps",ArgTypes.STRING);
        ClearServer(){super("clearserver","Clear the old goblin steps shared by the whole server");setPermissionGroups();requirePermission("eternia.admin.goblins");}
        @Override protected void execute(CommandContext context,World world,Store<EntityStore> store) {
            var flags=GameFlagsResource.get();
            var shared=flags.snapshot().keySet().stream().filter(GoblinProgress::campaignKey).sorted().toList();
            if(!confirm.provided(context)||!"confirm".equalsIgnoreCase(confirm.get(context))){context.sendMessage(Message.raw("The server holds "+shared.size()+" old shared goblin steps: "+shared+". Add confirm to clear them."));return;}
            shared.forEach(flags::remove);GameFlagsResource.flush();
            context.sendMessage(Message.raw("Cleared "+shared.size()+" old shared goblin steps."));
        }
    }
}

package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.*;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.*;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.*;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.*;
import java.util.concurrent.*;

/** Explicit administrator tools. Reusing a grant receipt with changed input is rejected by the authority. */
public final class EterniaAdminCommand extends AbstractCommandCollection {
    public EterniaAdminCommand(){
        super("admin","Eternia administration");setPermissionGroups("hytale:WorldEditor");
        addSubCommand(new CurrencyGrantCommand(CurrencyGrantService.Currency.CROWNS));addSubCommand(new CurrencyGrantCommand(CurrencyGrantService.Currency.COINS));
        addSubCommand(new Status());addSubCommand(new Purchase());addSubCommand(new Reload());addSubCommand(new Inspect());addSubCommand(new Recover());addSubCommand(new Grant());addSubCommand(new EterniaSetupCommand());addSubCommand(new RoadTool());addSubCommand(new MapTrace());addSubCommand(new WipePlots());addSubCommand(new HubBuildCommand("hytale:WorldEditor"));addSubCommand(new TownCommand());addSubCommand(new TerraformCommand());
        com.hexvane.eterniamod.moderation.ModerationCommands.addTo(this);
        addSubCommand(new com.hexvane.eterniamod.stats.StatsAdminCommand());
        addSubCommand(new com.hexvane.eterniamod.production.StationAdminCommand());
        addSubCommand(new BossPrizeCommand());
        addSubCommand(new Give());
        addSubCommand(new NameplatePreview());
        addSubCommand(new Catalog());
        addSubCommand(new com.hexvane.eterniamod.worldborder.WorldBorderCommand());
        addSubCommand(new PlaytestCommand());
        addSubCommand(new PackPlotsCommand());
        addSubCommand(new ClaimsCommand());
        addSubCommand(new TeleporterReportsCommand());
        addSubCommand(new TeleporterMapCommand());
        addSubCommand(new FreeMovesCommand());
        addSubCommand(new ResetPlayerCommand());
        addSubCommand(new com.hexvane.eterniamod.perf.PerfCommand());
        addSubCommand(new PregenCommand());
        addSubCommand(new com.hexvane.eterniamod.goblins.GoblinAdminCommand());
        addSubCommand(new com.hexvane.eterniamod.memories.MemoryAdminCommand());
    }
    /** Opens the give screen: pick a player by name and press Give. The typed form is {@code grant}. */
    private static final class Give extends AbstractPlayerCommand {
        Give(){super("give","Give plot move credits, houses, decorations, stations and collection items to a player by name");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){GrantPage.open(ref,store,player);}
    }
    /** Stands a copy of you three blocks ahead wearing your nameplate, since nobody sees their own. */
    private static final class NameplatePreview extends AbstractPlayerCommand {
        final com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg<String> mode=withRequiredArg("sample","Type sample to see a full plate with a badge, a guild sigil and a title",ArgTypes.STRING);
        NameplatePreview(){
            super("nameplate","See your nameplate on a copy of you for one minute");setPermissionGroups("hytale:WorldEditor");
            addUsageVariant(new AbstractPlayerCommand("See your own nameplate on a copy of you for one minute"){
                @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){show(context,store,ref,player,world,false);}
            });
        }
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){
            if(!"sample".equalsIgnoreCase(mode.get(context).trim())){context.sendMessage(Message.raw("Type /e admin nameplate to see your own plate, or /e admin nameplate sample for a full example."));return;}
            show(context,store,ref,player,world,true);
        }
        private static void show(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world,boolean sample){
            var p=EterniaModPlugin.get();if(p==null)return;
            context.sendMessage(Message.raw(com.hexvane.eterniamod.nameplate.NameplateRuntime.preview(p,ref,store,world,player,sample)));
        }
    }
    /** Opens the starter and shop screen: which houses and decorations are free at the start and which are sold. */
    private static final class Catalog extends AbstractPlayerCommand {
        Catalog(){super("catalog","Choose which houses and decorations are free at the start and which are sold for Crowns");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){CatalogManagerPage.open(ref,store,player);}
    }
    /** Writes what the plot map overlay does for this player to the server log for a few minutes. */
    private static final class MapTrace extends AbstractPlayerCommand {
        MapTrace(){super("maptrace","Log what the plot outlines on your map are doing, for 3 minutes");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){
            boolean on=com.hexvane.eterniamod.hexmap.HexMapOverlayService.toggleTrace(player.getUuid());
            context.sendMessage(Message.raw(on?"Map trace is on for 3 minutes. Open your map, wait for the outlines to go wrong, then send the server log lines that start with Map trace.":"Map trace is off."));
        }
    }
    private static final class RoadTool extends AbstractPlayerCommand {
        RoadTool(){super("roadtool","Get the held spline Road Designer");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){com.hexvane.eterniamod.pathtool.SplineRoadTool.give(ref,store,player);}
    }
    /** Test worlds: packs what stands on every plot, puts the ground back, then removes the plots so the plot shape can change. */
    private static final class WipePlots extends AbstractPlayerCommand {
        WipePlots(){super("wipeplots","Remove every plot in this world (test worlds only)");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){
            var p=EterniaModPlugin.get();if(p==null)return;
            player.sendMessage(Message.raw("Clearing every plot in "+world.getName()+"..."));
            com.hexvane.eterniamod.housing.PlotWipe.wipe(p,world).whenComplete((done,failure)->{
                if(failure!=null){p.getLogger().atWarning().withCause(failure).log("Wipe of %s did not finish",world.getName());player.sendMessage(Message.raw("The wipe stopped partway: "+failure.getMessage()+". Run it again to finish."));return;}
                player.sendMessage(Message.raw("Removed "+done.plots()+" plot(s) from "+world.getName()+". Packed "+done.packed()+" placed thing(s) back to their owners and restored the ground of "+done.grounds()+" plot(s). You can now change its plot shape."));
                for(var problem:done.problems().stream().limit(5).toList())player.sendMessage(Message.raw(problem));
            });
        }
    }
    private static final class Status extends CommandBase {
        Status(){super("status","Show configured systems and pending recovery");}
        protected void executeSync(CommandContext context){var p=EterniaModPlugin.get();
            context.sendMessage(Message.raw("Eternia · "+(p.getRuntimeConfig().local()?"local":"production")+" · "+p.getInfrastructure().worlds().size()+" configured worlds · "+p.getBuildingCatalog().asMap().size()+" houses · "+p.getPropCatalog().asMap().size()+" props"));
            for(var op:p.getServices().journal().unfinished())context.sendMessage(Message.raw(op.id()+" · "+op.kind()+" · "+op.state()+" · "+op.owner().key()));
        }
    }
    /** Shows what happened to one Tebex transaction. Storage work runs on the content grant worker, never the calling thread. */
    private static final class Purchase extends AbstractAsyncCommand {
        final RequiredArg<String> transaction=withRequiredArg("transaction","Tebex transaction ID, such as tbx-...",ArgTypes.STRING);
        Purchase(){super("purchase","Show what happened to a Tebex purchase");}
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context){
            var services=EterniaModPlugin.get().getServices();String id=transaction.get(context).trim();
            try{
                CompletableFuture.supplyAsync(()->services.commerceIngress().trace(id),AdminContentGrants.WORKER.get()).whenComplete((lines,error)->{
                    if(error==null){context.sendMessage(Message.raw("Tebex "+id+":"));lines.forEach(line->context.sendMessage(Message.raw(line)));}
                    else context.sendMessage(Message.raw("Could not read that purchase: "+(error instanceof CompletionException&&error.getCause()!=null?error.getCause():error).getMessage()));
                });
            }catch(RejectedExecutionException busy){context.sendMessage(Message.raw("Storage is busy. Try again in a moment."));}
            return CompletableFuture.completedFuture(null);
        }
    }
    private static final class Reload extends CommandBase {
        Reload(){super("reload-infrastructure","Reload authored road, portal and world roles");}
        protected void executeSync(CommandContext context){try{
            EterniaModPlugin.get().getInfrastructure().load();
            com.hexvane.eterniamod.customization.HousingWorldPolicy.refreshAll().whenComplete((unused,failure)->{
                if(failure==null)context.sendMessage(Message.raw("World infrastructure and housing policies reloaded. Content and payment revisions require a restart."));
                else context.sendMessage(Message.raw("Infrastructure reloaded, but a housing world policy needs administrator attention: "+failure.getMessage()));
            });
        }catch(Exception failure){context.sendMessage(Message.raw("Infrastructure was not replaced: "+failure.getMessage()));}}
    }
    private static final class Inspect extends CommandBase {
        final RequiredArg<String> operation=withRequiredArg("operation","Housing operation UUID",ArgTypes.STRING);
        Inspect(){super("inspect-recovery","Verify and inspect a housing recovery snapshot");}
        protected void executeSync(CommandContext context){try{context.sendMessage(Message.raw(EterniaModPlugin.get().getRelocation().inspect(UUID.fromString(operation.get(context))).toString()));}catch(RuntimeException failure){context.sendMessage(Message.raw("Inspection failed: "+failure.getMessage()));}}
    }
    private static final class Recover extends AbstractPlayerCommand {
        final RequiredArg<String> operation=withRequiredArg("operation","Inspected housing operation UUID",ArgTypes.STRING);
        Recover(){super("restore-source","Restore an interrupted pack to its verified original location in this world");}
        protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){
            try{var p=EterniaModPlugin.get();var id=UUID.fromString(operation.get(context));var op=p.getServices().journal().find(id).orElseThrow();
                com.hexvane.eterniamod.ui.ChoicePage.open(ref,store,player,"Recover original plot?","Restore the inspected source snapshot for "+op.owner().key()+". Unexpected world edits will retain the recovery lock.",List.of(
                    new com.hexvane.eterniamod.ui.ChoicePage.Choice(id.toString(),"Confirm",(r,s)->{
                        if(op.kind().startsWith("CUSTOMIZE_")){
                            try{com.hexvane.eterniamod.customization.CustomizationBootstrap.service().rollback(s.getExternalData().getWorld(),id);player.sendMessage(Message.raw("Customization restored to its verified previous state."));}
                            catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
                        }else{
                            var home=s.getExternalData().getWorld();
                            CompletableFuture.runAsync(()->p.getRelocation().recoverPackToSource(home,op.owner(),id),AdminContentGrants.WORKER.get()).whenComplete((done,failure)->
                                player.sendMessage(Message.raw(failure==null?"Original plot restored and its move credit released.":"Recovery did not finish: "+(failure.getCause()==null?failure:failure.getCause()).getMessage())));
                        }
                    })));
            }catch(RuntimeException failure){context.sendMessage(Message.raw("Recovery could not start: "+failure.getMessage()));}
        }
    }
    private static final class Grant extends AbstractAsyncCommand {
        final RequiredArg<String> owner=withRequiredArg("owner","PLAYER:uuid or GUILD:uuid",ArgTypes.STRING);
        final RequiredArg<String> content=withRequiredArg("content","Namespaced content ID",ArgTypes.STRING);
        final RequiredArg<String> kind=withRequiredArg("kind","UNLOCK, CAPABILITY or QUANTITY",ArgTypes.STRING);
        final RequiredArg<Integer> quantity=withRequiredArg("quantity","Quantity",ArgTypes.INTEGER);
        final RequiredArg<String> receipt=withRequiredArg("receipt","Unique support or testing receipt",ArgTypes.STRING);
        Grant(){super("grant","Record an audited content grant");}
        @Override protected CompletableFuture<Void> executeAsync(CommandContext context) {
            var plugin = EterniaModPlugin.get();
            var services = plugin.getServices();
            String administrator = context.sender().getUsername();
            String reference = receipt.get(context);
            try {
                var request = new OwnershipService.GrantRequest("admin:" + reference, Owner.parse(owner.get(context)),
                    content.get(context), OwnershipService.Kind.valueOf(kind.get(context)), quantity.get(context), null);
                return AdminContentGrants.submit(AdminContentGrants.WORKER.get(), services, request).handle((grant, error) -> {
                    if (error == null) {
                        plugin.getLogger().atInfo().log("Administrator %s recorded content grant receipt %s for %s", administrator, reference, grant.owner().key());
                        context.sendMessage(Message.raw("Content grant recorded."));
                    } else {
                        Throwable cause = error instanceof CompletionException ? error.getCause() : error;
                        if (cause instanceof DomainException domain && domain.code() != DomainException.Code.STORAGE_UNAVAILABLE)
                            context.sendMessage(Message.raw("Grant rejected: " + cause.getMessage()));
                        else {
                            plugin.getLogger().atWarning().withCause(cause).log("Could not confirm content grant %s", reference);
                            context.sendMessage(Message.raw("Grant could not be confirmed. Retry with the same receipt."));
                        }
                    }
                    return null;
                });
            } catch (RejectedExecutionException busy) {
                context.sendMessage(Message.raw("Grants are busy. Retry with the same receipt."));
            } catch (IllegalArgumentException | DomainException invalid) {
                context.sendMessage(Message.raw("Grant rejected: " + invalid.getMessage()));
            }
            return CompletableFuture.completedFuture(null);
        }
    }
}

package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.town.TownRoadNetwork;
import com.hexvane.eterniamod.ui.ChoicePage;
import java.util.List;
import com.hexvane.eterniamod.housing.HousingInfrastructure;
import com.hexvane.eterniamod.setup.*;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractPlayerCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

/** Infrastructure edits use reviewed drafts; spawning switches apply immediately on the world thread. */
public final class EterniaSetupCommand extends AbstractPlayerCommand {
    public EterniaSetupCommand() {
        super("setup","Set up this world's housing, roads, portals and Hub services in game");setPermissionGroups("hytale:WorldEditor");
        for(String name:new String[]{"world","arrival","firstjoin","newcomer","corner","road","portal","remove","list","show","confirm","lattice"})addSubCommand(new Action(name));
        addSubCommand(new Spawns());addSubCommand(new Lands());addSubCommand(new Forget());addSubCommand(new Platform());
    }
    @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world) {
        try{InfrastructureSetup.open(EterniaModPlugin.get(),ref,store,player);}catch(RuntimeException failure){context.sendMessage(Message.raw(failure.getMessage()));}
    }
    private static final class Spawns extends AbstractPlayerCommand {
        private final RequiredArg<String> mode=withRequiredArg("mode","on, off or status",ArgTypes.STRING);
        Spawns(){super("spawns","Turn natural spawning and goblin breaches on or off in the Hub");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world) {
            try {
                SetupAccess.require(player.getUuid());
                context.sendMessage(Message.raw(HubNaturalSpawns.configure(EterniaModPlugin.get().getInfrastructure().world(world.getName()).orElse(null),world,mode.get(context))));
            }catch(RuntimeException failure){context.sendMessage(Message.raw(failure.getMessage()));}
        }
    }
    private static final class Lands extends AbstractPlayerCommand {
        private final RequiredArg<String> name=withRequiredArg("name","Name of the new world",ArgTypes.STRING);
        Lands(){super("lands","Create a new housing world of rolling plains with mountains and seas");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world) {
            try {
                SetupAccess.require(player.getUuid());String worldName=name.get(context);
                context.sendMessage(Message.raw("Creating "+worldName+". This can take a moment."));
                com.hexvane.eterniamod.housing.HousingLandsWorld.create(worldName).whenComplete((created,failure)->player.sendMessage(Message.raw(failure==null
                    ?created.getName()+" is ready. Travel there, then run /e admin setup world housing to open it for homes."
                    :"Could not create "+worldName+": "+java.util.Objects.requireNonNullElse(failure.getMessage(),"unknown error"))));
            }catch(RuntimeException failure){context.sendMessage(Message.raw(failure.getMessage()));}
        }
    }
    private static final class Forget extends AbstractPlayerCommand {
        private final RequiredArg<String> name=withRequiredArg("world","Name of the world whose old records to clear",ArgTypes.STRING);
        Forget(){super("forget","Clear every old record a deleted world left behind, so it can be set up again from nothing");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world) {
            try{WorldForget.open(EterniaModPlugin.get(),ref,store,player,name.get(context));}catch(RuntimeException failure){context.sendMessage(Message.raw(failure.getMessage()));}
        }
    }
    /** Builds a named portal platform where you stand in an adventure world, after you confirm. */
    private static final class Platform extends AbstractPlayerCommand {
        private final RequiredArg<String> name=withRequiredArg("name","The name other portals in this world list it by",ArgTypes.GREEDY_STRING);
        Platform(){super("platform","Build a portal platform where you stand in an adventure world");setPermissionGroups("hytale:WorldEditor");}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world) {
            try {
                SetupAccess.require(player.getUuid());
                var transform=store.getComponent(ref,com.hypixel.hytale.server.core.modules.entity.component.TransformComponent.getComponentType());
                if(transform==null){context.sendMessage(Message.raw("Your position is unavailable."));return;}
                var p=transform.getPosition();var plugin=EterniaModPlugin.get();
                TownRoadNetwork.previewPlatform(plugin,world,player.getUuid(),(int)Math.floor(p.x),(int)Math.floor(p.z),name.get(context),player).whenComplete((plan,failure)->world.execute(()->{
                    if(failure!=null){player.sendMessage(Message.raw("A platform cannot go here: "+reason(failure)));return;}
                    if(!ref.isValid())return;
                    ChoicePage.open(ref,store,player,"Build "+plan.name()+" here?",plan.summary(),List.of(new ChoicePage.Choice("Build the platform and its portal","Build",(r,s)->{
                        try{
                            SetupAccess.require(player.getUuid());TownRoadNetwork.buildPlatform(plugin,world,plan,player);
                            var component=s.getComponent(r,com.hypixel.hytale.server.core.entity.entities.Player.getComponentType());
                            if(component!=null)component.getPageManager().setPage(r,s,com.hypixel.hytale.protocol.packets.interface_.Page.None);
                            player.sendMessage(Message.raw("Building "+plan.name()+". Stay here until it is ready."));
                        }catch(RuntimeException e){player.sendMessage(Message.raw(reason(e)));}
                    })));
                }));
            }catch(RuntimeException failure){context.sendMessage(Message.raw(reason(failure)));}
        }
        private static String reason(Throwable e){while(e.getCause()!=null&&(e instanceof java.util.concurrent.CompletionException||e.getMessage()==null))e=e.getCause();return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    }
    private static final class Action extends AbstractPlayerCommand {
        private final String action;private final RequiredArg<String> value;
        Action(String name){super(name,"Eternia setup "+name);action=name;setPermissionGroups("hytale:WorldEditor");value=switch(name){case "world"->withRequiredArg("role","hub-housing, hub, housing or adventure",ArgTypes.STRING);case "corner"->withRequiredArg("number","1 or 2 at the current player position",ArgTypes.STRING);case "road","portal","remove"->withRequiredArg("name","Stable lowercase area name",ArgTypes.STRING);case "lattice"->withRequiredArg("mode","show, here, origin, size, hex or rect",ArgTypes.STRING);default->null;};}
        @Override protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world) {
            try{
                SetupAccess.require(player.getUuid());var plugin=EterniaModPlugin.get();
                switch(action){
                    case "world"->InfrastructureSetup.role(plugin,ref,store,player,value.get(context));
                    case "arrival"->InfrastructureSetup.arrival(plugin,ref,store,player);
                    case "firstjoin"->InfrastructureSetup.joinSpot(plugin,ref,store,player,com.hexvane.eterniamod.runtime.JoinSpawns.Kind.FIRST_JOIN);
                    case "newcomer"->InfrastructureSetup.joinSpot(plugin,ref,store,player,com.hexvane.eterniamod.runtime.JoinSpawns.Kind.NEWCOMER);
                    case "corner"->InfrastructureSetup.corner(ref,store,player,Integer.parseInt(value.get(context)));
                    case "road"->InfrastructureSetup.area(plugin,ref,store,player,HousingInfrastructure.AreaKind.ROAD,value.get(context));
                    case "portal"->InfrastructureSetup.area(plugin,ref,store,player,HousingInfrastructure.AreaKind.PORTAL,value.get(context));
                    case "remove"->InfrastructureSetup.remove(plugin,ref,store,player,value.get(context));
                    case "list"->InfrastructureSetup.list(plugin,ref,store,player);
                    case "show"->InfrastructureSetup.show(ref,store,player);
                    case "confirm"->InfrastructureSetup.confirm(plugin,ref,store,player);
                    case "lattice"->LatticeSetup.run(plugin,ref,store,player,value.get(context));
                    default->throw new IllegalArgumentException("Unknown setup command");
                }
            }catch(RuntimeException failure){context.sendMessage(Message.raw(failure.getMessage()));}
        }
    }
}

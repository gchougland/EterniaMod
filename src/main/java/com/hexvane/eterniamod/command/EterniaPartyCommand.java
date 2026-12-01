package com.hexvane.eterniamod.command;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.*;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.*;
import com.hypixel.hytale.server.core.universe.*;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

public final class EterniaPartyCommand extends AbstractCommandCollection {
    public EterniaPartyCommand(){super("party","Create and manage an activity party");setPermissionGroups("hytale:Adventurer");for(String action:new String[]{"create","list","invite","accept","decline","leave","kick","promote","disband"})addSubCommand(new Action(action));}
    private static final class Action extends AbstractPlayerCommand {
        private final String action;private final RequiredArg<String> name;
        Action(String action){super(action,"Party "+action);this.action=action;name=java.util.Set.of("invite","accept","decline","kick","promote").contains(action)?withRequiredArg("player","Player name",ArgTypes.STRING):null;}
        protected void execute(CommandContext context,Store<EntityStore> store,Ref<EntityStore> ref,PlayerRef player,World world){
            try{var services=EterniaModPlugin.get().getServices();var parties=services.parties();var target=name==null?null:services.accounts().findByName(name.get(context)).orElseThrow(()->new IllegalArgumentException("Player has not joined Eternia"));
                java.util.function.Consumer<String> reply=text->player.sendMessage(Message.raw(text));
                switch(action){
                    case "create"->com.hexvane.eterniamod.party.PartyActions.create(player).thenAccept(reply);
                    case "invite"->com.hexvane.eterniamod.party.PartyActions.invite(player,target.id()).thenAccept(reply);
                    case "accept"->com.hexvane.eterniamod.party.PartyActions.acceptFrom(player,target.id()).thenAccept(reply);
                    case "decline"->com.hexvane.eterniamod.party.PartyActions.declineFrom(player,target.id()).thenAccept(reply);
                    case "leave"->com.hexvane.eterniamod.party.PartyActions.leave(player).thenAccept(reply);
                    case "kick"->com.hexvane.eterniamod.party.PartyActions.kick(player,target.id()).thenAccept(reply);
                    case "promote"->com.hexvane.eterniamod.party.PartyActions.promote(player,target.id()).thenAccept(reply);
                    case "disband"->com.hexvane.eterniamod.party.PartyActions.disband(player).thenAccept(reply);
                    default->{var party=parties.find(player.getUuid()).orElseThrow(()->new IllegalArgumentException("You have no party. Use /e party create."));var names=services.accounts().findAll(party.members());for(var id:party.members()){String label=names.containsKey(id)?names.get(id).displayName():id.toString();player.sendMessage(Message.raw(label+(id.equals(party.leader())?" · Leader":"")+(Universe.get().getPlayer(id)==null?" · Offline":" · Online")));}}
                }
            }catch(RuntimeException failure){player.sendMessage(Message.raw(failure.getMessage()==null?"Party action could not finish.":failure.getMessage()));}
        }
    }
}


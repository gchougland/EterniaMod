package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.inventory.WorldInventories;
import com.hypixel.hytale.builtin.instances.InstancesPlugin;
import com.hypixel.hytale.builtin.instances.config.InstanceWorldConfig;
import com.hypixel.hytale.codec.ExtraInfo;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.math.vector.Transform;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.WaitForDataFrom;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.modules.entity.teleport.PendingTeleport;
import com.hypixel.hytale.server.core.modules.entity.teleport.Teleport;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.WorldConfig;
import java.util.UUID;
import org.bson.BsonString;

/**
 * The Forgotten Temple portal. Each party has its own temple: a party member walks into the copy another member has
 * open, preferring the leader's, and otherwise opens a copy of their own, which then shows their progress. A player
 * outside any party always has their own. Strangers never share a copy.
 */
public final class TempleEntry extends SimpleInstantInteraction {
    public static final String TYPE="EterniaTempleEntry";
    public static final BuilderCodec<TempleEntry> CODEC=BuilderCodec.builder(TempleEntry.class,TempleEntry::new,SimpleInstantInteraction.CODEC)
        .documentation("Sends the player into their party's own Forgotten Temple, opening it when needed.").build();

    @Override public WaitForDataFrom getWaitForDataFrom(){return WaitForDataFrom.Server;}

    @Override protected void firstRun(InteractionType type,InteractionContext context,CooldownHandler cooldownHandler) {
        var buffer=context.getCommandBuffer();if(buffer==null)return;
        var ref=context.getEntity();
        if(buffer.getComponent(ref,DeathComponent.getComponentType())!=null)return;
        var player=buffer.getComponent(ref,Player.getComponentType());
        if(player==null||player.isWaitingForClientReady())return;
        var archetype=buffer.getArchetype(ref);
        if(archetype.contains(Teleport.getComponentType())||archetype.contains(PendingTeleport.getComponentType()))return;
        var uuid=buffer.getComponent(ref,UUIDComponent.getComponentType());var playerRef=buffer.getComponent(ref,PlayerRef.getComponentType());
        var ledgers=GoblinCampaign.ledgers();
        if(uuid==null||playerRef==null||ledgers==null)return;
        UUID me=uuid.getUuid();
        var party=GoblinCampaign.partyNow(me);
        // The adventure world the player's own things are in: each world has its own temples and progress.
        String set=WorldInventories.currentGroup(me);
        UUID host=TempleCopies.chooseHost(me,party,id->TempleCopies.busy(id,set));
        String name=TempleCopies.worldName(host,set);
        var open=TempleCopies.of(host,set);var opening=open==null?TempleCopies.opening(name):null;
        var transform=buffer.getComponent(ref,TransformComponent.getComponentType());if(transform==null)return;
        var returnPoint=new Transform(transform.getTransform());
        if(open!=null){InstancesPlugin.teleportPlayerToInstance(ref,buffer,open,returnPoint);return;}
        if(opening!=null){InstancesPlugin.teleportPlayerToLoadingInstance(ref,buffer,opening,returnPoint);return;}
        if(TempleCopies.count()>=TempleCopies.CAP){playerRef.sendMessage(Message.raw("The temple is full of adventurers right now. Try again in a little while."));context.getState().state=InteractionState.Failed;return;}
        if(!ledgers.known(host,set)){playerRef.sendMessage(Message.raw("The temple is getting ready for you. Step in again in a moment."));context.getState().state=InteractionState.Failed;return;}
        var world=buffer.getExternalData().getWorld();
        var spawning=InstancesPlugin.get().spawnInstance(TempleCopies.INSTANCE,name,world,returnPoint,config->keyTo(config,name));
        TempleCopies.opening(name,spawning);
        InstancesPlugin.teleportPlayerToLoadingInstance(ref,buffer,spawning,returnPoint);
    }

    /**
     * Gives a copy its own instance key, its world name, so a player returning to it after it closed reopens this
     * party's temple rather than vanilla's one shared copy, and portals inside it only remember their own links.
     */
    static void keyTo(WorldConfig config,String key) {
        var instance=InstanceWorldConfig.get(config);
        if(instance==null||key.equals(instance.getInstanceKey()))return;
        var saved=InstanceWorldConfig.CODEC.encode(instance,new ExtraInfo());
        saved.put("InstanceKey",new BsonString(key));
        config.getPluginConfig().put(InstanceWorldConfig.class,InstanceWorldConfig.CODEC.decode(saved,new ExtraInfo()));
        config.markChanged();
    }
}

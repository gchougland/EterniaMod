package com.hexvane.eterniamod.customization;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.codec.*;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;

public final class EterniaHousingTool extends SimpleInstantInteraction {
    public static final BuilderCodec<EterniaHousingTool> CODEC=BuilderCodec.builder(EterniaHousingTool.class,EterniaHousingTool::new,SimpleInstantInteraction.CODEC)
        .append(new KeyedCodec<>("Route",Codec.STRING),(tool,value)->tool.route=value,tool->tool.route).add().build();
    private String route="CLAIM";
    @Override protected void firstRun(InteractionType type,InteractionContext context,CooldownHandler cooldown){
        var commands=context.getCommandBuffer();if(commands==null)return;var ref=context.getEntity();var player=commands.getComponent(ref,PlayerRef.getComponentType());if(player==null)return;
        if(route.equals("BRUSH_FINISH")) { commands.getStore().getExternalData().getWorld().execute(()->GroundBrush.finishFor(player)); return; }
        var target=context.getTargetBlock();var position=target==null?null:new org.joml.Vector3i(target.x,target.y,target.z);
        var store=commands.getStore();String destination=route;store.getExternalData().getWorld().execute(()->{if(!ref.isValid())return;var plugin=EterniaModPlugin.get();if(QuickAccessBlocks.handles(destination)){if(type==InteractionType.Use)QuickAccessBlocks.open(plugin,ref,store,player,destination);return;}if(destination.equals("CLAIM"))com.hexvane.eterniamod.claimmap.ClaimMapRoutes.claim(plugin,ref,store,player);else if(destination.equals("LEDGER"))CustomizationTools.ledger(plugin,ref,store,player);else if(destination.equals("WORLDS"))plugin.getMenuActions().perform(com.hexvane.eterniamod.socialui.SocialUiActions.Action.WORLD_SELECT,ref,store,player);else if(destination.equals("HOME")&&type==InteractionType.Use)plugin.getTravel().returnHome(player);else if(destination.equals("GUILD_WAYGATE")&&type==InteractionType.Use)com.hexvane.eterniamod.runtime.GuildWaygate.open(plugin,ref,store,player,position);});
    }
}

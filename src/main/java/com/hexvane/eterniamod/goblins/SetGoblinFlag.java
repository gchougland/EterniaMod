package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.validation.Validators;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.WaitForDataFrom;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;

/** Records a goblin campaign step for the party in a temple copy. Elsewhere it does nothing. */
public final class SetGoblinFlag extends SimpleInstantInteraction {
    public static final BuilderCodec<SetGoblinFlag> CODEC=BuilderCodec.builder(SetGoblinFlag.class,SetGoblinFlag::new,SimpleInstantInteraction.CODEC)
        .documentation("Gives the party in this temple a goblin campaign step, for each member it is the next step for.")
        .appendInherited(new KeyedCodec<>("Key",Codec.STRING),(o,v)->o.key=v,o->o.key,(o,p)->o.key=p.key).addValidator(Validators.nonNull()).add()
        .appendInherited(new KeyedCodec<>("Value",Codec.INTEGER),(o,v)->o.value=v,o->Integer.valueOf(o.value),(o,p)->o.value=p.value).add()
        .build();
    private String key;private int value=1;

    @Override protected void firstRun(InteractionType type,InteractionContext context,CooldownHandler cooldownHandler) {
        var buffer=context.getCommandBuffer();
        if(buffer!=null) {
            var uuid=buffer.getComponent(context.getEntity(),UUIDComponent.getComponentType());
            GoblinCampaign.credit(buffer.getExternalData().getWorld(),uuid==null?null:uuid.getUuid(),key,value);
        }
        context.getState().state=InteractionState.Finished;
    }
    @Override public WaitForDataFrom getWaitForDataFrom(){return WaitForDataFrom.Server;}
}

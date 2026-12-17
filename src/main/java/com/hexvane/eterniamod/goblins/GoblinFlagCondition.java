package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.validation.Validators;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.WaitForDataFrom;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.SimpleInstantInteraction;

/** Vanilla's GameFlagCondition, reading the temple host's own steps inside a temple copy. */
public final class GoblinFlagCondition extends SimpleInstantInteraction {
    public static final BuilderCodec<GoblinFlagCondition> CODEC=BuilderCodec.builder(GoblinFlagCondition.class,GoblinFlagCondition::new,SimpleInstantInteraction.CODEC)
        .documentation("Succeeds while a goblin campaign step is at least (or exactly) the given level, for this temple's host.")
        .appendInherited(new KeyedCodec<>("Key",Codec.STRING),(o,v)->o.key=v,o->o.key,(o,p)->o.key=p.key).addValidator(Validators.nonNull()).add()
        .appendInherited(new KeyedCodec<>("Level",Codec.INTEGER),(o,v)->o.level=v,o->Integer.valueOf(o.level),(o,p)->o.level=p.level).add()
        .appendInherited(new KeyedCodec<>("Exact",Codec.BOOLEAN),(o,v)->o.exact=v,o->Boolean.valueOf(o.exact),(o,p)->o.exact=p.exact).add()
        .build();
    private String key;private int level=1;private boolean exact;

    @Override protected void firstRun(InteractionType type,InteractionContext context,CooldownHandler cooldownHandler) {
        var buffer=context.getCommandBuffer();
        var world=buffer==null?null:buffer.getExternalData().getWorld();
        // While a temple's host is still loading nothing is known yet: do nothing rather than guess.
        if(world==null||!GoblinCampaign.ready(world)){context.getState().state=InteractionState.Failed;return;}
        int value=GoblinCampaign.level(world,key);
        boolean passes=exact?value==level:value>=level;
        context.getState().state=passes?InteractionState.Finished:InteractionState.Failed;
    }
    @Override public WaitForDataFrom getWaitForDataFrom(){return WaitForDataFrom.Server;}
}

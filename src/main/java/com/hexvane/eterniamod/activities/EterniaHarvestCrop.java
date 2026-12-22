package com.hexvane.eterniamod.activities;

import com.hypixel.hytale.builtin.adventure.farming.FarmingUtil;
import com.hypixel.hytale.builtin.adventure.farming.interactions.HarvestCropInteraction;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.protocol.*;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3i;

/** Credits native crop and sickle harvests only after a successful, observable crop transition. */
public final class EterniaHarvestCrop extends HarvestCropInteraction {
    public static final BuilderCodec<EterniaHarvestCrop> CODEC=BuilderCodec.builder(EterniaHarvestCrop.class,EterniaHarvestCrop::new,HarvestCropInteraction.CODEC).build();
    public EterniaHarvestCrop(){}
    @Override protected void interactWithBlock(World world,CommandBuffer<EntityStore> buffer,InteractionType type,InteractionContext context,ItemStack item,com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid grid,Vector3i position,CooldownHandler cooldown){
        if(!grid.isMainChunkGrid()){context.getState().state=com.hypixel.hytale.protocol.InteractionState.Failed;return;}
        if(requireNotBroken&&item!=null&&item.isBroken()){context.getState().state=InteractionState.Failed;return;}
        var player=buffer.getComponent(context.getEntity(),PlayerRef.getComponentType());
        var entity=buffer.getComponent(context.getEntity(),Player.getComponentType());
        var actor=player!=null && entity!=null && entity.getGameMode()==GameMode.Adventure ? player.getUuid() : null;
        if(!harvest(world,buffer,context.getEntity(),position,actor)) context.getState().state=InteractionState.Failed;
    }

    static boolean harvest(World world,com.hypixel.hytale.component.ComponentAccessor<EntityStore> entities,
                           com.hypixel.hytale.component.Ref<EntityStore> harvester,Vector3i position,java.util.UUID actor) {
        var block=ActivityBootstrap.blockType(world,position);
        // Native success covers both crops removed at harvest and plants that reset to regrow.
        if(!FarmingUtil.harvest(world.getChunkStore().getStore(),entities,harvester,position)) return false;
        var bootstrap=ActivityBootstrap.active();
        if(bootstrap==null || block==null || actor==null) return true;
        // The trap grows its catch like a crop, and only a full trap has anything to harvest.
        if(ActivityXp.isFishTrap(block.getId())) bootstrap.emptiedFishTrap(world,position,actor);
        else bootstrap.harvested(world,actor,position,block.getId(),java.util.UUID.randomUUID().toString());
        return true;
    }
}

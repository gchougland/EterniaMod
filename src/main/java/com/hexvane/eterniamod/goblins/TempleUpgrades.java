package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.builtin.augmentblocks.AugmentBlock;
import com.hypixel.hytale.builtin.augmentblocks.AugmentBlocksUtils;
import com.hypixel.hytale.builtin.augmentblocks.AugmentUpgrades;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockComponentSection;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Arrays;

/**
 * Vanilla's augment upgrade transaction, step for step, except where the step is recorded: in a temple copy it goes
 * to the party's own ledgers, and nothing ever raises the server's flags.
 */
public final class TempleUpgrades {
    private TempleUpgrades(){}

    public static AugmentUpgrades.Result tryUpgrade(Ref<EntityStore> ref,Store<EntityStore> store,Ref<ChunkStore> blockRef,AugmentBlock block) {
        var chunkStore=blockRef.getStore();var world=store.getExternalData().getWorld();
        int level=block.getCurrentLevel();var next=block.getLevel(level+1);
        if(next==null)return AugmentUpgrades.Result.FullyUpgraded;
        if(!AugmentUpgrades.requirementsMet(blockRef,block,next))return AugmentUpgrades.Result.RequirementsNotMet;
        var pos=AugmentBlocksUtils.worldPos(chunkStore,blockRef);
        if(pos==null)return AugmentUpgrades.Result.Invalid;
        if(next.getReplaceBlock()!=null&&!AugmentBlocksUtils.canReplaceBlock(world,pos,next.getReplaceBlock()))return AugmentUpgrades.Result.Invalid;
        var cost=next.getCost();
        if(cost.length>0) {
            var inventory=InventoryComponent.getCombined(store,ref,InventoryComponent.HOTBAR_FIRST);
            if(!inventory.removeMaterials(Arrays.asList(cost),true,true,true).succeeded())return AugmentUpgrades.Result.MissingMaterials;
        }
        var uuid=store.getComponent(ref,UUIDComponent.getComponentType());
        var actor=uuid==null?null:uuid.getUuid();
        if(next.getReplaceBlock()!=null) {
            AugmentBlocksUtils.replaceBlock(world,chunkStore,blockRef,next.getReplaceBlock());
            record(world,actor,block,level+1);
            return AugmentUpgrades.Result.Replaced;
        }
        block.setCurrentLevel(level+1);
        markNeedsSaving(chunkStore,blockRef);
        if(next.getState()!=null)AugmentBlocksUtils.applyState(world,chunkStore,blockRef,next.getState());
        record(world,actor,block,level+1);
        return AugmentUpgrades.Result.Upgraded;
    }

    private static void record(com.hypixel.hytale.server.core.universe.world.World world,java.util.UUID actor,AugmentBlock block,int reachedLevel) {
        if(block.getProgressionKey()==null)return;
        GoblinCampaign.credit(world,actor,block.getProgressionKey(),block.getProgressionLevelOffset()+reachedLevel);
    }

    private static void markNeedsSaving(Store<ChunkStore> chunkStore,Ref<ChunkStore> blockRef) {
        var info=chunkStore.getComponent(blockRef,BlockModule.BlockStateInfo.getComponentType());if(info==null)return;
        var section=chunkStore.getComponent(info.getSectionRef(),BlockComponentSection.getComponentType());
        if(section!=null)section.markNeedsSaving();
    }
}

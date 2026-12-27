package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.builtin.augmentblocks.AugmentBlock;
import com.hypixel.hytale.builtin.augmentblocks.AugmentBlocksUtils;
import com.hypixel.hytale.builtin.crafting.component.BenchBlock;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.RefSystem;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * Restores a temple copy's lab from its host's own steps as its blocks load, in place of vanilla's restore from the
 * server's flags. Follows vanilla's rules: levels in order, a replacing level swaps the block and the new block takes
 * the rest, steps past the augment levels are the bench's tier. A host still loading is restored once loaded.
 */
public final class TempleRestoreSystem extends RefSystem<ChunkStore> {
    private static final int MAX_REPLACEMENT_DEPTH=8;
    private final GoblinLedgers ledgers;
    public TempleRestoreSystem(GoblinLedgers ledgers){this.ledgers=ledgers;}

    @Override public Query<ChunkStore> getQuery(){return Query.and(AugmentBlock.getComponentType(),BlockModule.BlockStateInfo.getComponentType());}

    @Override public void onEntityAdded(Ref<ChunkStore> ref,AddReason reason,Store<ChunkStore> store,CommandBuffer<ChunkStore> commands) {
        if(reason!=AddReason.LOAD)return;
        World world=store.getExternalData().getWorld();var copy=TempleCopies.copy(world);if(copy==null)return;
        var block=commands.getComponent(ref,AugmentBlock.getComponentType());
        if(block==null||block.getProgressionKey()==null)return;
        ledgers.ensure(copy.host(),copy.set()).thenAccept(levels->world.execute(()->restore(world,store,ref,levels,0)));
    }
    @Override public void onEntityRemove(Ref<ChunkStore> ref,RemoveReason reason,Store<ChunkStore> store,CommandBuffer<ChunkStore> commands){}

    static void restore(World world,Store<ChunkStore> store,Ref<ChunkStore> ref,Map<String,Integer> levels,int depth) {
        if(depth>MAX_REPLACEMENT_DEPTH||!ref.isValid())return;
        var block=store.getComponent(ref,AugmentBlock.getComponentType());
        if(block==null||block.getProgressionKey()==null)return;
        int effective=levels.getOrDefault(block.getProgressionKey(),0)-block.getProgressionLevelOffset();
        if(effective<=0)return;
        int target=Math.min(effective,block.getMaxLevel());
        for(int level=block.getCurrentLevel()+1;level<=target;level++) {
            var upgrade=block.getLevel(level);
            if(upgrade==null)return;
            if(upgrade.getReplaceBlock()==null)continue;
            applyLevels(world,store,ref,block,level-1);
            var pos=AugmentBlocksUtils.worldPos(store,ref);
            AugmentBlocksUtils.replaceBlock(world,store,ref,upgrade.getReplaceBlock());
            if(pos!=null){var replacement=BlockModule.getBlockEntity(world,pos.x,pos.y,pos.z);if(replacement!=null&&replacement.isValid())restore(world,store,replacement,levels,depth+1);}
            return;
        }
        applyLevels(world,store,ref,block,target);
        if(effective>block.getMaxLevel())restoreBenchTier(world,store,ref,effective-block.getMaxLevel());
    }

    private static void applyLevels(World world,Store<ChunkStore> store,Ref<ChunkStore> ref,AugmentBlock block,int target) {
        if(target<=block.getCurrentLevel())return;
        block.setCurrentLevel(target);
        var state=latestStateUpTo(block,target);
        if(state!=null)AugmentBlocksUtils.applyState(world,store,ref,state);
    }
    @Nullable private static String latestStateUpTo(AugmentBlock block,int target) {
        for(int level=target;level>=1;level--){var upgrade=block.getLevel(level);if(upgrade!=null&&upgrade.getState()!=null)return upgrade.getState();}
        return null;
    }
    private static void restoreBenchTier(World world,Store<ChunkStore> store,Ref<ChunkStore> ref,int extraLevels) {
        var bench=store.getComponent(ref,BenchBlock.getComponentType());if(bench==null)return;
        int targetTier=1+extraLevels;
        if(bench.getTierLevel()<=0||bench.getTierLevel()>=targetTier)return;
        var info=store.getComponent(ref,BlockModule.BlockStateInfo.getComponentType());
        if(info==null||!info.getSectionRef().isValid())return;
        var pos=AugmentBlocksUtils.worldPos(store,ref);var blockType=AugmentBlocksUtils.currentBlockType(store,ref);
        if(pos==null||blockType==null)return;
        var baseBlockType=BenchBlock.getBaseBlockType(blockType);
        if(baseBlockType.getBench()==null||baseBlockType.getBench().getTierLevel(targetTier)==null)return;
        bench.setTierLevel(targetTier);
        BlockOperations.setBlockInteractionState(world.getChunkStore(),info.getSectionRef(),pos.x,pos.y,pos.z,baseBlockType,bench.getTierStateName(),true);
    }
}

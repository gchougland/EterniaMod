package com.hexvane.eterniamod.interaction;

import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.ComponentAccessor;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.protocol.packets.interface_.Page;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.windows.ContainerBlockWindow;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.SimpleItemContainer;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.SimpleBlockInteraction;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3i;

public final class TrashCanInteraction extends SimpleBlockInteraction {
    public static final String BLOCK = "Eternia_Trash_Can";
    public static final BuilderCodec<TrashCanInteraction> CODEC = BuilderCodec.builder(
        TrashCanInteraction.class, TrashCanInteraction::new, SimpleBlockInteraction.CODEC).build();

    private record Bin(World world, Vector3i pos) {}
    private static final java.util.Map<Bin,Integer> VIEWERS=new java.util.concurrent.ConcurrentHashMap<>();

    public TrashCanInteraction() { super("EterniaTrashCan"); }

    @Override protected void interactWithBlock(World world, CommandBuffer<EntityStore> commands, InteractionType type,
        InteractionContext context, ItemStack held, com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid grid, Vector3i pos, CooldownHandler cooldown) {
        if(!grid.isMainChunkGrid()){context.getState().state=com.hypixel.hytale.protocol.InteractionState.Failed;return;}
        if (type != InteractionType.Use) return;
        var ref = context.getEntity();
        var player = commands.getComponent(ref, Player.getComponentType());
        var sectionRef = grid.getChunkSectionReferenceAtBlock(pos.x, pos.y, pos.z);
        if (player == null || sectionRef == null || !sectionRef.isValid()) return;
        var section = grid.getStore().getComponent(sectionRef, BlockSection.getComponentType());
        if (section == null) return;
        var block = BlockType.getAssetMap().getAsset(section.get(pos.x, pos.y, pos.z));
        if (block == null || !BLOCK.equals(java.util.Objects.requireNonNullElse(block.getDefaultStateKey(),block.getId()))) return;
        var window = newWindow(pos, section.getRotationIndex(pos.x, pos.y, pos.z), block);
        if (!player.getPageManager().setPageWithWindows(ref, ref.getStore(), Page.Bench, true, window)) return;
        var key=new Bin(world,new Vector3i(pos));
        int viewers=VIEWERS.merge(key,1,Integer::sum);
        window.registerCloseEvent(ignored -> {
            if(VIEWERS.computeIfPresent(key,(bin,count)->count==1?null:count-1)!=null) return;
            var sectionNow=grid.getChunkSectionReferenceAtBlock(pos.x,pos.y,pos.z);
            if(sectionNow==null || !sectionNow.isValid()) return;
            var current=com.hexvane.eterniamod.world.ChunkSectionBlockUtil.blockType(world,pos.x,pos.y,pos.z);
            if(current==block.getBlockForState("OpenWindow"))
                com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations.setBlockInteractionState(grid,sectionNow,pos.x,pos.y,pos.z,current,"CloseWindow",false);
        });
        if(viewers==1) com.hypixel.hytale.server.core.universe.world.chunk.BlockOperations.setBlockInteractionState(
            grid,sectionRef,pos.x,pos.y,pos.z,block,"OpenWindow",true);
        var sound=block.getBlockForState("OpenWindow").getInteractionSoundEventIndex();
        com.hypixel.hytale.server.core.universe.world.SoundUtil.playSoundEvent3d(sound,com.hypixel.hytale.protocol.SoundCategory.SFX,
            new org.joml.Vector3d(pos.x+.5,pos.y+.8,pos.z+.5),commands);
    }

    // Each viewer owns one disposable tray. Nothing is stored on the block or dropped when it breaks.
    public static ContainerBlockWindow newWindow(Vector3i pos, int rotation, BlockType block) {
        var tray = new SimpleItemContainer((short)18);
        return new ContainerBlockWindow(pos.x, pos.y, pos.z, rotation, block, tray) {
            @Override public void onClose0(Ref<EntityStore> ref, ComponentAccessor<EntityStore> accessor) {
                tray.clear();
            }
        };
    }

    @Override protected void simulateInteractWithBlock(InteractionType type, InteractionContext context,
        ItemStack held, World world, com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid grid, Vector3i pos) {}
}

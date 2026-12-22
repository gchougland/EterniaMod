package com.hexvane.eterniamod.activities;

import com.hypixel.hytale.builtin.adventure.farming.interactions.UseCoopInteraction;
import com.hypixel.hytale.builtin.adventure.farming.states.CoopBlock;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.protocol.GameMode;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.joml.Vector3i;

/** The native coop, credited once when a player empties it of everything its animals made. */
public final class EterniaUseCoop extends UseCoopInteraction {
    public static final BuilderCodec<EterniaUseCoop> CODEC = BuilderCodec.builder(EterniaUseCoop.class, EterniaUseCoop::new, UseCoopInteraction.CODEC).build();
    public EterniaUseCoop() {}

    @Override protected void interactWithBlock(World world, CommandBuffer<EntityStore> buffer, InteractionType type, InteractionContext context,
                                               ItemStack item, ChunkGrid grid, Vector3i position, CooldownHandler cooldown) {
        boolean full = grid.isMainChunkGrid() && hasProduce(world, position);
        super.interactWithBlock(world, buffer, type, context, item, grid, position, cooldown);
        // A full bag leaves some behind: the visit that takes the last of it is the one that counts.
        if (!full || hasProduce(world, position)) return;
        var player = buffer.getComponent(context.getEntity(), PlayerRef.getComponentType());
        var entity = buffer.getComponent(context.getEntity(), Player.getComponentType());
        var activities = ActivityBootstrap.active();
        if (activities != null && player != null && entity != null && entity.getGameMode() != GameMode.Creative)
            activities.collected(player.getUuid(), "Coop_Chicken");
    }

    static boolean hasProduce(World world, Vector3i position) {
        var chunks = world.getChunkStore();
        var section = chunks.getChunkSectionReferenceAtBlock(position.x, position.y, position.z);
        if (section == null || !section.isValid()) return false;
        var block = BlockModule.getBlockEntity(chunks.getStore(), section, position.x, position.y, position.z);
        var coop = block == null ? null : chunks.getStore().getComponent(block, CoopBlock.getComponentType());
        return coop != null && coop.hasProduce();
    }
}

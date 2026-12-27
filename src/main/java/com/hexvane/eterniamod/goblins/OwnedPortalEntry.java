package com.hexvane.eterniamod.goblins;

import com.hypixel.hytale.builtin.portals.components.PortalDevice;
import com.hypixel.hytale.builtin.portals.integrations.PortalUpgradesConfig;
import com.hypixel.hytale.builtin.portals.interactions.EnterPortalInteraction;
import com.hypixel.hytale.builtin.portals.resources.PortalWorld;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.CommandBuffer;
import com.hypixel.hytale.protocol.InteractionState;
import com.hypixel.hytale.protocol.InteractionType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.InteractionContext;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.modules.interaction.interaction.CooldownHandler;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.client.SimpleBlockInteraction;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkGrid;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.joml.Vector3i;

/**
 * Vanilla's portal entry (breach portals, The Deepworks), registered under its own id. A summoned portal belongs to
 * the first player through it, normally the one who used the key, and after that only their party can walk in. On
 * that first entry the owner's own breach console upgrades add their extra time, which vanilla read from the
 * server's shared steps.
 */
public final class OwnedPortalEntry extends EnterPortalInteraction {
    public static final BuilderCodec<OwnedPortalEntry> CODEC=BuilderCodec.builder(OwnedPortalEntry.class,OwnedPortalEntry::new,SimpleBlockInteraction.CODEC)
        .documentation("Enters a summoned portal; only the party of the first player through may follow.").build();
    /** Summoned world to its owner. Summoned worlds never outlive the server. */
    private static final Map<UUID,UUID> OWNERS=new ConcurrentHashMap<>();

    @Override protected void interactWithBlock(World world,CommandBuffer<EntityStore> commandBuffer,InteractionType type,InteractionContext context,ItemStack itemInHand,ChunkGrid chunkGrid,Vector3i targetBlock,CooldownHandler cooldownHandler) {
        var device=deviceAt(world,targetBlock);var destination=device==null?null:device.getDestinationWorld();
        var uuid=commandBuffer.getComponent(context.getEntity(),UUIDComponent.getComponentType());
        UUID me=uuid==null?null:uuid.getUuid();
        UUID owner=destination==null?null:OWNERS.get(destination.getWorldConfig().getUuid());
        if(owner!=null&&!TempleCopies.mayFollow(owner,me,GoblinCampaign.partyNow(owner))) {
            var player=commandBuffer.getComponent(context.getEntity(),PlayerRef.getComponentType());
            if(player!=null)player.sendMessage(Message.raw("This portal belongs to another group. Join their party to follow them in."));
            context.getState().state=InteractionState.Failed;return;
        }
        super.interactWithBlock(world,commandBuffer,type,context,itemInHand,chunkGrid,targetBlock,cooldownHandler);
        // Only a player who really went through becomes the owner, not one refused by vanilla's own checks.
        if(owner==null&&destination!=null&&me!=null&&context.getState().state!=InteractionState.Failed
            &&OWNERS.putIfAbsent(destination.getWorldConfig().getUuid(),me)==null)
            {String set=com.hexvane.eterniamod.inventory.WorldInventories.currentGroup(me);destination.execute(()->addOwnersTime(destination,me,set));}
    }

    static void forget(World world){OWNERS.remove(world.getWorldConfig().getUuid());}

    private static PortalDevice deviceAt(World world,Vector3i at) {
        var ref=BlockModule.getBlockEntity(world,at.x,at.y,at.z);
        return ref==null||!ref.isValid()?null:world.getChunkStore().getStore().getComponent(ref,PortalDevice.getComponentType());
    }

    /** The owner's own console level, in the adventure world they came from, picks the extra time, as vanilla's server wide level did. */
    private static void addOwnersTime(World world,UUID owner,String set) {
        var portal=world.getEntityStore().getStore().getResource(PortalWorld.getResourceType());
        if(portal==null||!portal.exists()||!portal.hasTimeLimit()||portal.getPortalType()==null)return;
        var gameplay=portal.getPortalType().getGameplayConfig();
        var upgrades=gameplay==null?null:gameplay.getPluginConfig().get(PortalUpgradesConfig.class);
        if(upgrades==null||upgrades.getUpgradeFlagKey()==null||!GoblinProgress.campaignKey(upgrades.getUpgradeFlagKey()))return;
        var ledgers=GoblinCampaign.ledgers();var levels=ledgers==null?null:ledgers.now(owner,set);
        int level=levels==null?0:levels.getOrDefault(upgrades.getUpgradeFlagKey(),0);
        var upgrade=upgrades.getUpgrade(level);int extra=upgrade==null?0:upgrade.getExtraTimeLimitSeconds();
        if(extra>0)PortalWorld.setRemainingSeconds(world,portal.getRemainingSeconds(world)+extra,false);
    }
}

package com.hexvane.eterniamod.goblins;

import com.hexvane.eterniamod.inventory.WorldInventories;
import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.builtin.augmentblocks.AugmentBlock;
import com.hypixel.hytale.builtin.augmentblocks.progression.AugmentProgressionRestoreSystem;
import com.hypixel.hytale.builtin.crafting.component.BenchBlock;
import com.hypixel.hytale.server.core.event.events.player.PlayerDisconnectEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerReadyEvent;
import com.hypixel.hytale.server.core.modules.block.BlockModule;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.OpenCustomUIInteraction;
import com.hypixel.hytale.server.core.universe.world.events.AddWorldEvent;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.npc.NPCPlugin;

/**
 * Makes the goblin campaign personal. Each party plays in its own Forgotten Temple, whose lab shows its host's own
 * steps, and every step made there goes to the party's own records instead of the server's flags.
 * <p>
 * Vanilla records steps in three places: the repair page, the lab console page and the bench tier listener. The two
 * page ids are registered again here with pages that record per party, and the listener is replaced. Vanilla's
 * restore from the server's flags is swapped for one from the host's record. The temple portal, the generator, the
 * temple resync and the goblin scientist are asset overrides naming the types registered here.
 */
public final class GoblinBootstrap {
    private GoblinBootstrap(){}

    public static GoblinLedgers register(EterniaModPlugin plugin) {
        var ledgers=new GoblinLedgers(plugin.getServices(),plugin.getLogger());
        GoblinCampaign.install(plugin.getServices(),ledgers);
        ChunkStore.REGISTRY.unregisterSystem(AugmentProgressionRestoreSystem.class);
        plugin.getChunkStoreRegistry().registerSystem(new TempleRestoreSystem(ledgers));
        plugin.getCodecRegistry(OpenCustomUIInteraction.PAGE_CODEC).register("AugmentUpgrade",TempleUpgradePage.Supplier.class,TempleUpgradePage.Supplier.CODEC);
        OpenCustomUIInteraction.registerBlockEntityCustomPage(plugin,TempleConsolePage.class,"GoblinLabConsole",TempleConsolePage::tryCreate);
        BenchBlock.setTierUpgradedListener((grid,pos,tier)->{
            var world=grid.getWorld();if(TempleCopies.host(world)==null)return;
            var section=grid.getChunkSectionReferenceAtBlock(pos.x,pos.y,pos.z);if(section==null||!section.isValid())return;
            var ref=BlockModule.getBlockEntity(grid.getStore(),section,pos.x,pos.y,pos.z);if(ref==null||!ref.isValid())return;
            var block=grid.getStore().getComponent(ref,AugmentBlock.getComponentType());
            if(block==null||block.getProgressionKey()==null)return;
            GoblinCampaign.credit(world,null,block.getProgressionKey(),block.getProgressionLevelOffset()+block.getMaxLevel()+(tier-1));
        });
        plugin.getCodecRegistry(Interaction.CODEC)
            .register("EterniaGoblinFlagCondition",GoblinFlagCondition.class,GoblinFlagCondition.CODEC)
            .register("EterniaSetGoblinFlag",SetGoblinFlag.class,SetGoblinFlag.CODEC)
            .register(TempleEntry.TYPE,TempleEntry.class,TempleEntry.CODEC)
            // Vanilla's id, so every portal device in every asset uses the owned entry.
            .register("Portal",OwnedPortalEntry.class,OwnedPortalEntry.CODEC);
        plugin.getEventRegistry().registerGlobal(com.hypixel.hytale.server.core.universe.world.events.RemoveWorldEvent.class,event->OwnedPortalEntry.forget(event.getWorld()));
        // Vanilla's id, so breaches and every other event using it keep off players' land.
        plugin.getCodecRegistry(com.hypixel.hytale.builtin.adventure.worldevents.condition.location.EventLocation.Config.TYPE_CODEC)
            .register(com.hypixel.hytale.builtin.adventure.wilderness.component.WildernessLocation.ID,ClaimFreeLocation.Config.class,ClaimFreeLocation.Config.CODEC);
        NPCPlugin.get().registerCoreComponentType(GoblinFlagSensor.TYPE,GoblinFlagSensor.Builder::new);
        plugin.getEventRegistry().registerGlobal(PlayerReadyEvent.class,event->{
            var ref=event.getPlayerRef();if(ref==null||!ref.isValid())return;
            var player=ref.getStore().getComponent(ref,com.hypixel.hytale.server.core.universe.PlayerRef.getComponentType());
            if(player!=null)ledgers.ensure(player.getUuid(),WorldInventories.currentGroup(player.getUuid()));
        });
        plugin.getEventRegistry().registerGlobal(PlayerDisconnectEvent.class,event->{
            var player=event.getPlayerRef().getUuid();ledgers.forget(player,set->TempleCopies.of(player,set)!=null);
        });
        // A copy the game opens again on a player's return keeps its host and its own key.
        plugin.getEventRegistry().registerGlobal(AddWorldEvent.class,event->{
            var world=event.getWorld();var copy=TempleCopies.copy(world);if(copy==null)return;
            TempleEntry.keyTo(world.getWorldConfig(),world.getName());ledgers.ensure(copy.host(),copy.set());
        });
        // Nobody uses vanilla's generator any more, so the ongoing breaches it used to start are started here, once,
        // when an adventure world opens. The id is saved with the server's events, so later starts need nothing.
        // The Hub and housing worlds never run them (DisabledWorldEvents and their empty event lists).
        plugin.getEventRegistry().registerGlobal(com.hypixel.hytale.server.core.universe.world.events.StartWorldEvent.class,event->{
            var infrastructure=plugin.getInfrastructure();var name=event.getWorld().getName();
            if(infrastructure!=null&&infrastructure.world(name).map(w->w.role().equals("adventure")).orElse(false)
                &&com.hypixel.hytale.builtin.adventure.worldevents.GlobalWorldEventManager.startEvent(ONGOING_BREACHES))
                plugin.getLogger().atInfo().log("Started the ongoing goblin breaches with adventure world %s",name);
        });
        return ledgers;
    }
    /** Vanilla's Goblin_Breach_Perpetual_Event, as Default.json lists it. */
    static final java.util.UUID ONGOING_BREACHES=java.util.UUID.fromString("60fb3b60-0403-4475-8478-b71d817aca83");
}

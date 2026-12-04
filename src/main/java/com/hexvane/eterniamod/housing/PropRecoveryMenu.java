package com.hexvane.eterniamod.housing;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.domain.Owner;
import com.hexvane.eterniamod.placement.PropWork;
import com.hexvane.eterniamod.housing.relocation.FailedPropRecovery;
import com.hexvane.eterniamod.housing.relocation.FailedHouseRecovery;
import com.hexvane.eterniamod.hub.EterniaWorldRegistries;
import com.hexvane.eterniamod.ui.ChoicePage;
import com.hypixel.hytale.component.*;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.List;

/** Keeps results on screen, loads saved cells before checking them, and logs the actual failure. */
public final class PropRecoveryMenu {
    private PropRecoveryMenu() {}
    public static void open(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,java.util.UUID propertyId) {
        try {
            var property=plugin.getServices().housing().propertyNow(propertyId).orElseThrow();Owner owner=property.slot().owner();
            var slot=property.slot();var location=java.util.Objects.requireNonNull(property.location());
            var world=store.getExternalData().getWorld();
            if(!location.worldId().equals(world.getName()))throw new IllegalStateException("Visit "+location.worldId()+" first, then retry recovery. Plot: X "+location.minX()+", Z "+location.minZ()+".");
            var plot=EterniaWorldRegistries.getOrCreateHubPlotManager(world,plugin).getPlot(slot.propertyId());
            if(plot==null)throw new IllegalStateException("The saved plot cannot be found. Its operation has been retained for administrator review.");
            var snapshot=plot.snapshot();
            var actor=player.getUuid();
            ChoicePage.open(ref,store,player,"Recover placement","Loading your plot and checking the interrupted placement...",List.of(new ChoicePage.Choice("You may leave this screen while recovery finishes.","My plots",(r,s)->MyPlotsPage.open(plugin,r,s,player))));
            var progress=store.getComponent(ref,Player.getComponentType()).getPageManager().getCustomPage();
            PropWork.submit(actor,propertyId,()->{
                var services=plugin.getServices();
                var saved=services.housing().property(propertyId).orElseThrow();
                if(!owner.equals(HousingAccess.owner(snapshot)) || !owner.equals(saved.slot().owner())
                    || saved.location()==null || !saved.location().worldId().equals(world.getName())
                    || saved.slot().revision()!=slot.revision())
                    throw new IllegalStateException("The plot changed. Reopen My plots and try again.");
                FailedPropRecovery.loadPending(plugin,world,snapshot,actor).join();
                int packed=com.hexvane.eterniamod.housing.relocation.NativePlacementTransactions.healPickups(plugin,world,snapshot);
                if(packed>0&&!services.journal().hasHousingLockNow(owner))
                    return "Your interrupted pickup is complete and your plot is unlocked.";
                boolean house=services.journal().unfinished().stream().anyMatch(op->op.owner().equals(owner)
                    &&op.detail().equals(propertyId.toString())&&op.kind().equals("PLACE_HOUSE"));
                if(house&&FailedHouseRecovery.recover(plugin,world,snapshot,actor))
                    return "Your house placement is complete. Your plot is unlocked.";
                if(!house&&FailedPropRecovery.recover(plugin,world,snapshot,actor)>0)
                    return "Your decoration is back in your housing inventory. Your plot is unlocked.";
                return null;
            }).whenCompleteAsync((message,failure)->{
                if(failure!=null)plugin.getLogger().atWarning().withCause(failure).log("Placement recovery did not finish for %s",propertyId);
                if(!ref.isValid()||!ref.equals(player.getReference()))return;
                boolean success=failure==null&&message!=null;
                String text=success?message:"Recovery could not finish. Your saved placement is available for another attempt.";
                player.sendMessage(Message.raw(text));
                if(store.getComponent(ref,Player.getComponentType()).getPageManager().getCustomPage()==progress)
                    result(plugin,ref,store,player,propertyId,text,success);
            },world);
        }catch(Exception error){plugin.getLogger().atWarning().withCause(error).log("Could not start prop recovery");result(plugin,ref,store,player,propertyId,error.getMessage()==null?"Could not start recovery.":error.getMessage(),false);}
    }
    private static void result(EterniaModPlugin plugin,Ref<EntityStore> ref,Store<EntityStore> store,PlayerRef player,java.util.UUID propertyId,String message,boolean success) {
        var actions=new java.util.ArrayList<ChoicePage.Choice>();
        if(success)actions.add(new ChoicePage.Choice("Browse your houses and returned decorations","Housing inventory",(r,s)->HousingInventory.open(plugin,r,s,player)));
        else actions.add(new ChoicePage.Choice("Load the plot cells and check again","Retry recovery",(r,s)->open(plugin,r,s,player,propertyId)));
        actions.add(new ChoicePage.Choice("See this property's current state","My plots",(r,s)->MyPlotsPage.open(plugin,r,s,player)));
        ChoicePage.open(ref,store,player,success?"Recovery complete":"Recovery needs attention",message,actions);
    }
}

package com.hexvane.eterniamod.merchants;

import com.hypixel.hytale.builtin.adventure.npcshop.npc.builders.BuilderActionOpenBarterShop;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.npc.asset.builder.BuilderSupport;
import com.hypixel.hytale.server.npc.corecomponents.ActionBase;
import com.hypixel.hytale.server.npc.instructions.Action;
import com.hypixel.hytale.server.npc.instructions.ExecutionSupport;
import com.hypixel.hytale.server.npc.sensorinfo.InfoProvider;

/** The game's OpenBarterShop action, with each player's own stock. The merchants' role files use it. */
public final class OpenMerchant extends ActionBase {
    public static final String TYPE = "EterniaOpenBarterShop";
    private final String shop;

    OpenMerchant(Builder builder, BuilderSupport support) {
        super(builder);
        shop = builder.getShopId(support);
    }

    @Override public boolean canExecute(Ref<EntityStore> ref, ExecutionSupport support, InfoProvider info, double dt, Store<EntityStore> store) {
        return super.canExecute(ref, support, info, dt, store) && support.getStateSupport().getInteractionIterationTarget() != null;
    }

    @Override public boolean execute(Ref<EntityStore> ref, ExecutionSupport support, InfoProvider info, double dt, Store<EntityStore> store) {
        super.execute(ref, support, info, dt, store);
        var target = support.getStateSupport().getInteractionIterationTarget();
        if (target == null) return false;
        var player = store.getComponent(target, PlayerRef.getComponentType());
        var entity = store.getComponent(target, Player.getComponentType());
        if (player == null || entity == null) return false;
        entity.getPageManager().openCustomPage(target, store, new MerchantPage(player, shop));
        return true;
    }

    public static final class Builder extends BuilderActionOpenBarterShop {
        @Override public String getShortDescription() { return "Open the barter shop UI with the player's own stock"; }
        @Override public Action build(BuilderSupport support) { return new OpenMerchant(this, support); }
    }
}

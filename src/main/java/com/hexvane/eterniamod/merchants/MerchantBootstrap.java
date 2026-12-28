package com.hexvane.eterniamod.merchants;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hypixel.hytale.server.npc.NPCPlugin;

/** Merchants keep stock for each player, so nobody waits for a restock because someone else bought everything. */
public final class MerchantBootstrap {
    private MerchantBootstrap() {}

    public static void register(EterniaModPlugin plugin) {
        MerchantPurchases.type = plugin.getEntityStoreRegistry().registerComponent(MerchantPurchases.class, "EterniaMerchantPurchases", MerchantPurchases.CODEC);
        NPCPlugin.get().registerCoreComponentType(OpenMerchant.TYPE, OpenMerchant.Builder::new);
    }
}

package com.hexvane.eterniamod.merchants;

import com.hypixel.hytale.builtin.adventure.shop.barter.BarterShopAsset;
import com.hypixel.hytale.builtin.adventure.shop.barter.BarterShopState;
import com.hypixel.hytale.builtin.adventure.shop.barter.BarterTrade;
import java.time.Instant;

/**
 * What a merchant sells until its next restock, the same for everyone. The game still picks the trades and the restock
 * time; only its shared stock goes unused. {@code id} changes with every restock.
 */
record MerchantOffer(String id, BarterTrade[] trades, Instant restock) {
    /** Locked so worlds on other threads cannot see the trades of one restock with the time of another. */
    static synchronized MerchantOffer of(BarterShopAsset shop, Instant gameTime) {
        var game = BarterShopState.get();
        var trades = game.getResolvedTrades(shop, gameTime);
        var state = game.getOrCreateShopState(shop, gameTime);
        return new MerchantOffer(state.getNextRefreshTime() + "/" + state.getResolveSeed(), trades, state.getNextRefreshTime());
    }
}

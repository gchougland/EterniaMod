package com.hexvane.eterniamod.merchants;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.codecs.map.MapCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * What one player has bought from each merchant since its last restock, apart in every adventure world. Saved in the same
 * player document as the inventory, so a purchase and its stock are always written together. World thread only.
 */
public final class MerchantPurchases implements Component<EntityStore> {
    /** Purchases against one restock: {@code offer} names it, so counts from an older one no longer apply. */
    static final class Bought {
        static final BuilderCodec<Bought> CODEC = BuilderCodec.builder(Bought.class, Bought::new)
            .append(new KeyedCodec<>("Offer", Codec.STRING), (b, v) -> b.offer = v, b -> b.offer).add()
            .append(new KeyedCodec<>("Counts", Codec.INT_ARRAY), (b, v) -> b.counts = v, b -> b.counts).add().build();
        private String offer = "";
        private int[] counts = new int[0];
    }

    static final BuilderCodec<MerchantPurchases> CODEC = BuilderCodec.builder(MerchantPurchases.class, MerchantPurchases::new)
        .append(new KeyedCodec<>("Merchants", new MapCodec<>(Bought.CODEC, HashMap::new, false)), (p, v) -> p.merchants.putAll(v), p -> p.merchants).add().build();
    static ComponentType<EntityStore, MerchantPurchases> type;

    private final Map<String, Bought> merchants = new HashMap<>();

    static String key(String worldGroup, String shop) { return worldGroup + "|" + shop; }

    /** How many of trade {@code index} the player can still buy from this restock. */
    int left(String merchant, String offer, int index, int stock) {
        var bought = merchants.get(merchant);
        int taken = bought == null || !bought.offer.equals(offer) || index >= bought.counts.length ? 0 : bought.counts[index];
        return Math.max(0, stock - taken);
    }

    void buy(String merchant, String offer, int index, int quantity) {
        var bought = merchants.computeIfAbsent(merchant, k -> new Bought());
        if (!bought.offer.equals(offer)) { bought.offer = offer; bought.counts = new int[0]; }
        if (index >= bought.counts.length) bought.counts = Arrays.copyOf(bought.counts, index + 1);
        bought.counts[index] += quantity;
    }

    @Override public MerchantPurchases clone() {
        var copy = new MerchantPurchases();
        merchants.forEach((merchant, bought) -> {
            var b = new Bought();
            b.offer = bought.offer;
            b.counts = bought.counts.clone();
            copy.merchants.put(merchant, b);
        });
        return copy;
    }
}

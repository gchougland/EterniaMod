package com.hexvane.eterniamod.merchants;

import com.hypixel.hytale.codec.ExtraInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MerchantPurchasesTest {
    private static final String KWEEBEC = MerchantPurchases.key("world:wilds", "Kweebec_Merchant");

    @Test void onePlayerBuyingEverythingLeavesTheOthersFullStock() {
        var first = new MerchantPurchases(); var second = new MerchantPurchases();
        first.buy(KWEEBEC, "monday", 2, 10);
        assertEquals(0, first.left(KWEEBEC, "monday", 2, 10));
        assertEquals(10, first.left(KWEEBEC, "monday", 0, 10), "only that trade");
        assertEquals(10, second.left(KWEEBEC, "monday", 2, 10));
    }

    @Test void aRestockFillsItAgain() {
        var mine = new MerchantPurchases();
        mine.buy(KWEEBEC, "monday", 2, 10);
        assertEquals(10, mine.left(KWEEBEC, "thursday", 2, 10));
        mine.buy(KWEEBEC, "thursday", 0, 1);
        assertEquals(10, mine.left(KWEEBEC, "thursday", 2, 10), "old purchases are forgotten");
        assertEquals(9, mine.left(KWEEBEC, "thursday", 0, 10));
        assertEquals(0, mine.left(KWEEBEC, "thursday", 0, 0), "never below nothing");
    }

    @Test void eachAdventureWorldAndMerchantHasItsOwnStock() {
        var mine = new MerchantPurchases();
        mine.buy(KWEEBEC, "monday", 0, 10);
        assertEquals(10, mine.left(MerchantPurchases.key("world:peaks", "Kweebec_Merchant"), "monday", 0, 10));
        assertEquals(10, mine.left(MerchantPurchases.key("world:wilds", "Klops_Merchant"), "monday", 0, 10));
    }

    @Test void purchasesSurviveSavingAndCopiesAreSeparate() {
        var mine = new MerchantPurchases();
        mine.buy(KWEEBEC, "monday", 1, 3);
        var loaded = MerchantPurchases.CODEC.decode(MerchantPurchases.CODEC.encode(mine, new ExtraInfo()), new ExtraInfo());
        assertEquals(7, loaded.left(KWEEBEC, "monday", 1, 10));
        var copy = loaded.clone();
        copy.buy(KWEEBEC, "monday", 1, 7);
        assertEquals(7, loaded.left(KWEEBEC, "monday", 1, 10));
    }

    @Test void everyMerchantOpensThePersonalShop() throws Exception {
        var roles = Path.of("src/main/resources/Server/NPC/Roles/Intelligent");
        for (String file : new String[] {"Faction/Kweebec/Kweebec_Merchant.json", "Other/Klops/Klops_Merchant.json",
            "Other/Klops/Klops_Merchant_Wandering.json", "Faction/Goblin/Dungeon/Dungeon_Klops_Scrap_Trader.json"}) {
            String text = Files.readString(roles.resolve(file));
            assertTrue(text.contains('"' + OpenMerchant.TYPE + '"'), file);
            assertFalse(text.contains("\"OpenBarterShop\""), file);
        }
    }
}

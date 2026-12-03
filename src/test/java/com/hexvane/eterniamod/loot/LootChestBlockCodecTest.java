package com.hexvane.eterniamod.loot;

import com.hypixel.hytale.codec.ExtraInfo;
import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LootChestBlockCodecTest {
    @Test void aConvertedChestKeepsTheOldStockForOnePlayerAcrossChunkReloads(){
        var owner=java.util.UUID.randomUUID();
        var marker=new LootChestBlock("Zone1_Encounters_Tier1","legacy-instance");
        marker.reserveContents(owner,"saved old stock");
        var encoded=LootChestBlock.CODEC.encode(marker.clone(),new ExtraInfo());
        var loaded=LootChestBlock.CODEC.decode(BsonDocument.parse(encoded.toJson()),new ExtraInfo());
        assertEquals("saved old stock",loaded.reservedContents(owner));
        assertNull(loaded.reservedContents(java.util.UUID.randomUUID()));
        assertEquals("legacy-instance",loaded.getInstance());
    }
    @Test void theMarkerSurvivesBeingSavedWithTheChunk(){
        var encoded=LootChestBlock.CODEC.encode(new LootChestBlock("Drop","instance"),new ExtraInfo());
        var decoded=LootChestBlock.CODEC.decode(BsonDocument.parse(encoded.toJson()),new ExtraInfo());
        assertEquals("Drop",decoded.getDroplist());assertEquals("instance",decoded.getInstance());
    }
}

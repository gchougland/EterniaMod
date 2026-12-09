package com.hexvane.eterniamod.activities;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import org.bson.BsonArray;
import org.bson.BsonBinary;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonString;
import org.junit.jupiter.api.Test;

class BinaryCodecTest {
    private static final byte[] BYTES = {0, 1, 2, 127, -128, -1, 42};

    @Test
    void savesAsBsonBinaryAndReadsItBack() {
        var saved = BinaryCodec.INSTANCE.encode(BYTES, null);
        assertTrue(saved.isBinary(), "stored format must stay BSON binary, as before Update 8");
        assertArrayEquals(BYTES, saved.asBinary().getData());
        assertArrayEquals(BYTES, BinaryCodec.INSTANCE.decode(saved, null));
    }

    @Test
    void readsSectionsSavedBeforeUpdate8() {
        assertArrayEquals(BYTES, BinaryCodec.INSTANCE.decode(new BsonBinary(BYTES), null));
    }

    @Test
    void readsJsonForms() {
        String text = Base64.getEncoder().encodeToString(BYTES);
        assertArrayEquals(BYTES, BinaryCodec.INSTANCE.decode(new BsonString(text), null));
        var relaxed = new BsonDocument("$binary", new BsonDocument("base64", new BsonString(text)).append("subType", new BsonString("00")));
        assertArrayEquals(BYTES, BinaryCodec.INSTANCE.decode(relaxed, null));
        var legacy = new BsonDocument("$binary", new BsonString(text)).append("$type", new BsonString("00"));
        assertArrayEquals(BYTES, BinaryCodec.INSTANCE.decode(legacy, null));
        var list = new BsonArray();
        for (byte b : BYTES) list.add(new BsonInt32(b));
        assertArrayEquals(BYTES, BinaryCodec.INSTANCE.decode(list, null));
    }

    @Test
    void emptyRoundTrips() {
        assertArrayEquals(new byte[0], BinaryCodec.INSTANCE.decode(BinaryCodec.INSTANCE.encode(new byte[0], null), null));
    }
}

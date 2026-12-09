package com.hexvane.eterniamod.activities;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.ExtraInfo;
import com.hypixel.hytale.codec.schema.SchemaContext;
import com.hypixel.hytale.codec.schema.config.Schema;
import com.hypixel.hytale.codec.schema.config.StringSchema;
import java.util.Base64;
import javax.annotation.Nonnull;
import org.bson.BsonBinary;
import org.bson.BsonValue;

/**
 * Bytes saved as BSON binary, as the engine's deprecated {@code Codec.BYTE_ARRAY} saves them, so sections saved before
 * Update 8 still load. Unlike it, JSON reads back too: the base64 text BSON binary becomes in JSON, or a list of numbers.
 */
final class BinaryCodec implements Codec<byte[]> {
    static final BinaryCodec INSTANCE = new BinaryCodec();

    private BinaryCodec() {}

    @Override
    public byte[] decode(@Nonnull BsonValue value, ExtraInfo extraInfo) {
        if (value.isBinary()) return value.asBinary().getData();
        if (value.isString()) return Base64.getDecoder().decode(value.asString().getValue());
        if (value.isDocument() && value.asDocument().containsKey("$binary")) {
            var binary = value.asDocument().get("$binary");
            String text = binary.isDocument() ? binary.asDocument().getString("base64").getValue() : binary.asString().getValue();
            return Base64.getDecoder().decode(text);
        }
        var list = value.asArray();
        var bytes = new byte[list.size()];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) list.get(i).asNumber().intValue();
        return bytes;
    }

    @Nonnull
    @Override
    public BsonValue encode(@Nonnull byte[] bytes, ExtraInfo extraInfo) {
        return new BsonBinary(bytes);
    }

    @Nonnull
    @Override
    public Schema toSchema(@Nonnull SchemaContext context) {
        var base64 = new StringSchema();
        base64.setTitle("Binary");
        return base64;
    }
}

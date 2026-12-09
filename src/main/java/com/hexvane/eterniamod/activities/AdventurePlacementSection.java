package com.hexvane.eterniamod.activities;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Component;
import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import java.util.BitSet;
import org.joml.Vector3i;

/** Coordinates ever built on in this section. Saved in the same section snapshot as its blocks. */
public final class AdventurePlacementSection implements Component<ChunkStore> {
    static final BuilderCodec<AdventurePlacementSection> CODEC = BuilderCodec
        .builder(AdventurePlacementSection.class, AdventurePlacementSection::new)
        .append(new KeyedCodec<>("Positions", BinaryCodec.INSTANCE),
            (section, bytes) -> section.positions = BitSet.valueOf(bytes), section -> section.positions.toByteArray())
        .add().build();

    private BitSet positions = new BitSet();

    boolean contains(Vector3i pos) {
        return positions.get(ChunkUtil.indexBlock(pos.x, pos.y, pos.z));
    }

    void mark(Vector3i pos) {
        positions.set(ChunkUtil.indexBlock(pos.x, pos.y, pos.z));
    }

    @Override public AdventurePlacementSection clone() {
        var copy = new AdventurePlacementSection();
        copy.positions = (BitSet) positions.clone();
        return copy;
    }
}

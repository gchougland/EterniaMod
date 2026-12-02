package com.hexvane.eterniamod.housing.relocation;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.PlotCells;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hypixel.hytale.server.core.util.FillerBlockUtil;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bson.BsonArray;
import org.bson.BsonDocument;
import org.bson.BsonDouble;
import org.bson.BsonInt32;

/** Whole-block translations for the individual hexagons of a packed plot. */
final class PackedLayout {
    record Offset(int dx, int dz) {}
    private final PlotCells source;
    private final Map<HexCoord, Offset> offsets = new HashMap<>();
    private final int localX, localZ;
    private final boolean translated;

    PackedLayout(PlotCells source, PlotCells destination) {
        this.source = source;
        var lattice = source.lattice();
        source.destinationsIn(destination).forEach((from, to) -> offsets.put(from, new Offset(
            Math.subtractExact(lattice.minX(to), lattice.minX(from)),
            Math.subtractExact(lattice.minZ(to), lattice.minZ(from)))));
        translated = offsets.values().stream().distinct().count() == 1;
        localX = Math.subtractExact(source.bounds().x(), destination.bounds().x());
        localZ = Math.subtractExact(source.bounds().z(), destination.bounds().z());
    }

    Offset at(int x, int z) {
        if (translated) return offsets.values().iterator().next();
        var value = offsets.get(source.lattice().cellAt(x,z));
        if (value == null) throw new IllegalStateException("Packed content lies outside the source plot");
        return value;
    }

    /** Placed buildings and their pickup snapshots must move as a unit, including the ground underneath. */
    Offset forObject(PlotRect bounds) {
        if (translated) return offsets.values().iterator().next();
        Offset move = null;
        for (var cell : source.lattice().cellsTouching(bounds)) {
            var next = offsets.get(cell);
            if (next == null) continue;
            if (move != null && !move.equals(next)) throw new IllegalStateException(
                "This layout would split a building or decoration. Keep its hexagons in their original arrangement.");
            move = next;
        }
        if (move == null) throw new IllegalStateException("A packed object lies outside the source plot");
        return move;
    }

    BsonDocument moveSnapshot(BsonDocument input) {
        var result = input.clone();
        if (translated) return result;
        var box = source.bounds();
        for (String type : List.of("blocks", "fluids")) {
            for (var value : result.getArray(type, new BsonArray())) {
                var block = value.asDocument();
                int x = block.getInt32("x").getValue(), z = block.getInt32("z").getValue();
                int worldX = Math.addExact(box.x(), x), worldZ = Math.addExact(box.z(), z);
                var move = at(worldX, worldZ);
                int filler = block.getInt32("filler", new BsonInt32(0)).getValue();
                if (filler != FillerBlockUtil.NO_FILLER && !move.equals(at(worldX - FillerBlockUtil.unpackX(filler),
                    worldZ - FillerBlockUtil.unpackZ(filler)))) throw new IllegalStateException("This layout would split a block across two hexagons.");
                block.put("x", new BsonInt32(Math.addExact(x, localX + move.dx())));
                block.put("z", new BsonInt32(Math.addExact(z, localZ + move.dz())));
            }
        }
        for (var value : result.getArray("entities", new BsonArray())) {
            var position = value.asDocument().getDocument("Components").getDocument("Transform").getDocument("Position");
            double x = position.getNumber("X").doubleValue(), z = position.getNumber("Z").doubleValue();
            var move = at(box.x() + (int)Math.floor(x), box.z() + (int)Math.floor(z));
            position.put("X", new BsonDouble(x + localX + move.dx()));
            position.put("Z", new BsonDouble(z + localZ + move.dz()));
        }
        return result;
    }
}

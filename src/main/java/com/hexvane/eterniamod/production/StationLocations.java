package com.hexvane.eterniamod.production;

import com.hexvane.eterniamod.production.ProductionRuntime.Station;
import com.hypixel.hytale.math.util.ChunkUtil;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.Consumer;

/** Interaction bounds, indexed only in chunks the station actually covers. */
final class StationLocations {
    private record Chunk(String world, long index) {}
    private record Bounds(String world, int x, int y, int z, Profession.Layout layout) {
        boolean contains(int bx, int by, int bz) {
            return Math.abs((long) bx - x) <= layout.radius() && Math.abs((long) bz - z) <= layout.radius()
                && by >= y - layout.depth() - 2 && by <= y + layout.height();
        }

        void chunks(Consumer<Chunk> visit) {
            int r = layout.radius();
            for (int cx = ChunkUtil.chunkCoordinate(x - r); cx <= ChunkUtil.chunkCoordinate(x + r); cx++) {
                for (int cz = ChunkUtil.chunkCoordinate(z - r); cz <= ChunkUtil.chunkCoordinate(z + r); cz++) {
                    visit.accept(new Chunk(world, ChunkUtil.indexChunk(cx, cz)));
                }
            }
        }
    }

    private final Map<Station, Bounds> bounds = new HashMap<>();
    private final Map<Chunk, LinkedHashSet<Station>> chunks = new HashMap<>();

    synchronized void place(Station station, Profession.Layout layout) {
        var next = new Bounds(station.row.world, station.x, station.y, station.z, layout);
        if (next.equals(bounds.get(station))) return;
        remove(station);
        bounds.put(station, next);
        next.chunks(key -> chunks.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(station));
    }

    synchronized void remove(Station station) {
        var old = bounds.remove(station);
        if (old == null) return;
        old.chunks(key -> {
            var members = chunks.get(key);
            members.remove(station);
            if (members.isEmpty()) chunks.remove(key);
        });
    }

    synchronized Station at(String world, int x, int y, int z) {
        var members = chunks.get(new Chunk(world, ChunkUtil.indexChunkFromBlock(x, z)));
        if (members != null) for (var station : members) {
            if (bounds.get(station).contains(x, y, z)) return station;
        }
        return null;
    }
}

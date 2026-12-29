package com.hexvane.eterniamod.wildland;

import com.hexvane.eterniamod.housing.PlotRect;
import com.hypixel.hytale.builtin.worldgen.cave.Cave;
import com.hypixel.hytale.builtin.worldgen.cave.CaveType;
import com.hypixel.hytale.builtin.worldgen.chunk.ChunkGenerator;
import com.hypixel.hytale.math.util.ChunkUtil;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Where the world generator digs the snowy lands' mineshafts, whose guards are all Outlanders. */
final class OutlanderMines {
    /** The game gives these mines one name in all three snowy zones. */
    private static final String MINE = "Env_Zone3_Mineshafts";

    private OutlanderMines() {}

    /** The ground over every part of each mine whose entrance is inside {@code area}: the entrance and all its tunnels. */
    static List<PlotRect> within(ChunkGenerator generator, int seed, PlotRect area) {
        return generator.callBound(() -> {
            var parts = new LinkedHashSet<PlotRect>();
            for (var zone : generator.getZonePatternProvider().getZones()) {
                if (zone.caveGenerator() == null) continue;
                for (var type : zone.caveGenerator().getCaveTypes()) {
                    if (!isMine(type.getName())) continue;
                    type.getEntryPointGenerator().collect(seed, area.x(), area.z(), area.endX(), area.endZ(), (px, pz) -> {
                        int x = (int) Math.floor(px), z = (int) Math.floor(pz);
                        // The same questions the game asks before it digs one here.
                        if (area.contains(x, z) && generator.getZoneBiomeResultAt(seed, x, z).getZoneResult().getZone() == zone
                            && type.isEntryThreshold(seed, x, z) && highEnough(generator, type, seed, x, z))
                            addParts(generator.getCave(type, seed, x, z), parts);
                    });
                }
            }
            return new ArrayList<>(parts);
        });
    }

    private static boolean highEnough(ChunkGenerator generator, CaveType type, int seed, int x, int z) {
        return type.isHeightThreshold(seed, x, z, generator.getHeight(seed, x, z));
    }

    private static void addParts(Cave mine, Set<PlotRect> parts) {
        var reach = mine.getBounds();
        for (int cx = ChunkUtil.chunkCoordinate(reach.getLowBoundX()); cx <= ChunkUtil.chunkCoordinate(reach.getHighBoundX()); cx++)
            for (int cz = ChunkUtil.chunkCoordinate(reach.getLowBoundZ()); cz <= ChunkUtil.chunkCoordinate(reach.getHighBoundZ()); cz++) {
                long chunk = ChunkUtil.indexChunk(cx, cz);
                if (!mine.contains(chunk)) continue;
                for (var part : mine.getCaveNodes(chunk)) {
                    var b = part.getBounds();
                    parts.add(SharedLand.rect(b.getLowBoundX(), b.getLowBoundZ(), b.getHighBoundX(), b.getHighBoundZ()));
                }
            }
    }

    static boolean isMine(String cave) { return MINE.equals(cave); }
}

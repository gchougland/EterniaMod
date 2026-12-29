package com.hexvane.eterniamod.wildland;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hypixel.hytale.builtin.locate.PrefabPatternSearchUtil;
import com.hypixel.hytale.builtin.worldgen.chunk.ChunkGenerator;
import com.hypixel.hytale.server.core.prefab.PrefabRotation;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.meta.state.BlockMapMarkersResource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The hexagons Forgotten Temple entrances and Outlander mines stand on, which nobody may claim. The world generator says
 * where both go, so land nobody has seen yet is known too. Temple portals already standing count as well, for land
 * generated before the game changed where entrances go. The first look at an area takes a moment: never call this on a
 * world thread.
 */
public final class SharedLand {
    private static final String TEMPLES = "Monuments.Unique.Temple.Portal";
    private static final String PORTAL_NAME = "server.items.Forgotten_Temple_Portal_Enter.name";
    /** Entrances and mines are looked up one square of land at a time and remembered. */
    static final int TILE = 512;
    /** As far as the game lets a mine's tunnels run from its entrance; temple entrances are far smaller. */
    private static final int REACH = 250;
    /** Blocks from the middle of a portal to its edge. */
    private static final int PORTAL = 2;
    private static final int MOST_PER_SEARCH = 64;

    private record Tile(int seed, int x, int z) {}
    private static final Map<ChunkGenerator, Map<Tile, List<PlotRect>>> KNOWN = new WeakHashMap<>();

    private SharedLand() {}

    /** Every hexagon a temple entrance or a mine touches among {@code cells}. */
    public static Set<HexCoord> among(World world, HexLattice lattice, Collection<HexCoord> cells) {
        if (world == null || cells.isEmpty()) return Set.of();
        var touched = lattice.cellsTouching(near(world, lattice.bounds(cells)));
        touched.retainAll(Set.copyOf(cells));
        return touched;
    }

    /** The ground entrances and mines cover in and around {@code area}. */
    static List<PlotRect> near(World world, PlotRect area) {
        var found = new ArrayList<PlotRect>();
        BlockMapMarkersResource.get(world).forEach((x, y, z, marker) -> {
            if (PORTAL_NAME.equals(marker.getName()) && x >= area.x() - REACH && x < area.endX() + REACH && z >= area.z() - REACH && z < area.endZ() + REACH)
                found.add(new PlotRect(x - PORTAL, z - PORTAL, 2 * PORTAL + 1, 2 * PORTAL + 1));
        });
        if (!(world.getChunkStore().getGenerator() instanceof ChunkGenerator generator)) return found;
        Map<Tile, List<PlotRect>> known;
        synchronized (KNOWN) { known = KNOWN.computeIfAbsent(generator, g -> new ConcurrentHashMap<>()); }
        int seed = (int) world.getWorldConfig().getSeed();
        try {
            for (Tile tile : tiles(seed, area)) found.addAll(known.computeIfAbsent(tile, t -> generated(generator, t)));
        } catch (RuntimeException | Error failure) { // the generator reports its own failures as an Error
            EterniaModPlugin.get().getLogger().atWarning().withCause(failure).log("Forgotten Temples and Outlander mines could not be looked up in %s", world.getName());
        }
        return found;
    }

    /** The squares whose entrances and mines may reach into {@code area}. */
    static List<Tile> tiles(int seed, PlotRect area) {
        var out = new ArrayList<Tile>();
        for (int x = Math.floorDiv(area.x() - REACH, TILE); x <= Math.floorDiv(area.endX() + REACH, TILE); x++)
            for (int z = Math.floorDiv(area.z() - REACH, TILE); z <= Math.floorDiv(area.endZ() + REACH, TILE); z++) out.add(new Tile(seed, x, z));
        return out;
    }

    private static List<PlotRect> generated(ChunkGenerator generator, Tile tile) {
        var out = new ArrayList<>(OutlanderMines.within(generator, tile.seed(), new PlotRect(tile.x() * TILE, tile.z() * TILE, TILE, TILE)));
        var uniques = generator.getUniquePrefabs(tile.seed());
        if (uniques != null) for (var unique : uniques) {
            var at = unique.getPosition();
            if (!isTemple(unique.getPrefabSupplier().getPrefabKey()) || !inside(tile, at.x(), at.z())) continue;
            // The entrance's own bounds also hold the loose bridges around it, which stay claimable.
            var building = PrefabBufferUtil.getCached(unique.getPrefabSupplier().getPath());
            var turn = unique.getRotation();
            out.add(rect(at.x() + building.getMinX(turn), at.z() + building.getMinZ(turn), at.x() + building.getMaxX(turn), at.z() + building.getMaxZ(turn)));
        }
        int middleX = tile.x() * TILE + TILE / 2, middleZ = tile.z() * TILE + TILE / 2;
        var scattered = PrefabPatternSearchUtil.search(generator, tile.seed(), middleX, middleZ, TILE, TEMPLES, MOST_PER_SEARCH);
        scattered.removeIf(entry -> !inside(tile, entry.getValue().x(), entry.getValue().z()));
        if (scattered.isEmpty()) return List.copyOf(out);
        var sizes = sizes(generator);
        for (var entry : scattered) {
            int[] size = sizes.get(plain(entry.getKey()));
            var at = entry.getValue();
            if (size != null) out.add(rect(at.x() + size[0], at.z() + size[1], at.x() + size[2], at.z() + size[3]));
        }
        return List.copyOf(out);
    }

    /** How far each kind of scattered entrance reaches from its middle: low x, low z, high x, high z. */
    private static Map<String, int[]> sizes(ChunkGenerator generator) {
        var sizes = new HashMap<String, int[]>();
        for (var zone : generator.getZonePatternProvider().getZones()) for (var biome : zone.biomePatternGenerator().getBiomes()) {
            if (biome.getPrefabContainer() == null) continue;
            for (var entry : biome.getPrefabContainer().getEntries()) for (var supplier : entry.getPrefabs().internalKeys()) {
                if (!isTemple(supplier.getPrefabKey())) continue;
                var building = PrefabBufferUtil.getCached(supplier.getPath());
                var turns = entry.getPrefabPatternGenerator().getRotations();
                int[] size = sizes.computeIfAbsent(plain(supplier.getPrefabKey()), k -> new int[4]);
                for (var turn : turns == null ? PrefabRotation.values() : turns) {
                    size[0] = Math.min(size[0], building.getMinX(turn));
                    size[1] = Math.min(size[1], building.getMinZ(turn));
                    size[2] = Math.max(size[2], building.getMaxX(turn));
                    size[3] = Math.max(size[3], building.getMaxZ(turn));
                }
            }
        }
        return sizes;
    }

    private static boolean inside(Tile tile, int x, int z) { return Math.floorDiv(x, TILE) == tile.x() && Math.floorDiv(z, TILE) == tile.z(); }

    static PlotRect rect(int lowX, int lowZ, int highX, int highZ) { return new PlotRect(lowX, lowZ, highX - lowX + 1, highZ - lowZ + 1); }

    static boolean isTemple(String prefab) {
        String key = plain(prefab), temples = TEMPLES.toLowerCase(Locale.ROOT);
        return key.equals(temples) || key.startsWith(temples + ".");
    }

    private static String plain(String prefab) {
        String key = prefab.toLowerCase(Locale.ROOT);
        return key.endsWith(".*") ? key.substring(0, key.length() - 2) : key;
    }
}

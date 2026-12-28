package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.EterniaModPlugin;
import com.hexvane.eterniamod.claimmap.ClaimMapAssets;
import com.hexvane.eterniamod.claimmap.ClaimMapTiles;
import com.hexvane.eterniamod.runtime.RandomTeleport;
import com.hexvane.eterniamod.runtime.WorkerPools;
import com.hexvane.eterniamod.runtime.WorldDisplayNames;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The map behind the teleporter screen: one picture per adventure world. A single background worker copies chunk
 * pictures the world map already holds in memory, so it never makes land load or generate, and each chunk is copied once
 * per server run. Now and then it finishes a new picture and saves it. A player is sent the newest one as they enter the
 * world, so opening the screen fetches nothing.
 */
public final class PortalMaps {
    static final long PASS_SECONDS = 30;
    /** A world without a picture gets its first one early. After that a new one is made at most this often. */
    static final long FIRST_MILLIS = 3 * 60_000, NEXT_MILLIS = 30 * 60_000;
    private static final WorkerPools.Key<ScheduledExecutorService> WORK = WorkerPools.worldTimer("Eternia-teleporter-maps");

    /** A finished picture. Its name comes from what it shows, so a changed picture is never mistaken for an old one. */
    record Picture(String name, PortalMapArea area, byte[] png) {}
    private record Held(String name, PortalMapArea area) {}

    private static final class Land {
        final PortalMapCanvas canvas;
        long buildAt;
        Land(PortalMapCanvas canvas, long buildAt) { this.canvas = canvas; this.buildAt = buildAt; }
    }

    private final EterniaModPlugin plugin;
    private final Path folder;
    /** Worker only, and the thread that closes this once the worker has stopped. */
    private final Map<UUID, Land> lands = new HashMap<>();
    private final Set<UUID> offered = new HashSet<>();
    private final Map<UUID, Picture> pictures = new ConcurrentHashMap<>();
    /** The picture each online player has of each world. A player is here once they have arrived somewhere. */
    private final Map<UUID, Map<UUID, Held>> held = new ConcurrentHashMap<>();

    PortalMaps(EterniaModPlugin plugin) { this.plugin = plugin; this.folder = plugin.getDataDirectory().resolve("teleporter-maps"); }

    /** On unless the server owner turned it off. */
    public static boolean enabled(Map<String, String> settings) {
        return !Set.of("off", "false", "no").contains(settings.getOrDefault("ETERNIA_TELEPORTER_MAP", "on").strip().toLowerCase(Locale.ROOT));
    }

    void start() { WORK.get().scheduleWithFixedDelay(this::pass, 0, PASS_SECONDS, TimeUnit.SECONDS); }

    /** After the worker has stopped: keeps what was copied since the last picture. */
    void close() { for (var e : lands.entrySet()) if (e.getValue().canvas.changed()) finish(e.getKey(), e.getValue()); }

    private PortalMapArea area(World world) { return PortalMapArea.of(RandomTeleport.area(plugin, world.getName())); }
    private static UUID key(World world) { return world.getWorldConfig().getUuid(); }

    // ------------------------------------------------------------------------------------------------ worker

    private void pass() {
        var seen = new HashSet<UUID>();
        for (World world : Universe.get().getWorlds().values()) {
            try {
                if (!PortalPlacement.allowedIn(world)) continue;
                UUID id = key(world); seen.add(id);
                var area = area(world); var land = lands.get(id);
                if (land == null || !land.canvas.area.equals(area)) lands.put(id, land = open(id, area));
                if (world.getPlayerCount() > 0) copy(world, land.canvas);
                if (land.canvas.changed() && System.currentTimeMillis() >= land.buildAt) finish(id, land);
                if (!offered.contains(id)) offer(world, id);
            } catch (RuntimeException | IOException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not update the teleporter map of %s", world.getName());
            }
        }
        // A world that closed keeps its file, not its memory.
        for (var gone : lands.entrySet().stream().filter(e -> !seen.contains(e.getKey())).toList()) {
            if (gone.getValue().canvas.changed()) finish(gone.getKey(), gone.getValue());
            lands.remove(gone.getKey()); pictures.remove(gone.getKey()); offered.remove(gone.getKey());
        }
    }

    /**
     * The first picture since the server started can be ready after players are, as when everyone rejoins at once. Those
     * who have none get it now. Later ones wait for the next time a player enters, so nobody is sent a picture mid game.
     */
    private void offer(World world, UUID id) {
        if (pictures.get(id) == null) return;
        offered.add(id);
        hand(world, id, false);
    }

    private void hand(World world, UUID id, boolean newer) {
        world.execute(() -> {
            for (var player : world.getPlayerRefs()) {
                var mine = held.get(player.getUuid());
                if (mine != null && (newer || !mine.containsKey(id))) entered(world, player);
            }
        });
    }

    /**
     * Staff asked for new maps now: copies the land again in every adventure world with players, and gives the result to
     * the players there. Any thread. The answer is for whoever asked.
     */
    CompletableFuture<String> refresh() { return CompletableFuture.supplyAsync(this::refreshNow, WORK.get()); }

    private String refreshNow() {
        var lines = new ArrayList<String>();
        for (World world : Universe.get().getWorlds().values()) {
            if (!PortalPlacement.allowedIn(world) || world.getPlayerCount() == 0) continue;
            String name = WorldDisplayNames.name(world.getName());
            try {
                UUID id = key(world); var area = area(world); var land = lands.get(id);
                if (land == null || !land.canvas.area.equals(area)) lands.put(id, land = open(id, area));
                land.canvas.recopy(); copy(world, land.canvas);
                if (!land.canvas.copiedAny()) { lines.add(name + " has no map yet. Walk around for a moment, then try again."); continue; }
                if (!finish(id, land)) { lines.add("The map of " + name + " could not be saved. The server log says why."); continue; }
                offered.add(id); hand(world, id, true);
                lines.add("The teleporter map of " + name + " is up to date. Open the teleporter again to see it.");
            } catch (RuntimeException | IOException failure) {
                plugin.getLogger().atWarning().withCause(failure).log("Could not refresh the teleporter map of %s", world.getName());
                lines.add("The map of " + name + " could not be made. The server log says why.");
            }
        }
        return lines.isEmpty() ? "Nobody is in an adventure world. Go to one and try again." : String.join("\n", lines);
    }

    private static void copy(World world, PortalMapCanvas canvas) {
        var maps = world.getWorldMapManager();
        if (!maps.isWorldMapEnabled()) return;
        for (int i = canvas.nextMissing(0); i >= 0; i = canvas.nextMissing(i + 1)) {
            var image = maps.getImageIfInMemory(canvas.chunkX(i), canvas.chunkZ(i));
            var tile = image == null ? null : ClaimMapTiles.decode(image);
            if (tile != null) canvas.copy(i, tile);
        }
    }

    private Land open(UUID world, PortalMapArea area) throws IOException {
        var canvas = new PortalMapCanvas(area); var file = file(world, area);
        pictures.remove(world);
        boolean restored = false;
        if (Files.exists(file)) try {
            byte[] png = Files.readAllBytes(file);
            restored = canvas.restore(png);
            if (restored) pictures.put(world, new Picture(name(png), area, png));
        } catch (IOException | RuntimeException broken) {
            plugin.getLogger().atWarning().withCause(broken).log("Starting the teleporter map in %s over", file);
            canvas = new PortalMapCanvas(area);
        }
        return new Land(canvas, System.currentTimeMillis() + (restored ? NEXT_MILLIS : FIRST_MILLIS));
    }

    private boolean finish(UUID world, Land land) {
        try {
            byte[] png = land.canvas.png();
            land.buildAt = System.currentTimeMillis() + NEXT_MILLIS;
            pictures.put(world, new Picture(name(png), land.canvas.area, png));
            Files.createDirectories(folder);
            var file = file(world, land.canvas.area); var draft = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(draft, png);
            Files.move(draft, file, StandardCopyOption.REPLACE_EXISTING);
            plugin.getLogger().atInfo().log("Teleporter map saved: %s, %s KB", file.getFileName(), png.length / 1024);
            return true;
        } catch (IOException | RuntimeException failure) {
            plugin.getLogger().atWarning().withCause(failure).log("Could not save the teleporter map of world %s", world);
            return false;
        }
    }

    private Path file(UUID world, PortalMapArea area) { return folder.resolve(world + "_" + area.x0() + "_" + area.z0() + "_" + area.scale() + ".png"); }

    /** The folder is where the client is known to take pictures from while playing, as the Home map does. */
    static String name(byte[] png) {
        try { return "Icons/ItemsGenerated/EterniaMod_TeleporterMap_" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png), 0, 10) + ".png"; }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    // ------------------------------------------------------------------------------------------------ players

    /** World thread: a player has arrived in this world. */
    void entered(World world, PlayerRef player) {
        if (!PortalPlacement.allowedIn(world)) return;
        var mine = held.computeIfAbsent(player.getUuid(), k -> new ConcurrentHashMap<>());
        UUID id = key(world); var picture = pictures.get(id);
        if (picture == null) return;
        var old = mine.get(id);
        if (old != null && old.name().equals(picture.name())) return;
        ClaimMapAssets.send(player, picture.name(), picture.png());
        mine.put(id, new Held(picture.name(), picture.area()));
    }

    void forget(UUID player) { held.remove(player); }

    /** World thread. The map as this player has it. Null outside adventure worlds. */
    PortalScreen.MapView view(World world, UUID player) {
        if (!PortalPlacement.allowedIn(world)) return null;
        var mine = held.getOrDefault(player, Map.of()).get(key(world));
        return mine == null ? new PortalScreen.MapView(area(world), null) : new PortalScreen.MapView(mine.area(), mine.name());
    }
}

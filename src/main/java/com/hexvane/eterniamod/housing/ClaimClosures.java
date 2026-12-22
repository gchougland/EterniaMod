package com.hexvane.eterniamod.housing;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Worlds where staff closed claiming: no new plots, no packed plots set down and no plots grown. Plots already there
 * stay as they are and can still be packed. Reads are memory only, so any thread may ask; {@link #set} writes a file
 * and must run off the world threads.
 */
public final class ClaimClosures {
    private record FileData(int version, Set<String> worlds) {}
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;
    private volatile Set<String> closed = Set.of();

    public ClaimClosures(Path file) { this.file = Objects.requireNonNull(file); }

    public synchronized void load() throws IOException {
        if (!Files.exists(file)) return;
        try {
            var data = JSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), FileData.class);
            if (data == null || data.version() != 1 || data.worlds() == null) throw new IllegalArgumentException("Invalid closed claims schema");
            closed = Set.copyOf(data.worlds());
        } catch (RuntimeException failure) {
            throw new IOException("Invalid closed claims file: " + failure.getMessage(), failure);
        }
    }

    public boolean isClosed(String world) { return closed.contains(world); }

    /** Takes effect at once, then saves. False when the world already was that way. */
    public synchronized boolean set(String world, boolean close) throws IOException {
        var next = new TreeSet<>(closed);
        if (!(close ? next.add(Objects.requireNonNull(world)) : next.remove(world))) return false;
        var before = closed;
        closed = Set.copyOf(next);
        Path pending = file.resolveSibling(file.getFileName() + ".pending-" + UUID.randomUUID());
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(pending, JSON.toJson(new FileData(1, next)), StandardCharsets.UTF_8);
            Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            closed = before;
            throw failure;
        } finally {
            Files.deleteIfExists(pending);
        }
        return true;
    }
}

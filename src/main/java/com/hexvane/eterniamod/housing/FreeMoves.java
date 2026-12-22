package com.hexvane.eterniamod.housing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Whether players may move and pack plots without a move credit. On while a small marker file exists, so it survives
 * restarts. Reads are memory only; {@link #set} touches the disk and must run off the world threads.
 */
public final class FreeMoves {
    private final Path marker;
    private volatile boolean on;

    public FreeMoves(Path marker) { this.marker = Objects.requireNonNull(marker); on = Files.exists(marker); }

    public boolean on() { return on; }

    /** False when it already was that way. */
    public synchronized boolean set(boolean free) throws IOException {
        if (on == free) return false;
        if (free) {
            Files.createDirectories(marker.toAbsolutePath().getParent());
            Files.writeString(marker, "Plot moves are free while this file exists.");
        } else Files.deleteIfExists(marker);
        on = free;
        return true;
    }
}

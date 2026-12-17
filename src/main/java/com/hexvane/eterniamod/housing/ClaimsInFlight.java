package com.hexvane.eterniamod.housing;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Claims and set downs still running, by player and by packed home. The claim map's own "working" flag ends when the
 * page closes, so without this a player who closes and reopens the map can start a second set down of the same home
 * while the first is still running; the second then fails with a frightening message although the home lands.
 * Any thread.
 */
final class ClaimsInFlight {
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();

    /** Marks every non-null key as running, or none of them when one already is. True when the caller may go ahead. */
    synchronized boolean tryStart(UUID... keys) {
        List<UUID> wanted = java.util.Arrays.stream(keys).filter(Objects::nonNull).distinct().toList();
        if (wanted.stream().anyMatch(running::contains)) return false;
        running.addAll(wanted);
        return true;
    }

    /** Ends what {@link #tryStart} started. */
    synchronized void finish(UUID... keys) {
        for (UUID key : keys) if (key != null) running.remove(key);
    }

    boolean isRunning(UUID key) {
        return key != null && running.contains(key);
    }
}

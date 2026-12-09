package com.hexvane.eterniamod.hexmap;

import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.WorldMapTracker;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import javax.annotation.Nonnull;

/**
 * Which of some map tiles the engine's {@link WorldMapTracker} has already sent to a player. Since Update 8 the
 * tracker answers this itself ({@link WorldMapTracker#addTrackedCandidates}) under its own lock, without scanning
 * every tile the client holds.
 */
final class MapTilesOnClient {
    private MapTilesOnClient() {}

    /** The chunk indices among {@code sets} whose tiles are on the player's client (empty when unknown). Any thread. */
    @Nonnull
    static LongSet of(@Nonnull PlayerRef player, @Nonnull LongSet... sets) {
        LongSet tracked = new LongOpenHashSet();
        WorldMapTracker tracker = player.getWorldMapTracker();
        if (tracker == null) return tracked;
        LongSet candidates = new LongOpenHashSet();
        for (LongSet set : sets) candidates.addAll(set);
        if (!candidates.isEmpty()) tracker.addTrackedCandidates(candidates, tracked);
        return tracked;
    }
}

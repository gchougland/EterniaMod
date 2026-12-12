package com.hexvane.eterniamod.hexmap;

import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.WorldMapTracker;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.function.LongPredicate;
import javax.annotation.Nonnull;

/**
 * Which of some map tiles the engine's {@link WorldMapTracker} has already sent to a player. Since Update 8 the
 * tracker answers this itself ({@link WorldMapTracker#addTrackedCandidates}) under its own lock, without scanning
 * every tile the client holds.
 *
 * <p>"Tracked" also covers tiles the tracker has only asked for. Their image lands in the server's map cache up to a
 * map tick (or, while the player's map channel is full, much longer) before the tracker sends it, and then the plain
 * image goes out over anything painted in between. So a tile the tracker is still waiting on is left out here: the
 * overlay forgets it and paints it once the plain tile has really been sent.
 */
final class MapTilesOnClient {
    private MapTilesOnClient() {}

    /** The chunk indices among {@code sets} whose tiles are on the player's client (empty when unknown). Any thread. */
    @Nonnull
    static LongSet of(@Nonnull PlayerRef player, @Nonnull LongSet... sets) {
        WorldMapTracker tracker = player.getWorldMapTracker();
        LongSet tracked = tracked(player, sets);
        return tracker == null ? tracked : withoutPending(tracked, tracker::isImageRequested);
    }

    /** Like {@link #of}, but also the tiles the tracker is still waiting to send (a redraw in progress). Any thread. */
    @Nonnull
    static LongSet tracked(@Nonnull PlayerRef player, @Nonnull LongSet... sets) {
        LongSet tracked = new LongOpenHashSet();
        WorldMapTracker tracker = player.getWorldMapTracker();
        if (tracker == null) return tracked;
        LongSet candidates = new LongOpenHashSet();
        for (LongSet set : sets) candidates.addAll(set);
        if (!candidates.isEmpty()) tracker.addTrackedCandidates(candidates, tracked);
        return tracked;
    }

    /** Removes the tiles the tracker is still waiting to send; returns {@code tracked}. */
    @Nonnull
    static LongSet withoutPending(@Nonnull LongSet tracked, @Nonnull LongPredicate requested) {
        tracked.removeIf(requested::test);
        return tracked;
    }
}

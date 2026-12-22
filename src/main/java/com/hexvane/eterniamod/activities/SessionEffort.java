package com.hexvane.eterniamod.activities;

import com.hexvane.eterniamod.domain.SeasonService.ActivityKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Turns about one sample a second per player into travel and playtime credit. Only whole units leave this class, at
 * most one of each kind a minute for a player who is online; the rest waits in memory, also for a player who leaves and
 * comes back while the server runs. Time stops counting once a player has done nothing for {@link #AWAY_NANOS}.
 * Never blocks on anything but its own short lock.
 */
final class SessionEffort {
    static final long BLOCKS_PER_UNIT = 100, MINUTES_PER_UNIT = 10;
    private static final long SECOND = 1_000_000_000L;
    static final long AWAY_NANOS = 180 * SECOND;
    /** A longer silence between samples (a stall, or time offline) is not played time. */
    static final long MAX_GAP_NANOS = 10 * SECOND;
    static final long EVENT_GAP_NANOS = 60 * SECOND;
    private static final long UNIT_NANOS = MINUTES_PER_UNIT * 60 * SECOND;
    /** Radians. Below this the head is still. */
    private static final double LOOK_STEP = 0.01;
    private static final double MOVE_STEP = 0.05;
    private static final int MAX_REMEMBERED = 4096;

    /** Whole units to pay: {@code quantity} blocks for TRAVEL, active minutes for PLAYTIME. */
    record Earned(UUID player, ActivityKind kind, long quantity) {}

    /** Where a player is and what drives them. {@code ownMovement} is what their own legs (or the mount they steer) do;
     * {@code riding} means something else can turn or carry them. */
    record Pose(double x, double y, double z, double yaw, double pitch, boolean ownMovement, boolean riding) {}

    private static final class Session {
        boolean online;
        Pose pose;
        long sampledAt, activeAt, playedNanos, blocks, travelSentAt, playSentAt;
        boolean travelSent, playSent;
    }

    private final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private boolean closed;

    /** One sample. {@code blocks} is the distance already judged honest (no teleports). Returns what is due now. */
    synchronized List<Earned> sample(UUID player, long now, Pose pose, long blocks) {
        if (closed) return List.of();
        var s = sessions.computeIfAbsent(player, id -> new Session());
        if (!s.online || s.pose == null) { s.online = true; s.activeAt = now; }
        else {
            if (active(s.pose, pose)) s.activeAt = now;
            long passed = now - s.sampledAt;
            if (passed > 0 && passed <= MAX_GAP_NANOS && now - s.activeAt <= AWAY_NANOS) s.playedNanos += passed;
        }
        s.pose = pose; s.sampledAt = now; s.blocks += Math.max(0, blocks);
        var due = new ArrayList<Earned>(2);
        if (s.blocks >= BLOCKS_PER_UNIT && (!s.travelSent || now - s.travelSentAt >= EVENT_GAP_NANOS)) {
            s.travelSent = true; s.travelSentAt = now; takeTravel(player, s, due);
        }
        if (s.playedNanos >= UNIT_NANOS && (!s.playSent || now - s.playSentAt >= EVENT_GAP_NANOS)) {
            s.playSent = true; s.playSentAt = now; takePlay(player, s, due);
        }
        return due;
    }

    /** Being carried, pushed or washed along changes the position but neither the look nor the player's own movement. */
    static boolean active(Pose before, Pose after) {
        double dx = after.x - before.x, dy = after.y - before.y, dz = after.z - before.z;
        boolean moved = dx * dx + dy * dy + dz * dz >= MOVE_STEP * MOVE_STEP;
        if (moved && after.ownMovement) return true;
        boolean looked = turn(before.yaw, after.yaw) >= LOOK_STEP || Math.abs(after.pitch - before.pitch) >= LOOK_STEP;
        // A turning ride turns its rider's head too.
        return looked && !(after.riding && moved);
    }
    private static double turn(double from, double to) { return Math.abs(Math.IEEEremainder(to - from, 2 * Math.PI)); }

    /** The player did something with their hands. */
    synchronized void acted(UUID player, long now) {
        var s = sessions.get(player);
        if (s != null && s.online) s.activeAt = now;
    }

    /** Creative play: nothing counts until the next sample. Earlier credit stays. */
    synchronized void pause(UUID player) {
        var s = sessions.get(player);
        if (s != null) s.pose = null;
    }

    /** The player left: whole units are paid, the remainder waits for them. */
    synchronized List<Earned> leave(UUID player) {
        var s = sessions.get(player);
        if (s == null || closed) return List.of();
        s.online = false; s.pose = null;
        var due = new ArrayList<Earned>(2);
        takeTravel(player, s, due); takePlay(player, s, due);
        if (sessions.size() > MAX_REMEMBERED) {
            var each = sessions.values().iterator();
            while (sessions.size() > MAX_REMEMBERED && each.hasNext()) if (!each.next().online) each.remove();
        }
        return due;
    }

    /** Shutdown: every whole unit still held, and nothing is accepted afterwards. */
    synchronized List<Earned> close() {
        closed = true;
        var due = new ArrayList<Earned>();
        sessions.forEach((player, s) -> { takeTravel(player, s, due); takePlay(player, s, due); });
        sessions.clear();
        return due;
    }

    /** The queue was full: keep the credit for a later sample. */
    synchronized void giveBack(Earned earned) {
        var s = sessions.get(earned.player());
        if (s == null) return;
        if (earned.kind() == ActivityKind.TRAVEL) s.blocks += earned.quantity();
        else s.playedNanos += earned.quantity() * 60 * SECOND;
    }

    private static void takeTravel(UUID player, Session s, List<Earned> due) {
        long units = s.blocks / BLOCKS_PER_UNIT; if (units == 0) return;
        s.blocks -= units * BLOCKS_PER_UNIT;
        due.add(new Earned(player, ActivityKind.TRAVEL, units * BLOCKS_PER_UNIT));
    }
    private static void takePlay(UUID player, Session s, List<Earned> due) {
        long units = s.playedNanos / UNIT_NANOS; if (units == 0) return;
        s.playedNanos -= units * UNIT_NANOS;
        due.add(new Earned(player, ActivityKind.PLAYTIME, units * MINUTES_PER_UNIT));
    }
}

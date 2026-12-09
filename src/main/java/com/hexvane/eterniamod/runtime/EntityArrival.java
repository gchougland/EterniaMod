package com.hexvane.eterniamod.runtime;

import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import java.util.Arrays;

/**
 * Which newly visible entities a player receives each tick, when more arrive than the budget allows. Hytale-free so it
 * can be tested.
 *
 * <p>Why: the client crashes (an IndexOutOfRangeException in its transparent entity pass, on 0.7) when thousands of
 * entities arrive at once, as when joining or teleporting into a busy area: the town square, or a home full of
 * decorations. Spreading arrivals over a few seconds avoids it whatever the area holds.
 */
public final class EntityArrival {
    /** New entities a player may receive per tick, normally. */
    public static final int BUDGET_PER_TICK = 40;
    /** New entities per tick in the first seconds after joining a world or teleporting, while the client settles. */
    public static final int SETTLING_BUDGET_PER_TICK = 10;

    private EntityArrival() {}

    /**
     * One player's gate. Since Update 8 the engine asks about each entity in view in turn rather than handing over the
     * whole set, so the gate cannot sort a tick's newcomers. Instead each tick admits newcomers no farther than the
     * {@code budget}-th nearest of those it held back the tick before, up to the budget. Players skip the distance
     * cutoff. So a crowded area still arrives nearest first, a tick behind, and nothing waits forever. One viewer's
     * questions come from one thread at a time.
     */
    public static final class Gate {
        private final DoubleArrayList held = new DoubleArrayList();
        private double cutoff = Double.POSITIVE_INFINITY;
        private int budget;
        private int admitted;

        /** Starts a tick: what was held back last tick sets how far this tick's newcomers may be. */
        public void startTick(int budget) {
            this.budget = budget;
            admitted = 0;
            if (held.size() > budget) {
                double[] distances = held.toDoubleArray();
                Arrays.sort(distances);
                cutoff = distances[Math.max(0, budget - 1)];
            } else {
                cutoff = Double.POSITIVE_INFINITY;
            }
            held.clear();
        }

        /** Whether an entity the player does not have yet may arrive this tick. */
        public boolean admit(double distanceSquared, boolean player) {
            if (admitted < budget && (player || distanceSquared <= cutoff)) {
                admitted++;
                return true;
            }
            held.add(distanceSquared);
            return false;
        }
    }
}

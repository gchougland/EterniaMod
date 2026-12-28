package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.worldborder.WorldBorders;

/**
 * The land one teleporter map shows: a fixed picture of a whole world, north up. {@code x0} and {@code z0} are the block
 * at its top left corner and {@code scale} is how many blocks one pixel covers, a power of two so every chunk fills whole
 * pixels.
 */
public record PortalMapArea(int x0, int z0, int scale) {
    public static final int WIDTH = 1312, HEIGHT = 752, CHUNK = 32;
    private static final int CLOSEST = 4, FARTHEST = 32;

    public PortalMapArea {
        if (Integer.bitCount(scale) != 1 || scale < 1 || scale > CHUNK) throw new IllegalArgumentException("Map scale " + scale);
        if (Math.floorMod(x0, CHUNK) != 0 || Math.floorMod(z0, CHUNK) != 0) throw new IllegalArgumentException("A map starts at a chunk corner");
    }

    /** The closest view that holds a whole border from north to south. Very large worlds show their middle. */
    static PortalMapArea of(WorldBorders.Border border) {
        int scale = CLOSEST;
        while (scale < FARTHEST && 2L * border.radius() > (long) HEIGHT * scale) scale *= 2;
        return new PortalMapArea(corner(border.centerX(), WIDTH * scale), corner(border.centerZ(), HEIGHT * scale), scale);
    }

    private static int corner(int centre, int blocks) { return Math.floorDiv(centre - blocks / 2 + CHUNK / 2, CHUNK) * CHUNK; }

    int chunksWide() { return WIDTH * scale / CHUNK; }
    int chunksHigh() { return HEIGHT * scale / CHUNK; }
    int chunkX0() { return x0 / CHUNK; }
    int chunkZ0() { return z0 / CHUNK; }
    /** Pixels along one side of a chunk. */
    int chunkPixels() { return CHUNK / scale; }

    /** A place on the picture. {@code beyond} is true when it lies outside and was moved to the nearest edge. */
    record Spot(int x, int y, boolean beyond) {}

    Spot spot(double x, double z) {
        double px = (x - x0) / scale, py = (z - z0) / scale;
        double cx = Math.max(0, Math.min(WIDTH, px)), cy = Math.max(0, Math.min(HEIGHT, py));
        return new Spot((int) Math.round(cx), (int) Math.round(cy), cx != px || cy != py);
    }
}

package com.hexvane.eterniamod.portals;

import com.hexvane.eterniamod.claimmap.ClaimMapRenderer.Tile;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import javax.imageio.ImageIO;

/** The land of one world as a picture, filled in one chunk at a time. Used by one thread at a time. */
final class PortalMapCanvas {
    /** One colour of the 256 is kept for land nobody has mapped, which stays see through. */
    private static final int COLOURS = 255, BINS = 1 << 15;
    /** How far a chunk's colours may sit from the last picture, on average, before a new picture is worth sending. */
    private static final int CLEARLY_DIFFERENT = 8;

    final PortalMapArea area;
    private final int[] pixels = new int[PortalMapArea.WIDTH * PortalMapArea.HEIGHT];
    private final BitSet copied;
    private boolean changed;

    PortalMapCanvas(PortalMapArea area) { this.area = area; copied = new BitSet(area.chunksWide() * area.chunksHigh()); }

    /** Chunks still to copy since the server started, as positions for {@link #chunkX} and {@link #chunkZ}. */
    int nextMissing(int from) { int i = copied.nextClearBit(from); return i < area.chunksWide() * area.chunksHigh() ? i : -1; }
    int chunkX(int i) { return area.chunkX0() + i % area.chunksWide(); }
    int chunkZ(int i) { return area.chunkZ0() + i / area.chunksWide(); }

    /**
     * Shrinks one chunk of the world map onto the picture. The colours are always kept, but only new land or a clear
     * difference asks for a new picture: a saved one has fewer colours, so after a restart the same land is slightly off.
     */
    void copy(int i, Tile tile) {
        int size = area.chunkPixels(), moved = 0, left = i % area.chunksWide() * size, top = i / area.chunksWide() * size;
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
            int x0 = x * tile.width() / size, x1 = Math.max(x0 + 1, (x + 1) * tile.width() / size), y0 = y * tile.height() / size, y1 = Math.max(y0 + 1, (y + 1) * tile.height() / size);
            int r = 0, g = 0, b = 0, n = 0;
            for (int ty = y0; ty < y1; ty++) for (int tx = x0; tx < x1; tx++) { int c = tile.argb()[ty * tile.width() + tx]; r += c >> 16 & 255; g += c >> 8 & 255; b += c & 255; n++; }
            int at = (top + y) * PortalMapArea.WIDTH + left + x, colour = 0xFF000000 | r / n << 16 | g / n << 8 | b / n;
            if (pixels[at] == 0) changed = true;
            else moved += difference(pixels[at], colour);
            pixels[at] = colour;
        }
        if (moved > CLEARLY_DIFFERENT * size * size) changed = true;
        copied.set(i);
    }

    private static int difference(int a, int b) {
        return (Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) + Math.abs((a & 255) - (b & 255))) / 3;
    }

    boolean changed() { return changed; }

    /** Every chunk is to be copied again, over what is there now. */
    void recopy() { copied.clear(); }
    /** Whether any chunk was copied since the server started or since {@link #recopy}. */
    boolean copiedAny() { return !copied.isEmpty(); }

    /** Puts an earlier picture back. False when it does not fit. */
    boolean restore(byte[] png) throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(png));
        if (image == null || image.getWidth() != PortalMapArea.WIDTH || image.getHeight() != PortalMapArea.HEIGHT) return false;
        image.getRGB(0, 0, PortalMapArea.WIDTH, PortalMapArea.HEIGHT, pixels, 0, PortalMapArea.WIDTH);
        for (int i = 0; i < pixels.length; i++) if (pixels[i] >>> 24 == 0) pixels[i] = 0;
        return true;
    }

    /** The finished picture, with at most 256 colours to keep the download small. */
    byte[] png() throws IOException {
        int[] count = new int[BINS]; long[] red = new long[BINS], green = new long[BINS], blue = new long[BINS];
        for (int c : pixels) if (c != 0) { int b = bin(c); count[b]++; red[b] += c >> 16 & 255; green[b] += c >> 8 & 255; blue[b] += c & 255; }
        byte[] match = new byte[BINS]; int[] palette = new int[256];
        int used = 1;
        for (var box : boxes(count)) {
            long n = 0, r = 0, g = 0, b = 0;
            for (int at : box) { n += count[at]; r += red[at]; g += green[at]; b += blue[at]; match[at] = (byte) used; }
            palette[used++] = 0xFF000000 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
        }
        var image = new BufferedImage(PortalMapArea.WIDTH, PortalMapArea.HEIGHT, BufferedImage.TYPE_BYTE_INDEXED, new IndexColorModel(8, 256, palette, 0, true, 0, java.awt.image.DataBuffer.TYPE_BYTE));
        byte[] out = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < pixels.length; i++) out[i] = pixels[i] == 0 ? 0 : match[bin(pixels[i])];
        var bytes = new ByteArrayOutputStream(1 << 19);
        if (!ImageIO.write(image, "png", bytes)) throw new IOException("No PNG writer");
        changed = false;
        return bytes.toByteArray();
    }

    private static int bin(int c) { return (c >> 19 & 31) << 10 | (c >> 11 & 31) << 5 | c >> 3 & 31; }

    /** Splits the colours in use into groups, always halving the group that holds the most land and is not one colour. */
    private static List<int[]> boxes(int[] count) {
        int[] all = java.util.stream.IntStream.range(0, BINS).filter(i -> count[i] > 0).toArray();
        if (all.length == 0) return List.of();
        record Box(int[] bins, long weight) {}
        var open = new PriorityQueue<Box>(Comparator.comparingLong((Box b) -> -b.weight())); var done = new ArrayList<int[]>();
        open.add(new Box(all, 1));
        while (!open.isEmpty() && open.size() + done.size() < COLOURS) {
            int[] bins = open.poll().bins();
            if (bins.length == 1) { done.add(bins); continue; }
            int shift = widest(bins);
            var sorted = Arrays.stream(bins).boxed().sorted(Comparator.comparingInt((Integer b) -> b >> shift & 31).thenComparing(b -> b)).mapToInt(Integer::intValue).toArray();
            long total = 0, half = 0; for (int b : sorted) total += count[b];
            int cut = 0; while (cut < sorted.length - 1 && (cut == 0 || half + count[sorted[cut]] <= total / 2)) half += count[sorted[cut++]];
            for (int[] part : new int[][] {Arrays.copyOfRange(sorted, 0, cut), Arrays.copyOfRange(sorted, cut, sorted.length)}) {
                long weight = 0; for (int b : part) weight += count[b];
                open.add(new Box(part, weight * (1 + spread(part, widest(part)))));
            }
        }
        for (var box : open) done.add(box.bins());
        return done;
    }

    private static int spread(int[] bins, int shift) { int low = 31, high = 0; for (int b : bins) { int v = b >> shift & 31; low = Math.min(low, v); high = Math.max(high, v); } return high - low; }
    private static int widest(int[] bins) { int best = 0; for (int s : new int[] {5, 10}) if (spread(bins, s) > spread(bins, best)) best = s; return best; }
}

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.regex.*;
import javax.imageio.ImageIO;

/**
 * Writes the pictures that float over players' heads into the mod's pack: one rank badge per rank, and the guild sigil
 * as white layers that the game tints per guild. Run from the repository root:
 * {@code java scripts/nameplates/PlateArt.java .}
 *
 * <p>The output is deterministic, so running it twice changes nothing. NameplateArtTest checks that every rank and
 * every banner choice has its files, so a new rank, pattern or emblem fails the build until this is run again.
 *
 * <p>A particle sprite is {@code Scale x pixels / 32} blocks wide and always faces the camera, but it can't be moved
 * sideways towards the camera's left. So each sigil layer is drawn at the left of a clear picture twice as wide as its
 * distance from the middle: the picture faces the viewer, so the sigil always sits left of the name. Names differ in
 * width, so the layers come in a few widths ("buckets"), picked from the name's length at runtime.
 */
public final class PlateArt {
    /** Capital letter height of the game's name text, in blocks. Measured in game on 2026-12-22. */
    static final double NAME_CAP = 0.1225;
    /** Height of a badge's capitals in blocks. Smaller than the name's, so the badge reads as a mark above it. */
    static final double BADGE_CAP = 0.087;
    /** The sigil is this many capital heights tall, as on the approved drawing. */
    static final double SIGIL_TALL = 1.7;
    static final int SIGIL_PX = 28;
    /** Gap between the sigil and the name's first letter, in capital heights. */
    static final double SIGIL_GAP = 0.45;
    /** Half the name's width, in blocks, that each bucket is drawn for. */
    static final double[] BUCKETS = {0.18, 0.30, 0.42, 0.58, 0.86};
    /** Badges are drawn large, then shrunk to this share, which keeps them sharp up close without wasting space. */
    static final double BADGE_SHRINK = 0.6;

    static final String[][] RANKS = {
        {"admin", "staff", "Admin"}, {"mod", "staff", "Mod"}, {"builder", "staff", "Builder"},
        {"streamer", "streamer", "Streamer"}, {"founder", "founder", "Founder"}, {"wanderer", "wanderer", "Wanderer"},
        {"starborn", "settler", "Settler"}, {"celestial", "steward", "Steward"}, {"cosmic", "elder", "Elder"},
        {"eternal", "eternal", "Eternal"}};

    static Path res;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        res = root.resolve("src/main/resources");
        TitleArt.root = root;
        TitleArt.cinzel = Font.createFont(Font.TRUETYPE_FONT, root.resolve("website/web/fonts/Cinzel.ttf").toFile());
        TitleArt.sans = Font.createFont(Font.TRUETYPE_FONT, root.resolve("website/web/fonts/SourceSans3.ttf").toFile());
        Path pics = res.resolve("Common/Particles/Eternia/Nameplates"), fx = res.resolve("Server/Particles/Eternia/Nameplates");
        clear(pics); clear(fx);
        Files.createDirectories(pics.resolve("Sigil"));
        Files.createDirectories(fx.resolve("Sigil"));
        Map<String, String> colours = rankColours(root);
        StringBuilder index = new StringBuilder("{\n  \"$Comment\": \"Written by scripts/nameplates/PlateArt.java. Sizes in blocks.\",\n");
        index.append("  \"NameCap\": ").append(NAME_CAP).append(",\n  \"Badges\": {\n");
        double badgeCapPx = TitleArt.titleCap() * BADGE_SHRINK;
        for (int i = 0; i < RANKS.length; i++) {
            String[] r = RANKS[i];
            BufferedImage big = TitleArt.title(new TitleArt.Design(r[1], r[2], r[2], colours.get(r[0]), ""));
            BufferedImage img = trim(shrink(big, BADGE_SHRINK)), sheet = sheet(img);
            String tex = "Badge_" + cap(r[0]);
            png(sheet, pics.resolve(tex + ".png"));
            double blocksPerPx = BADGE_CAP / badgeCapPx;
            double w = img.getWidth() * blocksPerPx, h = img.getHeight() * blocksPerPx;
            effect(fx, "Eternia_Badge_" + cap(r[0]), "Particles/Eternia/Nameplates/" + tex + ".png", sheet.getWidth(), sheet.getWidth() * blocksPerPx, "#ffffff", 0);
            index.append(String.format(Locale.ROOT, "    \"%s\": { \"Width\": %.4f, \"Height\": %.4f }%s\n", r[0], w, h, i + 1 < RANKS.length ? "," : ""));
        }
        index.append("  },\n");

        // ---- sigil layers ----
        Path banner = res.resolve("Common/UI/Custom/EterniaMod/Guild/Banner");
        BufferedImage field = ImageIO.read(banner.resolve("Field@2x.png").toFile());
        int fw = field.getWidth(), fh = field.getHeight();
        int sh = SIGIL_PX, sw = (int) Math.round(sh * (double) fw / fh), pad = 2;
        double sigilBlocks = NAME_CAP * SIGIL_TALL, blocksPerPx = sigilBlocks / sh;
        Map<String, BufferedImage> layers = new LinkedHashMap<>();
        layers.put("Rim", rim(field, sw, sh, pad));
        layers.put("Field", fit(field, sw, sh, pad, 0, 0));
        BufferedImage overlay = new BufferedImage(fw, fh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D og = TitleArt.gfx(overlay);
        og.drawImage(ImageIO.read(banner.resolve("Shade@2x.png").toFile()), 0, 0, null);
        og.drawImage(ImageIO.read(banner.resolve("Trim@2x.png").toFile()), 0, 0, null);
        og.dispose();
        List<String> patterns = new ArrayList<>(), emblems = new ArrayList<>();
        try (var files = Files.list(banner)) {
            for (Path p : files.sorted().toList()) {
                String n = p.getFileName().toString();
                Matcher m = Pattern.compile("(Pattern|Emblem)_([a-z_]+)@2x\\.png").matcher(n);
                if (!m.matches()) continue;
                BufferedImage src = ImageIO.read(p.toFile());
                if (m.group(1).equals("Pattern")) { patterns.add(m.group(2)); layers.put("P_" + words(m.group(2)), fit(src, sw, sh, pad, 0, 0)); }
                else { emblems.add(m.group(2)); layers.put("E_" + words(m.group(2)), fit(src, sw, sh, pad, 3 / 16.0, 1 / 4.0)); }
            }
        }
        layers.put("Overlay", fit(overlay, sw, sh, pad, 0, 0));
        index.append(String.format(Locale.ROOT, "  \"Sigil\": { \"Height\": %.4f, \"Width\": %.4f, \"Gap\": %.4f },\n", sigilBlocks, sw * blocksPerPx, SIGIL_GAP * NAME_CAP));
        index.append("  \"Buckets\": [");
        long area = 0;
        for (int b = 0; b < BUCKETS.length; b++) {
            double fromMiddle = BUCKETS[b] + SIGIL_GAP * NAME_CAP + (sw / 2.0) * blocksPerPx;
            int offPx = (int) Math.round(fromMiddle / blocksPerPx);
            int lw = sw + 2 * pad, cw = sheetSide(2 * (offPx + lw / 2) + 2);
            for (var layer : layers.entrySet()) {
                BufferedImage canvas = new BufferedImage(cw, sh + 2 * pad, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = canvas.createGraphics();
                g.drawImage(layer.getValue(), cw / 2 - offPx - lw / 2, 0, null);
                g.dispose();
                String tex = "B" + b + "_" + layer.getKey();
                png(canvas, pics.resolve("Sigil/" + tex + ".png"));
                area += (long) canvas.getWidth() * canvas.getHeight();
                boolean tinted = !layer.getKey().equals("Rim") && !layer.getKey().equals("Overlay");
                double depth = switch (layer.getKey().charAt(0)) { case 'R' -> 0; case 'F' -> -0.002; case 'P' -> -0.004; case 'E' -> -0.006; default -> -0.008; };
                effect(fx.resolve("Sigil"), "Eternia_Sigil_" + tex, "Particles/Eternia/Nameplates/Sigil/" + tex + ".png", cw, cw * blocksPerPx, tinted ? null : "#ffffff", depth);
            }
            index.append(String.format(Locale.ROOT, "%.2f", BUCKETS[b])).append(b + 1 < BUCKETS.length ? ", " : "");
        }
        index.append("],\n  \"Patterns\": ").append(json(patterns)).append(",\n  \"Emblems\": ").append(json(emblems)).append("\n}\n");
        Path indexFile = res.resolve("Server/EterniaMod/Nameplates/plates.json");
        Files.createDirectories(indexFile.getParent());
        Files.writeString(indexFile, index.toString(), StandardCharsets.UTF_8);
        System.out.printf("Badges %d, sigil layers %d x %d buckets, sigil pixels %d%n", RANKS.length, layers.size(), BUCKETS.length, area);
    }

    /** One particle system with one spawner that keeps a single still picture in place. */
    static void effect(Path dir, String id, String texture, int px, double blocksWide, String colour, double depth) throws IOException {
        double scale = blocksWide * 32.0 / px;
        String spawner = """
            {
              "ParticleRotationInfluence": "Billboard",
              "ParticleRotateWithSpawner": false,
              "TrailSpawnerPositionMultiplier": 0,
              "LightInfluence": 0,
              "MaxConcurrentParticles": 1,
              "ParticleLifeSpan": { "Min": 30, "Max": 30 },
              "SpawnRate": { "Min": 50, "Max": 50 },
              "RenderMode": "BlendLinear",
              "LinearFiltering": true,%s
              "Particle": {
                "Texture": "%s",
                "ScaleRatioConstraint": "OneToOne",
                "SoftParticles": "Disable",
                "Animation": { "0": { "Opacity": 1 }, "100": { "Opacity": 1 } },
                "InitialAnimationFrame": {
                  "Scale": { "X": { "Min": %.5f, "Max": %.5f } },%s
                  "Opacity": 1
                }
              }
            }
            """.formatted(depth == 0 ? "" : String.format(Locale.ROOT, "\n  \"CameraOffset\": %.3f,", depth), texture, scale, scale,
            colour == null ? "" : "\n      \"Color\": \"" + colour + "\",");
        Files.writeString(dir.resolve(id + "_Spawner.particlespawner"), spawner, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(id + ".particlesystem"),
            "{ \"Spawners\": [{ \"SpawnerId\": \"" + id + "_Spawner\" }], \"LifeSpan\": 0, \"CullDistance\": 48, \"BoundingRadius\": 1.5 }\n",
            StandardCharsets.UTF_8);
    }

    /** The client wants every picture side to be a multiple of 32: the next one up, with the art kept in the middle. */
    static int sheetSide(int px) { return Math.max(32, (px + 31) / 32 * 32); }

    /** Cuts the clear edges away, so the middle of the picture is the middle of what is seen. */
    static BufferedImage trim(BufferedImage art) {
        int x0 = art.getWidth(), y0 = art.getHeight(), x1 = -1, y1 = -1;
        for (int y = 0; y < art.getHeight(); y++) for (int x = 0; x < art.getWidth(); x++) {
            if (art.getRGB(x, y) >>> 24 < 8) continue;
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x); y1 = Math.max(y1, y);
        }
        return art.getSubimage(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    }

    static BufferedImage sheet(BufferedImage art) {
        BufferedImage out = new BufferedImage(sheetSide(art.getWidth()), sheetSide(art.getHeight()), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(art, (out.getWidth() - art.getWidth()) / 2, (out.getHeight() - art.getHeight()) / 2, null);
        g.dispose();
        return out;
    }

    /** A banner layer shrunk to the sigil's size, the emblem inset as the guild screens do. */
    static BufferedImage fit(BufferedImage src, int sw, int sh, int pad, double insetX, double insetY) {
        BufferedImage out = new BufferedImage(sw + 2 * pad, sh + 2 * pad, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = TitleArt.gfx(out);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        int ix = (int) Math.round(sw * insetX), iy = (int) Math.round(sh * insetY);
        g.drawImage(shrinkTo(src, sw - 2 * ix, sh - 2 * iy), pad + ix, pad + iy, null);
        g.dispose();
        return out;
    }

    /** A dark outline round the banner's shape, so it reads on any sky. Not tinted. */
    static BufferedImage rim(BufferedImage field, int sw, int sh, int pad) {
        BufferedImage shape = fit(field, sw, sh, pad, 0, 0), out = new BufferedImage(shape.getWidth(), shape.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < out.getHeight(); y++) for (int x = 0; x < out.getWidth(); x++) {
            int a = 0;
            for (int dy = -pad; dy <= pad; dy++) for (int dx = -pad; dx <= pad; dx++) {
                int xx = x + dx, yy = y + dy;
                if (dx * dx + dy * dy > pad * pad || xx < 0 || yy < 0 || xx >= out.getWidth() || yy >= out.getHeight()) continue;
                a = Math.max(a, shape.getRGB(xx, yy) >>> 24);
            }
            if (a > 0) out.setRGB(x, y, (Math.min(a, TitleArt.INK.getAlpha()) << 24) | (TitleArt.INK.getRGB() & 0xFFFFFF));
        }
        return out;
    }

    /** Halves the picture until it is near the size, then one smooth step: sharper than one big jump. */
    static BufferedImage shrinkTo(BufferedImage src, int w, int h) {
        BufferedImage cur = src;
        while (cur.getWidth() / 2 >= w && cur.getHeight() / 2 >= h) cur = step(cur, cur.getWidth() / 2, cur.getHeight() / 2);
        return step(cur, w, h);
    }

    static BufferedImage shrink(BufferedImage src, double k) {
        return shrinkTo(src, (int) Math.round(src.getWidth() * k), (int) Math.round(src.getHeight() * k));
    }

    static BufferedImage step(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    static void png(BufferedImage img, Path out) throws IOException {
        if (!ImageIO.write(img, "png", out.toFile())) throw new IOException("No PNG writer");
    }

    static void clear(Path dir) throws IOException {
        if (!Files.exists(dir)) { Files.createDirectories(dir); return; }
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) if (!p.equals(dir)) Files.delete(p);
        }
    }

    static Map<String, String> rankColours(Path root) throws IOException {
        String text = Files.readString(root.resolve("src/main/resources/Server/EterniaMod/Titles/colors.json"));
        Map<String, String> out = new HashMap<>();
        Matcher m = Pattern.compile("\"eternia:title/rank_([a-z]+)\"\\s*:\\s*\"(#[0-9a-fA-F]{6})\"").matcher(text);
        while (m.find()) out.put(m.group(1), m.group(2));
        for (String[] r : RANKS) if (!out.containsKey(r[0])) throw new IllegalStateException("No colour for rank " + r[0]);
        return out;
    }

    /** Asset keys capitalise every word: per_bend is Per_Bend. */
    static String words(String id) {
        StringBuilder out = new StringBuilder();
        for (String w : id.split("_")) out.append(out.isEmpty() ? "" : "_").append(cap(w));
        return out.toString();
    }

    static String cap(String id) { return Character.toUpperCase(id.charAt(0)) + id.substring(1); }

    static String json(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) sb.append(i == 0 ? "" : ", ").append('"').append(items.get(i)).append('"');
        return sb.append(']').toString();
    }
}

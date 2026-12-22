import java.awt.*;
import java.awt.font.GlyphVector;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Draws Eternia's title plates and guild sigils, and a concept sheet of them.
 * Run: java scripts/nameplates/TitleArt.java <repo root> <sheet.png>
 * The same drawing code will make the shipped pictures, so the sheet shows what players get.
 */
public final class TitleArt {
    static Path root;
    static Font cinzel, sans;
    static final Color INK = new Color(18, 12, 28, 235);

    public static void main(String[] args) throws Exception {
        root = Path.of(args[0]);
        cinzel = Font.createFont(Font.TRUETYPE_FONT, root.resolve("website/web/fonts/Cinzel.ttf").toFile());
        sans = Font.createFont(Font.TRUETYPE_FONT, root.resolve("website/web/fonts/SourceSans3.ttf").toFile());
        if (args.length > 2 && args[2].equals("founder")) founder(Path.of(args[1]), false);
        else if (args.length > 2 && args[2].equals("full")) founder(Path.of(args[1]), true);
        else if (args.length > 2 && args[2].equals("prowl")) example(Path.of(args[1]),
            new Design("basic", "", "Dragonslayer", "#ff7a45", ""), new Design("basic", "", "of the Hearth", "#f2a65a", ""),
            "Prowl", new Color(0xff7a45), sigil("#9e2b2b", "chevron", "#efe4c8", "swords", "#d8b66b"), "Red Chevron");
        else if (args.length > 2 && args[2].equals("ranked")) ranked(Path.of(args[1]));
        else sheet(Path.of(args[1]));
    }

    // ---- designs ------------------------------------------------------------------------------------------------

    record Design(String id, String label, String title, String colour, String note) {}

    static final List<Design> DESIGNS = List.of(
        new Design("basic", "Free titles", "Dragonslayer", "#ff7a45", "Every free title: its own colour, outline, a tapered line under it"),
        new Design("basic", "Free titles", "Of the Wolf Pack", "#e88ad4", ""),
        new Design("wanderer", "Wanderer", "Wanderer", "#a9c8a0", "Leaf sprigs either side"),
        new Design("settler", "Settler", "Settler", "#8fd3ff", "Metal letters, a star either side"),
        new Design("steward", "Steward", "Steward", "#b3a6ff", "Metal letters with small wings"),
        new Design("elder", "Elder", "Elder", "#ff8fd8", "Larger wings and a soft glow"),
        new Design("eternal", "Eternal", "Eternal", "#5ef2e6", "Cosmic glow, wings, stars (in game the stars drift)"),
        new Design("founder", "Founder", "Founder", "#ffd447", "Gold, laurels and the crown (in game a slow shimmer)"),
        new Design("staff", "Admin", "Admin", "#ff4d4d", "Staff: a shield badge in the staff colour"),
        new Design("staff", "Mod", "Mod", "#4da6ff", ""),
        new Design("staff", "Builder", "Builder", "#f0a35e", ""),
        new Design("streamer", "Streamer", "Streamer", "#a970ff", "Its own colour and a play badge"));

    static BufferedImage title(Design d) {
        Color c = Color.decode(d.colour());
        int W = 1100, H = 260;
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = gfx(img);
        double cx = W / 2.0, cy = H / 2.0 + 18;
        Font f = cinzel.deriveFont(Font.BOLD, 54f);
        Shape text = centred(g, f, d.title(), cx, cy);
        Rectangle2D b = text.getBounds2D();
        switch (d.id()) {
            case "basic" -> {
                underline(g, b, lighter(c, 0.15f));
                letters(g, text, b, lighter(c, 0.45f), c);
            }
            case "wanderer" -> {
                for (int s = -1; s <= 1; s += 2) sprig(g, side(b, s, 18), b.getCenterY(), s, new Color(150, 196, 120), lighter(c, 0.3f));
                underline(g, b, lighter(c, 0.1f));
                letters(g, text, b, lighter(c, 0.5f), c);
            }
            case "settler" -> {
                for (int s = -1; s <= 1; s += 2) star(g, side(b, s, 34), b.getCenterY(), 22, 4, new Color(255, 236, 160), new Color(230, 170, 60));
                underline(g, b, new Color(200, 215, 230));
                metal(g, text, b, new Color(255, 255, 255), new Color(185, 205, 225), c.darker());
            }
            case "steward" -> {
                for (int s = -1; s <= 1; s += 2) wing(g, side(b, s, 14), b.getCenterY() - 4, s, 0.8, lighter(c, 0.55f), c);
                metal(g, text, b, new Color(255, 250, 235), new Color(225, 205, 160), new Color(150, 115, 60));
            }
            case "elder" -> {
                glow(g, text, c, 22);
                for (int s = -1; s <= 1; s += 2) wing(g, side(b, s, 12), b.getCenterY() - 8, s, 1.15, lighter(c, 0.6f), c);
                metal(g, text, b, new Color(255, 245, 252), lighter(c, 0.35f), c.darker().darker());
            }
            case "eternal" -> {
                glow(g, text, new Color(120, 90, 255), 30);
                glow(g, text, c, 16);
                for (int s = -1; s <= 1; s += 2) {
                    wing(g, side(b, s, 12), b.getCenterY() - 10, s, 1.3, new Color(200, 255, 250), c);
                    star(g, side(b, s, 150), b.getMinY() - 6, 14, 4, Color.WHITE, c);
                    star(g, side(b, s, 120), b.getMaxY() + 14, 9, 4, Color.WHITE, new Color(190, 150, 255));
                }
                cosmic(g, text, b);
            }
            case "founder" -> {
                glow(g, text, new Color(255, 200, 60), 22);
                for (int s = -1; s <= 1; s += 2) {
                    Graphics2D lg = (Graphics2D) g.create();
                    if (s < 0) { lg.translate(b.getCenterX() * 2, 0); lg.scale(-1, 1); }
                    laurel(lg, side(b, 1, 10), b.getCenterY() + 6, 1, new Color(255, 214, 90), new Color(170, 110, 20));
                    lg.dispose();
                }
                crown(g, cx, b.getMinY() - 50, 1.0);
                metal(g, text, b, new Color(255, 250, 210), new Color(255, 205, 70), new Color(160, 95, 10));
            }
            case "staff" -> {
                double w = 52, x = b.getMinX() - 22 - w;
                shield(g, x, b.getCenterY() - 34, w, 68, c, d.title().substring(0, 1));
                underline(g, b, lighter(c, 0.1f));
                letters(g, text, b, lighter(c, 0.55f), c);
            }
            case "streamer" -> {
                double w = 56, x = b.getMinX() - 22 - w;
                play(g, x, b.getCenterY() - 30, w, 60, c);
                underline(g, b, lighter(c, 0.1f));
                letters(g, text, b, lighter(c, 0.55f), c);
            }
            default -> throw new IllegalArgumentException(d.id());
        }
        g.dispose();
        // Trimmed evenly left and right, so the word stays in the middle and a badge icon is not counted.
        return crop(img, 6, (int) cx);
    }

    // ---- parts --------------------------------------------------------------------------------------------------

    static Graphics2D gfx(BufferedImage img) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    static Shape centred(Graphics2D g, Font f, String s, double cx, double cy) {
        GlyphVector gv = f.createGlyphVector(g.getFontRenderContext(), s);
        Rectangle2D v = gv.getVisualBounds();
        return gv.getOutline((float) (cx - v.getCenterX()), (float) (cy - v.getCenterY()));
    }

    static double side(Rectangle2D b, int s, double gap) { return s < 0 ? b.getMinX() - gap : b.getMaxX() + gap; }

    static void outline(Graphics2D g, Shape s, float w) {
        g.setStroke(new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(INK);
        g.draw(s);
    }

    static void letters(Graphics2D g, Shape text, Rectangle2D b, Color top, Color bottom) {
        outline(g, text, 8f);
        g.setPaint(new GradientPaint(0, (float) b.getMinY(), top, 0, (float) b.getMaxY(), bottom));
        g.fill(text);
    }

    /** Metal letters: a bright top, a horizon line through the middle, a darker foot. */
    static void metal(Graphics2D g, Shape text, Rectangle2D b, Color hi, Color mid, Color lo) {
        outline(g, text, 8f);
        float y0 = (float) b.getMinY(), y1 = (float) b.getMaxY();
        g.setPaint(new LinearGradientPaint(0, y0, 0, y1, new float[] {0f, 0.48f, 0.52f, 1f}, new Color[] {hi, mid, lighter(lo, 0.25f), mid}));
        g.fill(text);
    }

    static void cosmic(Graphics2D g, Shape text, Rectangle2D b) {
        outline(g, text, 8f);
        float x0 = (float) b.getMinX(), x1 = (float) b.getMaxX();
        g.setPaint(new LinearGradientPaint(x0, 0, x1, 0, new float[] {0f, 0.35f, 0.7f, 1f},
            new Color[] {new Color(190, 160, 255), new Color(140, 250, 240), new Color(255, 255, 255), new Color(255, 160, 230)}));
        g.fill(text);
        g.setPaint(new GradientPaint(0, (float) b.getMinY(), new Color(255, 255, 255, 120), 0, (float) b.getCenterY(), new Color(255, 255, 255, 0)));
        g.fill(text);
    }

    static void glow(Graphics2D g, Shape text, Color c, int radius) {
        for (int i = radius; i > 0; i -= 3) {
            g.setStroke(new BasicStroke(i * 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 10));
            g.draw(text);
        }
    }

    static void underline(Graphics2D g, Rectangle2D b, Color c) {
        double y = b.getMaxY() + 14, half = b.getWidth() * 0.42;
        Path2D p = new Path2D.Double();
        p.moveTo(b.getCenterX() - half, y);
        p.quadTo(b.getCenterX(), y - 4, b.getCenterX() + half, y);
        p.quadTo(b.getCenterX(), y + 4, b.getCenterX() - half, y);
        p.closePath();
        outline(g, p, 6f);
        g.setColor(c);
        g.fill(p);
        diamond(g, b.getCenterX(), y, 7, c);
    }

    static void diamond(Graphics2D g, double x, double y, double r, Color c) {
        Path2D d = new Path2D.Double();
        d.moveTo(x - r, y); d.lineTo(x, y - r); d.lineTo(x + r, y); d.lineTo(x, y + r); d.closePath();
        outline(g, d, 5f);
        g.setColor(c);
        g.fill(d);
    }

    static void star(Graphics2D g, double x, double y, double r, int points, Color hi, Color lo) {
        Path2D p = new Path2D.Double();
        for (int i = 0; i < points * 2; i++) {
            double a = Math.PI * i / points - Math.PI / 2, rr = i % 2 == 0 ? r : r * 0.32;
            if (i == 0) p.moveTo(x + Math.cos(a) * rr, y + Math.sin(a) * rr); else p.lineTo(x + Math.cos(a) * rr, y + Math.sin(a) * rr);
        }
        p.closePath();
        outline(g, p, 6f);
        g.setPaint(new GradientPaint((float) x, (float) (y - r), hi, (float) x, (float) (y + r), lo));
        g.fill(p);
    }

    static void sprig(Graphics2D g, double x, double y, int s, Color leaf, Color stem) {
        Path2D st = new Path2D.Double();
        st.moveTo(x, y + 6);
        st.quadTo(x + s * 30, y + 14, x + s * 62, y - 6);
        outline(g, st, 7f);
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(stem);
        g.draw(st);
        double[][] at = {{16, 9, 30}, {34, 8, -35}, {50, 0, 25}, {62, -8, -10}};
        for (double[] a : at) {
            Shape e = new Ellipse2D.Double(-13, -6, 26, 12);
            AffineTransform t = new AffineTransform();
            t.translate(x + s * a[0], y + a[1]);
            t.rotate(Math.toRadians(s * a[2]));
            Shape l = t.createTransformedShape(e);
            outline(g, l, 5f);
            g.setPaint(new GradientPaint((float) (x + s * a[0]), (float) (y - 6), lighter(leaf, 0.35f), (float) (x + s * a[0]), (float) (y + 10), leaf.darker()));
            g.fill(l);
        }
    }

    /** A wing of four swept feathers, opening outward from the letters. */
    static void wing(Graphics2D g, double x, double y, int s, double k, Color hi, Color lo) {
        for (int i = 3; i >= 0; i--) {
            double len = (78 - i * 12) * k, wid = 13 * k, ang = -28 + i * 15;
            Path2D f = new Path2D.Double();
            f.moveTo(0, 0);
            f.curveTo(len * 0.35, -wid, len * 0.8, -wid * 0.9, len, -wid * 0.15);
            f.curveTo(len * 0.8, wid * 0.5, len * 0.35, wid * 0.6, 0, 0);
            f.closePath();
            AffineTransform t = new AffineTransform();
            t.translate(x, y + i * 6 * k);
            t.scale(s, 1);
            t.rotate(Math.toRadians(ang));
            Shape sh = t.createTransformedShape(f);
            outline(g, sh, 5f);
            g.setPaint(new GradientPaint((float) x, (float) (y - 20 * k), hi, (float) (x + s * len), (float) (y + 20 * k), lo));
            g.fill(sh);
        }
    }

    static void laurel(Graphics2D g, double x, double y, int s, Color hi, Color lo) {
        Path2D st = new Path2D.Double();
        st.moveTo(x, y + 18);
        st.quadTo(x + s * 50, y + 20, x + s * 70, y - 26);
        outline(g, st, 7f);
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(lo);
        g.draw(st);
        for (int i = 0; i < 5; i++) {
            double t = (i + 0.7) / 5.5, px = x + s * (t * 70), py = y + 18 - Math.pow(t, 2.2) * 44;
            for (int side = -1; side <= 1; side += 2) {
                Shape e = new Ellipse2D.Double(-11, -5, 22, 10);
                AffineTransform tr = new AffineTransform();
                tr.translate(px, py);
                tr.rotate(Math.toRadians(s * (-60 + t * 30) + side * 40 * s));
                tr.translate(12, 0);
                Shape l = tr.createTransformedShape(e);
                outline(g, l, 4.5f);
                g.setPaint(new GradientPaint((float) px, (float) (py - 8), hi, (float) px, (float) (py + 8), lo));
                g.fill(l);
            }
        }
    }

    static void crown(Graphics2D g, double cx, double y, double k) {
        double w = 84 * k, h = 46 * k, x = cx - w / 2;
        Path2D p = new Path2D.Double();
        p.moveTo(x, y + h);
        p.lineTo(x - 4 * k, y + 8 * k);
        p.lineTo(x + w * 0.25, y + h * 0.55);
        p.lineTo(cx, y);
        p.lineTo(x + w * 0.75, y + h * 0.55);
        p.lineTo(x + w + 4 * k, y + 8 * k);
        p.lineTo(x + w, y + h);
        p.closePath();
        outline(g, p, 7f);
        g.setPaint(new GradientPaint((float) cx, (float) y, new Color(255, 245, 170), (float) cx, (float) (y + h), new Color(220, 140, 20)));
        g.fill(p);
        Shape band = new Rectangle2D.Double(x, y + h - 10 * k, w, 10 * k);
        outline(g, band, 5f);
        g.setColor(new Color(200, 120, 20));
        g.fill(band);
        for (double gx : new double[] {x - 4 * k, cx, x + w + 4 * k}) {
            double gy = gx == cx ? y : y + 8 * k;
            Shape gem = new Ellipse2D.Double(gx - 7 * k, gy - 7 * k, 14 * k, 14 * k);
            outline(g, gem, 4f);
            g.setColor(gx == cx ? new Color(255, 80, 90) : new Color(110, 200, 255));
            g.fill(gem);
        }
        diamond(g, cx, y + h - 5 * k, 5 * k, new Color(255, 90, 90));
    }

    static void shield(Graphics2D g, double x, double y, double w, double h, Color c, String letter) {
        Path2D p = new Path2D.Double();
        p.moveTo(x, y);
        p.lineTo(x + w, y);
        p.lineTo(x + w, y + h * 0.45);
        p.quadTo(x + w, y + h * 0.85, x + w / 2, y + h);
        p.quadTo(x, y + h * 0.85, x, y + h * 0.45);
        p.closePath();
        outline(g, p, 8f);
        g.setPaint(new GradientPaint(0, (float) y, lighter(c, 0.2f), 0, (float) (y + h), c.darker()));
        g.fill(p);
        g.setStroke(new BasicStroke(3f));
        g.setColor(lighter(c, 0.6f));
        g.draw(p);
        Shape l = centred(g, cinzel.deriveFont(Font.BOLD, 34f), letter, x + w / 2, y + h * 0.45);
        outline(g, l, 5f);
        g.setColor(Color.WHITE);
        g.fill(l);
    }

    static void play(Graphics2D g, double x, double y, double w, double h, Color c) {
        Shape r = new RoundRectangle2D.Double(x, y, w, h, 18, 18);
        outline(g, r, 8f);
        g.setPaint(new GradientPaint(0, (float) y, lighter(c, 0.25f), 0, (float) (y + h), c.darker()));
        g.fill(r);
        Path2D t = new Path2D.Double();
        t.moveTo(x + w * 0.38, y + h * 0.27); t.lineTo(x + w * 0.72, y + h * 0.5); t.lineTo(x + w * 0.38, y + h * 0.73); t.closePath();
        g.setColor(Color.WHITE);
        g.fill(t);
    }

    // ---- guild sigil: the guild screen's banner masks, tinted, as a small shield ----------------------------------

    static BufferedImage sigil(String field, String pattern, String patternColour, String emblem, String emblemColour) throws Exception {
        Path dir = root.resolve("src/main/resources/Common/UI/Custom/EterniaMod/Guild/Banner");
        BufferedImage base = ImageIO.read(dir.resolve("Field@2x.png").toFile());
        int w = base.getWidth(), h = base.getHeight();
        BufferedImage out = new BufferedImage(w + 16, h + 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = gfx(out);
        BufferedImage layers = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D lg = gfx(layers);
        lg.drawImage(tint(base, Color.decode(field)), 0, 0, null);
        if (!pattern.equals("plain")) lg.drawImage(tint(ImageIO.read(dir.resolve("Pattern_" + pattern + "@2x.png").toFile()), Color.decode(patternColour)), 0, 0, null);
        // the guild screens inset the emblem by 3/16 of the width and 1/4 of the height on each side
        int ex = Math.round(w * 3f / 16f), ey = Math.round(h / 4f);
        lg.drawImage(tint(ImageIO.read(dir.resolve("Emblem_" + emblem + "@2x.png").toFile()), Color.decode(emblemColour)), ex, ey, w - 2 * ex, h - 2 * ey, null);
        lg.drawImage(ImageIO.read(dir.resolve("Shade@2x.png").toFile()), 0, 0, null);
        lg.drawImage(ImageIO.read(dir.resolve("Trim@2x.png").toFile()), 0, 0, null);
        lg.dispose();
        // dark rim around the silhouette so it reads on any background
        for (int dx = -4; dx <= 4; dx++) for (int dy = -4; dy <= 4; dy++) if (dx * dx + dy * dy <= 16) g.drawImage(silhouette(layers, INK), 8 + dx, 8 + dy, null);
        g.drawImage(layers, 8, 8, null);
        g.dispose();
        return out;
    }

    static BufferedImage tint(BufferedImage mask, Color c) {
        BufferedImage out = new BufferedImage(mask.getWidth(), mask.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < mask.getHeight(); y++) for (int x = 0; x < mask.getWidth(); x++) {
            int p = mask.getRGB(x, y), a = p >>> 24;
            if (a == 0) continue;
            int r = ((p >> 16) & 255) * c.getRed() / 255, gg = ((p >> 8) & 255) * c.getGreen() / 255, b = (p & 255) * c.getBlue() / 255;
            out.setRGB(x, y, (a << 24) | (r << 16) | (gg << 8) | b);
        }
        return out;
    }

    static BufferedImage silhouette(BufferedImage img, Color c) {
        BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++) {
            int a = img.getRGB(x, y) >>> 24;
            if (a > 0) out.setRGB(x, y, (Math.min(a, c.getAlpha()) << 24) | (c.getRGB() & 0xFFFFFF));
        }
        return out;
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    static Color lighter(Color c, float t) {
        return new Color(Math.round(c.getRed() + (255 - c.getRed()) * t), Math.round(c.getGreen() + (255 - c.getGreen()) * t), Math.round(c.getBlue() + (255 - c.getBlue()) * t));
    }

    static BufferedImage crop(BufferedImage img, int pad) {
        int x0 = img.getWidth(), y0 = img.getHeight(), x1 = -1, y1 = -1;
        for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) >>> 24) > 8) {
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x); y1 = Math.max(y1, y);
        }
        x0 = Math.max(0, x0 - pad); y0 = Math.max(0, y0 - pad); x1 = Math.min(img.getWidth() - 1, x1 + pad); y1 = Math.min(img.getHeight() - 1, y1 + pad);
        return img.getSubimage(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
    }

    /** Like {@link #crop(BufferedImage, int)}, but as far either side of {@code centre}, so it stays the middle. */
    static BufferedImage crop(BufferedImage img, int pad, int centre) {
        int x0 = img.getWidth(), y0 = img.getHeight(), x1 = -1, y1 = -1;
        for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) >>> 24) > 8) {
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x); y1 = Math.max(y1, y);
        }
        int half = Math.min(Math.min(centre, img.getWidth() - 1 - centre), Math.max(centre - x0, x1 - centre) + pad);
        y0 = Math.max(0, y0 - pad); y1 = Math.min(img.getHeight() - 1, y1 + pad);
        return img.getSubimage(centre - half, y0, 2 * half + 1, y1 - y0 + 1);
    }

    // ---- sheet --------------------------------------------------------------------------------------------------

    /** Pixels per block on the sheet's "in game size" column: the basic title is 1.4 blocks wide there. */
    static void sheet(Path out) throws Exception {
        List<BufferedImage> pics = new ArrayList<>();
        for (Design d : DESIGNS) pics.add(title(d));
        int rowH = 176, labelW = 300, colW = 760, smallW = 300;
        int W = labelW + colW * 2 + smallW + 40, H = 120 + rowH * DESIGNS.size() + 340;
        BufferedImage sheet = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = gfx(sheet);
        g.setColor(new Color(22, 24, 30));
        g.fillRect(0, 0, W, H);
        g.setColor(new Color(235, 230, 220));
        g.setFont(cinzel.deriveFont(Font.BOLD, 40f));
        g.drawString("Eternia title plates: concept", 30, 58);
        g.setFont(sans.deriveFont(Font.PLAIN, 22f));
        g.setColor(new Color(170, 170, 180));
        g.drawString("Clear backgrounds. Night and day backdrops, then roughly how big it looks from about 8 blocks away. The name under each is the game's own nameplate, at the same letter height as the title.", 30, 96);
        for (int i = 0; i < DESIGNS.size(); i++) {
            Design d = DESIGNS.get(i);
            int y = 120 + i * rowH;
            g.setColor(new Color(235, 230, 220));
            g.setFont(sans.deriveFont(Font.BOLD, 26f));
            g.drawString(d.label(), 30, y + 62);
            g.setFont(sans.deriveFont(Font.PLAIN, 17f));
            g.setColor(new Color(160, 160, 170));
            wrap(g, d.note(), 30, y + 88, labelW - 40);
            backdrop(g, labelW, y + 6, colW - 20, rowH - 12, true);
            backdrop(g, labelW + colW, y + 6, colW - 20, rowH - 12, false);
            backdrop(g, labelW + colW * 2, y + 6, smallW, rowH - 12, false);
            BufferedImage p = pics.get(i);
            place(g, p, labelW + (colW - 20) / 2, y + 6, rowH - 12, 0.62, true);
            place(g, p, labelW + colW + (colW - 20) / 2, y + 6, rowH - 12, 0.62, true);
            place(g, p, labelW + colW * 2 + smallW / 2, y + 6, rowH - 12, 0.24, true);
        }
        // a full stack
        int y = 120 + DESIGNS.size() * rowH + 20;
        g.setColor(new Color(235, 230, 220));
        g.setFont(sans.deriveFont(Font.BOLD, 26f));
        g.drawString("Full stack", 30, y + 50);
        g.setFont(sans.deriveFont(Font.PLAIN, 17f));
        g.setColor(new Color(160, 160, 170));
        wrap(g, "The prefix above the name, the suffix below it, the guild's banner sigil left of the name. Sigils use the guild screen's banner parts, tinted.", 30, y + 80, labelW - 40);
        Design founder = DESIGNS.get(7), basic2 = DESIGNS.get(1), basic1 = DESIGNS.get(0);
        stack(g, labelW, y, colW - 20, 300, true, sigil("#26375f", "per_bend", "#d8b66b", "wolf", "#f4f1ea"), title(founder), title(basic2), "Hexvane", "Silver Vanguard");
        stack(g, labelW + colW, y, colW - 20, 300, false, sigil("#9e2b2b", "chevron", "#efe4c8", "swords", "#d8b66b"), null, title(basic1), "Prowl", "Red Chevron");
        g.dispose();
        ImageIO.write(sheet, "png", out.toFile());
    }

    /** Height of a capital letter in the title font, at full picture size. */
    static double titleCap() {
        BufferedImage tmp = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = gfx(tmp);
        double h = cinzel.deriveFont(Font.BOLD, 54f).createGlyphVector(g.getFontRenderContext(), "H").getVisualBounds().getHeight();
        g.dispose();
        return h;
    }

    /** The game's name, its capitals as tall as the title's at scale k, with the guild sigil to its left. Returns its height. */
    static int nameLine(Graphics2D g, String name, Color colour, int cx, int baseline, double k, BufferedImage sigil) {
        double cap = titleCap() * k;
        double perPt = sans.deriveFont(Font.BOLD, 100f).createGlyphVector(g.getFontRenderContext(), "H").getVisualBounds().getHeight() / 100.0;
        Font nf = sans.deriveFont(Font.BOLD, (float) (cap / perPt));
        g.setFont(nf);
        int nw = g.getFontMetrics().stringWidth(name);
        int sh = (int) Math.round(cap * 1.7), sw = sigil == null ? 0 : sigil.getWidth() * sh / sigil.getHeight();
        int gap = (int) Math.round(cap * 0.45);
        // The name alone is centred; the sigil hangs to its left.
        g.setColor(new Color(0, 0, 0, 110));
        g.drawString(name, cx - nw / 2 + Math.max(1, (int) (2 * k)), baseline + Math.max(1, (int) (2 * k)));
        g.setColor(colour);
        g.drawString(name, cx - nw / 2, baseline);
        if (sigil != null) {
            g.drawImage(sigil, cx - nw / 2 - gap - sw, (int) Math.round(baseline - cap / 2 - sh / 2.0), sw, sh, null);
        }
        return (int) Math.ceil(cap);
    }

    /** Prefix above the name, suffix below it, the guild sigil left of the name. */
    static void stack(Graphics2D g, int x, int y, int w, int h, boolean night, BufferedImage sigil, BufferedImage prefix, BufferedImage suffix, String name, String guild) {
        backdrop(g, x, y, w, h, night);
        double k = 0.62;
        int cx = x + w / 2, cap = (int) Math.ceil(titleCap() * k), gap = 14;
        int ph = prefix == null ? 0 : (int) (prefix.getHeight() * k) + gap, sh = suffix == null ? 0 : (int) (suffix.getHeight() * k) + gap;
        int top = y + (h - ph - cap - sh) / 2;
        if (prefix != null) g.drawImage(prefix, cx - (int) (prefix.getWidth() * k) / 2, top, (int) (prefix.getWidth() * k), (int) (prefix.getHeight() * k), null);
        int baseline = top + ph + cap;
        nameLine(g, name, prefix != null ? new Color(0xffd447) : new Color(0xff7a45), cx, baseline, k, sigil);
        if (suffix != null) g.drawImage(suffix, cx - (int) (suffix.getWidth() * k) / 2, baseline + gap, (int) (suffix.getWidth() * k), (int) (suffix.getHeight() * k), null);
    }

    static void place(Graphics2D g, BufferedImage p, int cx, int y, int h, double k, boolean name) {
        int pw = (int) (p.getWidth() * k), ph = (int) (p.getHeight() * k);
        int cap = (int) Math.ceil(titleCap() * k), gap = (int) Math.max(4, 14 * k);
        int top = y + (h - ph - gap - cap) / 2;
        g.drawImage(p, cx - pw / 2, top, pw, ph, null);
        if (name) nameLine(g, "Hexvane", new Color(255, 255, 255, 235), cx, top + ph + gap + cap, k, null);
    }

    /** The Founder title alone, at full size, over its name with a guild sigil. */
    static void founder(Path out, boolean withSuffix) throws Exception {
        BufferedImage p = title(DESIGNS.get(7));
        BufferedImage s = withSuffix ? title(DESIGNS.get(1)) : null;
        BufferedImage sigil = sigil("#26375f", "per_bend", "#d8b66b", "wolf", "#f4f1ea");
        int cap = (int) Math.ceil(titleCap());
        int W = Math.max(900, Math.max(p.getWidth(), s == null ? 0 : s.getWidth()) + 200);
        int H = 50 + p.getHeight() + 22 + cap + (s == null ? 0 : 22 + s.getHeight()) + 60;
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = gfx(img);
        backdrop(g, 0, 0, W, H, true);
        int top = 50;
        g.drawImage(p, (W - p.getWidth()) / 2, top, null);
        int baseline = top + p.getHeight() + 22 + cap;
        nameLine(g, "Hexvane", new Color(0xffd447), W / 2, baseline, 1.0, sigil);
        int below = baseline;
        if (s != null) { g.drawImage(s, (W - s.getWidth()) / 2, baseline + 22, null); below = baseline + 22 + s.getHeight(); }
        g.dispose();
        ImageIO.write(img, "png", out.toFile());
    }

    /** One full nameplate: prefix, the name with its guild sigil, suffix, then the guild name. */
    static void example(Path out, Design prefix, Design suffix, String name, Color nameColour, BufferedImage sigil, String guild) throws Exception {
        BufferedImage p = title(prefix), s = title(suffix);
        int cap = (int) Math.ceil(titleCap());
        int W = Math.max(900, Math.max(p.getWidth(), s.getWidth()) + 200);
        int H = 50 + p.getHeight() + 22 + cap + 22 + s.getHeight() + 60;
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = gfx(img);
        backdrop(g, 0, 0, W, H, true);
        int top = 50;
        g.drawImage(p, (W - p.getWidth()) / 2, top, null);
        int baseline = top + p.getHeight() + 22 + cap;
        nameLine(g, name, nameColour, W / 2, baseline, 1.0, sigil);
        g.drawImage(s, (W - s.getWidth()) / 2, baseline + 22, null);
        g.dispose();
        ImageIO.write(img, "png", out.toFile());
    }

    /**
     * Prowl's layout: the fancy rank badge on top, the name with its guild sigil in the middle, and the player's chosen
     * prefix and suffix joined as one plain line underneath, both in one colour. Three ranks side by side.
     */
    static void ranked(Path out) throws Exception {
        Design[] ranks = {DESIGNS.get(7), DESIGNS.get(9), DESIGNS.get(11)};
        String[] names = {"Prowl", "Prowl", "Prowl"};
        String[] titles = {"Dragonslayer of the Hearth", "Goblin Bane of the Wolf Pack", "Windwalker of the Kweebec Grove"};
        Color[] titleColours = {new Color(0xff7a45), new Color(0xe88ad4), new Color(0x8fd3ff)};
        BufferedImage sigil = sigil("#9e2b2b", "chevron", "#efe4c8", "swords", "#d8b66b");
        int cap = (int) Math.ceil(titleCap());
        BufferedImage[] badges = new BufferedImage[3];
        int bw = 0, bh = 0;
        for (int i = 0; i < 3; i++) { badges[i] = title(ranks[i]); bw = Math.max(bw, badges[i].getWidth()); bh = Math.max(bh, badges[i].getHeight()); }
        int cell = Math.max(760, bw + 120), H = 50 + bh + 22 + cap + 30 + cap + 60;
        BufferedImage img = new BufferedImage(cell * 3, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = gfx(img);
        for (int i = 0; i < 3; i++) {
            int x = i * cell, cx = x + cell / 2;
            backdrop(g, x + 6, 0, cell - 12, H, true);
            g.drawImage(badges[i], cx - badges[i].getWidth() / 2, 50 + (bh - badges[i].getHeight()), null);
            int baseline = 50 + bh + 22 + cap;
            nameLine(g, names[i], new Color(255, 255, 255, 240), cx, baseline, 1.0, sigil);
            plainLine(g, titles[i], titleColours[i], cx, baseline + 30 + (int) (cap * 0.78), 0.78);
        }
        g.dispose();
        ImageIO.write(img, "png", out.toFile());
    }

    /** Plain game text in one colour with a soft shadow, capitals {@code k} times the title's height. */
    static void plainLine(Graphics2D g, String text, Color colour, int cx, int baseline, double k) {
        double cap = titleCap() * k;
        double perPt = sans.deriveFont(Font.BOLD, 100f).createGlyphVector(g.getFontRenderContext(), "H").getVisualBounds().getHeight() / 100.0;
        g.setFont(sans.deriveFont(Font.BOLD, (float) (cap / perPt)));
        int w = g.getFontMetrics().stringWidth(text);
        g.setColor(new Color(0, 0, 0, 110));
        g.drawString(text, cx - w / 2 + 2, baseline + 2);
        g.setColor(colour);
        g.drawString(text, cx - w / 2, baseline);
    }

    static void backdrop(Graphics2D g, int x, int y, int w, int h, boolean night) {
        Color a = night ? new Color(30, 40, 66) : new Color(150, 196, 236), b = night ? new Color(48, 70, 52) : new Color(112, 160, 88);
        g.setPaint(new GradientPaint(0, y, a, 0, y + h, b));
        g.fill(new RoundRectangle2D.Double(x, y, w, h, 14, 14));
    }

    static void wrap(Graphics2D g, String s, int x, int y, int w) {
        if (s.isEmpty()) return;
        var fm = g.getFontMetrics();
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            if (fm.stringWidth(line + word) > w) { g.drawString(line.toString(), x, y); y += fm.getHeight(); line.setLength(0); }
            line.append(word).append(' ');
        }
        g.drawString(line.toString(), x, y);
    }
}

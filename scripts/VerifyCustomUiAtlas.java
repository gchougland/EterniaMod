import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Offline Custom UI preflight using hytale-atlas-audit's logical texture and padded shelf rules. */
class VerifyCustomUiAtlas {
    private static final int LIMIT = 8192;
    record Texture(String path, int width, int height) {
        long area() { return (long) width * height; }
    }
    public static void main(String[] packs) throws IOException {
        if (packs.length < 2) throw new IllegalArgumentException("Supply Assets.zip then the release JAR, in load order.");
        Map<String,Texture> paths = new TreeMap<>();
        for (String pack : packs) {
            int count = 0;
            Path root = Path.of(pack);
            if (Files.isDirectory(root)) {
                Path ui = root.resolve("Common/UI/Custom");
                if (Files.isDirectory(ui)) {
                    try (var files = Files.walk(ui)) {
                        for (var file : files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".png")).toList()) {
                            String path = root.relativize(file).toString().replace(File.separatorChar, '/');
                            readTexture(paths, pack, path, Files.newInputStream(file));
                            count++;
                        }
                    }
                }
            } else try (ZipFile zip = new ZipFile(pack)) {
                for (ZipEntry e : Collections.list(zip.entries())) {
                    var path = e.getName();
                    if (!path.startsWith("Common/UI/Custom/") || !path.endsWith(".png")) continue;
                    readTexture(paths, pack, path, zip.getInputStream(e));
                    count++;
                }
            }
            if (count == 0 && (pack.equals(packs[0]) || pack.equals(packs[1])))
                throw new IOException("No Custom UI textures in " + pack);
        }
        Map<String,Texture> logical = new TreeMap<>();
        for (var t : paths.values()) logical.merge(t.path.replace("@2x.png", ".png"), t,
            (a,b) -> a.area() >= b.area() ? a : b);
        var textures = new ArrayList<>(logical.values());
        textures.sort(Comparator.comparingInt(Texture::height).reversed());
        int x = 0, y = 0, bottom = 0;
        long area = 0;
        for (var t : textures) {
            if (t.width > LIMIT - 2 || t.height > LIMIT - 2)
                throw new IllegalStateException("Texture exceeds padded minimum GPU limit: " + t);
            int w = t.width + 2, h = t.height + 2;
            if (x + w > LIMIT) { x = 0; y = bottom; }
            bottom = Math.max(bottom, y + h);
            x += w;
            area += (long) w * h;
        }
        int height = 256;
        while (height < bottom) height = Math.multiplyExact(height, 2);
        System.out.printf("Custom UI: %d textures, %,d padded pixels, predicted %d x %d%n", textures.size(), area, LIMIT, height);
        if (height > LIMIT) {
            textures.stream().sorted(Comparator.comparingLong(Texture::area).reversed()).limit(10).forEach(System.err::println);
            throw new IllegalStateException("Custom UI exceeds minimum GPU limit");
        }
    }

    private static void readTexture(Map<String, Texture> paths, String pack, String path, InputStream source) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(source))) {
            if (in.readLong() != 0x89504e470d0a1a0aL || in.readInt() != 13 || in.readInt() != 0x49484452)
                throw new IOException("Invalid PNG header in " + pack + " at " + path);
            int w = in.readInt(), h = in.readInt();
            if (w <= 0 || h <= 0) throw new IOException("Invalid dimensions at " + path);
            paths.put(path, new Texture(path,w,h));
        }
    }
}

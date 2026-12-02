/** Builds the Red Cactee game palette from the matching installed Hytale pack. */
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.zip.ZipFile;

class BuildRedCactee {
    public static void main(String[] args) throws Exception {
        try (var pack = new ZipFile(args[0])) {
            var root = Path.of("src/main/resources/Common");
            var cards = root.resolve("UI/Custom/EterniaMod/Catalog/pet/red_cactee");
            build(pack, "Common/NPC/Beast/Cactee/Models/Texture.png", root.resolve("NPC/Eternia/Pets/Red_Cactee/Texture.png"), false);
            build(pack, "Common/Icons/ModelsGenerated/Cactee.png", cards.resolve("icon.png"), false);
            build(pack, "Common/Icons/ModelsGenerated/Cactee.png", cards.resolve("silhouette.png"), true);
        }
    }

    private static void build(ZipFile pack, String input, Path output, boolean silhouette) throws Exception {
        try (var stream = pack.getInputStream(pack.getEntry(input))) {
            var source = ImageIO.read(stream);
            var result = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < source.getHeight(); y++) for (int x = 0; x < source.getWidth(); x++) {
                int argb = source.getRGB(x,y);
                var hsv = Color.RGBtoHSB(argb >>> 16 & 255, argb >>> 8 & 255, argb & 255, null);
                // Shift the lime and olive cactus skin. Keep the eyes, teeth and transparent outline.
                if (hsv[0] >= .105f && hsv[0] <= .37f && hsv[1] >= .23f)
                    argb = (argb & 0xff000000) | (Color.HSBtoRGB((.983f + .16f * (hsv[0] - .16f) + 1) % 1,
                            hsv[1] * .85f, Math.min(1, hsv[2] * 1.16f)) & 0xffffff);
                result.setRGB(x,y,silhouette ? (argb & 0xff000000) | 0x243237 : argb);
            }
            Files.createDirectories(output.getParent());
            ImageIO.write(result, "png", output.toFile());
        }
    }
}

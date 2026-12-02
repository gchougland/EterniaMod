import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;

/** After generating guild banner art, remove only the transparent margins of emblem layers. */
class TrimGuildEmblems {
    public static void main(String[] args) throws Exception {
        var dir = Path.of("src/main/resources/Common/UI/Custom/EterniaMod/Guild/Banner");
        try (var paths = Files.newDirectoryStream(dir, "Emblem_*.png")) {
            for (var path : paths) {
                int density = path.toString().endsWith("@2x.png") ? 2 : 1;
                var img = ImageIO.read(path.toFile());
                int size = 80 * density, left = 24 * density, top = 40 * density;
                if (img.getWidth() == size && img.getHeight() == size) continue;
                if (img.getWidth() != 128 * density || img.getHeight() != 160 * density)
                    throw new IllegalArgumentException("Unexpected canvas: " + path);
                for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++)
                    if ((x < left || x >= left + size || y < top || y >= top + size) && (img.getRGB(x,y) >>> 24) != 0)
                        throw new IllegalArgumentException("Visible pixel outside crop: " + path);
                BufferedImage crop = img.getSubimage(left,top,size,size);
                ImageIO.write(crop,"png",path.toFile());
            }
        }
    }
}

package objectview.utils.swing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CachedImageTest {
    @Test void aProvidedPreviewSuppliesBothSizesWithoutReadingTheOriginal(@TempDir Path temp) throws Exception {
        var original = temp.resolve("unreadable-original.jpg").toUri().toString();
        var preview = temp.resolve("preview.png");
        ImageIO.write(new BufferedImage(300, 500, BufferedImage.TYPE_INT_RGB), "png", preview.toFile());
        var image = new CachedImage("Photo", original, false, preview.toUri().toString());

        assertEquals(150, image.getThumbImage().getHeight(null));
        Files.delete(preview);
        assertEquals(400, image.getFullImage().getHeight(null));
        assertEquals(original, image.sourceUrl());
    }

    @Test void aMissingPreviewDoesNotDownloadItsOriginal(@TempDir Path temp) throws Exception {
        var original = temp.resolve("original.png");
        ImageIO.write(new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB), "png", original.toFile());
        var preview = temp.resolve("missing-preview.png");
        var image = new CachedImage("Photo", original.toUri().toString(), false, preview.toUri().toString());

        assertThrows(java.io.FileNotFoundException.class, image::getThumbImage);
        assertEquals(original.toUri().toString(), image.sourceUrl());
    }

    @Test void unsupportedSvgUsesOnePreviewForBothSizesAndKeepsTheOriginalReference(@TempDir Path temp)
            throws Exception {
        var svg = Files.writeString(temp.resolve("map.svg"), "<svg/>");
        var preview = temp.resolve("preview.png");
        var rasterizerCalls = new AtomicInteger();
        var original = svg.toUri().toString();
        ImageIO.write(new BufferedImage(200, 400, BufferedImage.TYPE_INT_RGB), "png", preview.toFile());
        var previous = SvgRasterizer.active();
        try {
            SvgRasterizer.setActive(new SvgRasterizer() {
                @Override public byte[] rasterize(byte[] bytes, boolean jpeg) {
                    rasterizerCalls.incrementAndGet();
                    return new byte[0];
                }

                @Override public String rasterFallbackUrl(String sourceUrl) {
                    assertEquals(original, sourceUrl);
                    return preview.toUri().toString();
                }
            });
            var image = new CachedImage("Map", original, true);
            Image thumb = image.getThumbImage();
            Files.delete(preview);
            Image full = image.getFullImage();
            assertEquals(75, thumb.getWidth(null));
            assertEquals(150, thumb.getHeight(null));
            assertEquals(200, full.getWidth(null));
            assertEquals(400, full.getHeight(null));
            assertEquals(1, rasterizerCalls.get());
            assertTrue(image.isSvg());
            assertEquals(original, image.sourceUrl());
        } finally {
            SvgRasterizer.setActive(previous);
        }
    }
}

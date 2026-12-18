package objectview.media;

import objectview.utils.swing.CachedImage;
import org.junit.jupiter.api.Test;

import java.awt.Dimension;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ImagePaneSizingTest {

    @Test void portraitComponentKeepsTheImagesAspectRatio() throws Exception {
        ImagePane pane = pane(80, 160);

        assertEquals(new Dimension(80, 160), pane.getPreferredSize());
        assertEquals(new Dimension(75, 150), pane.getMinimumSize());
    }

    @Test void displayCapScalesBothDimensionsTogether() throws Exception {
        ImagePane pane = pane(200, 400);

        pane.setDisplayCap(100);

        assertEquals(new Dimension(50, 100), pane.getPreferredSize());
        assertEquals(new Dimension(50, 100), pane.getMinimumSize());
    }

    @Test void theImageSlotDistinguishesAFailedDownloadFromAnUnloadedImage() throws Exception {
        CachedImage unavailable = new CachedImage("Flag", "https://example.test/flag.svg", true) {
            @Override public Image getThumbImage() throws IOException {
                throw new IOException("Connection reset");
            }
        };
        var failed = new ImagePane("Flag", null, unavailable, false, false,
                ImagePane.ImageKind.THUMB, ImagePane.LoadPolicy.IMMEDIATE);
        var unopened = new ImagePane("Flag", null, unavailable, false, false,
                ImagePane.ImageKind.THUMB, ImagePane.LoadPolicy.ON_DEMAND);

        assertEquals("Couldn’t load image", failed.getToolTipText());
        assertEquals("Couldn’t load image", failed.getAccessibleContext().getAccessibleDescription());
        assertNull(unopened.getToolTipText());
    }

    private static ImagePane pane(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        CachedImage cached = new CachedImage(image) {
            @Override public Image getThumbImage() {
                return image;
            }
        };
        return new ImagePane("test", null, cached, false, false,
                ImagePane.ImageKind.THUMB, ImagePane.LoadPolicy.IMMEDIATE);
    }
}

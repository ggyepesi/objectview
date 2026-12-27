package objectview.render;

import objectview.ViewableAdapter;
import objectview.media.ImagePane;
import objectview.utils.swing.CachedImage;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class CardListViewTitleTest {

    @Test void theEnlargedImageTitleHasNoInstanceCount() throws Exception {
        String title = "Country outline";
        var image = new CachedImage(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        var view = new CardListView();
        view.addImagePane(title, new ImagePane(title, null, image, false, false,
                ImagePane.ImageKind.FULL, ImagePane.LoadPolicy.ON_DEMAND));

        assertEquals(title, view.windowTitle(title));
    }

    @Test void theEnlargedImageWindowFitsAPortraitImage() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a windowing system");
        var image = new CachedImage(new BufferedImage(220, 400, BufferedImage.TYPE_INT_RGB));
        var pane = new ImagePane("Locator map", null, image, false, false,
                ImagePane.ImageKind.FULL, ImagePane.LoadPolicy.IMMEDIATE);
        SwingUtilities.invokeAndWait(() -> {
            var view = new CardListView();
            view.addImagePane(pane.getTitle(), pane);
            view.createFrame(pane.getTitle(), 1);
            Window window = SwingUtilities.getWindowAncestor(pane);
            try {
                window.addNotify();
                window.validate();
                assertEquals(new Dimension(220, 400), view.getCardsScrollPane().getViewport().getExtentSize());
            } finally {
                window.dispose();
            }
        });
    }

    @Test void anInstanceListStillShowsItsRowCount() {
        var view = new CardListView();
        view.addViewable(new Row("one"));
        assertEquals("Countries", view.windowTitle("Countries"));

        view.addViewable(new Row("two"));
        assertEquals("Countries, 2", view.windowTitle("Countries"));
    }

    private static final class Row extends ViewableAdapter {
        private final String name;

        private Row(String name) { this.name = name; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }
}

package objectview.render;

import objectview.EdtTests;
import objectview.ViewableAdapter;
import objectview.media.ImagePane;
import objectview.media.MediaValue;
import objectview.search.MultiSearchBar;
import objectview.view.SearchableView;
import objectview.viewconfig.ViewConfig;
import objectview.virtual.VirtualizedCardList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.JCheckBox;
import javax.swing.JScrollPane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A gallery used to bypass the collection disclosure and eagerly stack every
 * image above the card's remaining fields. A query could therefore paint only
 * its first few images and leave the actual question below the visible area. */
class MediaCollectionCardTest {

    @Test
    void severalImagesStartAsOneCollapsedCollection() {
        Gallery gallery = new Gallery(List.of(
                image("one"), image("two"), image("three")));

        Card card = new Card(gallery, ViewConfig.of(Gallery.class), false);

        List<CollectionHeader> headers = descendants(card, CollectionHeader.class);
        assertEquals(1, headers.size());
        assertFalse(headers.get(0).isExpanded());
        assertTrue(descendants(card, ImagePane.class).isEmpty(),
                "collapsed galleries must not eagerly build image components");
        assertFalse(descendants(card, TextBlock.class).isEmpty(),
                "fields following the gallery must remain rendered");
    }

    @Test
    void oneImageIsImmediatelyVisibleWithoutACollectionHeader() {
        Gallery gallery = new Gallery(List.of(image("only")));

        Card card = new Card(gallery, ViewConfig.of(Gallery.class), false);

        List<CollectionHeader> headers = descendants(card, CollectionHeader.class);
        assertTrue(headers.isEmpty());
        assertEquals(1, descendants(card, ImagePane.class).size());
    }

    @Test
    void openingTheGalleryBuildsEveryImage() {
        Gallery gallery = new Gallery(List.of(
                image("one"), image("two"), image("three")));
        RenderContext context = new RenderContext();
        context.setCollectionExpanded(gallery.images, true);

        Card card = new Card(
                gallery, ViewConfig.of(Gallery.class), context, false);

        List<CollectionHeader> headers = descendants(card, CollectionHeader.class);
        assertEquals(1, headers.size());
        assertTrue(headers.get(0).isExpanded());
        assertEquals(3, descendants(card, ImagePane.class).size());
    }

    @Test
    void theInstancesToolbarShrinksImagesAcrossSectionsAndRestoresTheirSize() {
        EdtTests.onEdt(() -> {
            var firstGallery = new Gallery(List.of(image("one")));
            var secondGallery = new Gallery(List.of(image("two")));
            var context = new RenderContext();
            var first = SearchableView.builder(List.of(firstGallery)).renderContext(context).build();
            var second = SearchableView.builder(List.of(secondGallery)).renderContext(context).build();
            var toolbar = new MultiSearchBar(List.of(first.search(), second.search()), context);
            var thumbnails = descendants(toolbar, JCheckBox.class).stream()
                    .filter(box -> box.getText().equals("Show image thumbnails")).findFirst().orElseThrow();
            var initial = displayedSize(first, firstGallery);
            assertTrue(initial > 64);
            assertEquals(initial, displayedSize(second, secondGallery));

            thumbnails.doClick();
            assertEquals(64, displayedSize(first, firstGallery));
            assertEquals(64, displayedSize(second, secondGallery));

            thumbnails.doClick();
            assertEquals(initial, displayedSize(first, firstGallery));
            assertEquals(initial, displayedSize(second, secondGallery));
            first.dispose();
            second.dispose();
        });
    }

    @Test
    void switchingThumbnailSizeReusesTheAlreadyLoadedImage(@TempDir Path temp) throws Exception {
        var image = writeFlag(temp);
        var gallery = new Gallery(List.of(new TestMedia("Flag", image.toUri().toString())));
        var original = MediaRenderSupport.imagePane(gallery.images.get(0)).getCachedImage();
        var pixels = original.getThumbImage();
        Files.delete(image);

        EdtTests.onEdt(() -> {
            var context = new RenderContext();
            var view = SearchableView.builder(List.of(gallery)).renderContext(context).build();
            try {
                for (boolean small : List.of(false, true, false)) {
                    context.showImageThumbnails(small);
                    var card = (Card) view.cardList().getVirtualList().ensureVisible(gallery);
                    var pane = descendants(card, ImagePane.class).get(0);
                    assertSame(original, pane.getCachedImage());
                    assertSame(pixels, pane.getCachedImage().thumbnailIfLoaded());
                    assertEquals(120, pane.getImageWidth(), "the pixels must be available before paint");
                    assertEquals(small ? 64 : 150, pane.getPreferredSize().width);
                }
            } finally {
                view.dispose();
            }
        });
    }

    @Test
    void twoCardsShareAnImageWhileKeepingTheirOwnCaptions(@TempDir Path temp) throws Exception {
        var image = writeFlag(temp);
        var url = image.toUri().toString();
        var country = new Gallery(List.of(new TestMedia("Country flag", url)));
        var region = new Gallery(List.of(new TestMedia("Region flag", url)));
        var original = MediaRenderSupport.imagePane(country.images.get(0)).getCachedImage();
        var pixels = original.getThumbImage();
        Files.delete(image);

        EdtTests.onEdt(() -> {
            var config = ViewConfig.of(Gallery.class);
            var first = descendants(new Card(country, config, false), ImagePane.class).get(0);
            var second = descendants(new Card(region, config, false), ImagePane.class).get(0);

            assertNotSame(first, second);
            assertSame(original, first.getCachedImage());
            assertSame(original, second.getCachedImage());
            assertSame(pixels, second.getCachedImage().thumbnailIfLoaded());
            assertEquals(120, second.getImageWidth());
            assertEquals("Country flag", first.mediaLabel());
            assertEquals("Region flag", second.mediaLabel());
        });
    }

    @Test
    void scrollingBackReusesAnImageAfterPassingMoreThanSixtyFourOtherCards(@TempDir Path temp)
            throws Exception {
        var image = writeFlag(temp);
        var first = new Gallery(List.of(new TestMedia("Flag", image.toUri().toString())));
        var original = MediaRenderSupport.imagePane(first.images.get(0)).getCachedImage();
        var pixels = original.getThumbImage();
        Files.delete(image);
        var galleries = new ArrayList<Gallery>();
        galleries.add(first);
        for (int i = 0; i < 80; i++) {
            var file = temp.resolve("other-" + i + ".png");
            galleries.add(new Gallery(List.of(new TestMedia("Other flag", file.toUri().toString()))));
        }

        EdtTests.onEdt(() -> {
            var config = ViewConfig.of(Gallery.class);
            var list = new VirtualizedCardList(item -> new Card(item, config, false));
            var scroll = new JScrollPane();
            list.install(scroll);
            var viewport = scroll.getViewport();
            viewport.setSize(500, 300);
            list.setItems(new ArrayList<>(galleries));
            var firstCard = list.builtCard(first);

            for (var gallery : galleries.subList(1, galleries.size())) {
                list.navigateToTop(gallery);
            }
            assertNull(list.builtCard(first), "the list must have discarded the original card");
            viewport.setViewPosition(new Point());

            var rebuiltCard = list.builtCard(first);
            assertNotSame(firstCard, rebuiltCard);
            var rebuilt = descendants(rebuiltCard, ImagePane.class).get(0);
            assertSame(original, rebuilt.getCachedImage());
            assertSame(pixels, rebuilt.getCachedImage().thumbnailIfLoaded());
            assertEquals(120, rebuilt.getImageWidth(), "the pixels must be available before paint");
        });
    }

    private static Path writeFlag(Path temp) throws Exception {
        var image = temp.resolve("flag.png");
        ImageIO.write(new BufferedImage(120, 60, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
        return image;
    }

    private static int displayedSize(SearchableView view, Gallery gallery) {
        var card = (Card) view.cardList().getVirtualList().ensureVisible(gallery);
        var size = descendants(card, ImagePane.class).get(0).getPreferredSize();
        return Math.max(size.width, size.height);
    }

    private static TestMedia image(String name) {
        return new TestMedia(name, "https://example.test/" + name + ".jpg");
    }

    private static <T extends Component> List<T> descendants(
            Container root, Class<T> type) {
        java.util.ArrayList<T> found = new java.util.ArrayList<>();
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) found.add(type.cast(child));
            if (child instanceof Container nested) {
                found.addAll(descendants(nested, type));
            }
        }
        return found;
    }

    private record TestMedia(String mediaLabel, String mediaUrl)
            implements MediaValue {
        @Override public boolean mediaSvg() { return false; }
    }

    @SuppressWarnings("unused")
    private static final class Gallery extends ViewableAdapter {
        private final String name = "Gallery";
        private final List<MediaValue> images;
        private final String question = "Which person is shown?";

        private Gallery(List<MediaValue> images) {
            this.images = images;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }
}

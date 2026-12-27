package objectview.render;

import objectview.media.ImagePane;
import objectview.media.ImagePreviewProvider;
import objectview.media.MediaValue;
import objectview.utils.swing.CachedImage;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.util.HashMap;
import java.util.Map;

/**
 * The shared rendering boundary between a data-only {@link MediaValue} and Swing.
 * Card and table layouts deliberately remain different components, but they must
 * agree on how a media source is interpreted and how its full image is opened.
 */
public final class MediaRenderSupport {
    private record Source(String url, boolean svg) { }

    private static final ReferenceQueue<CachedImage> reclaimedImages = new ReferenceQueue<>();
    private static final Map<Source, CachedImageReference> images = new HashMap<>();

    private static final class CachedImageReference extends SoftReference<CachedImage> {
        private final Source source;

        private CachedImageReference(Source source, CachedImage image) {
            super(image, reclaimedImages);
            this.source = source;
        }
    }

    private MediaRenderSupport() {}

    /** Creates the same lazy thumbnail pane used by card rendering. */
    public static ImagePane imagePane(MediaValue media) {
        if (!hasSource(media)) return null;
        try {
            return new ImagePane(
                    media.mediaLabel(), null, cachedImage(media), true, false,
                    ImagePane.ImageKind.THUMB, ImagePane.LoadPolicy.ON_PAINT);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static synchronized CachedImage cachedImage(MediaValue media) {
        CachedImageReference reclaimed;
        while ((reclaimed = (CachedImageReference) reclaimedImages.poll()) != null) {
            images.remove(reclaimed.source, reclaimed);
        }

        var source = new Source(media.mediaUrl(), media.mediaSvg());
        var reference = images.get(source);
        var image = reference == null ? null : reference.get();
        if (image == null) {
            image = new CachedImage(media.mediaLabel(), source.url(), source.svg(),
                    ImagePreviewProvider.forSource(source.url()));
            images.put(source, new CachedImageReference(source, image));
        }
        return image;
    }

    private static boolean hasSource(MediaValue media) {
        return media != null && media.mediaUrl() != null && !media.mediaUrl().isBlank();
    }
}

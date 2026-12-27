package objectview.media;

import java.util.List;
import java.util.ServiceLoader;

/** Allows a host to supply a smaller raster rendition of a card's original image. */
public interface ImagePreviewProvider {
    /** A raster preview URL, or an empty string when this source has no preview. */
    String previewUrl(String sourceUrl);

    static String forSource(String sourceUrl) {
        return Providers.ALL.stream()
                .map(provider -> provider.previewUrl(sourceUrl))
                .filter(url -> url != null && !url.isBlank() && !url.equals(sourceUrl))
                .findFirst().orElse("");
    }

    final class Providers {
        private static final List<ImagePreviewProvider> ALL = ServiceLoader.load(ImagePreviewProvider.class)
                .stream().map(ServiceLoader.Provider::get).toList();

        private Providers() {}
    }
}

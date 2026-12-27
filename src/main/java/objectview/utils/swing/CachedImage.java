package objectview.utils.swing;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;

import objectview.utils.UrlOpener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Generic lazy cached image.
 *
 * No flag-specific directories, JPEG fallback maps, Constants, or ResourceFinder.
 * Bytes are read only on first getThumbImage()/getFullImage().
 */
public class CachedImage {

    private static final Logger log = LoggerFactory.getLogger(CachedImage.class);

    private static final double MAX_IMAGE_WIDTH = 600;
    private static final double MAX_IMAGE_HEIGHT = 400;
    private static final double MAX_THUMB_WIDTH = 150;
    private static final double MAX_THUMB_HEIGHT = 150;

    private final String filename;
    private final String url;
    private final String previewUrl;
    private boolean svg;
    private final String forDebug;

    private boolean bytesLoaded;
    private byte[] imageBuf;
    private boolean rasterPreviewLoaded;
    private Image full;
    private volatile Image thumb;

    private int fullImageWidth = -1;
    private int fullImageHeight = -1;

    public CachedImage(String filename, String url, boolean svg) {
        this(filename, url, svg, "");
    }

    public CachedImage(String filename, String url, boolean svg, String previewUrl) {
        this.filename = filename;
        this.url = url;
        this.svg = svg;
        this.previewUrl = previewUrl == null ? "" : previewUrl;
        this.forDebug = filename + ", " + (url != null && url.startsWith("data:") ? "embedded image" : url);
    }

    public CachedImage(Image full) {
        this.filename = null;
        this.url = null;
        this.previewUrl = "";
        this.svg = false;
        this.full = toBufferedImage(full);
        this.bytesLoaded = true;
        this.fullImageWidth = full.getWidth(null);
        this.fullImageHeight = full.getHeight(null);
        this.forDebug = "from image";
    }

    public String getForDebug() {
        return forDebug;
    }

    public int getFullImageWidth() {
        return fullImageWidth;
    }

    public int getFullImageHeight() {
        return fullImageHeight;
    }

    public Image getImage() throws Exception {
        return getThumbImage();
    }

    public synchronized Image getFullImage() throws Exception {
        ensureBytesLoaded();

        if (full != null) {
            return full;
        }

        return readImageFromImageBuf(MAX_IMAGE_WIDTH, MAX_IMAGE_HEIGHT, false);
    }

    public synchronized Image getThumbImage() throws Exception {
        ensureBytesLoaded();

        if (thumb == null) {
            thumb = readImageFromImageBuf(MAX_THUMB_WIDTH, MAX_THUMB_HEIGHT, true);
        }

        return thumb;
    }

    /** A thumbnail already decoded, without starting or waiting on a download. */
    public Image thumbnailIfLoaded() { return thumb; }

    protected void setSvg(boolean svg) {
        this.svg = svg;
    }

    protected void ensureBytesLoaded() throws Exception {
        if (bytesLoaded) {
            return;
        }

        readToImageBuf(usesPreview() ? previewUrl : loadableSource());
        rasterPreviewLoaded = usesPreview();
        bytesLoaded = true;
    }

    public boolean usesPreview() {
        return !previewUrl.isBlank();
    }

    private String loadableSource() {
        String source = url;

        if ((source == null || source.isBlank())
                && looksLikeUrl(filename)) {
            source = filename;
        }

        if (source == null || source.isBlank()) {
            throw new IllegalStateException(
                    "CachedImage has no URL: " + forDebug);
        }

        // A non-URL source is a Wikimedia Commons file TITLE (e.g. "Coat of arms of X"),
        // not a loadable URL — resolve it to an (encoded) Special:FilePath link instead of
        // letting URI.create choke on the spaces.
        return looksLikeUrl(source) ? source : commonsFilePath(source);
    }

    /** A Commons file title → a loadable {@code Special:FilePath} URL (which redirects to
     *  the actual upload). Strips a leading {@code File:} and percent-encodes the title. */
    private static String commonsFilePath(String title) {
        String name = title.startsWith("File:") ? title.substring(5) : title;
        return "https://commons.wikimedia.org/wiki/Special:FilePath/"
                + java.net.URLEncoder.encode(name.strip(),
                        java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static boolean looksLikeUrl(String s) {
        if (s == null) {
            return false;
        }

        return s.startsWith("file:/")
                || s.startsWith("data:")
                || s.startsWith("http://")
                || s.startsWith("https://");
    }

    protected void setImageBuf(byte[] imageBuf) {
        this.imageBuf = imageBuf;
        this.bytesLoaded = true;
        this.rasterPreviewLoaded = false;
        this.full = null;
        this.thumb = null;
    }

    protected boolean hasImageBuf() {
        return imageBuf != null;
    }

    protected String filename() {
        return filename;
    }

    protected String url() {
        return url;
    }

    public boolean isSvg() {
        return svg;
    }

    /** The best serializable source for this image — an explicit URL if set, else the
     *  filename/key it was built from. Lets a persisted media value point back at the
     *  original source instead of carrying rendered pixels. Subclasses override to
     *  resolve a key into a loadable URL. */
    public String sourceUrl() {
        return url != null && !url.isBlank() ? url : filename;
    }

    protected void readToImageBuf(String url) throws Exception {
        try (InputStream in = UrlOpener.open(url)) {
            imageBuf = in.readAllBytes();
        } catch (Exception e) {
            System.err.printf("CachedImage: failed reading %s: %s%n",
                    url,
                    e.getMessage());
            throw e;
        }
    }

    private Image readImageFromImageBuf(
            double maxWidth,
            double maxHeight,
            boolean jpeg) throws Exception {

        if (imageBuf == null) {
            throw new IllegalStateException("No image bytes loaded: " + forDebug);
        }

        BufferedImage decoded = decode(jpeg);
        try {
            return scaleFullImage(decoded, maxWidth, maxHeight);
        } finally {
            decoded.flush();
        }
    }

    private BufferedImage decode(boolean jpeg) throws Exception {
        if (!svg || rasterPreviewLoaded) return decodeRaster(imageBuf);

        SvgRasterizer rasterizer = SvgRasterizer.active();
        try {
            synchronized (CachedImage.class) {
                byte[] raster = rasterizer.rasterize(imageBuf, jpeg);
                if (raster == null) {
                    throw new IllegalStateException("No SVG renderer available: " + forDebug);
                }
                return decodeRaster(raster);
            }
        } catch (Exception svgFailure) {
            String fallback = rasterizer.rasterFallbackUrl(loadableSource());
            log.debug("Local SVG rendering failed for {} ({}). Preview URL: {}", forDebug,
                    jpeg ? "thumbnail" : "full image", fallback, svgFailure);
            if (fallback.isBlank()) throw svgFailure;
            try (InputStream in = UrlOpener.open(fallback)) {
                byte[] raster = in.readAllBytes();
                BufferedImage decoded = decodeRaster(raster);
                imageBuf = raster;
                rasterPreviewLoaded = true;
                log.info("Using a raster preview for {}", forDebug);
                return decoded;
            } catch (Exception previewFailure) {
                previewFailure.addSuppressed(svgFailure);
                throw previewFailure;
            }
        }
    }

    private BufferedImage decodeRaster(byte[] bytes) throws IOException {
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(bytes));
        if (decoded == null) {
            throw new IllegalStateException("ImageIO could not decode image: " + forDebug);
        }
        return decoded;
    }

    private Image scaleFullImage(
            Image image,
            double maxWidth,
            double maxHeight) {

        if (fullImageHeight == -1) {
            fullImageHeight = image.getHeight(null);
            fullImageWidth = image.getWidth(null);
        }

        return scaleImage(image, maxWidth, maxHeight);
    }

    public static Image scaleImage(Image image, double maxWidth, double maxHeight) {
        int w = image.getWidth(null);
        int h = image.getHeight(null);

        double m = Math.max(w / maxWidth, h / maxHeight);

        int targetW = m > 1 ? Math.max(1, (int) Math.round(w / m)) : w;
        int targetH = m > 1 ? Math.max(1, (int) Math.round(h / m)) : h;

        BufferedImage scaled =
                new BufferedImage(
                        targetW,
                        targetH,
                        hasAlpha(image)
                                ? BufferedImage.TYPE_INT_ARGB
                                : BufferedImage.TYPE_INT_RGB);

        Graphics2D g = scaled.createGraphics();

        try {
            g.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(
                    RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(image, 0, 0, targetW, targetH, null);
        } finally {
            g.dispose();
        }

        return scaled;
    }

    private static boolean hasAlpha(Image image) {
        return image instanceof BufferedImage b
                ? b.getColorModel().hasAlpha()
                : true;
    }

    private static BufferedImage toBufferedImage(Image image) {
        if (image instanceof BufferedImage b) {
            return b;
        }

        BufferedImage buffered =
                new BufferedImage(
                        image.getWidth(null),
                        image.getHeight(null),
                        hasAlpha(image)
                                ? BufferedImage.TYPE_INT_ARGB
                                : BufferedImage.TYPE_INT_RGB);

        Graphics2D g = buffered.createGraphics();

        try {
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }

        return buffered;
    }
}

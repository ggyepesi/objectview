package objectview.utils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

public class UrlOpener {
    private static final String userAgent =
            userAgent("ObjectView/1.0", "https://github.com/ggyepesi/objectview");

    private static final int CONNECT_TIMEOUT_MILLIS = 15000;
    private static final int READ_TIMEOUT_MILLIS = 30000;

    private static final long MIN_DELAY_MILLIS = 300;
    private static long lastRequestTime = 0;

    /** A descriptive request identity with an optional operator contact. */
    public static String userAgent(String product, String projectUrl) {
        String contact = System.getProperty("objectview.http.contact", "").strip();
        return product + " (" + (contact.isEmpty() ? projectUrl : contact) + ")";
    }

    public static InputStream open(String url) throws Exception {
        if (url != null && url.strip().regionMatches(true, 0, "data:", 0, 5)) {
            return new ByteArrayInputStream(dataBytes(url.strip()));
        }
        return open(address(url));
    }

    /**
     * The bytes a {@code data:} URL carries (RFC 2397): base64 when the media type ends in
     * {@code ;base64}, percent-encoded otherwise. The JDK has no handler for the scheme, so
     * a value that stores its content inline would otherwise fail to open.
     */
    static byte[] dataBytes(String url) throws MalformedURLException {
        int comma = url.indexOf(',');
        if (comma < 0) throw new MalformedURLException("data: URL without a comma");
        byte[] payload = url.substring(comma + 1).getBytes(StandardCharsets.UTF_8);
        if (url.indexOf('%', comma + 1) >= 0) payload = decodePercentEscapes(payload);
        String header = url.substring(5, comma);
        return header.toLowerCase(Locale.ROOT).endsWith(";base64")
                ? Base64.getDecoder().decode(payload) : payload;
    }

    private static byte[] decodePercentEscapes(byte[] payload) throws MalformedURLException {
        var decoded = new ByteArrayOutputStream(payload.length);
        for (int i = 0; i < payload.length; i++) {
            if (payload[i] != '%') {
                decoded.write(payload[i]);
                continue;
            }
            if (i + 2 >= payload.length) throw new MalformedURLException("Incomplete data: URL escape");
            int high = Character.digit((char) payload[++i], 16);
            int low = Character.digit((char) payload[++i], 16);
            if (high < 0 || low < 0) throw new MalformedURLException("Invalid data: URL escape");
            decoded.write((high << 4) | low);
        }
        return decoded.toByteArray();
    }

    /**
     * Source APIs sometimes return a human-readable URL with literal spaces in its
     * path. URL accepts that spelling inconsistently across protocol handlers, while
     * URI rejects it before the request. Normalize only those literal spaces here;
     * existing percent escapes remain untouched.
     */
    static URL address(String url) throws java.net.MalformedURLException {
        if (url == null) throw new java.net.MalformedURLException("URL is null");
        return new URL(url.trim().replace(" ", "%20"));
    }

    public static InputStream open(URL url) throws Exception {
        String protocol = url.getProtocol();

        if ("http".equalsIgnoreCase(protocol)
                || "https".equalsIgnoreCase(protocol)) {
            return openHttp(url);
        }

        // file:, jar:, resource-like URLs, etc.
        return url.openStream();
    }

    private static InputStream openHttp(URL url) throws Exception {
        return openHttp(url, 8);
    }

    private static InputStream openHttp(URL url, int redirectsLeft) throws Exception {
        int transientAttemptsLeft = 4;
        while (true) {
            HttpURLConnection connection;

            try {
                waitIfTooSoon();

                connection = (HttpURLConnection) url.openConnection();

                // Follow redirects OURSELVES so http -> https (cross-protocol) hops are
                // taken too. HttpURLConnection's built-in follower refuses those by
                // design, which broke Commons Special:FilePath image URLs (an http
                // DBpedia depiction redirects to https upload.wikimedia — the pane then
                // got the redirect body instead of the image bytes: "image failed").
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", userAgent);
                connection.setRequestProperty("Connection", "close");

                connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
                connection.setReadTimeout(READ_TIMEOUT_MILLIS);

                int responseCode = connection.getResponseCode();

                if (responseCode == 429) {
                    sleepRetryAfter(connection, 5000);
                    continue;
                }

                // Transient server-side failures (WDQS/Commons under load return these):
                // retry a bounded number of times with a short backoff before giving up,
                // so a momentary 503 doesn't surface as a hard error to every caller.
                if ((responseCode == 502 || responseCode == 503 || responseCode == 504)
                        && transientAttemptsLeft-- > 0) {
                    connection.disconnect();
                    System.out.println("HTTP " + responseCode + " (transient) for "
                            + url + ", retrying in 2 seconds...");
                    Thread.sleep(2000);
                    continue;
                }

                if (responseCode >= 300 && responseCode < 400) {
                    String location = connection.getHeaderField("Location");
                    connection.disconnect();
                    if (location == null || redirectsLeft <= 0) {
                        throw new RuntimeException("HTTP " + responseCode
                                + " (unfollowable redirect) for " + url);
                    }
                    return openHttp(new URL(url, location), redirectsLeft - 1);
                }

                if (responseCode >= 400) {
                    connection.disconnect();
                    throw new HttpStatusException(responseCode, url);
                }

                return connection.getInputStream();

            } catch (Exception e) {
                if (isTimeout(e)) {
                    System.out.println(
                            "Timeout for " + url
                                    + ", retrying in 5 seconds...");
                    Thread.sleep(5000);
                    continue;
                }

                throw e;
            }
        }
    }

    private static synchronized void waitIfTooSoon()
            throws InterruptedException {

        long now = System.currentTimeMillis();
        long elapsed = now - lastRequestTime;

        if (elapsed < MIN_DELAY_MILLIS) {
            Thread.sleep(MIN_DELAY_MILLIS - elapsed);
        }

        lastRequestTime = System.currentTimeMillis();
    }

    private static void sleepRetryAfter(
            HttpURLConnection connection,
            long defaultMillis)
            throws Exception {

        long millis = RetryAfter.millis(
                connection.getHeaderField("Retry-After"), defaultMillis);

        System.out.println(
                "HTTP 429. Sleeping "
                        + millis / 1000
                        + " seconds");

        Thread.sleep(millis);
    }

    private static boolean isTimeout(Exception e) {
        String message = e.getMessage();

        return message != null
                && (message.contains("Operation timed out")
                || message.contains("timed out")
                || message.contains("Read timed out")
                || message.contains("connect timed out"));
    }

    /**
     * A final HTTP error status. Some services answer "nothing recorded" with 404, and a
     * caller must be able to tell that from a failure without reading the message.
     */
    public static final class HttpStatusException extends RuntimeException {
        private final int status;

        public HttpStatusException(int status, URL url) {
            super("HTTP " + status + " for " + url);
            this.status = status;
        }

        public int status() { return status; }
    }
}

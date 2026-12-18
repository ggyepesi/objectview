package objectview.utils;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A media value may carry its content inline as a {@code data:} URL. The JDK has no
 * handler for that scheme, so opening one failed and the image showed as missing.
 */
class UrlOpenerDataUrlTest {
    private static final String SVG = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>";

    @Test void aBase64DataUrlOpensToItsBytes() throws Exception {
        String url = "data:image/svg+xml;base64,"
                + Base64.getEncoder().encodeToString(SVG.getBytes(StandardCharsets.UTF_8));
        try (var in = UrlOpener.open(url)) {
            assertEquals(SVG, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test void aPercentEncodedBinaryDataUrlPreservesHighBytesAndLiteralPlus() throws Exception {
        try (var in = UrlOpener.open("data:application/octet-stream,%89%FF+%00")) {
            assertArrayEquals(new byte[]{(byte) 0x89, (byte) 0xff, '+', 0}, in.readAllBytes());
        }
    }

    @Test void aBase64DataUrlCanHavePercentEscapedPadding() throws Exception {
        try (var in = UrlOpener.open("data:application/octet-stream;base64,/w%3D%3D")) {
            assertArrayEquals(new byte[]{(byte) 0xff}, in.readAllBytes());
        }
    }

    @Test void aPercentEncodedDataUrlOpensToItsBytes() throws Exception {
        String url = "data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E";
        try (var in = UrlOpener.open(url)) {
            assertEquals(SVG, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}

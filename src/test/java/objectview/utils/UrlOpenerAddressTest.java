package objectview.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A source image URL may contain a literal space; rendering must reach the request. */
class UrlOpenerAddressTest {

    @Test void theExactMetImageUrlKeepsItsPathAndEscapesItsSpace() throws Exception {
        String source = "https://images.metmuseum.org/CRDImages/eg/web-large/"
                + "23.3.189 (1).jpg";

        assertEquals("https://images.metmuseum.org/CRDImages/eg/web-large/"
                        + "23.3.189%20(1).jpg",
                UrlOpener.address(source).toExternalForm());
    }

    @Test void anExistingEscapeIsNotEscapedAgain() throws Exception {
        String source = "https://example.test/already%20encoded.jpg";

        assertEquals(source, UrlOpener.address(source).toExternalForm());
    }

    @Test void aPublicProjectUrlIsTheDefaultAndAnOperatorCanSupplyAContact() {
        String property = "objectview.http.contact";
        String previous = System.getProperty(property);
        try {
            System.clearProperty(property);
            assertEquals("Demo/1.0 (https://example.test/project)",
                    UrlOpener.userAgent("Demo/1.0", "https://example.test/project"));
            System.setProperty(property, " https://example.test/contact ");
            assertEquals("Demo/1.0 (https://example.test/contact)",
                    UrlOpener.userAgent("Demo/1.0", "https://example.test/project"));
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }
}

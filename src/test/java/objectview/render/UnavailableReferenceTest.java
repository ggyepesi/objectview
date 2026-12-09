package objectview.render;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.search.SearchPanel;
import objectview.view.SearchableView;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A link that only carries an address is followed by its host. When the host already
 * knows the address leads nowhere, the reader sees that as text from the first paint —
 * in a card and in a table alike — rather than a link that only fails once clicked.
 */
class UnavailableReferenceTest {

    @Test void aKnownMissingTargetIsTextInACard() throws Exception {
        var country = new Country("United States", new Link("Q1860", "English"));
        JComponent card = render(() -> new Card(country, ViewConfig.of(Country.class), context(false), false));
        assertTrue(paints(card, "English (not available)"), "the caption says the target is missing");
        assertFalse(contains(card, ReferenceRow.class), "nothing to click");
    }

    @Test void aKnownMissingTargetIsTextInATable() throws Exception {
        var country = new Country("United States", new Link("Q1860", "English"));
        JComponent row = render(() -> SearchableView.builder(List.of(country))
                .mode(RenderingMode.TABLE)
                .sample(country)
                .renderContext(context(false))
                .configState(new SearchPanel.ConfigState(null, null, ViewConfig.of(Country.class)))
                .build().table().row(country));
        assertTrue(paints(row, "English (not available)"));
    }

    @Test void anAvailableTargetStaysALink() throws Exception {
        var country = new Country("United States", new Link("Q1860", "English"));
        JComponent card = render(() -> new Card(country, ViewConfig.of(Country.class), context(true), false));
        assertTrue(contains(card, ReferenceRow.class));
        assertFalse(paints(card, "English (not available)"));
    }

    private static RenderContext context(boolean available) {
        var context = new RenderContext();
        context.setReferenceOpener(new RenderContext.ReferenceOpener() {
            @Override public boolean open(Viewable target, Component origin, Runnable unavailable) {
                return true;
            }

            @Override public boolean available(Viewable target) { return available; }
        });
        return context;
    }

    private static JComponent render(java.util.function.Supplier<JComponent> build) throws Exception {
        JComponent[] rendered = new JComponent[1];
        SwingUtilities.invokeAndWait(() -> rendered[0] = build.get());
        return rendered[0];
    }

    private static boolean paints(Component root, String text) {
        if (root instanceof TextRow row && row.matchesRenderedText(List.of(text), true)) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) if (paints(child, text)) return true;
        }
        return false;
    }

    private static boolean contains(Component root, Class<?> type) {
        if (type.isInstance(root)) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) if (contains(child, type)) return true;
        }
        return false;
    }

    public static final class Country extends ViewableAdapter {
        private final String name;
        private final Link language;

        Country(String name, Link language) {
            this.name = name;
            this.language = language;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    public static final class Link extends ViewableAdapter {
        private final String id;
        private final String label;

        Link(String id, String label) {
            this.id = id;
            this.label = label;
        }

        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return label; }
        @Override public boolean navigationOnly() { return true; }
    }
}

package objectview.render;

import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldProperties;
import objectview.field.LinkedTextSequence;
import objectview.media.ImagePane;
import objectview.media.MediaValueData;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Container;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ValueRendererDispatchTest {

    @Test void eachStringUsesItsOwnPresentation() {
        assertNotNull(find(render("https://example.com/photo.jpg"), ImagePane.class));
        assertInstanceOf(LinkRow.class, render("https://example.com/page"));
        assertInstanceOf(TextRow.class, render("ordinary text"));
    }

    @Test void mixedCollectionsAndMapsDispatchTheirLeaves() {
        JComponent collection = render(List.of(
                "https://example.com/photo.webp",
                "https://example.com/page",
                "ordinary text"));
        assertNotNull(find(collection, ImagePane.class));
        assertNotNull(find(collection, LinkRow.class));
        assertNotNull(find(collection, TextRow.class));

        JComponent map = render(Map.of(
                "https://example.com/key", "https://example.com/photo.png"));
        assertNotNull(find(map, LinkRow.class), "URL keys are dispatched too");
        assertNotNull(find(map, ImagePane.class), "map values are dispatched");
    }

    @Test void anExpandedTextListKeepsItsMemberLinks() {
        var labels = List.of("first", "second");
        var field = FieldRef.withValueText(FieldRef.of("value", FieldKind.COLLECTION,
                "List<String>", false, true, false), (owner, value) -> LinkedTextSequence.of(
                LinkedTextSequence.text((String) value), LinkedTextSequence.text(" · "),
                LinkedTextSequence.link("Source", "https://example.test/" + value)));
        var context = new RenderContext();
        context.setCollectionExpanded(labels, true);
        var component = Card.renderFieldComponent(new Owner(), field, FieldPath.of("value"), labels,
                null, null, context, false, true);
        assertEquals(List.of("https://example.test/first"), find(component, TextRow.class).linkedUrls());
    }

    @Test void renderingAnImagePaneUsesALayoutOwnedCopy() throws Exception {
        ImagePane stored = new ImagePane(
                "photo", "https://example.com/photo.jpg", null,
                false, false, false);

        ImagePane rendered = find(render(stored), ImagePane.class);

        assertNotNull(rendered);
        assertNotSame(stored, rendered,
                "table/card sizing must not mutate the component stored in the domain");
    }

    @Test void imageComponentIsNotStretchedAwayFromItsAspectRatio() throws Exception {
        ImagePane stored = new ImagePane(
                "photo", "https://example.com/photo.jpg", null,
                false, false, false);
        JComponent rendered = render(stored);
        ImagePane image = find(rendered, ImagePane.class);

        assertNotNull(image);
        Container parent = image.getParent();
        GridBagConstraints constraints =
                ((GridBagLayout) parent.getLayout()).getConstraints(image);
        assertEquals(GridBagConstraints.NONE, constraints.fill,
                "the field can grow without turning the image into a grey rectangle");
        assertEquals(Boolean.TRUE, ((JComponent) parent).getClientProperty(
                FieldProperties.CONTENT_SIZED_PROPERTY));
    }

    @Test void aCardKeepsTheWholeMediaFieldContentSized() {
        Portrait portrait = new Portrait();
        Card card = new Card(portrait, ViewConfig.of(Portrait.class),
                new RenderContext(List.of(portrait)), false);
        ImagePane image = find(card, ImagePane.class);

        assertNotNull(image);
        JComponent field = (JComponent) image.getParent();
        assertSame(card, field.getParent());
        GridBagConstraints constraints =
                ((GridBagLayout) card.getLayout()).getConstraints(field);
        assertEquals(GridBagConstraints.NONE, constraints.fill,
                "the titled media field must fit the image, not the card row");
        assertEquals(0.0, constraints.weightx);
    }

    /**
     * A card decides what to render BEFORE delegating here: ordinary values fold into
     * one painted text block, which nothing downstream can turn back into a link or an
     * image. Taught only ValueRenderer, the same field showed a picture in TABLE mode
     * and unclickable text in CARD mode — one view-mode toggle apart, same data.
     */
    @Test void aCardShowsWhatTheValueDenotesRatherThanItsText() {
        Card card = new Card(new Linked(), ViewConfig.of(Linked.class),
                new RenderContext(List.of()), false);

        assertNotNull(find(card, ImagePane.class),
                "an image address renders as the image, in a card as in a table");
        assertNotNull(find(card, LinkRow.class),
                "a URL renders as a link, in a card as in a table");
        assertNotNull(find(card, TextBlock.class),
                "ordinary values still share the painted, drag-to-select block");
    }

    @Test void inlineMediaCollectionIsNotMistakenForStructuralViewables() {
        Illustrated illustrated = new Illustrated();
        RenderContext context = new RenderContext(List.of(illustrated));
        context.setCollectionExpanded(illustrated.image, true);
        Card card = new Card(illustrated, ViewConfig.of(Illustrated.class),
                context, false);

        assertNotNull(find(card, ImagePane.class),
                "INLINE media is still value data; the structural inline renderer "
                        + "must not discard its non-Viewable members after the "
                        + "collection is expanded");
    }

    private static final class Linked extends objectview.ViewableAdapter {
        @objectview.annotations.DisplayField
        private final String name = "one";
        private final String note = "ordinary text";
        private final String photo = "https://example.com/photo.jpg";
        private final String page = "https://example.com/page";

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Illustrated extends objectview.ViewableAdapter {
        @objectview.annotations.DisplayField private final String name = "one";
        @objectview.annotations.Inline
        private final List<MediaValueData> image = List.of(
                new MediaValueData("portrait", "https://example.com/photo.jpg", false));
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Portrait extends objectview.ViewableAdapter {
        @objectview.annotations.DisplayField private final String name = "one";
        private final MediaValueData image = new MediaValueData(
                "portrait", "https://example.com/photo.jpg", false);
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    /** A value as the field of a card, its collection opened, so a collection's members
     *  reach the leaf painter through the same decisions a card makes. */
    private static JComponent render(Object value) {
        boolean many = value instanceof java.util.Collection<?> || value instanceof Map<?, ?>;
        FieldRef field = FieldRef.of("value",
                many ? FieldKind.COLLECTION : FieldKind.UNKNOWN,
                null, false, many, false);
        RenderContext context = new RenderContext();
        if (many) context.setCollectionExpanded(value, true);
        return Card.renderFieldComponent(new Owner(), field, FieldPath.of("value"), value,
                null, null, context, false, true);
    }

    private static final class Owner extends objectview.ViewableAdapter {
        @Override public String getIdentifier() { return "owner"; }
        @Override public String getDisplayName() { return "owner"; }
    }

    private static <T extends Component> T find(Component root, Class<T> type) {
        if (root == null) return null;
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T found = find(child, type);
                if (found != null) return found;
            }
        }
        return null;
    }
}

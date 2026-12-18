package objectview.render;

import objectview.ViewableAdapter;
import objectview.annotations.Inline;
import objectview.field.DynamicFields;
import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.field.FieldProperties;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.media.ImagePane;
import objectview.media.MediaValueData;
import objectview.search.SearchPanel;
import objectview.view.SearchableView;
import objectview.viewconfig.FieldTypeSource;
import objectview.viewconfig.ViewConfig;
import objectview.virtual.VirtualizedCardList;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.imageio.ImageIO;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.border.TitledBorder;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicCollectionCardTest {

    @Test
    void aCompletedLargeInlineCollectionMaterializesOnlyVisibleRows() throws Exception {
        LiveParent parent = new LiveParent();
        LiveChild first = new LiveChild("request 0", "done");
        parent.steps.add(first);
        for (int i = 1; i < 14_000; i++) {
            parent.steps.add(new LiveChild("request " + i, "done"));
        }

        Card[] card = new Card[1];
        RenderContext context = new RenderContext();
        context.setCollectionExpanded(parent.steps, true);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            card[0] = new Card(
                    parent, liveParentConfig(), context, false);
            card[0].setSize(900, 700);
            layoutTree(card[0]);
        });

        VirtualizedCardList virtual = find(card[0], VirtualizedCardList.class);
        assertNotNull(virtual, "a large inline collection must use the shared virtual list");
        assertEquals(14_000, virtual.items().size());
        assertTrue(count(card[0], ReferenceRow.class) < 100,
                "the UI must not contain one Swing row per completed request");
        assertTrue(collectionHeader(card[0], "steps").getToolTipText()
                .contains("14000 items"));

        JComponent rowBefore = virtual.builtCard(first);
        assertNotNull(rowBefore);
        context.setExpanded(first, true);
        javax.swing.SwingUtilities.invokeAndWait(() ->
                RenderRefreshHost.refreshAncestor(find(rowBefore, ReferenceRow.class)));
        assertNotSame(rowBefore, virtual.builtCard(first),
                "opening one request must rematerialize only its virtual row");
        assertSame(virtual, find(card[0], VirtualizedCardList.class),
                "opening a request must preserve the containing list and its scroll state");
        assertNotNull(find(virtual.builtCard(first), TextBlock.class));
        render(card[0], "target/ui-artifacts/large-inline-collection.png");
    }

    @Test
    void aLargeReferenceCollectionFieldVirtualizesLikeAnInlineOne() throws Exception {
        // @Inline and @Reference are relation policies over the same object-occurrence
        // renderer. A former split virtualized only one path, leaving the other to
        // build one ReferenceRow per member — measured on a real position hierarchy
        // as 124,087 live rows behind 114 cards. The ceiling belongs to the shared
        // collection path because it is the same problem.
        Superclassed subject = new Superclassed("Mayor of Aast");
        for (int i = 0; i < 14_000; i++) {
            subject.superClasses.add(new Superclassed("kind of position " + i));
        }

        // A large collection renders collapsed, so the rows only appear when the
        // reader opens it — which is exactly when the event thread stopped coming
        // back. Expand it, or the test watches a header and proves nothing.
        RenderContext context = new RenderContext();
        context.setCollectionExpanded(subject.superClasses, true);

        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            card[0] = new Card(subject, ViewConfig.of(Superclassed.class),
                    context, false);
            card[0].setSize(900, 700);
            layoutTree(card[0]);
        });

        VirtualizedCardList virtual = find(card[0], VirtualizedCardList.class);
        assertNotNull(virtual,
                "a reference collection must use the shared virtual list too");
        assertEquals(14_000, virtual.items().size());
        assertTrue(count(card[0], ReferenceRow.class) < 100,
                "one Swing row per member is what a card cannot afford: "
                        + count(card[0], ReferenceRow.class));
    }

    @Test
    void aHitDeepInAVirtualizedReferenceCollectionIsScrolledTo() throws Exception {
        // Virtualizing the collection removed the freeze and took the matching row's
        // component with it: search still found the value, found no component for it,
        // and badged the hit as hidden — an honest count pointing at something the UI
        // would not go to. Revealing the PATH opens the collection; revealing the
        // MEMBER is the second step, and only the card knows the list to scroll.
        Superclassed subject = new Superclassed("mayor of a place in France");
        Superclassed deep = new Superclassed("Mayor of Kingersheim");
        for (int i = 0; i < 14_000; i++) {
            subject.superClasses.add(i == 9_137 ? deep
                    : new Superclassed("Mayor of Commune " + i));
        }
        RenderContext context = new RenderContext();
        context.setCollectionExpanded(subject.superClasses, true);

        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            card[0] = new Card(subject, ViewConfig.of(Superclassed.class),
                    context, false);
            card[0].setSize(900, 700);
            layoutTree(card[0]);
        });
        VirtualizedCardList virtual = find(card[0], VirtualizedCardList.class);
        assertNotNull(virtual);
        assertNull(virtual.builtCard(deep),
                "the matching member starts unbuilt, which is why the hit was hidden");

        Component revealed = card[0].revealPathMember(
                FieldPath.of("superClasses"), List.of(deep));

        assertNotNull(revealed, "the card must find the list holding the member");
        assertNotNull(virtual.builtCard(deep),
                "and scroll it into view so a component exists to highlight");
    }

    @Test
    void aGrowingInlineCollectionSwitchesToVirtualRenderingAtTheBoundary()
            throws Exception {
        LiveParent parent = new LiveParent();
        for (int i = 0; i < 200; i++) {
            parent.steps.add(new LiveChild("request " + i, "done"));
        }

        Card[] card = new Card[1];
        RenderContext context = new RenderContext();
        context.setCollectionExpanded(parent.steps, true);
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(
                        parent, liveParentConfig(), context, false));
        assertEquals(200, count(card[0], ReferenceRow.class));

        LiveChild next = new LiveChild("request 200", "done");
        parent.steps.add(next);
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0].updateInlineCollections(List.of(next)));

        VirtualizedCardList virtual = find(card[0], VirtualizedCardList.class);
        assertNotNull(virtual);
        assertEquals(201, virtual.items().size());
        assertTrue(collectionHeader(card[0], "steps").getToolTipText()
                .contains("201 items"));
    }

    @Test
    void aSingletonReferenceKeepsItsOwnNavigationAndDisclosure() {
        ReferenceParent parent = new ReferenceParent();
        LiveChild child = new LiveChild("request", "request detail");
        parent.steps.add(child);
        RenderContext context = new RenderContext(List.of(parent, child));
        Card card = new Card(parent, liveParentConfig(), context, false);

        assertNull(collectionHeader(card, "steps"));
        ReferenceRow row = find(card, ReferenceRow.class);
        assertNotNull(row);
        assertTrue(row.navigatesToTopLevel());
        assertNull(find(card, TextBlock.class), "the member's own fields start folded");
        assertNotNull(card.revealPathMember(FieldPath.of("steps", "request"), List.of(child)),
                "search still resolves the member by identity");

        row.valueClicked(new java.awt.event.MouseEvent(row, java.awt.event.MouseEvent.MOUSE_CLICKED,
                0, 0, 1, 1, 1, false));
        assertNotNull(find(card, TextBlock.class), "the member's own disclosure opens its fields");
        assertNull(collectionHeader(card, "steps"));
    }

    @Test
    void aLiveCollectionGainsAndLosesItsHeaderAsItCrossesTheSingletonBoundary()
            throws Exception {
        // refreshInlineCollectionCounts exists for exactly this: the collection grew
        // and the card was not rebuilt. Reading the count off the rendered rows made
        // it answer "how many rows are on screen", which is the one thing this call
        // is unable to have changed — so the header could never move.
        LiveParent parent = new LiveParent();
        parent.steps.add(new LiveChild("request 0", "done"));

        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(
                        parent, liveParentConfig(),
                        new RenderContext(), false));
        assertNull(collectionHeader(card[0], "steps"));
        assertEquals(1, count(card[0], ReferenceRow.class));

        LiveChild next = new LiveChild("request 1", "done");
        parent.steps.add(next);
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0].refreshInlineCollectionCounts());

        assertTrue(collectionHeader(card[0], "steps").getToolTipText()
                        .contains("2 items"),
                "the header says how many members the collection has");
        assertEquals(0, count(card[0], ReferenceRow.class), "the new count starts folded");

        parent.steps.remove(next);
        javax.swing.SwingUtilities.invokeAndWait(() -> card[0].refreshInlineCollectionCounts());
        assertNull(collectionHeader(card[0], "steps"));
        assertEquals(1, count(card[0], ReferenceRow.class));
    }

    @Test
    void aLiveInlineCollectionChangesOnlyTheEntryThatChanged() throws Exception {
        LiveParent parent = new LiveParent();
        LiveChild first = new LiveChild("first", "a very long request already opened");
        parent.steps.add(first);
        parent.steps.add(new LiveChild("unchanged sibling", "done"));
        RenderContext context = new RenderContext();
        context.setCollectionExpanded(parent.steps, true);
        context.setExpanded(first, true);

        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(parent, liveParentConfig(), context, false));
        List<ReferenceRow> before = findAll(card[0], ReferenceRow.class);
        assertEquals(2, before.size());
        TextBlock openedRequest = find(card[0], TextBlock.class);
        assertNotNull(openedRequest);

        LiveChild second = new LiveChild("second", "new request");
        parent.steps.add(second);
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0].updateInlineCollections(List.of(second)));

        List<ReferenceRow> afterAppend = findAll(card[0], ReferenceRow.class);
        assertEquals(3, afterAppend.size());
        assertSame(before.get(0), afterAppend.get(0),
                "appending a request must not rebuild an opened sibling");
        assertSame(openedRequest, find(card[0], TextBlock.class),
                "the already-rendered request text remains the same component");

        ReferenceRow secondBeforeUpdate = afterAppend.get(2);
        second.request = "finished request";
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0].updateInlineCollections(List.of(second)));

        List<ReferenceRow> afterUpdate = findAll(card[0], ReferenceRow.class);
        assertSame(before.get(0), afterUpdate.get(0));
        assertNotSame(secondBeforeUpdate, afterUpdate.get(2),
                "only the log entry whose presentation changed is replaced");

        render(card[0], "target/ui-artifacts/live-inline-log.png");
    }

    @Test
    void dynamicCollectionsUseTheSameCollapsibleHeaderAsDeclaredCollections()
            throws Exception {
        DynamicThing thing = new DynamicThing();
        thing.values.put("images", List.of("one", "two"));
        // A snapshot-backed object carries its schema; its map keys never say what
        // fields exist.
        thing.schema = () -> List.of(FieldRef.described("images", "images",
                objectview.field.FieldRole.NONE, FieldKind.COLLECTION, FieldKind.TEXT, "List<String>",
                false, true, null, false, false, false, false, false, "", false));

        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(thing, ViewConfig.of(DynamicThing.class), false));

        assertNotNull(find(card[0], CollectionHeader.class),
                "snapshot-backed collections must retain an expand/collapse chip");
    }

    @Test
    void aDynamicReferenceShowsItsTickedFieldsLikeADeclaredReference()
            throws Exception {
        DynamicThing parent = new DynamicThing("parent");
        DynamicThing child = new DynamicThing("child");
        child.values.put("detail", "shown because it is ticked");
        parent.values.put("child", child);

        Card[] card = new Card[1];
        ViewConfig childConfig = ViewConfig.of(DynamicThing.class);
        childConfig.setAllFields(false);
        childConfig.addField(
                objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                ViewConfig.leaf());
        childConfig.addField("detail", ViewConfig.leaf());
        ViewConfig config = ViewConfig.of(DynamicThing.class);
        config.setAllFields(false);
        config.addField("child", childConfig);
        RenderContext context = new RenderContext();
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(parent, config, context, false));

        assertNotNull(find(card[0], ReferenceRow.class),
                "the ticked DISPLAY names the reference");
        assertEquals(1, count(card[0], Card.class),
                "a captioned reference starts folded under its caption (#398)");

        context.setExpanded(child, true);
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(parent, config, context, false));
        assertEquals(2, count(card[0], Card.class),
                "opened, it shows its ticked detail like a declared reference");
    }

    @Test
    void aSectionRendersItsDeclaredScalarFieldsWhenTheInstanceAlsoHasAnotherClass() throws Exception {
        var place = new DynamicThing("French Guiana");
        place.values.put("flag", new MediaValueData("Flag", "file:/flag.svg", true));
        var cayenne = new DynamicThing("Cayenne");
        place.values.put("capital", cayenne);
        var flag = FieldRef.of("flag", FieldKind.MEDIA, null, false, false, false);
        var capital = FieldRef.of("capital", FieldKind.REFERENCE, null, true, false, false);
        var languages = FieldRef.of("languages", FieldKind.COLLECTION, null, false, true, false);
        FieldSchema region = () -> List.of(flag, capital, languages);
        var regionTypes = new FieldTypeSource() {
            @Override public List<String> fieldNames() {
                return region.fields().stream().map(FieldRef::name).toList();
            }

            @Override public FieldTypeInfo field(String name) {
                var field = region.field(name);
                return field == null ? null : new FieldTypeInfo("", false, false, null,
                        null, field.label(), field.role(), field.kind(), field.valueKind());
            }
        };
        place.schema = () -> List.of(
                FieldRef.of("flag", FieldKind.COLLECTION, null, false, true, false),
                FieldRef.of("capital", FieldKind.COLLECTION, null, true, true, false));
        var config = ViewConfig.leaf().emptyFieldsVisible(false);
        config.addField("flag", ViewConfig.leaf());
        config.addField("capital", objectview.plan.ViewDefaults.displayOnly(
                objectview.plan.TypeShape.of(cayenne, null, null)));
        config.addField("languages", ViewConfig.leaf());

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            for (var mode : RenderingMode.values()) {
                var context = new RenderContext();
                context.setSchemas(type -> "Region".equals(type) ? region : place.schema);
                context.addTopLevels(List.of(cayenne));
                var view = SearchableView.builder(List.of(place)).sample(place)
                        .declaredRootType("Region").fieldTypes(regionTypes).renderContext(context).mode(mode)
                        .configState(new SearchPanel.ConfigState(null, null, config)).build();
                try {
                    var row = view.instanceComponent(place);
                    assertNotNull(find(row, ImagePane.class), mode + " paints the scalar flag");
                    assertTrue(findAll(row, ReferenceRow.class).stream()
                            .anyMatch(reference -> reference.matchesRenderedText(List.of("Cayenne"), true)),
                            mode + " paints the capital");
                    assertEquals(0, count(row, CollectionHeader.class),
                            mode + " hides the empty languages and shows no false collection counts");
                } finally {
                    view.dispose();
                }
            }
        });
    }

    @Test
    void referenceUsesItsFieldConfigWhenLogicalTypesShareOneAdapterClass()
            throws Exception {
        DynamicThing language = new DynamicThing("French");
        language.values.put("nativeName", "français");
        language.schema = () -> List.of(FieldRef.described(
                "nativeName", FieldKind.TEXT, FieldKind.TEXT, "String",
                false, false, null, false, false,
                false, false, "", false));

        DynamicThing state = new DynamicThing("France");
        List<DynamicThing> languages = List.of(language);
        state.values.put("languages", languages);
        state.schema = () -> List.of(FieldRef.described(
                "languages", FieldKind.COLLECTION, FieldKind.REFERENCE,
                "List<Language>", true, true, "Language", false, false,
                false, false, "", true));

        ViewConfig languageConfig = ViewConfig.leaf();
        languageConfig.addField("nativeName", ViewConfig.leaf());
        ViewConfig stateConfig = ViewConfig.leaf();
        stateConfig.addField("languages", languageConfig);

        RenderContext context = new RenderContext();
        context.setCollectionExpanded(languages, true);
        context.setExpanded(language, true);

        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(state, stateConfig, context, false));

        assertNotNull(find(card[0], TextBlock.class),
                "the language field config must not be replaced by the "
                        + "state config merely because both use one adapter class");
    }

    @Test
    void referenceRowsUseTheTargetsQualifiedReferenceLabel() {
        DynamicThing target = new DynamicThing("Vienna") {
            @Override public String getReferenceLabel() {
                return "All/Capitals/VI/Vienna";
            }
        };

        ReferenceRow row = new ReferenceRow(
                "groups", FieldPath.of("groups"), target,
                new RenderContext(), ViewConfig.of(DynamicThing.class),
                "Vienna", false);

        assertEquals("All/Capitals/VI/Vienna",
                row.getClientProperty(
                        FieldProperties.FIELD_VALUE_PROPERTY));
    }

    @Test
    void aReferenceChipCarriesTheCardIdentityDecorationWhenNonNull() throws Exception {
        DynamicThing parent = new DynamicThing("parent");
        DynamicThing decorated = new DynamicThing("decorated");
        DynamicThing plain = new DynamicThing("plain");
        parent.values.put("a", decorated);
        parent.values.put("b", plain);

        RenderContext context = new RenderContext();
        JLabel idChip = new JLabel("Q208045");
        // The same mechanism cards use — here non-null only for one target, so the other
        // reference stays undecorated (scoped to non-null).
        context.setCardDecorator(t -> t == decorated ? idChip : null);

        Card[] card = new Card[1];
        ViewConfig target = ViewConfig.of(DynamicThing.class);
        target.setAllFields(false);
        target.addField(objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                ViewConfig.leaf());
        ViewConfig config = ViewConfig.of(DynamicThing.class);
        config.setAllFields(false);
        config.addField("a", target);
        config.addField("b", target);
        javax.swing.SwingUtilities.invokeAndWait(() ->
                card[0] = new Card(parent, config, context, false));

        assertTrue(contains(card[0], idChip),
                "a reference whose decoration is non-null carries the identity chip");
    }

    @Test
    void aLongCardTitleYieldsSpaceToItsIdentityDecoration() throws Exception {
        DynamicThing value = new DynamicThing(
                "Joseph II, Holy Roman Emperor — Apostolic King of Hungary (1780–1790)");
        JLabel idChip = new JLabel("Q76555");
        RenderContext context = new RenderContext();
        context.setCardDecorator(ignored -> idChip);

        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            card[0] = new Card(value, ViewConfig.of(DynamicThing.class), context, false);
            card[0].setSize(260, 120);
            layoutTree(card[0]);
        });

        JLabel title = findTitleLabel(card[0], idChip);
        assertNotNull(title);
        assertTrue(title.getX() + title.getWidth() <= idChip.getX(),
                "the title's allocated bounds must end before the QID chip begins");
    }

    private static JLabel findTitleLabel(Component root, JLabel decoration) {
        if (root instanceof JLabel label && root != decoration
                && label.getFont().isBold()) return label;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                JLabel found = findTitleLabel(child, decoration);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void layoutTree(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) {
            if (child instanceof Container nested) layoutTree(nested);
        }
    }

    private static TitledBorder titledBorder(Component root, String titlePrefix) {
        if (root instanceof JComponent component
                && component.getBorder() instanceof TitledBorder border
                && border.getTitle().startsWith(titlePrefix)) {
            return border;
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                TitledBorder found = titledBorderOrNull(child, titlePrefix);
                if (found != null) return found;
            }
        }
        throw new AssertionError("No titled border starting with " + titlePrefix);
    }

    private static TitledBorder titledBorderOrNull(Component root, String titlePrefix) {
        if (root instanceof JComponent component
                && component.getBorder() instanceof TitledBorder border
                && border.getTitle().startsWith(titlePrefix)) {
            return border;
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                TitledBorder found = titledBorderOrNull(child, titlePrefix);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static CollectionHeader collectionHeader(Component root, String fieldName) {
        if (root instanceof CollectionHeader header
                && fieldName.equals(header.getClientProperty(
                        FieldProperties.FIELD_NAME_PROPERTY))) {
            return header;
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                CollectionHeader found = collectionHeader(child, fieldName);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void render(JComponent component, String path) throws Exception {
        File artifact = new File(path);
        assertTrue(artifact.getParentFile().mkdirs()
                || artifact.getParentFile().isDirectory());
        BufferedImage image = new BufferedImage(
                900, 320, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(java.awt.Color.WHITE);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            component.setSize(image.getWidth(), image.getHeight());
            layoutTree(component);
            component.paint(graphics);
        });
        graphics.dispose();
        ImageIO.write(image, "png", artifact);
        assertTrue(artifact.isFile());
    }

    private static boolean contains(Component root, Component target) {
        if (root == target) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                if (contains(child, target)) return true;
            }
        }
        return false;
    }

    private static <T extends Component> T find(
            Component root, Class<T> type) {
        if (type.isInstance(root)) {
            return type.cast(root);
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T found = find(child, type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static int count(Component root, Class<?> type) {
        int result = type.isInstance(root) ? 1 : 0;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                result += count(child, type);
            }
        }
        return result;
    }

    private static <T extends Component> List<T> findAll(
            Component root, Class<T> type) {
        List<T> result = new ArrayList<>();
        collect(root, type, result);
        return result;
    }

    private static <T extends Component> void collect(
            Component root, Class<T> type, List<T> result) {
        if (type.isInstance(root)) result.add(type.cast(root));
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                collect(child, type, result);
            }
        }
    }


    /** Every step's caption and request ticked: each virtualized row is a caption
     *  chip with a body. */
    private static ViewConfig liveParentConfig() {
        ViewConfig step = ViewConfig.leaf();
        step.addField("@view:display", ViewConfig.leaf());
        step.addField("request", ViewConfig.leaf());
        ViewConfig parent = ViewConfig.of(LiveParent.class);
        parent.setAllFields(false);
        parent.addField("steps", step);
        return parent;
    }

    /** A plain @Reference collection — the path that is not @Inline. */
    private static final class Superclassed extends ViewableAdapter {
        private final String name;
        @objectview.annotations.Reference
        private final Collection<Superclassed> superClasses = new ArrayList<>();

        private Superclassed(String name) { this.name = name; }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class LiveParent extends ViewableAdapter {
        @Inline
        private final Collection<LiveChild> steps = new ArrayList<>();

        @Override public String getIdentifier() { return "parent"; }
        @Override public String getDisplayName() { return "live log"; }
    }

    private static final class ReferenceParent extends ViewableAdapter {
        @objectview.annotations.Reference
        private final Collection<LiveChild> steps = new ArrayList<>();

        @Override public String getIdentifier() { return "reference parent"; }
        @Override public String getDisplayName() { return "Reference parent"; }
    }

    private static final class LiveChild extends ViewableAdapter {
        private final String name;
        private String request;

        private LiveChild(String name, String request) {
            this.name = name;
            this.request = request;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static class DynamicThing
            extends ViewableAdapter implements DynamicFields {
        private final Map<String, Object> values = new LinkedHashMap<>();
        private final String id;
        private FieldSchema schema;

        private DynamicThing() {
            this("dynamic");
        }

        private DynamicThing(String id) {
            this.id = id;
        }

        @Override public Map<String, Object> dynamicFieldValues() {
            return values;
        }

        @Override public FieldSchema dynamicFieldSchema() {
            return schema;
        }

        @Override public String getIdentifier() {
            return id;
        }

        @Override public String getDisplayName() {
            return id;
        }
    }
}

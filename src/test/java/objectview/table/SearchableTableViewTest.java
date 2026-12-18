package objectview.table;

import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Link;
import objectview.annotations.Inline;
import objectview.field.FieldProperties;
import objectview.field.ViewableFieldPaths;
import objectview.media.ImagePane;
import objectview.media.MediaValue;
import objectview.render.RenderingMode;
import objectview.render.RenderContext;
import objectview.render.LinkRow;
import objectview.render.CollectionHeader;
import objectview.render.ReferenceRow;
import objectview.render.TextRow;
import objectview.search.SearchAndSort;
import objectview.search.SearchPanel;
import objectview.view.SearchableView;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TABLE mode is now a LAYOUT of the card path ({@link ViewableColumnsView}), so these tests
 * assert the component contract — columns come from the view config, and each cell reuses the
 * card path's value components (an image is an {@link ImagePane}, never its label text).
 */
class SearchableTableViewTest {

    @Test void singletonValuesAreInlineInBothCardsAndTableCells() {
        Item single = item("single", List.of("alpha"));
        Item several = item("several", List.of("alpha", "beta"));
        ViewConfig config = ViewConfig.of(Item.class);
        config.setAllFields(false);
        config.addField("tags", ViewConfig.leaf());
        var view = SearchableView.builder(List.of(single, several)).mode(RenderingMode.TABLE)
                .sample(single).configState(new SearchPanel.ConfigState(null, null, config)).build();
        var table = view.table();
        var singleRow = table.row(single);
        assertTrue(values(singleRow).contains("alpha"), values(singleRow));
        assertNull(find(singleRow, CollectionHeader.class));
        assertNotNull(find(table.row(several), CollectionHeader.class));

        var card = new objectview.render.Card(single, config, false);
        assertNotNull(find(card, TextRow.class));
        assertNull(find(card, CollectionHeader.class));
        view.dispose();
    }

    @Test void aMissingCollectionHasTheSameZeroCountAsAnEmptyCollection() {
        Item missing = item("missing", null);
        Item empty = item("empty", List.of());
        ViewConfig config = ViewConfig.of(Item.class);
        config.setAllFields(false);
        config.addField("tags", ViewConfig.leaf());
        for (boolean showEmpty : List.of(true, false)) {
            var display = config.copy().emptyFieldsVisible(showEmpty);
            var view = SearchableView.builder(List.of(missing, empty)).mode(RenderingMode.TABLE)
                    .sample(empty).configState(new SearchPanel.ConfigState(null, null, display)).build();
            for (Item item : List.of(missing, empty)) {
                var header = find(view.table().row(item), CollectionHeader.class);
                assertEquals(showEmpty, header != null, item.getDisplayName());
                if (header != null) assertTrue(header.getToolTipText().contains("0 items"));
            }
            view.dispose();
        }
    }

    @Test void linkedProjectionTitlesNavigateWithoutTakingOwnershipOfTheInstance() {
        Item item = item("one", List.of());
        var context = new RenderContext();
        var primary = new JPanel();
        var host = new JPanel();
        host.add(primary);
        context.registerTopLevel(item, primary);
        var projection = SearchableView.builder(List.of(item)).renderContext(context)
                .mode(RenderingMode.TABLE).linkedProjection(true).build();
        var row = projection.table().row(item);

        assertNotNull(find(row, ReferenceRow.class));
        assertTrue(context.focusTopLevel(item));
        assertNotNull(primary.getBorder(), "Navigation must flash the primary card");
        projection.dispose();
    }

    @Test void viewConfigDefinesColumnsAndRawRowsRemainTheData() {
        Item first = item("one", List.of("alpha", "beta"));
        Item second = item("two", List.of("gamma"));
        ViewConfig view = ViewConfig.of(Item.class);
        view.setAllFields(false);
        view.addField("name", ViewConfig.leaf());

        ViewableColumnsView table = SearchableView.builder(List.of(first, second))
                .mode(RenderingMode.TABLE)
                .sample(first)
                .configState(new SearchPanel.ConfigState(null, null, view))
                .build().table();

        assertEquals(2, table.items().size());
        assertEquals(List.of("name"), dottedColumns(table));
        JComponent row = table.row(first);
        assertTrue(values(row).contains("one"), "the row shows its data value");
        assertFalse(row instanceof JPanel,
                "table rows are lightweight components, not panel wrappers");
    }

    @Test void searchRevealHighlightsTheRowAndTheCellShowsEveryCollectionElement() {
        Item item = item("one", List.of("alpha", "beta"));
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .build().table();
        ViewableFieldPaths.PathInfo tags = column(table, "tags");

        JComponent revealed = table.revealSearchHit(item, tags, List.of("beta"));

        assertNotNull(revealed, "revealing a hit navigates to (and returns) its row");
        // The whole collection renders in the cell — no per-element cursor is needed.
        String rowText = values(table.row(item));
        assertTrue(rowText.contains("alpha") && rowText.contains("beta"), rowText);
    }

    @Test void boundDisplayFieldIsOnePhysicalColumnNotSyntheticName() {
        Item item = item("one", List.of());
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .build().table();

        List<String> paths = dottedColumns(table);
        assertTrue(paths.contains("name"), paths.toString());
        assertTrue(!paths.contains(
                objectview.field.ViewableContractFieldSet.DISPLAY_KEY), paths.toString());
    }

    @Test void mapKeysParticipateInSharedSearch() {
        Item item = item("one", List.of());
        item.facts.put("symbol", "H");
        ViewConfig config = ViewConfig.of(Item.class);
        config.setAllFields(false);
        config.addField("facts", ViewConfig.leaf());
        List<ViewableFieldPaths.PathInfo> paths =
                selectedPaths(
                        item, config, false);

        Map<ViewableFieldPaths.PathInfo, List<objectview.Viewable>> hits =
                new SearchAndSort().searchViewablesByPath(
                        List.of(item), List.of("symbol"), paths, false);

        assertEquals(List.of(item), hits.entrySet().stream()
                .filter(hit -> "facts".equals(hit.getKey().title()))
                .findFirst().orElseThrow().getValue());
    }

    @Test void nullNestedValueLeavesConfiguredLeafCellEmptyWithoutAddingAColumn() {
        Nested nested = new Nested("Budapest");
        Parent complete = new Parent("Hungary", nested);
        Parent missing = new Parent("Unknown", null);
        ViewConfig nestedConfig = ViewConfig.of(Nested.class);
        nestedConfig.setAllFields(false);
        nestedConfig.addField("label", ViewConfig.leaf());
        ViewConfig parentConfig = ViewConfig.of(Parent.class);
        parentConfig.setAllFields(false);
        parentConfig.addField("name", ViewConfig.leaf());
        parentConfig.addField("nested", nestedConfig);

        ViewableColumnsView table = SearchableView.builder(List.of(complete, missing))
                .mode(RenderingMode.TABLE)
                .sample(complete)
                .configState(new SearchPanel.ConfigState(null, null, parentConfig))
                .build().table();

        assertEquals(List.of("name", "nested.label"), dottedColumns(table));
        assertTrue(values(table.row(complete)).contains("Budapest"));
        assertTrue(!values(table.row(missing)).contains("Budapest"),
                "a null nested value leaves the configured leaf cell empty");
    }

    /**
     * A nested object's DISPLAY value is that object's caption, so the column is named
     * after the object's field. It read "nested.Display label" (in the app: "Selected
     * instance.Display label"), naming the mechanism rather than what the cells show.
     * Any other nested leaf keeps its owner path.
     */
    @Test void aNestedCaptionColumnIsNamedAfterItsObjectField() {
        Nested nested = new Nested("Budapest");
        Parent parent = new Parent("Hungary", nested);
        ViewConfig nestedConfig = ViewConfig.of(Nested.class);
        nestedConfig.setAllFields(false);
        nestedConfig.addField(objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                ViewConfig.leaf());
        nestedConfig.addField("label", ViewConfig.leaf());
        ViewConfig view = ViewConfig.of(Parent.class);
        view.setAllFields(false);
        view.addField("nested", nestedConfig);

        ViewableColumnsView table = SearchableView.builder(List.of(parent))
                .mode(RenderingMode.TABLE)
                .sample(parent)
                .configState(new SearchPanel.ConfigState(null, null, view))
                .build().table();

        assertEquals("nested", column(table,
                "nested." + objectview.field.ViewableContractFieldSet.DISPLAY_KEY).title());
        assertEquals("nested.label", column(table, "nested.label").title());
    }

    @Test void aScalarReferenceWithNoSelectedChildrenIsATerminalColumn() {
        Nested nested = new Nested("Budapest");
        Parent parent = new Parent("Hungary", nested);
        ViewConfig objectOnly = ViewConfig.leaf();
        objectOnly.setCls(Nested.class);
        ViewConfig view = ViewConfig.of(Parent.class);
        view.setAllFields(false);
        view.addField("nested", objectOnly);

        ViewableColumnsView table = SearchableView.builder(List.of(parent))
                .mode(RenderingMode.TABLE)
                .sample(parent)
                .configState(new SearchPanel.ConfigState(null, null, view))
                .build().table();

        assertEquals(List.of("nested"), dottedColumns(table));
        assertFalse(values(table.row(parent)).contains("Budapest"),
                "an object branch enters View only through a selected nested field");
    }

    @Test void anObjectCollectionNeedsASelectedMemberField() {
        List<Nested> children = List.of(new Nested("one"), new Nested("two"));
        InlineCollectionItem item = new InlineCollectionItem("owner", children);
        ViewConfig childOnly = ViewConfig.leaf();
        childOnly.setCls(Nested.class);
        ViewConfig view = ViewConfig.of(InlineCollectionItem.class);
        view.setAllFields(false);
        view.addField("children", childOnly);

        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .configState(new SearchPanel.ConfigState(null, null, view))
                .build().table();
        JComponent row = table.row(item);
        CollectionHeader header = find(row, CollectionHeader.class);

        assertEquals(List.of(), dottedColumns(table));
        assertNull(header,
                "count-only is not an accidental empty member projection");
        assertFalse(values(row).contains("one"));
    }

    @Test void explicitSubtypeOnlyFieldContributesAColumnAndOnlySubtypeValues() {
        BaseItem base = new BaseItem("base");
        SubItem subtype = new SubItem("sub", "subtype value");
        ViewConfig baseView = ViewConfig.of(BaseItem.class);
        baseView.setAllFields(false);
        baseView.addField("name", ViewConfig.leaf());
        ViewConfig subtypeView = ViewConfig.of(SubItem.class);
        subtypeView.setAllFields(false);
        subtypeView.addField("extra", ViewConfig.leaf());
        SearchPanel.ConfigState state = new SearchPanel.ConfigState(
                null, null, baseView, Map.of(), Map.of(),
                Map.of("SubItem", subtypeView));

        ViewableColumnsView table = SearchableView.builder(List.of(base, subtype))
                .type(BaseItem.class)
                .sample(base)
                .mode(RenderingMode.TABLE)
                .configState(state)
                .subtypeConfigs(List.of(new SearchPanel.SubtypeConfig(
                        "SubItem", "BaseItem", subtype, null, java.util.Set.of("extra"),
                        value -> value instanceof SubItem)))
                .build().table();

        assertTrue(dottedColumns(table).contains("extra"), dottedColumns(table).toString());
        assertFalse(values(table.row(base)).contains("subtype value"));
        assertTrue(values(table.row(subtype)).contains("subtype value"));
    }

    @Test void aMediaCellRendersAsAnImageComponentNotItsLabelText() {
        // ON_PAINT loading means constructing the ImagePane starts no file/network load, so
        // this stays a pure rendering test.
        MediaItem withImage = new MediaItem("Flag", new TestMedia("Flag.jpg", "http://x/Flag.jpg"));
        ViewableColumnsView table = SearchableView.builder(List.of(withImage))
                .mode(RenderingMode.TABLE)
                .sample(withImage)
                .build().table();

        JComponent row = table.row(withImage);
        assertNotNull(find(row, ImagePane.class),
                "a media value becomes an ImagePane — the same component cards use");
        assertTrue(!values(row).contains("Flag.jpg"),
                "the media source is never rendered as its label text");
    }

    /** A card can give an image its full display box; a row cannot — one image at card
     *  size sets the height of every row beside it. The picture is scaled into the
     *  thumbnail, never cropped, and stays one double-click from its own window. */
    @Test void aMediaCellIsLaidOutAsAThumbnail() {
        MediaItem withImage = new MediaItem("Flag", new TestMedia("Flag.jpg", "http://x/Flag.jpg"));
        ViewableColumnsView table = SearchableView.builder(List.of(withImage))
                .mode(RenderingMode.TABLE)
                .sample(withImage)
                .build().table();

        ImagePane pane = (ImagePane) find(table.row(withImage), ImagePane.class);
        assertNotNull(pane);
        assertTrue(pane.getPreferredSize().height <= 64,
                "a media cell is a thumbnail, not a card-sized image: "
                        + pane.getPreferredSize());
        assertTrue(pane.getMinimumSize().height <= 64,
                "the minimum size cannot force the row back to card height: "
                        + pane.getMinimumSize());
    }

    @Test void aSourcelessMediaCellIsEmptyRatherThanShowingItsLabel() {
        MediaItem blank = new MediaItem("Flag", new TestMedia("Flag.jpg", ""));
        ViewableColumnsView table = SearchableView.builder(List.of(blank))
                .mode(RenderingMode.TABLE)
                .sample(blank)
                .build().table();

        JComponent row = table.row(blank);
        assertNull(find(row, ImagePane.class), "no source, no image component");
        assertTrue(!values(row).contains("Flag.jpg"),
                "a sourceless media cell shows nothing, not its label");
    }

    @Test void manyColumnsKeepAMinimumWidthSoTheContentScrollsHorizontally() {
        Item item = item("one", List.of("a"));
        item.facts.put("symbol", "H");
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .build().table();

        int columnCount = table.columns().size();
        assertTrue(columnCount >= 3, "fixture should exercise several columns: " + columnCount);
        // The list lays its content out at >= columns * min width, so the columns never shrink
        // below that — the content grows past a narrow viewport and scrolls horizontally.
        int contentWidth = table.scrollPane().getViewport().getView().getPreferredSize().width;
        assertTrue(contentWidth >= columnCount * 160,
                contentWidth + "px for " + columnCount + " columns");
    }

    @Test void linkAnnotationUsesTheSameClickableRowAsCardMode() {
        LinkItem item = new LinkItem("ObjectView", "https://example.test/objectview");
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .build().table();

        assertNotNull(find(table.row(item), LinkRow.class));
    }

    @Test void referenceColumnUsesCollapsedChipAndSharedIdentityDecoration() {
        Nested city = new Nested("Budapest");
        Parent country = new Parent("Hungary", city);
        ViewConfig config = ViewConfig.of(Parent.class);
        config.setAllFields(false);
        config.addField("name", ViewConfig.leaf());
        ViewConfig nestedConfig = ViewConfig.of(Nested.class);
        nestedConfig.setAllFields(false);
        nestedConfig.addField(
                objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                ViewConfig.leaf());
        config.addField("nested", nestedConfig);

        ViewableColumnsView table = SearchableView.builder(List.of(country))
                .mode(RenderingMode.TABLE)
                .sample(country)
                .configState(new SearchPanel.ConfigState(null, null, config))
                .cardDecorator(value -> value == city ? new JLabel("Q1781") : null)
                .build().table();
        JComponent row = table.row(country);

        assertNotNull(find(row, TextRow.class),
                "a display-only object field paints the selected display value");
        assertTrue(componentText(row).contains("Q1781"),
                "the same identity decorator is attached to the reference chip");
    }

    @Test void clickingAChildValueSelectsItsOwningRowWithoutConsumingTheClick() throws Exception {
        Item item = item("one", List.of("alpha"));
        java.util.concurrent.atomic.AtomicReference<Object> selected =
                new java.util.concurrent.atomic.AtomicReference<>();
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .selectionListener(selected::set)
                .build().table();
        TextRow value = find(table.row(item), TextRow.class);
        assertNotNull(value);

        SwingUtilities.invokeAndWait(() -> {
            MouseEvent press = new MouseEvent(value, MouseEvent.MOUSE_PRESSED,
                    System.currentTimeMillis(), 0, 3, 3, 1, false,
                    MouseEvent.BUTTON1);
            for (java.awt.event.MouseListener listener : value.getMouseListeners()) {
                listener.mousePressed(press);
            }
            assertTrue(!press.isConsumed(), "row selection must not steal the value click");
        });
        assertEquals(item, selected.get());
    }

    @Test void rowHeightDoesNotTruncateALongRenderedCollection() {
        List<Nested> many = java.util.stream.IntStream.range(0, 40)
                .mapToObj(i -> new Nested("value " + i)).toList();
        InlineCollectionItem item = new InlineCollectionItem("one", many);
        ViewConfig config = ViewConfig.of(InlineCollectionItem.class);
        config.setAllFields(false);
        ViewConfig childConfig = ViewConfig.of(Nested.class);
        childConfig.setAllFields(false);
        childConfig.addField(
                objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                ViewConfig.leaf());
        config.addField("children", childConfig);
        objectview.render.RenderContext context = new objectview.render.RenderContext();
        context.setCollectionExpanded(many, true);
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .renderContext(context)
                .configState(new SearchPanel.ConfigState(null, null, config))
                .build().table();

        assertTrue(table.row(item).getPreferredSize().height > 260,
                "content determines row height; the former 260px cap must not hide values");
    }

    @Test void askingForPreferredSizeDoesNotLayOutOrMoveChildren() {
        Item item = item("one", List.of("alpha"));
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .build().table();
        JComponent row = table.row(item);
        Component child = row.getComponent(0);
        Rectangle sentinel = new Rectangle(7, 8, 9, 10);
        child.setBounds(sentinel);

        row.getPreferredSize();

        assertEquals(sentinel, child.getBounds(),
                "preferred-size queries must not mutate the live component tree");
    }

    @Test void hiddenHitBadgeIsPositionedInALightweightTableRow() {
        Item item = item("one", List.of());
        ViewableColumnsView table = SearchableView.builder(List.of(item))
                .mode(RenderingMode.TABLE)
                .sample(item)
                .build().table();
        JComponent row = table.row(item);
        JLabel badge = new JLabel("hidden hit: Tags");
        row.add(badge); // same transient child SearchPanel adds
        row.doLayout();

        assertTrue(badge.getWidth() > 0 && badge.getHeight() > 0,
                "the private row layout must position its transient overlay");
    }

    private static ViewableFieldPaths.PathInfo column(ViewableColumnsView table, String dotted) {
        for (ViewableFieldPaths.PathInfo column : table.columns()) {
            if (dotted.equals(column.dotted())) return column;
        }
        throw new AssertionError("Missing column " + dotted);
    }

    private static List<String> dottedColumns(ViewableColumnsView table) {
        return table.columns().stream().map(ViewableFieldPaths.PathInfo::dotted).toList();
    }

    /** All field values rendered inside a component tree, read from the shared
     *  FIELD_VALUE client property the card path's value rows carry. */
    private static String values(Component root) {
        StringBuilder text = new StringBuilder();
        if (root instanceof JComponent component) {
            Object value = component.getClientProperty(FieldProperties.FIELD_VALUE_PROPERTY);
            // Data values only — a media cell carries its ImagePane as the value; that is the
            // image rendered, not the label text, so it must not count as rendered text.
            if (value != null && !(value instanceof Component)) text.append(value).append(' ');
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                text.append(values(child));
            }
        }
        return text.toString();
    }

    private static <T extends Component> T find(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T found = find(child, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String componentText(Component root) {
        StringBuilder text = new StringBuilder();
        if (root instanceof JLabel label) text.append(label.getText()).append(' ');
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                text.append(componentText(child));
            }
        }
        return text.toString();
    }

    private static Item item(String name, List<String> tags) {
        return new Item(name, tags);
    }

    private static final class Item extends ViewableAdapter {
        @DisplayField
        private final String name;
        private final List<String> tags;
        private final Map<String, String> facts = new LinkedHashMap<>();

        private Item(String name, List<String> tags) {
            this.name = name;
            this.tags = tags;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Parent extends ViewableAdapter {
        private final String name;
        private final Nested nested;
        private Parent(String name, Nested nested) {
            this.name = name;
            this.nested = nested;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Nested extends ViewableAdapter {
        private final String label;
        private Nested(String label) { this.label = label; }
        @Override public String getIdentifier() { return label; }
        @Override public String getDisplayName() { return label; }
    }

    private record TestMedia(String mediaLabel, String mediaUrl) implements MediaValue {
        @Override public boolean mediaSvg() { return false; }
    }

    private static final class MediaItem extends ViewableAdapter {
        @DisplayField private final String name;
        private final TestMedia image;
        private MediaItem(String name, TestMedia image) {
            this.name = name;
            this.image = image;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class LinkItem extends ViewableAdapter {
        @DisplayField private final String name;
        @Link private final String website;
        private LinkItem(String name, String website) {
            this.name = name;
            this.website = website;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class InlineCollectionItem extends ViewableAdapter {
        @DisplayField private final String name;
        @Inline private final List<Nested> children;
        private InlineCollectionItem(String name, List<Nested> children) {
            this.name = name;
            this.children = children;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static class BaseItem extends ViewableAdapter {
        @DisplayField final String name;
        BaseItem(String name) { this.name = name; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class SubItem extends BaseItem {
        final String extra;
        SubItem(String name, String extra) {
            super(name);
            this.extra = extra;
        }
    }

    // The selection's value paths (LiteralPaths.selection) against a class, sample or
    // schema shape; the old collectors each read the shorthand themselves.
    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.viewconfig.ViewConfig config, boolean excludeMedia) {
        return objectview.plan.LiteralPaths.selection(config,
                objectview.plan.TypeShape.ofClass(config.getCls()), excludeMedia);
    }

    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.Viewable sample, objectview.viewconfig.ViewConfig config,
            boolean excludeMedia) {
        return objectview.plan.LiteralPaths.selection(config,
                objectview.plan.TypeShape.of(sample, null, null), excludeMedia);
    }

    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.viewconfig.ViewConfig config,
            objectview.viewconfig.FieldTypeSource schema, boolean excludeMedia) {
        return objectview.plan.LiteralPaths.selection(config,
                objectview.plan.TypeShape.of(schema), excludeMedia);
    }

    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.viewconfig.ViewConfig config) {
        return selectedPaths(config, true);
    }
}

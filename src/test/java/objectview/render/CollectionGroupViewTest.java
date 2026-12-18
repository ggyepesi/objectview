package objectview.render;

import objectview.EdtTests;
import objectview.ViewableAdapter;
import objectview.field.DynamicFields;
import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.field.FieldProperties;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;
import objectview.field.TypedMapEntries;
import objectview.plan.RenderExecutor;
import objectview.plan.RenderSink;
import objectview.view.SearchableView;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollectionGroupViewTest {
    @Test void linksOutOfTheFieldWindowKeepTheDeclaredTargetClass() {
        EdtTests.onEdt(() -> {
            var target = new Item("Region and Country", "Country", null);
            var parent = new RenderContext();
            parent.addTopLevels(List.of(target));
            var targetCard = new JPanel();
            new JPanel().add(targetCard);
            parent.setSectionResolver((value, type) -> {
                assertSame(target, value);
                assertEquals("Region", type);
                return targetCard;
            });

            var fieldWindow = parent.collectionWindowContext();
            assertTrue(fieldWindow.focusTopLevel(target, "Region", new JLabel("Region and Country")));
        });
    }

    @Test void theCollectionHeaderOffersAWindowAndStillExpandsInPlace() {
        EdtTests.onEdt(() -> {
            var southern = new Item("Southern Region", "Region", null);
            var northern = new Item("Northern Region", "Country", () -> List.of());
            FieldSchema regionSchema = () -> List.of(FieldRef.of("capital", FieldKind.TEXT,
                    null, false, false, false));
            northern.values.put("capital", "Capital of the Northern Region");
            var owner = new Item("Country", "Country", () -> List.of(
                    collection("regions", "regions", "Region"), collection("empty", "Empty", "Region")));
            owner.values.put("regions", List.of(southern, northern));
            var context = new RenderContext();
            context.setTypeSchemaResolver(type -> type.equals("Region") ? regionSchema : null);
            var config = ViewConfig.leaf().emptyFieldsVisible(true);
            var regionView = ViewConfig.leaf();
            regionView.addField("capital", ViewConfig.leaf());
            config.addField("regions", regionView);
            config.addField("empty", regionView);
            var card = new Card(owner, config, context, false);
            var regions = field(card, "regions");
            var header = (CollectionHeader) find(regions, CollectionHeader.class::isInstance);
            assertNotNull(header);
            assertEquals("Open regions in window", windowButton(regions).getToolTipText());
            assertFalse(windowButton(field(card, "empty")).isVisible());
            header.dispatchEvent(new MouseEvent(header, MouseEvent.MOUSE_CLICKED, 1, 0,
                    5, 5, 1, false, MouseEvent.BUTTON1));
            assertTrue(((CollectionHeader) find(regions, CollectionHeader.class::isInstance)).isExpanded());
            assertTrue(windowButton(regions).isVisible());

            var group = CollectionGroupView.create(owner, decision(owner, config, context), context);
            assertEquals("Country.regions", group.getRootGroup().getDisplayName());
            assertMembersOnly(group);
            assertEquals(List.of(southern, northern), List.copyOf(group.getRootGroup().getMembers()));
            var browser = (SearchableView) find(group, SearchableView.class::isInstance);
            assertNotNull(browser);
            assertEquals(RenderingMode.CARD, browser.mode());
            assertSame(southern, ((Card) browser.instanceComponent(southern)).getViewable());
            assertNotNull(find(browser.instanceComponent(northern), child -> child instanceof TextBlock text
                    && text.hasMatchingRow(FieldPath.of("capital"), List.of("Capital of the Northern Region"), true)));
        });
    }

    @Test void aTypedMapKeepsEachKeyAndItsRolesTogetherInTheTemporaryGroupsTable() {
        EdtTests.onEdt(() -> {
            var other = new Item("Other language", "Language", null);
            var nuristani = new Item("Nuristani", "Language", null);
            var dari = new Item("Dari", "Language", null);
            var regional = new Item("First details", "LanguageDetails",
                    () -> List.of(FieldRef.described("roles", "Roles", FieldRole.NONE,
                            FieldKind.COLLECTION, FieldKind.TEXT, "List<String>", false, true,
                            null, false, false, true, false, false, "", false, true)));
            var official = new Item("Second details", "LanguageDetails", regional.schema);
            regional.values.put("roles", List.of("Regional language", "Recognized"));
            official.values.put("roles", List.of("Official"));
            var owner = new Item("Afghanistan", "Country", () -> List.of(
                    FieldRef.withMapKeyType(collection("languages", "languages", "LanguageDetails"), "Language")));
            var values = new LinkedHashMap<Item, Item>();
            values.put(other, null);
            values.put(nuristani, regional);
            values.put(dari, official);
            owner.values.put("languages", values);

            var entry = ViewConfig.leaf();
            entry.addField(TypedMapEntries.KEY, ViewConfig.leaf());
            entry.addField("roles", ViewConfig.leaf());
            var config = ViewConfig.leaf();
            config.addField("languages", entry);
            var context = new RenderContext();
            context.setTypeSchemaResolver(type -> type.equals("LanguageDetails") ? regional.schema : null);
            context.addTopLevels(List.of(other, nuristani, dari));
            var card = new Card(owner, config, context, false);
            var mapField = field(card, "languages");
            assertEquals("Open languages in window", windowButton(mapField).getToolTipText());
            var group = CollectionGroupView.create(owner, decision(owner, config, context), context);
            assertMembersOnly(group);
            var members = List.copyOf(group.getRootGroup().getMembers());
            assertEquals("Afghanistan.languages", group.getRootGroup().getDisplayName());
            assertEquals(List.of("Other language", "Nuristani", "Dari"),
                    members.stream().map(member -> member.getDisplayName()).toList());

            var browser = (SearchableView) find(group, SearchableView.class::isInstance);
            assertNotNull(browser);
            assertEquals(RenderingMode.TABLE, browser.mode());
            assertFalse(hasText(browser.table().row(members.get(0)), "Regional language"));
            var row = browser.table().row(members.get(1));
            assertNotNull(find(row, child -> child instanceof ReferenceRow reference
                    && reference.matchesRenderedText(List.of("Nuristani"), true)));
            assertTrue(hasText(row, "Regional language"));
            assertTrue(hasText(row, "Recognized"));
            assertFalse(hasText(row, "Official"));
            assertTrue(hasText(browser.table().row(members.get(2)), "Official"));

            values.keySet().retainAll(Set.of(nuristani));
            card.refresh();
            var single = field(card, "languages");
            var header = (CollectionHeader) find(single, CollectionHeader.class::isInstance);
            assertNotNull(header);
            assertFalse(header.isExpanded());
            assertNull(find(single, ReferenceRow.class::isInstance));
            assertTrue(windowButton(single).isVisible());
            assertEquals("Open languages in window", windowButton(single).getToolTipText());

            header.dispatchEvent(new MouseEvent(header, MouseEvent.MOUSE_CLICKED, 1, 0,
                    5, 5, 1, false, MouseEvent.BUTTON1));
            var key = (ReferenceRow) find(field(card, "languages"), ReferenceRow.class::isInstance);
            assertNotNull(key);
            assertTrue(key.matchesRenderedText(List.of("Nuristani"), true));
            assertFalse(hasText(card, "Regional language"));

            key.valueClickedAt(new Point(2, 8));
            assertTrue(context.isExpanded(regional));
            assertFalse(context.isExpanded(nuristani));
            assertTrue(hasText(card, "Regional language"));

            var expandedKey = (ReferenceRow) find(field(card, "languages"), ReferenceRow.class::isInstance);
            expandedKey.valueClickedAt(new Point(2, 8));
            assertFalse(hasText(card, "Regional language"));
        });
    }

    private static JComponent field(Card card, String name) {
        return (JComponent) find(card, child -> child instanceof JComponent component
                && name.equals(component.getClientProperty(FieldProperties.FIELD_NAME_PROPERTY)));
    }

    private static JButton windowButton(JComponent field) {
        return java.util.Arrays.stream(field.getComponents()).filter(JButton.class::isInstance)
                .map(JButton.class::cast)
                .filter(button -> "objectview.collection.openInWindow".equals(button.getName()))
                .findFirst().orElseThrow();
    }

    private static void assertMembersOnly(GroupView group) {
        assertNull(find(group, GroupTreeView.class::isInstance));
        assertNull(find(group, child -> child instanceof JTabbedPane
                && "objectview.group.tabs".equals(child.getName())));
    }

    private static RenderExecutor.Decision decision(Item owner, ViewConfig config, RenderContext context) {
        return context.executor().fields(context.executor().level(owner, config),
                        RenderSink.Occurrence.root(), Set.of(owner)).stream()
                .filter(field -> field.kind() == RenderExecutor.Kind.COLLECTION && field.size() > 0)
                .findFirst().orElseThrow();
    }

    private static FieldRef collection(String name, String label, String target) {
        return FieldRef.described(name, label, FieldRole.NONE, FieldKind.COLLECTION, FieldKind.REFERENCE,
                null, true, true, target, false, false, false, false, "", true);
    }

    private static boolean hasText(Component root, String value) {
        return find(root, component -> component instanceof TextRow text
                && text.matchesRenderedText(List.of(value), false)) != null;
    }

    private static Component find(Component root, Predicate<Component> matches) {
        if (matches.test(root)) return root;
        if (root instanceof Container container) {
            for (var child : container.getComponents()) {
                var found = find(child, matches);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static final class Item extends ViewableAdapter implements DynamicFields {
        private final String name;
        private final String type;
        private final FieldSchema schema;
        private final Map<String, Object> values = new LinkedHashMap<>();

        Item(String name, String type, FieldSchema schema) {
            this.name = name;
            this.type = type;
            this.schema = schema;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
        @Override public String typeName() { return type; }
        @Override public FieldSchema dynamicFieldSchema() { return schema; }
        @Override public Map<String, Object> dynamicFieldValues() { return values; }
    }
}

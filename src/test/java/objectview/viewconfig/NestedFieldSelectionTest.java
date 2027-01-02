package objectview.viewconfig;

import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Reference;
import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.field.FieldRole;
import objectview.plan.MockDisclosure;
import objectview.plan.MockSink;
import objectview.plan.PlanResolver;
import objectview.plan.RenderExecutor;
import objectview.plan.TypeShape;
import objectview.plan.ViewConfigDesugar;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NestedFieldSelectionTest {

    private static final class Child extends ViewableAdapter {
        String kept = "yes";
        String omitted = "no";
        @Override public String getIdentifier() { return kept; }
        @Override public String getDisplayName() { return kept; }
    }

    private static final class Parent extends ViewableAdapter {
        List<Child> child = List.of(new Child());
        @Override public String getIdentifier() { return "parent"; }
        @Override public String getDisplayName() { return "parent"; }
    }

    private static final class Collections extends ViewableAdapter {
        List<String> tags = List.of("one", "two");
        List<Child> children = List.of(new Child());
        @Override public String getIdentifier() { return "collections"; }
        @Override public String getDisplayName() { return "collections"; }
    }

    private static final class References extends ViewableAdapter {
        @Reference Child child = new Child();
        List<Child> children = List.of(new Child());
        @Override public String getIdentifier() { return "references"; }
        @Override public String getDisplayName() { return "references"; }
    }

    private static final class Constellation extends ViewableAdapter {
        String name = "Orion";
        List<Constellation> sharesBorderWith = List.of();
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Family extends ViewableAdapter {
        @DisplayField String name;
        List<Family> child = List.of();
        String summary;
        List<Family> sibling = List.of();

        Family(String name, String summary) {
            this.name = name;
            this.summary = summary;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    /** The View Config is the paint order. Nested branches used to be attached in a
     * second deepest-first pass, moving them behind every plain field and reversing
     * child/sibling. The same round trip must also leave a collection projection that
     * really reveals its members when its disclosure is opened. */
    @Test void configuredSiblingOrderAndRecursiveCollectionProjectionSurviveTheEditor()
            throws Exception {
        Family khonsu = new Family("Khonsu", "moon god");
        Family maat = new Family("Maat", "truth goddess");
        Family amun = new Family("Amun", "creator god");
        amun.child = List.of(khonsu);
        amun.sibling = List.of(maat);

        ViewConfig member = ViewConfig.leaf();
        member.setCls(Family.class);
        member.addField("name", ViewConfig.leaf());
        ViewConfig entered = ViewConfig.leaf();
        entered.setCls(Family.class);
        entered.addField("name", ViewConfig.leaf());
        entered.addField("child", member);
        entered.addField("summary", ViewConfig.leaf());
        entered.addField("sibling", member.copy());

        ViewConfig[] result = new ViewConfig[1];
        SwingUtilities.invokeAndWait(() -> {
            ViewConfigEditor editor = new ViewConfigEditor(
                    entered, amun, FieldTableContributor.REORDERABLE);
            editor.setConnectedFieldSelection(true);
            editor.setInheritsRecursion(true);
            result[0] = editor.getConfig();
        });

        assertEquals(List.of("name", "child", "summary", "sibling"),
                List.copyOf(result[0].getFields().keySet()),
                "the saved config and renderer consume one sibling order");

        MockSink sink = new MockSink();
        ViewConfig literal = ViewConfigDesugar.preparedView(
                result[0], TypeShape.ofClass(Family.class));
        new RenderExecutor(new PlanResolver(), value -> null, value -> true,
                new MockDisclosure().expand(amun.child))
                .render(amun, literal, sink);
        assertTrue(sink.traceText().contains(
                        "OBJECT child[0] caption=\"Khonsu\""), sink.traceText());
    }

    @Test void uncheckingParentSuppressesButDoesNotForgetNestedChoices() throws Exception {
        ViewConfig child = ViewConfig.of(Child.class);
        child.setAllFields(false);
        child.addField("kept", ViewConfig.leaf());
        ViewConfig config = ViewConfig.of(Parent.class);
        config.setAllFields(false);
        config.addField("child", child);

        ViewConfigEditor[] editor = new ViewConfigEditor[1];
        SwingUtilities.invokeAndWait(() -> {
            editor[0] = new ViewConfigEditor(config, new Parent());
            editor[0].setConnectedFieldSelection(true);
            editor[0].setSelectedPath(objectview.field.FieldPath.parse("child.kept"));
            JTable table = findTable(editor[0]);
            assertNotNull(table);
            int row = rowContaining(table, "child");
            int use = booleanColumn(table);
            table.setValueAt(false, row, use);
            assertFalse(editor[0].getConfig().hasField("child"),
                    "an unchecked reference suppresses its entire subtree");
            assertTrue(editor[0].getConfig().getRememberedFieldConfig("child")
                            .hasField("kept"),
                    "the suppressed choices are persisted outside the effective fields");

            int kept = rowContaining(table, "kept");
            assertTrue(Boolean.TRUE.equals(table.getValueAt(kept, use)),
                    "a suppressed descendant keeps its check");
            assertTrue(table.isCellEditable(kept, use),
                    "a suppressed descendant remains editable");
            assertTrue(table.prepareRenderer(
                            table.getCellRenderer(kept, use), kept, use).isEnabled(),
                    "suppression is painted as grey, not implemented by disabling the editor");
            assertTrue(rowContains(table, row, "1 nested field remembered"));

            int omitted = rowContaining(table, "omitted");
            table.setValueAt(true, omitted, use);
            assertFalse(Boolean.TRUE.equals(table.getValueAt(row, use)),
                    "editing a remembered descendant does not restore its owner");
            assertTrue(editor[0].getConfig().getRememberedFieldConfig("child")
                    .hasField("omitted"));

            table.setValueAt(true, row, use);
            ViewConfig restored = editor[0].getConfig().getFieldConfig("child");
            assertNotNull(restored);
            assertTrue(restored.hasField("kept"));
            assertTrue(restored.hasField("omitted"));
            assertTrue(table.isCellEditable(kept, use));
            assertTrue(table.prepareRenderer(
                            table.getCellRenderer(kept, use), kept, use).isEnabled());
        });
    }

    @Test void selectingNestedValueActivatesItsCompleteOwnerPath() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(Parent.class);
            config.setAllFields(false);
            ViewConfigEditor editor = new ViewConfigEditor(config, new Parent());
            editor.setConnectedFieldSelection(true);
            editor.setSelectedPath(objectview.field.FieldPath.parse("child.kept"));
            JTable table = findTable(editor);
            int use = booleanColumn(table);
            int child = rowContaining(table, "child");
            int kept = rowContaining(table, "kept");

            assertFalse(table.isCellEditable(child, use),
                    "an empty object branch cannot be selected as a value");
            assertTrue(table.isCellEditable(kept, use),
                    "its terminal values remain available for first configuration");
            table.setValueAt(true, kept, use);

            assertTrue(Boolean.TRUE.equals(table.getValueAt(child, use)),
                    "the owner is activated by its selected descendant");
            assertTrue(editor.getConfig().getFieldConfig("child").hasField("kept"));
        });
    }

    @Test void bulkSelectionFollowsTheOpenBranchesAndNotifiesOncePerClick() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(Collections.class);
            config.setAllFields(false);
            var editor = new ViewConfigEditor(config, new Collections());
            editor.setConnectedFieldSelection(true);
            int[] changes = {0};
            editor.setChangeListener(() -> changes[0]++);
            var select = findButton(editor, "Select all shown");
            var deselect = findButton(editor, "Deselect all shown");
            assertNotNull(select);
            assertNotNull(deselect);

            select.doClick(0);
            assertTrue(editor.getConfig().hasField("tags"));
            assertFalse(editor.getConfig().hasField("children"), "an unopened object adds no child choices");
            assertEquals(1, changes[0]);

            editor.setSelectedPath(FieldPath.parse("children.kept"));
            select.doClick(0);
            var children = editor.getConfig().getFieldConfig("children");
            assertTrue(children.hasField("kept"));
            assertTrue(children.hasField("omitted"));
            assertEquals(2, changes[0]);

            deselect.doClick(0);
            assertTrue(editor.selectedFieldPaths().isEmpty());
            assertNull(editor.getConfig().getRememberedFieldConfig("children"));
            deselect.doClick(0);
            assertEquals(3, changes[0]);

            select.doClick(0);
            assertTrue(editor.getConfig().getFieldConfig("children").hasField("kept"));
            assertEquals(4, changes[0]);
        });
    }

    @Test void bulkClearPreservesFoldedChildrenAndExcludedFields() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(Collections.class);
            config.setAllFields(false);
            config.addField("tags", ViewConfig.leaf());
            ViewConfig children = ViewConfig.leaf();
            children.addField("kept", ViewConfig.leaf());
            config.addField("children", children);
            var editor = new ViewConfigEditor(config, new Collections());
            editor.setConnectedFieldSelection(true);
            editor.setExcludedFieldPaths(Set.of(FieldPath.of("tags")));

            findButton(editor, "Deselect all shown").doClick(0);
            assertTrue(editor.selectedFieldPaths().isEmpty());
            assertTrue(editor.getConfig().getRememberedFieldConfig("children").hasField("kept"));
            editor.setExcludedFieldPaths(Set.of());
            assertTrue(editor.getConfig().hasField("tags"));

            var single = new ViewConfigEditor(config, new Collections(), FieldTableContributor.SINGLE);
            assertNull(findButton(single, "Select all shown"));
            assertNull(findButton(single, "Deselect all shown"));
        });
    }

    @Test void schemaRefreshPreservesTheCurrentMinorFieldsChoice() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            FieldTypeSource types = name -> "kept".equals(name)
                    ? new FieldTypeSource.FieldTypeInfo("Text", false, true, null, null,
                            "kept", FieldRole.NONE, FieldKind.TEXT, FieldKind.TEXT)
                    : null;
            for (boolean initiallyShown : new boolean[]{false, true}) {
                ViewConfig config = ViewConfig.leaf().minorFieldsVisible(initiallyShown);
                config.addField("kept", ViewConfig.leaf());
                var editor = new ViewConfigEditor(config, new Child());
                var toggle = findButton(editor, "Show minor fields");
                assertFalse(toggle.isVisible(), "the sample alone declares no minor fields");
                editor.setFieldTypes(types);
                assertTrue(toggle.isVisible(), "the schema declares a minor field");
                var table = findTable(editor);
                int initialRows = table.getRowCount();
                toggle.doClick(0);

                boolean shown = !initiallyShown;
                int expectedRows = initialRows + (shown ? 1 : -1);
                editor.setFieldTypes(types);
                assertMinorFieldsChoice(editor, toggle, table, shown, expectedRows);
                editor.setSchemas(null, null);
                assertMinorFieldsChoice(editor, toggle, table, shown, expectedRows);
            }
        });
    }

    private static void assertMinorFieldsChoice(ViewConfigEditor editor, AbstractButton toggle,
            JTable table, boolean shown, int expectedRows) {
        assertEquals(shown, toggle.isSelected());
        assertEquals(expectedRows, table.getRowCount());
        assertEquals(shown, editor.getConfig().minorFieldsVisible());
        assertEquals(shown, editor.getConfig().hasField("kept"));
    }

    @Test void removingLastNestedValuePrunesTheEmptyOwnerWithoutRememberingIt()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(Parent.class);
            config.setAllFields(false);
            ViewConfigEditor editor = new ViewConfigEditor(config, new Parent());
            editor.setConnectedFieldSelection(true);
            editor.setSelectedPath(objectview.field.FieldPath.parse("child.kept"));
            JTable table = findTable(editor);
            int use = booleanColumn(table);
            int kept = rowContaining(table, "kept");
            table.setValueAt(true, kept, use);
            table.setValueAt(false, kept, use);

            ViewConfig result = editor.getConfig();
            assertFalse(result.hasField("child"));
            assertNull(result.getRememberedFieldConfig("child"),
                    "removing choices is different from suppressing their owner");
        });
    }

    @Test void rawCollectionsAreTerminalButObjectCollectionsNeedANestedChoice()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(Collections.class);
            config.setAllFields(false);
            ViewConfigEditor editor = new ViewConfigEditor(config, new Collections());
            editor.setConnectedFieldSelection(true);
            JTable table = findTable(editor);
            int use = booleanColumn(table);

            assertTrue(table.isCellEditable(rowContaining(table, "tags"), use));
            assertFalse(table.isCellEditable(rowContaining(table, "children"), use));
        });
    }

    @Test void suppressedChoicesSurviveAnEditorRoundTrip() throws Exception {
        ViewConfig child = ViewConfig.of(Child.class);
        child.setAllFields(false);
        child.addField("kept", ViewConfig.leaf());
        ViewConfig config = ViewConfig.of(Parent.class);
        config.setAllFields(false);
        config.rememberField("child", child);

        SwingUtilities.invokeAndWait(() -> {
            ViewConfigEditor editor = new ViewConfigEditor(config, new Parent());
            editor.setConnectedFieldSelection(true);
            editor.setSelectedPath(objectview.field.FieldPath.parse("child.kept"));
            JTable table = findTable(editor);
            int use = booleanColumn(table);
            int childRow = rowContaining(table, "child");
            int kept = rowContaining(table, "kept");

            assertFalse(Boolean.TRUE.equals(table.getValueAt(childRow, use)));
            assertTrue(Boolean.TRUE.equals(table.getValueAt(kept, use)));
            assertTrue(table.isCellEditable(kept, use));
            table.setValueAt(true, childRow, use);
            assertTrue(editor.getConfig().getFieldConfig("child").hasField("kept"));
        });
    }

    @Test void suppressedChoicesSurviveJsonPersistence() {
        ViewConfig child = ViewConfig.of(Child.class);
        child.setAllFields(false);
        child.addField("kept", ViewConfig.leaf());
        ViewConfig config = ViewConfig.of(Parent.class);
        config.setAllFields(false);
        config.rememberField("child", child);

        java.io.File file = new java.io.File(System.getProperty("java.io.tmpdir"),
                "suppressed-fields-" + System.nanoTime() + ".json");
        try {
            ViewConfigJsonIO.save(file, config);
            ViewConfig loaded = ViewConfigJsonIO.fromJson(ViewConfigJsonIO.loadJson(file));
            assertNotNull(loaded.getRememberedFieldConfig("child"));
            assertTrue(loaded.getRememberedFieldConfig("child").hasField("kept"));
            assertFalse(loaded.hasField("child"));
        } finally {
            file.delete();
        }
    }

    @Test void scalarReferenceIsATerminalChoiceWithoutADisclosureChip() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(References.class);
            config.setAllFields(false);
            ViewConfigEditor editor = new ViewConfigEditor(config, new References());
            editor.setConnectedFieldSelection(true);
            JTable table = findTable(editor);
            int use = booleanColumn(table);
            int scalar = rowContaining(table, "child");
            int collection = rowContaining(table, "children");

            assertEquals("", table.getValueAt(scalar, 0),
                    "a navigation-only scalar reference has nothing to disclose");
            assertEquals("▸", table.getValueAt(collection, 0),
                    "an object collection still exposes its member projection");
            assertTrue(table.isCellEditable(scalar, use));
            table.setValueAt(true, scalar, use);
            assertTrue(editor.getConfig().hasField("child"));
            assertTrue(editor.getConfig().getFieldConfig("child")
                    .hasField(objectview.field.ViewableContractFieldSet.DISPLAY_KEY));
        });
    }

    /**
     * A union source path such as {@code highestPeak.elevation} names a value under a
     * single reference. The union picker reused the View editor, where a reference has
     * nothing under it, so opening the field and saving cut the path to
     * {@code highestPeak}. A value-path picker opens the reference; View keeps it terminal.
     */
    @Test void aValuePathPickerKeepsAFieldChosenUnderAScalarReference() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.leaf();
            ViewConfig child = ViewConfig.leaf();
            child.addField("kept", ViewConfig.leaf());
            config.addField("child", child);
            ViewConfigEditor editor = new ViewConfigEditor(config, true, new References());
            editor.setPathsThroughReferences(true);
            JTable table = findTable(editor);

            assertEquals("▸", table.getValueAt(rowContaining(table, "child"), 0),
                    "the reference opens so a field under it can be picked");
            assertEquals(java.util.List.of(FieldPath.parse("child"), FieldPath.parse("child.kept")),
                    editor.selectedFieldPaths().stream()
                            .filter(path -> path.segments().get(0).equals("child")).toList());
        });
    }

    @Test void aRecursiveCollectionExposesItsNextConfigurableOccurrence()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(Constellation.class);
            config.setAllFields(false);
            ViewConfigEditor editor = new ViewConfigEditor(config, new Constellation());
            editor.setConnectedFieldSelection(true);
            editor.setInheritsRecursion(true);
            editor.setSelectedPath(objectview.field.FieldPath.parse(
                    "sharesBorderWith.name"));
            JTable table = findTable(editor);
            int nestedName = table.getSelectedRow();
            int use = booleanColumn(table);

            assertTrue(nestedName >= 0, "the first recursive occurrence has child rows");
            assertTrue(table.isCellEditable(nestedName, use));
            table.setValueAt(true, nestedName, use);
            assertTrue(editor.getConfig().getFieldConfig("sharesBorderWith")
                    .hasField("name"));
        });
    }

    @Test void openingADisclosureDoesNotSelectAReorderSource() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ViewConfig config = ViewConfig.of(Collections.class);
            config.setAllFields(false);
            ViewConfigEditor editor = new ViewConfigEditor(config, new Collections(),
                    FieldTableContributor.REORDERABLE);
            editor.setConnectedFieldSelection(true);
            JTable table = findTable(editor);
            int children = rowContaining(table, "children");

            table.clearSelection();
            table.changeSelection(children, 0, false, false);

            assertEquals(-1, table.getSelectedRow(),
                    "a disclosure click cannot make the sort move targets flash");
        });
    }

    private static JTable findTable(Container root) {
        for (Component component : root.getComponents()) {
            if (component instanceof JTable table) return table;
            if (component instanceof Container child) {
                JTable found = findTable(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static AbstractButton findButton(Container root, String text) {
        for (Component component : root.getComponents()) {
            if (component instanceof AbstractButton button && text.equals(button.getText())) return button;
            if (component instanceof Container child) {
                AbstractButton found = findButton(child, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static int rowContaining(JTable table, String value) {
        for (int row = 0; row < table.getRowCount(); row++) {
            for (int col = 0; col < table.getColumnCount(); col++) {
                if (value.equals(String.valueOf(table.getValueAt(row, col)).trim())) return row;
            }
        }
        throw new AssertionError("row not found: " + value);
    }

    private static boolean rowContains(JTable table, int row, String value) {
        for (int col = 0; col < table.getColumnCount(); col++) {
            Object cell = table.getValueAt(row, col);
            if (cell != null && String.valueOf(cell).contains(value)) return true;
        }
        return false;
    }

    private static int booleanColumn(JTable table) {
        for (int col = 0; col < table.getColumnCount(); col++) {
            if (table.getColumnClass(col) == Boolean.class) return col;
        }
        throw new AssertionError("boolean column not found");
    }
}

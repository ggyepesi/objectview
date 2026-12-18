package objectview.field;

import objectview.Viewable;
import objectview.ViewableAdapter;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class FieldAccessValuesTest {
    @Test void nestedCollectionPathPreservesEveryLeafValue() {
        Child first = new Child("A");
        Child second = new Child("B");
        Parent parent = new Parent(List.of(first, second));

        assertEquals(List.of("A", "B"),
                FieldAccess.getPathValues(
                        parent, FieldPath.of("children", "name")));

        List<ResolvedFieldPath.Occurrence> occurrences = ResolvedFieldPath.resolve(
                parent, FieldPath.of("children", "name")).occurrences();
        assertSame(first, occurrences.get(0).collectionMembers().get(0));
        assertSame(second, occurrences.get(1).collectionMembers().get(0));
    }

    @Test void nestedReadsUseTheDeclaredSchemaForAnUnstoredDisplayField() {
        SchemaChild first = new SchemaChild("First child");
        SchemaChild second = new SchemaChild("Second child");
        SchemaParent parent = new SchemaParent(List.of(first, second));
        FieldSchema childSchema = () -> List.of(FieldRef.computed(
                "caption", "Caption", FieldKind.TEXT, FieldRole.DISPLAY));

        assertEquals(null, FieldAccess.getPathValues(
                parent, FieldPath.of("children", "caption")),
                "the backing alone does not declare caption");
        assertEquals(List.of("First child", "Second child"),
                FieldAccess.getPathValues(parent,
                        FieldPath.of("children", "caption"),
                        viewable -> viewable instanceof SchemaChild
                                ? childSchema : null));
    }

    @Test void typedMapPathsExposeKeysAndDetailsWhileRetainingTheSourceContainer() {
        var entries = FieldRef.withMapKeyType(FieldRef.of(
                "entries", FieldKind.COLLECTION, "Details", true, true, false), "Child");
        var first = new Child("First");
        var second = new Child("Second");
        var detail = new SchemaChild("A detail");
        detail.values.put("name", "A detail");
        var values = new LinkedHashMap<Child, Viewable>();
        values.put(first, detail);
        values.put(second, null);
        var owner = new SchemaChild("Owner");
        owner.schema = () -> List.of(entries);
        owner.values.put("entries", values);

        var keyPath = FieldPath.parse("entries." + TypedMapEntries.KEY);
        var resolved = ResolvedFieldPath.resolve(owner, keyPath);
        assertEquals(List.of(first, second), resolved.value());
        assertSame(values, resolved.primaryContainer());
        assertSame(first, FieldAccess.getPath(owner, keyPath));
        assertEquals("A detail", FieldAccess.getPathValues(owner, FieldPath.of("entries", "name")));
        assertSame(values, FieldAccess.getPathValues(owner, FieldPath.of("entries")));

        detail.values.put("key", "A detail field named key");
        detail.values.put("_key", "Another detail field");
        assertEquals(List.of(first, second), FieldAccess.getPathValues(owner, keyPath));
        assertEquals("A detail field named key",
                FieldAccess.getPathValues(owner, FieldPath.of("entries", "key")));
        assertEquals("Another detail field",
                FieldAccess.getPathValues(owner, FieldPath.of("entries", "_key")));
    }

    private static final class Parent extends ViewableAdapter {
        private final List<Child> children;
        private Parent(List<Child> children) { this.children = children; }
        @Override public String getIdentifier() { return "parent"; }
        @Override public String getDisplayName() { return "Parent"; }
    }

    private static final class Child extends ViewableAdapter {
        private final String name;
        private Child(String name) { this.name = name; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class SchemaParent extends ViewableAdapter {
        private final List<SchemaChild> children;
        private SchemaParent(List<SchemaChild> children) { this.children = children; }
        @Override public String getIdentifier() { return "parent"; }
        @Override public String getDisplayName() { return "Parent"; }
    }

    private static final class SchemaChild extends ViewableAdapter
            implements DynamicFields {
        private final String display;
        private final Map<String, Object> values = new LinkedHashMap<>();
        private FieldSchema schema;
        private SchemaChild(String display) { this.display = display; }
        @Override public String getIdentifier() { return display; }
        @Override public String getDisplayName() { return display; }
        @Override public Map<String, Object> dynamicFieldValues() { return values; }
        @Override public FieldSchema dynamicFieldSchema() { return schema; }
    }
}

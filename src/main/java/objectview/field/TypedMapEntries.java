package objectview.field;

import objectview.Viewable;
import objectview.render.FieldLabels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** The ObjectView projection of a typed map: one row per entry, with the key as its
 * display field and the details as ordinary fields on the same row. */
public final class TypedMapEntries {
    /** Reserved field on a projected map entry, independent of the details class. */
    public static final String KEY = "@view:map-key";

    private TypedMapEntries() { }

    public static FieldRef key(String keyType) {
        String label = FieldLabels.humanize(keyType.substring(keyType.lastIndexOf(':') + 1));
        return FieldRef.described(KEY, label, FieldRole.DISPLAY, FieldKind.REFERENCE,
                FieldKind.REFERENCE, keyType, true, false, keyType,
                false, false, false, false, "", false);
    }

    public static String typeName(String keyType, String detailsType) {
        return "Map<" + keyType + ", " + detailsType + ">";
    }

    public static List<FieldRef> fields(FieldRef key, List<FieldRef> details) {
        var fields = new ArrayList<FieldRef>();
        fields.add(key);
        for (var field : details) {
            if (!KEY.equals(field.name()) && field.role() != FieldRole.DISPLAY
                    && field.role() != FieldRole.IDENTITY) fields.add(field);
        }
        return List.copyOf(fields);
    }

    static Object project(Object raw, FieldRef field, Function<Viewable, FieldSchema> schemas) {
        return raw instanceof Map<?, ?> map && field != null && !field.mapKeyType().isBlank()
                ? entries(map, field, schemas) : raw;
    }

    public static List<Entry> entries(Map<?, ?> map, FieldRef field, Function<Viewable, FieldSchema> schemas) {
        var entries = new ArrayList<Entry>(map.size());
        var keyField = key(field.mapKeyType());
        for (var entry : map.entrySet()) {
            if (!(entry.getKey() instanceof Viewable key)) continue;
            var details = entry.getValue() instanceof Viewable value ? value : null;
            var detailFields = details == null ? null : FieldSet.of(details, schemas.apply(details));
            var descriptors = detailFields == null ? List.<FieldRef>of() : detailFields.fields();
            entries.add(new Entry(typeName(field.mapKeyType(), field.targetType()), key, details, keyField, fields(keyField, descriptors), detailFields));
        }
        return entries;
    }

    public record Entry(String typeName, Viewable key, Viewable details, FieldRef keyField,
                        List<FieldRef> descriptors, FieldSet detailFields) implements Viewable {
        @Override public String getIdentifier() { return ""; }
        @Override public String getDisplayName() { return key.getDisplayName(); }
        @Override public FieldSet fields() {
            return new FieldSet() {
                @Override public List<FieldRef> fields() { return descriptors; }
                @Override public FieldRef displayField() { return keyField; }
                @Override public Object read(String name) {
                    if (keyField.name().equals(name)) return key;
                    return detailFields == null || !has(name) ? null : detailFields.read(name);
                }
                @Override public boolean has(String name) { return field(name) != null; }
                @Override public void write(String name, Object value) {
                    throw new UnsupportedOperationException("Map entries are a read-only view");
                }
            };
        }
    }
}

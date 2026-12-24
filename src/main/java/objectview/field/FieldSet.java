package objectview.field;

import objectview.Viewable;

import java.util.List;

/**
 * The fields of a domain object, backing-agnostic: declared Java fields via
 * reflection ({@link ReflectionFieldSet}) or a dynamic property map ({@link
 * DynamicFieldSet}). This is the ONE interface the machinery reads — {@code
 * Card}, the config editors, the search index, the sort keys — so those consumers
 * never branch on {@code instanceof DynamicFields}. See #87.
 *
 * <p>Reads are single-level; dotted paths are composed by reading a reference and
 * wrapping its value with {@link #of} again (what {@code FieldAccess.getPath}
 * does).</p>
 */
public interface FieldSet {

    /** The object's fields, in a stable order. */
    List<FieldRef> fields();

    /**
     * The {@link FieldRef} named {@code name} (with its render hints), or null if
     * this object has no such field — the single-field counterpart of
     * {@link #fields()}.
     */
    default FieldRef field(String name) {
        for (FieldRef fr : fields()) {
            if (fr.name().equals(name)) {
                return fr;
            }
        }

        return null;
    }

    /**
     * The field carrying the DISPLAY role, or null when this backing declares none.
     *
     * <p>Asked on every single field read, to decide which FieldSet composition to
     * build. The default answer enumerates and describes every field of the object —
     * generic-signature parsing and annotation lookups included — to produce a fact
     * that cannot vary between two instances of one class. Implementations that can
     * answer it from a class or a schema override this; measured over a million
     * reads, the enumeration was eight times the cost of the read it was preparing.
     */
    default FieldRef displayField() {
        for (FieldRef field : fields()) {
            if (field.role() == FieldRole.DISPLAY) return field;
        }
        return null;
    }

    /** This instance's value for {@code name} (null if absent). */
    Object read(String name);

    /**
     * The value the object itself stores for {@code name}, without a value that exists only
     * for display, such as a runtime fallback or projection. A field with no such display
     * value answers as {@link #read}.
     */
    default Object readStored(String name) {
        return read(name);
    }

    /**
     * Whether {@code name} is a field of this backing at all — distinguishes a
     * present-but-null field from an absent one (which {@link #read} cannot), so
     * a caller can fall through to identity/other sources only when truly absent.
     */
    boolean has(String name);

    /**
     * Store {@code value} for {@code name} in this backing (a dynamic map entry
     * or a declared Java field). Throws when the backing has no such settable
     * field.
     */
    void write(String name, Object value);

    /**
     * A backing-appropriate FieldSet: the dynamic property map when present,
     * else declared-field reflection.
     */
    /** The schema {@code object} carries itself (a loaded snapshot object's field-graph
     * schema, a runtime record's declared type), or null. Asked here, at the seam, so no
     * consumer branches on how an object stores its fields. */
    static FieldSchema carriedSchema(Viewable object) {
        return object instanceof DynamicFields dynamic ? dynamic.dynamicFieldSchema() : null;
    }

    /** Whether {@code object}'s Java class declares its fields. An object that holds them
     * by value says what fields exist only through a schema. */
    static boolean declaresItsFields(Viewable object) {
        return object != null && !(object instanceof DynamicFields);
    }

    static FieldSet of(Viewable object) {
        return published(object);
    }

    /**
     * As {@link #of(Viewable)}, overlaid with an authoritative {@code schema}
     * when given. The same overlay is used for reflected and dynamic objects:
     * metadata therefore cannot change merely because the backing changed.
     */
    static FieldSet of(Viewable object, FieldSchema schema) {
        if (object == null) {
            throw new IllegalArgumentException("Viewable is required");
        }
        FieldSet backing = published(object);
        if (schema == null) return backing;
        return complete(object, backing, schema);
    }

    /**
     * Build the complete canonical field set for a standard reflected/dynamic adapter.
     * Adapter implementations call this low-level constructor directly; calling
     * {@link #of(Viewable)} from {@link Viewable#fields()} is a contract cycle.
     */
    static FieldSet standard(Viewable object) {
        return complete(object, standardBacking(object), carriedSchema(object));
    }

    /** Complete a custom backing with the object's carried schema and Viewable contract. */
    static FieldSet complete(Viewable object, FieldSet backing) {
        return complete(object, backing, carriedSchema(object));
    }

    /** Complete a custom backing with an authoritative schema and Viewable contract. */
    static FieldSet complete(Viewable object, FieldSet backing, FieldSchema schema) {
        if (object == null) throw new IllegalArgumentException("Viewable is required");
        if (backing == null) throw new IllegalArgumentException("FieldSet backing is required");
        FieldSchema effective = schema;
        if (effective == null && object instanceof DynamicFields dynamic) {
            effective = dynamic.dynamicFieldSchema();
        }
        if (effective != null) {
            backing = new SchemaFieldSet(object, backing, effective);
            FieldRef display = backing.displayField();
            if (object instanceof DynamicFields dynamic && display != null
                    && !dynamic.viewFieldValues().containsKey(display.name())) {
                backing = new LabelDisplayFieldSet(backing, display.name(), object);
            }
        }
        return ViewableContractFieldSet.overlay(object, backing);
    }

    /** Ask the object for its one published, already-complete representation. A legacy
     * {@code fields() -> FieldSet.of(this)} cycle is an error, never a reason to silently
     * substitute reflection and lose the object's schema. */
    private static FieldSet published(Viewable object) {
        if (object == null) throw new IllegalArgumentException("Viewable is required");
        java.util.Set<Viewable> resolving = FieldSetResolution.RESOLVING.get();
        if (!resolving.add(object)) {
            throw new IllegalStateException("Viewable.fields() must publish its complete "
                    + "FieldSet directly and must not call FieldSet.of(this): "
                    + object.getClass().getName());
        }
        try {
            FieldSet fields = object.fields();
            if (fields == null) {
                throw new IllegalStateException(
                        "Viewable returned no FieldSet: " + object.getClass().getName());
            }
            return fields;
        } finally {
            resolving.remove(object);
            if (resolving.isEmpty()) FieldSetResolution.RESOLVING.remove();
        }
    }

    /**
     * The standard reflected/dynamic backing used by {@link objectview.ViewableAdapter}.
     * This deliberately does not call {@link Viewable#fields()}, so the adapter can
     * implement that method without recursing through {@link #of(Viewable)}.
     */
    private static FieldSet standardBacking(Viewable object) {
        FieldSet backing;
        if (object instanceof DynamicFields dynamic) {
            // A dynamic object's map is its authored domain data, while declared
            // provenance/link fields and explicitly annotated references are real
            // adapter fields. Keep those declared references readable as well: a
            // datasource side-output can be persisted outside the map yet remain an
            // ordinary operation-visible field.
            backing = new LayeredFieldSet(
                    new DynamicFieldSet(dynamic), new ReflectionFieldSet(object),
                    field -> field.link() || field.role() != FieldRole.NONE
                            || field.annotatedReference());
        } else {
            backing = new ReflectionFieldSet(object);
        }
        return backing;
    }
}

/** Fail-fast cycle detector for the published Viewable field contract. */
final class FieldSetResolution {
    static final ThreadLocal<java.util.Set<Viewable>> RESOLVING =
            ThreadLocal.withInitial(() -> java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<>()));
    private FieldSetResolution() { }
}

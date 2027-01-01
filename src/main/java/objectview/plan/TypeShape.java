package objectview.plan;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.RecordTypes;
import objectview.field.TypedMapEntries;
import objectview.field.ReflectionFieldSet;
import objectview.field.ViewableContractFieldSet;
import objectview.viewconfig.FieldTypeSource;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The fields of one logical type as a config sees them, and the shape each object
 * field leads to. It is what {@link ViewConfigDesugar} expands shorthand against, so
 * it is read when a config enters, never while painting.
 *
 * <p>Built from the descriptions that already exist: a domain {@link FieldTypeSource},
 * a reflected class, or a sample instance with its schema.
 */
public interface TypeShape {

    /** The fields at this level, in declaration order. */
    List<FieldRef> fields();

    /** The shape an object-valued field leads to, or null when the field is not an
     * object field or its target is not described. */
    default TypeShape nested(FieldRef field) {
        if (field == null || field.role() == FieldRole.DISPLAY || field.terminalReferenceCollection()) return null;
        TypeShape details = nestedValue(field);
        return field.mapKeyType().isBlank() ? details : mapEntry(field, details);
    }

    default TypeShape nestedValue(FieldRef field) { return null; }

    static TypeShape mapEntry(FieldRef field, TypeShape details) {
        return mapEntry(field.mapKeyType(), field.targetType(), details);
    }

    static TypeShape mapEntry(String keyType, String detailsType, TypeShape details) {
        return new MapEntryShape(TypedMapEntries.typeName(keyType, detailsType), details,
                TypedMapEntries.key(keyType));
    }

    record MapEntryShape(String typeName, TypeShape details, FieldRef key) implements TypeShape {
        @Override public List<FieldRef> fields() {
            return TypedMapEntries.fields(key, details == null ? List.of() : details.fields());
        }

        @Override public TypeShape nestedValue(FieldRef field) {
            if (details == null || field == null || key.equals(field)) return null;
            return details.nestedValue(field);
        }

        @Override public Field javaField(FieldRef field) {
            return details == null || key.equals(field) ? null : details.javaField(field);
        }
    }

    /** The logical type this shape describes, or null when unknown. It roots the
     * {@link ConfigChain}: a field of this type below it recurses. */
    default String typeName() { return null; }

    /** The declared Java field behind {@code field}, or null for a dynamic or
     * contract field. Sort reads a numeric Java type off it. */
    default Field javaField(FieldRef field) { return null; }

    /** The field carrying the DISPLAY role at this level, or null. */
    default FieldRef displayField() {
        for (FieldRef field : fields()) {
            if (field.role() == FieldRole.DISPLAY) return field;
        }
        return null;
    }

    /** {@code fields} (first of each name kept) with the contract fields when no real
     * field carries DISPLAY — the one rule every shape follows, as an object's field set
     * does. */
    private static List<FieldRef> withContractFields(List<FieldRef> fields) {
        Map<String, FieldRef> out = new java.util.LinkedHashMap<>();
        for (FieldRef field : fields) out.putIfAbsent(field.name(), field);
        boolean display = out.values().stream().anyMatch(field ->
                field.role() == FieldRole.DISPLAY
                        && !field.name().equals(ViewableContractFieldSet.DISPLAY_KEY));
        if (display) out.remove(ViewableContractFieldSet.DISPLAY_KEY);
        else for (FieldRef contract : ViewableContractFieldSet.fieldRefs()) {
            out.putIfAbsent(contract.name(), contract);
        }
        return new ArrayList<>(out.values());
    }

    /** {@code shape} as the field editors read a domain schema: one row per field,
     * each object field expanding into its declared target type's shape. */
    static FieldTypeSource fieldTypes(TypeShape shape) {
        if (shape == null) return null;
        return new FieldTypeSource() {
            @Override public FieldTypeInfo field(String name) {
                for (FieldRef field : shape.fields()) {
                    if (!field.name().equals(name)) continue;
                    TypeShape nested = shape.nested(field);
                    String target = field.targetType() != null && !field.targetType().isBlank()
                            ? field.targetType() : field.typeLabel();
                    return new FieldTypeInfo(field.typeLabel(), field.structural(),
                            field.minor(), nested == null ? null : target,
                            fieldTypes(nested), field.label(), field.role(),
                            field.kind(), field.valueKind(), field.embedded(), field.opensWithOwner(),
                            field.inverseOwnerField(), field.hiddenByDefault(), "",
                            field.terminalReferenceCollection());
                }
                return null;
            }

            @Override public List<String> fieldNames() {
                return shape.fields().stream().map(FieldRef::name).toList();
            }
        };
    }

    /** A domain schema, as the field editors receive it. */
    static TypeShape of(FieldTypeSource source) {
        return of(source, null);
    }

    /** A domain schema of the logical type {@code typeName}. */
    static TypeShape of(FieldTypeSource source, String typeName) {
        return source == null ? null : new SchemaShape(source, typeName);
    }

    /** A reflected class: its declared fields plus the contract fields. */
    static TypeShape ofClass(Class<? extends Viewable> type) {
        return type == null ? null : new ClassShape(type);
    }

    /**
     * The type of {@code value}: its authoritative schema when it has one, otherwise
     * the fields the Viewable itself publishes. Standard reflected Viewables publish
     * their reflected fields; adapters such as ViewableGroup can publish a logical
     * shape that is not their Java storage. Configuration and rendering must read that
     * same answer.
     */
    static TypeShape of(Viewable value, FieldSchema schema,
                        Function<String, FieldSchema> byType) {
        if (value == null) return null;
        FieldSchema effective = schema != null ? schema : FieldSet.carriedSchema(value);
        return effective == null ? new InstanceShape(value, byType)
                : new SchemaTypeShape(effective, value.getClass(),
                        FieldSet.declaresItsFields(value) ? null : FieldSet.of(value), byType, value.typeName());
    }

    /** The declared type {@code typeName}, from its schema (a domain's, else a runtime
     * record type's declaration); null when it has none. */
    static TypeShape ofType(String typeName, Function<String, FieldSchema> byType) {
        if (typeName == null) return null;
        FieldSchema schema = byType == null ? null : byType.apply(typeName);
        if (schema == null) schema = RecordTypes.schema(typeName);
        return schema == null ? null
                : new SchemaTypeShape(schema, null, null, byType, typeName);
    }

    record SchemaShape(FieldTypeSource source, String typeName) implements TypeShape {
        @Override public List<FieldRef> fields() {
            List<FieldRef> out = new ArrayList<>();
            for (String name : source.fieldNames()) {
                FieldTypeSource.FieldTypeInfo info = source.field(name);
                if (info == null) continue;
                FieldKind kind = info.kind() == null ? FieldKind.UNKNOWN : info.kind();
                FieldKind valueKind = info.valueKind() == null ? kind : info.valueKind();
                // A reference by its kind, not by whether its target declares fields: a
                // vocabulary target (Type, a given name) has none and is still an object.
                boolean reference = info.nested() != null || kind == FieldKind.REFERENCE
                        || valueKind == FieldKind.REFERENCE;
                FieldRef field = FieldRef.described(name, info.label(), info.role(),
                        kind, valueKind, info.typeLabel(), reference,
                        kind == FieldKind.COLLECTION, info.nestedClassName(),
                        info.structural(), info.minor(),
                        info.embedded(), info.embedded(),
                        false, "", false, info.opensWithOwner(), info.inverseOwnerField(), info.hiddenByDefault());
                field = FieldRef.withMapKeyType(field, info.mapKeyType());
                out.add(info.terminalReferenceCollection() ? FieldRef.withTerminalReferenceCollection(field) : field);
            }
            return withContractFields(out);
        }

        @Override public TypeShape nestedValue(FieldRef field) {
            FieldTypeSource.FieldTypeInfo info = field == null ? null : source.field(field.name());
            return info == null ? null : TypeShape.of(info.nested(), info.nestedClassName());
        }
    }

    record ClassShape(Class<? extends Viewable> type) implements TypeShape {
        @Override public String typeName() {
            return type.getSimpleName();
        }

        @Override public List<FieldRef> fields() {
            List<FieldRef> out = new ArrayList<>();
            boolean hasDisplay = false;
            for (Field field : ViewableAdapter.getAllFields(type)) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                FieldRef ref = ReflectionFieldSet.describe(field, type);
                hasDisplay |= ref.role() == FieldRole.DISPLAY;
                out.add(ref);
            }
            for (FieldRef contract : ViewableContractFieldSet.fieldRefs()) {
                if (contract.role() == FieldRole.DISPLAY && hasDisplay) continue;
                out.add(contract);
            }
            return out;
        }

        @Override public Field javaField(FieldRef ref) {
            return ref == null ? null : ViewableAdapter.getField(type, ref.name());
        }

        @Override public TypeShape nestedValue(FieldRef ref) {
            Field field = ref == null ? null : ViewableAdapter.getField(type, ref.name());
            Class<? extends Viewable> target = field == null ? null : viewableTarget(field);
            return TypeShape.ofClass(target);
        }

        @SuppressWarnings("unchecked")
        private static Class<? extends Viewable> viewableTarget(Field field) {
            Class<?> raw = field.getType();
            if (Viewable.class.isAssignableFrom(raw)) return (Class<? extends Viewable>) raw;
            if (!Collection.class.isAssignableFrom(raw) && !Map.class.isAssignableFrom(raw)) {
                return null;
            }
            if (!(field.getGenericType() instanceof ParameterizedType generic)) return null;
            Type[] arguments = generic.getActualTypeArguments();
            Type element = arguments[arguments.length - 1];
            return element instanceof Class<?> cls && Viewable.class.isAssignableFrom(cls)
                    ? (Class<? extends Viewable>) cls : null;
        }
    }

    /** The shape explicitly published by one schema-less Viewable. For an ordinary
     * reflected class this is equivalent to {@link ClassShape}; for an adapter it is
     * the adapter's logical contract rather than its implementation fields. */
    record InstanceShape(Viewable value, Function<String, FieldSchema> byType)
            implements TypeShape {
        @Override public String typeName() { return value.typeName(); }

        @Override public List<FieldRef> fields() {
            return FieldSet.of(value).fields();
        }

        @Override public Field javaField(FieldRef field) {
            return field == null ? null
                    : ViewableAdapter.getField(value.getClass(), field.name());
        }

        @Override public TypeShape nestedValue(FieldRef field) {
            if (field == null) return null;
            TypeShape declared = TypeShape.ofType(field.targetType(), byType);
            if (declared != null) return declared;

            Field reflected = javaField(field);
            if (reflected != null) {
                TypeShape reflectedTarget = new ClassShape(value.getClass()).nested(field);
                if (reflectedTarget != null) return reflectedTarget;
            }

            Viewable sample = firstViewable(FieldSet.of(value).read(field.name()));
            return sample == null ? null : TypeShape.of(
                    sample, FieldSet.carriedSchema(sample), byType);
        }

        private static Viewable firstViewable(Object candidate) {
            if (candidate instanceof Viewable viewable) return viewable;
            Iterable<?> values = candidate instanceof Map<?, ?> map
                    ? map.values()
                    : candidate instanceof Iterable<?> iterable ? iterable : null;
            if (values == null) return null;
            for (Object value : values) {
                if (value instanceof Viewable viewable) return viewable;
            }
            return null;
        }
    }

    /**
     * A schema's fields and the remaining contract fields. For a dynamic value,
     * extra role and link fields come from its published field set.
     */
    record SchemaTypeShape(FieldSchema schema, Class<?> declaring, FieldSet published,
                           Function<String, FieldSchema> byType, String typeName)
            implements TypeShape {
        @Override public List<FieldRef> fields() {
            List<FieldRef> out = new ArrayList<>(schema.fields());
            if (published != null) {
                for (FieldRef field : published.fields()) {
                    if ((field.link() || field.role() != FieldRole.NONE) && schema.field(field.name()) == null) {
                        out.add(field);
                    }
                }
            } else if (declaring != null && Viewable.class.isAssignableFrom(declaring)) {
                out.addAll(classShape().fields());
            }
            return withContractFields(out);
        }

        @Override public Field javaField(FieldRef field) {
            return field == null || declaring == null
                    ? null : ViewableAdapter.getField(declaring, field.name());
        }

        @Override public TypeShape nestedValue(FieldRef field) {
            if (field == null) return null;
            TypeShape target = TypeShape.ofType(field.targetType(), byType);
            if (target != null || schema.field(field.name()) != null) return target;
            return declaring == null ? null : classShape().nested(field);
        }

        @SuppressWarnings("unchecked")
        private ClassShape classShape() {
            return new ClassShape((Class<? extends Viewable>) declaring);
        }
    }
}

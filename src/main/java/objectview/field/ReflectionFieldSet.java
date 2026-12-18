package objectview.field;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.annotations.Link;
import objectview.annotations.DisplayField;
import objectview.annotations.HiddenByDefault;
import objectview.annotations.Label;
import objectview.annotations.Role;
import objectview.viewconfig.ConfigFieldRowSource;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * A {@link FieldSet} over a hand-written {@link Viewable}'s declared Java fields
 * (the "old" representation) — types come straight from the field's Java type.
 */
public final class ReflectionFieldSet implements FieldSet {

    private static final FieldRef NONE_DECLARED = FieldRef.of(
            "", FieldKind.TEXT, "", false, false, false);
    private static final java.util.Map<Class<?>, FieldRef> DISPLAY_FIELDS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final Viewable object;

    public ReflectionFieldSet(Viewable object) {
        this.object = object;
    }

    @Override
    public Object read(String name) {
        Field f = ViewableAdapter.getField(object.getClass(), name);
        if (f == null) {
            return null;
        }

        try {
            f.setAccessible(true);
            return f.get(object);
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    @Override
    public boolean has(String name) {
        return ViewableAdapter.getField(object.getClass(), name) != null;
    }

    @Override
    public void write(String name, Object value) {
        Field f = ViewableAdapter.getField(object.getClass(), name);
        if (f == null) {
            throw new IllegalArgumentException(
                    "No field "
                            + object.getClass().getName()
                            + "."
                            + name);
        }

        try {
            f.setAccessible(true);
            f.set(object, value);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(
                    "Cannot set " + name + " on " + object,
                    e);
        }
    }

    /**
     * A declared field's role is a property of the class, so the answer is computed
     * once per class instead of on every read of every instance. Keyed exactly like
     * {@link ViewableAdapter#getField}, and cleared with it.
     */
    @Override
    public FieldRef displayField() {
        FieldRef cached = DISPLAY_FIELDS.computeIfAbsent(object.getClass(), cls -> {
            for (Field f : ViewableAdapter.getAllFields(cls)) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                FieldRef described = describe(f, cls);
                if (described.role() == FieldRole.DISPLAY) return described;
            }
            return NONE_DECLARED;
        });
        return cached == NONE_DECLARED ? null : cached;
    }

    @Override
    public List<FieldRef> fields() {
        List<FieldRef> out = new ArrayList<>();

        for (Field f : ViewableAdapter.getAllFields(object.getClass())) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }

            out.add(describe(f, object.getClass()));
        }

        return out;
    }

    /**
     * Canonical description of a declared Java field. Reflection-backed domains
     * use this exact method to build their immutable schema, so rendering,
     * persistence and transform pickers cannot disagree about generic element
     * types or cardinality.
     */
    public static FieldRef describe(Field field, Class<?> owner) {
        Class<?> type = field.getType();
        boolean collection = Collection.class.isAssignableFrom(type)
                || Map.class.isAssignableFrom(type) || type.isArray();
        Class<? extends Viewable> nested =
                ViewableFieldPaths.nestedViewableClass(field);
        boolean reference = nested != null || ViewableAdapter.isReference(field);
        String targetType = nested == null ? null : nested.getSimpleName();

        FieldKind valueKind;
        if (reference) {
            valueKind = FieldKind.REFERENCE;
        } else if (type.isArray()) {
            valueKind = FieldKind.ofClass(type.getComponentType());
        } else if (collection) {
            valueKind = FieldKind.ofTypeLabel(
                    elementTypeLabel(ConfigFieldRowSource.describeFieldType(
                            field, owner)));
        } else {
            valueKind = FieldKind.ofClass(type);
        }
        // @Numeric declares a String-backed field whose values are numbers (e.g. a
        // language's "300 million" speakers): it sorts/filters/orders as a number, not
        // text. Recorded as the value KIND so it persists into a snapshot's field graph
        // and reaches every consumer, not just reflection-time sort.
        if (!reference && field.isAnnotationPresent(objectview.annotations.Numeric.class)) {
            valueKind = FieldKind.ORDERED;
        }
        FieldKind kind = collection ? FieldKind.COLLECTION : valueKind;

        boolean link = ViewableAdapter.isLinkField(field);
        Link linkAnn = link ? field.getAnnotation(Link.class) : null;
        Role roleAnnotation = field.getAnnotation(Role.class);
        FieldRole role = field.isAnnotationPresent(DisplayField.class)
                ? FieldRole.DISPLAY
                : roleAnnotation == null ? FieldRole.NONE : roleAnnotation.value();
        Label labelAnnotation = field.getAnnotation(Label.class);
        String label = labelAnnotation == null || labelAnnotation.value().isBlank()
                ? field.getName() : labelAnnotation.value().trim();
        boolean inline = ViewableAdapter.isInline(field);
        var inlineAnnotation = field.getAnnotation(objectview.annotations.Inline.class);
        boolean opensWithOwner = inlineAnnotation != null && inlineAnnotation.opensWithOwner();
        return FieldRef.described(
                field.getName(), label, role, kind, valueKind,
                ConfigFieldRowSource.describeFieldType(field, owner),
                reference, collection, targetType, false,
                ViewableAdapter.isMinorField(field),
                inline && !reference, inline && reference, link,
                linkAnn == null ? "" : linkAnn.text(),
                ViewableAdapter.isReference(field), opensWithOwner, "",
                field.isAnnotationPresent(HiddenByDefault.class));
    }

    private static String elementTypeLabel(String label) {
        if (label == null) {
            return "";
        }
        int open = label.indexOf('<');
        int close = label.lastIndexOf('>');
        if (open >= 0 && close > open) {
            String element = label.substring(open + 1, close).trim();
            int comma = element.lastIndexOf(',');
            return comma < 0 ? element
                    : element.substring(comma + 1).trim();
        }
        return label.endsWith("[]")
                ? label.substring(0, label.length() - 2) : label;
    }
}

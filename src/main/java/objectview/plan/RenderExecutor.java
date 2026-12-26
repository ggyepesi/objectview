package objectview.plan;

import objectview.Viewable;
import objectview.field.DisclosureValue;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.LinkedText;
import objectview.field.LinkedTextSequence;
import objectview.field.ValuePresence;
import objectview.field.TypedMapEntries;
import objectview.viewconfig.ViewConfig;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The one owner of rendering decisions after desugaring and resolution: presence,
 * disclosure, cycles, navigation and caption. It answers one object level at a time,
 * so a sink that builds components per object (Card) and the mock walk
 * ({@link #render}) consume the same decisions. An unticked field is never read.
 */
public final class RenderExecutor {

    private final PlanResolver resolver;
    private final Function<Viewable, FieldSchema> schemas;
    private final Function<Viewable, TypeShape> shapes;
    private final Predicate<Viewable> topLevel;
    private final Disclosure disclosure;
    private final Function<Object, String> valueLinker;
    private final Predicate<FieldRole> visibleRole;

    /**
     * @param schemas    the authoritative schema of an object, or null for none
     * @param topLevel   whether an object has its own card in this view
     * @param disclosure the reader's open/folded choices
     */
    public RenderExecutor(PlanResolver resolver,
                          Function<Viewable, FieldSchema> schemas,
                          Predicate<Viewable> topLevel,
                          Disclosure disclosure) {
        this(resolver, schemas, topLevel, disclosure, ignored -> null);
    }

    /**
     * @param valueLinker turns a selected value into its external destination, or null.
     *                    It applies equally when that value is painted as an ordinary
     *                    leaf and when a DISPLAY field supplies an object's caption.
     */
    public RenderExecutor(PlanResolver resolver,
                          Function<Viewable, FieldSchema> schemas,
                          Predicate<Viewable> topLevel,
                          Disclosure disclosure,
                          Function<Object, String> valueLinker) {
        this(resolver, schemas, topLevel, disclosure, valueLinker, null);
    }

    /**
     * @param shapes the actual target's shape, used to bind a polymorphic
     *               {@code @view:display} tick to that target's declared DISPLAY field
     */
    public RenderExecutor(PlanResolver resolver,
                          Function<Viewable, FieldSchema> schemas,
                          Predicate<Viewable> topLevel,
                          Disclosure disclosure,
                          Function<Object, String> valueLinker,
                          Function<Viewable, TypeShape> shapes) {
        this(resolver, schemas, topLevel, disclosure, valueLinker, shapes, ignored -> true);
    }

    public RenderExecutor(PlanResolver resolver, Function<Viewable, FieldSchema> schemas,
                          Predicate<Viewable> topLevel, Disclosure disclosure,
                          Function<Object, String> valueLinker, Function<Viewable, TypeShape> shapes,
                          Predicate<FieldRole> visibleRole) {
        this.resolver = resolver;
        this.visibleRole = visibleRole;
        this.schemas = schemas == null ? value -> null : schemas;
        this.shapes = shapes == null
                ? value -> TypeShape.of(value, this.schemas.apply(value), ignored -> null)
                : shapes;
        this.topLevel = topLevel == null ? value -> false : topLevel;
        this.disclosure = disclosure == null ? Disclosure.INITIAL : disclosure;
        this.valueLinker = valueLinker == null ? ignored -> null : valueLinker;
    }

    /** One object under its literal config: its fields, plan and ticked caption. */
    public record Level(Viewable target, ViewConfig config, FieldSet fields,
                        ObjectPlan plan, String caption, String captionUrl,
                        LinkedTextSequence linkedCaption) {
        /** Whether a ticked field other than the caption has something to show. Null is
         * always absent; blank text and zero-member containers follow the view's explicit
         * empty-field choice. Reads ticked fields only, stopping at the first visible one,
         * and only when a renderer asks. */
        public boolean hasBody() {
            for (ObjectPlan.FieldPlan field : plan.body()) {
                Object value = fields.read(field.name());
                if (value != null && (config.showsEmptyFields()
                        || ValuePresence.isPresent(value, field.field()))) {
                    return true;
                }
            }
            return false;
        }

        /** The DISPLAY field's name when its value is the caption, else null. */
        public String captionField() {
            return caption == null ? null : plan.caption().name();
        }

        /** Where the caption occurs when this level occurs at {@code at}, else null. */
        public RenderSink.Occurrence captionAt(RenderSink.Occurrence at) {
            return captionField() == null ? null
                    : at.field(captionField(), plan.caption().label());
        }
    }

    public enum Kind { SKIP, LEAF, OBJECT, NAVIGATION, BACK_REFERENCE, COLLECTION }

    /**
     * One decision. {@code object} is set for OBJECT, NAVIGATION and BACK_REFERENCE;
     * {@code open} for OBJECT and COLLECTION; {@code size} for COLLECTION;
     * {@code skip} for SKIP. Collection members are decided on request by
     * {@link #member}, so a folded collection reads none.
     */
    public record Decision(Kind kind, RenderSink.Occurrence at, ObjectPlan.FieldPlan field,
                           Representation representation, Object value, Level object,
                           boolean open, int size, RenderSink.SkipReason skip) {
        public String targetType() {
            return field == null ? null : field.field().targetType();
        }

        /** The leaf's display text, with optional links beside its value. */
        public Object displayValue(Viewable owner) {
            if (kind != Kind.LEAF || field == null) return value;
            var text = field.field().valueText();
            var linked = text == null ? null : text.apply(owner, value);
            if (linked != null) return linked;
            return field.field().terminalReferenceCollection() && value instanceof Viewable entity
                    ? entity.getDisplayName() : value;
        }

        public boolean singleMemberInline() {
            return kind == Kind.COLLECTION && Disclosure.singleMemberInline(value, size);
        }
    }

    /** The level of {@code target} under {@code literal}; reads its DISPLAY only when
     * ticked. */
    public Level level(Viewable target, ViewConfig literal) {
        return level(target, literal, target.typeName(), schemas.apply(target));
    }

    public Level level(Viewable target, ViewConfig literal, String logicalType, FieldSchema schema) {
        FieldSet fields = FieldSet.of(target, schema);
        ObjectPlan plan = resolver.resolve(literal, fields, logicalType, schema != null);
        if (plan.body().stream().anyMatch(field -> !visibleRole.test(field.field().role()))) {
            plan = new ObjectPlan(plan.logicalType(), plan.caption(), plan.body().stream()
                    .filter(field -> visibleRole.test(field.field().role())).toList(), plan.unticked());
        }
        String caption = null;
        String captionUrl = null;
        LinkedTextSequence linkedCaption = null;
        if (plan.caption() != null) {
            Object value = presentedValue(fields.read(plan.caption().name()), literal);
            if (value != null && !String.valueOf(value).isBlank()) {
                if (value instanceof LinkedTextSequence sequence) {
                    caption = sequence.text();
                    linkedCaption = sequence;
                } else if (plan.caption().field().link()) {
                    LinkedText linked = LinkedText.parse(
                            value, plan.caption().field().linkText());
                    caption = linked.label();
                    captionUrl = linked.url();
                } else {
                    caption = value instanceof Viewable named ? named.getDisplayName() : String.valueOf(value);
                    captionUrl = target.navigationOnly() ? null : valueLinker.apply(value);
                }
            }
        }
        return new Level(target, literal, fields, plan, caption, captionUrl,
                linkedCaption);
    }

    /** Whether a root occurrence is open: the card is an occurrence like any other
     *  (#398). It starts as the view's setting says — open, or folded under its caption
     *  (#407) — and then follows the reader's choice. A root with no caption has nothing
     *  to fold under, so it shows itself, and a view whose roots cannot fold shows them. */
    public boolean rootOpen(Level level) {
        if (!disclosure.rootsFoldable() || level.caption() == null) return true;
        // The card's own view config decides (#407): views that share one context — the
        // sections of a coordinated view — each keep their own setting.
        Boolean own = level.config() == null ? null : level.config().rootsFolded();
        boolean folded = own != null ? own : disclosure.rootsStartFolded();
        return disclosure.isExpanded(level.target(), !folded);
    }

    /** The decisions for {@code level}'s fields: ticked ones in config order, then the
     * unticked ones as diagnostics (never read). {@code ancestors} holds the objects on
     * the current path, {@code level}'s own object included. */
    public List<Decision> fields(Level level, RenderSink.Occurrence owner,
                                 Set<?> ancestors) {
        List<Decision> out = new ArrayList<>();
        for (ObjectPlan.FieldPlan field : level.plan().body()) {
            RenderSink.Occurrence at = owner.field(field.name(), field.label());
            out.add(field(field, level.fields().read(field.name()), at, ancestors,
                    level.config().showsEmptyFields()));
        }
        for (FieldRef unticked : level.plan().unticked()) {
            out.add(skip(owner.field(unticked.name(), unticked.label()), null,
                    RenderSink.SkipReason.OFF));
        }
        return out;
    }

    /** The decision for one ticked field whose value the caller already holds (a
     * table cell renders one field of a row). */
    public Decision field(ObjectPlan.FieldPlan field, Object value,
                          RenderSink.Occurrence at, Set<?> ancestors,
                          boolean showEmptyFields) {
        // A declared collection may have no stored value. Its empty presentation
        // is the same as for a stored zero-member collection.
        if (value == null && field.representation() == Representation.COLLECTION) value = List.of();
        if (value == null || !showEmptyFields && !ValuePresence.isPresent(value, field.field())) {
            return skip(at, field, RenderSink.SkipReason.ABSENT);
        }
        return decide(field, field.representation(), value, at, false, ancestors);
    }

    private static Object presentedValue(Object value, ViewConfig config) {
        return value instanceof LinkedTextSequence sequence
                && config != null && !config.showsInstanceTextLinks()
                ? sequence.withoutInstanceLinks() : value;
    }

    /** The decision for one member of an open collection. */
    public Decision member(ObjectPlan.FieldPlan collection, Object item,
                           RenderSink.Occurrence at, Set<?> ancestors) {
        return member(collection, item, at, ancestors, false);
    }

    private Decision member(ObjectPlan.FieldPlan collection, Object item,
                           RenderSink.Occurrence at, Set<?> ancestors, boolean hasKeyCaption) {
        if (item == null) return skip(at, collection, RenderSink.SkipReason.ABSENT);
        if (collection.field().terminalReferenceCollection()) {
            return decide(collection, Representation.TEXT, item, at, true, ancestors);
        }
        Representation shape = item instanceof Viewable && collection.field().embedded()
                ? Representation.OBJECT : ValueShape.of(item);
        if (item instanceof String && collection.field().link()) shape = Representation.LINK;
        return decide(collection, shape, item, at, true, ancestors, hasKeyCaption);
    }

    /** The two cells of a typed map row, from the same ticks as any entry projection. */
    public record MapRow(FieldRef keyField, Viewable key, Decision details) {
        public boolean foldableDetails() {
            return key != null && details.kind() == Kind.OBJECT && details.object().hasBody();
        }
    }

    public List<MapRow> mapRows(Decision collection, Map<?, ?> map, Set<?> ancestors) {
        var rows = new ArrayList<MapRow>();
        var plan = collection.field();
        var child = plan.child() == null ? ViewConfig.leaf() : plan.child();
        int index = 0;
        for (var entry : TypedMapEntries.entries(map, plan.field(), schemas)) {
            var key = child.hasField(entry.keyField().name()) ? entry.key() : null;
            var detailsConfig = child.copy();
            detailsConfig.getFields().remove(entry.keyField().name());
            var detailPlan = new ObjectPlan.FieldPlan(plan.field(), plan.representation(), detailsConfig);
            var details = member(detailPlan, entry.details(), collection.at().member(index++), ancestors, key != null);
            if (key != null || details.object() != null && details.object().hasBody()) {
                rows.add(new MapRow(entry.keyField(), key, details));
            }
        }
        return rows;
    }

    private Decision decide(ObjectPlan.FieldPlan field, Representation representation,
                            Object value, RenderSink.Occurrence at, boolean member,
                            Set<?> ancestors) {
        return decide(field, representation, value, at, member, ancestors, false);
    }

    private Decision decide(ObjectPlan.FieldPlan field, Representation representation,
                            Object value, RenderSink.Occurrence at, boolean member,
                            Set<?> ancestors, boolean hasKeyCaption) {
        value = presentedValue(value, field.child());
        if (value instanceof DisclosureValue expandable) {
            return new Decision(Kind.LEAF, at, field, representation, value,
                    null, disclosure.isExpanded(expandable.disclosureKey(), false), 0, null);
        }
        if (representation == Representation.VALUE) representation = ValueShape.of(value);
        switch (representation) {
            case COLLECTION -> {
                int size = ValueShape.members(value).size();
                boolean open = Disclosure.singleMemberInline(value, size)
                        || size > 0 && disclosure.isExpanded(value, opensWithOwner(field, at.path(), value));
                return new Decision(Kind.COLLECTION, at, field, representation, value,
                        null, open, size, null);
            }
            case OBJECT, REFERENCE -> {
                if (!(value instanceof Viewable target)) {
                    return new Decision(Kind.LEAF, at, field, Representation.TEXT, value,
                            null, false, 0, null);
                }
                // A field declared against a polymorphic base (including Viewable)
                // carries the stable @view:display alias. Bind that alias only now,
                // when the referenced value supplies its actual schema. This is the
                // same preparation every nested Card performs, but the decision needs
                // the caption before it knows whether there is a body to open.
                ViewConfig targetConfig = ViewConfigDesugar.preparedView(
                        field.child(), shapes.apply(target));
                Level object = level(target, targetConfig);
                // Rule 7: a reference to a top-level card navigates. A collection
                // member keeps its projection when it has details to display.
                if (target.navigationOnly() || representation == Representation.REFERENCE && topLevel.test(target)
                        && (!member || field.field().annotatedReference() && !object.hasBody())) {
                    return new Decision(Kind.NAVIGATION, at, field, representation, value,
                            object, false, 0, null);
                }
                // Rule 8: an object already on the current path is not rendered again.
                if (ancestors.contains(target)) {
                    return new Decision(Kind.BACK_REFERENCE, at, field, representation,
                            value, object, false, 0, null);
                }
                // An object with nothing ticked below its caption is a value: there is
                // nothing to fold, so it is not a disclosure question.
                boolean open = !object.hasBody() || disclosure.isExpanded(target,
                        Disclosure.initiallyOpen(target, member, hasKeyCaption || object.caption() != null)
                                || !member && opensWithOwner(field, at.path(), value));
                return new Decision(Kind.OBJECT, at, field, representation, value,
                        object, open, 0, null);
            }
            default -> {
                return new Decision(Kind.LEAF, at, field, representation, value,
                        null, false, 0, null);
            }
        }
    }

    public boolean opensWithOwner(ObjectPlan.FieldPlan field, FieldPath path, Object value) {
        return disclosure.opensWithOwner(path)
                || !(value instanceof Map<?, ?>) && field.field().opensWithOwner();
    }

    private static Decision skip(RenderSink.Occurrence at, ObjectPlan.FieldPlan field,
                                 RenderSink.SkipReason reason) {
        return new Decision(Kind.SKIP, at, field, null, null, null, false, 0, reason);
    }

    /**
     * Every occurrence below {@code level} that can be opened — nested objects with
     * something under their caption, non-empty collections and their object members —
     * whether or not it is open now, at most {@code limit} of them. "Expand all below"
     * and "Collapse all below" act on exactly these (#398). Navigation to another card
     * and an object already on the path are not below: the walk stops there, as the
     * renderers do.
     */
    public List<Object> openableBelow(Level level, int limit) {
        List<Object> out = new ArrayList<>();
        Set<Viewable> ancestors = Collections.newSetFromMap(new IdentityHashMap<>());
        ancestors.add(level.target());
        collectOpenable(level, RenderSink.Occurrence.root(), ancestors, out, limit);
        return out;
    }

    private void collectOpenable(Level level, RenderSink.Occurrence owner,
                                 Set<Viewable> ancestors, List<Object> out, int limit) {
        for (Decision decision : fields(level, owner, ancestors)) {
            if (out.size() >= limit) return;
            if (decision.kind() == Kind.OBJECT) {
                openableObject(decision, true, ancestors, out, limit);
            } else if (decision.kind() == Kind.LEAF && decision.value() instanceof DisclosureValue expandable) {
                out.add(expandable.disclosureKey());
            } else if (decision.kind() == Kind.COLLECTION && decision.size() > 0) {
                if (!decision.singleMemberInline()) out.add(decision.value());
                if (decision.value() instanceof Map<?, ?> map && !decision.field().field().mapKeyType().isBlank()) {
                    for (var entry : mapRows(decision, map, ancestors)) {
                        if (out.size() >= limit) return;
                        if (entry.details().kind() == Kind.OBJECT) {
                            openableObject(entry.details(), entry.key() != null, ancestors, out, limit);
                        }
                    }
                    continue;
                }
                boolean hasFieldLabel = decision.singleMemberInline();
                int index = 0;
                for (Object item : members(decision.value())) {
                    if (out.size() >= limit) return;
                    Decision member = member(decision.field(), item,
                            decision.at().member(index++), ancestors);
                    if (member.kind() == Kind.OBJECT) {
                        openableObject(member, hasFieldLabel, ancestors, out, limit);
                    }
                }
            }
        }
    }

    private void openableObject(Decision decision, boolean hasFieldLabel, Set<Viewable> ancestors,
                                List<Object> out, int limit) {
        Level object = decision.object();
        if (!object.hasBody()) return;
        if (hasFieldLabel || object.caption() != null) out.add(object.target());
        ancestors.add(object.target());
        collectOpenable(object, decision.at(), ancestors, out, limit);
        ancestors.remove(object.target());
    }

    // --- the walk over these decisions, for sinks without their own component tree ---

    /** Renders {@code root} as a top-level card under its literal {@code config}. */
    public void render(Viewable root, ViewConfig config, RenderSink sink) {
        Set<Viewable> ancestors = Collections.newSetFromMap(new IdentityHashMap<>());
        RenderSink.Occurrence at = RenderSink.Occurrence.root();
        Level level = level(root, config);
        boolean open = rootOpen(level);
        RenderSink.ObjectOccurrence occurrence = objectOccurrence(
                at, null, Representation.OBJECT, level, open);
        sink.beginObject(occurrence);
        if (open) {
            ancestors.add(root);
            walk(level, at, sink, ancestors);
        } else {
            sink.defer(at, RenderSink.DeferReason.COLLAPSED);
        }
        sink.endObject(occurrence);
    }

    private void walk(Level level, RenderSink.Occurrence owner, RenderSink sink,
                      Set<Viewable> ancestors) {
        Walk walk = new Walk(sink, ancestors);
        for (Decision decision : fields(level, owner, ancestors)) {
            walk.renderDecision(decision, null);
        }
    }

    /** The walk for a sink without its own component tree: the same exhaustive
     * dispatch Card and the web sink use, turning each decision into sink calls and
     * descending into open objects and collections. */
    private final class Walk implements DecisionRenderer<Void, Void> {
        private final RenderSink sink;
        private final Set<Viewable> ancestors;

        Walk(RenderSink sink, Set<Viewable> ancestors) {
            this.sink = sink;
            this.ancestors = ancestors;
        }

        @Override public Void skip(Decision decision, Void unused) {
            sink.skip(decision);
            return null;
        }

        @Override public Void leaf(Decision decision, Void unused) {
            sink.leaf(decision);
            return null;
        }

        @Override public Void navigation(Decision decision, Void unused) {
            sink.navigation(decision);
            return null;
        }

        @Override public Void backReference(Decision decision, Void unused) {
            sink.backReference(decision);
            return null;
        }

        @Override public Void object(Decision decision, Void unused) {
            Level object = decision.object();
            RenderSink.ObjectOccurrence occurrence = objectOccurrence(
                    decision.at(), decision.field(), decision.representation(), object,
                    decision.open());
            sink.beginObject(occurrence);
            if (decision.open()) {
                ancestors.add(object.target());
                walk(object, decision.at(), sink, ancestors);
                ancestors.remove(object.target());
            } else {
                sink.defer(decision.at(), RenderSink.DeferReason.COLLAPSED);
            }
            sink.endObject(occurrence);
            return null;
        }

        @Override public Void collection(Decision decision, Void unused) {
            if (decision.singleMemberInline()) {
                renderDecision(member(decision.field(), ValueShape.members(decision.value()).iterator().next(),
                        decision.at().member(0), ancestors), null);
                return null;
            }
            sink.beginCollection(decision);
            if (decision.open()) {
                if (decision.value() instanceof Map<?, ?> map && !decision.field().field().mapKeyType().isBlank()) {
                    for (var entry : mapRows(decision, map, ancestors)) {
                        if (entry.key() != null) {
                            var key = entry.keyField();
                            renderDecision(new Decision(Kind.LEAF, entry.details().at().field(key.name(), key.label()),
                                    null, Representation.TEXT, entry.key().getDisplayName(), null, false, 0, null), null);
                        }
                        renderDecision(entry.details(), null);
                    }
                } else {
                    int index = 0;
                    for (Object item : ValueShape.members(decision.value())) {
                        renderDecision(member(decision.field(), item,
                                decision.at().member(index++), ancestors), null);
                    }
                }
            } else if (decision.size() > 0) {
                sink.defer(decision.at(), RenderSink.DeferReason.COLLAPSED);
            }
            sink.endCollection(decision);
            return null;
        }
    }

    private static RenderSink.ObjectOccurrence objectOccurrence(
            RenderSink.Occurrence at, ObjectPlan.FieldPlan field,
            Representation representation, Level level, boolean open) {
        return new RenderSink.ObjectOccurrence(
                at, field, representation, level, level.captionAt(at), open);
    }

    /** The members of a collection value, for a sink that lays them out itself. */
    public static Collection<?> members(Object collection) {
        return ValueShape.members(collection);
    }
}

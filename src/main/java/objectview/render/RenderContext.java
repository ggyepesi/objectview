package objectview.render;

import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldRole;
import objectview.field.ResolvedFieldPath;
import objectview.field.FieldSchema;
import objectview.group.ViewableGroup;
import objectview.plan.Disclosure;
import objectview.plan.ObjectPlan;
import objectview.plan.RenderExecutor;
import objectview.utils.swing.SwingWindowActivation;
import objectview.virtual.VirtualizedCardList;
import objectview.viewconfig.ViewConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import javax.swing.border.Border;
import java.awt.*;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class RenderContext {

    private static final Logger log = LoggerFactory.getLogger(RenderContext.class);

    private final Set<Object> topLevel =
            Collections.newSetFromMap(new IdentityHashMap<>());

    // A reference value need not be the same Java object as the top-level instance
    // produced for it. Resolve only by Viewable's complete identity: the identifier
    // alone is ambiguous when several logical types deliberately share a QID.
    record ViewableIdentity(String type, String identifier) { }
    private final Map<ViewableIdentity, Object> topLevelByIdentity =
            new LinkedHashMap<>();

    private final Map<Object, JComponent> topLevelComponents =
            new IdentityHashMap<>();

    // A top-level card may live behind a tab. Reveal its owning container before
    // resolving/scrolling the virtualized card; otherwise navigation succeeds in an
    // invisible component and appears to do nothing.
    private static final class TopLevelReveal {
        private Runnable presenter;
        private Runnable enclosing;

        void reveal() {
            if (enclosing != null) enclosing.run();
            if (presenter != null) presenter.run();
        }
    }

    private final Map<Object, TopLevelReveal> topLevelRevealers = new IdentityHashMap<>();

    /** Registers the first presenter and returns the action that detaches it. */
    public Runnable registerTopLevelRevealer(Object object, Runnable revealer) {
        if (object == null || revealer == null) return () -> {};
        Object key = revealKey(object);
        TopLevelReveal route = topLevelRevealers.computeIfAbsent(key, ignored -> new TopLevelReveal());
        if (route.presenter != null) return () -> {};
        route.presenter = revealer;
        return () -> {
            if (route.presenter != revealer) return;
            route.presenter = null;
            if (route.enclosing == null) topLevelRevealers.remove(key, route);
        };
    }

    /** An enclosing container reveals itself before the target's existing presenter. */
    public void prependTopLevelRevealer(Object object, Runnable revealer) {
        if (object == null || revealer == null) return;
        TopLevelReveal route = topLevelRevealers.computeIfAbsent(
                revealKey(object), ignored -> new TopLevelReveal());
        Runnable inner = route.enclosing;
        route.enclosing = inner == null ? revealer : () -> {
            revealer.run();
            inner.run();
        };
    }

    private Object revealKey(Object object) {
        Object target = canonicalTopLevel(object);
        return target == null ? object : target;
    }

    // When the view is virtualized, a top-level target may not have a live card
    // (it's off-screen). A resolver builds + positions it on demand so navigation
    // (focusTopLevel) can still scroll to it. There is one resolver PER virtualized
    // section (a MultiView shares one context across several sections), so
    // focusTopLevel tries each until one owns the target.
    private final java.util.List<java.util.function.Function<Object, JComponent>>
            topLevelResolvers = new java.util.ArrayList<>();

    public void addTopLevelResolver(
            java.util.function.Function<Object, JComponent> resolver) {
        if (resolver != null) {
            topLevelResolvers.add(resolver);
        }
    }

    /** Detaches one virtualized section when that section is rebuilt or discarded. */
    public void removeTopLevelResolver(
            java.util.function.Function<Object, JComponent> resolver) {
        topLevelResolvers.remove(resolver);
    }

    private JComponent resolveTopLevel(Object object) {
        for (java.util.function.Function<Object, JComponent> resolver
                : topLevelResolvers) {
            JComponent c = resolver.apply(object);
            if (c != null) {
                return c;
            }
        }
        return null;
    }

    /**
     * Top-level presentation belongs to the logical domain type, not to an object
     * instance or its Java carrier class. Dynamic Person, Position and OfficeHolding
     * values may share one adapter class, while 177,000 values of one logical type
     * must not carry 177,000 copies of the same configuration. Nested occurrences do
     * not consult this registry: their owning field passes its exact child config.
     */

    // Optional domain schema resolver. Cards ask this for every object (including
    // nested references), so a typed object and its saved dynamic counterpart use
    // identical field metadata.
    private java.util.function.Function<Viewable, FieldSchema>
            fieldSchemaResolver = ignored -> null;

    public void setFieldSchemaResolver(
            java.util.function.Function<Viewable, FieldSchema> resolver) {
        fieldSchemaResolver = resolver == null ? ignored -> null : resolver;
    }

    // The schema of a declared type, by name: what a nested field's target type is.
    // An object's own schema comes from fieldSchemaResolver (its most specific class);
    // the types its fields lead to are looked up here, never read off their values.
    private java.util.function.Function<String, FieldSchema>
            typeSchemaResolver = ignored -> null;

    public void setTypeSchemaResolver(
            java.util.function.Function<String, FieldSchema> resolver) {
        typeSchemaResolver = resolver == null ? ignored -> null : resolver;
    }

    /** One domain schema for both questions: an object's schema is its type's. */
    public void setSchemas(java.util.function.Function<String, FieldSchema> byType) {
        setTypeSchemaResolver(byType);
        setFieldSchemaResolver(byType == null ? null : value -> byType.apply(value.typeName()));
    }

    public FieldSchema typeSchema(String typeName) {
        return typeName == null ? null : typeSchemaResolver.apply(typeName);
    }

    /** The shape a config of {@code value} is rewritten against: its schema and the
     * schemas of the types its fields lead to, never its values. */
    public objectview.plan.TypeShape shape(Viewable value) {
        return objectview.plan.TypeShape.of(value, fieldSchema(value), this::typeSchema);
    }

    /** The section's declared type describes its root card. Nested targets keep their own types. */
    public objectview.plan.TypeShape shape(Viewable value, String sectionType) {
        return typeSchema(sectionType) == null ? shape(value)
                : objectview.plan.TypeShape.ofType(sectionType, this::typeSchema);
    }

    private objectview.plan.RenderExecutor executor;

    /**
     * The rendering decisions for this context: its schemas, its top-level cards and
     * the reader's open/folded choices. One executor, and so one plan cache, per
     * context.
     */
    public objectview.plan.RenderExecutor executor() {
        if (executor == null) {
            executor = new objectview.plan.RenderExecutor(
                    new objectview.plan.PlanResolver(),
                    this::fieldSchema,
                    this::isTopLevel,
                    new objectview.plan.Disclosure() {
                        @Override public boolean isExpanded(Object key, boolean initiallyOpen) {
                            return key instanceof Collection<?> || key instanceof Map<?, ?>
                                    ? isCollectionExpanded(key, initiallyOpen)
                                    : RenderContext.this.isExpanded(key, initiallyOpen);
                        }

                        @Override public boolean opensWithOwner(FieldPath path) {
                            return opensWithOwner.contains(path);
                        }

                        @Override public boolean rootsFoldable() {
                            return collapsibleCards;
                        }

                        @Override public boolean rootsStartFolded() {
                            return rootsStartFolded;
                        }
                    },
                    this::valueLink,
                    this::shape,
                    this::showsFieldRole);
        }
        return executor;
    }

    public FieldSchema fieldSchema(Viewable viewable) {
        // A group adapter publishes its own fields, including configured producer fields.
        // The schema of the entity it represents must not replace the group's field shape.
        return viewable == null || viewable instanceof ViewableGroup<?> ? null
                : fieldSchemaResolver.apply(viewable);
    }

    // Optional per-card header decoration (e.g. an identity chip). Source-agnostic: the card
    // places whatever component the caller returns for a viewable in the header's trailing
    // slot and never interprets it, so identity/provenance presentation stays outside the
    // renderer. A null result means no decoration for that card.
    private java.util.function.Function<Viewable, javax.swing.JComponent>
            cardDecorator = ignored -> null;

    public void setCardDecorator(
            java.util.function.Function<Viewable, javax.swing.JComponent> decorator) {
        cardDecorator = decorator == null ? ignored -> null : decorator;
    }

    public javax.swing.JComponent cardDecoration(Viewable viewable) {
        return viewable == null ? null : cardDecorator.apply(viewable);
    }

    @FunctionalInterface
    public interface CollectionPreview {
        JComponent create(Viewable owner, ObjectPlan.FieldPlan field, Collection<?> members);
    }

    private CollectionPreview collectionPreview = (owner, field, members) -> null;

    /** Optional card preview beside a collection's ordinary disclosure and members. */
    public void setCollectionPreview(CollectionPreview preview) {
        collectionPreview = preview == null ? (owner, field, members) -> null : preview;
    }

    JComponent collectionPreview(Viewable owner, ObjectPlan.FieldPlan field, Collection<?> members) {
        return collectionPreview.create(owner, field, members);
    }

    // A value the caller can turn into a URL. Declared links (@Link) are a property of
    // the FIELD; this is a property of the VALUE, for the case where what a string means
    // is only knowable outside this module — a Wikidata QID left where a name should be.
    // Null result = not a link, which is the answer for almost every value.
    private java.util.function.Function<Object, String> valueLinker = ignored -> null;

    public void setValueLinker(java.util.function.Function<Object, String> linker) {
        valueLinker = linker == null ? ignored -> null : linker;
    }

    /** The URL {@code value} stands for, or null. Never throws: a linker that fails on
     *  an unexpected value must not take the card down with it. */
    public String valueLink(Object value) {
        if (value == null) return null;
        try {
            String url = valueLinker.apply(value);
            return url == null || url.isBlank() ? null : url;
        } catch (RuntimeException broken) {
            return null;
        }
    }

    // Viewable references the user has opened/closed in place, keyed by identity so
    // the same target stays in sync wherever it appears in the card. Tri-state
    // (mirrors collectionExpanded): absent = use the caller's default, else the
    // explicit user choice — so a reference can render expanded-by-default (e.g. a
    // dynamic field that used to render always-inline) yet still be collapsible.
    private final Map<Object, Boolean> referenceExpanded =
            new IdentityHashMap<>();

    private static final class DisplayOptions {
        private boolean sourceFields = true;
        private boolean imageThumbnails;
        private final List<Runnable> listeners = new ArrayList<>();
    }

    private DisplayOptions displayOptions = new DisplayOptions();
    private VirtualizedCardList.CardWindowOpener cardWindowOpener;

    public void setCardWindowOpener(VirtualizedCardList.CardWindowOpener opener) {
        cardWindowOpener = opener;
    }

    VirtualizedCardList.CardWindowOpener cardWindowOpener() {
        return cardWindowOpener;
    }

    public boolean showsFieldRole(FieldRole role) {
        return displayOptions.sourceFields || role != FieldRole.PROVENANCE;
    }

    public void showSourceFields(boolean visible) {
        if (displayOptions.sourceFields == visible) return;
        displayOptions.sourceFields = visible;
        List.copyOf(displayOptions.listeners).forEach(Runnable::run);
    }

    public boolean showsImageThumbnails() { return displayOptions.imageThumbnails; }

    public void showImageThumbnails(boolean thumbnails) {
        if (displayOptions.imageThumbnails == thumbnails) return;
        displayOptions.imageThumbnails = thumbnails;
        List.copyOf(displayOptions.listeners).forEach(Runnable::run);
    }

    public Runnable onDisplayOptionsChanged(Runnable listener) {
        var listeners = displayOptions.listeners;
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private Boolean defaultEmptyFieldsVisible;
    private final List<java.util.function.Consumer<Boolean>> emptyFieldViews = new ArrayList<>();

    /** The last shared choice, also used by views created after the click. */
    public Boolean defaultEmptyFieldsVisible() { return defaultEmptyFieldsVisible; }

    /** Applies the choice to every view in this host, including currently hidden ones. */
    public void showEmptyFields(boolean visible) {
        defaultEmptyFieldsVisible = visible;
        List.copyOf(emptyFieldViews).forEach(view -> view.accept(visible));
    }

    public Runnable onEmptyFieldsChanged(java.util.function.Consumer<Boolean> view) {
        emptyFieldViews.add(view);
        return () -> emptyFieldViews.remove(view);
    }

    private final NavigationHistory localHistory = new NavigationHistory();

    /** A window can share one stack across its render contexts. */
    public static final class NavigationHistory {
        private final java.util.Deque<ReturnPoint> backStack = new java.util.ArrayDeque<>();
        private final Action backAction = new AbstractAction("← Back") {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) { back(); }
        };

        public NavigationHistory() { refresh(); }

        public void clear() {
            backStack.clear();
            refresh();
        }

        public void refresh() {
            ReturnPoint mark = backStack.peek();
            backAction.putValue(Action.NAME, mark == null ? "← Back" : mark.caption());
            backAction.setEnabled(mark != null);
        }

        private void push(ReturnPoint mark) {
            backStack.push(mark);
            refresh();
        }

        private boolean back() {
            while (!backStack.isEmpty()) {
                if (backStack.pop().restore()) {
                    refresh();
                    return true;
                }
            }
            refresh();
            return false;
        }
    }

    public interface ReturnPoint {
        boolean restore();
        String caption();
    }

    private record TabLocation(JTabbedPane tabs, Component page) {
        private static List<TabLocation> enclosingTabs(Component component) {
            List<TabLocation> locations = new ArrayList<>();
            for (Component child = component; child.getParent() != null; child = child.getParent()) {
                if (child.getParent() instanceof JTabbedPane pane && pane.indexOfComponent(child) >= 0) {
                    locations.add(new TabLocation(pane, child));
                }
            }
            Collections.reverse(locations);
            return locations;
        }

        private void reveal() {
            int index = tabs.indexOfComponent(page);
            if (index < 0) return;
            tabs.setSelectedIndex(index);
            if (tabs.getTabLayoutPolicy() != JTabbedPane.SCROLL_TAB_LAYOUT) return;
            // Selecting the current tab emits no selection event. Its label may
            // still be out of view after scrolling the tab strip by hand.
            Rectangle bounds = tabs.getBoundsAt(index);
            if (bounds == null) return;
            for (Component child : tabs.getComponents()) {
                if (child instanceof JViewport strip && tabs.indexOfComponent(strip) < 0) {
                    strip.scrollRectToVisible(SwingUtilities.convertRectangle(tabs, bounds, strip));
                    return;
                }
            }
        }
    }

    /** Captures the originating card and viewport, with an optional lookup for a rebuilt instance view. */
    public static ReturnPoint captureReturnPoint(Component origin, Supplier<RenderContext> currentContext) {
        if (origin == null) return null;
        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, origin);
        Component anchor = viewport == null ? origin : viewport;
        Point position = viewport == null ? null : viewport.getViewPosition();
        SourceCard source = SourceCard.capture(origin, viewport, position);
        return new NavMark(origin, viewport, position, rootOf(anchor), TabLocation.enclosingTabs(anchor),
                source, currentContext);
    }

    private static Component rootOf(Component component) {
        while (component.getParent() != null) component = component.getParent();
        return component;
    }

    private record SourceCard(Viewable instance, String sectionType, Point scroll) {
        private static SourceCard capture(Component origin, JViewport viewport, Point position) {
            Component card = null;
            RenderedInstanceHost rendered = null;
            for (Component component = origin; component != null && component != viewport;
                    component = component.getParent()) {
                if (component instanceof RenderedInstanceHost host) {
                    card = component;
                    rendered = host;
                }
            }
            if (rendered == null || rendered.renderedInstance() == null) return null;
            var scroll = position == null ? null : new Point(position.x,
                    position.y - SwingUtilities.convertPoint(card, 0, 0, viewport.getView()).y);
            return new SourceCard(rendered.renderedInstance(), rendered.renderedSectionType(), scroll);
        }
    }

    private record NavMark(Component origin, JViewport viewport, Point position, Component originalRoot,
                           List<TabLocation> tabs, SourceCard source, Supplier<RenderContext> currentContext)
            implements ReturnPoint {
        private Component anchor() { return viewport == null ? origin : viewport; }

        private boolean live() {
            if (viewport != null && viewport.getView() == null) return false;
            var window = SwingUtilities.getWindowAncestor(anchor());
            return window == null ? rootOf(anchor()) == originalRoot : window.isDisplayable();
        }

        // A section can move into another tab or window while keeping its viewport.
        private List<TabLocation> returnTabs() {
            return live() ? TabLocation.enclosingTabs(anchor()) : tabs;
        }

        @Override public boolean restore() {
            if (!live()) {
                RenderContext current = source == null || currentContext == null ? null : currentContext.get();
                return current != null && current.focus(source.instance(), source.sectionType(), null, source.scroll());
            }
            List<TabLocation> location = returnTabs();
            if (viewport == null && location.isEmpty() && !origin.isShowing()) return false;
            location.forEach(TabLocation::reveal);
            if (viewport != null && !restoreVirtualCard()) viewport.setViewPosition(position);
            activateHost(anchor());
            if (origin.isShowing()) origin.requestFocusInWindow();
            return true;
        }

        private boolean restoreVirtualCard() {
            return source != null && viewport.getView() instanceof VirtualizedCardList list
                    && list.navigateTo(source.instance(), source.scroll()) != null;
        }

        @Override public String caption() {
            for (TabLocation tab : returnTabs()) {
                if (tab.tabs().getSelectedComponent() == tab.page()) continue;
                int index = tab.tabs().indexOfComponent(tab.page());
                if (index >= 0) return "← Back to " + tab.tabs().getTitleAt(index);
            }
            return "← Back";
        }
    }

    /** The same action is presented by an ordinary search panel or its coordinated host. */
    public Action backAction() { return navigationHistory().backAction; }

    private NavigationHistory navigationHistory() {
        var shared = referenceOpener == null ? null : referenceOpener.navigationHistory();
        return shared == null ? localHistory : shared;
    }

    public void clearBack() { navigationHistory().clear(); }

    public void updateBack() { navigationHistory().refresh(); }

    /** Restores the tab and scroll position before the last reference jump. */
    public boolean back() { return navigationHistory().back(); }

    public boolean isExpanded(Object target) {
        return isExpanded(target, false);
    }

    /** Expand state layered over a caller-supplied default (absent entry = use the
     *  default), so a reference can be expanded-by-default yet still be collapsible —
     *  the reference counterpart of {@link #isCollectionExpanded}. */
    public boolean isExpanded(Object target, boolean defaultExpanded) {
        if (target == null) {
            return false;
        }
        Boolean v = referenceExpanded.get(target);
        if (v != null) {
            return v;
        }
        return defaultExpanded;
    }

    // Collection/map collapse state, keyed by the collection's identity. Unlike
    // reference chips (default collapsed), a collection's default depends on its
    // size (small lists stay open), so this is an explicit override layered over
    // a caller-supplied default rather than plain set membership.
    private final Map<Object, Boolean> collectionExpanded =
            new IdentityHashMap<>();

    public boolean isCollectionExpanded(Object key, boolean defaultExpanded) {
        if (key == null) {
            return defaultExpanded;
        }
        Boolean v = collectionExpanded.get(key);
        if (v != null) {
            return v;
        }
        return defaultExpanded;
    }

    /** Flips a collection's expand state (seeding from {@code defaultExpanded}
     *  the first time it is toggled). */
    public void toggleCollectionExpanded(Object key, boolean defaultExpanded) {
        if (key == null) {
            return;
        }
        collectionExpanded.put(key, !isCollectionExpanded(key, defaultExpanded));
    }

    /** Forces a collection's expand state (used by search to reveal a match
     *  hidden inside a collapsed list). */
    public void setCollectionExpanded(Object key, boolean expanded) {
        if (key != null) {
            collectionExpanded.put(key, expanded);
        }
    }

    /**
     * Reveals every collection/map and nested reference on a semantic field
     * path, using the identities from the original object graph. Cards and
     * tables call this same operation; a flattened search value is never used
     * as an expansion key.
     *
     * @return true when any effective expansion state changed
     */
    public boolean revealPath(Viewable root, FieldPath path) {
        if (root == null || path == null || path.isRoot()) return false;
        ResolvedFieldPath resolved = ResolvedFieldPath.resolve(
                root, path, this::fieldSchema);
        boolean changed = false;
        for (Viewable nested : resolved.nestedViewables()) {
            // A nested structural/inline value may ALSO have a top-level card in a
            // MultiView (owned Name is the canonical case). It still has to expand so
            // the matched leaf exists for field highlighting. Ordinary top-level
            // references ignore this flag and remain navigation links, so recording
            // the state for every nested value is safe and removes the ambiguity here.
            changed |= setExpanded(nested, true);
        }
        for (Object container : resolved.containers()) {
            if (Disclosure.singleMemberInline(container, RenderExecutor.members(container).size())) continue;
            if (!isCollectionExpanded(container, false)) {
                setCollectionExpanded(container, true);
                changed = true;
            }
        }
        return changed;
    }

    /** Flips the in-place expand state relative to a default-collapsed reference;
     *  returns the new state. (A default-expanded reference flips via {@link
     *  #setExpanded} from the row's known state, so it needs no default here.) */
    public boolean toggleExpanded(Object target) {
        if (target == null) {
            return false;
        }
        boolean next = !isExpanded(target, false);
        referenceExpanded.put(target, next);
        return next;
    }

    /** Forces the in-place expand state — used by a chip's toggle (flipping from its
     *  own effective state) and by search to reveal a match hidden inside a collapsed
     *  reference. Returns true if it changed. */
    public boolean setExpanded(Object target, boolean exp) {
        if (target == null) {
            return false;
        }
        Boolean prev = referenceExpanded.put(target, exp);
        return prev == null || prev != exp;
    }

    // When true, single-clicking a reference to an object that is top-level
    // in this context navigates (scrolls to + flashes) its existing card
    // instead of opening a new detail frame. Shared across the views that
    // use this context, which is what makes cross-view navigation work.
    private boolean inPlaceNavigation = false;
    // Optional host meaning for activating a top-level card. When present, a
    // double-click is navigation/action rather than generic detail inspection.
    private final java.util.List<ActivationRegistration> activationHandlers =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    private record ActivationRegistration(
            java.util.Set<Viewable> members,
            java.util.function.Consumer<Viewable> handler) {
        boolean owns(Viewable value) { return members.contains(value); }
    }

    public RenderContext() { }

    public boolean inPlaceNavigation() {
        return inPlaceNavigation;
    }

    public void setInPlaceNavigation(boolean inPlaceNavigation) {
        this.inPlaceNavigation = inPlaceNavigation;
    }

    /** Register a host action for one view's top-level members. The returned remover
     *  belongs to that view's disposal lifecycle. Identity membership prevents a
     *  shared context from activating an unrelated sibling view. */
    public Runnable addActivationHandler(
            java.util.Collection<? extends Viewable> members,
            java.util.function.Consumer<Viewable> handler) {
        if (handler == null) return () -> { };
        java.util.Set<Viewable> owned = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        if (members != null) owned.addAll(members);
        ActivationRegistration registration =
                new ActivationRegistration(owned, handler);
        activationHandlers.add(registration);
        return () -> activationHandlers.remove(registration);
    }

    public boolean canActivate(Viewable viewable) {
        return viewable != null && activationHandlers.stream()
                .anyMatch(handler -> handler.owns(viewable));
    }

    public boolean activate(Viewable viewable) {
        if (viewable == null) return false;
        boolean handled = false;
        for (ActivationRegistration registration : activationHandlers) {
            if (registration.owns(viewable)) {
                registration.handler().accept(viewable);
                handled = true;
            }
        }
        return handled;
    }

    public RenderContext(Collection<? extends Viewable> viewables) {
        this();
        addTopLevels(viewables);
    }

    public void addTopLevel(Object object) {
        if (object != null) {
            topLevel.add(object);
            ViewableIdentity identity = identityOf(object);
            if (identity != null) topLevelByIdentity.putIfAbsent(identity, object);
        }
    }

    public void addTopLevels(Collection<? extends Viewable> viewables) {
        if (viewables != null) {
            viewables.forEach(this::addTopLevel);
        }
    }

    /** Replaces the loaded targets, not merely the subset currently on screen. */
    public void setTopLevels(Collection<? extends Viewable> viewables) {
        topLevel.clear();
        topLevelByIdentity.clear();
        topLevelComponents.clear();
        addTopLevels(viewables);
        executor = null;
    }

    public boolean isTopLevel(Object object) {
        return canonicalTopLevel(object) != null
                || enclosingNavigation != null && enclosingNavigation.isTopLevel(object);
    }

    public void registerTopLevel(Object object, JComponent component) {
        if (object == null || component == null) {
            return;
        }

        addTopLevel(object);
        topLevelComponents.put(object, component);
    }

    private Object canonicalTopLevel(Object object) {
        if (object == null) return null;
        if (topLevel.contains(object)) return object;
        ViewableIdentity identity = identityOf(object);
        return identity == null ? null : topLevelByIdentity.get(identity);
    }

    static ViewableIdentity identityOf(Object object) {
        if (!(object instanceof Viewable viewable)) return null;
        String type = viewable.identityTypeName();
        String identifier = viewable.getIdentifier();
        if (type == null || type.isBlank()
                || identifier == null || identifier.isBlank()) return null;
        return new ViewableIdentity(type, identifier);
    }

    private static final boolean NAV_DEBUG = Boolean.getBoolean("quiz.nav.debug");

    public boolean focusTopLevel(Object object) {
        return focusTopLevel(object, null);
    }

    @FunctionalInterface
    public interface ReferenceOpener {
        /** Returns whether the host handles the link. Report a missing target on the EDT. */
        boolean open(Viewable target, Component origin, Runnable unavailable);

        /** The history shared by the views this opener can navigate between. */
        default NavigationHistory navigationHistory() { return null; }

        /** Captures where navigation started, even when opening the target is asynchronous. */
        default ReturnPoint captureReturnPoint(Component origin) {
            return RenderContext.captureReturnPoint(origin, null);
        }

        /** Whether the host already knows this link has a target. A link it knows has
         *  none renders as text from the start rather than after a click. */
        default boolean available(Viewable target) { return true; }

        /** The caption of the loaded card this link opens, if known. */
        default String caption(Viewable target) { return null; }
    }

    private ReferenceOpener referenceOpener;
    private final Set<ViewableIdentity> unavailableReferences = new java.util.HashSet<>();

    public void setReferenceOpener(ReferenceOpener opener) {
        referenceOpener = opener;
    }

    Object referenceCaption(Viewable target, Object fallback) {
        if (target == null || !target.navigationOnly() || referenceOpener == null) return fallback;
        String caption = referenceOpener.caption(target);
        return caption == null || caption.isBlank() ? fallback : caption;
    }

    boolean referenceUnavailable(Viewable target) {
        if (target == null) return false;
        return unavailableReferences.contains(identityOf(target))
                || target.navigationOnly() && referenceOpener != null && !referenceOpener.available(target);
    }

    boolean openReference(Viewable target, Component origin) {
        if (target == null || !target.navigationOnly() || referenceOpener == null) return false;
        if (referenceUnavailable(target)) {
            RenderRefreshHost.refreshAncestor(origin);
            return true;
        }
        return referenceOpener.open(target, origin, () -> {
            unavailableReferences.add(identityOf(target));
            RenderRefreshHost.refreshAncestor(origin);
        });
    }

    /** The link component identifies where the reader can return after navigation. */
    public boolean focusTopLevel(Object object, Component origin) {
        return focusWithReturn(object, captureReturnPoint(origin));
    }

    private ReturnPoint captureReturnPoint(Component origin) {
        return referenceOpener == null ? captureReturnPoint(origin, null)
                : referenceOpener.captureReturnPoint(origin);
    }

    private java.util.function.BiFunction<Viewable, String, JComponent> sectionResolver;

    public void setSectionResolver(java.util.function.BiFunction<Viewable, String, JComponent> resolver) {
        sectionResolver = resolver;
    }

    boolean focusTopLevel(Object object, String targetType, Component origin) {
        if (enclosingNavigation == null && (sectionResolver == null || targetType == null)) {
            return focusTopLevel(object, origin);
        }
        return focus(object, targetType, captureReturnPoint(origin), null);
    }

    /** One ordinary Back entry whose preferred origin is a live full-text reader. */
    boolean focusFromReader(Viewable target, Component reader, Viewable story,
            java.util.function.BooleanSupplier readerOpen, Runnable raiseReader) {
        ReturnPoint mark = captureReturnPoint(reader);
        return focusWithReturn(target, new ReturnPoint() {
            @Override public boolean restore() {
                if (readerOpen.getAsBoolean() && mark != null && mark.restore()) {
                    raiseReader.run();
                    return true;
                }
                // Resolve the story again by identity: its original card may have been recycled.
                return focusTopLevel(story);
            }

            @Override public String caption() {
                if (readerOpen.getAsBoolean()) return "← Back to full text";
                String name = story == null ? null : story.getDisplayName();
                return name == null || name.isBlank() ? "← Back" : "← Back to " + name;
            }
        });
    }

    /** Follows a link with the origin already captured at the time of the click. */
    public boolean focusWithReturn(Object object, ReturnPoint mark) {
        return focus(object, null, mark, null);
    }

    private boolean focus(Object object, String targetType, ReturnPoint mark, Point scroll) {
        Object target = canonicalTopLevel(object);
        if (target == null) {
            return enclosingNavigation != null && enclosingNavigation.focus(object, targetType, mark, scroll);
        }
        JComponent fromMap = sectionResolver != null && targetType != null && target instanceof Viewable value
                ? sectionResolver.apply(value, targetType) : null;
        if (fromMap == null) {
            TopLevelReveal revealer = topLevelRevealers.get(target);
            if (revealer != null) revealer.reveal();
            fromMap = topLevelComponents.get(target);
        }
        JComponent component = fromMap;

        // A cached top-level component can be STALE: virtualization recycles
        // off-screen cards (their parent becomes null) but the map entry lingers.
        // Using it would leave component.getParent() == null, so navigateToTop is
        // never reached and the click silently does nothing. Discard a detached
        // one and resolve the object fresh in its owning list (object-centric).
        if (component != null && component.getParent() == null) {
            component = null;
        }

        // Virtualized view: the target card isn't built (off-screen) — build +
        // position it on demand so we can scroll to it.
        if (component == null) {
            component = resolveTopLevel(target);
        }

        if (NAV_DEBUG) {
            log.debug("[nav] focusTopLevel object='"
                    + (target instanceof Viewable q ? q.getDisplayName() : target)
                    + "' fromMap=" + (fromMap != null)
                    + " resolved=" + (component != null)
                    + " parent=" + (component == null || component.getParent() == null
                            ? "-" : component.getParent().getClass().getSimpleName()));
        }

        if (component == null) {
            return false;
        }
        focusRenderedCard(component, target, mark, scroll);
        return true;
    }

    /** Follows a repeated object to its occurrence in the open card, even when
     * that occurrence has no separate top-level card. */
    void focusShownAncestor(Viewable target, Component origin) {
        for (Component ancestor = origin.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
            if (ancestor instanceof Card card && card.renderedInstance() == target) {
                focusRenderedCard(card, target, captureReturnPoint(origin), null);
                return;
            }
        }
        focusTopLevel(target, origin);
    }

    private void focusRenderedCard(JComponent component, Object target, ReturnPoint mark, Point scroll) {
        // A newly visible tab can recycle an off-screen card on its first layout.
        // Remember the list before revealing the tab, then navigate by instance.
        Container originalParent = component.getParent();
        TabLocation.enclosingTabs(component).forEach(TabLocation::reveal);
        if (mark != null) navigationHistory().push(mark);

        Container parent = component.getParent();
        JViewport viewport = (JViewport)
                SwingUtilities.getAncestorOfClass(JViewport.class, component);

        if (originalParent instanceof VirtualizedCardList vcl
                && target instanceof Viewable q) {
            // Variable-height virtualization: the card's absolute offset shifts as
            // scrolling measures its neighbours, so delegate to a stabilizing scroll
            // (a plain setViewPosition lands a few cards off, intermittently).
            JComponent settled = scroll == null ? vcl.navigateToTop(q) : vcl.navigateTo(q, scroll);
            if (settled != null) {
                component = settled;
            }
        } else if (viewport != null && parent != null) {
            // Align the target card's TOP to the viewport top. Plain
            // scrollRectToVisible(card.getBounds()) lands mid-card for a card
            // taller than the viewport.
            Component view = viewport.getView();
            Point pt = SwingUtilities.convertPoint(
                    parent, component.getLocation(), view);
            int maxY = Math.max(0,
                    view.getHeight() - viewport.getExtentSize().height);
            int y = Math.max(0, Math.min(pt.y + (scroll == null ? 0 : scroll.y), maxY));
            int x = scroll == null ? viewport.getViewPosition().x : scroll.x;
            viewport.setViewPosition(new Point(x, y));
        } else if (parent instanceof JComponent jcParent) {
            jcParent.scrollRectToVisible(component.getBounds());
        } else {
            component.scrollRectToVisible(
                    new Rectangle(0, 0, component.getWidth(), component.getHeight()));
        }

        activateHost(component);
        flash(component);
    }

    private static void activateHost(Component component) {
        Window window = SwingUtilities.getWindowAncestor(component);
        if (window != null && window.isDisplayable() && (!window.isShowing() || !window.isActive())) {
            SwingWindowActivation.showAndFocus(window);
        }
    }

    private void flash(JComponent component) {
        Border old = component.getBorder();

        component.setBorder(
                BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(Color.ORANGE, 4, true),
                        old));

        Timer timer = new Timer(900, e -> {
            component.setBorder(old);
            component.repaint();
        });

        timer.setRepeats(false);
        timer.start();
    }

    // -------- Collapsible root cards (birdseye browse) --------
    // When on, each root card renders collapsed (name + a toggle triangle) and
    // expands on demand — a birdseye list you drill into at will. The per-card
    // open state is keyed by identity so it survives virtualized rebuilds. A
    // toggle flips the state and asks the view (via a handler) to rebuild that
    // one card FRESH at its new size — never grown in place.
    private boolean collapsibleCards = false;
    // Whether a foldable root starts folded to its caption (#407).
    private boolean rootsStartFolded = false;
    private final List<Runnable> rootDefaultViews = new ArrayList<>();
    private final java.util.List<java.util.function.Consumer<Viewable>> cardToggleHandlers =
            new java.util.ArrayList<>();
    private final java.util.List<java.util.function.Consumer<Viewable>> cardResizeHandlers =
            new java.util.ArrayList<>();

    public boolean collapsibleCards() {
        return collapsibleCards;
    }

    /** The view's code-level choice: its roots fold, and start folded, or neither. A
     *  view with the search bar turns that into the reader's setting
     *  ({@link #setRootsStartFolded}); this is then only its default. */
    public void setCollapsibleCards(boolean collapsibleCards) {
        this.collapsibleCards = collapsibleCards;
        this.rootsStartFolded = collapsibleCards;
    }

    public boolean rootsStartFolded() {
        return rootsStartFolded;
    }

    /** Refresh a view whose member cards use the shared root default. */
    void onRootsStartFoldedChanged(Runnable refresh) {
        rootDefaultViews.add(refresh);
    }

    /** Every captioned root can fold; whether it starts folded is its own config's
     *  setting, with this context's as the default (#407). */
    public void makeRootsFoldable() {
        collapsibleCards = true;
    }

    /** Whether {@code card}, rendered under {@code config}, is open: the executor's one
     *  decision, which reads the card's own config before this context's default. */
    public boolean isCardOpen(Viewable card, ViewConfig config) {
        // Prepared exactly as the card prepares it, a missing config included.
        return card != null && executor().rootOpen(
                executor().level(card, Card.literal(card, config, this)));
    }

    /** Forgets the open/closed choices made by hand on {@code roots}, so a changed
     *  start setting visibly applies to each of them. Only these cards: a context may
     *  be shared by sections that keep their own setting. */
    public void forgetCardChoices(java.util.Collection<?> roots) {
        if (roots == null) return;
        for (Object root : roots) {
            if (root != null) referenceExpanded.remove(root);
        }
    }

    /**
     * The view-wide default (#407): every captioned root card can fold, and a card whose
     * own config does not say starts open or as captions only by this. Changing it
     * forgets every open/closed choice made by hand on the cards, root and nested, so it
     * visibly applies to every card. A group's details pane is the group tree's own
     * switch, not a card choice, so it stays as the reader left it.
     */
    public void setRootsStartFolded(boolean folded) {
        collapsibleCards = true;
        if (rootsStartFolded == folded) return;
        rootsStartFolded = folded;
        referenceExpanded.clear();
        collectionExpanded.clear();
        List.copyOf(rootDefaultViews).forEach(Runnable::run);
    }

    /** Whether {@code key}'s root card is open: the reader's choice, kept in the same
     *  store as every other occurrence's, over the view's start state. A captioned root
     *  is assumed; one without a caption is always shown open
     *  ({@link objectview.plan.RenderExecutor#rootOpen}). */
    public boolean isCardExpanded(Object key) {
        return key != null && (!collapsibleCards || isExpanded(key, !rootsStartFolded));
    }

    public void toggleCardExpanded(Object key) {
        if (key != null) setExpanded(key, !isCardExpanded(key));
    }

    /** Registers a handler (the view) that rebuilds a single card after its
     *  collapse/expand state changed. Additive so a shared context can drive
     *  several virtualized sections; each rebuilds only the card it owns. */
    public void addCardToggleHandler(java.util.function.Consumer<Viewable> handler) {
        if (handler != null) {
            cardToggleHandlers.add(handler);
        }
    }

    /** Detaches one virtualized section when that section is rebuilt or discarded. */
    public void removeCardToggleHandler(java.util.function.Consumer<Viewable> handler) {
        cardToggleHandlers.remove(handler);
    }

    public boolean notifyCardToggled(Viewable q) {
        if (cardToggleHandlers.isEmpty()) return false;
        for (java.util.function.Consumer<Viewable> handler : cardToggleHandlers) {
            handler.accept(q);
        }
        return true;
    }

    /** Registers a virtual owner that can remeasure a card changed in place. */
    public void addCardResizeHandler(java.util.function.Consumer<Viewable> handler) {
        if (handler != null) cardResizeHandlers.add(handler);
    }

    public void removeCardResizeHandler(java.util.function.Consumer<Viewable> handler) {
        cardResizeHandlers.remove(handler);
    }

    public void notifyCardResized(Viewable value) {
        for (java.util.function.Consumer<Viewable> handler : cardResizeHandlers) {
            handler.accept(value);
        }
    }

    // Field paths this view opens together with their owner (Disclosure.opensWithOwner).
    private final java.util.Set<FieldPath> opensWithOwner = new java.util.HashSet<>();

    /** The view's setting: occurrences at these config paths open with their owner. */
    public void setOpensWithOwner(java.util.Collection<FieldPath> paths) {
        opensWithOwner.clear();
        if (paths != null) opensWithOwner.addAll(paths);
    }

    /** Forgets the reader's (or a follower's) choice for {@code key}, so the occurrence
     *  takes the rule's initial state again. */
    public void clearChoice(Object key) {
        if (key == null) return;
        referenceExpanded.remove(key);
        collectionExpanded.remove(key);
    }

    // -------- Expand all below / Collapse all below (#398) --------
    // Explicit, verb-labelled commands on one node (directive 10). They write the same
    // per-occurrence choices a click writes, so a later click still opens or folds one
    // level, and nothing else (no panel-wide mode) decides what is open.

    /** The most occurrences one "Expand all below" opens. A broad graph reached through
     *  object fields could otherwise open thousands of nested cards from one click. */
    public static final int EXPAND_ALL_LIMIT = 2000;

    /** What one command did: how many occurrences it changed, and whether it stopped at
     *  {@link #EXPAND_ALL_LIMIT} with more still below. */
    public record DisclosureCommandResult(int occurrences, boolean limited) {}

    /** Opens {@code target} and every openable occurrence below it under {@code config}. */
    public DisclosureCommandResult expandAllBelow(Viewable target, ViewConfig config) {
        if (target == null) return new DisclosureCommandResult(0, false);
        java.util.List<Object> below = executor().openableBelow(
                executor().level(target, config), EXPAND_ALL_LIMIT + 1);
        boolean limited = below.size() > EXPAND_ALL_LIMIT;
        if (limited) below = below.subList(0, EXPAND_ALL_LIMIT);
        setExpanded(target, true);
        for (Object key : below) setDisclosureExpanded(key, true);
        return new DisclosureCommandResult(below.size() + 1, limited);
    }

    /** Folds every disclosure below {@code target} while keeping the target's own choice. */
    public DisclosureCommandResult collapseAllBelow(Viewable target, ViewConfig config) {
        if (target == null) return new DisclosureCommandResult(0, false);
        java.util.List<Object> below = executor().openableBelow(
                executor().level(target, config), Integer.MAX_VALUE);
        for (Object key : below) setDisclosureExpanded(key, false);
        return new DisclosureCommandResult(below.size(), false);
    }

    private void setDisclosureExpanded(Object key, boolean expanded) {
        if (key instanceof Collection<?> || key instanceof Map<?, ?>) {
            setCollectionExpanded(key, expanded);
        } else {
            setExpanded(key, expanded);
        }
    }

    // -------- Card selection --------
    // One selected object by default; callers can opt into ordinary modifier-key
    // multi-selection. Like the search
    // highlight, it's data-based (a rebuilt card re-reads isSelected), so it
    // survives virtualization. Listeners let an app (e.g. curation) act on the
    // selected object.
    private boolean selectionEnabled = false;
    private boolean multipleSelectionEnabled = false;
    // THE selection, in the order the reader built it. One list rather than a set plus
    // a "current" field: two representations of one fact drift the first time a path
    // updates one of them, and a card painting itself selected while selected() says
    // otherwise is exactly that drift. Identity, not equals, because two distinct rows
    // can be equal and only one of them was clicked; insertion order, because callers
    // act on "the selected rows" and a set's order is arbitrary and unrepeatable.
    private final java.util.List<Object> selectedObjects = new java.util.ArrayList<>();
    private final java.util.List<Object> selectionOrder = new java.util.ArrayList<>();
    private Object selectionAnchor;
    private final java.util.List<java.util.function.Consumer<Object>> selectionListeners =
            new java.util.ArrayList<>();
    private final java.util.List<java.util.function.Consumer<java.util.List<Object>>>
            selectionSetListeners = new java.util.ArrayList<>();

    public boolean selectionEnabled() {
        return selectionEnabled;
    }

    public void setSelectionEnabled(boolean selectionEnabled) {
        this.selectionEnabled = selectionEnabled;
    }

    /** Whether Ctrl/Cmd-click selects several. A view that does not offer it must not
     *  advertise it, so this is public: the card tooltip asks. */
    public boolean multipleSelectionEnabled() {
        return multipleSelectionEnabled;
    }

    public void setMultipleSelectionEnabled(boolean enabled) {
        multipleSelectionEnabled = enabled;
        if (!enabled && selectedObjects.size() > 1) select(selected());
    }

    /** Visual row order used by Shift-click and Select All. Identity semantics match
     * card selection, and sorting may replace this order without replacing selection. */
    public void setSelectionOrder(java.util.Collection<?> objects) {
        selectionOrder.clear();
        if (objects != null) objects.stream().filter(java.util.Objects::nonNull)
                .forEach(selectionOrder::add);
    }

    public boolean isSelected(Object object) {
        return object != null && indexOf(object) >= 0;
    }

    /** The object a single-selection consumer acts on: the one selected most recently,
     *  which after a Ctrl-click is the one the reader just clicked. */
    public Object selected() {
        return selectedObjects.isEmpty()
                ? null : selectedObjects.get(selectedObjects.size() - 1);
    }

    /** The selection in the order it was made. */
    public java.util.List<Object> selectedObjects() {
        return java.util.List.copyOf(selectedObjects);
    }

    private int indexOf(Object object) {
        for (int i = 0; i < selectedObjects.size(); i++) {
            if (selectedObjects.get(i) == object) return i;
        }
        return -1;
    }

    public void addSelectionListener(java.util.function.Consumer<Object> listener) {
        if (listener != null) {
            selectionListeners.add(listener);
        }
    }

    public void addSelectionSetListener(
            java.util.function.Consumer<java.util.List<Object>> listener) {
        if (listener != null) selectionSetListeners.add(listener);
    }

    /** Selects {@code object}, repainting the previously- and newly-selected
     *  cards (if built) and notifying listeners. */
    public void select(Object object) {
        select(object, false);
    }

    /** Plain selection replaces the set; Ctrl/Cmd selection toggles one object when
     * multi-selection is enabled. */
    public void select(Object object, boolean toggle) {
        select(object, toggle, false);
    }

    /** Standard list selection: plain click replaces, Ctrl/Cmd toggles, and Shift
     * selects the visual interval from the anchor. Ctrl/Cmd+Shift adds that interval. */
    public void select(Object object, boolean toggle, boolean interval) {
        java.util.List<Object> previous = java.util.List.copyOf(selectedObjects);
        if (interval && multipleSelectionEnabled && selectInterval(object, toggle)) {
            // selectInterval performed the mutation.
        } else if (toggle && multipleSelectionEnabled) {
            int at = indexOf(object);
            if (at >= 0) selectedObjects.remove(at);
            else if (object != null) selectedObjects.add(object);
            selectionAnchor = object;
        } else {
            if (previous.size() == 1 && indexOf(object) == 0) return;
            selectedObjects.clear();
            if (object != null) selectedObjects.add(object);
            selectionAnchor = object;
        }
        previous.forEach(this::repaintCard);
        selectedObjects.forEach(this::repaintCard);
        notifySelection();
    }

    private boolean selectInterval(Object object, boolean additive) {
        int end = identityIndex(selectionOrder, object);
        int start = identityIndex(selectionOrder,
                selectionAnchor == null ? selected() : selectionAnchor);
        if (start < 0 || end < 0) return false;
        if (!additive) selectedObjects.clear();
        int low = Math.min(start, end);
        int high = Math.max(start, end);
        for (int i = low; i <= high; i++) {
            Object candidate = selectionOrder.get(i);
            if (indexOf(candidate) < 0) selectedObjects.add(candidate);
        }
        return true;
    }

    public void selectAll() {
        if (!multipleSelectionEnabled) return;
        java.util.List<Object> previous = java.util.List.copyOf(selectedObjects);
        selectedObjects.clear();
        selectedObjects.addAll(selectionOrder);
        if (!selectionOrder.isEmpty()) selectionAnchor = selectionOrder.get(0);
        previous.forEach(this::repaintCard);
        selectedObjects.forEach(this::repaintCard);
        notifySelection();
    }

    /** Clear the current card selection while preserving the visual ordering. */
    public void clearSelection() {
        java.util.List<Object> previous = java.util.List.copyOf(selectedObjects);
        selectedObjects.clear();
        selectionAnchor = null;
        previous.forEach(this::repaintCard);
        notifySelection();
    }

    /**
     * Drops exactly these objects from the selection and keeps the rest, notifying once.
     *
     * <p>What a removal needs. Clearing the whole selection instead is safe against a
     * stale reference but says something untrue: five rows selected and one removed left
     * the other four deselected, and told every selection listener the selection was
     * empty while they were still on screen. Identity, because two equal Viewables are
     * still two rows — the same membership test the rest of this class uses.
     */
    public void deselect(java.util.Collection<?> objects) {
        if (objects == null || objects.isEmpty() || selectedObjects.isEmpty()) return;
        java.util.Set<Object> gone = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        for (Object object : objects) {
            if (object != null) gone.add(object);
        }
        java.util.List<Object> previous = java.util.List.copyOf(selectedObjects);
        if (!selectedObjects.removeIf(gone::contains)) return;
        if (selectionAnchor != null && gone.contains(selectionAnchor)) {
            selectionAnchor = null;
        }
        previous.forEach(this::repaintCard);
        notifySelection();
    }

    private static int identityIndex(java.util.List<Object> values, Object sought) {
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i) == sought) return i;
        }
        return -1;
    }

    private void notifySelection() {
        Object current = selected();
        for (java.util.function.Consumer<Object> listener : selectionListeners) {
            listener.accept(current);
        }
        java.util.List<Object> snapshot = selectedObjects();
        for (java.util.function.Consumer<java.util.List<Object>> listener
                : selectionSetListeners) {
            listener.accept(snapshot);
        }
    }

    private void repaintCard(Object object) {
        JComponent c = topLevelComponents.get(object);
        if (c != null && c.getParent() != null) {
            c.repaint();
        }
    }


    private RenderContext enclosingNavigation;

    /** An independent group browser can still follow links into the window it came from. */
    RenderContext collectionWindowContext() {
        var detail = detachedDetailContext();
        detail.enclosingNavigation = this;
        return detail;
    }

    /** Rendering services for a detached detail window, without borrowing the
     * navigation, selection or expansion state of the originating list. Dynamic
     * objects need the schema resolver in particular: reflection alone cannot see
     * their map-held domain fields. */
    public RenderContext detachedDetailContext() {
        RenderContext detail = new RenderContext();
        detail.fieldSchemaResolver = fieldSchemaResolver;
        detail.typeSchemaResolver = typeSchemaResolver;
        detail.cardDecorator = cardDecorator;
        detail.collectionPreview = collectionPreview;
        detail.valueLinker = valueLinker;
        detail.displayOptions = displayOptions;
        detail.referenceOpener = referenceOpener;
        return detail;
    }
}

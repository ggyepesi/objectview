package objectview.demo;

import objectview.Viewable;
import objectview.render.RenderContext;
import objectview.search.CoordinatedSearchSection;
import objectview.search.MultiSearchBar;
import objectview.search.SearchPanel;
import objectview.search.SearchTabMarker;
import objectview.view.SearchableView;
import objectview.view.SectionVisibilityControl;
import objectview.viewconfig.FieldTypeSource;

import javax.swing.*;
import java.awt.*;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Hosts several {@link objectview.render.CardListView}s side by side that share one
 * {@link RenderContext}, so a reference field in one view (e.g. a
 * constellation's {@code stars}) renders as a chip that, on click, scrolls
 * to and flashes the target's card in its own view — and vice versa.
 *
 * Usage:
 * <pre>
 *   MultiView mv = new MultiView();
 *   mv.addSection("Constellations", Constellation.class, constellations);
 *   mv.addSection("Stars", Star.class, stars);
 *   mv.build(1);
 * </pre>
 *
 * All objects across all sections are pre-registered before any card is
 * built, which is what makes a reference resolve to a chip rather than an
 * embedded card. Larger sets of sections are paged without changing this
 * registry or replacing the existing section components.
 */
public class MultiView extends JPanel {

    public static final int DEFAULT_SECTIONS_PER_TAB = 4;

    private final RenderContext context = new RenderContext();
    private final Action sourceFields;
    private final List<Section> sections = new ArrayList<>();
    private final List<SearchableView> sectionViews = new ArrayList<>();
    private final List<SectionHost> sectionHosts = new ArrayList<>();
    private final List<SearchPanel> sectionEngines = new ArrayList<>();
    private final Set<Integer> inWindows = new LinkedHashSet<>();
    private final JPanel center = new JPanel(new BorderLayout());
    private final JTabbedPane tabs = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
    private final SectionPages pages = new SectionPages();
    private final PropertyChangeListener searchHitsChanged = event ->
            pages.markHits(pages.bySection.get(sectionEngines.indexOf(event.getSource())));
    private Set<String> requestedVisibleSections;
    private Set<String> visibleSections = Set.of();
    private Consumer<Set<String>> visibilityListener = ignored -> { };
    private String sectionNoun = "Sections";
    private SectionVisibilityControl visibilityControl;
    private MultiSearchBar searchBar;
    private int sectionsPerTab = Integer.MAX_VALUE;
    private JSpinner tabSize;
    private IntConsumer tabSizeListener = ignored -> { };
    private boolean built;

    public MultiView() {
        this(null);
    }

    protected MultiView(Action sourceFields) {
        super(new BorderLayout());
        this.sourceFields = sourceFields;
        context.setInPlaceNavigation(true);
    }

    /** Lets an application host a section in another window, without owning its contents. */
    public record SectionHost(JComponent component, BooleanSupplier revealWindow, Runnable dock) { }

    protected SectionHost hostSection(String title, JComponent body, JComponent dockControls,
                                      JComponent windowControls, Consumer<Boolean> moved) {
        if (dockControls != null) {
            JPanel row = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
            row.add(dockControls);
            body.add(row, BorderLayout.NORTH);
        }
        return new SectionHost(body, () -> false, () -> { });
    }

    /** The shared context, e.g. to pre-register extra objects. */
    public RenderContext context() {
        return context;
    }

    /** The built sections, in order — for tests that drive one section's own config. */
    List<SearchableView> sectionViews() {
        return java.util.Collections.unmodifiableList(sectionViews);
    }

    /** The stable section keys whose panels are currently projected. Objects remain. */
    public Set<String> visibleSectionTitles() {
        return visibleSections;
    }

    /** How the shared chooser names these sections, for example "Classes". */
    public void sectionNoun(String value) {
        if (built) throw new IllegalStateException("sectionNoun() after build()");
        sectionNoun = value == null || value.isBlank() ? "Sections" : value;
    }

    /** Retains stable section keys when an owning window rebuilds this view. */
    public void visibleSections(Collection<String> titles) {
        requestedVisibleSections = titles == null ? null : new LinkedHashSet<>(titles);
        if (built) applyVisibleSections(requestedVisibleSections, true);
    }

    public void onVisibleSectionsChanged(Consumer<Set<String>> listener) {
        visibilityListener = listener == null ? ignored -> { } : listener;
    }

    /** Opts the owner into paging. Unconfigured views remain side by side. */
    public void sectionsPerTab(int count) {
        if (count < 1) throw new IllegalArgumentException("At least one section per tab");
        if (built && sectionsPerTab == Integer.MAX_VALUE) {
            throw new IllegalStateException("Enable section tabs before build()");
        }
        if (sectionsPerTab == count) return;
        sectionsPerTab = count;
        if (tabSize != null) tabSize.setValue(count);
        if (built) pages.rebuild();
    }

    public void onSectionsPerTabChanged(IntConsumer listener) {
        tabSizeListener = listener == null ? ignored -> { } : listener;
    }

    public void addSection(
            String title,
            Class<? extends Viewable> type,
            List<? extends Viewable> objects) {

        addSection(title, title, type, objects, null, null, null,
                null, null);
    }

    /** Adds a section whose stable visibility key differs from its decorated title. */
    public void addSection(
            String key,
            String title,
            Class<? extends Viewable> type,
            List<? extends Viewable> objects) {
        addSection(key, title, type, objects, null, null, null,
                null, null);
    }

    /** Adds a non-card ObjectView section (for example a group outline) while keeping
     *  the same side-by-side owner and top-level navigation registry. */
    public void addSection(
            String title,
            JComponent body,
            List<? extends Viewable> topLevelObjects) {
        addSection(title, title, body, topLevelObjects);
    }

    /** Adds a custom section whose stable visibility key differs from its title. */
    public void addSection(
            String key,
            String title,
            JComponent body,
            List<? extends Viewable> topLevelObjects) {
        java.util.Objects.requireNonNull(body, "section body");
        addCustomSection(key, title, () -> body, topLevelObjects, 1, false);
    }

    /** Gives a composite section room for two ordinary columns on its page. */
    public void addWideSection(String key, String title, Supplier<? extends JComponent> body,
                               List<? extends Viewable> topLevelObjects) {
        addCustomSection(key, title, body, topLevelObjects, 2, false);
    }

    /** Adds a section with its own nested views, built after all top levels are known. */
    public void addDedicatedTab(String key, String title, Supplier<? extends JComponent> body,
                                List<? extends Viewable> topLevelObjects) {
        addCustomSection(key, title, body, topLevelObjects, 1, true);
    }

    private void addCustomSection(String key, String title, Supplier<? extends JComponent> body,
                                  List<? extends Viewable> topLevelObjects, int columns, boolean dedicatedTab) {
        if (built) throw new IllegalStateException("addSection() after build()");
        sections.add(new Section(key, title, null,
                topLevelObjects == null ? new ArrayList<>()
                        : new ArrayList<>(topLevelObjects),
                null, null, null, null, null,
                java.util.Objects.requireNonNull(body, "section body"), columns, dedicatedTab));
    }

    /** As {@link #addSection(String, Class, List)}, but with the per-section
     *  dynamic config: a {@code sample} instance (so the search/sort/view editors
     *  enumerate map-held fields), plus optional {@code hiddenFields} and
     *  {@code fieldTypes} — so a DynamicFields section stays model-typed. */
    public void addSection(
            String title,
            Class<? extends Viewable> type,
            List<? extends Viewable> objects,
            Viewable sample,
            java.util.Set<String> hiddenFields,
            FieldTypeSource fieldTypes) {

        addSection(title, type, objects, sample, hiddenFields, fieldTypes,
                null, null);
    }

    public void addSection(
            String title,
            Class<? extends Viewable> type,
            List<? extends Viewable> objects,
            Viewable sample,
            java.util.Set<String> hiddenFields,
            FieldTypeSource fieldTypes,
            SearchPanel.ConfigState configState,
            Consumer<SearchPanel.ConfigState> configListener) {

        if (built) {
            throw new IllegalStateException("addSection() after build()");
        }
        addSection(title, title, type, objects, sample, hiddenFields, fieldTypes,
                configState, configListener);
    }

    /** Adds a card section whose stable visibility key differs from its title, with the
     *  per-section schema inputs ({@code sample}, {@code hiddenFields}, {@code fieldTypes})
     *  that keep a DynamicFields section typed by its model class. */
    public void addSection(
            String key,
            String title,
            Class<? extends Viewable> type,
            List<? extends Viewable> objects,
            Viewable sample,
            java.util.Set<String> hiddenFields,
            FieldTypeSource fieldTypes,
            SearchPanel.ConfigState configState,
            Consumer<SearchPanel.ConfigState> configListener) {
        if (built) {
            throw new IllegalStateException("addSection() after build()");
        }
        sections.add(new Section(
                key,
                title,
                type,
                new ArrayList<>(objects),
                sample,
                hiddenFields,
                fieldTypes,
                configState,
                configListener,
                null, 1, false));
    }

    public void build(int columnsPerView) {
        if (built) {
            return;
        }
        built = true;

        Set<String> initial = initialVisibleSections();
        // Visibility controls layout and search, not whether a loaded reference can
        // navigate. All class sections supply targets before cards are rendered.
        sections.forEach(section -> context.addTopLevels(section.objects()));
        for (Section s : sections) {
            int index = sectionEngines.size();
            sectionEngines.add(null);
            FloatingControls windowControls = new FloatingControls();
            JComponent body = buildSection(s, columnsPerView,
                    engine -> sectionSearchChanged(index, windowControls, engine));
            SectionHost host = hostSection(s.title(), body,
                    sections.size() > 1 ? closeSectionControl(s.key(), s.title()) : null,
                    windowControls, detached -> sectionMoved(index, windowControls, detached));
            host.component().setBorder(body.getBorder());
            if (host.component() != body) body.setBorder(null);
            sectionHosts.add(host);
        }

        for (int index = 0; index < sections.size(); index++) {
            for (Viewable target : sections.get(index).objects()) {
                pages.registerRevealer(target, index);
            }
        }
        context.setSectionResolver(pages::resolveSection);
        JPanel root = new JPanel(new BorderLayout(0, 4));
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        JPanel controls = new JPanel(new BorderLayout());
        JButton back = new JButton(context.backAction());
        back.setName("objectview.navigation.back");
        JPanel backSlot = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        backSlot.add(back);
        controls.add(backSlot, BorderLayout.EAST);
        if (sections.size() > 1) {
            visibilityControl = new SectionVisibilityControl(sectionNoun,
                    sections.stream().map(section -> new SectionVisibilityControl.Option(
                            section.key(), section.customBody() != null && section.objects().isEmpty()
                                    ? section.title() : section.title() + " (" + section.objects().size() + ")")).toList(),
                    initial,
                    selected -> applyVisibleSections(selected, true));
            controls.add(visibilityControl, BorderLayout.WEST);
            if (sectionsPerTab != Integer.MAX_VALUE) {
                JPanel sizeControl = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
                tabSize = new JSpinner(new SpinnerNumberModel(sectionsPerTab, 1, null, 1));
                boolean hasWideSections = sections.stream().anyMatch(section -> section.columns() > 1);
                JLabel label = new JLabel(hasWideSections ? "Panel slots per tab:" : sectionNoun + " per tab:");
                label.setLabelFor(tabSize);
                if (hasWideSections) {
                    label.setToolTipText("A wide section uses two panel slots.");
                    tabSize.setToolTipText(label.getToolTipText());
                }
                tabSize.addChangeListener(ignored -> {
                    int count = (Integer) tabSize.getValue();
                    if (count == sectionsPerTab) return;
                    sectionsPerTab(count);
                    tabSizeListener.accept(count);
                });
                sizeControl.add(label);
                sizeControl.add(tabSize);
                controls.add(sizeControl, BorderLayout.CENTER);
            }
        }
        header.add(controls);
        searchBar = new MultiSearchBar(List.of(), context, sourceFields);
        searchBar.onNavigatorSelected(engine -> pages.reveal(sectionEngines.indexOf(engine)));
        header.add(searchBar);
        root.add(header, BorderLayout.NORTH);
        root.add(center, BorderLayout.CENTER);

        add(root, BorderLayout.CENTER);
        applyVisibleSections(initial, false);
        revalidate();
    }

    private Set<String> initialVisibleSections() {
        Set<String> available = sections.stream().map(Section::key)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (requestedVisibleSections == null) return available;
        available.retainAll(requestedVisibleSections);
        return available;
    }

    private void applyVisibleSections(Collection<String> selected, boolean notify) {
        Set<String> available = sections.stream().map(Section::key)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Set<String> next = new LinkedHashSet<>();
        if (selected != null) selected.stream().filter(available::contains).forEach(next::add);
        requestedVisibleSections = new LinkedHashSet<>(next);
        visibleSections = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(next));
        for (int index : List.copyOf(inWindows)) {
            if (!next.contains(sections.get(index).key())) sectionHosts.get(index).dock().run();
        }

        List<Viewable> visibleObjects = new ArrayList<>();
        List<Viewable> hiddenObjects = new ArrayList<>();
        for (int index = 0; index < sections.size(); index++) {
            Section section = sections.get(index);
            if (next.contains(section.key())) {
                visibleObjects.addAll(section.objects());
            } else {
                hiddenObjects.addAll(section.objects());
            }
        }

        context.deselect(hiddenObjects);
        context.setSelectionOrder(visibleObjects);
        searchBar.showEngines(dockedEngines());
        updateDockedSearchVisibility();
        if (visibilityControl != null) {
            visibilityControl.selectWithoutNotification(next);
        }

        pages.rebuild();
        if (notify) visibilityListener.accept(visibleSections);
    }

    private List<SearchPanel> dockedEngines() {
        List<SearchPanel> engines = new ArrayList<>();
        for (int index = 0; index < sections.size(); index++) {
            SearchPanel engine = sectionEngines.get(index);
            if (engine != null && !inWindows.contains(index)
                    && visibleSections.contains(sections.get(index).key())) engines.add(engine);
        }
        return engines;
    }

    private void sectionMoved(int index, FloatingControls header, boolean detached) {
        SearchPanel engine = sectionEngines.get(index);
        if (detached) {
            inWindows.add(index);
            searchBar.moveEngines(dockedEngines());
            header.receive(engine);
        } else {
            inWindows.remove(index);
            header.release();
            searchBar.moveEngines(dockedEngines());
        }
        if (visibilityControl != null) {
            visibilityControl.showInWindows(inWindows.stream().map(i -> sections.get(i).key()).toList());
        }
        updateDockedSearchVisibility();
        pages.markHits(pages.bySection.get(index));
        pages.synchronizeSearchNavigation();
    }

    private void sectionSearchChanged(int index, FloatingControls header, SearchPanel engine) {
        SearchPanel previous = sectionEngines.set(index, engine);
        if (previous == engine) return;
        if (previous != null) previous.removePropertyChangeListener(SearchPanel.HAS_SEARCH_HITS, searchHitsChanged);
        if (engine != null) {
            engine.onHitNavigation(() -> pages.reveal(index));
            engine.addPropertyChangeListener(SearchPanel.HAS_SEARCH_HITS, searchHitsChanged);
        }
        if (searchBar == null) return;
        if (inWindows.contains(index)) {
            header.replaceEngine(engine);
        } else {
            boolean wasSelected = previous != null && previous == searchBar.selectedNavigator();
            searchBar.moveEngines(dockedEngines());
            if (wasSelected && engine != null) searchBar.selectNavigator(engine);
            pages.synchronizeSearchNavigation();
        }
        pages.markHits(pages.bySection.get(index));
    }

    private void updateDockedSearchVisibility() {
        searchBar.setVisible(visibleSections.size() > inWindows.size());
    }

    private final class FloatingControls extends JPanel {
        private MultiSearchBar search;

        private FloatingControls() { super(new BorderLayout()); }

        private void receive(SearchPanel engine) {
            if (getComponentCount() == 0) {
                JPanel navigation = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
                navigation.add(new JButton(context.backAction()));
                add(navigation, BorderLayout.NORTH);
            }
            if (search != null) search.startFrom(searchBar);
            replaceEngine(engine);
        }

        private void replaceEngine(SearchPanel engine) {
            if (search == null && (engine != null || sourceFields != null)) {
                search = new MultiSearchBar(List.of(), null, sourceFields);
                search.startFrom(searchBar);
                add(search, BorderLayout.CENTER);
            }
            if (search != null) {
                search.moveEngines(engine == null ? List.of() : List.of(engine));
                search.setVisible(engine != null || sourceFields != null);
            }
        }

        private void release() {
            if (search != null) search.moveEngines(List.of());
        }
    }

    private JComponent buildSection(
            Section s, int columns, Consumer<SearchPanel> searchChanged) {
        if (s.customBody() != null) {
            sectionViews.add(null);
            JPanel body = new JPanel(new BorderLayout(4, 4));
            body.setBorder(BorderFactory.createTitledBorder(s.title()));
            JComponent content = s.customBody().get();
            body.add(content, BorderLayout.CENTER);
            if (content instanceof CoordinatedSearchSection searchable) {
                searchable.coordinateSearch(s.title(), searchChanged);
            }
            return body;
        }
        SearchableView view = SearchableView.builder(s.objects())
                .type(s.type())
                .sectionName(s.key())
                .declaredRootType(s.fieldTypes() == null ? null : s.key())
                .sample(s.sample())
                .hiddenFields(s.hiddenFields())
                .fieldTypes(s.fieldTypes())
                .configState(s.configState())
                .configListener(s.configListener())
                .renderContext(context)
                .coordinated(true)
                .columns(columns)
                .build();
        sectionViews.add(view);

        JPanel body = new JPanel(new BorderLayout(4, 4));
        // Class name + instance count on the section border, so each class shows
        // its own total in place instead of only in the window caption.
        body.setBorder(BorderFactory.createTitledBorder(
                s.title() + "  (" + s.objects().size() + ")"));

        if (!s.objects().isEmpty()) searchChanged.accept(view.search());

        body.add(view, BorderLayout.CENTER);
        return body;
    }

    private JComponent closeSectionControl(String key, String title) {
        JButton close = new JButton("\u00d7");
        close.setToolTipText("Hide " + title);
        close.getAccessibleContext().setAccessibleName("Hide " + title);
        close.setMargin(new Insets(0, 6, 0, 6));
        close.addActionListener(ignored -> hideSection(key));
        return close;
    }

    private void hideSection(String key) {
        if (key == null || !visibleSections.contains(key)) return;
        Set<String> next = new LinkedHashSet<>(visibleSections);
        next.remove(key);
        applyVisibleSections(next, true);
    }

    public void appendViewables(java.util.Collection<? extends Viewable> values) {
        if (values == null) return;
        for (Viewable value : values) {
            for (int i = 0; i < sections.size(); i++) {
                if (java.util.Objects.equals(sections.get(i).key(), value.typeName())) {
                    SearchableView view = sectionViews.get(i);
                    if (view != null
                            && sections.get(i).objects().stream().noneMatch(existing -> existing == value)) {
                        sections.get(i).objects().add(value);
                        view.appendViewables(java.util.List.of(value));
                        pages.registerRevealer(value, i);
                        pages.addOwner(value, i);
                    }
                    break;
                }
            }
        }
    }

    public void removeViewables(java.util.Collection<? extends Viewable> values) {
        if (values == null || values.isEmpty()) return;
        Set<Viewable> removed = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        removed.addAll(values);
        for (int index = 0; index < sections.size(); index++) {
            SearchableView view = sectionViews.get(index);
            if (view == null) continue;
            sections.get(index).objects().removeIf(removed::contains);
            view.removeViewables(values);
        }
        // Unlike hiding a panel, removing an instance removes its target.
        context.setTopLevels(sections.stream().flatMap(section -> section.objects().stream()).toList());
        pages.rebuild();
        for (int index = 0; index < sections.size(); index++) {
            SearchableView view = sectionViews.get(index);
            if (view != null) view.refreshViewables(sections.get(index).objects());
        }
    }

    public void refreshViewables(java.util.Collection<? extends Viewable> values) {
        for (SearchableView view : sectionViews) if (view != null) view.refreshViewables(values);
    }

    /** Keeps the sections on each tab visible side by side. */
    private JComponent layout(List<Integer> indices) {
        List<JComponent> bodies = indices.stream().map(sectionHosts::get)
                .map(SectionHost::component).toList();
        if (bodies.isEmpty()) {
            return new JPanel();
        }
        if (bodies.size() == 1) {
            return bodies.get(0);
        }
        if (indices.stream().anyMatch(index -> sections.get(index).columns() > 1)) {
            JPanel grid = new JPanel(new GridBagLayout());
            for (int i = 0; i < bodies.size(); i++) {
                GridBagConstraints cell = new GridBagConstraints();
                cell.gridx = i;
                cell.weightx = sections.get(indices.get(i)).columns();
                cell.weighty = 1;
                cell.fill = GridBagConstraints.BOTH;
                if (i > 0) cell.insets = new Insets(0, 6, 0, 0);
                // The declared widths, not a child's preferred width, divide the page.
                JPanel slot = new JPanel(new BorderLayout());
                slot.setPreferredSize(new Dimension(0, 0));
                slot.setMinimumSize(new Dimension(0, 0));
                slot.add(bodies.get(i), BorderLayout.CENTER);
                grid.add(slot, cell);
            }
            return grid;
        }
        if (bodies.size() == 2) {
            JSplitPane split = new JSplitPane(
                    JSplitPane.HORIZONTAL_SPLIT,
                    bodies.get(0),
                    bodies.get(1));
            split.setResizeWeight(0.5);
            split.setContinuousLayout(true);
            return split;
        }

        JPanel grid = new JPanel(new GridLayout(1, bodies.size(), 6, 6));
        bodies.forEach(grid::add);
        return grid;
    }

    private record Page(List<Integer> sections, String title, JPanel body) { }

    private final class SectionPages {
        private final Map<Object, SectionRoute> routes = new IdentityHashMap<>();
        private final Map<Integer, Page> bySection = new java.util.HashMap<>();
        private final List<Page> ordered = new ArrayList<>();

        private final class SectionRoute implements Runnable {
            private final int firstSection;
            private Integer visibleSection;

            private SectionRoute(int firstSection) { this.firstSection = firstSection; }

            @Override public void run() {
                revealSection(visibleSection == null ? firstSection : visibleSection);
            }
        }

        SectionPages() {
            tabs.setName("objectview.sections.tabs");
            tabs.addChangeListener(ignored -> {
                context.clearBack();
                if (tabs.getParent() == center) synchronizeSearchNavigation();
            });
        }

        private void rebuild() {
            Page selected = selectedPage();
            List<Integer> previous = selected == null ? List.of() : selected.sections();
            context.clearBack();
            center.removeAll();
            tabs.removeAll();
            ordered.clear();
            bySection.clear();
            routes.values().forEach(route -> route.visibleSection = null);
            List<Integer> current = new ArrayList<>();
            int usedColumns = 0;
            for (int i = 0; i < sections.size(); i++) {
                String key = sections.get(i).key();
                if (!visibleSections.contains(key)) continue;
                if (sections.get(i).dedicatedTab()) {
                    addPage(current);
                    current.clear();
                    usedColumns = 0;
                    addPage(List.of(i));
                } else {
                    int columns = Math.min(sectionsPerTab, sections.get(i).columns());
                    if (usedColumns + columns > sectionsPerTab) {
                        addPage(current);
                        current.clear();
                        usedColumns = 0;
                    }
                    current.add(i);
                    usedColumns += columns;
                }
            }
            addPage(current);
            if (ordered.size() > 1) {
                ordered.forEach(page -> {
                    tabs.addTab(page.title(), page.body());
                    markHits(page);
                });
                previous.stream().map(bySection::get).filter(java.util.Objects::nonNull)
                        .findFirst().ifPresent(page -> tabs.setSelectedComponent(page.body()));
                center.add(tabs, BorderLayout.CENTER);
            } else if (!ordered.isEmpty()) {
                center.add(ordered.get(0).body(), BorderLayout.CENTER);
            }
            synchronizeSearchNavigation();
            center.revalidate();
            center.repaint();
        }

        private void addPage(List<Integer> indices) {
            if (indices.isEmpty()) return;
            String title = indices.stream().map(i -> sections.get(i).title())
                    .collect(Collectors.joining(" · "));
            JPanel body = new JPanel(new BorderLayout());
            body.add(layout(indices), BorderLayout.CENTER);
            Page page = new Page(List.copyOf(indices), title, body);
            ordered.add(page);
            for (int index : indices) {
                bySection.put(index, page);
                sections.get(index).objects().forEach(value -> addOwner(value, index));
            }
        }

        private void addOwner(Viewable value, int index) {
            SectionRoute route = routes.get(value);
            if (route != null && route.visibleSection == null) route.visibleSection = index;
        }

        private Page selectedPage() {
            if (ordered.size() == 1) return ordered.get(0);
            int index = tabs.getSelectedIndex();
            return index < 0 ? null : ordered.get(index);
        }

        private void registerRevealer(Object target, int index) {
            routes.computeIfAbsent(target, value -> {
                SectionRoute route = new SectionRoute(index);
                context.prependTopLevelRevealer(value, route);
                return route;
            });
        }

        private JComponent resolveSection(Viewable target, String type) {
            for (int index = 0; index < sections.size(); index++) {
                var section = sections.get(index);
                var view = sectionViews.get(index);
                if (view == null || !section.key().equals(type)
                        || section.objects().stream().noneMatch(value -> value == target)) continue;
                revealSection(index);
                return view.instanceComponent(target);
            }
            return null;
        }

        private void revealSection(int index) {
            String key = sections.get(index).key();
            if (!visibleSections.contains(key)) {
                Set<String> next = new LinkedHashSet<>(visibleSections);
                next.add(key);
                applyVisibleSections(next, true);
            }
            reveal(index);
        }

        private void show(Page page) {
            if (page != null && ordered.size() > 1 && page != selectedPage()) {
                tabs.setSelectedComponent(page.body());
            }
        }

        private void reveal(int index) {
            if (index >= 0 && !sectionHosts.get(index).revealWindow().getAsBoolean()) {
                show(bySection.get(index));
            }
        }

        private void synchronizeSearchNavigation() {
            Page page = selectedPage();
            if (page == null) return;
            var searches = page.sections().stream().filter(index -> !inWindows.contains(index))
                    .map(sectionEngines::get).filter(java.util.Objects::nonNull).toList();
            SearchPanel selected = searchBar.selectedNavigator();
            if (selected == null || !searches.contains(selected)) {
                searchBar.selectNavigator(searches.isEmpty() ? null : searches.get(0));
            }
        }

        private void markHits(Page page) {
            if (page == null) return;
            boolean found = page.sections().stream().filter(index -> !inWindows.contains(index))
                    .map(sectionEngines::get)
                    .filter(java.util.Objects::nonNull).anyMatch(SearchPanel::hasSearchHits);
            SearchTabMarker.mark(tabs, page.body(), found);
        }
    }

    private record Section(
            String key,
            String title,
            Class<? extends Viewable> type,
            List<Viewable> objects,
            Viewable sample,
            java.util.Set<String> hiddenFields,
            FieldTypeSource fieldTypes,
            SearchPanel.ConfigState configState,
            Consumer<SearchPanel.ConfigState> configListener,
            Supplier<? extends JComponent> customBody,
            int columns,
            boolean dedicatedTab) {
    }
}

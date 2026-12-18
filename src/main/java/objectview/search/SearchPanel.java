package objectview.search;

import static objectview.field.FieldProperties.FIELD_NAME_PROPERTY;
import static objectview.field.FieldProperties.FIELD_PATH_PROPERTY;
import static objectview.field.FieldProperties.FIELD_VALUE_PROPERTY;
import objectview.*;
import objectview.field.ViewableFieldPaths;
import objectview.field.FieldPath;

import objectview.utils.swing.GridBagUtils;
import objectview.media.ImagePane;
import objectview.render.*;
import objectview.viewconfig.FieldTableContributor;
import objectview.viewconfig.FieldTypeSource;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;
import objectview.virtual.ConfigurableVirtualizedContainer;
import objectview.virtual.SearchNavigableContainer;
import objectview.virtual.VirtualizedCardList;
import objectview.virtual.VirtualizedContainer;

import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

public class SearchPanel extends JPanel
        implements CardListener {

    private static final String OLD_BORDER_PROPERTY =
            "quiz.search.oldBorder";
    private static final String OLD_BACKGROUND_PROPERTY =
            "quiz.search.oldBackground";
    private static final String OLD_OPAQUE_PROPERTY =
            "quiz.search.oldOpaque";
    private static final String OLD_FOREGROUND_PROPERTY =
            "quiz.search.oldForeground";
    private static final String OLD_LABEL_TEXT_PROPERTY =
            "quiz.search.oldLabelText";
    private static final String HIDDEN_HIT_BADGE_PROPERTY =
            "quiz.search.hiddenHitBadge";

    private static final Color CARD_HIT_BACKGROUND =
            new Color(255, 248, 200);
    private static final Color TEXT_HIGHLIGHT_BACKGROUND =
            new Color(255, 150, 130);
    private static final Color HIDDEN_HIT_BADGE_COLOR =
            new Color(120, 80, 0);
    /** Small views complete immediately; a loaded domain must never make the EDT
     * perform thousands of reflective field reads. Measured at roughly 3.3 us a read,
     * so this is about 33 ms on the event thread — the number only means anything
     * against that rate, and should move with it. */
    static final int BACKGROUND_INDEX_READS = 10_000;

    private final ViewConfigEditor searchEditor;
    private final ViewConfigEditor sortEditor;
    private final ViewConfigEditor viewEditor;

    /** Hides the given top-level fields from all three editors (search / sort /
     *  view config) — e.g. a domain's structural fields. Mechanical, no policy. */
    public void setHiddenFields(java.util.Set<String> fieldNames) {
        searchEditor.setHiddenFields(fieldNames);
        sortEditor.setHiddenFields(fieldNames);
        viewEditor.setHiddenFields(fieldNames);
    }

    /** Supplies authoritative field types (labels/cardinality/structural) to all
     *  three editors — e.g. a compiled model schema. Null reflects the sample. */
    public void setFieldTypes(FieldTypeSource source) {
        searchEditor.setFieldTypes(source);
        sortEditor.setFieldTypes(source);
        viewEditor.setFieldTypes(source);
    }

    private final JTextField searchField =
            new JTextField();

    private final JCheckBox fieldHighlightBox =
            new JCheckBox("Highlight Fields", false);

    // Returns to the spot before the last "jump to its card" navigation.
    private final JButton backButton = new JButton("← Back");
    private RenderContext renderContext;
    private Runnable removeEmptyFieldsListener = () -> { };
    private Runnable onHitNavigation = () -> { };
    // The captions-only choice the cards were last rendered with (#407).
    private Boolean appliedRootsFolded;

    private final JPanel resultsPanel =
            new JPanel();
    private final JScrollPane resultsScroll =
            new JScrollPane(resultsPanel);

    private final List<Viewable> originalViewables =
            new ArrayList<>();

    private final SearchAndSort searchAndSort =
            new SearchAndSort();

    private final Set<JComponent> rememberedSearchComponents =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private final javax.swing.Timer debounceTimer;

    private JComponent targetPanel;
    private VirtualizedContainer virtualList;   // non-null when the target is data-backed/virtualized
    // Viewables matching the current query in a virtualized view, so a card rebuilt
    // on scroll-back can be re-highlighted (see cardMaterialized).
    /** Whether the searched text must be re-read before the next search. */
    private boolean searchIndexStale = true;
    /** Mutable instances whose already-indexed rows must be replaced, by identity. */
    private final Set<Viewable> changedViewables =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private SwingWorker<SearchAndSort.IndexDelta, Void> indexWorker;
    private long indexGeneration;
    /** What the running build was asked to read, so saying so costs no replanning. */
    private int pendingIndexReads;
    private final java.util.Set<objectview.Viewable> virtualHits =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private List<HitGroupQ> currentVirtualGroups = List.of();
    /** The field row the last navigation scrolled to, or null when only the card was
     *  located. Navigating to a card and stopping there is what left a match sitting
     *  a hundred rows below the fold. */
    private JComponent currentHitRow;
    /** The group whose exact occurrence is currently addressed. Highlight display
     *  may be toggled without changing this navigation state. */
    private HitGroupQ currentVirtualGroup;
    /** Invalidates deferred scrolls from an older Next/Previous gesture. */
    private long virtualNavigationGeneration;

    JComponent currentHitRow() { return currentHitRow; }

    /** Total navigable matches across every group — the number the labels add up to. */
    int virtualHitTotal() {
        int n = 0;
        for (HitGroupQ g : currentVirtualGroups) n += g.total();
        return n;
    }

    void navigateVirtualForTest(int delta) {
        for (HitGroupQ g : currentVirtualGroups) {
            if (!g.hits.isEmpty()) { navigateVirtual(g, delta); return; }
        }
    }

    void navigateVirtualForTest(FieldPath path, int delta) {
        for (HitGroupQ g : currentVirtualGroups) {
            if (g.fieldPath.path().equals(path) && !g.hits.isEmpty()) {
                navigateVirtual(g, delta);
                return;
            }
        }
    }

    private Map<Viewable, List<HitGroupQ>> virtualGroupsByItem = Map.of();
    private JScrollPane targetScrollPane;
    private JDialog searchDialog;
    private JDialog sortDialog;
    private JDialog viewDialog;
    private JComponent currentHit;

    // Coordinated mode: this panel is one section's search ENGINE driven by a
    // shared MultiSearchBar (shared input + config), while it keeps its own
    // per-field results panel + per-panel navigation + highlighting.
    private boolean suppressSearchEvents = false;
    private boolean coordinated;
    /** A tabbed/shared owner decides which navigator is visible. Without this,
     *  every engine makes itself visible for the same query and unselected class
     *  panels can cover the selected tab's rows. */
    private boolean navigationVisibilityOwnedByContainer;

    // The class this section searches (for the shared config's per-class tab).
    private Class<? extends Viewable> searchClass;

    // The top toolbar (search input + config buttons); hidden in coordinated
    // mode, where the shared MultiSearchBar owns the input + config and each
    // section keeps only its own per-field results/navigation.
    private JComponent topControls;

    // True once the user has applied a sort and not yet restored order, so
    // live-added cards can be slotted into the sorted order rather than
    // appended at the end.
    private boolean sorted = false;
    private boolean exactMatch;
    private final JButton viewConfigButton = new JButton("View Config...");
    private final JButton sortConfigButton = new JButton("Sort Config...");
    private final JButton sortButton = new JButton("Sort");
    private final JButton restoreOrderButton = new JButton("Restore Order");
    private Consumer<ConfigState> configListener;
    private java.util.List<String> appliedSortConfiguration;
    private Runnable sortConfigurationListener;
    private final java.util.List<SubtypeConfig> subtypeConfigs;
    private final FieldTypeSource rootFieldTypes;
    private final Viewable fieldPathSample;
    private final java.util.Map<String, ViewConfigEditor> subtypeSearchEditors =
            new java.util.LinkedHashMap<>();
    private final java.util.Map<String, ViewConfigEditor> subtypeSortEditors =
            new java.util.LinkedHashMap<>();
    private final java.util.Map<String, ViewConfigEditor> subtypeViewEditors =
            new java.util.LinkedHashMap<>();

    /** Field choices retained by an owning browser when its instance scope changes. */
    public record ConfigState(
            ViewConfig search, ViewConfig sort, ViewConfig view,
            java.util.Map<String, ViewConfig> subtypeSearch,
            java.util.Map<String, ViewConfig> subtypeSort,
            java.util.Map<String, ViewConfig> subtypeView) {
        public ConfigState(ViewConfig search, ViewConfig sort, ViewConfig view) {
            this(search, sort, view, java.util.Map.of(), java.util.Map.of(),
                    java.util.Map.of());
        }
        public ConfigState {
            search = search == null ? null : search.copy();
            sort = sort == null ? null : sort.copy();
            view = view == null ? null : view.copy();
            subtypeSearch = copyConfigs(subtypeSearch);
            subtypeSort = copyConfigs(subtypeSort);
            subtypeView = copyConfigs(subtypeView);
        }

        private static java.util.Map<String, ViewConfig> copyConfigs(
                java.util.Map<String, ViewConfig> source) {
            java.util.Map<String, ViewConfig> copy = new java.util.LinkedHashMap<>();
            if (source != null) source.forEach((name, config) -> {
                if (name != null && config != null) copy.put(name, config.copy());
            });
            return java.util.Map.copyOf(copy);
        }
    }

    /** One known subtype section in the common class-hierarchy configuration. */
    public record SubtypeConfig(
            String typeName, String baseType,
            Viewable sample, FieldTypeSource fieldTypes,
            java.util.Set<String> additionalFields,
            java.util.function.Predicate<Viewable> applies) {}

    public void setTarget(
            JComponent targetPanel,
            JScrollPane targetScrollPane) {

        setTarget(targetPanel, targetScrollPane, false);
    }

    /** Wires the Back button to the view's navigation context, so jumping to a
     *  referenced card (a top-level reference link) can be undone. */
    public void setRenderContext(RenderContext context) {
        detachEmptyFieldsListener();
        this.renderContext = context;
        searchAndSort.setFieldSchemaResolver(
                context == null ? null : context::fieldSchema);
        searchAndSort.setTopLevelPredicate(
                context == null ? null : context::isTopLevel);
        // The editors read their sample's type from the same schemas the cards use.
        if (context != null) {
            List<ViewConfigEditor> editors = new ArrayList<>(
                    List.of(searchEditor, sortEditor, viewEditor));
            editors.addAll(subtypeSearchEditors.values());
            editors.addAll(subtypeSortEditors.values());
            editors.addAll(subtypeViewEditors.values());
            editors.forEach(this::applySchemas);
        }
        invalidateSearchIndex();
        if (context == null) {
            backButton.setAction(null);
            backButton.setText("← Back");
            backButton.setEnabled(false);
            return;
        }
        backButton.setAction(context.backAction());
        // The View editor offers "captions only" (#407): the stored choice, else the
        // view's own start state. It takes effect with the config, in applyViewConfig.
        viewEditor.offerRootsFolded(context.rootsStartFolded());
        if (context.defaultEmptyFieldsVisible() != null) {
            viewEditor.emptyFieldsVisibleChoice(context.defaultEmptyFieldsVisible());
        }
        removeEmptyFieldsListener = context.onEmptyFieldsChanged(this::showEmptyFields);
        appliedRootsFolded = viewEditor.rootsFoldedChoice();
        context.makeRootsFoldable();
    }

    public void showEmptyFields(boolean visible) {
        viewEditor.emptyFieldsVisibleChoice(visible);
        applyView();
    }

    /** Detach the host-wide setting when the owning browser is discarded. */
    public void detachEmptyFieldsListener() {
        removeEmptyFieldsListener.run();
        removeEmptyFieldsListener = () -> { };
    }

    public void setTargetAndApplyViewConfig(
            JComponent targetPanel,
            JScrollPane targetScrollPane) {

        setTarget(targetPanel, targetScrollPane, true, null);
    }

    /**
     * Targets a virtual presentation whose controller is intentionally not a
     * Swing component. The visible component remains available for repaint and
     * scrolling, while configuration/search operate on the semantic container.
     */
    public void setTargetAndApplyViewConfig(
            VirtualizedContainer virtualTarget,
            JComponent targetPanel,
            JScrollPane targetScrollPane) {

        setTarget(targetPanel, targetScrollPane, true, virtualTarget);
    }

    private void setTarget(
            JComponent targetPanel,
            JScrollPane targetScrollPane,
            boolean applyViewConfig) {

        setTarget(targetPanel, targetScrollPane, applyViewConfig, null);
    }

    private void setTarget(
            JComponent targetPanel,
            JScrollPane targetScrollPane,
            boolean applyViewConfig,
            VirtualizedContainer explicitVirtualTarget) {

        this.targetPanel = targetPanel;
        VirtualizedContainer next = explicitVirtualTarget != null
                ? explicitVirtualTarget
                : targetPanel instanceof VirtualizedContainer container ? container : null;
        // A SearchPanel can be reused for another presentation. Release the one
        // being left behind before replacing the reference, or its later
        // materialization contaminates this panel's new transient state.
        if (this.virtualList != null && this.virtualList != next) {
            this.virtualList.setMaterializationListener(null);
        }
        // A different target is a different domain: what was read for the previous
        // one is not an answer about this one, and holding it would keep it alive.
        searchAndSort.clearViewableSearchIndex();
        changedViewables.clear();
        this.virtualList = next;
        if (this.virtualList != null) {
            this.virtualList.setMaterializationListener(
                    this::reapplyHighlightOnMaterialized);
        }
        this.targetScrollPane = targetScrollPane;

        rememberOriginalTargetsFromCurrentPanel();
        updateTargetCapabilities();
        if (applyViewConfig) applyViewConfig();
        invalidateSearchIndex();
        clearResults();
    }

    /**
     * Re-syncs after the controlled view added cards live: refreshes the
     * column count, extends the original-order baseline with the new cards
     * (appending rather than re-snapshotting, which would otherwise capture
     * a sorted order as the baseline and break Restore Order), rebuilds the
     * search index, re-applies the active sort so new cards land in sorted
     * position, and re-applies the active query so they get highlighted.
     */
    @Override
    public void cardsAdded(List<Card> added) {
        if (targetPanel == null) {
            return;
        }

        viewablesAdded(added == null ? List.of() : added.stream()
                .filter(java.util.Objects::nonNull).map(Card::getViewable).toList());
    }

    /** Data-level live addition, shared by card and table layouts. */
    public void viewablesAdded(java.util.Collection<? extends Viewable> added) {
        if (targetPanel == null) return;
        if (virtualList != null && added != null) originalViewables.addAll(added);

        invalidateSearchIndex();

        if (sorted) {
            sortTargetPanels();
        }

        maybeRefreshSearch();
    }

    /**
     * Re-syncs after the controlled view re-rendered cards in place (their
     * backing viewables changed). The card instances are unchanged, but
     * their child components — and possibly a sort-key field's value — are
     * new, so the search index is rebuilt, an active sort is re-applied
     * (the changed value may move the card), and the active query is
     * re-run so highlights match the new content.
     */
    @Override
    public void cardsUpdated(List<Card> updated) {
        if (targetPanel == null) {
            return;
        }

        if (updated != null) {
            for (Card card : updated) {
                if (card != null && card.getViewable() != null) {
                    changedViewables.add(card.getViewable());
                }
            }
        }
        invalidateSearchIndex();

        if (sorted) {
            sortTargetPanels();
        }

        maybeRefreshSearch();
    }

    @Override
    public void viewablesRemoved(List<Viewable> removed) {
        if (removed == null || removed.isEmpty()) return;
        // By identity, and in one pass: scanning the removal list per retained item is
        // quadratic, and these lists are the 40k-member ones this panel exists to serve.
        java.util.Set<Viewable> gone = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        gone.addAll(removed);
        originalViewables.removeIf(gone::contains);
        invalidateSearchIndex();
        if (sorted) sortTargetPanels();
        maybeRefreshSearch();
    }

    @Override
    public void cardMaterialized(Card card) {
        // Re-tinting a component rebuilt on scroll-back is handled for EVERY render
        // mode by the materialization listener registered in setTarget.
    }

    /** A component rebuilt on scroll-back is fresh; re-apply the highlight if its
     *  instance is a current hit, or the tint is lost when you scroll away and back. */
    private void reapplyHighlightOnMaterialized(JComponent component) {
        if (component instanceof RenderedInstanceHost host
                && virtualHits.contains(host.renderedInstance())) {
            // Newly materialized components were built from the already-banked
            // expansion state. Refreshing here would rematerialize table rows and
            // recursively invoke this listener.
            applyQueryHighlights(host.renderedInstance(), component, false);
        }
    }

    private void sortTargetPanels() {
        if (targetPanel == null || virtualList == null) {
            return;
        }

        List<ViewableFieldPaths.PathInfo> sortPaths =
                configuredPaths(sortEditor, subtypeSortEditors, true);

        if (sortPaths.isEmpty()) {
            return;
        }

        // Sort the DATA, never Swing children. A component layout is presentation;
        // it is not an ordering contract and cannot safely answer how re-adding a
        // child changes its visual position.
        Viewable anchor = currentHit instanceof Card qp
                ? qp.getViewable()
                : virtualList.topVisibleItem();
        List<Viewable> ordered =
                searchAndSort.sortViewables(virtualList.items(), sortPaths);
        virtualList.setItems(ordered);
        if (renderContext != null) renderContext.setSelectionOrder(ordered);
        // Preserve the reader's place, not reveal a target. navigateToTop is the
        // semantic search/navigation operation and intentionally expands a folded card;
        // using it here made Sort override View Config's captions-only setting.
        if (anchor != null) virtualList.pinToTop(anchor);
        sorted = true;
        appliedSortConfiguration = sortConfigurationSignature();
        sortConfigurationChanged();
    }


    public SearchPanel(Class<? extends Viewable> cls) {
        this(cls, null, null, java.util.List.of());
    }

    /** @param sample a sample instance for a DYNAMIC type (a map-backed Viewable), so
     *                the search/sort/view-config editors enumerate its map-held
     *                fields; null for a reflection type. */
    public SearchPanel(Class<? extends Viewable> cls, Viewable sample) {
        this(cls, sample, null, java.util.List.of());
    }

    public SearchPanel(
            Class<? extends Viewable> cls,
            Viewable sample,
            ConfigState initialConfigs) {
        this(cls, sample, initialConfigs, java.util.List.of());
    }

    public SearchPanel(
            Class<? extends Viewable> cls,
            Viewable sample,
            ConfigState initialConfigs,
            java.util.List<SubtypeConfig> subtypeConfigs) {
        this(cls, sample, initialConfigs, subtypeConfigs, null);
    }

    /** Schema-aware construction for a dynamic/snapshot class. The authoritative
     * fields must be installed before subtype branches ask the editors to serialize
     * their current config; otherwise a null-sample dynamic class is prematurely
     * reduced to its few reflected adapter fields and its real values disappear. */
    public SearchPanel(
            Class<? extends Viewable> cls,
            Viewable sample,
            ConfigState initialConfigs,
            java.util.List<SubtypeConfig> subtypeConfigs,
            FieldTypeSource initialFieldTypes) {
        this(cls, sample, initialConfigs, subtypeConfigs, initialFieldTypes, null);
    }

    /** As above, with the render context whose schemas the editors read the sample's
     * type from from the start: rewriting an entered config before they are known
     * would lose the ticks they name (a nested DISPLAY alias, an inline object). */
    public SearchPanel(
            Class<? extends Viewable> cls,
            Viewable sample,
            ConfigState initialConfigs,
            java.util.List<SubtypeConfig> subtypeConfigs,
            FieldTypeSource initialFieldTypes,
            RenderContext schemaContext) {
        this.renderContext = schemaContext;
        this.searchClass = cls;
        this.rootFieldTypes = initialFieldTypes;
        this.fieldPathSample = sample;
        this.subtypeConfigs = subtypeConfigs == null
                ? java.util.List.of() : java.util.List.copyOf(subtypeConfigs);
        setLayout(new BorderLayout(6, 6));

        ViewConfig nameOnly =
                nameOnlyConfig(cls);

        // An instance chip that is explicitly expanded should initially reveal the
        // complete instance. @Minor remains one switch in View Config, but starts ON;
        // users can turn it off instead of old/snapshot data looking half-empty.
        ViewConfig viewBase = ViewConfig.allWithMinorFields(cls)
                .setAddListener(true)
                .setThumb(true);

        ViewConfig initialSearch = initialConfigs == null
                || initialConfigs.search() == null
                ? nameOnly : initialConfigs.search();
        ViewConfig initialSort = initialConfigs == null
                || initialConfigs.sort() == null
                ? nameOnly : initialConfigs.sort();
        ViewConfig initialView = initialConfigs == null
                || initialConfigs.view() == null
                ? viewBase : initialConfigs.view();

        searchEditor =
                new ViewConfigEditor(initialSearch.copy(), true, sample,
                        FieldTableContributor.REORDERABLE);

        sortEditor =
                new ViewConfigEditor(initialSort.copy(), true, sample,
                        FieldTableContributor.REORDERABLE);

        viewEditor =
                new ViewConfigEditor(initialView.copy(), false, sample,
                        FieldTableContributor.REORDERABLE);
        // View, search and sort inherit recursion (#368); a quiz key does not.
        viewEditor.setConnectedFieldSelection(true);
        searchEditor.setConnectedFieldSelection(true);
        sortEditor.setConnectedFieldSelection(true);
        viewEditor.setInheritsRecursion(true);
        searchEditor.setInheritsRecursion(true);
        sortEditor.setInheritsRecursion(true);

        // Do this BEFORE installClassBranches(): that method intentionally folds the
        // visible rows back into a concrete config, so those rows must already be the
        // snapshot/model schema rather than reflection over WikidataDynamicObject.
        searchEditor.setFieldTypes(initialFieldTypes);
        sortEditor.setFieldTypes(initialFieldTypes);
        // Apply the entered ticks to the declared fields. Preserving the provisional
        // rows here would keep defaults read from a sample's older snapshot schema.
        viewEditor.setConfigRows(initialView, sample, initialFieldTypes, java.util.Set.of());
        applySchemas(searchEditor);
        applySchemas(sortEditor);
        applySchemas(viewEditor);

        for (SubtypeConfig subtype : this.subtypeConfigs) {
            if (subtype == null || subtype.typeName() == null) continue;
            ViewConfig defaultAdditional = additionalConfig(cls, subtype);
            ViewConfig noAdditional = ViewConfig.leaf().setCls(cls);
            ViewConfigEditor se = subtypeEditor(initialConfigs == null ? null
                    : initialConfigs.subtypeSearch().get(subtype.typeName()),
                    noAdditional, true, subtype);
            ViewConfigEditor so = subtypeEditor(initialConfigs == null ? null
                    : initialConfigs.subtypeSort().get(subtype.typeName()),
                    noAdditional, true, subtype);
            ViewConfigEditor ve = subtypeEditor(initialConfigs == null ? null
                    : initialConfigs.subtypeView().get(subtype.typeName()),
                    defaultAdditional, false, subtype);
            se.setHideMedia(true);
            so.setHideMedia(true);
            subtypeSearchEditors.put(subtype.typeName(), se);
            subtypeSortEditors.put(subtype.typeName(), so);
            subtypeViewEditors.put(subtype.typeName(), ve);
        }

        installClassBranches(searchEditor, subtypeSearchEditors);
        installClassBranches(sortEditor, subtypeSortEditors);
        installClassBranches(viewEditor, subtypeViewEditors);

        // Search / sort over an image is meaningless — hide MEDIA fields there. The
        // VIEW editor keeps them, so a portrait / flag can be shown or hidden on cards.
        searchEditor.setHideMedia(true);
        sortEditor.setHideMedia(true);
        sortEditor.setChangeListener(this::sortConfigurationChanged);

        debounceTimer =
                new javax.swing.Timer(
                        150,
                        e -> searchSync(searchField.getText()));

        debounceTimer.setRepeats(false);

        searchField.setBorder(
                BorderFactory.createTitledBorder("Search"));
        searchField.setToolTipText(
                "Prefix with = for an exact field-value match, for example =P39");
        searchField.setColumns(32);
        searchField.setPreferredSize(new Dimension(420, searchField.getPreferredSize().height));

        searchField.getDocument().addDocumentListener(
                new DocumentListener() {
                    @Override
                    public void insertUpdate(DocumentEvent e) {
                        asyncSearch();
                    }

                    @Override
                    public void removeUpdate(DocumentEvent e) {
                        asyncSearch();
                    }

                    @Override
                    public void changedUpdate(DocumentEvent e) {
                        asyncSearch();
                    }
                });

        JButton searchConfigButton = new JButton("Search Config...");

        backButton.setEnabled(false);

        JPanel top =
                new SearchToolBar(
                        backButton,
                        searchField,
                        searchConfigButton,
                        sortConfigButton,
                        sortButton,
                        restoreOrderButton,
                        viewConfigButton,
                        fieldHighlightBox);

        // In a narrow panel (e.g. the "Generated instances" split pane) the
        // toolbar's second row of buttons would otherwise be clipped and
        // unreachable. A horizontal-only scroll pane keeps every control
        // reachable while never stealing vertical room from the results.
        topControls = objectview.utils.swing.ScrollPaneUtils.horizontalOnly(top);
        add(topControls, BorderLayout.NORTH);

        resultsPanel.setLayout(
                new BoxLayout(resultsPanel, BoxLayout.Y_AXIS));

        resultsScroll.setPreferredSize(new Dimension(320, 160));
        resultsScroll.getVerticalScrollBar().setUnitIncrement(16);

        add(resultsScroll, BorderLayout.CENTER);

        searchConfigButton.addActionListener(e -> openSearchDialog());
        sortConfigButton.addActionListener(e -> openSortDialog());
        viewConfigButton.addActionListener(e -> openViewDialog());
        sortButton.addActionListener(e -> sortTargetPanels());
        restoreOrderButton.addActionListener(
                e -> restoreOriginalTargetOrder());

        fieldHighlightBox.addActionListener(e -> fieldHighlightChanged());
        updateTargetCapabilities();
    }

    private ViewConfig nameOnlyConfig(
            Class<? extends Viewable> cls) {

        ViewConfig cfg =
                ViewConfig.of(cls);

        cfg.setAllFields(false);
        cfg.setAddListener(false);
        cfg.setThumb(false);
        String displayKey = objectview.field.ViewableContractFieldSet.displayKey(cls);
        if (fieldPathSample != null) {
            displayKey = objectview.field.ViewableContractFieldSet.displayKey(
                    objectview.field.FieldSet.of(fieldPathSample));
        } else if (rootFieldTypes != null) {
            String schemaDisplayKey = null;
            for (String name : rootFieldTypes.fieldNames()) {
                FieldTypeSource.FieldTypeInfo info = rootFieldTypes.field(name);
                if (info != null && info.role() == objectview.field.FieldRole.DISPLAY) {
                    schemaDisplayKey = name;   // last-declared wins (no crash on duplicates)
                }
            }
            if (schemaDisplayKey != null) displayKey = schemaDisplayKey;
        }
        cfg.addField(displayKey, ViewConfig.leaf());

        return cfg;
    }

    private void rememberOriginalTargetsFromCurrentPanel() {
        originalViewables.clear();

        if (virtualList != null) {
            originalViewables.addAll(virtualList.items());
        }
    }

    /** Mutation controls follow semantic target capabilities, never Swing layout. */
    private void updateTargetCapabilities() {
        boolean dataBacked = virtualList != null;
        boolean configurable = virtualList instanceof ConfigurableVirtualizedContainer;
        sortConfigButton.setEnabled(dataBacked);
        sortButton.setEnabled(dataBacked);
        restoreOrderButton.setEnabled(dataBacked);
        viewConfigButton.setEnabled(configurable);
        String sortWhy = dataBacked ? null
                : "Sorting requires a data-backed ObjectView target";
        sortConfigButton.setToolTipText(sortWhy);
        sortButton.setToolTipText(sortWhy);
        restoreOrderButton.setToolTipText(sortWhy);
        viewConfigButton.setToolTipText(configurable ? null
                : "View configuration requires a configurable data-backed target");
        if (!dataBacked) sorted = false;
    }

    boolean sortAvailable() { return sortButton.isEnabled(); }
    boolean viewConfigurationAvailable() { return viewConfigButton.isEnabled(); }

    public ViewConfig getSearchConfig() {
        return searchEditor.getConfig();
    }

    public ViewConfig getSortConfig() {
        return sortEditor.getConfig();
    }

    public ViewConfig getViewConfig() {
        return viewEditor.getConfig();
    }

    private static java.util.Map<String, ViewConfig> configsOf(
            java.util.Map<String, ViewConfigEditor> editors) {
        java.util.Map<String, ViewConfig> result = new java.util.LinkedHashMap<>();
        editors.forEach((name, editor) -> result.put(name, editor.getConfig()));
        return result;
    }

    private void installClassBranches(
            ViewConfigEditor base,
            java.util.Map<String, ViewConfigEditor> subtypeEditors) {
        java.util.List<ViewConfigEditor.ClassBranch> branches =
                new java.util.ArrayList<>();
        for (SubtypeConfig subtype : subtypeConfigs) {
            ViewConfigEditor editor = subtypeEditors.get(subtype.typeName());
            if (editor == null) continue;
            @SuppressWarnings("unchecked")
            Class<? extends Viewable> type = subtype.sample() == null
                    ? Viewable.class
                    : (Class<? extends Viewable>) subtype.sample().getClass();
            branches.add(new ViewConfigEditor.ClassBranch(
                    subtype.typeName(), subtype.baseType(), type,
                    additionalFieldTypes(subtype), editor.getConfig()));
        }
        base.setClassBranches(branches);
    }

    private static FieldTypeSource additionalFieldTypes(SubtypeConfig subtype) {
        java.util.Set<String> fields = subtype.additionalFields() == null
                ? java.util.Set.of()
                : new java.util.LinkedHashSet<>(subtype.additionalFields());
        FieldTypeSource source = subtype.fieldTypes();
        return new FieldTypeSource() {
            @Override public FieldTypeSource.FieldTypeInfo field(String name) {
                if (objectview.field.ViewableContractFieldSet.DISPLAY_KEY.equals(name)
                        && !fields.contains(name)) {
                    return new FieldTypeSource.FieldTypeInfo(
                            "String", true, false, null, null, "Display label",
                            objectview.field.FieldRole.DISPLAY,
                            objectview.field.FieldKind.TEXT,
                            objectview.field.FieldKind.TEXT);
                }
                return fields.contains(name) && source != null
                        ? source.field(name) : null;
            }

            @Override public java.util.List<String> fieldNames() {
                java.util.List<String> names = new java.util.ArrayList<>(fields);
                // Same rule as every other field enumerator: offer the synthetic display
                // field ONLY when no real field is bound to DISPLAY (@DisplayField).
                boolean hasDisplay = source != null && fields.stream().anyMatch(n -> {
                    FieldTypeSource.FieldTypeInfo info = source.field(n);
                    return info != null
                            && info.role() == objectview.field.FieldRole.DISPLAY;
                });
                if (!hasDisplay
                        && !fields.contains(objectview.field.ViewableContractFieldSet.DISPLAY_KEY)) {
                    names.add(objectview.field.ViewableContractFieldSet.DISPLAY_KEY);
                }
                return java.util.List.copyOf(names);
            }
        };
    }

    private static ViewConfig additionalConfig(Class<? extends Viewable> cls, SubtypeConfig subtype) {
        ViewConfig config = ViewConfig.of(cls);
        config.setAllFields(false);
        java.util.Set<String> fields = subtype.additionalFields();
        if (fields != null) {
            for (String field : fields) {
                if (field != null && !field.isBlank()) {
                    var info = subtype.fieldTypes() == null ? null : subtype.fieldTypes().field(field);
                    if (info == null || !info.hiddenByDefault()) config.addField(field, ViewConfig.leaf());
                }
            }
        }
        return config;
    }

    private ViewConfigEditor subtypeEditor(
            ViewConfig retained, ViewConfig fallback, boolean selectionOnly,
            SubtypeConfig subtype) {
        ViewConfigEditor editor = new ViewConfigEditor(
                retained == null ? fallback : retained,
                selectionOnly, subtype.sample(), FieldTableContributor.REORDERABLE);
        editor.setConnectedFieldSelection(true);
        editor.setInheritsRecursion(true);
        editor.setFieldTypes(subtype.fieldTypes());
        applySchemas(editor);
        java.util.Set<String> hidden = new java.util.LinkedHashSet<>();
        if (subtype.fieldTypes() != null) {
            hidden.addAll(subtype.fieldTypes().fieldNames());
        }
        if (subtype.sample() != null) {
            for (java.lang.reflect.Field field :
                    ViewableAdapter.getAllFields(subtype.sample().getClass())) {
                hidden.add(field.getName());
            }
            objectview.field.ViewableContractFieldSet.fieldRefs().stream()
                    .map(objectview.field.FieldRef::name).forEach(hidden::add);
        }
        hidden.removeAll(subtype.additionalFields() == null
                ? java.util.Set.of() : subtype.additionalFields());
        editor.setHiddenFields(hidden);
        return editor;
    }

    private JComponent hierarchyEditor(ViewConfigEditor base) {
        return base;
    }

    private ViewConfig effectiveConfig(
            ViewConfigEditor baseEditor,
            java.util.Map<String, ViewConfigEditor> subtypeEditors,
            Viewable instance) {
        ViewConfig result = baseEditor.getConfig();
        java.util.Map<String, ViewConfig> branchConfigs =
                baseEditor.classBranchConfigs();
        for (SubtypeConfig subtype : subtypeConfigs) {
            if (instance != null && (subtype.applies() == null
                    || !subtype.applies().test(instance))) continue;
            ViewConfig extra = branchConfigs.get(subtype.typeName());
            if (extra == null) {
                ViewConfigEditor fallback = subtypeEditors.get(subtype.typeName());
                extra = fallback == null ? null : fallback.getConfig();
            }
            if (extra != null) result = result.withAdditionalFields(extra);
        }
        return result;
    }

    /** The single field-path boundary used by search, sorting and highlighting.
     * Schema-backed domains never inspect an instance to discover paths. */
    /**
     * The fields search actually looks at: the search config INTERSECTED with the
     * view config. Search can only match what the view shows, so a hit is always in
     * a field you can see — which is why there is no "hidden hit" to annotate.
     * Enforced here, at the single point of use, rather than by keeping two configs
     * in step behind the user's back.
     */
    private List<ViewableFieldPaths.PathInfo> searchPaths() {
        // Search configuration owns which field contents are searched. View
        // configuration owns their current presentation only: text, a link, or a
        // future renderer must not change whether the configured content is found.
        return configuredPaths(searchEditor, subtypeSearchEditors, true);
    }

    /** Complete subtype-aware path projection used by the active presentation. */
    public List<ViewableFieldPaths.PathInfo> viewPaths() {
        // Read straight off the literal ticks, base type and each subtype branch, so the
        // table's columns and the cards agree on what is ticked (directive 25: the view
        // config's shorthand is rewritten once, here, where the table receives it).
        java.util.function.Predicate<objectview.field.FieldRole> visibleRole =
                renderContext == null ? ignored -> true : renderContext::showsFieldRole;
        List<ViewableFieldPaths.PathInfo> paths = new ArrayList<>();
        if (rootFieldTypes != null) {
            objectview.plan.TypeShape root = objectview.plan.TypeShape.of(rootFieldTypes);
            paths.addAll(objectview.plan.LiteralPaths.leaves(
                    objectview.plan.ViewConfigDesugar.literal(viewEditor.getConfig(), root), root, visibleRole));
            java.util.Map<String, ViewConfig> branches = viewEditor.classBranchConfigs();
            for (SubtypeConfig subtype : subtypeConfigs) {
                ViewConfig config = branches.get(subtype.typeName());
                if (config == null) {
                    ViewConfigEditor editor = subtypeViewEditors.get(subtype.typeName());
                    config = editor == null ? null : editor.getConfig();
                }
                if (config == null || subtype.fieldTypes() == null) continue;
                objectview.plan.TypeShape shape =
                        objectview.plan.TypeShape.of(subtype.fieldTypes());
                paths.addAll(objectview.plan.LiteralPaths.leaves(
                        objectview.plan.ViewConfigDesugar.literal(config, shape), shape, visibleRole));
            }
        } else {
            objectview.plan.TypeShape shape = fieldPathSample != null
                    ? sampleTypeShape()
                    : objectview.plan.TypeShape.ofClass(viewEditor.getConfig().getCls());
            paths.addAll(objectview.plan.LiteralPaths.leaves(
                    objectview.plan.ViewConfigDesugar.literal(
                            effectiveConfig(viewEditor, subtypeViewEditors, null), shape),
                    shape, visibleRole));
        }
        java.util.LinkedHashMap<String, ViewableFieldPaths.PathInfo> unique =
                new java.util.LinkedHashMap<>();
        for (ViewableFieldPaths.PathInfo path : paths) {
            unique.putIfAbsent(path.dotted(), path);
        }
        return List.copyOf(unique.values());
    }

    private void applySchemas(ViewConfigEditor editor) {
        if (renderContext != null) {
            editor.setSchemas(renderContext::fieldSchema, renderContext::typeSchema);
        }
    }

    /** The type of the sample's class: its schema, never its values. */
    private objectview.plan.TypeShape sampleTypeShape() {
        return renderContext != null ? renderContext.shape(fieldPathSample)
                : objectview.plan.TypeShape.of(fieldPathSample, null, null);
    }

    private List<ViewableFieldPaths.PathInfo> configuredPaths(
            ViewConfigEditor baseEditor,
            java.util.Map<String, ViewConfigEditor> subtypeEditors,
            boolean excludeMedia) {
        // The selection's value paths, read off its literal ticks against the shape it
        // enters with: the base type's schema and each subtype's, or the sample/class.
        List<ViewableFieldPaths.PathInfo> paths = new ArrayList<>();
        if (rootFieldTypes != null) {
            paths.addAll(objectview.plan.LiteralPaths.selection(baseEditor.getConfig(),
                    objectview.plan.TypeShape.of(rootFieldTypes), excludeMedia));
            java.util.Map<String, ViewConfig> branches = baseEditor.classBranchConfigs();
            for (SubtypeConfig subtype : subtypeConfigs) {
                ViewConfig config = branches.get(subtype.typeName());
                if (config == null) {
                    ViewConfigEditor editor = subtypeEditors.get(subtype.typeName());
                    config = editor == null ? null : editor.getConfig();
                }
                if (config != null && subtype.fieldTypes() != null) {
                    paths.addAll(objectview.plan.LiteralPaths.selection(config,
                            objectview.plan.TypeShape.of(subtype.fieldTypes()), excludeMedia));
                }
            }
        } else {
            ViewConfig config = effectiveConfig(baseEditor, subtypeEditors, null);
            objectview.plan.TypeShape shape = fieldPathSample != null
                    ? sampleTypeShape()
                    : objectview.plan.TypeShape.ofClass(config.getCls());
            paths.addAll(objectview.plan.LiteralPaths.selection(config, shape, excludeMedia));
        }
        java.util.LinkedHashMap<String, ViewableFieldPaths.PathInfo> unique =
                new java.util.LinkedHashMap<>();
        for (ViewableFieldPaths.PathInfo path : paths) {
            unique.putIfAbsent(path.dotted(), path);
        }
        return List.copyOf(unique.values());
    }

    public ConfigState configState() {
        return new ConfigState(getSearchConfig(), getSortConfig(), getViewConfig(),
                classConfigs(searchEditor, subtypeSearchEditors),
                classConfigs(sortEditor, subtypeSortEditors),
                classConfigs(viewEditor, subtypeViewEditors));
    }

    public String searchText() {
        return searchField.getText();
    }

    public boolean searchFieldFocused() {
        return searchField.isFocusOwner();
    }

    public int searchCaretPosition() {
        return searchField.getCaretPosition();
    }

    public void restoreSearchFocus(boolean focused, int caretPosition) {
        if (!focused) return;
        searchField.setCaretPosition(Math.max(0,
                Math.min(caretPosition, searchField.getDocument().getLength())));
        searchField.requestFocusInWindow();
    }

    public boolean sorted() {
        return sorted;
    }

    /** Restore the transient state that is not part of the three field configs. */
    public void restoreInteraction(String query, boolean wasSorted) {
        if (wasSorted) sortTargetPanels();
        runCoordinatedSearch(query == null ? "" : query);
    }

    private static java.util.Map<String, ViewConfig> classConfigs(
            ViewConfigEditor base,
            java.util.Map<String, ViewConfigEditor> fallback) {
        java.util.Map<String, ViewConfig> branches = base.classBranchConfigs();
        return branches.isEmpty() ? configsOf(fallback) : branches;
    }

    public void setConfigListener(Consumer<ConfigState> listener) {
        this.configListener = listener;
    }

    private void notifyConfigChanged() {
        if (configListener != null) configListener.accept(configState());
    }

    private void openSearchDialog() {
        if (searchDialog == null) {
            searchDialog =
                    createDialog(
                            "Search Configuration",
                            hierarchyEditor(searchEditor),
                            this::refreshSearch);
        }

        searchDialog.setVisible(true);
    }

    private void openSortDialog() {
        if (sortDialog == null) {
            sortDialog =
                    createDialog(
                            "Sort Configuration",
                            hierarchyEditor(sortEditor),
                            this::applySort);
        }

        sortDialog.setVisible(true);
    }

    private void openViewDialog() {
        if (viewDialog == null) {
            JComponent content = hierarchyEditor(viewEditor);
            // The rendering-mode control (card / table / …) is a "how to view" choice, so it
            // sits atop the view-config editor when a searchable view supplies it.
            if (renderingModeControl != null) {
                JPanel wrapped = new JPanel(new java.awt.BorderLayout(0, 6));
                JPanel modeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
                modeRow.add(new JLabel("Rendering:"));
                modeRow.add(renderingModeControl);
                wrapped.add(modeRow, java.awt.BorderLayout.NORTH);
                wrapped.add(content, java.awt.BorderLayout.CENTER);
                content = wrapped;
            }
            viewDialog = createDialog("View Configuration", content, this::applyView);
        }

        viewDialog.setVisible(true);
    }

    private JComponent renderingModeControl;

    /** A "how to view" control (e.g. a card/table mode combo) shown atop the view-config
     *  dialog. Supplied by a searchable view that can swap its renderer; null hides it. */
    public void setRenderingModeControl(JComponent control) {
        this.renderingModeControl = control;
    }

    private JDialog createDialog(
            String title,
            JComponent content,
            Runnable onApply) {

        JDialog dialog =
                new JDialog(
                        SwingUtilities.getWindowAncestor(this),
                        title,
                        Dialog.ModalityType.MODELESS);

        dialog.setLayout(new BorderLayout(8, 8));
        dialog.add(content, BorderLayout.CENTER);

        JButton apply =
                new JButton("Apply");

        apply.addActionListener(e -> {
            onApply.run();
            dialog.setVisible(false);
        });

        JPanel buttonPanel =
                new JPanel(new FlowLayout(FlowLayout.RIGHT));

        buttonPanel.add(apply);
        dialog.add(buttonPanel, BorderLayout.SOUTH);

        dialog.setSize(800, 600);
        dialog.setLocationRelativeTo(this);

        return dialog;
    }

    private void asyncSearch() {
        if (suppressSearchEvents) {
            return;
        }
        debounceTimer.restart();
    }

    // ---- Coordinated (multi-section) search API ----------------------------

    /** Driven by a shared {@link MultiSearchBar}: hides this engine's own input
     *  + config toolbar (the bar owns those), while it keeps its own per-field
     *  results panel and per-panel navigation. */
    public void setCoordinated(boolean coordinated) {
        this.coordinated = coordinated;
        if (topControls != null) {
            topControls.setVisible(!coordinated);
        }
        if (coordinated) {
            setBorder(BorderFactory.createTitledBorder(sectionTypeName()));
            setVisible(false);
        } else {
            // SearchPanel instances also live in ordinary replaceable lists.  Do not
            // let the engine-only visibility used by MultiView leak into that mode:
            // its ExpandablePanel owns visibility by parenting, not by hiding the
            // body itself.
            setBorder(null);
            setVisible(true);
        }
    }

    /** Declares that this navigator is mounted in a container such as a tabbed
     * pane which exclusively owns child visibility. Package-private because the
     * shared search surface is the owner, not an application-level option. */
    void setNavigationVisibilityOwnedByContainer(boolean owned) {
        navigationVisibilityOwnedByContainer = owned;
    }

    /** Runs the query against this section without stealing navigation. Small
     * views complete immediately; a large first extraction publishes and renders
     * its results from the background worker's EDT completion callback. Keeps the
     * hidden field in sync so live-add re-search uses the right text. */
    public void runCoordinatedSearch(String query) {
        String normalized = query == null ? "" : query;
        if (coordinated && !navigationVisibilityOwnedByContainer) {
            setVisible(!normalized.isBlank());
        }
        suppressSearchEvents = true;
        try {
            searchField.setText(normalized);
        } finally {
            suppressSearchEvents = false;
        }
        clearHighlights();
        searchSync(normalized);
        revalidate();
        if (getParent() != null) getParent().revalidate();
    }

    /** Moving to a different search bar does not restart an unchanged search. */
    void syncCoordinatedQuery(String query) {
        if (!searchField.getText().equals(query)) runCoordinatedSearch(query);
    }

    /** Bound property for hosts that mark the tabs containing search matches. */
    public static final String HAS_SEARCH_HITS = "hasSearchHits";
    private boolean hasSearchHits;

    public boolean hasSearchHits() { return hasSearchHits; }

    boolean searchOpensFoldedCards() {
        return hasSearchHits && Boolean.TRUE.equals(appliedRootsFolded)
                && virtualList instanceof VirtualizedCardList;
    }

    private void hasSearchHits(boolean found) {
        boolean previous = hasSearchHits;
        hasSearchHits = found;
        firePropertyChange(HAS_SEARCH_HITS, previous, found);
    }

    /** The owning section's logical name, or {@code null} to infer a name. */
    private String sectionName;

    /** Sets the logical name used in hit navigation and configuration tabs. */
    public void sectionName(String name) {
        sectionName = name == null || name.isBlank() ? null : name;
    }

    /** The class this section searches (for the shared config's per-class tab). */
    public String sectionTypeName() {
        if (sectionName != null) return sectionName;
        // A dynamic object is a carrier, not the reader's class. Its semantic type
        // names the section (GraphConstraint, PositionReplacementExpansion, ...),
        // just as it names cards and references everywhere else in ObjectView.
        if (fieldPathSample != null && fieldPathSample.typeName() != null
                && !fieldPathSample.typeName().isBlank()) {
            return fieldPathSample.typeName();
        }
        return searchClass == null ? "" : searchClass.getSimpleName();
    }

    // Editors + apply hooks, so a single shared dialog (classes as roots) can
    // host every section's search/sort/view config and re-run on apply.
    public ViewConfigEditor searchEditor() { return searchEditor; }
    public ViewConfigEditor sortEditor() { return sortEditor; }
    public ViewConfigEditor viewEditor() { return viewEditor; }

    public void applySearch() { refreshSearch(); }
    public void applySort() {
        if (!hasUnappliedSortConfiguration()) return;
        sortTargetPanels();
        notifyConfigChanged();
    }
    public void applyView() {
        // View settings affect presentation alone. Keep the active search result
        // and reattach its marker to the new component without navigating to it.
        virtualNavigationGeneration++;
        clearCurrentOccurrenceMarker();
        applyViewConfig();
        if (currentVirtualGroup != null) {
            Viewable item = currentVirtualGroup.hits.get(currentVirtualGroup.index);
            currentHit = materializedComponent(item);
            if (currentHit != null) {
                JComponent row = selectCurrentMatch(currentHit, currentVirtualGroup,
                        resolvedCurrentMatch(currentVirtualGroup, item));
                currentHitRow = row != currentHit ? row : null;
            }
        }
        notifyConfigChanged();
    }

    public boolean hasUnappliedSortConfiguration() {
        java.util.List<String> current = sortConfigurationSignature();
        return !current.isEmpty() && !current.equals(appliedSortConfiguration);
    }

    public boolean isSortedByCurrentSortConfiguration() {
        java.util.List<String> current = sortConfigurationSignature();
        return sorted && !current.isEmpty() && current.equals(appliedSortConfiguration);
    }

    public void setSortConfigurationListener(Runnable listener) {
        sortConfigurationListener = listener;
    }

    private void sortConfigurationChanged() {
        if (sortConfigurationListener != null) sortConfigurationListener.run();
    }

    private java.util.List<String> sortConfigurationSignature() {
        return configuredPaths(
                sortEditor, subtypeSortEditors, true).stream()
                .map(path -> path.dotted() + "\u0000" + path.valueKind()
                        + "\u0000" + path.role())
                .toList();
    }

    /** Sets the field-highlight option from the shared bar and re-runs. */
    public void setFieldHighlight(boolean on) {
        if (fieldHighlightBox.isSelected() != on) {
            fieldHighlightBox.setSelected(on);
            fieldHighlightChanged();
        }
    }

    private void fieldHighlightChanged() {
        if (virtualList != null && !currentVirtualGroups.isEmpty()) {
            clearFieldHighlightsOnly();
            if (fieldHighlightBox.isSelected()) {
                highlightBuiltHits();
                if (currentVirtualGroup != null && currentHit != null) {
                    Viewable item = currentVirtualGroup.hits.get(
                            currentVirtualGroup.index);
                    JComponent row = selectCurrentMatch(
                            currentHit, currentVirtualGroup,
                            resolvedCurrentMatch(currentVirtualGroup, item));
                    currentHitRow = row != null && row != currentHit ? row : null;
                }
            }
            notifyConfigChanged();
            return;
        }
        refreshSearch();
    }

    private void refreshSearch() {
        clearHighlights();
        invalidateSearchIndex();
        searchSync(searchField.getText());
        notifyConfigChanged();
    }

    /**
     * Marks the index out of date. It is built by the next search and by nothing else.
     *
     * <p>Indexing a loaded domain is not free — 95 000 positions over 11 configured
     * paths is a million rows, 6.7 seconds and 225 MB — and it was being paid on the
     * EDT the moment a view was attached, again whenever a card was added or
     * re-rendered, and again on every configuration change. A reader who opens a
     * domain and never types has no use for it, and while it ran the window would not
     * even repaint: dragging the frame lagged and clicks on a chip were never
     * delivered. Deferring it to the first search costs a reader nothing they did not
     * ask for; the worker below keeps that first requested build off the EDT and
     * collapses a burst of card events into one current-generation publication.
     */
    private void invalidateSearchIndex() {
        searchIndexStale = true;
        indexGeneration++;
        if (indexWorker != null) {
            indexWorker.cancel(true);
            indexWorker = null;
        }
    }

    /** @return true when the current query can search a complete published index. */
    private boolean ensureSearchIndex() {
        if (!searchIndexStale) return true;
        // A virtual/data-backed target is searched directly from its complete
        // Viewable item list. Only ordinary component-backed targets need the
        // rendered-component index.
        if (virtualList == null) {
            searchAndSort.rebuildSearchIndex(
                    targetPanel,
                    searchPaths());
            searchIndexStale = false;
            return true;
        }

        // Asked before planning: while a build runs, every keystroke reaches here,
        // and planning walks every item of every searched path to decide what is
        // missing — a million identity lookups to redraw a label that already says
        // what this build is doing.
        if (indexWorker != null) {
            showIndexingStatus(pendingIndexReads);
            return false;
        }

        SearchAndSort.IndexWork work = searchAndSort.planIndex(
                virtualList.items(), searchPaths(), changedViewables);
        if (work.size() < BACKGROUND_INDEX_READS) {
            publishIndex(searchAndSort.extractIndex(work));
            return true;
        }

        long generation = indexGeneration;
        indexWorker = new SwingWorker<>() {
            @Override
            protected SearchAndSort.IndexDelta doInBackground() {
                return searchAndSort.extractIndex(work);
            }

            @Override
            protected void done() {
                if (indexWorker != this) return;
                if (isCancelled() || generation != indexGeneration) {
                    indexWorker = null;
                    if (!searchField.getText().isBlank()) {
                        searchSync(searchField.getText());
                    }
                    return;
                }
                try {
                    publishIndex(get());
                    searchSync(searchField.getText());
                    indexWorker = null;
                } catch (java.util.concurrent.CancellationException ignored) {
                    // A newer target, configuration, or mutation owns the next build.
                    indexWorker = null;
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    indexWorker = null;
                    showIndexingFailure();
                } catch (java.util.concurrent.ExecutionException ex) {
                    indexWorker = null;
                    // Reading a value while the event thread changes it is the one
                    // failure this worker can hit that says nothing about the data:
                    // the index is simply out of date, which it already declares, so
                    // the next search rebuilds instead of reporting a fault.
                    if (movedUnderneath(ex)) invalidateSearchIndex();
                    else showIndexingFailure();
                }
            }
        };
        pendingIndexReads = work.size();
        showIndexingStatus(pendingIndexReads);
        indexWorker.execute();
        return false;
    }

    /** Applies a completed extraction and marks the index current. */
    private void publishIndex(SearchAndSort.IndexDelta delta) {
        searchAndSort.applyIndex(delta);
        // Only worth asking which instances were re-read when some were: on a first
        // build the answer is every one of them, collected into a set to remove
        // nothing from an empty one.
        if (!changedViewables.isEmpty()) changedViewables.removeAll(delta.viewables());
        searchIndexStale = false;
    }

    private static boolean movedUnderneath(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.util.ConcurrentModificationException) return true;
        }
        return false;
    }

    private void showIndexingStatus(int reads) {
        beginResultsReplacement();
        JLabel status = new JLabel(String.format(
                "Preparing search text… (%,d field values)", reads));
        status.setName("search-indexing-status");
        status.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        resultsPanel.add(status);
        resultsPanel.revalidate();
        resultsPanel.repaint();
    }

    private void showIndexingFailure() {
        searchIndexStale = true;
        beginResultsReplacement();
        JLabel status = new JLabel("Could not prepare search text");
        status.setName("search-indexing-error");
        status.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        resultsPanel.add(status);
        resultsPanel.revalidate();
        resultsPanel.repaint();
    }

    long viewableSearchIndexRevision() {
        return searchAndSort.viewableSearchIndexRevision();
    }

    boolean indexingSearch() {
        return indexWorker != null;
    }

    /** Test observation: the hits as listed and navigated, in that order. */
    List<Viewable> currentHits() {
        List<Viewable> hits = new ArrayList<>();
        for (HitGroupQ group : currentVirtualGroups) hits.addAll(group.hits);
        return List.copyOf(hits);
    }

    private void searchSync(String query) {
        if (targetPanel == null) {
            return;
        }

        String text =
                normalize(query == null ? "" : query);
        exactMatch = text.startsWith("=");
        if (exactMatch) {
            text = normalize(text.substring(1));
        }

        clearHighlights();
        clearResults();
        // New query: drop the previous hit set. searchSyncVirtual repopulates it
        // for a non-empty query; an empty query leaves it cleared so stale hits
        // don't re-highlight on scroll.
        clearVirtualSearchState();

        if (text.isEmpty()) {
            return;
        }

        List<String> queryTokens =
                tokens(text);

        if (queryTokens.isEmpty()) {
            return;
        }

        // The one place that needs the index, and therefore the one place that pays
        // for it — after the query is known to be worth running.
        if (!ensureSearchIndex()) {
            return;
        }

        // Virtualized view: only the visible cards exist as components, so search
        // the DATA and navigate hits one at a time (building each card on demand).
        if (virtualList != null) {
            searchSyncVirtual(queryTokens);
            return;
        }

        Map<ViewableFieldPaths.PathInfo, List<Card>> matchesByField =
                searchAndSort.searchByPath(queryTokens, exactMatch);

        Map<FieldPath, HitGroup> groups =
                new LinkedHashMap<>();

        for (Map.Entry<ViewableFieldPaths.PathInfo, List<Card>> e
                : matchesByField.entrySet()) {

            HitGroup group =
                    new HitGroup(e.getKey().title());

            for (Card qp : e.getValue()) {
                if (!group.hits.contains(qp)) {
                    group.hits.add(qp);
                }

                highlightInstance(qp);
            }

            groups.put(e.getKey().path(), group);
        }

        if (fieldHighlightBox.isSelected()) {
            addFieldHighlights(
                    matchesByField,
                    groups,
                    queryTokens);
        }

        targetPanel.revalidate();
        targetPanel.repaint();

        showSearchResults(groups);
    }

    private void addFieldHighlights(
            Map<ViewableFieldPaths.PathInfo, List<Card>> matchesByField,
            Map<FieldPath, HitGroup> groups,
            List<String> queryTokens) {

        // Pre-pass: a match can sit inside a collapsed collection (e.g. a
        // Character's collapsed "episodes", or an Episode's "characters"). Expand
        // the collapsed collections on each matching card's matching path so the
        // rows render, then refresh those cards once — otherwise the hit can't be
        // highlighted or scrolled to.
        Set<Card> toRefresh =
                Collections.newSetFromMap(new IdentityHashMap<>());

        for (Map.Entry<ViewableFieldPaths.PathInfo, List<Card>> e
                : matchesByField.entrySet()) {
            ViewableFieldPaths.PathInfo fp = e.getKey();
            for (Card qp : e.getValue()) {
                if (qp.expandCollectionsOnPath(fp.path())) {
                    toRefresh.add(qp);
                }
            }
        }
        for (Card qp : toRefresh) {
            qp.refresh();
        }

        for (Map.Entry<ViewableFieldPaths.PathInfo, List<Card>> e
                : matchesByField.entrySet()) {

            ViewableFieldPaths.PathInfo fp = e.getKey();

            HitGroup group =
                    groups.get(fp.path());

            if (group == null) {
                continue;
            }

            for (Card qp : e.getValue()) {
                List<JComponent> fieldHits =
                        collectMatchingFieldRows(
                                qp,
                                fp.path(),
                                queryTokens);

                // The precise field rows ARE the hits — drop the coarse card
                // placeholder so a card with rows isn't counted (and navigated)
                // twice. If no rows were found (e.g. a text-only match), the card
                // stays as the hit.
                if (!fieldHits.isEmpty()) {
                    group.hits.remove(qp);
                }

                for (JComponent hit : fieldHits) {
                    if (!group.hits.contains(hit)) {
                        group.hits.add(hit);
                    }

                }

                highlightTextRecursively(
                        qp,
                        fp.path(),
                        queryTokens);
            }
        }
    }

    /** Tints every hit of the current query that is currently materialized.
     *  Components built later are brought up to date by the container's generic
     *  materialization listener. */
    private void highlightBuiltHits() {
        if (virtualList == null) {
            return;
        }

        // Revealing a path may refresh/re-register a virtual component. Snapshot the
        // live map before doing that work; mutating it inside forEachMaterialized is
        // both unsafe (table mode threw ConcurrentModificationException) and could
        // skip a later visible card.
        List<java.util.Map.Entry<Viewable, JComponent>> built = new ArrayList<>();
        virtualList.forEachMaterialized((item, component) ->
                built.add(java.util.Map.entry(item, component)));
        for (java.util.Map.Entry<Viewable, JComponent> entry : built) {
            if (virtualHits.contains(entry.getKey())) {
                applyQueryHighlights(entry.getKey(), entry.getValue(), true);
            }
        }
    }

    /** Makes one newly materialized matching instance self-contained. This is
     * query-wide work and runs once when the query or component changes—not once
     * for every Next/Previous gesture. */
    private void applyQueryHighlights(
            Viewable item, JComponent component, boolean refreshExisting) {
        if (!(component instanceof RenderedInstanceHost host)) return;
        List<HitGroupQ> groups = matchingGroups(item);
        for (HitGroupQ group : groups) {
            host.revealPath(group.fieldPath.path());
        }
        // Expansion may already have been banked for this object before its existing
        // component was refreshed, so every visible matching host gets one rebuild.
        if (refreshExisting && !groups.isEmpty()) host.refreshRenderedContent();
        highlightInstance(component);
        if (!fieldHighlightBox.isSelected()) return;
        for (HitGroupQ group : groups) {
            List<JComponent> fieldHits = collectMatchingFieldRows(
                    component, group.fieldPath.path(), group.queryTokens);
            if (fieldHits.isEmpty()) {
                addHiddenHitBadge(component, group.title);
                continue;
            }
            highlightTextRecursively(
                    component, group.fieldPath.path(), group.queryTokens);
        }
    }

    /** Changes only the current occurrence marker. Query tint, expansion and text
     * highlights were established by {@link #applyQueryHighlights}; repeating those
     * subtree walks here made a single Next gesture proportional to the whole card. */
    private JComponent selectCurrentMatch(
            JComponent component, HitGroupQ group,
            SearchAndSort.ValueMatch match) {
        if (!(component instanceof RenderedInstanceHost host)
                || group == null || match == null) return null;
        FieldPath renderedPath = match.renderedPath() == null
                ? group.fieldPath.path() : match.renderedPath();
        if (!renderedPath.equals(group.fieldPath.path())
                && host.revealPath(renderedPath)) {
            host.refreshRenderedContent();
        }
        Component scope = component;
        if (!match.collectionMembers().isEmpty()) {
            Component member = host.revealPathMember(
                    renderedPath, match.collectionMembers());
            if (member != null) scope = member;
        }
        // A virtualized nested member may have been constructed by the reveal above,
        // after the card received its query-wide decoration. Bring only that exact
        // member subtree up to date; never re-walk the containing 40k-member card.
        if (scope != component && fieldHighlightBox.isSelected()) {
            highlightTextRecursively(
                    scope, renderedPath, group.queryTokens);
        }
        List<JComponent> rows = collectMatchingFieldRows(
                scope, renderedPath, group.queryTokens);
        if (rows.isEmpty()) return null;
        int occurrence = match.collectionMembers().isEmpty()
                ? match.occurrence() : 0;
        JComponent selected = rows.get(Math.min(occurrence, rows.size() - 1));
        if (!fieldHighlightBox.isSelected()) return selected;
        if (selected instanceof TextBlock block) {
            block.selectMatchingOccurrence(
                    renderedPath, group.queryTokens,
                    exactMatch, occurrence);
        } else if (selected instanceof TextRow row) {
            row.selectMatchingOccurrence(group.queryTokens, exactMatch, occurrence);
        }
        return selected;
    }

    private List<HitGroupQ> matchingGroups(Viewable item) {
        return virtualGroupsByItem.getOrDefault(item, List.of());
    }

    private void clearVirtualSearchState() {
        virtualNavigationGeneration++;
        virtualHits.clear();
        currentVirtualGroups = List.of();
        currentVirtualGroup = null;
        virtualGroupsByItem = Map.of();
    }

    /** Tints ONE rendered instance. Card or table row: both are RenderedInstanceHosts,
     *  so the search never asks which layout it is looking at. */
    private void highlightInstance(JComponent component) {
        if (!(component instanceof RenderedInstanceHost host)) {
            return;
        }

        // A virtual component's tint is derived from virtualHits and restored by
        // the materialization listener. Holding the component here after the
        // virtual list evicts it would retain its entire subtree while scrolling.
        // Non-virtual targets already retain every component, and still need the
        // ordinary remember/restore path.
        if (virtualList == null) {
            remember(component);
        }
        host.setHighlightColor(CARD_HIT_BACKGROUND);
    }

    /** Adds presentation-neutral hidden-hit feedback. Cards honor the GridBag
     *  constraint; the lightweight column row recognizes non-cell children as
     *  overlays and positions the same label itself. */
    private void addHiddenHitBadge(
            JComponent panel,
            String fieldTitle) {

        Object existing =
                panel.getClientProperty(HIDDEN_HIT_BADGE_PROPERTY);

        if (existing instanceof JLabel label) {
            label.setText(label.getText() + ", " + fieldTitle);
            return;
        }

        remember(panel);

        JLabel badge =
                new JLabel("hidden hit: " + fieldTitle);

        badge.setForeground(HIDDEN_HIT_BADGE_COLOR);
        badge.setFont(badge.getFont().deriveFont(Font.ITALIC));

        panel.putClientProperty(HIDDEN_HIT_BADGE_PROPERTY, badge);

        panel.add(
                badge,
                GridBagUtils.weighted(
                        0,
                        panel.getComponentCount(),
                        1.0,
                        0.0,
                        GridBagConstraints.NORTHWEST,
                        GridBagConstraints.HORIZONTAL,
                        new Insets(2, 8, 2, 2)));
        panel.revalidate();
        panel.repaint();
    }

    private List<JComponent> collectMatchingFieldRows(
            Component root,
            FieldPath selectedPath,
            List<String> queryTokens) {

        List<JComponent> hits =
                new ArrayList<>();

        collectMatchingFieldRows(
                root,
                selectedPath,
                queryTokens,
                hits);

        // An expanded collection header is not a concrete occurrence while matching
        // rows are built, but it remains the honest field-level address when the
        // relevant member is virtualized or belongs to another concurrently matched
        // group. Do not turn that state back into a "hidden hit" badge.
        if (hits.isEmpty()) {
            JComponent header = expandedCollectionHeader(root, selectedPath);
            if (header != null) hits.add(header);
        }

        return hits;
    }

    private JComponent expandedCollectionHeader(
            Component root, FieldPath selectedPath) {
        // The header addresses its collection and every field below its members.
        if (root instanceof CollectionHeader header
                && header.isExpanded()
                && header.getClientProperty(FIELD_PATH_PROPERTY) instanceof FieldPath path
                && selectedPath.startsWith(path)) return header;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                JComponent found = expandedCollectionHeader(child, selectedPath);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void collectMatchingFieldRows(
            Component root,
            FieldPath selectedPath,
            List<String> queryTokens,
            List<JComponent> hits) {

        if (root instanceof TextBlock block) {
            if (block.hasMatchingRow(selectedPath, queryTokens, exactMatch)) {
                replaceAncestorWithDescendantIfNeeded(block, hits);
            }

            return;
        }

        if (root instanceof TextRow row) {
            if (row.represents(selectedPath)
                    && row.matchesRenderedText(queryTokens, exactMatch)) {
                replaceAncestorWithDescendantIfNeeded(row, hits);
            }
            return;
        }

        if (root instanceof JComponent jc) {
            Object pathObj =
                    jc.getClientProperty(FIELD_PATH_PROPERTY);

            Object val =
                    jc.getClientProperty(FIELD_VALUE_PROPERTY);

            if (!(jc instanceof CollectionHeader header && header.isExpanded())
                    && pathObj instanceof FieldPath rowPath
                    && rowPath.equals(selectedPath)
                    && matchesWithTokens(val, queryTokens)) {

                replaceAncestorWithDescendantIfNeeded(jc, hits);
            }
        }

        if (root instanceof Container ct) {
            for (Component child : ct.getComponents()) {
                collectMatchingFieldRows(
                        child,
                        selectedPath,
                        queryTokens,
                        hits);
            }
        }
    }

    private void replaceAncestorWithDescendantIfNeeded(
            JComponent candidate,
            List<JComponent> hits) {

        for (Iterator<JComponent> it = hits.iterator(); it.hasNext();) {
            JComponent existing =
                    it.next();

            if (SwingUtilities.isDescendingFrom(candidate, existing)) {
                it.remove();
                break;
            }

            if (SwingUtilities.isDescendingFrom(existing, candidate)) {
                return;
            }
        }

        hits.add(candidate);
    }

    private void showSearchResults(Map<FieldPath, HitGroup> groups) {
        beginResultsReplacement();

        JComponent first =
                null;

        for (HitGroup g : groups.values()) {
            if (g.hits.isEmpty()) {
                continue;
            }

            addHitGroupRow(g);

            if (first == null) {
                first = g.hits.get(0);
                g.index = 0;
                g.updateLabel();
            }
        }

        resultsPanel.revalidate();
        resultsPanel.repaint();

        hasSearchHits(first != null);
        if (first != null) {
            markCurrentHit(first);
            scrollTo(first);
        }
    }

    /** Repaints the view while keeping the current search and its navigation in place. */
    private void applyViewConfig() {
        if (targetPanel == null || !(virtualList instanceof ConfigurableVirtualizedContainer configurable)) {
            return;
        }
        // The choice travels in this view's own config, which every card reads. A change
        // forgets the choices made by hand on this view's cards only: a coordinated view
        // shares its context with sections that keep their own setting.
        Boolean rootsFolded = viewEditor.rootsFoldedChoice();
        if (renderContext != null && rootsFolded != null
                && !rootsFolded.equals(appliedRootsFolded)) {
            renderContext.forgetCardChoices(virtualList.items());
            if (rootsFolded && currentVirtualGroup != null) {
                renderContext.setExpanded(currentVirtualGroup.hits.get(currentVirtualGroup.index), true);
            }
        }
        appliedRootsFolded = rootsFolded;
        configurable.setViewConfigResolver(q -> effectiveConfig(
                viewEditor, subtypeViewEditors, q));
    }

    private void restoreOriginalTargetOrder() {
        sorted = false;
        appliedSortConfiguration = null;
        sortConfigurationChanged();

        if (virtualList == null) return;
        virtualList.setItems(originalViewables);
        if (renderContext != null) renderContext.setSelectionOrder(originalViewables);
        maybeRefreshSearch();
    }

    private void maybeRefreshSearch() {
        if (!searchField.getText().isBlank()) {
            asyncSearch();
        }
    }

    private boolean matchesWithTokens(
            Object value,
            List<String> tokens) {

        if (value == null) {
            return false;
        }

        if (value instanceof Collection<?> c) {
            for (Object item : c) {
                if (matchesWithTokens(item, tokens)) {
                    return true;
                }
            }

            return false;
        }

        if (value instanceof Map<?, ?> m) {
            for (Object item : m.values()) {
                if (matchesWithTokens(item, tokens)) {
                    return true;
                }
            }

            return false;
        }

        String s =
                normalize(value instanceof Viewable q
                                  ? q.getName()
                                  : value.toString());

        return exactMatch
                ? s.equals(String.join(" ", tokens))
                : tokens.stream().allMatch(s::contains);
    }

    private String normalize(String s) {
        return s == null ? "" : s.toLowerCase().trim();
    }

    private List<String> tokens(String t) {
        String phrase = normalize(t);
        return phrase.isBlank() ? List.of() : List.of(phrase);
    }

    private void highlightTextRecursively(
            Component root,
            FieldPath selectedPath,
            List<String> queryTokens) {

        if (root instanceof TextBlock block) {
            if (block.hasMatchingRow(selectedPath, queryTokens, exactMatch)) {
                remember(block);
                block.setHighlightTokens(selectedPath, queryTokens);
            }

            return;
        }

        if (root instanceof TextRow row) {
            if (row.represents(selectedPath)) {
                remember(row);
                row.setHighlightTokens(queryTokens);
            }
            return;
        }

        if (root instanceof JComponent jc) {
            Object pathObj =
                    jc.getClientProperty(FIELD_PATH_PROPERTY);

            boolean isSelectedField =
                    pathObj instanceof FieldPath rowPath
                            && rowPath.equals(selectedPath);

            if (isSelectedField) {
                highlightLabelsUnder(jc, queryTokens);
                return;
            }
        }

        if (root instanceof Container ct) {
            for (Component child : ct.getComponents()) {
                highlightTextRecursively(
                        child,
                        selectedPath,
                        queryTokens);
            }
        }
    }

    private void highlightLabelsUnder(
            Component root,
            List<String> queryTokens) {

        if (root instanceof TextRow row) {
            remember(row);
            row.setHighlightTokens(queryTokens);
            return;
        }

        if (root instanceof JLabel lbl) {
            highlightLabelText(lbl, queryTokens);
        }

        if (root instanceof Container ct) {
            for (Component child : ct.getComponents()) {
                highlightLabelsUnder(child, queryTokens);
            }
        }
    }

    private void highlightLabelText(
            JLabel lbl,
            List<String> queryTokens) {

        String restoreText =
                (String) lbl.getClientProperty(OLD_LABEL_TEXT_PROPERTY);

        if (restoreText == null) {
            restoreText = lbl.getText();
            lbl.putClientProperty(OLD_LABEL_TEXT_PROPERTY, restoreText);
        }

        String plain =
                null;

        Object value =
                lbl.getClientProperty(FIELD_VALUE_PROPERTY);

        if (value instanceof String s) {
            plain = s;
        }

        if (plain == null) {
            plain = stripHtml(lbl.getText());
        }

        if (plain == null || plain.isBlank()) {
            return;
        }

        String highlighted =
                highlightTokens(plain, queryTokens);

        if (!highlighted.equals(escapeHtml(plain))) {
            remember(lbl);
            lbl.setText("<html><span>"
                                + highlighted
                                + "</span></html>");
        }
    }

    private String stripHtml(String s) {
        if (s == null) {
            return "";
        }

        if (!s.trim().toLowerCase().startsWith("<html")) {
            return s;
        }

        StringBuilder sb =
                new StringBuilder(s.length());

        boolean inTag =
                false;

        for (int i = 0; i < s.length(); i++) {
            char ch =
                    s.charAt(i);

            if (ch == '<') {
                inTag = true;
            } else if (ch == '>') {
                inTag = false;
            } else if (!inTag) {
                sb.append(ch);
            }
        }

        return sb.toString()
                 .replace("&lt;", "<")
                 .replace("&gt;", ">")
                 .replace("&amp;", "&")
                 .replace("&quot;", "\"")
                 .trim();
    }

    private String highlightTokens(
            String text,
            List<String> toks) {

        if (toks.isEmpty() || text.isEmpty()) {
            return escapeHtml(text);
        }

        String lower =
                text.toLowerCase();

        boolean[] mark =
                new boolean[text.length()];

        for (String tok : toks) {
            int idx =
                    0;

            while ((idx = lower.indexOf(tok, idx)) >= 0) {
                for (int i = idx;
                     i < idx + tok.length() && i < mark.length;
                     i++) {

                    mark[i] = true;
                }

                idx += Math.max(1, tok.length());
            }
        }

        StringBuilder sb =
                new StringBuilder();

        String color =
                String.format(
                        "rgb(%d,%d,%d)",
                        TEXT_HIGHLIGHT_BACKGROUND.getRed(),
                        TEXT_HIGHLIGHT_BACKGROUND.getGreen(),
                        TEXT_HIGHLIGHT_BACKGROUND.getBlue());

        boolean open =
                false;

        for (int i = 0; i < text.length(); i++) {
            if (mark[i] && !open) {
                sb.append("<span style='background-color:")
                  .append(color)
                  .append(";'>");

                open = true;
            } else if (!mark[i] && open) {
                sb.append("</span>");
                open = false;
            }

            sb.append(escapeChar(text.charAt(i)));
        }

        if (open) {
            sb.append("</span>");
        }

        return sb.toString();
    }

    private String escapeHtml(String s) {
        if (s == null) {
            return "";
        }

        StringBuilder sb =
                new StringBuilder();

        for (char c : s.toCharArray()) {
            sb.append(escapeChar(c));
        }

        return sb.toString();
    }

    private String escapeChar(char c) {
        return switch (c) {
            case '<' -> "&lt;";
            case '>' -> "&gt;";
            case '&' -> "&amp;";
            case '"' -> "&quot;";
            default -> String.valueOf(c);
        };
    }

    private void remember(JComponent c) {
        if (Boolean.TRUE.equals(
                c.getClientProperty("quiz.search.remembered"))) {
            return;
        }

        rememberedSearchComponents.add(c);

        c.putClientProperty("quiz.search.remembered", true);
        c.putClientProperty(OLD_BORDER_PROPERTY, c.getBorder());
        c.putClientProperty(OLD_BACKGROUND_PROPERTY, c.getBackground());
        c.putClientProperty(OLD_OPAQUE_PROPERTY, c.isOpaque());

        if (c instanceof JLabel l) {
            c.putClientProperty(OLD_FOREGROUND_PROPERTY, l.getForeground());
        }
    }

    private void clearHighlights() {
        currentHit =
                null;
        currentHitRow = null;
        // Whole-instance tint in a virtual presentation is data-derived, not
        // remembered component state. Clear only the components that still
        // exist; evicted components are deliberately not retained by SearchPanel.
        if (virtualList != null) {
            virtualList.forEachMaterialized((item, component) -> {
                if (component instanceof RenderedInstanceHost host) {
                    host.setHighlightColor(null);
                }
            });
        }
        // NOTE: virtualHits is NOT cleared here — clearHighlights fires on every
        // navigate-between-hits, but the hit set belongs to the whole QUERY, so a
        // card rebuilt on scroll-back can be re-highlighted. It's reset per query
        // in searchSync (and repopulated by searchSyncVirtual).

        if (rememberedSearchComponents.isEmpty()) {
            return;
        }

        for (JComponent component
                : new ArrayList<>(rememberedSearchComponents)) {

            restoreRememberedComponent(component);
        }

        rememberedSearchComponents.clear();

        if (targetPanel != null) {
            targetPanel.revalidate();
            targetPanel.repaint();
        }
    }

    /** Removes field text decoration without changing the addressed match, its
     *  expanded route, or the viewport. The Highlight checkbox is presentation;
     *  it must not become a navigation command. */
    private void clearFieldHighlightsOnly() {
        if (rememberedSearchComponents.isEmpty()) return;
        for (JComponent component : new ArrayList<>(rememberedSearchComponents)) {
            restoreRememberedComponent(component);
        }
        rememberedSearchComponents.clear();
        if (targetPanel != null) {
            targetPanel.revalidate();
            targetPanel.repaint();
        }
    }

    private void restoreRememberedComponent(JComponent jc) {
        if (jc instanceof TextRow row) {
            row.clearHighlight();
        }

        if (jc instanceof TextBlock block) {
            block.clearHighlight();
        }

        Object badge =
                jc.getClientProperty(HIDDEN_HIT_BADGE_PROPERTY);

        if (badge instanceof JLabel label) {
            jc.remove(label);
            jc.putClientProperty(HIDDEN_HIT_BADGE_PROPERTY, null);
            jc.revalidate();
        }

        if (!Boolean.TRUE.equals(
                jc.getClientProperty("quiz.search.remembered"))) {
            return;
        }

        Object oldBorder =
                jc.getClientProperty(OLD_BORDER_PROPERTY);

        Object oldBackground =
                jc.getClientProperty(OLD_BACKGROUND_PROPERTY);

        Object oldOpaque =
                jc.getClientProperty(OLD_OPAQUE_PROPERTY);

        Object oldForeground =
                jc.getClientProperty(OLD_FOREGROUND_PROPERTY);

        Object oldText =
                jc.getClientProperty(OLD_LABEL_TEXT_PROPERTY);

        jc.setBorder(oldBorder instanceof Border b ? b : null);

        if (oldBackground instanceof Color color) {
            jc.setBackground(color);
        }

        if (oldOpaque instanceof Boolean opaque) {
            jc.setOpaque(opaque);
        }

        if (jc instanceof JLabel lbl) {
            if (oldForeground instanceof Color color) {
                lbl.setForeground(color);
            }

            if (oldText instanceof String s) {
                lbl.setText(s);
            }
        }

        if (jc instanceof RenderedInstanceHost host) {
            host.setHighlightColor(null);
        }

        jc.putClientProperty("quiz.search.remembered", null);
        jc.putClientProperty(OLD_BORDER_PROPERTY, null);
        jc.putClientProperty(OLD_BACKGROUND_PROPERTY, null);
        jc.putClientProperty(OLD_OPAQUE_PROPERTY, null);
        jc.putClientProperty(OLD_FOREGROUND_PROPERTY, null);
        jc.putClientProperty(OLD_LABEL_TEXT_PROPERTY, null);
    }

    /*
     * Full clear is kept for debugging/future reset actions. It is no longer
     * used on every keypress because it walks the whole component tree.
     */
    @SuppressWarnings("unused")
    private void clearHighlightsDeep(Component c) {
        if (c instanceof JComponent jc) {
            restoreRememberedComponent(jc);
        }

        if (c instanceof Container ct) {
            for (Component child : ct.getComponents()) {
                clearHighlightsDeep(child);
            }
        }
    }

    private void markCurrentHit(JComponent c) {
        if (currentHit != null) {
            restoreBorderOnly(currentHit);
        }

        currentHit =
                c;
    }

    private void restoreBorderOnly(JComponent c) {
        Object o =
                c.getClientProperty(OLD_BORDER_PROPERTY);

        c.setBorder(o instanceof Border b ? b : null);
        c.repaint();
    }

    private boolean containsImagePane(Component c) {
        if (c instanceof ImagePane) {
            return true;
        }

        if (c instanceof Container ct) {
            for (Component child : ct.getComponents()) {
                if (containsImagePane(child)) {
                    return true;
                }
            }
        }

        return false;
    }

    private void scrollTo(JComponent c) {
        if (targetScrollPane == null || c == null) {
            return;
        }
        // Deferred: revealing a hit inside a collapsed collection rebuilds/
        // relayouts the card, so the component's bounds aren't final on this
        // pass — converting them now would scroll to a stale (often zero)
        // position. Run after the pending layout so the hit lands in view.
        SwingUtilities.invokeLater(() -> {
            if (c.getParent() == null) {
                return;
            }
            scrollToNow(c);
        });
    }

    private void scrollToNow(JComponent c) {
        if (targetPanel == null || c == null || c.getParent() == null) return;
        Rectangle selected = c instanceof TextBlock block
                ? block.selectedOccurrenceBounds()
                : c instanceof TextRow row ? row.selectedOccurrenceBounds() : null;
        Rectangle local = selected != null ? selected
                : new Rectangle(0, 0, c.getWidth(), c.getHeight());
        Rectangle rect = SwingUtilities.convertRectangle(c, local, targetPanel);
        rect.y -= 24;
        rect.height += 48;
        targetPanel.scrollRectToVisible(rect);
    }

    private void clearResults() {
        beginResultsReplacement();
        hasSearchHits(false);
        resultsPanel.revalidate();
        resultsPanel.repaint();
    }

    /** A new query owns a new navigation list. Retaining the old list's viewport
     *  can put a narrower result entirely above the visible area: its card is then
     *  correctly highlighted while the navigation panel appears empty. */
    private void beginResultsReplacement() {
        resultsPanel.removeAll();
        resultsScroll.getViewport().setViewPosition(new Point(0, 0));
    }

    private void addHitGroupRow(HitGroup g) {
        JPanel row =
                new JPanel(new BorderLayout(4, 0));

        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));

        g.label =
                new JLabel();

        g.updateLabel();

        JButton prevBtn =
                new JButton("<");

        JButton nextBtn =
                new JButton(">");

        prevBtn.setMargin(new Insets(2, 4, 2, 4));
        nextBtn.setMargin(new Insets(2, 4, 2, 4));

        prevBtn.addActionListener(e -> navigate(g, -1));
        nextBtn.addActionListener(e -> navigate(g, 1));

        JPanel navPanel =
                new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));

        navPanel.add(prevBtn);
        navPanel.add(nextBtn);

        row.add(g.label, BorderLayout.CENTER);
        row.add(navPanel, BorderLayout.EAST);

        resultsPanel.add(row);
    }

    /** Reveals this engine's owner only when the reader explicitly navigates a hit. */
    public void onHitNavigation(Runnable reveal) {
        onHitNavigation = reveal;
    }

    private void navigate(HitGroup g, int delta) {
        if (g.hits.isEmpty()) {
            return;
        }

        onHitNavigation.run();
        g.index =
                Math.floorMod(g.index + delta, g.hits.size());

        g.updateLabel();

        JComponent target =
                g.hits.get(g.index);

        markCurrentHit(target);
        scrollTo(target);
    }

    // --- Virtualized (data-centric) search: hits are viewables, navigated one at
    // a time; each card is built on demand by the VirtualizedCardList. ---

    /**
     * Lists and navigates hits in the order the reader sees them.
     *
     * <p>The index answers WHICH rows match, from their text; the list answers in
     * which order they are read. Keeping those apart is why sorting — which changes
     * no text at all — no longer rebuilds the whole index behind a sort of 95 000
     * rows. The index depends on the item set and the searched paths, and on nothing
     * else.
     */
    /** The shown items by identity, with the position each is read at. */
    private Map<Viewable, Integer> shownPositions() {
        Map<Viewable, Integer> position = new java.util.IdentityHashMap<>();
        if (virtualList == null) return position;
        List<Viewable> items = virtualList.items();
        for (int i = 0; i < items.size(); i++) position.putIfAbsent(items.get(i), i);
        return position;
    }

    private Map<ViewableFieldPaths.PathInfo, List<Viewable>> inDisplayOrder(
            Map<ViewableFieldPaths.PathInfo, List<Viewable>> matchesByField,
            Map<Viewable, Integer> position) {
        if (matchesByField.isEmpty() || virtualList == null) {
            return matchesByField;
        }
        // An item no longer in the list keeps its relative order at the end rather
        // than disappearing: a stale hit is visible, not silently dropped.
        Comparator<Viewable> byPosition = Comparator.comparingInt(
                hit -> position.getOrDefault(hit, Integer.MAX_VALUE));
        Map<ViewableFieldPaths.PathInfo, List<Viewable>> ordered = new LinkedHashMap<>();
        matchesByField.forEach((path, hits) ->
                ordered.put(path, hits.stream().sorted(byPosition).toList()));
        return ordered;
    }

    private void searchSyncVirtual(List<String> queryTokens) {
        // One walk of the shown list answers both questions asked of it: which items
        // are in scope, and in which order their hits are read.
        Map<Viewable, Integer> shown = shownPositions();
        Map<ViewableFieldPaths.PathInfo, List<Viewable>> matchesByField = inDisplayOrder(
                searchAndSort.searchIndexedViewables(
                        queryTokens, exactMatch, searchPaths(), shown.keySet()),
                shown);

        // Remember the hits so a card rebuilt on scroll-back gets re-highlighted.
        clearVirtualSearchState();

        Map<FieldPath, HitGroupQ> groups = new LinkedHashMap<>();

        for (Map.Entry<ViewableFieldPaths.PathInfo, List<Viewable>> e
                : matchesByField.entrySet()) {
            ViewableFieldPaths.PathInfo path = e.getKey();
            HitGroupQ g = new HitGroupQ(
                    path.title(),
                    path,
                    queryTokens);
            for (Viewable hit : e.getValue()) {
                List<SearchAndSort.ValueMatch> matches =
                        searchAndSort.matchingIndexedValues(
                        hit, path, queryTokens, exactMatch);
                g.hits.add(hit);
                g.matches.put(hit, matches);
            }
            if (!g.hits.isEmpty()) groups.put(path.path(), g);
        }
        groups.values().forEach(group -> virtualHits.addAll(group.hits));

        // Expansion belongs to each matching card, not to whichever logical hit is
        // currently navigated. Record it without materializing off-screen cards; they
        // will be born already open when virtualization scrolls them into view.
        if (renderContext != null) {
            for (HitGroupQ group : groups.values()) {
                if (group.fieldPath == null) continue;
                for (Viewable hit : group.hits) {
                    renderContext.revealPath(hit, group.fieldPath.path());
                }
            }
        }

        showSearchResultsVirtual(groups);
    }

    private void showSearchResultsVirtual(Map<FieldPath, HitGroupQ> groups) {
        beginResultsReplacement();
        currentVirtualGroups = List.copyOf(groups.values());
        IdentityHashMap<Viewable, List<HitGroupQ>> byItem = new IdentityHashMap<>();
        for (HitGroupQ group : currentVirtualGroups) {
            if (group.fieldPath == null) continue;
            for (Viewable hit : group.hits) {
                byItem.computeIfAbsent(hit, ignored -> new ArrayList<>()).add(group);
            }
        }
        byItem.replaceAll((ignored, value) -> List.copyOf(value));
        virtualGroupsByItem = Collections.unmodifiableMap(byItem);

        // Query-wide decoration is established once. Navigation below changes only
        // the current occurrence marker; fresh virtual components receive the same
        // stable decoration from the materialization listener.
        highlightBuiltHits();

        HitGroupQ first = null;
        for (HitGroupQ g : groups.values()) {
            if (g.hits.isEmpty()) {
                continue;
            }
            addHitGroupRowVirtual(g);
            if (first == null) {
                first = g;
            }
        }

        resultsPanel.revalidate();
        resultsPanel.repaint();

        hasSearchHits(first != null);
        if (first != null) {
            first.index = 0;
            first.updateLabel();
            navigateToCurrentVirtual(first);
        }
    }

    private void addHitGroupRowVirtual(HitGroupQ g) {
        JPanel row = new JPanel(new BorderLayout(4, 0));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));

        g.label = new JLabel();
        g.updateLabel();

        JButton prevBtn = new JButton("<");
        JButton nextBtn = new JButton(">");
        prevBtn.setMargin(new Insets(2, 4, 2, 4));
        nextBtn.setMargin(new Insets(2, 4, 2, 4));
        prevBtn.addActionListener(e -> navigateVirtual(g, -1));
        nextBtn.addActionListener(e -> navigateVirtual(g, 1));

        JPanel navPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        navPanel.add(prevBtn);
        navPanel.add(nextBtn);

        row.add(g.label, BorderLayout.CENTER);
        row.add(navPanel, BorderLayout.EAST);

        resultsPanel.add(row);
    }

    private void navigateVirtual(HitGroupQ g, int delta) {
        if (g.hits.isEmpty()) {
            return;
        }
        // One step is one MATCH, not one card: stepping inside a card walks its own
        // matches before moving on, so 26 values in one collection are 26 stops.
        onHitNavigation.run();
        g.step(delta);
        g.updateLabel();
        navigateToCurrentVirtual(g);
    }

    /**
     * Reveals the current data hit through the target container. A grouped card
     * target expands/materializes its card; a search-aware presentation such as
     * the table selects its field cell and matching collection/map entry.
     */
    private void navigateToCurrentVirtual(HitGroupQ g) {
        long navigation = ++virtualNavigationGeneration;
        clearCurrentOccurrenceMarker();
        currentVirtualGroup = g;

        Viewable q = g.hits.get(g.index);
        SearchAndSort.ValueMatch match = resolvedCurrentMatch(g, q);
        if (renderContext != null && match != null) {
            // A recursive inline collection can be deeper than the finite field
            // path used by the search index. The resolved match retains those
            // additional member identities; bank their disclosure state before
            // materializing the card, just as revealPath does for the finite part.
            for (Viewable member : match.collectionMembers()) {
                renderContext.setExpanded(member, true);
            }
        }
        JComponent card = virtualList instanceof SearchNavigableContainer navigable
                ? navigable.revealSearchHit(q, g.fieldPath, g.queryTokens)
                : virtualList.navigateToTop(q);

        if (card == null) {
            return;
        }

        JComponent row = selectCurrentMatch(card, g, match);

        currentHit = card;
        currentHitRow = row != null && row != card ? row : null;

        targetPanel.revalidate();
        targetPanel.repaint();
        scrollToCurrentVirtual(
                q, g, match, navigation, card, currentHitRow);
    }

    private SearchAndSort.ValueMatch resolvedCurrentMatch(
            HitGroupQ group, Viewable item) {
        SearchAndSort.ValueMatch indexed = group.currentMatch();
        if (indexed == null) return null;
        List<SearchAndSort.ValueMatch> resolved = group.resolvedMatches.get(item);
        if (resolved == null) {
            resolved = searchAndSort.matchingValues(
                    item, group.fieldPath, group.queryTokens, exactMatch);
            group.resolvedMatches.put(item, resolved);
        }
        return indexed.occurrence() < resolved.size()
                ? resolved.get(indexed.occurrence()) : indexed;
    }

    private void clearCurrentOccurrenceMarker() {
        if (currentHitRow instanceof TextBlock block) {
            block.clearSelectedSearchOccurrence();
        } else if (currentHitRow instanceof TextRow row) {
            row.clearSelectedSearchOccurrence();
        }
        currentHit = null;
        currentHitRow = null;
    }

    /** Resolve the component again after layout. A virtual list may replace the card
     * between the navigation gesture and this deferred turn, so retaining the first
     * row component is not a stable address for the hit. */
    private void scrollToCurrentVirtual(
            Viewable item, HitGroupQ group, SearchAndSort.ValueMatch match,
            long navigation, JComponent expectedCard, JComponent expectedRow) {
        SwingUtilities.invokeLater(() -> {
            if (navigation != virtualNavigationGeneration) return;
            JComponent liveCard = materializedComponent(item);
            if (liveCard == null) {
                virtualList.navigateToTop(item);
                SwingUtilities.invokeLater(() -> scrollToCurrentVirtualNow(
                        item, group, match, navigation, expectedCard, expectedRow));
                return;
            }
            scrollToCurrentVirtualNow(
                    item, group, match, navigation, expectedCard, expectedRow);
        });
    }

    private void scrollToCurrentVirtualNow(
            Viewable item, HitGroupQ group, SearchAndSort.ValueMatch match,
            long navigation, JComponent expectedCard, JComponent expectedRow) {
        if (navigation != virtualNavigationGeneration) return;
        JComponent liveCard = materializedComponent(item);
        if (liveCard == null) return;
        JComponent liveRow = expectedRow;
        if (liveCard != expectedCard || liveRow == null
                || !SwingUtilities.isDescendingFrom(liveRow, liveCard)) {
            // Only a component replacement pays another subtree lookup. The usual
            // path retains the exact row selected synchronously above.
            applyQueryHighlights(item, liveCard, false);
            liveRow = selectCurrentMatch(liveCard, group, match);
        }
        currentHit = liveCard;
        currentHitRow = liveRow != null && liveRow != liveCard ? liveRow : null;
        if (currentHitRow != null) scrollToNow(currentHitRow);
        targetPanel.revalidate();
        targetPanel.repaint();
    }

    private JComponent materializedComponent(Viewable item) {
        if (virtualList == null || item == null) return null;
        JComponent[] found = new JComponent[1];
        virtualList.forEachMaterialized((candidate, component) -> {
            if (candidate == item) found[0] = component;
        });
        return found[0];
    }

    private static class HitGroupQ {
        final String title;
        final List<Viewable> hits = new ArrayList<>();
        final ViewableFieldPaths.PathInfo fieldPath;
        final List<String> queryTokens;
        int index = 0;
        /**
         * Which match WITHIN the current item, because one card can match many times:
         * a collection of 349 positions held 26 values containing "king", and all of
         * them reported as the single hit "head of state". Counted from the VALUES
         * rather than the rendered rows — a virtualized collection has built twenty of
         * its forty thousand rows, so components can only enumerate what is on screen.
         */
        int occurrence = 0;
        final IdentityHashMap<Viewable, List<SearchAndSort.ValueMatch>> matches =
                new IdentityHashMap<>();
        /** Exact identity routes are expensive and needed only for a navigated card. */
        final IdentityHashMap<Viewable, List<SearchAndSort.ValueMatch>> resolvedMatches =
                new IdentityHashMap<>();
        JLabel label;

        int countFor(Viewable q) {
            return matches.getOrDefault(q, List.of()).size();
        }

        SearchAndSort.ValueMatch currentMatch() {
            if (hits.isEmpty()) return null;
            List<SearchAndSort.ValueMatch> values = matches.get(hits.get(index));
            return values == null || occurrence < 0 || occurrence >= values.size()
                    ? null : values.get(occurrence);
        }

        int total() {
            int n = 0;
            for (Viewable q : hits) n += countFor(q);
            return n;
        }

        /** 1-based position of the current match across the whole group. */
        int position() {
            int n = 0;
            for (int i = 0; i < index && i < hits.size(); i++) n += countFor(hits.get(i));
            return n + occurrence + 1;
        }

        /** Steps one match, rolling into the next or previous item at the ends. */
        void step(int delta) {
            if (hits.isEmpty()) return;
            index = Math.floorMod(index, hits.size());
            if (delta >= 0) {
                if (occurrence + 1 < countFor(hits.get(index))) {
                    occurrence++;
                } else {
                    index = Math.floorMod(index + 1, hits.size());
                    occurrence = 0;
                }
                return;
            }
            if (occurrence > 0) {
                occurrence--;
            } else {
                index = Math.floorMod(index - 1, hits.size());
                occurrence = countFor(hits.get(index)) - 1;
            }
        }

        HitGroupQ(
                String title,
                ViewableFieldPaths.PathInfo fieldPath,
                List<String> queryTokens) {
            this.title = title;
            this.fieldPath = fieldPath;
            this.queryTokens = List.copyOf(queryTokens);
        }

        void updateLabel() {
            if (label != null) {
                int displayIndex = hits.isEmpty() ? 0 : position();
                label.setText(title + " (" + displayIndex + "/" + total() + ")");
            }
        }
    }

    private static class HitGroup {
        final String title;
        final List<JComponent> hits =
                new ArrayList<>();

        int index =
                0;

        JLabel label;

        HitGroup(String title) {
            this.title = title;
        }

        void updateLabel() {
            if (label != null) {
                int displayIndex =
                        hits.isEmpty() ? 0 : index + 1;

                label.setText(
                        title
                                + " ("
                                + displayIndex
                                + "/"
                                + hits.size()
                                + ")");
            }
        }
    }
}

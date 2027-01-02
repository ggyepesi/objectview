package objectview.viewconfig;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.field.FieldPath;
import objectview.field.FieldRole;
import objectview.field.FieldSet;
import objectview.field.ViewableContractFieldSet;
import objectview.utils.swing.WrapLayout;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellEditor;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Swing orchestration layer for editing a {@link ViewConfig} or selecting fields.
 *
 * <p>Field discovery is delegated to {@link FieldRowSource}; presentation and
 * interaction are delegated to {@link FieldTableContributor}. This class owns only
 * editor state, JTable behavior, nested editor dialogs and conversion back to
 * {@link ViewConfig}.
 */
public class ViewConfigEditor extends JPanel {

    private ViewConfig sourceConfig;
    // The config as it entered, kept until the editor's shape is final: a schema
    // installed after construction (setFieldTypes) can name fields the sample or class
    // did not, and the entered shorthand must be rewritten against that, not lost.
    private ViewConfig enteredConfig;
    private final JButton fieldTabsButton = new JButton("Arrange field tabs…");
    private final boolean nestedDefaultNameOnly;
    private final boolean minorOnly;
    private Viewable sample;
    private final FieldTableContributor contributor;

    private FieldRowSource rowSource;
    private Set<String> hiddenFields = Set.of();
    // Contextual exclusions are different from schema-hidden fields: their rows stay
    // in allRows so changing the context can reveal the user's unchanged selection
    // again, but they are absent from both the table and the effective ViewConfig.
    private Set<FieldPath> excludedFieldPaths = Set.of();
    private FieldTypeSource typeSource;
    private boolean hideMedia;
    private java.util.List<ClassBranch> classBranches = java.util.List.of();
    private static final String CLASS_BRANCH_PREFIX = "@subtype:";

    // Inline collapsible nesting: references expand in place instead of a dialog.
    // On for a single-select ConfigFieldRowSource table (pick-one / coverage); the
    // multi-check config editors keep the Expand dialog until stage 2.
    private boolean treeMode;
    private final Set<FieldPath> expandedPaths = new java.util.HashSet<>();
    // The whole discovered tree; `rows` is the currently VISIBLE subset of it.
    private final List<RowState> allRows = new ArrayList<>();
    // Defaults may inherit a recursive projection (#368), but an explicitly authored
    // child configuration always wins and may continue to any depth. The tree is built
    // lazily: a collapsed, unconfigured branch has no child rows until it is expanded.
    private boolean inheritsRecursion;
    // View, search and sort select connected field trees. A nested/object row is a
    // branch switch, never a value on its own: it is active only while some nested
    // choice is remembered. Switching it off suppresses (and persists) those choices;
    // it does not erase them. Finite pickers such as quiz-key editors keep their own
    // independent endpoint semantics.
    private boolean connectedFieldSelection;

    private final List<RowState> rows = new ArrayList<>();
    private final RowTableModel tableModel = new RowTableModel();
    private final JTable table = new JTable(tableModel) {
        @Override
        public void changeSelection(int rowIndex, int columnIndex,
                                    boolean toggle, boolean extend) {
            // Clicking a move-target must NOT move the highlight: the highlighted row
            // is the move SOURCE, and it has to survive the click that places it.
            if (columnIndex >= 0 && cols != null) {
                int m = convertColumnIndexToModel(columnIndex);
                if (m >= 0 && m < cols.size()) {
                    ColKind k = cols.get(m).kind;
                    if (k == ColKind.TREE
                            || k == ColKind.MOVE_BEFORE
                            || k == ColKind.MOVE_AFTER) {
                        return;
                    }
                }
            }
            super.changeSelection(rowIndex, columnIndex, toggle, extend);
        }
    };
    private final JCheckBox allMinorFieldsBox =
            new JCheckBox("Show minor fields");
    private final JPanel fieldControls =
            new JPanel(new WrapLayout(FlowLayout.LEFT, 5, 5));
    // Whether the view's top-level cards start as captions only (#407). Offered only by
    // the editor of a view's own View config; a presentation setting, never a tick.
    private final JCheckBox rootsFoldedBox =
            new JCheckBox("Top-level cards: captions only");
    private final JCheckBox emptyFieldsBox =
            new JCheckBox("Show empty fields");
    private final JPanel rootsFoldedBar =
            new JPanel(new FlowLayout(FlowLayout.LEFT));
    private boolean offersRootsFolded;

    private List<Col> cols;
    private Runnable changeListener;

    // ---- construction ------------------------------------------------------

    public ViewConfigEditor(ViewConfig config) {
        this(config, false, false, null,
                FieldTableContributor.DEFAULT,
                ConfigFieldRowSource.INSTANCE);
    }

    public ViewConfigEditor(ViewConfig config,
                            boolean nestedDefaultNameOnly) {
        this(config, nestedDefaultNameOnly, false, null,
                FieldTableContributor.DEFAULT,
                ConfigFieldRowSource.INSTANCE);
    }

    /** Dynamic: enumerate {@code sample}'s map-held fields. */
    public ViewConfigEditor(ViewConfig config,
                            Viewable sample) {
        this(config, false, false, sample,
                FieldTableContributor.DEFAULT,
                ConfigFieldRowSource.INSTANCE);
    }

    public ViewConfigEditor(ViewConfig config,
                            boolean nestedDefaultNameOnly,
                            Viewable sample) {
        this(config, nestedDefaultNameOnly, false, sample,
                FieldTableContributor.DEFAULT,
                ConfigFieldRowSource.INSTANCE);
    }

    public ViewConfigEditor(ViewConfig config,
                            FieldTableContributor contributor) {
        this(config, false, false, null,
                contributor,
                ConfigFieldRowSource.INSTANCE);
    }

    public ViewConfigEditor(ViewConfig config,
                            Viewable sample,
                            FieldTableContributor contributor) {
        this(config, false, false, sample,
                contributor,
                ConfigFieldRowSource.INSTANCE);
    }

    public ViewConfigEditor(ViewConfig config,
                            boolean nestedDefaultNameOnly,
                            Viewable sample,
                            FieldTableContributor contributor) {
        this(config, nestedDefaultNameOnly, false, sample,
                contributor,
                ConfigFieldRowSource.INSTANCE);
    }

    /**
     * Creates a path-row table. Call {@link #setPathRows} to supply its rows.
     */
    public ViewConfigEditor(FieldTableContributor contributor) {
        this(new ViewConfig(), false, false, null,
                contributor,
                new PathFieldRowSource(List.of(), Set.of(), null));
    }

    /**
     * Advanced constructor allowing a custom row source.
     */
    public ViewConfigEditor(ViewConfig config,
                            boolean nestedDefaultNameOnly,
                            Viewable sample,
                            FieldTableContributor contributor,
                            FieldRowSource rowSource) {
        this(config, nestedDefaultNameOnly, false, sample,
                contributor, rowSource);
    }

    private ViewConfigEditor(ViewConfig config,
                             boolean nestedDefaultNameOnly,
                             boolean minorOnly,
                             Viewable sample,
                             FieldTableContributor contributor,
                             FieldRowSource rowSource) {
        this.nestedDefaultNameOnly = nestedDefaultNameOnly;
        this.minorOnly = minorOnly;
        this.sample = sample;
        this.enteredConfig = config == null ? new ViewConfig() : config.copy();
        this.sourceConfig = literal(enteredConfig);
        this.contributor = contributor == null
                ? FieldTableContributor.DEFAULT
                : contributor;
        this.rowSource = rowSource == null
                ? ConfigFieldRowSource.INSTANCE
                : rowSource;
        // Inline tree for every config-source table — multi-check (search/sort/view)
        // and single-select (pick-one/coverage) alike, so a field looks the same in
        // all of them. A path-row table stays flat.
        this.treeMode = this.rowSource instanceof ConfigFieldRowSource;
        this.cols = buildColumns();

        // JTable was constructed before `cols` existed.
        tableModel.fireTableStructureChanged();

        setLayout(new BorderLayout(8, 8));

        // The row source controls availability; the reader controls the current choice.
        allMinorFieldsBox.addActionListener(e -> {
            if (treeMode) {
                if (allMinorFieldsBox.isSelected()) {
                    expandedPaths.add(FieldRow.minorBlockPath());
                } else {
                    expandedPaths.remove(FieldRow.minorBlockPath());
                }
                rebuildVisible();
            } else {
                tableModel.fireTableDataChanged();
            }
            fireConfigChanged();
        });
        fieldControls.add(allMinorFieldsBox);
        if (offersBulkSelection()) {
            JButton selectAll = new JButton("Select all shown");
            selectAll.setToolTipText("Tick the fields shown in the tree. Open a branch to include its fields.");
            selectAll.addActionListener(e -> changeShownFields(true));
            fieldControls.add(selectAll);
            JButton deselectAll = new JButton("Deselect all shown");
            deselectAll.setToolTipText("Untick the fields shown in the tree. Folded fields keep their choices.");
            deselectAll.addActionListener(e -> changeShownFields(false));
            fieldControls.add(deselectAll);
        }
        rootsFoldedBox.setToolTipText("Show each top-level card as its caption only; "
                + "click a caption to open that card.");
        rootsFoldedBox.addActionListener(e -> fireConfigChanged());
        rootsFoldedBar.add(rootsFoldedBox);
        emptyFieldsBox.setToolTipText(
                "Show selected blank values and collections with zero members.");
        emptyFieldsBox.setSelected(enteredConfig.showsEmptyFields());
        emptyFieldsBox.addActionListener(e -> fireConfigChanged());
        rootsFoldedBar.add(emptyFieldsBox);
        fieldTabsButton.setVisible(false);
        fieldTabsButton.addActionListener(event -> configureTabs());
        fieldControls.add(fieldTabsButton);
        rootsFoldedBar.setVisible(false);
        JPanel north = new JPanel(new BorderLayout());
        north.add(rootsFoldedBar, BorderLayout.NORTH);
        north.add(fieldControls, BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);
        updateMinorFieldsBar();

        rebuildRows(false);

        table.setRowHeight(28);
        table.setFillsViewportHeight(true);

        boolean singleMode = this.contributor.selectionMode()
                == FieldTableContributor.SelectionMode.SINGLE;
        // Reorder makes the highlighted row the move source, so its highlight must be
        // single-row too (checkboxes still drive multi 'use' independently).
        if (singleMode || this.contributor.showReorder()) {
            table.setSelectionMode(
                    ListSelectionModel.SINGLE_SELECTION);
            table.getSelectionModel()
                    .addListSelectionListener(e -> {
                        if (e.getValueIsAdjusting()) {
                            return;
                        }
                        if (this.contributor.showReorder()) {
                            // The before/after targets follow the selected source.
                            table.repaint();
                        }
                        if (singleMode) {
                            fireConfigChanged();
                        }
                    });
        }

        installColumns();

        table.setDefaultRenderer(
                Object.class,
                new RowRenderer(
                        table.getDefaultRenderer(Object.class)));
        table.setDefaultRenderer(
                Boolean.class,
                new RowRenderer(
                        table.getDefaultRenderer(Boolean.class)));

        add(new JScrollPane(table), BorderLayout.CENTER);
    }

    // ---- row-source configuration -----------------------------------------

    public void setChangeListener(Runnable changeListener) {
        this.changeListener = changeListener;
    }

    public void setHiddenFields(Set<String> fieldNames) {
        hiddenFields = fieldNames == null
                ? Set.of()
                : Set.copyOf(fieldNames);
        rebuildRows(true);
    }

    /**
     * Omits exact field paths (and their descendants) from this editor's visible and
     * effective configuration without forgetting their checked state. This is for a
     * consumer-specific rule such as hiding the field that defines a grouping the
     * consumer is asking about; it does not change the field schema itself.
     */
    public void setExcludedFieldPaths(Set<FieldPath> paths) {
        if (paths == null || paths.isEmpty()) {
            excludedFieldPaths = Set.of();
        } else {
            java.util.LinkedHashSet<FieldPath> normalized =
                    new java.util.LinkedHashSet<>();
            for (FieldPath path : paths) {
                if (path != null && !path.isRoot()) normalized.add(path);
            }
            excludedFieldPaths = Set.copyOf(normalized);
        }
        if (treeMode) rebuildVisible();
        else rebuildRows(true);
        fireConfigChanged();
    }

    // The schemas the sample's type is read from when no field-type source is given:
    // the sample's own schema and a declared type's by name (a nested field's target).
    private java.util.function.Function<Viewable, objectview.field.FieldSchema>
            valueSchemas = value -> null;
    private java.util.function.Function<String, objectview.field.FieldSchema>
            typeSchemas = type -> null;

    /** The schemas behind the sample: an instance's own and a declared type's by name.
     * The entered config is rewritten against them, as for {@link #setFieldTypes}. */
    public void setSchemas(
            java.util.function.Function<Viewable, objectview.field.FieldSchema> valueSchemas,
            java.util.function.Function<String, objectview.field.FieldSchema> typeSchemas) {
        this.valueSchemas = valueSchemas == null ? value -> null : valueSchemas;
        this.typeSchemas = typeSchemas == null ? type -> null : typeSchemas;
        sourceConfig = literal(enteredConfig == null ? sourceConfig : enteredConfig);
        // The rows were read without these schemas; their states are not the config's.
        rebuildRows(false, allMinorFieldsBox.isSelected());
        updateMinorFieldsBar();
    }

    public void setFieldTypes(FieldTypeSource source) {
        typeSource = source;
        // The schema can name the DISPLAY field and fields a sample did not carry:
        // rewrite the entered config against it. Rows already shown keep their state.
        sourceConfig = literal(enteredConfig == null ? sourceConfig : enteredConfig);
        rebuildRows(true);
        // The schema may declare minor fields the construction sample did not carry.
        updateMinorFieldsBar();
    }

    /**
     * Directive 25 at the editor's boundary: a config entering the editor is rewritten
     * into plain ticks against the shape the editor shows, so a row is ticked exactly
     * when the config ticks its path, and the config the editor emits is literal.
     * Subtype-branch entries are this editor's own synthetic keys and are kept as given.
     */
    private ViewConfig literal(ViewConfig config) {
        objectview.plan.TypeShape shape = editorShape(config);   // null: explicit ticks only
        java.util.Map<String, ViewConfig> branches = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, ViewConfig> entry : config.getFields().entrySet()) {
            if (entry.getKey().startsWith(CLASS_BRANCH_PREFIX)) {
                branches.put(entry.getKey(), entry.getValue());
            }
        }
        ViewConfig plain = config.copy();
        branches.keySet().forEach(plain.getFields()::remove);
        // A selection editor (search, sort, quiz key) never ticks below an object it
        // includes; the View editor's default ticks each object's DISPLAY.
        ViewConfig literal = nestedDefaultNameOnly
                ? objectview.plan.ViewConfigDesugar.selection(plain, shape)
                : objectview.plan.ViewConfigDesugar.literal(plain, shape, inheritsRecursion);
        // A View, search or sort editor admits no object without a nested choice; the
        // one conversion of an older config that ticked one alone.
        if (connectedFieldSelection) objectview.plan.ViewConfigDesugar.connected(literal, shape);
        branches.forEach(literal::addField);
        return literal;
    }

    private objectview.plan.TypeShape editorShape(ViewConfig config) {
        if (typeSource != null && !typeSource.fieldNames().isEmpty()) {
            return objectview.plan.TypeShape.of(typeSource);
        }
        // The sample names its type; its schema (or class) is the shape, never its values.
        if (sample != null) {
            return objectview.plan.TypeShape.of(sample, valueSchemas.apply(sample), typeSchemas);
        }
        return config == null || config.getCls() == null
                ? null : objectview.plan.TypeShape.ofClass(config.getCls());
    }

    public void setHideMedia(boolean hideMedia) {
        this.hideMedia = hideMedia;
        rebuildRows(true);
    }

    /** One subtype rendered as a virtual expandable branch in this editor's ordinary
     * field tree. Its config remains separate from the base config. */
    public record ClassBranch(
            String name,
            String baseName,
            Class<? extends Viewable> type,
            FieldTypeSource fieldTypes,
            ViewConfig config) {
        public ClassBranch {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("class branch name must not be blank");
            }
            type = type == null ? Viewable.class : type;
            config = config == null ? new ViewConfig() : config.copy();
        }
    }

    /** Adds subtype branches to the SAME inline table as ordinary/nested fields. */
    public void setClassBranches(java.util.List<ClassBranch> branches) {
        ViewConfig base = getConfig();
        classBranches = branches == null ? java.util.List.of()
                : java.util.List.copyOf(branches);

        java.util.Map<String, ViewConfig> configs = new java.util.LinkedHashMap<>();
        for (ClassBranch branch : classBranches) {
            configs.put(branch.name(), branch.config().copy());
        }
        for (ClassBranch branch : classBranches) {
            ViewConfig parent = configs.get(branch.baseName());
            (parent == null ? base : parent).addField(
                    classBranchKey(branch.name()), configs.get(branch.name()));
        }

        sourceConfig = base;
        enteredConfig = base;
        rowSource = classBranches.isEmpty()
                ? ConfigFieldRowSource.INSTANCE
                : new ClassHierarchyFieldRowSource(classBranches);
        expandedPaths.clear();
        refreshForRowSource();
        rebuildRows(false);
        table.clearSelection();
    }

    /** Current subtype-only configs, keyed by semantic class name. */
    public java.util.Map<String, ViewConfig> classBranchConfigs() {
        if (classBranches.isEmpty()) return java.util.Map.of();
        ViewConfig combined = buildConfigIncludingClassBranches();
        java.util.Map<String, ViewConfig> result = new java.util.LinkedHashMap<>();
        collectClassBranchConfigs(combined, result);
        return java.util.Map.copyOf(result);
    }

    /**
     * Replaces the row source with an explicit dotted-path source.
     */
    public void setPathRows(List<FieldPath> paths,
                            Set<String> hiddenTop,
                            Function<FieldPath, String> typeLabelForPath) {
        rowSource = new PathFieldRowSource(
                paths,
                hiddenTop,
                typeLabelForPath);
        refreshForRowSource();
        rebuildRows(false);
        table.clearSelection();
    }

    /**
     * Switches to config-based enumeration for a new type — the shared reflective /
     * dynamic discovery ({@link ConfigFieldRowSource}) so the field set, order and
     * type labels match the search/sort/view editors. For the single-select coverage /
     * picker table, which then renders references as an inline collapsible tree.
     */
    public void setConfigRows(ViewConfig config,
                              Viewable sample,
                              FieldTypeSource types,
                              Set<String> hidden) {
        this.sample = sample;
        this.typeSource = types;
        this.enteredConfig = config == null ? new ViewConfig() : config.copy();
        this.sourceConfig = literal(enteredConfig);
        if (enteredConfig.rootsFolded() != null) {
            rootsFoldedBox.setSelected(enteredConfig.rootsFolded());
        }
        emptyFieldsBox.setSelected(enteredConfig.showsEmptyFields());
        this.hiddenFields = hidden == null ? Set.of() : Set.copyOf(hidden);
        this.rowSource = ConfigFieldRowSource.INSTANCE;
        this.expandedPaths.clear();
        refreshForRowSource();
        rebuildRows(false);
        table.clearSelection();
    }

    /** Re-derive everything that depends on the row-source TYPE after a switch: tree
     *  vs flat mode, the column set (a tree adds the disclosure gutter and drops the
     *  Expand column), and the table's structure — otherwise {@link #rebuildRows}
     *  branches on a stale {@code treeMode} and the columns stay stale. */
    private void refreshForRowSource() {
        this.treeMode = rowSource instanceof ConfigFieldRowSource
                || rowSource instanceof ClassHierarchyFieldRowSource;
        this.cols = buildColumns();
        tableModel.fireTableStructureChanged();
        installColumns();
        updateMinorFieldsBar();
    }

    /** Refreshes availability from the row source while keeping the reader's choice. */
    private void updateMinorFieldsBar() {
        boolean governs = !minorOnly && usesConfigRows();
        FieldRowContext context = rowContext();
        // Undecidable (no sample, no declared field types) keeps the bar available: a
        // false answer there means "cannot tell", not "there are none".
        // One top-level gate governs the schema-derived minor rows in every editor.
        allMinorFieldsBox.setVisible(governs
                && (!ConfigFieldRowSource.INSTANCE.minorFieldsDecidable(context)
                    || ConfigFieldRowSource.INSTANCE.hasMinorFields(context)));
        fieldControls.setVisible(allMinorFieldsBox.isVisible() || offersBulkSelection() || fieldTabsButton.isVisible());
        // A table that does not govern minor fields must not emit a stale choice.
        if (!governs) allMinorFieldsBox.setSelected(false);
        revalidate();
        repaint();
    }

    private boolean usesConfigRows() {
        return rowSource instanceof ConfigFieldRowSource
                || rowSource instanceof ClassHierarchyFieldRowSource;
    }

    /** Visible for tests: whether the current row source renders as an inline tree
     *  (recomputed on every row-source switch). */
    boolean inTreeMode() {
        return treeMode;
    }

    /** Visible for tests: whether the "All minor fields" bar is currently shown. */
    boolean minorFieldsBarVisible() {
        return allMinorFieldsBox.isVisible();
    }

    private FieldRowContext rowContext() {
        // A dynamic sample's schema still says which top-level fields exist. Keep the
        // live value as well: it is the only place a polymorphic field carries its
        // concrete child type (for example List<Viewable> containing a linked source).
        // ConfigFieldRowSource overlays the schema, so an arbitrary map value still
        // cannot invent a field; the value only completes a declared object's shape.
        if ((typeSource == null || typeSource.fieldNames().isEmpty())
                && sample != null && !objectview.field.FieldSet.declaresItsFields(sample)) {
            return new FieldRowContext(sourceConfig, sample, minorOnly, hideMedia,
                    hiddenFields, objectview.plan.TypeShape.fieldTypes(
                            editorShape(sourceConfig)));
        }
        return new FieldRowContext(
                sourceConfig,
                sample,
                minorOnly,
                hideMedia,
                hiddenFields,
                typeSource);
    }

    /**
     * Rebuilds immutable row descriptors while preserving mutable state by path.
     */
    private void rebuildRows(boolean preserveState) {
        rebuildRows(preserveState, sourceConfig.minorFieldsVisible());
    }

    private void rebuildRows(boolean preserveState, Boolean minorFieldsChoice) {
        forgetShape();
        Map<FieldPath, RowSnapshot> old = preserveState
                ? snapshotRows()
                : Map.of();

        if (treeMode) {
            allRows.clear();
            buildTree(FieldPath.ROOT, 0, rowContext());
            for (RowState state : allRows) {
                RowSnapshot snapshot = old.get(state.row.path());
                if (snapshot != null) {
                    state.use = snapshot.use;
                    state.childEditor = snapshot.childEditor;
                    state.customConfigured = snapshot.customConfigured;
                    state.nestedCleared = snapshot.nestedCleared;
                    state.changed = snapshot.changed;
                }
            }
            if (!preserveState) {
                boolean showMinor = minorFieldsChoice != null ? minorFieldsChoice
                        : allRows.stream().anyMatch(state ->
                                state.minorBranch && state.use);
                allMinorFieldsBox.setSelected(showMinor);
                if (showMinor) expandedPaths.add(FieldRow.minorBlockPath());
                else expandedPaths.remove(FieldRow.minorBlockPath());
            }
            rebuildVisible();
            return;
        }

        allMinorFieldsBox.setSelected(false);
        rows.clear();
        for (FieldRow row : rowSource.rows(rowContext())) {
            if (isExcluded(row.path())) continue;
            RowState state = createState(row);
            RowSnapshot snapshot = old.get(row.path());

            if (snapshot != null) {
                state.use = snapshot.use;
                state.childEditor = snapshot.childEditor;
                state.customConfigured =
                        snapshot.customConfigured;
                state.nestedCleared = snapshot.nestedCleared;
                state.changed = snapshot.changed;
            }

            rows.add(state);
        }

        tableModel.fireTableDataChanged();
    }

    // ---- inline tree (treeMode) -------------------------------------------

    /** Discovers the rows currently needed by the config or by an opened disclosure.
     * A cycle is not a semantic cut: opening its next occurrence materializes one more
     * level, so a manual config can continue to any requested depth. */
    private void buildTree(FieldPath parentPath, int depth, FieldRowContext context) {
        buildTree(parentPath, depth, context, false);
    }

    private void buildTree(FieldPath parentPath, int depth, FieldRowContext context,
                           boolean minorBranch) {
        for (FieldRow raw : rowSource.rows(context)) {
            if (raw.isMinorBlock()) {
                // Minor fields use the same inline disclosure as nested references.
                // Their real paths remain top-level because the block is presentation,
                // not a segment in ViewConfig.
                if (contributor.selectionMode()
                        == FieldTableContributor.SelectionMode.MULTI_CHECK) {
                    // There is one visible top-level gate, but every class/reference
                    // branch contributes its schema-minor rows beneath that gate.
                    if (depth == 0) allRows.add(new RowState(raw));
                    FieldRowContext minors = new FieldRowContext(
                            context.config(), context.sample(), true,
                            context.hideMedia(), context.hiddenFields(),
                            context.fieldTypes());
                    // The gate is already visible above the table. It is not a tree
                    // node, so its fields stay siblings of the ordinary fields at
                    // this level; hidden indentation makes the first one look owned
                    // by the preceding row.
                    buildTree(parentPath, depth, minors, true);
                }
                continue;
            }
            if (!raw.isField() && !raw.isClassBranch()) {
                continue;   // no synthesized containers in a config-source tree
            }
            FieldPath full = parentPath.isRoot()
                    ? raw.path()
                    : parentPath.append(raw.path());
            FieldRow placed = raw.at(full, depth);
            RowState state = new RowState(placed);
            state.minorBranch = minorBranch;
            state.use = !placed.isClassBranch()
                    && checkedInContext(raw, context.config(), minorBranch);
            allRows.add(state);

            NestedFieldSource nested = placed.nested();
            // A scalar reference is a terminal navigation link in the renderer. It has
            // a selectable caption but no inline body, so disclosure here would promise
            // fields that can never appear (#410).
            if (nested != null && !isReference(full)) {
                ViewConfig rawConfigured = sourceConfigAtRaw(full);
                if (rawConfigured != null && rawConfigured.inheritedFrom() != null) {
                    state.inheritsFrom = sourcePathOf(rawConfigured.inheritedFrom());
                }
                ViewConfig configured = rawConfigured == null ? null : rawConfigured.copy();
                boolean authoredChildren = configured != null
                        && configured.inheritedFrom() == null
                        && hasNestedContent(configured);
                if (expandedPaths.contains(full) || authoredChildren) {
                    buildTree(full, depth + 1,
                            childContext(nested, full, placed.isClassBranch(),
                                    placed.isClassBranch() || state.use),
                            minorBranch);
                }
            }
        }
    }

    /** Enables recursive View-default interpretation (#368). Explicit nested choices
     * remain finite and may be authored to any depth (#410). */
    public void setInheritsRecursion(boolean inherits) {
        if (inheritsRecursion == inherits) return;
        inheritsRecursion = inherits;
        // The entered config reads differently: a recursive field's ticks are its own
        // paths, or its config is the ancestor's.
        sourceConfig = literal(enteredConfig == null ? sourceConfig : enteredConfig);
        rebuildRows(false);
    }

    /**
     * Makes this a View/Search/Sort field-tree editor. Every selected nested value has
     * an active path to the root; object rows retain their selected descendants when
     * switched off. Suppressed descendants stay grey but editable, and changing them
     * does not restore the owner. Scalar references are terminal navigation values,
     * not object branches. This is independent of recursive-type inheritance: one
     * decides which paths are active, the other what a recursive occurrence means.
     */
    public void setConnectedFieldSelection(boolean connected) {
        if (connectedFieldSelection == connected) return;
        connectedFieldSelection = connected;
        cols = buildColumns();
        tableModel.fireTableStructureChanged();
        installColumns();
        sourceConfig = literal(enteredConfig == null ? sourceConfig : enteredConfig);
        rebuildRows(false);
    }

    /**
     * Makes this a value-path picker: a scalar reference opens like an object, so a
     * field under it can be picked. Search, Sort and View keep a reference as one
     * terminal navigation value; a path that names values to read, such as a union
     * source {@code highestPeak.elevation}, continues through it.
     */
    public void setPathsThroughReferences(boolean through) {
        if (pathsThroughReferences == through) return;
        pathsThroughReferences = through;
        referenceRows.clear();
        sourceConfig = literal(enteredConfig == null ? sourceConfig : enteredConfig);
        rebuildRows(false);
    }

    /** Whether this level's field is selected in the effective config passed to its
     *  row source. Nested defaults are decided once by {@link #childContext}; asking
     *  the root config again here used to turn an implicitly selected reference into
     *  every descendant recursively, even in name-only mode. */
    private boolean checkedInContext(FieldRow row, ViewConfig config, boolean minorBranch) {
        if (row == null || config == null) return false;
        String name = row.configName();
        // A remembered field is a choice kept while it is switched off: a minor field
        // behind the closed minor-fields gate is still ticked, but a reference whose
        // box was unticked is not. Reading every remembered field as ticked turned an
        // unticked reference back on whenever the editor re-read its own output.
        if (config.getRememberedFieldConfig(name) != null) return minorBranch;
        return config.getFields().containsKey(name);   // the config is literal
    }

    /** Flat path-row sources do not receive one context per nested level, so resolve
     *  their owning config by walking the complete path. */
    private boolean checkedInSource(FieldRow row) {
        List<String> segments = row.path().segments();
        ViewConfig config = sourceConfig;
        for (int i = 0; i < segments.size() - 1; i++) {
            ViewConfig child = config.getFieldConfig(segments.get(i));
            if (child == null) {
                child = config.getRememberedFieldConfig(segments.get(i));
            }
            if (child == null) return false;
            config = child;
        }
        String leaf = segments.get(segments.size() - 1);
        if (config.getRememberedFieldConfig(leaf) != null) return true;
        return config.getFields().containsKey(leaf);   // the config is literal
    }

    private FieldRowContext childContext(
            NestedFieldSource nested, FieldPath fullPath, boolean classBranch,
            boolean parentSelected) {
        ViewConfig configured = sourceConfigAt(fullPath);
        // A subtype branch is the SAME object with extra fields, so its inherited
        // contract fields (Name/identity) already show at the base — hide them here so
        // they don't duplicate under the subtype. A nested REFERENCE is a different
        // object, so it keeps its own contract fields.
        Set<String> hidden = classBranch
                ? Set.of(objectview.field.ViewableContractFieldSet.IDENTITY_KEY,
                        objectview.field.ViewableContractFieldSet.DISPLAY_KEY)
                : Set.of();
        // A reference and each of its fields are independent selections. Historically
        // an empty child config was shorthand for the referenced object's display
        // value (or all fields). That made DISPLAY unlike every other field and made
        // the editor, renderer and search disagree about what a tick meant. Empty now
        // means exactly empty: render the object-field caption, with no child values.
        ViewConfig effective = configured == null
                ? emptyConfig(nested.type()) : configured.effective().copy();
        return new FieldRowContext(
                effective,
                nested.sample(),
                false,
                hideMedia,
                hidden,
                nested.fieldTypes());
    }

    private static String classBranchKey(String name) {
        return CLASS_BRANCH_PREFIX + name;
    }

    /** Semantic meaning of a field-table path. Class branches use stable synthetic keys in
     *  ViewConfig serialization, but application operations need the owning class and the
     *  plain field path. Keeping that translation here prevents clients from depending on
     *  the private key syntax. */
    public record ResolvedFieldPath(String owner, FieldPath path) { }

    public static ResolvedFieldPath resolveFieldPath(
            String baseOwner, FieldPath editorPath) {
        if (baseOwner == null || editorPath == null || editorPath.isRoot()) {
            return null;
        }
        String owner = baseOwner;
        java.util.List<String> fields = new java.util.ArrayList<>();
        for (String segment : editorPath.segments()) {
            if (segment.startsWith(CLASS_BRANCH_PREFIX)
                    && segment.length() > CLASS_BRANCH_PREFIX.length()) {
                owner = segment.substring(CLASS_BRANCH_PREFIX.length());
            } else if (!segment.isBlank()) {
                fields.add(segment);
            }
        }
        return fields.isEmpty() ? null
                : new ResolvedFieldPath(owner, new FieldPath(fields));
    }

    /** Delegates ordinary field discovery, then appends direct subtype children whose
     * synthetic config keys occur at this exact level. */
    private static final class ClassHierarchyFieldRowSource
            implements FieldRowSource {
        private final java.util.Map<String, ClassBranch> byKey =
                new java.util.LinkedHashMap<>();

        private ClassHierarchyFieldRowSource(
                java.util.List<ClassBranch> branches) {
            for (ClassBranch branch : branches) {
                byKey.put(classBranchKey(branch.name()), branch);
            }
        }

        @Override
        public java.util.List<FieldRow> rows(FieldRowContext context) {
            java.util.List<FieldRow> result = new java.util.ArrayList<>(
                    ConfigFieldRowSource.INSTANCE.rows(context));
            for (String key : context.config().getFields().keySet()) {
                ClassBranch branch = byKey.get(key);
                if (branch == null) continue;
                result.add(FieldRow.classBranch(
                        key,
                        branch.name(),
                        new NestedFieldSource(
                                branch.type(), null, branch.fieldTypes(), branch.name())));
            }
            return java.util.List.copyOf(result);
        }
    }

    /** Recomputes the visible rows from {@link #allRows}: a row shows only when every
     *  ancestor on its path is expanded. */
    private void rebuildVisible() {
        rows.clear();
        for (RowState state : allRows) {
            if (isVisible(state)) {
                rows.add(state);
            }
        }
        tableModel.fireTableDataChanged();
    }

    private boolean isVisible(RowState state) {
        // The synthetic node supplies tree ancestry only; the top-level checkbox is
        // the sole user-facing control.
        if (state.row.isMinorBlock()) return false;
        if (isExcluded(state.row.path())) return false;
        if (state.minorBranch
                && !expandedPaths.contains(FieldRow.minorBlockPath())) {
            return false;
        }
        FieldPath ancestor = state.row.path().parent();
        while (!ancestor.isRoot()) {
            if (!expandedPaths.contains(ancestor)) {
                return false;
            }
            ancestor = ancestor.parent();
        }
        return true;
    }

    private boolean isExcluded(FieldPath path) {
        if (path == null || path.isRoot() || excludedFieldPaths.isEmpty()) return false;
        for (FieldPath excluded : excludedFieldPaths) {
            if (path.startsWith(excluded)) return true;
        }
        return false;
    }

    private void toggleExpand(FieldPath path) {
        if (FieldRow.minorBlockPath().equals(path)) {
            boolean show = !expandedPaths.contains(path);
            allMinorFieldsBox.setSelected(show);
            if (show) expandedPaths.add(path);
            else expandedPaths.remove(path);
            rebuildVisible();
            fireConfigChanged();
            return;
        }
        boolean expanding = !expandedPaths.remove(path);
        if (expanding) {
            expandedPaths.add(path);
            rebuildRows(true);
        } else {
            rebuildVisible();
        }
    }

    private Map<FieldPath, RowSnapshot> snapshotRows() {
        Map<FieldPath, RowSnapshot> result =
                new LinkedHashMap<>();

        for (RowState state : (treeMode ? allRows : rows)) {
            result.put(
                    state.row.path(),
                    new RowSnapshot(
                            state.use,
                            state.childEditor,
                            state.customConfigured,
                            state.nestedCleared,
                            state.changed));
        }

        return result;
    }

    private RowState createState(FieldRow row) {
        RowState state = new RowState(row);

        if (row.isField()) {
            // Along the PATH, not by leaf name against the root. A nested row asked the
            // root config whether it showed a field of that name, so under an explicit
            // root config every nested row answered for a field one or more levels up:
            // nominee.@view:display asked the root about "@view:display" and came back
            // unchecked while nominee was checked, and a nested "type" inherited the
            // answer for the root's own "type". The owning config is the one that says.
            state.use = checkedInSource(row);

            ViewConfig selected =
                    sourceConfig.getFieldConfig(row.path().leaf());
            state.customConfigured =
                    selected != null
                            && row.nested() != null
                            && !selected.getFields().isEmpty();
        }

        return state;
    }

    private void fireConfigChanged() {
        if (changeListener != null) {
            changeListener.run();
        }
    }

    // ---- public selection/config API --------------------------------------

    public FieldPath selectedPath() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0) {
            return null;
        }

        RowState state = rows.get(
                table.convertRowIndexToModel(viewRow));
        return state.row.isField()
                ? state.row.path()
                : null;
    }

    /** The selected row's {@link FieldRow} (carrying its leaf {@code Field} / nested
     *  source), so a caller can build its own model object from the chosen field. */
    public FieldRow selectedRow() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0) {
            return null;
        }
        RowState state = rows.get(
                table.convertRowIndexToModel(viewRow));
        return state.row.isField() ? state.row : null;
    }

    public void setSelectedPath(FieldPath dottedPath) {
        if (dottedPath == null) {
            table.clearSelection();
            return;
        }

        // In the tree, the target may be under collapsed ancestors — open them first.
        if (treeMode) {
            boolean changed = false;
            FieldPath ancestor = dottedPath.parent();
            while (!ancestor.isRoot()) {
                if (expandedPaths.add(ancestor)) {
                    changed = true;
                }
                ancestor = ancestor.parent();
            }
            if (changed) {
                rebuildRows(true);
            }
        }

        for (int modelRow = 0;
             modelRow < rows.size();
             modelRow++) {
            if (!dottedPath.equals(
                    rows.get(modelRow).row.path())) {
                continue;
            }

            int viewRow =
                    table.convertRowIndexToView(modelRow);
            if (viewRow >= 0) {
                table.setRowSelectionInterval(
                        viewRow,
                        viewRow);
                table.scrollRectToVisible(
                        table.getCellRect(
                                viewRow,
                                0,
                                true));
            }
            return;
        }

        table.clearSelection();
    }

    /** Unticks exactly the field at {@code path}, as the reader unticking its box
     * would. In a connected View/Search/Sort editor, an object keeps its descendants
     * when the object itself is unticked; removing the last descendant instead prunes
     * the now-empty owner path. */
    public boolean uncheckFieldPath(FieldPath path) {
        return path != null && !uncheckFieldPaths(List.of(path)).isEmpty();
    }

    /** Unticks the named paths and notifies the caller once, after all changes. */
    public List<FieldPath> uncheckFieldPaths(Collection<FieldPath> paths) {
        List<FieldPath> changed = new ArrayList<>();
        for (FieldPath path : paths) {
            if (path == null || path.isRoot()) continue;
            if (treeMode ? uncheckInTree(path) : uncheckInRows(path)) changed.add(path);
        }
        if (!changed.isEmpty()) {
            tableModel.fireTableDataChanged();
            fireConfigChanged();
        }
        return changed;
    }

    /** Checks exactly the field at {@code path}, as the reader ticking its box would.
     * In a connected View/Search/Sort editor, selecting a terminal field activates its
     * complete owner path, while restoring a suppressed object reuses its remembered
     * descendants. An empty object branch cannot be selected without a nested value. */
    public boolean checkFieldPath(FieldPath path) {
        if (path == null || path.isRoot()) return false;
        boolean changed = treeMode ? checkInTree(path) : checkInRows(path);
        if (changed) {
            tableModel.fireTableDataChanged();
            fireConfigChanged();
        }
        return changed;
    }

    private boolean checkInTree(FieldPath path) {
        RowState target = treeState(path);
        if (target == null) {
            materializeAncestors(path);
            target = treeState(path);
        }
        if (target == null || target.use || !useCellEnabled(target)) return false;
        changeUse(target, true);
        return target.use;
    }

    private boolean uncheckInTree(FieldPath path) {
        RowState target = treeState(path);
        if (target == null) {
            materializeAncestors(path);
            target = treeState(path);
        }
        if (target == null || !target.use) return false;
        changeUse(target, false);
        return true;
    }

    private RowState treeState(FieldPath path) {
        for (RowState state : allRows) {
            if (state.row.isField() && state.row.path().equals(path)) return state;
        }
        return null;
    }

    private void materializeAncestors(FieldPath path) {
        boolean changed = false;
        FieldPath ancestor = path.parent();
        while (!ancestor.isRoot()) {
            changed |= expandedPaths.add(ancestor);
            ancestor = ancestor.parent();
        }
        if (changed) rebuildRows(true);
    }

    private boolean offersBulkSelection() {
        return contributor.selectionMode() == FieldTableContributor.SelectionMode.MULTI_CHECK
                && contributor.showUse();
    }

    private void changeShownFields(boolean selected) {
        if (table.isEditing() && !table.getCellEditor().stopCellEditing()) return;
        boolean changed = false;
        // Visiting children first lets a connected branch be ticked once a shown child
        // has a selection, including when its previous choices were suppressed.
        for (int i = rows.size() - 1; i >= 0; i--) {
            RowState state = rows.get(i);
            if (state.use == selected || !isUseEditable(state)) continue;
            changeUse(state, selected);
            changed = true;
        }
        if (changed) {
            tableModel.fireTableDataChanged();
            fireConfigChanged();
        }
    }

    private void changeUse(RowState state, boolean selected) {
        if (!connectedFieldSelection || !treeMode) {
            state.use = selected;
            state.changed = true;
            return;
        }
        RowState suppressed = suppressedOwner(state);
        boolean branch = isConfigBranch(state);
        state.changed = true;
        if (selected) {
            if (branch && !hasConfiguredNestedChoice(state)) {
                return; // configure a nested value first; the branch follows it on
            }
            state.use = true;
            state.nestedCleared = false;
            activateAncestors(state.row.path(), suppressed);
            return;
        }

        state.use = false;
        // Unticking an owner suppresses its checked descendants. Unticking a terminal
        // value genuinely removes that choice and may leave empty owners above it.
        if (!branch) {
            pruneEmptyAncestors(state.row.path().parent());
        }
    }

    private void activateAncestors(FieldPath path, RowState suppressed) {
        FieldPath ancestor = path.parent();
        while (!ancestor.isRoot()) {
            RowState parent = treeState(ancestor);
            if (parent == suppressed) break;
            if (isConfigBranch(parent)) {
                parent.use = true;
                parent.nestedCleared = false;
            }
            ancestor = ancestor.parent();
        }
    }

    private void pruneEmptyAncestors(FieldPath path) {
        FieldPath ancestor = path;
        while (ancestor != null && !ancestor.isRoot()) {
            RowState parent = treeState(ancestor);
            if (isConfigBranch(parent)
                    && !hasConfiguredNestedChoice(parent)) {
                parent.use = false;
                parent.nestedCleared = true;
            }
            ancestor = ancestor.parent();
        }
    }

    private boolean hasConfiguredNestedChoice(RowState owner) {
        if (owner == null || !isConfigBranch(owner)) return false;
        for (RowState state : allRows) {
            if (state.row.isField() && state.use
                    && isUnder(state.row.path(), owner.row.path())) return true;
        }
        // An unopened inherited/configured branch has no materialized descendant rows
        // yet, but still names an existing nested projection.
        if (owner.inheritsFrom != null) return true;
        if (!hasChildRows(owner.row.path()) && !owner.nestedCleared) {
            ViewConfig explicit = sourceConfigAt(owner.row.path());
            return hasNestedContent(explicit);
        }
        return false;
    }

    private int configuredNestedChoiceCount(RowState owner) {
        int count = 0;
        for (RowState state : allRows) {
            if (state.row.isField() && state.use
                    && isUnder(state.row.path(), owner.row.path())) count++;
        }
        if (count == 0 && hasConfiguredNestedChoice(owner)) return 1;
        return count;
    }

    private RowState suppressedOwner(RowState state) {
        if (!connectedFieldSelection || !treeMode) return null;
        FieldPath ancestor = state.row.path().parent();
        while (!ancestor.isRoot()) {
            RowState parent = treeState(ancestor);
            if (parent != null && isConfigBranch(parent) && !parent.use
                    && (hasConfiguredNestedChoice(parent)
                            || parent.nestedCleared)) return parent;
            ancestor = ancestor.parent();
        }
        return null;
    }

    private boolean useCellEnabled(RowState state) {
        if (!connectedFieldSelection || !treeMode) return true;
        if (isReference(state.row.path())) return true;
        return state.row.nested() == null || state.use
                || hasConfiguredNestedChoice(state);
    }

    private boolean isUseEditable(RowState state) {
        return state.row.isField() && useCellEnabled(state);
    }

    private boolean isConfigBranch(RowState state) {
        return state != null && state.row.nested() != null
                && !isReference(state.row.path());
    }

    private static boolean hasNestedContent(ViewConfig config) {
        return config != null && (config.inheritedFrom() != null
                || !config.getFields().isEmpty()
                || !config.getRememberedFields().isEmpty());
    }

    private boolean uncheckInRows(FieldPath path) {
        for (RowState state : rows) {
            if (!state.row.isField() || !state.use
                    || !state.row.path().leaf().equals(path.first())) continue;
            if (path.size() == 1) {
                state.use = false;
                return true;
            }
            if (state.childEditor == null) return false;
            FieldPath rest = new FieldPath(path.segments().subList(1, path.size()));
            return state.childEditor.uncheckFieldPath(rest);
        }
        return false;
    }

    private boolean checkInRows(FieldPath path) {
        for (RowState state : rows) {
            if (!state.row.isField()
                    || !state.row.path().leaf().equals(path.first())) continue;
            if (path.size() == 1) {
                if (state.use) return false;
                state.use = true;
                return true;
            }
            if (state.childEditor == null) return false;
            FieldPath rest = new FieldPath(path.segments().subList(1, path.size()));
            return state.childEditor.checkFieldPath(rest);
        }
        return false;
    }

    public List<FieldPath> selectedFieldPaths() {
        List<FieldPath> result = new ArrayList<>();
        collectSelected(FieldPath.ROOT, result);
        return result;
    }

    /** Whether {@code path} names an object/reference field rather than one of its
     * value-bearing child fields. Object fields can be selected caption-only and
     * therefore are not themselves search, sort or quiz-key values. */
    public boolean isObjectFieldPath(FieldPath path) {
        if (path == null || path.isRoot()) return false;
        if (treeMode) {
            RowState state = treeState(path);
            return state != null && state.row.nested() != null;
        }
        for (RowState state : rows) {
            if (!state.row.isField()
                    || !state.row.path().leaf().equals(path.first())) continue;
            if (path.size() == 1) return state.row.nested() != null;
            if (state.childEditor == null) return false;
            return state.childEditor.isObjectFieldPath(new FieldPath(
                    path.segments().subList(1, path.size())));
        }
        return false;
    }

    private void collectSelected(FieldPath prefix,
                                 List<FieldPath> result) {
        if (treeMode) {
            for (RowState state : allRows) {
                if (state.row.isField() && state.use
                        && !isExcluded(state.row.path())
                        && (!state.minorBranch || allMinorFieldsBox.isSelected())
                        && ancestorsSelected(state.row.path())) {
                    result.add(prefix.isRoot()
                            ? state.row.path()
                            : prefix.append(state.row.path()));
                }
            }
            return;
        }
        for (RowState state : rows) {
            if (!state.row.isField() || !state.use
                    || isExcluded(state.row.path())) {
                continue;
            }

            FieldPath path = prefix.isRoot()
                    ? state.row.path()
                    : prefix.append(state.row.path());

            if (state.childEditor != null) {
                state.childEditor.collectSelected(
                        path,
                        result);
            } else {
                result.add(path);
            }
        }
    }

    /**
     * Offers the view's "captions only" choice (#407) in this editor. The config's stored
     * choice wins; a config that has none starts from {@code viewDefault}, the view's own.
     */
    public void offerRootsFolded(boolean viewDefault) {
        Boolean stored = enteredConfig == null ? null : enteredConfig.rootsFolded();
        rootsFoldedBox.setSelected(stored != null ? stored : viewDefault);
        emptyFieldsBox.setSelected(enteredConfig == null
                ? ViewConfig.SHOW_EMPTY_FIELDS_BY_DEFAULT : enteredConfig.showsEmptyFields());
        offersRootsFolded = true;
        rootsFoldedBar.setVisible(true);
        offerFieldTabs();
    }

    /** Offers tab arrangement on an editor used for presentation. */
    public void offerFieldTabs() {
        fieldTabsButton.setVisible(true);
        fieldControls.setVisible(true);
    }

    private void configureTabs() {
        var config = getConfig();
        String display = sample == null ? ViewableContractFieldSet.displayKey(config.getCls())
                : ViewableContractFieldSet.displayKey(FieldSet.of(sample));
        var fields = (treeMode ? allRows : rows).stream().map(state -> state.row)
                .filter(row -> row.isField() && row.path().size() == 1 && !isExcluded(row.path()))
                .map(FieldRow::configName)
                .filter(name -> {
                    var type = typeSource == null ? null : typeSource.field(name);
                    return !name.equals(display) && (type == null || type.role() != FieldRole.DISPLAY);
                }).distinct().toList();
        var tabs = ViewTabsEditor.edit(this, config.fieldTabs(), fields);
        if (tabs == null) return;
        enteredConfig.fieldTabs(tabs);
        sourceConfig.fieldTabs(tabs);
        fireConfigChanged();
    }

    /** The view's "captions only" choice, or null when this editor does not offer it. */
    public Boolean rootsFoldedChoice() {
        return offersRootsFolded ? rootsFoldedBox.isSelected() : null;
    }

    /** Changes the view-wide top-level-card choice without touching this type's fields. */
    public void rootsFoldedChoice(boolean folded) {
        if (!offersRootsFolded || rootsFoldedBox.isSelected() == folded) return;
        rootsFoldedBox.setSelected(folded);
        fireConfigChanged();
    }

    /** The view-wide empty-field choice, offered beside the root-card choice. */
    public Boolean emptyFieldsVisibleChoice() {
        return offersRootsFolded ? emptyFieldsBox.isSelected() : null;
    }

    /** Changes the view-wide empty-field choice without touching this type's fields. */
    public void emptyFieldsVisibleChoice(boolean visible) {
        if (!offersRootsFolded || emptyFieldsBox.isSelected() == visible) return;
        emptyFieldsBox.setSelected(visible);
        fireConfigChanged();
    }

    public ViewConfig getConfig() {
        if (treeMode) {
            ViewConfig result = buildConfigIncludingClassBranches();
            stripClassBranches(result);
            return result;
        }
        ViewConfig result = copyHeader(sourceConfig);
        if (rootsFoldedChoice() != null) result.rootsFolded(rootsFoldedChoice());
        if (emptyFieldsVisibleChoice() != null) {
            result.emptyFieldsVisible(emptyFieldsVisibleChoice());
        }
        result.minorFieldsVisible(!minorOnly && allMinorFieldsBox.isSelected());
        result.getFields().clear();

        for (RowState state : rows) {
            FieldRow row = state.row;
            if (!row.isField() || !state.use) {
                continue;
            }

            result.addField(
                    row.path().leaf(),
                    childConfigFor(state));
        }

        return result;
    }

    private ViewConfig buildConfigIncludingClassBranches() {
        return treeMode ? buildTreeConfig() : getConfig();
    }

    private static void collectClassBranchConfigs(
            ViewConfig config, java.util.Map<String, ViewConfig> result) {
        if (config == null) return;
        for (java.util.Map.Entry<String, ViewConfig> entry
                : new java.util.ArrayList<>(config.getFields().entrySet())) {
            String key = entry.getKey();
            ViewConfig child = entry.getValue();
            if (key.startsWith(CLASS_BRANCH_PREFIX)) {
                collectClassBranchConfigs(child, result);
                ViewConfig own = child == null ? new ViewConfig() : child.copy();
                stripClassBranches(own);
                result.put(key.substring(CLASS_BRANCH_PREFIX.length()), own);
            } else {
                collectClassBranchConfigs(child, result);
            }
        }
    }

    private static void stripClassBranches(ViewConfig config) {
        if (config == null) return;
        java.util.Iterator<java.util.Map.Entry<String, ViewConfig>> it =
                config.getFields().entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, ViewConfig> entry = it.next();
            if (entry.getKey().startsWith(CLASS_BRANCH_PREFIX)) {
                it.remove();
            } else {
                stripClassBranches(entry.getValue());
            }
        }
    }

    /** Folds the checked rows of the inline tree ({@link #allRows}) into a nested
     *  {@link ViewConfig}: leaves add a leaf field to their parent; a reference is
     *  included when it is checked OR any descendant is, carrying exactly its checked
     *  children. A finite picker may still emit a checked reference with no children;
     *  connected View/Search/Sort editors prevent that state. References attach
     *  deepest-first so a parent sees its already-attached descendants. */
    private ViewConfig buildTreeConfig() {
        ViewConfig result = copyHeader(sourceConfig);
        if (rootsFoldedChoice() != null) result.rootsFolded(rootsFoldedChoice());
        if (emptyFieldsVisibleChoice() != null) {
            result.emptyFieldsVisible(emptyFieldsVisibleChoice());
        }
        // In the inline tree, the Minor fields switch is a visibility/admission
        // gate. Each minor field remains an ordinary explicit selection, so turning
        // the gate off can hide the set without erasing those remembered choices.
        result.minorFieldsVisible(allMinorFieldsBox.isSelected());
        result.getFields().clear();

        int maxDepth = 0;
        for (RowState state : allRows) {
            maxDepth = Math.max(maxDepth, state.row.depth());
        }
        // parents[d] = the config that a depth-d field attaches to (pre-order fills it).
        ViewConfig[] parents = new ViewConfig[maxDepth + 2];
        parents[0] = result;
        // Each reference's emitted config by its row, for a field inheriting it.
        Map<FieldPath, ViewConfig> configAt = new java.util.HashMap<>();
        configAt.put(FieldPath.ROOT, result);

        List<RefEntry> refs = new ArrayList<>();
        for (RowState state : allRows) {
            FieldRow row = state.row;
            if (row.isMinorBlock()) {
                continue;
            }
            if (isExcluded(row.path())) {
                continue;
            }
            if (state.minorBranch && !allMinorFieldsBox.isSelected()) {
                continue;
            }
            // The minor-fields switch is a gate above the rows, not a hidden parent.
            int depth = row.depth();
            String name = row.configName();
            if (row.nested() != null && isReference(row.path())) {
                // A scalar reference contributes its navigation caption as one terminal
                // value. Its stored display projection still captions that value, but
                // it is not exposed as a second editable tree below the reference.
                if (state.use) {
                    ViewConfig explicit = explicitConfigFor(state, row.path());
                    parents[depth].addField(name, explicit != null
                            ? explicit : referenceDisplayConfig(row.nested()));
                }
            } else if (row.nested() != null) {
                // Seed from the reference's saved config HEADER so its own metadata
                // (thumb / answerType / display flags) survives even when we then list
                // its checked children explicitly.
                ViewConfig explicit = explicitConfigFor(state, row.path());
                ViewConfig cfg = explicit != null
                        ? copyHeader(explicit)
                        : new ViewConfig();
                cfg.setCls(row.nested().type());
                cfg.setAllFields(false);
                parents[depth + 1] = cfg;
                configAt.put(row.path(), cfg);
                // Reserve this field's position now, in the exact row order the
                // reader arranged. The second pass resolves inheritance/remembered
                // state and replaces the value under the same key; LinkedHashMap
                // keeps this insertion position. Attaching all object branches only
                // in that second, deepest-first pass moved them behind plain fields
                // and reversed sibling branches.
                if (state.use || row.isClassBranch()) {
                    parents[depth].addField(name, cfg);
                }
                refs.add(new RefEntry(
                        parents[depth], name, cfg, state.use, row.nested().type(),
                        row.path(), state, explicit, row.isClassBranch()));
            } else if (state.use) {
                // A checked leaf carries its explicit config (nested editor or saved
                // per-field config) so display flags survive; else a bare leaf.
                ViewConfig explicit = explicitConfigFor(state, row.path());
                parents[depth].addField(
                        name, explicit != null ? explicit : ViewConfig.leaf());
            }
        }

        // Deepest-first: a reference's checked descendants are already in its cfg.
        for (int i = refs.size() - 1; i >= 0; i--) {
            RefEntry ref = refs.get(i);
            boolean changed = subtreeChanged(ref.fullPath);
            if (!changed && ref.state.inheritsFrom == null && ref.explicit != null) {
                if (ref.use || ref.classBranch) {
                    ref.parent.addField(ref.name, ref.explicit);
                } else {
                    ref.parent.rememberField(ref.name, ref.explicit);
                }
                continue;
            }
            boolean hasChild = !ref.cfg.getFields().isEmpty();
            boolean hasNestedContent = hasNestedContent(ref.cfg);
            // Descendant checks are remembered while the reference is off, but an
            // unchecked parent suppresses the whole subtree in the effective config.
            // Rechecking it reactivates those unchanged descendant choices.
            if (!ref.use && !ref.classBranch) {
                ViewConfig remembered = hasNestedContent ? ref.cfg
                        : !ref.state.nestedCleared && hasNestedContent(ref.explicit)
                                ? ref.explicit : null;
                if (remembered != null) ref.parent.rememberField(ref.name, remembered);
                continue;
            }
            ViewConfig attach;
            ViewConfig inherited = changed || ref.state.inheritsFrom == null
                    ? null : configAt.get(ref.state.inheritsFrom);
            if (inherited != null) {
                // No config of its own: ticks stored under it are not shown, so not kept.
                attach = ViewConfig.inheriting(inherited);
            } else if (hasChild) {
                attach = ref.cfg;   // header (from explicit) + inline-checked children
            } else if (ref.classBranch) {
                attach = ref.explicit == null ? ref.cfg : ref.explicit;
            } else if (ref.explicit != null && !hasChildRows(ref.fullPath())) {
                // This branch has not been materialized, so its saved config is the only
                // record of what is ticked below it.
                attach = ref.explicit;
            } else {
                // A finite picker may select an object endpoint of its own. Falling
                // back to the saved config here would turn its last untick back into
                // the old ticks; a connected editor never reaches this branch active.
                attach = ref.cfg;
            }
            if (inherited == null && attach.inheritedFrom() != null) {
                // An inheritance read from the entered config points into that config,
                // not this one; where this editor does not inherit, the field is plain.
                attach = ViewConfig.leaf();
            }
            ref.parent.addField(ref.name, attach);
        }

        // A closed Minor fields gate changes only the effective config. Bank the
        // individually selected rows separately so a ConfigState rebuild can reopen
        // the gate without inventing defaults or losing nested child configuration.
        for (RowState state : allRows) {
            if (!state.minorBranch || !state.row.isField() || !state.use
                    || isExcluded(state.row.path())) continue;
            ViewConfig remembered = explicitConfigFor(state, state.row.path());
            result.rememberField(state.row.configName(), remembered != null
                    ? remembered : ViewConfig.leaf());
        }

        return result;
    }

    /** Whether the user changed this branch or one of its materialized descendants.
     * Merely opening a disclosure never makes a saved inheritance/config explicit. */
    private boolean subtreeChanged(FieldPath path) {
        for (FieldPath excluded : excludedFieldPaths) {
            if (excluded.equals(path) || isUnder(excluded, path)) return true;
        }
        for (RowState state : allRows) {
            if (state.changed && (state.row.path().equals(path)
                    || isUnder(state.row.path(), path))) return true;
        }
        return false;
    }

    /** Whether the tree has any row directly below {@code path}. */
    private boolean hasChildRows(FieldPath path) {
        for (RowState state : allRows) {
            FieldPath row = state.row.path();
            if (row.size() == path.size() + 1 && row.startsWith(path)) return true;
        }
        return false;
    }

    private record RefEntry(
            ViewConfig parent,
            String name,
            ViewConfig cfg,
            boolean use,
            Class<? extends Viewable> type,
            FieldPath fullPath,
            RowState state,
            ViewConfig explicit,
            boolean classBranch) {
    }

    /** The config a tree row should serialize with when it is checked but not drilled:
     *  a live nested editor wins (bug: was dropped), else the saved config at this path
     *  in {@code sourceConfig} — returned even when EMPTY so an explicit empty survives
     *  the round-trip. {@code null} means "no explicit config" (a brand-new field). */

    private ViewConfig explicitConfigFor(RowState state, FieldPath fullPath) {
        if (state != null && state.childEditor != null) {
            return state.childEditor.getConfig();
        }
        return sourceConfigAt(fullPath);
    }

    private ViewConfig referenceDisplayConfig(NestedFieldSource nested) {
        objectview.plan.TypeShape shape = nested.fieldTypes() != null
                ? objectview.plan.TypeShape.of(nested.fieldTypes(), nested.displayName())
                : nested.sample() != null
                        ? objectview.plan.TypeShape.of(nested.sample(),
                                valueSchemas.apply(nested.sample()), typeSchemas)
                        : objectview.plan.TypeShape.ofClass(nested.type());
        return objectview.plan.ViewDefaults.displayOnly(shape);
    }

    /** Walk {@code sourceConfig} down a dotted path to the field config at its leaf, or
     *  {@code null} if no config is declared at any segment. */
    private ViewConfig sourceConfigAt(FieldPath path) {
        ViewConfig cfg = sourceConfigAtRaw(path);
        return cfg == null ? null : cfg.copy();
    }

    /** The entered literal config at a path, retaining identity for inheritance links. */
    private ViewConfig sourceConfigAtRaw(FieldPath path) {
        ViewConfig cfg = sourceConfig;
        for (String seg : path.segments()) {
            if (cfg == null) {
                return null;
            }
            ViewConfig owner = cfg.effective();
            ViewConfig active = owner.getFieldConfig(seg);
            cfg = active != null ? active : owner.getRememberedFieldConfig(seg);
        }
        return cfg;
    }

    private FieldPath sourcePathOf(ViewConfig target) {
        return sourcePathOf(sourceConfig, target, FieldPath.ROOT,
                java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static FieldPath sourcePathOf(ViewConfig current, ViewConfig target,
                                          FieldPath path, Set<ViewConfig> seen) {
        if (current == target) return path;
        if (current == null || !seen.add(current)) return null;
        for (Map.Entry<String, ViewConfig> entry : current.getFields().entrySet()) {
            FieldPath found = sourcePathOf(entry.getValue(), target,
                    path.append(FieldPath.of(entry.getKey())), seen);
            if (found != null) return found;
        }
        for (Map.Entry<String, ViewConfig> entry : current.getRememberedFields().entrySet()) {
            FieldPath found = sourcePathOf(entry.getValue(), target,
                    path.append(FieldPath.of(entry.getKey())), seen);
            if (found != null) return found;
        }
        return null;
    }

    private ViewConfig childConfigFor(RowState state) {
        if (state.childEditor != null) {
            return state.childEditor.getConfig();
        }

        ViewConfig existing =
                sourceConfig.getFieldConfig(
                        state.row.path().leaf());

        if (state.customConfigured && existing != null) {
            return existing.copy();
        }

        if (state.row.nested() != null) {
            return ViewConfig.of(
                    state.row.nested().type());
        }

        return ViewConfig.leaf();
    }

    private ViewConfig copyHeader(ViewConfig source) {
        ViewConfig result = new ViewConfig();
        if (source == null) {
            return result;
        }

        result.setCls(source.getCls());
        result.setAllFields(false);   // the editor emits literal configs
        result.setAllMinorFields(false);
        result.copyPresentationFrom(source);
        result.minorFieldsVisible(source.minorFieldsVisible());
        return result;
    }

    // ---- columns -----------------------------------------------------------

    private enum ColKind {
        TREE, FIELD, TYPE, EXTRA, USE, MOVE_BEFORE, MOVE_AFTER, ACTION, EXPAND
    }

    private static final class Col {
        final ColKind kind;
        final String header;
        final int width;
        final FieldTableContributor.ExtraColumn extra;
        final FieldTableContributor.RowAction action;

        Col(ColKind kind,
            String header,
            int width) {
            this(kind, header, width, null, null);
        }

        Col(ColKind kind,
            String header,
            int width,
            FieldTableContributor.ExtraColumn extra,
            FieldTableContributor.RowAction action) {
            this.kind = kind;
            this.header = header;
            this.width = width;
            this.extra = extra;
            this.action = action;
        }

        boolean button() {
            return kind == ColKind.TREE
                    || kind == ColKind.MOVE_BEFORE
                    || kind == ColKind.MOVE_AFTER
                    || kind == ColKind.ACTION
                    || kind == ColKind.EXPAND;
        }

        boolean fixedWidth() {
            return kind == ColKind.TREE
                    || kind == ColKind.MOVE_BEFORE
                    || kind == ColKind.MOVE_AFTER;
        }
    }

    private List<Col> buildColumns() {
        List<Col> result = new ArrayList<>();
        if (treeMode) {
            // The leftmost gutter: a ▸/▾ disclosure toggle for reference rows.
            result.add(new Col(ColKind.TREE, "", 26));
        }
        result.add(new Col(
                ColKind.FIELD,
                "Field",
                260));
        result.add(new Col(
                ColKind.TYPE,
                "Type",
                160));

        for (FieldTableContributor.ExtraColumn extra
                : contributor.columns()) {
            result.add(new Col(
                    ColKind.EXTRA,
                    extra.header(),
                    extra.width(),
                    extra,
                    null));
        }

        if (contributor.showUse()) {
            result.add(new Col(
                    ColKind.USE,
                    "Use",
                    48));
        }

        if (contributor.showReorder()) {
            result.add(new Col(
                    ColKind.MOVE_BEFORE,
                    "",
                    30));
            result.add(new Col(
                    ColKind.MOVE_AFTER,
                    "",
                    30));
        }

        for (FieldTableContributor.RowAction action
                : contributor.actions()) {
            result.add(new Col(
                    ColKind.ACTION,
                    "",
                    120,
                    null,
                    action));
        }

        if (!treeMode && contributor.showExpand()) {
            result.add(new Col(
                    ColKind.EXPAND,
                    "Expand",
                    72));
        }

        return result;
    }

    private void installColumns() {
        for (int i = 0; i < cols.size(); i++) {
            Col col = cols.get(i);
            javax.swing.table.TableColumn tableColumn =
                    table.getColumnModel().getColumn(i);

            if (col.fixedWidth()) {
                setFixedWidth(
                        tableColumn,
                        col.width);
            } else {
                tableColumn.setPreferredWidth(
                        col.width);
            }

            if (col.button()) {
                tableColumn.setCellRenderer(
                        new ButtonRenderer());
                tableColumn.setCellEditor(
                        new ButtonEditor());
            }
        }
    }

    // ---- interaction -------------------------------------------------------

    /** Click-to-target reorder: move the SELECTED row (the source) to just before or
     *  after {@code target} — a sibling revealed by selecting the source. The whole
     *  subtree travels in tree mode; selection stays on the moved row so moves chain. */
    private void moveSelectedTo(RowState target, boolean before) {
        RowState source = selectedRowState();
        if (source == null
                || source == target
                || !isReorderTarget(target)) {
            return;
        }

        if (treeMode) {
            moveSubtree(source, target, before);
            source.changed = true;
            target.changed = true;
            rebuildVisible();
        } else {
            moveFlatRow(source, target, before);
            tableModel.fireTableDataChanged();
        }

        setSelectedPath(source.row.path());
        fireConfigChanged();
    }

    /** Reparent-free move within {@link #allRows}: lift the source's contiguous subtree
     *  and drop it at the target's leading (before) or trailing (after) edge. */
    private void moveSubtree(RowState source, RowState target, boolean before) {
        int si = allRows.indexOf(source);
        if (si < 0) {
            return;
        }
        List<RowState> block =
                new ArrayList<>(allRows.subList(si, subtreeEnd(si)));
        allRows.subList(si, si + block.size()).clear();

        int ti = allRows.indexOf(target);
        if (ti < 0) {          // target vanished (shouldn't happen) — put it back
            allRows.addAll(Math.min(si, allRows.size()), block);
            return;
        }
        allRows.addAll(before ? ti : subtreeEnd(ti), block);
    }

    private void moveFlatRow(RowState source, RowState target, boolean before) {
        rows.remove(source);
        int ti = rows.indexOf(target);
        rows.add(ti < 0 ? rows.size() : (before ? ti : ti + 1), source);
    }

    /** End (exclusive) of the contiguous subtree rooted at {@code allRows[i]}: the run
     *  of following rows deeper than it. */
    private int subtreeEnd(int i) {
        int depth = allRows.get(i).row.depth();
        int e = i + 1;
        while (e < allRows.size()
                && allRows.get(e).row.depth() > depth) {
            e++;
        }
        return e;
    }

    /** The highlighted row — the move source. */
    private RowState selectedRowState() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0) {
            return null;
        }
        int m = table.convertRowIndexToModel(viewRow);
        return m >= 0 && m < rows.size() ? rows.get(m) : null;
    }

    /** {@code candidate} is a drop target iff a source is selected and this is a
     *  DIFFERENT sibling of it (same parent) — reorder never re-parents. In flat mode
     *  any other field row is a valid slot. */
    private boolean isReorderTarget(RowState candidate) {
        if (!contributor.showReorder()) {
            return false;
        }
        RowState src = selectedRowState();
        if (src == null) {
            return false;
        }
        FieldRow s = src.row;
        FieldRow t = candidate.row;
        if (!s.isField() || !t.isField() || s.path().equals(t.path())) {
            return false;
        }
        return !treeMode
                || s.path().parent().equals(t.path().parent());
    }

    private void openChildEditor(RowState state) {
        FieldRow row = state.row;

        if (!row.isField() || row.nested() == null) {
            return;
        }

        state.use = true;

        if (state.childEditor == null) {
            ViewConfig childConfig =
                    sourceConfigAt(row.path());

            childConfig = childConfig == null
                    ? emptyConfig(row.nested().type())
                    : childConfig.copy();
            if (childConfig.getCls() == null) {
                childConfig.setCls(row.nested().type());
            }

            state.childEditor =
                    createChildEditor(
                            row,
                            childConfig);
        }

        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(this),
                row.label()
                        + " : "
                        + row.nested()
                        .effectiveDisplayName(),
                Dialog.ModalityType.APPLICATION_MODAL);

        dialog.setLayout(new BorderLayout(8, 8));
        dialog.add(
                state.childEditor,
                BorderLayout.CENTER);

        JButton clearButton =
                new JButton("Clear custom config");
        JButton okButton = new JButton("OK");

        clearButton.addActionListener(e -> {
            state.childEditor = null;
            state.customConfigured = false;
            dialog.dispose();
            tableModel.fireTableDataChanged();
            fireConfigChanged();
        });

        okButton.addActionListener(e -> {
            state.customConfigured = true;
            dialog.dispose();
            tableModel.fireTableDataChanged();
            fireConfigChanged();
        });

        JPanel buttons =
                new JPanel(
                        new FlowLayout(
                                FlowLayout.RIGHT));
        buttons.add(clearButton);
        buttons.add(okButton);

        dialog.add(buttons, BorderLayout.SOUTH);
        dialog.setSize(800, 600);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private ViewConfigEditor createChildEditor(
            FieldRow row,
            ViewConfig childConfig) {
        NestedFieldSource nested = row.nested();

        ViewConfigEditor childEditor =
                new ViewConfigEditor(
                        childConfig,
                        nestedDefaultNameOnly,
                        false,
                        nested.sample(),
                        nestedContributorFor(row),
                        ConfigFieldRowSource.INSTANCE);

        if (nested.fieldTypes() != null) {
            childEditor.setFieldTypes(
                    nested.fieldTypes());
        }

        childEditor.setHideMedia(hideMedia);
        return childEditor;
    }

    private FieldTableContributor nestedContributorFor(
            FieldRow row) {
        FieldTableContributor nested =
                contributor.nestedContributor(row);
        return nested == null
                ? FieldTableContributor.DEFAULT
                : nested;
    }

    private static boolean isUnder(FieldPath candidate, FieldPath ancestor) {
        return candidate.size() > ancestor.size() && candidate.startsWith(ancestor);
    }

    private static ViewConfig emptyConfig(
            Class<? extends Viewable> cls) {
        ViewConfig config = ViewConfig.of(cls);
        config.setAllFields(false);
        config.setAllMinorFields(false);
        return config;
    }

    private int countSelectedMinorFields() {
        if (treeMode) {
            return (int) allRows.stream()
                    .filter(state -> state.minorBranch && state.row.isField()
                            && state.use).count();
        }
        int count = 0;
        Class<? extends Viewable> cls = sourceConfig.getCls();
        if (cls == null) return 0;
        for (Field field : ViewableAdapter.getAllFields(cls)) {
            if (ViewableAdapter.isMinorField(field)
                    && sourceConfig.getFieldConfig(field.getName()) != null) count++;
        }
        return count;
    }

    private static void setFixedWidth(
            javax.swing.table.TableColumn column,
            int width) {
        column.setMinWidth(width);
        column.setMaxWidth(width);
        column.setPreferredWidth(width);
    }

    private static void chipify(JButton button) {
        button.setFont(
                button.getFont().deriveFont(
                        Font.PLAIN,
                        11f));
        // Strip the LAF border (on Aqua its insets are large enough to clip a single
        // glyph in a ~30px column to "..."); a tiny empty border + margin leaves room.
        button.setBorder(BorderFactory.createEmptyBorder());
        button.setMargin(new Insets(1, 2, 1, 2));
        button.setHorizontalAlignment(SwingConstants.CENTER);
        button.setFocusPainted(false);
        button.setBorderPainted(false);
        button.setContentAreaFilled(false);
    }

    private boolean isButtonEnabled(
            RowState state,
            Col col,
            Object value) {
        if (value == null
                || value.toString().isEmpty()) {
            return false;
        }

        FieldRow row = state.row;
        if (row.isContainer()) {
            return false;
        }

        return switch (col.kind) {
            case TREE ->
                    row.isMinorBlock() || row.nested() != null
                            && !isReference(row.path());
            case ACTION ->
                    row.isField()
                            && col.action.enabled(row);
            case EXPAND ->
                    row.isMinorBlock()
                            || row.nested() != null && !isReference(row.path());
            case MOVE_BEFORE, MOVE_AFTER ->
                    isReorderTarget(state);
            default ->
                    true;
        };
    }

    // ---- table model / rendering ------------------------------------------

    private class RowTableModel extends AbstractTableModel {

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return cols == null ? 0 : cols.size();
        }

        @Override
        public String getColumnName(int column) {
            return cols == null
                    ? ""
                    : cols.get(column).header;
        }

        @Override
        public Object getValueAt(
                int rowIndex,
                int columnIndex) {
            RowState state = rows.get(rowIndex);
            FieldRow row = state.row;
            Col col = cols.get(columnIndex);

            if (row.isMinorBlock()) {
                return switch (col.kind) {
                    case FIELD -> "Minor fields";
                    case TYPE -> countSelectedMinorFields() + " selected";
                    case USE ->
                            allMinorFieldsBox.isSelected();
                    case TREE, EXPAND -> expandedPaths.contains(row.path())
                            ? "▾" : "▸";
                    default -> "";
                };
            }

            return switch (col.kind) {
                case TREE -> row.nested() == null || isReference(row.path())
                        ? ""
                        : expandedPaths.contains(row.path())
                                ? "▾"
                                : "▸";
                case FIELD -> row.indentedLabel();
                case TYPE -> row.isClassBranch() ? "" : typeAndState(state);
                case EXTRA -> row.isContainer() || row.isClassBranch()
                        ? null
                        : col.extra.value(row);
                case USE -> row.isClassBranch() ? null : state.use;
                case MOVE_BEFORE -> isReorderTarget(state) ? "▴" : "";
                case MOVE_AFTER -> isReorderTarget(state) ? "▾" : "";
                case ACTION -> row.isContainer() || row.isClassBranch()
                        ? ""
                        : col.action.label(row);
                case EXPAND -> row.isClassBranch() || row.nested() == null
                        ? ""
                        : state.childEditor == null
                                && !state.customConfigured
                                ? "＋ fields"
                                : "✎ edit";
            };
        }

        @Override
        public boolean isCellEditable(
                int rowIndex,
                int columnIndex) {
            RowState state = rows.get(rowIndex);
            FieldRow row = state.row;
            Col col = cols.get(columnIndex);

            if (row.isMinorBlock()) {
                return col.kind == ColKind.USE
                        || col.kind == ColKind.EXPAND
                        || col.kind == ColKind.TREE;
            }

            return switch (col.kind) {
                case TREE ->
                        row.nested() != null && !isReference(row.path());
                case USE -> isUseEditable(state);
                case MOVE_BEFORE, MOVE_AFTER ->
                        isReorderTarget(state);
                case ACTION ->
                        row.isField()
                                && col.action.enabled(row);
                case EXPAND ->
                        row.nested() != null && !isReference(row.path());
                default ->
                        false;
            };
        }

        @Override
        public void setValueAt(
                Object value,
                int rowIndex,
                int columnIndex) {
            RowState state = rows.get(rowIndex);
            FieldRow row = state.row;
            Col col = cols.get(columnIndex);

            if (col.kind != ColKind.USE) {
                return;
            }

            if (row.isMinorBlock()) {
                boolean show = Boolean.TRUE.equals(value);
                allMinorFieldsBox.setSelected(show);
                if (show) expandedPaths.add(FieldRow.minorBlockPath());
                else expandedPaths.remove(FieldRow.minorBlockPath());
                rebuildVisible();
                fireConfigChanged();
                return;
            }

            changeUse(state, Boolean.TRUE.equals(value));

            if (connectedFieldSelection) tableModel.fireTableDataChanged();
            else fireTableRowsUpdated(rowIndex, rowIndex);
            fireConfigChanged();
        }

        @Override
        public Class<?> getColumnClass(
                int columnIndex) {
            if (cols == null) {
                return Object.class;
            }

            Col col = cols.get(columnIndex);
            return switch (col.kind) {
                case USE -> Boolean.class;
                case EXTRA -> {
                    Class<?> valueClass =
                            col.extra.valueClass();
                    yield valueClass == null
                            ? Object.class
                            : valueClass;
                }
                default -> String.class;
            };
        }
    }

    private boolean ancestorsSelected(FieldPath path) {
        FieldPath ancestor = path.parent();
        while (!ancestor.isRoot()) {
            RowState parent = stateAt(ancestor);
            if (parent != null && parent.row.nested() != null && !parent.use) {
                return false;
            }
            ancestor = ancestor.parent();
        }
        return true;
    }

    private String typeAndState(RowState state) {
        String type = state.row.typeLabel();
        // A reference renders as a link wherever its target has a top-level card, so
        // its configured fields show only inline elsewhere (a collection member, a view
        // without that card). Said here, by the renderer's own rule, so a reader knows
        // why ticking them may change nothing on a card.
        if (isReference(state.row.path())) {
            type += (type.isBlank() ? "" : "   ") + REFERENCE_NOTE;
        }
        if (connectedFieldSelection && state.row.nested() != null && !state.use) {
            int remembered = configuredNestedChoiceCount(state);
            if (remembered > 0) {
                type += (type.isBlank() ? "" : "   ") + remembered
                        + (remembered == 1 ? " nested field remembered"
                        : " nested fields remembered");
            }
        }
        return type;
    }

    static final String REFERENCE_NOTE = "reference · a link where it has its own card";
    private final Map<FieldPath, Boolean> referenceRows = new java.util.HashMap<>();
    private boolean pathsThroughReferences;
    private objectview.plan.TypeShape rootShape;
    private boolean rootShapeKnown;

    /** Whether the field at {@code path} is a reference, by the one rule the renderer
     *  uses ({@link objectview.plan.PlanResolver#representation}), read off the same
     *  shape the editor's config is written against. Asked for every row while the tree
     *  is built and every time a cell paints, so it is answered once per rebuild. */
    private boolean isReference(FieldPath path) {
        if (path == null || path.isRoot() || pathsThroughReferences) return false;
        return referenceRows.computeIfAbsent(path, this::readsAsReference);
    }

    private boolean readsAsReference(FieldPath path) {
        objectview.plan.TypeShape shape = rootShape();
        objectview.field.FieldRef found = null;
        List<String> segments = path.segments();
        for (int i = 0; i < segments.size(); i++) {
            String segment = segments.get(i);
            if (shape == null) return false;
            if (segment.startsWith(CLASS_BRANCH_PREFIX)) {
                // A subtype branch is the level it sits in, specialised: its own fields
                // are read off the subtype's shape, not the base's.
                RowState branch = stateAt(FieldPath.of(
                        segments.subList(0, i + 1).toArray(String[]::new)));
                shape = branch == null || branch.row.nested() == null
                        ? null : shapeOf(branch.row.nested());
                found = null;
                continue;
            }
            found = null;
            for (objectview.field.FieldRef field : shape.fields()) {
                if (segment.equals(field.name())) {
                    found = field;
                    break;
                }
            }
            if (found == null) return false;
            shape = shape.nested(found);
        }
        return found != null && objectview.plan.PlanResolver.representation(found)
                == objectview.plan.Representation.REFERENCE;
    }

    private objectview.plan.TypeShape rootShape() {
        if (!rootShapeKnown) {
            rootShape = editorShape(sourceConfig);
            rootShapeKnown = true;
        }
        return rootShape;
    }

    private objectview.plan.TypeShape shapeOf(NestedFieldSource nested) {
        if (nested.fieldTypes() != null && !nested.fieldTypes().fieldNames().isEmpty()) {
            return objectview.plan.TypeShape.of(nested.fieldTypes());
        }
        if (nested.sample() != null) {
            return objectview.plan.TypeShape.of(nested.sample(),
                    valueSchemas.apply(nested.sample()), typeSchemas);
        }
        return objectview.plan.TypeShape.ofClass(nested.type());
    }

    /** The shape and the reference answers follow the config, schemas and rows. */
    private void forgetShape() {
        referenceRows.clear();
        rootShape = null;
        rootShapeKnown = false;
    }

    private RowState stateAt(FieldPath path) {
        for (RowState state : allRows) {
            if (state.row.path().equals(path)) return state;
        }
        return null;
    }

    private class RowRenderer
            implements TableCellRenderer {

        private final TableCellRenderer delegate;

        RowRenderer(TableCellRenderer delegate) {
            this.delegate = delegate;
        }

        @Override
        public Component getTableCellRendererComponent(
                JTable table,
                Object value,
                boolean isSelected,
                boolean hasFocus,
                int viewRow,
                int viewColumn) {
            int modelRow =
                    table.convertRowIndexToModel(viewRow);
            RowState state = rows.get(modelRow);
            FieldRow row = state.row;

            ColKind kind = cols.get(
                    table.convertColumnIndexToModel(
                            viewColumn)).kind;

            if (row.isMinorBlock()
                    && kind != ColKind.USE) {
                JLabel label = new JLabel(
                        value == null
                                ? ""
                                : value.toString());
                label.setOpaque(true);
                label.setFont(
                        label.getFont().deriveFont(
                                Font.BOLD));
                label.setBackground(
                        new Color(235, 235, 235));
                label.setForeground(Color.DARK_GRAY);
                return label;
            }

            if (row.isClassBranch()) {
                JLabel label = new JLabel(value == null ? "" : value.toString());
                label.setOpaque(true);
                label.setBackground(isSelected
                        ? table.getSelectionBackground() : table.getBackground());
                label.setForeground(isSelected
                        ? table.getSelectionForeground() : table.getForeground());
                if (kind == ColKind.FIELD) {
                    Font font = label.getFont();
                    label.setFont(font.deriveFont(
                            Font.BOLD | Font.ITALIC, font.getSize2D() + 2f));
                }
                return label;
            }

            Component component =
                    delegate.getTableCellRendererComponent(
                            table,
                            value,
                            isSelected,
                            hasFocus,
                            viewRow,
                            viewColumn);

            RowState suppressedOwner = suppressedOwner(state);
            boolean disabled = kind == ColKind.USE && !useCellEnabled(state);
            component.setEnabled(!disabled);
            if (component instanceof JComponent jComponent) {
                if (suppressedOwner != null) {
                    jComponent.setToolTipText("Remembered while "
                            + suppressedOwner.row.label()
                            + " is off; edits stay suppressed until that field is restored.");
                } else if (kind == ColKind.USE && state.row.nested() != null
                        && !useCellEnabled(state)) {
                    jComponent.setToolTipText("Select a nested field first.");
                } else {
                    jComponent.setToolTipText(null);
                }
            }
            if ((row.isContainer() || suppressedOwner != null || disabled) && !isSelected) {
                component.setForeground(Color.GRAY);
            }

            return component;
        }
    }

    private class ButtonRenderer
            extends JButton
            implements TableCellRenderer {

        ButtonRenderer() {
            setOpaque(true);
            chipify(this);
        }

        @Override
        public Component getTableCellRendererComponent(
                JTable table,
                Object value,
                boolean isSelected,
                boolean hasFocus,
                int viewRow,
                int viewColumn) {
            int modelRow =
                    table.convertRowIndexToModel(viewRow);
            int modelColumn =
                    table.convertColumnIndexToModel(
                            viewColumn);

            RowState state = rows.get(modelRow);
            Col col = cols.get(modelColumn);

            setText(value == null
                    ? ""
                    : value.toString());
            setEnabled(
                    isButtonEnabled(
                            state,
                            col,
                            value));
            return this;
        }
    }

    private class ButtonEditor
            extends AbstractCellEditor
            implements TableCellEditor {

        private final JButton button = new JButton();
        private RowState currentState;
        private Col currentCol;
        private boolean opening;

        ButtonEditor() {
            chipify(button);

            button.addActionListener(e -> {
                if (opening) {
                    return;
                }

                RowState state = currentState;
                Col col = currentCol;
                fireEditingStopped();

                if (state == null || col == null) {
                    return;
                }

                FieldRow row = state.row;

                if (row.isMinorBlock()
                        && (col.kind == ColKind.EXPAND
                                || col.kind == ColKind.TREE)) {
                    SwingUtilities.invokeLater(() -> toggleExpand(row.path()));
                    return;
                }

                if (row.isClassBranch() && col.kind == ColKind.TREE) {
                    SwingUtilities.invokeLater(() -> toggleExpand(row.path()));
                    return;
                }

                if (!row.isField()) {
                    return;
                }

                switch (col.kind) {
                    case TREE ->
                            SwingUtilities.invokeLater(
                                    () -> toggleExpand(row.path()));
                    case MOVE_BEFORE ->
                            moveSelectedTo(state, true);
                    case MOVE_AFTER ->
                            moveSelectedTo(state, false);
                    case ACTION -> {
                        if (col.action.enabled(row)) {
                            col.action.run(row);
                        }
                    }
                    case EXPAND -> {
                        opening = true;
                        SwingUtilities.invokeLater(() -> {
                            try {
                                openChildEditor(state);
                            } finally {
                                opening = false;
                            }
                        });
                    }
                    default -> {
                    }
                }
            });
        }

        @Override
        public Component getTableCellEditorComponent(
                JTable table,
                Object value,
                boolean isSelected,
                int viewRow,
                int viewColumn) {
            int modelRow =
                    table.convertRowIndexToModel(viewRow);
            int modelColumn =
                    table.convertColumnIndexToModel(
                            viewColumn);

            currentState = rows.get(modelRow);
            currentCol = cols.get(modelColumn);

            button.setText(value == null
                    ? ""
                    : value.toString());
            button.setEnabled(
                    isButtonEnabled(
                            currentState,
                            currentCol,
                            value));
            return button;
        }

        @Override
        public Object getCellEditorValue() {
            return "";
        }
    }

    // ---- mutable editor state ---------------------------------------------

    private static final class RowState {
        final FieldRow row;
        boolean use;
        boolean customConfigured;
        // Removing every remembered descendant must win over the entered config while
        // this editor is open; otherwise serialization would restore the old subtree.
        boolean nestedCleared;
        // Expanding is inspection, not a configuration change. Preserve untouched
        // inherited/explicit subtrees exactly; only checkbox/reorder edits materialize
        // a newly authored child configuration.
        boolean changed;
        ViewConfigEditor childEditor;
        // The ancestor row whose config this field inherits (ROOT for the root), when
        // the editor inherits recursion; null for a field with a config of its own.
        FieldPath inheritsFrom;
        // A minor field is displayed under the synthetic Minor fields disclosure,
        // while its ViewConfig path remains the real top-level field path.
        boolean minorBranch;

        RowState(FieldRow row) {
            this.row = row;
        }
    }

    private record RowSnapshot(
            boolean use,
            ViewConfigEditor childEditor,
            boolean customConfigured,
            boolean nestedCleared,
            boolean changed) {
    }
}

package objectview.search;

import objectview.demo.MultiView;
import objectview.render.RenderContext;
import objectview.utils.swing.WrapLayout;
import objectview.viewconfig.ViewConfig;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One shared search bar over several per-class sections (a
 * {@link MultiView}). Just two things are shared: the <b>search input</b>
 * (type once; the query fans out to every section) and the <b>config</b>
 * (Search/Sort/View) as single dialogs with one tab per class — the classes as
 * roots, one click to that class's fields.
 *
 * <p>Everything else stays per-section: each engine highlights its own cards and
 * shows its own per-field hit counts + ◀/▶ navigation (the field path on each
 * row identifies the owning panel — it <i>is</i> the panel). The engines work
 * independently; the bar only coordinates the input and the config.
 */
public class MultiSearchBar extends JPanel {

    private final List<SearchPanel> engines = new ArrayList<>();
    private final JTextField field = new JTextField(30);
    private final JCheckBox fieldHighlight = new JCheckBox("Highlight fields");
    private final JButton sortButton = new JButton("Sort");
    private final JCheckBox showEmptyInAllTabs =
            new JCheckBox("Show empty fields");
    private final JCheckBox imageThumbnails = new JCheckBox("Show image thumbnails");
    private final JCheckBox captionsOnlyInAllTabs =
            new JCheckBox("Top-level captions only");
    private final javax.swing.Timer debounce;
    private final JTabbedPane hitNavigationTabs = new JTabbedPane();
    private final List<Runnable> unbindSearchListeners = new ArrayList<>();
    private Consumer<SearchPanel> navigatorSelection = ignored -> { };
    private boolean rebuildingNavigators;
    private boolean synchronizingAllTabControls;
    private final RenderContext viewContext;
    private final JPanel searchToolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    private final JPanel displayToolbar = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 2));
    private JDialog configDialog;

    public MultiSearchBar(List<SearchPanel> engines) {
        this(engines, null);
    }

    public MultiSearchBar(List<SearchPanel> engines, RenderContext viewContext) {
        this(engines, viewContext, null);
    }

    public MultiSearchBar(List<SearchPanel> engines, RenderContext viewContext, Action sourceFields) {
        super(new BorderLayout(0, 4));
        this.viewContext = viewContext;

        field.setBorder(BorderFactory.createTitledBorder("Search"));
        debounce = new javax.swing.Timer(150, e -> runSearch());
        debounce.setRepeats(false);
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { queryChanged(); }
            @Override public void removeUpdate(DocumentEvent e) { queryChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { queryChanged(); }
        });

        fieldHighlight.addItemListener(e -> {
            for (SearchPanel eng : this.engines) {
                eng.setFieldHighlight(fieldHighlight.isSelected());
            }
            runSearch();
        });

        JButton searchCfg = new JButton("Search Config…");
        JButton sortCfg = new JButton("Sort Config…");
        JButton viewCfg = new JButton("View Config…");
        searchCfg.addActionListener(e -> openConfig("Search Configuration",
                                                    SearchPanel::searchEditor,
                                                    SearchPanel::applySearch));
        sortCfg.addActionListener(e -> openConfig("Sort Configuration",
                                                  SearchPanel::sortEditor, SearchPanel::applySort,
                                                  true));
        viewCfg.addActionListener(e -> openConfig("View Configuration",
                                                  SearchPanel::viewConfiguration, SearchPanel::applyView,
                                                  false));

        searchToolbar.add(field);
        searchToolbar.add(fieldHighlight);
        searchToolbar.add(searchCfg);
        searchToolbar.add(sortCfg);
        searchToolbar.add(viewCfg);

        sortButton.addActionListener(ignored -> sortVisibleTabs());
        showEmptyInAllTabs.addActionListener(ignored -> {
            if (synchronizingAllTabControls) return;
            boolean visible = showEmptyInAllTabs.isSelected();
            if (viewContext == null) engines.forEach(engine -> engine.showEmptyFields(visible));
            else viewContext.showEmptyFields(visible);
        });
        captionsOnlyInAllTabs.addActionListener(ignored ->
                applyCaptionsChoice(captionsOnlyInAllTabs.isSelected()));
        displayToolbar.add(sortButton);
        displayToolbar.add(showEmptyInAllTabs);
        if (viewContext != null) {
            imageThumbnails.setSelected(viewContext.showsImageThumbnails());
            imageThumbnails.setToolTipText("Show smaller images on cards. Double-click an image to open it full size.");
            imageThumbnails.addActionListener(ignored ->
                    viewContext.showImageThumbnails(imageThumbnails.isSelected()));
            displayToolbar.add(imageThumbnails);
        }
        displayToolbar.add(captionsOnlyInAllTabs);
        if (sourceFields != null) displayToolbar.add(new JCheckBox(sourceFields));

        JPanel controls = new JPanel();
        controls.setLayout(new BoxLayout(controls, BoxLayout.Y_AXIS));
        controls.add(searchToolbar);
        controls.add(displayToolbar);
        add(controls, BorderLayout.NORTH);

        hitNavigationTabs.setPreferredSize(new Dimension(640, 210));
        hitNavigationTabs.setVisible(false);
        hitNavigationTabs.addChangeListener(ignored -> {
            SearchPanel selected = selectedNavigator();
            if (!rebuildingNavigators && selected != null) navigatorSelection.accept(selected);
        });
        add(hitNavigationTabs, BorderLayout.CENTER);
        showEngines(engines);
    }

    private void queryChanged() {
        // Clearing the shared field ends the override immediately, even while
        // some sections still hold hits from the previous debounced query.
        if (field.getText().isBlank()) synchronizeCaptionControl();
        if (!engines.isEmpty()) debounce.restart();
    }

    /** Carries the current reading state into another host without linking the controls. */
    public void startFrom(MultiSearchBar previousHost) {
        field.setText(previousHost.field.getText());
        fieldHighlight.setSelected(previousHost.fieldHighlight.isSelected());
    }

    /**
     * Replaces the class sections coordinated by this bar without replacing the bar.
     * MultiView uses this when the reader hides or shows a section: the query text and
     * highlight choice stay put, while hidden sections stop producing invisible hits
     * and configuration tabs.
     */
    public void showEngines(List<SearchPanel> visible) {
        bindEngines(visible, false);
    }

    /** Reparents live hit navigators without clearing their query or navigation state. */
    public void moveEngines(List<SearchPanel> visible) {
        bindEngines(visible, true);
    }

    private void bindEngines(List<SearchPanel> visible, boolean moving) {
        List<SearchPanel> next = visible == null ? List.of() : List.copyOf(visible);
        if (!engines.equals(next) && configDialog != null) configDialog.dispose();
        SearchPanel selected = selectedNavigator();
        unbindSearchListeners.forEach(Runnable::run);
        unbindSearchListeners.clear();
        if (!moving) {
            for (SearchPanel engine : engines) {
                if (!next.contains(engine)) engine.runCoordinatedSearch("");
            }
        }
        engines.clear();
        engines.addAll(next);
        searchToolbar.setVisible(!engines.isEmpty());
        synchronizeAllTabControls();
        rebuildingNavigators = true;
        try {
            hitNavigationTabs.removeAll();
            for (SearchPanel engine : engines) {
                engine.setCoordinated(true);
                engine.setNavigationVisibilityOwnedByContainer(true);
                engine.setFieldHighlight(fieldHighlight.isSelected());
                hitNavigationTabs.addTab(engine.sectionTypeName(), engine);
                unbindSearchListeners.add(SearchTabMarker.follow(hitNavigationTabs, engine, engine,
                        this::synchronizeCaptionControl));
            }
            if (selected != null && next.contains(selected)) selectNavigator(selected);
        } finally {
            rebuildingNavigators = false;
        }
        if (moving) {
            engines.forEach(engine -> engine.syncCoordinatedQuery(field.getText()));
            updateHitNavigationVisibility();
        } else {
            runSearch();
        }
        revalidate();
        repaint();
    }

    private void synchronizeAllTabControls() {
        synchronizingAllTabControls = true;
        try {
            boolean multipleTabs = engines.size() > 1;
            displayToolbar.setBorder(multipleTabs ? BorderFactory.createTitledBorder("All tabs") : null);
            sortButton.setToolTipText(multipleTabs
                    ? "Sort every visible tab by that tab's own Sort configuration."
                    : "Sort by the current Sort configuration.");
            sortButton.setEnabled(!engines.isEmpty());
            SearchPanel first = engines.isEmpty() ? null : engines.get(0);
            Boolean showEmpty = viewContext == null ? null : viewContext.defaultEmptyFieldsVisible();
            if (showEmpty == null && first != null) {
                showEmpty = first.viewEditor().emptyFieldsVisibleChoice();
            }
            if (showEmpty == null && viewContext != null) showEmpty = ViewConfig.SHOW_EMPTY_FIELDS_BY_DEFAULT;
            showEmptyInAllTabs.setEnabled(showEmpty != null);
            if (showEmpty != null) showEmptyInAllTabs.setSelected(showEmpty);
            synchronizeCaptionControl();
        } finally {
            synchronizingAllTabControls = false;
        }
    }

    private void synchronizeCaptionControl() {
        SearchPanel first = engines.isEmpty() ? null : engines.get(0);
        Boolean captionsOnly = viewContext != null ? Boolean.valueOf(viewContext.rootsStartFolded())
                : first == null ? null : first.viewEditor().rootsFoldedChoice();
        boolean showingMatches = !field.getText().isBlank() && Boolean.TRUE.equals(captionsOnly)
                && engines.stream().anyMatch(SearchPanel::searchOpensFoldedCards);
        captionsOnlyInAllTabs.setEnabled(captionsOnly != null && !showingMatches);
        captionsOnlyInAllTabs.setSelected(Boolean.TRUE.equals(captionsOnly) && !showingMatches);
        captionsOnlyInAllTabs.setToolTipText(showingMatches
                ? "Search opens matching cards. Clear the search to use the captions-only control."
                : "Start top-level cards as captions only.");
    }

    private void applyCaptionsChoice(boolean selected) {
        if (synchronizingAllTabControls) return;
        if (viewContext != null) viewContext.setRootsStartFolded(selected);
        for (SearchPanel engine : engines) {
            engine.viewEditor().rootsFoldedChoice(selected);
            engine.applyView();
        }
        synchronizeCaptionControl();
    }

    private void sortVisibleTabs() {
        sortButton.setEnabled(false);
        sortButton.setText("Sorting…");
        javax.swing.Timer start = new javax.swing.Timer(50, ignored -> {
            try {
                engines.forEach(SearchPanel::applySort);
            } finally {
                sortButton.setText("Sort");
                sortButton.setEnabled(!engines.isEmpty());
            }
        });
        start.setRepeats(false);
        start.start();
    }

    private void runSearch() {
        updateHitNavigationVisibility();
        for (SearchPanel e : engines) {
            e.runCoordinatedSearch(field.getText());
        }
        synchronizeCaptionControl();
        revalidate();
    }

    private void updateHitNavigationVisibility() {
        String query = field.getText();
        hitNavigationTabs.setVisible(!engines.isEmpty()
                && query != null && !query.isBlank());
    }

    JTabbedPane hitNavigationTabs() {
        return hitNavigationTabs;
    }

    public SearchPanel selectedNavigator() {
        return (SearchPanel) hitNavigationTabs.getSelectedComponent();
    }

    public void selectNavigator(SearchPanel engine) {
        if (engine == null) hitNavigationTabs.setSelectedIndex(-1);
        else if (engines.contains(engine)) hitNavigationTabs.setSelectedComponent(engine);
    }

    public void onNavigatorSelected(Consumer<SearchPanel> listener) {
        navigatorSelection = listener;
    }

    // Single config dialog with one tab per class (classes as roots): each tab
    // hosts that section's editor. Apply belongs to the visible class tab; changing
    // one class's configuration must not re-run every hidden class section.
    private void openConfig(String title,
                            Function<SearchPanel, JComponent> editor,
                            Consumer<SearchPanel> onApply) {
        openConfig(title, editor, onApply, false);
    }

    private void openConfig(String title,
                            Function<SearchPanel, JComponent> editor,
                            Consumer<SearchPanel> onApply,
                            boolean sortConfiguration) {
        if (configDialog != null) configDialog.dispose();
        List<SearchPanel> sections = List.copyOf(engines);
        JTabbedPane tabs = configTabs(sections, editor);

        JDialog dialog = new JDialog(
                SwingUtilities.getWindowAncestor(this), title,
                Dialog.ModalityType.MODELESS);
        configDialog = dialog;
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        JButton apply = new JButton();
        JLabel state = new JLabel(" ");
        Runnable labelApply = () -> {
            int selected = tabs.getSelectedIndex();
            apply.setText(selected < 0 ? "Apply"
                    : "Apply to " + tabs.getTitleAt(selected));
            apply.setEnabled(selected >= 0 && (!sortConfiguration
                    || sections.get(selected).hasUnappliedSortConfiguration()));
            if (sortConfiguration && selected >= 0) {
                state.setText(sections.get(selected).isSortedByCurrentSortConfiguration()
                                ? "Instances are sorted by this configuration."
                                : "This configuration has not been applied.");
            }
        };
        labelApply.run();
        tabs.addChangeListener(e -> labelApply.run());
        if (sortConfiguration) {
            sections.forEach(engine -> engine.setSortConfigurationListener(labelApply));
        }
        apply.addActionListener(a -> {
            int selected = tabs.getSelectedIndex();
            if (selected < 0 || selected >= sections.size()) return;
            if (!sortConfiguration) {
                applySelected(tabs, sections, onApply);
                synchronizeAllTabControls();
                return;
            }
            apply.setEnabled(false);
            apply.setText("Sorting " + tabs.getTitleAt(selected) + "…");
            state.setText("Sorting " + tabs.getTitleAt(selected) + " instances…");
            // Let Swing paint the explicit running state before the synchronous
            // sorter starts; the button remains disabled until it finishes.
            javax.swing.Timer start = new javax.swing.Timer(50, ignored -> {
                try {
                    applySelected(tabs, sections, onApply);
                } finally {
                    labelApply.run();
                }
            });
            start.setRepeats(false);
            start.start();
        });
        JPanel south = new JPanel(new BorderLayout(8, 0));
        south.add(state, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(apply);
        south.add(actions, BorderLayout.EAST);

        dialog.setLayout(new BorderLayout());
        dialog.add(tabs, BorderLayout.CENTER);
        dialog.add(south, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    JTabbedPane configTabs(List<SearchPanel> sections, Function<SearchPanel, JComponent> editor) {
        JTabbedPane tabs = new JTabbedPane();
        for (SearchPanel section : sections) tabs.addTab(section.sectionTypeName(), editor.apply(section));
        SearchPanel selected = selectedNavigator();
        if (selected != null && sections.contains(selected)) tabs.setSelectedIndex(sections.indexOf(selected));
        return tabs;
    }

    /** Applies a tabbed configuration only to the section named by the visible tab. */
    static <T> void applySelected(
            JTabbedPane tabs, List<T> sections, Consumer<T> apply) {
        if (tabs == null || sections == null || apply == null) return;
        int selected = tabs.getSelectedIndex();
        if (selected < 0 || selected >= sections.size()) return;
        apply.accept(sections.get(selected));
    }

}

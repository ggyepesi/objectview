package objectview.render;

import objectview.Viewable;
import objectview.group.GroupNode;
import objectview.group.StrictMemberHierarchy;
import objectview.group.ViewableGroup;
import objectview.group.ViewableGroupFields;
import objectview.utils.swing.ScrollPaneUtils;
import objectview.utils.swing.WrapLayout;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.prefs.Preferences;

/**
 * Compact hierarchical navigation for {@link ViewableGroup}s.
 *
 * <p>The {@link JTree} remains the one group outline: it owns counts, selection and
 * keyboard navigation. The selected group can reveal its ordinary ObjectView card in
 * one details area for standalone outlines.</p>
 */
public class GroupTreeView extends JPanel {
    private final ViewableGroup<?> rootGroup;
    private final boolean forest;
    private final Predicate<ViewableGroup<?>> showCounts;
    private final boolean navigation;
    private final RenderContext renderContext;
    private final Runnable detachEmptyFieldsListener;
    private final JTree tree;
    private final JScrollPane treeScrollPane;
    private final JSplitPane outlineAndDetails;
    private final JPanel detailsHost = new JPanel(new BorderLayout());
    private final JScrollPane detailsScrollPane = new JScrollPane(detailsHost);
    private final JPanel controls;
    private final JButton showButton;
    private final JToggleButton detailsButton;
    private final JTextField groupSearch = new JTextField(16);
    private final JButton previousMatch = new JButton("\u25c0");
    private final JButton nextMatch = new JButton("\u25b6");
    private final JLabel matchStatus = new JLabel(" ");
    private final JToggleButton sortByName = new JToggleButton("Sort groups by name");
    private final JLabel status;
    private DefaultMutableTreeNode fullRoot;
    private ViewableGroup<?> focusGroup;
    private Preferences focusPreferences;
    private JButton focusSelected;
    private JButton focusCommon;
    private JButton openParent;
    private JButton toggleFocus;
    private JButton clearFocus;
    private Consumer<ViewableGroup<?>> showGroupHandler;
    private Consumer<ViewableGroup<?>> selectionHandler;
    private Consumer<List<ViewableGroup<?>>> selectionSetHandler = ignored -> {};
    private ViewableGroup<?> detailsGroup;
    private Card detailsCard;
    private boolean detailsExpanded;
    private boolean standaloneDetails = true;
    private List<ViewableGroup<?>> searchMatches = List.of();
    private int searchMatchIndex = -1;

    public GroupTreeView(ViewableGroup<?> rootGroup) {
        this(rootGroup, new RenderContext());
    }

    public GroupTreeView(ViewableGroup<?> rootGroup, RenderContext renderContext) {
        this(rootGroup, renderContext, false);
    }

    GroupTreeView(ViewableGroup<?> rootGroup, RenderContext renderContext, boolean forest) {
        this(rootGroup, renderContext, forest, false, ignored -> true);
    }

    /** The same group outline, with selection and detail controls owned by its host. */
    public static GroupTreeView navigation(ViewableGroup<?> rootGroup,
            Predicate<ViewableGroup<?>> showCounts) {
        return new GroupTreeView(rootGroup, new RenderContext(), true, true, showCounts);
    }

    private GroupTreeView(ViewableGroup<?> rootGroup, RenderContext renderContext, boolean forest,
            boolean navigation, Predicate<ViewableGroup<?>> showCounts) {
        this.rootGroup = java.util.Objects.requireNonNull(rootGroup, "rootGroup");
        this.forest = forest;
        this.navigation = navigation;
        this.showCounts = showCounts;
        this.renderContext = java.util.Objects.requireNonNull(
                renderContext, "renderContext");
        setLayout(new BorderLayout(4, 4));

        detachEmptyFieldsListener = renderContext.onEmptyFieldsChanged(visible -> {
            detailsCard = null;
            if (detailsExpanded) showDetails(selectedGroup());
        });

        fullRoot = buildNode(rootGroup, false);
        tree = new JTree(new DefaultTreeModel(fullRoot));
        tree.setRootVisible(!forest);
        tree.setShowsRootHandles(true);
        tree.setToggleClickCount(0); // Keep caption selection separate from the disclosure arrow.
        tree.addTreeWillExpandListener(new TreeWillExpandListener() {
            @Override public void treeWillExpand(TreeExpansionEvent event) {
                var node = (OutlineNode) event.getPath().getLastPathComponent();
                if (node.loadChildren()) ((DefaultTreeModel) tree.getModel()).nodeStructureChanged(node);
            }

            @Override public void treeWillCollapse(TreeExpansionEvent event) { }
        });
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.addTreeSelectionListener(event -> {
            ViewableGroup<?> selected = selectedGroup();
            updateFocusControls();
            if (detailsExpanded) showDetails(selected);
            if (selectionHandler != null) selectionHandler.accept(selected);
            selectionSetHandler.accept(selectedGroups());
        });
        tree.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke("ENTER"), "showGroup");
        tree.getActionMap().put("showGroup", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                showSelectedGroup();
            }
        });
        tree.expandPath(new TreePath(fullRoot));
        expandInitiallyVisibleNodes();
        tree.setSelectionRow(0);
        treeScrollPane = new JScrollPane(tree);

        groupSearch.setBorder(BorderFactory.createTitledBorder("Search"));
        groupSearch.setToolTipText("Search group names in this outline");
        groupSearch.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { updateGroupSearch(); }
            @Override public void removeUpdate(DocumentEvent event) { updateGroupSearch(); }
            @Override public void changedUpdate(DocumentEvent event) { updateGroupSearch(); }
        });
        previousMatch.setToolTipText("Previous matching group");
        nextMatch.setToolTipText("Next matching group");
        previousMatch.addActionListener(event -> moveSearchMatch(-1));
        nextMatch.addActionListener(event -> moveSearchMatch(1));
        sortByName.setToolTipText(
                "Sort sibling groups by name; turn off to restore their declared order");
        sortByName.addActionListener(event -> rebuildTree());
        previousMatch.setEnabled(false);
        nextMatch.setEnabled(false);

        outlineAndDetails = new JSplitPane(
                JSplitPane.VERTICAL_SPLIT, treeScrollPane, null);
        outlineAndDetails.setResizeWeight(0.7);
        outlineAndDetails.setDividerSize(0);
        outlineAndDetails.setBorder(null);

        detailsButton = new JToggleButton("Show group fields");
        detailsButton.setToolTipText(
                "Show or hide the selected group's ordinary ObjectView fields");
        detailsButton.addActionListener(event ->
                setDetailsExpanded(detailsButton.isSelected()));

        showButton = new JButton("Show instances");
        showButton.addActionListener(event -> showSelectedGroup());
        controls = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 2));
        controls.add(detailsButton);
        controls.add(showButton);

        status = new JLabel(" ");
        status.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        JPanel searchRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        searchRow.add(groupSearch);
        searchRow.add(previousMatch);
        searchRow.add(nextMatch);
        searchRow.add(matchStatus);
        searchRow.add(sortByName);
        JPanel header = new JPanel(new BorderLayout());
        header.add(ScrollPaneUtils.horizontalOnly(searchRow), BorderLayout.CENTER);
        header.add(status, BorderLayout.SOUTH);
        if (navigation) {
            add(treeScrollPane, BorderLayout.CENTER);
        } else {
            add(header, BorderLayout.NORTH);
            add(outlineAndDetails, BorderLayout.CENTER);
            add(controls, BorderLayout.SOUTH);
        }
    }

    private DefaultMutableTreeNode buildNode(
            ViewableGroup<?> group, boolean sortByName) {
        Set<ViewableGroup<?>> placed = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<ViewableGroup<?>> path = Collections.newSetFromMap(new IdentityHashMap<>());
        if (forest) {
            var container = outlineNode(group);
            var roots = new ArrayList<>(group.getChildren());
            order(roots, sortByName);
            for (var root : roots) container.add(buildSemanticNode(root, Map.of(), placed, path, sortByName));
            return container;
        }
        return buildSemanticNode(group, Map.of(), placed, path, sortByName);
    }

    /**
     * Preserve authored nesting, then refine only the current sibling set by effective
     * membership. Leaf groups are the semantic buckets; structural nodes with their own
     * authored children stay where their producer put them.
     */
    private void addChildForest(
            DefaultMutableTreeNode parentNode,
            Collection<? extends ViewableGroup<?>> source,
            Set<ViewableGroup<?>> placed,
            Set<ViewableGroup<?>> path,
            boolean sortByName) {
        List<ViewableGroup<?>> children = source == null ? new ArrayList<>()
                : new ArrayList<>(source);
        Map<ViewableGroup<?>, ViewableGroup<?>> semanticParents =
                StrictMemberHierarchy.parents(children, ViewableGroup::getMembers,
                        child -> child.inferParentsFromMembers() && child.getChildren().isEmpty());
        Map<ViewableGroup<?>, List<ViewableGroup<?>>> semanticChildren =
                new IdentityHashMap<>();
        semanticParents.forEach((child, parent) ->
                semanticChildren.computeIfAbsent(parent, ignored -> new ArrayList<>())
                        .add(child));
        List<ViewableGroup<?>> roots = children.stream()
                .filter(child -> !semanticParents.containsKey(child))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        order(roots, sortByName);
        for (ViewableGroup<?> root : roots) {
            parentNode.add(buildSemanticNode(root,
                    semanticChildren, placed, path, sortByName));
        }
    }

    private DefaultMutableTreeNode buildSemanticNode(
            ViewableGroup<?> group,
            Map<ViewableGroup<?>, List<ViewableGroup<?>>> semanticChildren,
            Set<ViewableGroup<?>> placed,
            Set<ViewableGroup<?>> path,
            boolean sortByName) {
        var node = outlineNode(group);
        if (!path.add(group)) return node;
        // Inferred children are specific to this sibling set. Keep their tree
        // entries available for navigation even at a repeated placement.
        if (placed.add(group) || semanticChildren.containsKey(group)) {
            populateChildren(node, group, semanticChildren, placed, path, sortByName);
        } else if (!group.getChildren().isEmpty()) {
            // A repeated placement can open too. Defer it so several alternate
            // parents do not unfold every possible path at startup.
            node.pendingChildren = () -> populateChildren(
                    node, group, semanticChildren, placed, node.groupPath(), sortByName);
        }
        path.remove(group);
        return node;
    }

    private void populateChildren(OutlineNode node, ViewableGroup<?> group,
            Map<ViewableGroup<?>, List<ViewableGroup<?>>> semanticChildren,
            Set<ViewableGroup<?>> placed, Set<ViewableGroup<?>> path, boolean sortByName) {
        addChildForest(node, group.getChildren(), placed, path, sortByName);
        List<ViewableGroup<?>> inferred = new ArrayList<>(
                semanticChildren.getOrDefault(group, List.of()));
        order(inferred, sortByName);
        for (ViewableGroup<?> child : inferred) {
            node.add(buildSemanticNode(child, semanticChildren, placed, path, sortByName));
        }
    }

    private OutlineNode outlineNode(ViewableGroup<?> group) {
        return new OutlineNode(new GroupNode(group, showCounts.test(group), navigation));
    }

    private static final class OutlineNode extends DefaultMutableTreeNode {
        private Runnable pendingChildren;

        private OutlineNode(GroupNode group) {
            super(group);
        }

        @Override public boolean isLeaf() {
            return pendingChildren == null && super.isLeaf();
        }

        private boolean loadChildren() {
            if (pendingChildren == null) return false;
            Runnable load = pendingChildren;
            pendingChildren = null;
            load.run();
            return true;
        }

        private Set<ViewableGroup<?>> groupPath() {
            Set<ViewableGroup<?>> path = Collections.newSetFromMap(new IdentityHashMap<>());
            for (TreeNode ancestor : getPath()) {
                path.add(((GroupNode) ((OutlineNode) ancestor).getUserObject()).group());
            }
            return path;
        }
    }

    private static void order(
            List<? extends ViewableGroup<?>> groups, boolean sortByName) {
        if (!sortByName) return;
        groups.sort(Comparator.comparing(
                child -> String.valueOf(child.getDisplayName()),
                String.CASE_INSENSITIVE_ORDER));
    }

    /** Reprojects a changed group hierarchy, preserving the visible branches and selection. */
    public void refreshGroups() {
        ViewableGroup<?> selected = selectedGroup();
        var expanded = tree.getExpandedDescendants(new TreePath(tree.getModel().getRoot()));
        List<ViewableGroup<?>> open = expanded == null ? List.of() : Collections.list(expanded).stream()
                .<ViewableGroup<?>>map(path -> getViewableGroup(
                        (DefaultMutableTreeNode) path.getLastPathComponent())).toList();
        fullRoot = buildNode(rootGroup, sortByName.isSelected());
        ((DefaultTreeModel) tree.getModel()).setRoot(fullRoot);
        tree.expandPath(new TreePath(fullRoot));
        open.forEach(group -> setGroupExpanded(group, true));
        if (selected != null) selectGroup(selected, false);
        updateGroupSearch();
    }

    private void rebuildTree() {
        ViewableGroup<?> selected = selectedGroup();
        boolean focused = isFocused();
        fullRoot = buildNode(rootGroup, sortByName.isSelected());
        DefaultMutableTreeNode focusNode = focused
                ? findNode(fullRoot, group -> group == focusGroup) : null;
        // A focused group that is no longer in the outline cannot be returned to. Forget it
        // for this view; the saved preference stays so it applies again if the group returns.
        if (focusGroup != null && findNode(fullRoot, group -> group == focusGroup) == null) {
            focusGroup = null;
        }
        installRoot(focusNode == null ? fullRoot : focusNode, selected);
        updateGroupSearch();
    }

    private void installRoot(DefaultMutableTreeNode root, ViewableGroup<?> selected) {
        // Keep the full outline intact. Swing uses paths relative to its current root.
        DefaultMutableTreeNode shown = root == null ? fullRoot : root;
        ((DefaultTreeModel) tree.getModel()).setRoot(shown);
        tree.setRootVisible(!forest || shown != fullRoot);
        tree.expandPath(new TreePath(shown));
        expandInitiallyVisibleNodes();
        TreePath selection = forest && selected == rootGroup ? null : pathFor(selected);
        if (selection == null) {
            tree.setSelectionRow(0);
        } else {
            tree.setSelectionPath(selection);
            tree.scrollPathToVisible(selection);
        }
        updateFocusControls();
    }

    /** Enables a reader-controlled starting group. The optional preferences are scoped by the host. */
    public void enableFocus(Preferences preferences) {
        if (focusSelected != null) return;
        focusPreferences = preferences;
        focusSelected = addControl("Focus on group", () -> changeFocus(selectedGroup()));
        focusSelected.setToolTipText("Show only the selected group and its descendants");
        renderContext.setSelectionEnabled(true);
        renderContext.setMultipleSelectionEnabled(true);
        focusCommon = addControl("Focus on common group", this::focusOnCommonGroup);
        focusCommon.setToolTipText("Find the lowest shared group of the selected instances, "
                + "or of all members in the current group branch when nothing is selected");
        openParent = addControl("Open parent group", this::openFocusParent);
        openParent.setToolTipText("Show the parent of the focused group and keep the selected group in view");
        toggleFocus = addControl("Show full outline", () -> {
            if (isFocused()) showOutline(fullRoot, selectedGroup());
            else showFocus();
        });
        clearFocus = addControl("Clear focus", () -> changeFocus(null));
        clearFocus.setToolTipText("Open the full outline next time");
        String remembered = readFocus();
        if (!remembered.isEmpty()) {
            var node = findNode(fullRoot, group -> remembered.equals(focusKey(group)));
            if (node != null && node != fullRoot) {
                focusGroup = getViewableGroup(node);
                showFocus();
            }
        }
        updateFocusControls();
    }

    private void focusOnCommonGroup() {
        // The selection is shared by the whole window, so it may hold cards from other tabs.
        List<Object> selection = renderContext.selectedObjects();
        Collection<?> members;
        String ignored = "";
        if (selection.isEmpty()) {
            var group = selectedGroup();
            members = group == null ? List.of() : group.branchMembers();
        } else {
            Set<Object> outlined = outlineMembers();
            members = selection.stream().filter(outlined::contains).toList();
            if (members.isEmpty()) {
                setStatusText("None of the selected instances is a member in this outline.");
                return;
            }
            int outside = selection.size() - members.size();
            if (outside > 0) {
                ignored = outside == 1 ? "1 selected instance outside this outline was ignored."
                        : outside + " selected instances outside this outline were ignored.";
            }
        }
        if (members.isEmpty()) {
            setStatusText("Select instances or choose a group with members.");
            return;
        }
        List<ViewableGroup<?>> lowest = lowestCommonGroups(members);
        String note = ignored;
        if (lowest.isEmpty()) {
            setStatusText("No group in this outline is shared by all those instances.");
        } else if (lowest.size() == 1) {
            focusCommonGroup(lowest.get(0), note);
        } else {
            var choices = new JPopupMenu();
            for (var group : lowest) {
                var choice = new JMenuItem(group.getDisplayName());
                choice.addActionListener(event -> focusCommonGroup(group, note));
                choices.add(choice);
            }
            choices.show(focusCommon, 0, focusCommon.getHeight());
        }
    }

    private Set<Object> outlineMembers() {
        Set<Object> members = Collections.newSetFromMap(new IdentityHashMap<>());
        var nodes = fullRoot.breadthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            members.addAll(getViewableGroup((DefaultMutableTreeNode) nodes.nextElement()).getMembers());
        }
        return members;
    }

    private void focusCommonGroup(ViewableGroup<?> group, String note) {
        if (group == rootGroup) {
            showOutline(fullRoot, rootGroup);
            setStatusText(("The full outline is the only shared group. " + note).trim());
        } else {
            changeFocus(group);
            setStatusText(note);
        }
    }

    /** Use the full outline's placements, including inferred nesting and alternate parents. */
    List<ViewableGroup<?>> lowestCommonGroups(Collection<?> members) {
        if (members.isEmpty()) return List.of();
        Map<Object, List<ViewableGroup<?>>> memberGroups = new IdentityHashMap<>();
        members.forEach(member -> memberGroups.put(member, new ArrayList<>()));
        Map<ViewableGroup<?>, List<ViewableGroup<?>>> parents = new IdentityHashMap<>();
        List<ViewableGroup<?>> groups = new ArrayList<>();
        var nodes = fullRoot.breadthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            var node = (DefaultMutableTreeNode) nodes.nextElement();
            var group = getViewableGroup(node);
            var groupParents = parents.computeIfAbsent(group, added -> {
                groups.add(added);
                for (Viewable member : added.getMembers()) {
                    var occurrences = memberGroups.get(member);
                    if (occurrences != null) occurrences.add(added);
                }
                return new ArrayList<>();
            });
            if (node.getParent() instanceof DefaultMutableTreeNode parent) {
                groupParents.add(getViewableGroup(parent));
            }
        }

        Set<ViewableGroup<?>> common = Collections.newSetFromMap(new IdentityHashMap<>());
        common.addAll(groups);
        for (var occurrences : memberGroups.values()) {
            Set<ViewableGroup<?>> ancestors = Collections.newSetFromMap(new IdentityHashMap<>());
            var pending = new ArrayDeque<>(occurrences);
            while (!pending.isEmpty()) {
                var group = pending.removeFirst();
                if (ancestors.add(group)) pending.addAll(parents.get(group));
            }
            common.retainAll(ancestors);
            if (common.isEmpty()) return List.of();
        }
        // The common set is closed upward. Every parent of a common group has
        // a more specific common group directly below it.
        Set<ViewableGroup<?>> higher = Collections.newSetFromMap(new IdentityHashMap<>());
        common.forEach(group -> higher.addAll(parents.get(group)));
        return groups.stream().filter(group -> common.contains(group) && !higher.contains(group)).toList();
    }

    private void changeFocus(ViewableGroup<?> group) {
        rememberFocus(group);
        if (group == null) showOutline(fullRoot, selectedGroup());
        else showFocus();
    }

    private void openFocusParent() {
        if (!isFocused()) return;
        var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
        if (root.getParent() instanceof DefaultMutableTreeNode parent) {
            rememberFocus(parent == fullRoot ? null : getViewableGroup(parent));
            showOutline(parent, selectedGroup());
        }
    }

    private void rememberFocus(ViewableGroup<?> group) {
        focusGroup = group;
        if (focusPreferences != null) {
            try {
                if (group == null) focusPreferences.remove("group");
                else focusPreferences.put("group", focusKey(group));
            } catch (RuntimeException unavailable) {
                // The in-memory focus still works without local preferences.
            }
        }
    }

    private String readFocus() {
        try {
            return focusPreferences == null ? "" : focusPreferences.get("group", "");
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private static String focusKey(ViewableGroup<?> group) {
        var identity = RenderContext.identityOf(group);
        if (identity == null) return "";
        return UUID.nameUUIDFromBytes((identity.type() + '\0' + identity.identifier())
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void showFocus() {
        var node = findNode(fullRoot, group -> group == focusGroup);
        if (node != null) showOutline(node, focusGroup);
    }

    private void showOutline(DefaultMutableTreeNode root, ViewableGroup<?> selected) {
        groupSearch.setText("");
        installRoot(root, selected);
    }

    private boolean isFocused() {
        return tree.getModel().getRoot() != fullRoot;
    }

    private void updateFocusControls() {
        if (clearFocus == null) return;
        ViewableGroup<?> selected = selectedGroup();
        focusSelected.setEnabled(selected != null && selected != rootGroup && selected != focusGroup);
        openParent.setVisible(isFocused());
        toggleFocus.setVisible(focusGroup != null);
        clearFocus.setVisible(focusGroup != null);
        if (focusGroup != null) toggleFocus.setText(isFocused()
                ? "Show full outline" : "Return to " + focusGroup.getDisplayName());
    }

    private void updateGroupSearch() {
        String query = groupSearch.getText() == null
                ? "" : groupSearch.getText().trim().toLowerCase(java.util.Locale.ROOT);
        if (query.isEmpty()) {
            searchMatches = List.of();
            searchMatchIndex = -1;
            matchStatus.setText(" ");
            previousMatch.setEnabled(false);
            nextMatch.setEnabled(false);
            return;
        }
        List<ViewableGroup<?>> matches = new ArrayList<>();
        java.util.Enumeration<?> nodes = ((DefaultMutableTreeNode) tree.getModel().getRoot())
                .breadthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            DefaultMutableTreeNode node = (DefaultMutableTreeNode) nodes.nextElement();
            if (forest && node == fullRoot) continue;
            ViewableGroup<?> group = getViewableGroup(node);
            String name = group == null ? "" : String.valueOf(group.getDisplayName());
            if (name.toLowerCase(java.util.Locale.ROOT).contains(query)) matches.add(group);
        }
        searchMatches = List.copyOf(matches);
        int selected = searchMatches.indexOf(selectedGroup());
        searchMatchIndex = selected >= 0 ? selected : searchMatches.isEmpty() ? -1 : 0;
        updateSearchSelection();
    }

    private void moveSearchMatch(int delta) {
        if (searchMatches.isEmpty()) return;
        searchMatchIndex = Math.floorMod(searchMatchIndex + delta, searchMatches.size());
        updateSearchSelection();
    }

    private void updateSearchSelection() {
        boolean found = searchMatchIndex >= 0 && searchMatchIndex < searchMatches.size();
        previousMatch.setEnabled(searchMatches.size() > 1);
        nextMatch.setEnabled(searchMatches.size() > 1);
        matchStatus.setText(found
                ? (searchMatchIndex + 1) + " of " + searchMatches.size()
                : "No matching groups");
        if (found) selectGroup(searchMatches.get(searchMatchIndex), false);
    }

    private void expandInitiallyVisibleNodes() {
        java.util.Enumeration<?> nodes = ((DefaultMutableTreeNode) tree.getModel().getRoot())
                .breadthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            DefaultMutableTreeNode node = (DefaultMutableTreeNode) nodes.nextElement();
            ViewableGroup<?> group = getViewableGroup(node);
            if (group != null && group.initiallyExpanded()) {
                tree.expandPath(treePath(node));
            }
        }
    }

    private void showSelectedGroup() {
        ViewableGroup<?> selected = selectedGroup();
        if (selected != null && showGroupHandler != null) showGroupHandler.accept(selected);
    }

    /** The member pane owns the selected group's heading and evidence. */
    void useMemberPane() {
        standaloneDetails = false;
        controls.remove(detailsButton);
        controls.setVisible(controls.getComponentCount() > 0);
    }

    private void setDetailsExpanded(boolean expanded) {
        detailsExpanded = expanded && selectedGroup() != null;
        detailsButton.setSelected(detailsExpanded);
        detailsButton.setText(detailsExpanded
                ? "Hide group fields" : "Show group fields");
        if (!detailsExpanded) {
            outlineAndDetails.setBottomComponent(null);
            outlineAndDetails.setDividerSize(0);
            revalidate();
            repaint();
            return;
        }
        showDetails(selectedGroup());
        outlineAndDetails.setBottomComponent(detailsScrollPane);
        outlineAndDetails.setDividerSize(8);
        SwingUtilities.invokeLater(() -> outlineAndDetails.setDividerLocation(0.7));
        revalidate();
        repaint();
    }

    private void showDetails(ViewableGroup<?> group) {
        if (group == null || group == detailsGroup && detailsCard != null) return;
        detailsGroup = group;
        detailsHost.removeAll();
        Viewable description = group.description();
        var config = description == null ? null : Card.literal(group, null, renderContext);
        if (config != null) config.getFields().keySet().removeAll(ViewableGroupFields.NAVIGATION_FIELDS);
        if (description != null) {
            config.getFields().keySet().removeAll(List.of(ViewableGroupFields.DESCRIPTION_FIELD, ViewableGroupFields.KEY_REF));
        }
        detailsCard = new Card(group, config, renderContext, false, true);
        if (description == null) {
            detailsHost.add(detailsCard, BorderLayout.NORTH);
        } else {
            // The description has a card of its own. Render it as part of this
            // group view, using the same schema and link context as the class panel.
            JPanel fields = new JPanel();
            fields.setLayout(new javax.swing.BoxLayout(fields, javax.swing.BoxLayout.Y_AXIS));
            fields.add(detailsCard);
            fields.add(new Card(description, Card.literal(description, null, renderContext), renderContext, false, true));
            detailsHost.add(fields, BorderLayout.NORTH);
        }
        detailsHost.revalidate();
        detailsHost.repaint();
    }

    void dispose() {
        detachEmptyFieldsListener.run();
        setShowGroupHandler(null);
        setSelectionHandler(null);
        setSelectionSetHandler(null);
        detailsExpanded = false;
        detailsGroup = null;
        detailsCard = null;
        detailsHost.removeAll();
    }

    public ViewableGroup<?> getRootGroup() { return rootGroup; }
    public JTree getTree() { return tree; }
    public JScrollPane getTreeScrollPane() { return treeScrollPane; }

    public void setShowGroupHandler(Consumer<ViewableGroup<?>> handler) {
        showGroupHandler = handler;
    }

    public void setSelectionHandler(Consumer<ViewableGroup<?>> handler) {
        selectionHandler = handler;
    }

    /** Enables ordinary modifier-key tree selection. The lead node still controls
     * inspection (members and group fields); the complete set belongs to batch actions. */
    public void setMultipleSelectionEnabled(boolean enabled) {
        tree.getSelectionModel().setSelectionMode(enabled
                ? TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
                : TreeSelectionModel.SINGLE_TREE_SELECTION);
    }

    public void setSelectionSetHandler(
            Consumer<List<ViewableGroup<?>>> handler) {
        selectionSetHandler = handler == null ? ignored -> {} : handler;
    }

    /** Selected groups in tree order, independent of the order modifier-clicks arrived. */
    public List<ViewableGroup<?>> selectedGroups() {
        TreePath[] paths = tree.getSelectionPaths();
        if (paths == null || paths.length == 0) return List.of();
        List<TreePath> ordered = new ArrayList<>(List.of(paths));
        ordered.sort(Comparator.comparingInt(path -> {
            int row = tree.getRowForPath(path);
            return row < 0 ? Integer.MAX_VALUE : row;
        }));
        Set<ViewableGroup<?>> seen = Collections.newSetFromMap(
                new IdentityHashMap<>());
        List<ViewableGroup<?>> result = new ArrayList<>();
        for (TreePath path : ordered) {
            Object node = path.getLastPathComponent();
            ViewableGroup<?> group = node instanceof DefaultMutableTreeNode treeNode
                    ? getViewableGroup(treeNode) : null;
            if (group != null && seen.add(group)) result.add(group);
        }
        return List.copyOf(result);
    }

    /** Keep the explicit action only when selection does not already reveal members. */
    public void setShowButtonVisible(boolean visible) {
        if (visible && showButton.getParent() == null) {
            controls.add(showButton);
        } else if (!visible && showButton.getParent() == controls) {
            controls.remove(showButton);
        }
        controls.setVisible(controls.getComponentCount() > 0);
        controls.revalidate();
        controls.repaint();
    }

    public JButton addControl(String label, Runnable action) {
        JButton button = new JButton(label);
        button.addActionListener(event -> action.run());
        int index = showButton.getParent() == controls
                ? Math.max(0, controls.getComponentCount() - 1)
                : controls.getComponentCount();
        controls.add(button, index);
        controls.setVisible(true);
        controls.revalidate();
        controls.repaint();
        return button;
    }

    public void setStatusText(String text) {
        status.setText(text == null || text.isBlank() ? " " : text);
    }

    public ViewableGroup<?> selectedGroup() {
        Object selected = tree.getLastSelectedPathComponent();
        return selected instanceof DefaultMutableTreeNode node
                ? getViewableGroup(node) : null;
    }

    public ViewableGroup<?> getViewableGroup(DefaultMutableTreeNode node) {
        return node != null && node.getUserObject() instanceof GroupNode groupNode
                ? groupNode.group() : null;
    }

    /** Select and optionally show a group by identity. */
    public boolean selectGroup(ViewableGroup<?> target, boolean show) {
        if (forest && target == rootGroup) return false;
        TreePath path = pathFor(target);
        if (path == null && isFocused() && findNode(fullRoot, group -> group == target) != null) {
            showOutline(fullRoot, target);
            if (show && showGroupHandler != null) showGroupHandler.accept(target);
            return true;
        }
        if (path == null) return false;
        tree.setSelectionPath(path);
        tree.scrollPathToVisible(path);
        if (show && showGroupHandler != null) showGroupHandler.accept(target);
        return true;
    }

    /** Programmatic counterpart of the JTree disclosure arrow. */
    public boolean setGroupExpanded(ViewableGroup<?> group, boolean expanded) {
        TreePath path = pathFor(group);
        if (path == null) return false;
        if (expanded) tree.expandPath(path); else tree.collapsePath(path);
        return true;
    }

    public boolean isGroupExpanded(ViewableGroup<?> group) {
        TreePath path = pathFor(group);
        return path != null && tree.isExpanded(path);
    }

    /** Select a group and show or hide the one shared details area. */
    public boolean setGroupDetailsExpanded(ViewableGroup<?> group, boolean expanded) {
        if (!standaloneDetails) return false;
        if (!selectGroup(group, false)) return false;
        setDetailsExpanded(expanded);
        return true;
    }

    public boolean isGroupDetailsExpanded(ViewableGroup<?> group) {
        return detailsExpanded && detailsGroup == group;
    }

    // Test seam: proves that the details body is the ordinary ObjectView card.
    JComponent groupDetailsComponent(ViewableGroup<?> group) {
        if (!detailsExpanded || detailsGroup != group) return null;
        return group.description() == null ? detailsCard : detailsHost;
    }

    // Test seam: the details card must not fork rendering/navigation policy.
    RenderContext detailsRenderContext() { return renderContext; }

    private TreePath pathFor(ViewableGroup<?> target) {
        if (target == null) return null;
        var node = findNode((DefaultMutableTreeNode) tree.getModel().getRoot(), group -> group == target);
        return node == null ? null : treePath(node);
    }

    private TreePath treePath(DefaultMutableTreeNode node) {
        return new TreePath(((DefaultTreeModel) tree.getModel()).getPathToRoot(node));
    }

    private DefaultMutableTreeNode findNode(DefaultMutableTreeNode root,
            Predicate<ViewableGroup<?>> matches) {
        java.util.Enumeration<?> nodes = root.breadthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            DefaultMutableTreeNode node = (DefaultMutableTreeNode) nodes.nextElement();
            if (matches.test(getViewableGroup(node))) return node;
        }
        return null;
    }
}

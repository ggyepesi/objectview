package objectview.render;

import objectview.Viewable;
import objectview.group.ViewableGroup;
import objectview.field.FieldSchema;
import objectview.search.SearchPanel;
import objectview.search.SearchTabMarker;
import objectview.view.SearchableView;
import objectview.viewconfig.FieldTypeSource;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.*;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

/**
 * Standalone browser composed from the shared {@link GroupTreeView} outline.
 */
public class GroupView extends JPanel {
    private static final int CHILD_TAB = 0;
    private static final int MEMBER_TAB = 1;

    private final GroupMembersView groupMembersView;
    private final GroupTreeView treeView;
    private final GroupList members;
    private final GroupList children;
    private final GroupTabs groupTabs;
    private final JTabbedPane tabs;
    private Consumer<ViewableGroup<?>> showGroupObserver = ignored -> { };

    /** Separates a modeled group's declared child groups from its ordinary members. */
    public record GroupTabs(String childTitle, String memberTitle, Viewable childSample,
                            FieldTypeSource childFields) { }

    public GroupView(ViewableGroup<?> rootGroup) {
        this(rootGroup, new RenderContext());
    }

    /** Uses the host's ordinary render context, so fields shown from the group obey the
     * same links, top-level references and navigation as every neighbouring card. */
    public GroupView(ViewableGroup<?> rootGroup, RenderContext renderContext) {
        this(rootGroup, renderContext, "");
    }

    public GroupView(ViewableGroup<?> rootGroup, RenderContext renderContext, String memberClass) {
        this(rootGroup, renderContext, memberClass, null, null, List.of());
    }

    public GroupView(ViewableGroup<?> rootGroup, RenderContext renderContext, String memberClass,
                     Viewable fieldConfigurationSample, FieldTypeSource fieldTypes,
                     List<SearchPanel.SubtypeConfig> subtypeConfigs) {
        this(rootGroup, fieldConfigurationSample, fieldTypes, null, null, renderContext,
                memberClass, subtypeConfigs, null);
    }

    public GroupView(ViewableGroup<?> rootGroup, RenderContext renderContext, String memberClass,
                     Viewable fieldConfigurationSample, FieldTypeSource fieldTypes,
                     List<SearchPanel.SubtypeConfig> subtypeConfigs, GroupTabs groupTabs) {
        this(rootGroup, fieldConfigurationSample, fieldTypes, null, null, renderContext,
                memberClass, subtypeConfigs, groupTabs);
    }

    /** {@code fieldSchemas}: an instance's own schema; {@code typeSchemas}: a declared
     * type's, by name. */
    public GroupView(
            ViewableGroup<?> rootGroup,
            Viewable fieldConfigurationSample,
            FieldTypeSource fieldTypes,
            java.util.function.Function<Viewable, FieldSchema> fieldSchemas,
            java.util.function.Function<String, FieldSchema> typeSchemas) {
        this(rootGroup, fieldConfigurationSample, fieldTypes, fieldSchemas, typeSchemas,
                new RenderContext(), fieldConfigurationSample == null
                        ? "" : fieldConfigurationSample.typeName(), List.of(), null);
    }

    private GroupView(
            ViewableGroup<?> rootGroup,
            Viewable fieldConfigurationSample,
            FieldTypeSource fieldTypes,
            java.util.function.Function<Viewable, FieldSchema> fieldSchemas,
            java.util.function.Function<String, FieldSchema> typeSchemas,
            RenderContext renderContext, String memberClass, List<SearchPanel.SubtypeConfig> subtypeConfigs,
            GroupTabs groupTabs) {
        super(new BorderLayout());
        this.groupTabs = groupTabs;
        members = new GroupList(fieldConfigurationSample, fieldTypes, subtypeConfigs);
        children = groupTabs == null ? null
                : new GroupList(groupTabs.childSample(), groupTabs.childFields(), List.of());
        tabs = groupTabs == null ? null : new JTabbedPane();
        if (tabs != null) tabs.setName("objectview.group.tabs");
        if (fieldSchemas != null) renderContext.setFieldSchemaResolver(fieldSchemas);
        if (typeSchemas != null) renderContext.setTypeSchemaResolver(typeSchemas);
        renderContext.setInPlaceNavigation(true);
        renderContext.onRootsStartFoldedChanged(() -> {
            members.applyRootDisclosure(renderContext.rootsStartFolded());
            if (children != null) children.applyRootDisclosure(renderContext.rootsStartFolded());
        });
        groupMembersView = new GroupMembersView(
                rootGroup, group -> groupContent(group, renderContext),
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, renderContext, groupTabs != null);
        treeView = groupMembersView.groups();
        if (groupTabs == null) {
            groupMembersView.showMemberScope(memberClass);
        } else {
            groupMembersView.showGroupScope();
            tabs.addTab(groupTabs.childTitle(), new JPanel());
            tabs.addTab(groupTabs.memberTitle(), new JPanel());
            treeView.addDetailsTab(tabs);
        }
        add(groupMembersView, BorderLayout.CENTER);
        showSelectedGroup();
    }

    private JComponent groupContent(
            ViewableGroup<?> group, RenderContext renderContext) {
        showGroupObserver.accept(group);
        var directMembers = group == null ? List.<Viewable>of() : group.getMembers();
        if (groupTabs == null) {
            return members.show(directMembers, renderContext, false, "This group has no instances.");
        }
        var childGroups = group == null ? List.<ViewableGroup<?>>of() : group.getChildren();
        int selected = tabs.getSelectedIndex();
        children.showInTab(tabs, CHILD_TAB, childGroups, renderContext,
                "This group has no child groups.");
        members.showInTab(tabs, MEMBER_TAB, directMembers, renderContext,
                "This group has no members.");
        if (selected == CHILD_TAB && childGroups.isEmpty() && !directMembers.isEmpty()) {
            tabs.setSelectedIndex(MEMBER_TAB);
        } else if (selected == MEMBER_TAB && directMembers.isEmpty() && !childGroups.isEmpty()) {
            tabs.setSelectedIndex(CHILD_TAB);
        }
        return tabs;
    }

    private static final class GroupList {
        private final Viewable sample;
        private final FieldTypeSource fields;
        private final List<SearchPanel.SubtypeConfig> subtypes;
        private SearchableView view;
        private SearchPanel.ConfigState config;
        private String query = "";
        private boolean sorted;
        private boolean searchExpanded;
        private RenderingMode mode = RenderingMode.CARD;
        private Runnable detachTabMarker = () -> {};

        GroupList(Viewable sample, FieldTypeSource fields, List<SearchPanel.SubtypeConfig> subtypes) {
            this.sample = sample;
            this.fields = fields;
            this.subtypes = List.copyOf(subtypes);
        }

        void showInTab(JTabbedPane tabs, int index, Collection<? extends Viewable> values,
                RenderContext context, String emptyMessage) {
            detachTabMarker.run();
            JComponent content = show(values, context, true, emptyMessage);
            tabs.setComponentAt(index, content);
            SearchTabMarker.mark(tabs, content, false);
            detachTabMarker = view == null || view.search() == null ? () -> {}
                    : SearchTabMarker.follow(tabs, view, view.search());
        }

        JComponent show(Collection<? extends Viewable> values, RenderContext context,
                boolean linkedProjection, String emptyMessage) {
            if (view != null) {
                config = view.configState();
                query = view.searchText();
                sorted = view.sorted();
                searchExpanded = view.controlsExpanded();
                mode = view.mode();
                view.dispose();
                view = null;
            }
            if (values.isEmpty()) return new JLabel("  " + emptyMessage);
            view = SearchableView.builder(values).sample(sample).fieldTypes(fields)
                    .subtypeConfigs(subtypes).renderContext(context).columns(2)
                    .linkedProjection(linkedProjection).mode(mode)
                    .configState(config).controlsExpanded(searchExpanded).build();
            if (!query.isBlank() || sorted) view.restoreInteraction(query, sorted);
            return view;
        }

        void applyRootDisclosure(boolean folded) {
            if (view == null || view.search() == null) return;
            SearchPanel search = view.search();
            search.viewEditor().rootsFoldedChoice(folded);
            search.applyView();
        }
    }

    public JPanel getMainPanel() { return treeView; }

    public void enableFocus(Preferences preferences) { treeView.enableFocus(preferences); }
    public ViewableGroup<?> getRootGroup() { return treeView.getRootGroup(); }
    public JTree getTree() { return treeView.getTree(); }
    public JScrollPane getTreeScrollPane() { return treeView.getTreeScrollPane(); }
    public ViewableGroup<?> selectedGroup() { return treeView.selectedGroup(); }
    public void showSelectedGroup() { groupMembersView.showGroup(selectedGroup()); }
    public ViewableGroup<?> getViewableGroup(DefaultMutableTreeNode node) {
        return treeView.getViewableGroup(node);
    }
    public void setShowGroupHandler(Consumer<ViewableGroup<?>> handler) {
        showGroupObserver = handler == null ? ignored -> { } : handler;
    }
    public void setSelectionHandler(Consumer<ViewableGroup<?>> handler) {
        groupMembersView.setSelectionHandler(handler);
    }
    public JButton addControl(String label, Runnable action) {
        return treeView.addControl(label, action);
    }
    public void setStatusText(String text) { treeView.setStatusText(text); }

    public JFrame createFrame() {
        JFrame frame = new JFrame(getRootGroup().getDisplayName());
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setContentPane(this);
        frame.setSize(1200, 700);
        frame.setLocationRelativeTo(null);
        frame.setResizable(true);
        return frame;
    }

    public void showFrame() { createFrame().setVisible(true); }
}

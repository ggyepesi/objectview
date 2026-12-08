package objectview.render;

import objectview.Viewable;
import objectview.group.ViewableGroup;
import objectview.group.ViewableGroupFields;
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
import java.util.Set;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

/**
 * Standalone browser composed from the shared {@link GroupTreeView} outline.
 */
public class GroupView extends JPanel {
    private final GroupMembersView groupMembersView;
    private final GroupTreeView treeView;
    private final GroupList members;
    private final GroupList children;
    private final GroupTabs groupTabs;
    private final JTabbedPane tabs = new JTabbedPane();
    private final String memberClass;
    private Consumer<ViewableGroup<?>> showGroupObserver = ignored -> { };
    private Consumer<SearchPanel> coordinatedSearch;
    private String searchSectionName;
    private boolean updatingGroupTabs;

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
        this.memberClass = memberClass;
        members = new GroupList(fieldConfigurationSample, fieldTypes, subtypeConfigs);
        children = new GroupList(groupTabs == null ? null : groupTabs.childSample(),
                groupTabs == null ? null : groupTabs.childFields(), List.of());
        tabs.setName("objectview.group.tabs");
        if (fieldSchemas != null) renderContext.setFieldSchemaResolver(fieldSchemas);
        if (typeSchemas != null) renderContext.setTypeSchemaResolver(typeSchemas);
        renderContext.setInPlaceNavigation(true);
        renderContext.onRootsStartFoldedChanged(() -> {
            members.applyRootDisclosure(renderContext.rootsStartFolded());
            children.applyRootDisclosure(renderContext.rootsStartFolded());
        });
        groupMembersView = new GroupMembersView(
                rootGroup, group -> groupContent(group, renderContext),
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, renderContext, groupTabs != null);
        treeView = groupMembersView.groups();
        if (groupTabs == null) {
            groupMembersView.showMemberScope(memberClass);
        } else {
            groupMembersView.showGroupScope();
        }
        members.tabContent = new JPanel();
        tabs.addTab(groupTabs == null ? "Members" : groupTabs.memberTitle(), members.tabContent);
        treeView.addDetailsTab(tabs);
        tabs.addChangeListener(ignored -> publishSearch());
        add(groupMembersView, BorderLayout.CENTER);
        showSelectedGroup();
    }

    private JComponent groupContent(
            ViewableGroup<?> group, RenderContext renderContext) {
        showGroupObserver.accept(group);
        var directMembers = group == null ? List.<Viewable>of() : group.getMembers();
        var childGroups = group == null ? List.<ViewableGroup<?>>of() : group.getChildren();
        Component selected = tabs.getSelectedComponent();
        boolean childrenSelected = selected == children.tabContent;
        boolean membersSelected = selected == members.tabContent;
        updatingGroupTabs = true;
        try {
            if (childGroups.isEmpty()) children.removeTab();
            else children.showInTab(groupTabs == null ? "Children" : groupTabs.childTitle(),
                    childGroups, renderContext, "This group has no child groups.");
            members.showInTab(groupTabs == null ? "Members" : groupTabs.memberTitle(), directMembers, renderContext,
                    "This group has no members.");
            if (!childGroups.isEmpty() && (childrenSelected || membersSelected && directMembers.isEmpty())) {
                tabs.setSelectedComponent(children.tabContent);
            } else if (membersSelected || childrenSelected) tabs.setSelectedComponent(members.tabContent);
        } finally {
            updatingGroupTabs = false;
        }
        publishSearch();
        return tabs;
    }

    /** Shares the selected group's current instance browser with the surrounding search bar. */
    public void coordinateSearch(String sectionName, Consumer<SearchPanel> changed) {
        searchSectionName = sectionName;
        coordinatedSearch = changed;
        showSelectedGroup();
    }

    private void publishSearch() {
        if (coordinatedSearch == null || updatingGroupTabs) return;
        var selected = tabs.getSelectedComponent();
        coordinatedSearch.accept(selected instanceof SearchableView view ? view.search() : null);
    }

    private final class GroupList {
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
        private JComponent tabContent;

        GroupList(Viewable sample, FieldTypeSource fields, List<SearchPanel.SubtypeConfig> subtypes) {
            this.sample = sample;
            this.fields = fields;
            this.subtypes = List.copyOf(subtypes);
        }

        void showInTab(String title, Collection<? extends Viewable> values,
                RenderContext context, String emptyMessage) {
            detachTabMarker.run();
            int index = tabs.indexOfComponent(tabContent);
            JComponent content = show(values, context, emptyMessage);
            if (index < 0) tabs.insertTab(title, null, content, null, groupTabs == null ? 1 : 0);
            else tabs.setComponentAt(index, content);
            tabContent = content;
            SearchTabMarker.mark(tabs, content, false);
            detachTabMarker = view == null || view.search() == null ? () -> {}
                    : SearchTabMarker.follow(tabs, view, view.search());
        }

        void removeTab() {
            if (tabContent == null) return;
            detachTabMarker.run();
            detachTabMarker = () -> {};
            tabs.remove(tabContent);
            tabContent = null;
            clearView();
        }

        private void clearView() {
            if (view != null) {
                config = view.configState();
                query = view.searchText();
                sorted = view.sorted();
                searchExpanded = view.controlsExpanded();
                mode = view.mode();
                view.dispose();
                view = null;
            }
        }

        JComponent show(Collection<? extends Viewable> values, RenderContext context, String emptyMessage) {
            clearView();
            if (values.isEmpty() && coordinatedSearch == null) return new JLabel("  " + emptyMessage);
            view = SearchableView.builder(values).sample(sample).fieldTypes(fields)
                    .subtypeConfigs(subtypes).renderContext(context).columns(2)
                    .sectionName(searchName()).coordinated(coordinatedSearch != null)
                    .inlineControls(coordinatedSearch == null).emptyMessage(emptyMessage)
                    .hiddenFields(this == children ? ViewableGroupFields.NAVIGATION_FIELDS : Set.of())
                    .linkedProjection(this == children || groupTabs != null).mode(mode)
                    .configState(config).controlsExpanded(searchExpanded).build();
            if (sorted || coordinatedSearch == null && !query.isBlank()) {
                view.restoreInteraction(coordinatedSearch == null ? query : "", sorted);
            }
            return view;
        }

        private String searchName() {
            if (searchSectionName == null) return null;
            if (this == children) return searchSectionName + " children";
            return searchSectionName.equals(memberClass) || memberClass == null || memberClass.isBlank()
                    ? searchSectionName : searchSectionName + " members";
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

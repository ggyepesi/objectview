package objectview.render;

import objectview.Viewable;
import objectview.group.ViewableGroup;
import objectview.field.FieldSchema;
import objectview.search.SearchPanel;
import objectview.view.SearchableView;
import objectview.viewconfig.FieldTypeSource;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * Standalone browser composed from the shared {@link GroupTreeView} outline.
 */
public class GroupView extends JPanel {
    private final GroupMembersView groupMembersView;
    private final GroupTreeView treeView;
    private final Viewable fieldConfigurationSample;
    private final FieldTypeSource fieldTypes;
    private final List<SearchPanel.SubtypeConfig> subtypeConfigs;
    private Consumer<ViewableGroup<?>> showGroupObserver = ignored -> { };
    private SearchableView activeMemberView;
    private SearchPanel.ConfigState memberConfig;
    private String memberQuery = "";
    private boolean membersSorted;
    private boolean memberSearchExpanded;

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
                memberClass, subtypeConfigs);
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
                        ? "" : fieldConfigurationSample.typeName(), List.of());
    }

    private GroupView(
            ViewableGroup<?> rootGroup,
            Viewable fieldConfigurationSample,
            FieldTypeSource fieldTypes,
            java.util.function.Function<Viewable, FieldSchema> fieldSchemas,
            java.util.function.Function<String, FieldSchema> typeSchemas,
            RenderContext renderContext, String memberClass, List<SearchPanel.SubtypeConfig> subtypeConfigs) {
        super(new BorderLayout());
        this.fieldConfigurationSample = fieldConfigurationSample;
        this.fieldTypes = fieldTypes;
        this.subtypeConfigs = List.copyOf(subtypeConfigs);
        if (fieldSchemas != null) renderContext.setFieldSchemaResolver(fieldSchemas);
        if (typeSchemas != null) renderContext.setTypeSchemaResolver(typeSchemas);
        renderContext.setInPlaceNavigation(true);
        renderContext.onRootsStartFoldedChanged(() -> {
            if (activeMemberView != null) {
                SearchPanel search = activeMemberView.search();
                search.viewEditor().rootsFoldedChoice(renderContext.rootsStartFolded());
                search.applyView();
            }
        });
        groupMembersView = new GroupMembersView(
                rootGroup, group -> memberView(group, renderContext),
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, renderContext);
        groupMembersView.showMemberScope(memberClass);
        treeView = groupMembersView.groups();
        add(groupMembersView, BorderLayout.CENTER);
        showSelectedGroup();
    }

    private JComponent memberView(
            ViewableGroup<?> group, RenderContext renderContext) {
        showGroupObserver.accept(group);
        if (activeMemberView != null) {
            memberConfig = activeMemberView.configState();
            memberQuery = activeMemberView.searchText();
            membersSorted = activeMemberView.sorted();
            memberSearchExpanded = activeMemberView.controlsExpanded();
            activeMemberView.dispose();
            activeMemberView = null;
        }
        if (group == null || group.getMembers().isEmpty()) {
            return new JLabel("  This group has no instances.");
        }
        activeMemberView = SearchableView.builder(group.getMembers())
                .sample(fieldConfigurationSample)
                .fieldTypes(fieldTypes)
                .subtypeConfigs(subtypeConfigs)
                .renderContext(renderContext)
                .columns(2)
                .configState(memberConfig)
                .controlsExpanded(memberSearchExpanded)
                .build();
        if (!memberQuery.isBlank() || membersSorted) {
            activeMemberView.restoreInteraction(memberQuery, membersSorted);
        }
        return activeMemberView;
    }

    public JPanel getMainPanel() { return treeView; }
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

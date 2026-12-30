package objectview.render;

import objectview.Viewable;
import objectview.group.ViewableGroup;
import objectview.group.ViewableGroupFields;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.plan.TypeShape;
import objectview.search.CoordinatedSearchSection;
import objectview.search.SearchPanel;
import objectview.search.SearchTabMarker;
import objectview.view.SearchableView;
import objectview.viewconfig.FieldTypeSource;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.*;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

/**
 * Standalone browser composed from the shared {@link GroupTreeView} outline.
 */
public class GroupView extends JPanel implements CoordinatedSearchSection {
    private final GroupMembersView groupMembersView;
    private final GroupTreeView treeView;
    private final GroupList members;
    private final GroupList children;
    private final GroupList recordCard;
    private final GroupTabs groupTabs;
    private final boolean forest;
    private final boolean membersOnly;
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
                memberClass, subtypeConfigs, null, false);
    }

    public GroupView(ViewableGroup<?> rootGroup, RenderContext renderContext, String memberClass,
                     Viewable fieldConfigurationSample, FieldTypeSource fieldTypes,
                     List<SearchPanel.SubtypeConfig> subtypeConfigs, GroupTabs groupTabs) {
        this(rootGroup, fieldConfigurationSample, fieldTypes, null, null, renderContext,
                memberClass, subtypeConfigs, groupTabs, false);
    }

    /** A group outline beside ordinary class panels, with a hidden container root. */
    public static GroupView forest(ViewableGroup<?> container, RenderContext context, String memberClass,
                                   Viewable memberSample, FieldTypeSource memberFields,
                                   List<SearchPanel.SubtypeConfig> subtypes, GroupTabs tabs) {
        return new GroupView(container, memberSample, memberFields, null, null, context,
                memberClass, subtypes, tabs, true);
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
                        ? "" : fieldConfigurationSample.typeName(), List.of(), null, false);
    }

    private GroupView(
            ViewableGroup<?> rootGroup,
            Viewable fieldConfigurationSample,
            FieldTypeSource fieldTypes,
            java.util.function.Function<Viewable, FieldSchema> fieldSchemas,
            java.util.function.Function<String, FieldSchema> typeSchemas,
            RenderContext renderContext, String memberClass, List<SearchPanel.SubtypeConfig> subtypeConfigs,
            GroupTabs groupTabs, boolean forest) {
        this(rootGroup, fieldConfigurationSample, fieldTypes, fieldSchemas, typeSchemas, renderContext,
                memberClass, subtypeConfigs, groupTabs, forest, false, null, RenderingMode.CARD, null);
    }

    static GroupView collection(ViewableGroup<?> group, RenderContext context, FieldRef source,
                                RenderingMode mode, SearchPanel.ConfigState config) {
        var sample = group.getMembers().stream().findFirst().orElse(null);
        String declaredRootType = mode == RenderingMode.CARD ? source.targetType() : null;
        var shape = context.shape(sample, declaredRootType);
        if (!source.mapKeyType().isBlank() && context.typeSchema(source.targetType()) != null) {
            shape = TypeShape.mapEntry(source, TypeShape.ofType(source.targetType(), context::typeSchema));
        }
        return new GroupView(group, sample, TypeShape.fieldTypes(shape),
                null, null, context, "", List.of(), null, false, true, declaredRootType, mode, config);
    }

    private GroupView(ViewableGroup<?> rootGroup, Viewable fieldConfigurationSample, FieldTypeSource fieldTypes,
            java.util.function.Function<Viewable, FieldSchema> fieldSchemas,
            java.util.function.Function<String, FieldSchema> typeSchemas,
            RenderContext renderContext, String memberClass, List<SearchPanel.SubtypeConfig> subtypeConfigs,
            GroupTabs groupTabs, boolean forest, boolean membersOnly, String declaredRootType,
            RenderingMode memberMode, SearchPanel.ConfigState memberConfig) {
        super(new BorderLayout());
        this.groupTabs = groupTabs;
        this.forest = forest;
        this.membersOnly = membersOnly;
        this.memberClass = memberClass;
        members = new GroupList(fieldConfigurationSample, fieldTypes, subtypeConfigs, declaredRootType);
        members.mode = memberMode;
        members.config = memberConfig;
        children = new GroupList(groupTabs == null ? null : groupTabs.childSample(),
                groupTabs == null ? null : groupTabs.childFields(), List.of(), null);
        recordCard = new GroupList(null, null, List.of(), null);
        tabs.setName("objectview.group.tabs");
        if (fieldSchemas != null) renderContext.setFieldSchemaResolver(fieldSchemas);
        if (typeSchemas != null) renderContext.setTypeSchemaResolver(typeSchemas);
        renderContext.setInPlaceNavigation(true);
        renderContext.onRootsStartFoldedChanged(() -> {
            members.applyRootDisclosure(renderContext.rootsStartFolded());
            children.applyRootDisclosure(renderContext.rootsStartFolded());
            recordCard.applyRootDisclosure(renderContext.rootsStartFolded());
        });
        groupMembersView = new GroupMembersView(
                rootGroup, group -> groupContent(group, renderContext),
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, renderContext, groupTabs != null, forest, true);
        groupMembersView.setRecordCardComponent(this::recordCardComponent);
        treeView = groupMembersView.groups();
        if (membersOnly) {
            groupMembersView.showMembersOnly();
        } else if (groupTabs == null) {
            groupMembersView.showMemberScope(memberClass);
        } else {
            groupMembersView.showGroupScope();
        }
        if (!membersOnly) {
            members.tabContent = new JPanel();
            tabs.addTab(groupTabs == null ? "Members" : groupTabs.memberTitle(), members.tabContent);
            tabs.addChangeListener(ignored -> publishSearch());
        }
        add(groupMembersView, BorderLayout.CENTER);
        showSelectedGroup();
    }

    private JComponent groupContent(
            ViewableGroup<?> group, RenderContext renderContext) {
        showGroupObserver.accept(group);
        var directMembers = group == null ? List.<Viewable>of() : group.getMembers();
        if (membersOnly) return members.show(directMembers, renderContext, "This group has no members.");
        var childGroups = group == null ? List.<ViewableGroup<?>>of() : group.getChildren();
        Component selected = tabs.getSelectedComponent();
        boolean childrenSelected = selected == children.tabContent;
        boolean membersSelected = selected == members.tabContent;
        boolean hadCard = recordCard.tabContent != null;
        boolean cardSelected = hadCard && selected == recordCard.tabContent;
        Viewable record = forest && group != null ? group.recordCard() : null;
        updatingGroupTabs = true;
        try {
            if (record == null) recordCard.removeTab();
            int childPosition = groupTabs == null ? tabs.indexOfComponent(members.tabContent) + 1
                    : recordCard.tabContent == null ? 0 : 1;
            if (childGroups.isEmpty()) children.removeTab();
            else children.showInTab(groupTabs == null ? "Children" : groupTabs.childTitle(),
                    childGroups, renderContext, "This group has no child groups.", null, childPosition);
            members.showInTab(groupTabs == null ? "Members" : groupTabs.memberTitle(), directMembers, renderContext,
                    "This group has no members.", group, 0);
            if (record != null) {
                recordCard.showInTab("Card", List.of(record), renderContext, "", null, 0);
            }
            if (record != null && (!hadCard || cardSelected)) tabs.setSelectedComponent(recordCard.tabContent);
            else if (!childGroups.isEmpty() && (childrenSelected || membersSelected && directMembers.isEmpty())) {
                tabs.setSelectedComponent(children.tabContent);
            } else if (membersSelected || childrenSelected || cardSelected) tabs.setSelectedComponent(members.tabContent);
        } finally {
            updatingGroupTabs = false;
        }
        publishSearch();
        return tabs;
    }

    private JComponent recordCardComponent(Viewable target) {
        if (recordCard.tabContent == null || recordCard.view == null) return null;
        tabs.setSelectedComponent(recordCard.tabContent);
        return recordCard.view.instanceComponent(target);
    }

    /** Shares the selected group's current instance browser with the surrounding search bar. */
    @Override public void coordinateSearch(String sectionName, Consumer<SearchPanel> changed) {
        searchSectionName = sectionName;
        coordinatedSearch = changed;
        showSelectedGroup();
    }

    private void publishSearch() {
        if (coordinatedSearch == null || updatingGroupTabs) return;
        var selected = tabs.getSelectedComponent();
        var view = !membersOnly && selected == recordCard.tabContent ? recordCard.view
                : !membersOnly && selected == children.tabContent ? children.view : members.view;
        coordinatedSearch.accept(view == null ? null : view.search());
    }

    private final class GroupList {
        private final Viewable sample;
        private final FieldTypeSource fields;
        private final List<SearchPanel.SubtypeConfig> subtypes;
        private final String declaredRootType;
        private SearchableView view;
        private SearchPanel.ConfigState config;
        private String query = "";
        private boolean sorted;
        private boolean searchExpanded;
        private RenderingMode mode = RenderingMode.CARD;
        private Runnable detachTabMarker = () -> {};
        private JComponent tabContent;

        GroupList(Viewable sample, FieldTypeSource fields, List<SearchPanel.SubtypeConfig> subtypes,
                  String declaredRootType) {
            this.sample = sample;
            this.fields = fields;
            this.subtypes = List.copyOf(subtypes);
            this.declaredRootType = declaredRootType;
        }

        void showInTab(String title, Collection<? extends Viewable> values,
                RenderContext context, String emptyMessage, ViewableGroup<?> evidenceGroup, int position) {
            detachTabMarker.run();
            int index = tabs.indexOfComponent(tabContent);
            JComponent content = GroupMembersView.withEvidence(evidenceGroup, context,
                    show(values, context, emptyMessage));
            if (index < 0) tabs.insertTab(title, null, content, null, position);
            else tabs.setComponentAt(index, content);
            tabContent = content;
            SearchTabMarker.mark(tabs, content, false);
            detachTabMarker = view == null || view.search() == null ? () -> {}
                    : SearchTabMarker.follow(tabs, content, view.search());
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
            boolean singleCard = this == recordCard;
            Viewable shapeSample = singleCard ? values.iterator().next() : sample;
            FieldTypeSource shapeFields = singleCard
                    ? TypeShape.fieldTypes(context.shape(shapeSample, shapeSample.typeName())) : fields;
            view = SearchableView.builder(values).sample(shapeSample).fieldTypes(shapeFields)
                    .declaredRootType(declaredRootType)
                    .subtypeConfigs(subtypes).renderContext(context).columns(singleCard ? 1 : 2)
                    .sectionName(searchName()).coordinated(coordinatedSearch != null)
                    .inlineControls(coordinatedSearch == null).emptyMessage(emptyMessage)
                    .hiddenFields(this == children ? childStructureFields(values) : Set.of())
                    .linkedProjection(!singleCard && (this == children || groupTabs != null || forest)).mode(mode)
                    .configState(config).controlsExpanded(searchExpanded).build();
            if (sorted || coordinatedSearch == null && !query.isBlank()) {
                view.restoreInteraction(coordinatedSearch == null ? query : "", sorted);
            }
            return view;
        }

        private Set<String> childStructureFields(Collection<? extends Viewable> values) {
            Set<String> hidden = new LinkedHashSet<>(ViewableGroupFields.NAVIGATION_FIELDS);
            hidden.add(ViewableGroupFields.DESCRIPTION_FIELD);
            hidden.add(ViewableGroupFields.KEY_REF);
            for (Viewable value : values) {
                if (value instanceof ViewableGroup<?> group) hidden.addAll(group.membershipEvidenceFields());
            }
            return hidden;
        }

        private String searchName() {
            if (searchSectionName == null) return null;
            if (this == children) return searchSectionName + " children";
            if (this == recordCard) return searchSectionName + " card";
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

    void showWindow(Component origin) {
        var owner = SwingUtilities.getWindowAncestor(origin);
        var window = new JDialog(owner, getRootGroup().getDisplayName(), Dialog.ModalityType.MODELESS);
        window.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        window.setContentPane(this);
        window.setSize(950, 620);
        window.setLocationRelativeTo(origin);
        window.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent event) {
                members.clearView();
                children.clearView();
                recordCard.clearView();
                groupMembersView.dispose();
            }
        });
        window.setVisible(true);
    }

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

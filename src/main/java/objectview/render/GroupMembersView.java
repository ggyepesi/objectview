package objectview.render;

import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.group.ViewableGroup;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Shared group tree + member-content host. The caller owns member rendering (usually a
 * virtualized searchable card list); this component owns group selection, replacement and
 * split layout so ModelBuilder and TransformApp do not compose those differently.
 */
public final class GroupMembersView extends JPanel {
    private final GroupTreeView groups;
    private final JSplitPane split;
    private final JPanel members = new JPanel(new BorderLayout());
    private final Function<ViewableGroup<?>, JComponent> memberView;
    private final boolean showOnSelection;
    private final RenderContext renderContext;
    private JComponent heading;
    private final List<Runnable> detachNavigation = new ArrayList<>();
    private boolean disposed;
    private Consumer<ViewableGroup<?>> selectionHandler = ignored -> {};
    private Function<Viewable, JComponent> recordCardComponent = ignored -> null;
    private String memberClassCaption;
    private boolean groupScope;
    /** The group whose member component is installed now. This is deliberately
     * separate from tree selection when showing members requires an explicit action. */
    private ViewableGroup<?> shownGroup;

    public GroupMembersView(
            ViewableGroup<?> root,
            Function<ViewableGroup<?>, JComponent> memberView,
            int orientation,
            boolean membersFirst,
            double resizeWeight,
            boolean showOnSelection) {
        this(root, memberView, orientation, membersFirst, resizeWeight,
                showOnSelection, new RenderContext());
    }

    /**
     * Builds the tree/details pane and the caller's member pane over one rendering
     * context. The caller must give that same context to its member renderer; then a
     * member reference in the group's ordinary fields navigates to the parallel
     * top-level member card instead of expanding an unrelated inline copy.
     */
    public GroupMembersView(
            ViewableGroup<?> root,
            Function<ViewableGroup<?>, JComponent> memberView,
            int orientation,
            boolean membersFirst,
            double resizeWeight,
            boolean showOnSelection,
            RenderContext renderContext) {
        this(root, memberView, orientation, membersFirst, resizeWeight, showOnSelection,
                renderContext, false, false, false);
    }

    /** A modeled-group scope with its description link and evidence above the member list. */
    public GroupMembersView(ViewableGroup<?> root, Function<ViewableGroup<?>, JComponent> memberView,
            int orientation, double resizeWeight, RenderContext renderContext, String memberClass) {
        this(root, group -> withEvidence(group, renderContext, memberView.apply(group)),
                orientation, false, resizeWeight, true, renderContext, false, false, true);
        showMemberScope(memberClass);
    }

    /** With linked member cards, the main instance sections own member navigation. */
    GroupMembersView(ViewableGroup<?> root,
            Function<ViewableGroup<?>, JComponent> memberView, int orientation,
            boolean membersFirst, double resizeWeight, boolean showOnSelection,
            RenderContext renderContext, boolean linkMembers, boolean forest, boolean memberPane) {
        super(new BorderLayout());
        this.memberView = Objects.requireNonNull(memberView, "memberView");
        this.showOnSelection = showOnSelection;
        this.renderContext = Objects.requireNonNull(renderContext, "renderContext");
        groups = new GroupTreeView(Objects.requireNonNull(root, "root"),
                renderContext, forest);
        groups.setShowGroupHandler(group -> {
            if (!showOnSelection || shownGroup != group) showGroup(group);
        });
        groups.setSelectionHandler(group -> {
            selectionHandler.accept(group);
            if (this.showOnSelection) showGroup(group);
        });
        if (!linkMembers && !forest) registerMemberRevealers(root, renderContext);
        if (memberPane) groups.useMemberPane();
        registerGroupRevealers(root, renderContext, linkMembers || forest || memberPane, forest, memberPane);
        groups.setShowButtonVisible(!showOnSelection);
        JComponent first = membersFirst ? members : groups;
        JComponent second = membersFirst ? groups : members;
        // Their natural minimums include toolbars and scrollbars. They must not
        // force the other pane to zero in a multi-instance section.
        first.setMinimumSize(new Dimension());
        second.setMinimumSize(new Dimension());
        split = new JSplitPane(orientation, first, second);
        split.setResizeWeight(resizeWeight);
        split.setOneTouchExpandable(true);
        add(split, BorderLayout.CENTER);
    }

    @Override public void doLayout() {
        super.doLayout();
        if (split.getParent() == this && split.getDividerLocation() < 0
                && (split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
                        ? split.getWidth() : split.getHeight()) > split.getDividerSize()) {
            // Apply the initial split once it has real bounds. Resizing later must
            // preserve a divider the reader dragged or collapsed with the arrows.
            split.setDividerLocation(split.getResizeWeight());
        }
    }

    /**
     * A member outside the selected group's panel still counts as a top-level target,
     * because this host can reveal it. Choose a concrete child group before its
     * aggregate parent, select that group, build its member panel, and only then let
     * {@link RenderContext#focusTopLevel(Object)} resolve the target card. A member
     * already in the lead group's panel needs no reveal: navigation then keeps the
     * current group, its member panel and any multi-group selection.
     */
    private void registerMemberRevealers(
            ViewableGroup<?> root, RenderContext renderContext) {
        Map<Viewable, ViewableGroup<?>> ownerByMember = new IdentityHashMap<>();
        collectMemberOwners(root, ownerByMember,
                Collections.newSetFromMap(new IdentityHashMap<>()));
        renderContext.addTopLevels(ownerByMember.keySet());
        ownerByMember.forEach((member, owner) ->
                detachNavigation.add(renderContext.registerTopLevelRevealer(
                        member, () -> revealMemberGroup(member, owner))));
    }

    /** A group link reveals its outline. An ordinary description keeps its own card owner. */
    private void registerGroupRevealers(ViewableGroup<?> root, RenderContext context,
            boolean includeDescendants, boolean forest, boolean memberPane) {
        Map<Viewable, ViewableGroup<?>> entities = new IdentityHashMap<>();
        if (!forest) addGroupEntity(root, entities, false);
        // These are the group instances represented by this section, not by a
        // different group's descendant outline also projected into this tree.
        if (includeDescendants) {
            var seen = Collections.newSetFromMap(new IdentityHashMap<ViewableGroup<?>, Boolean>());
            root.getChildren().forEach(group -> collectGroupEntities(group, entities, seen, forest));
        } else {
            root.getChildren().forEach(group -> addGroupEntity(group, entities, false));
        }
        if (entities.isEmpty()) return;
        context.addTopLevels(entities.keySet());
        entities.forEach((entity, group) -> detachNavigation.add(context.registerTopLevelRevealer(entity, () -> {
            if (memberPane) selectGroup(group, true);
            else groups.setGroupDetailsExpanded(group, true);
        })));
        Function<Object, JComponent> resolver = target -> {
            ViewableGroup<?> group = entities.get(target);
            if (group == null) return null;
            if (memberPane) {
                if (shownGroup != group) return null;
                if (forest && target == group.recordCard()) {
                    return recordCardComponent.apply(group.recordCard());
                }
                return members;
            }
            return groups.groupDetailsComponent(group);
        };
        context.addTopLevelResolver(resolver);
        detachNavigation.add(() -> context.removeTopLevelResolver(resolver));
    }

    private static void collectGroupEntities(ViewableGroup<?> group,
            Map<Viewable, ViewableGroup<?>> entities, Set<ViewableGroup<?>> seen, boolean forest) {
        if (!seen.add(group)) return;
        addGroupEntity(group, entities, forest);
        group.getChildren().forEach(child -> collectGroupEntities(child, entities, seen, forest));
    }

    private static void addGroupEntity(ViewableGroup<?> group,
            Map<Viewable, ViewableGroup<?>> entities, boolean forest) {
        Viewable target = group.groupCardTarget();
        if (target == null) return;
        var record = forest ? group.recordCard() : null;
        entities.putIfAbsent(record != null ? record : forest ? group : target, group);
    }

    private void revealMemberGroup(Viewable member, ViewableGroup<?> owner) {
        if (shownGroup != null && shownGroup.getMembers().contains(member)) return;
        selectGroup(owner, true);
    }

    /** Post-order makes the first owner a more specific descendant rather than a root
     * whose members are the union of its children. */
    private static void collectMemberOwners(
            ViewableGroup<?> group,
            Map<Viewable, ViewableGroup<?>> ownerByMember,
            Set<ViewableGroup<?>> seen) {
        if (group == null || !seen.add(group)) return;
        for (ViewableGroup<?> child : group.getChildren()) {
            collectMemberOwners(child, ownerByMember, seen);
        }
        for (Viewable member : group.getMembers()) {
            ownerByMember.putIfAbsent(member, group);
        }
    }

    public GroupTreeView groups() { return groups; }

    void setRecordCardComponent(Function<Viewable, JComponent> component) {
        recordCardComponent = component;
    }

    void showMembersOnly() {
        split.remove(members);
        remove(split);
        add(members, BorderLayout.CENTER);
    }

    public void setSelectionHandler(Consumer<ViewableGroup<?>> handler) {
        selectionHandler = handler == null ? ignored -> {} : handler;
    }

    public void setSelectionSetHandler(
            Consumer<List<ViewableGroup<?>>> handler) {
        groups.setSelectionSetHandler(handler);
    }

    /** Label a pane whose content does not already name the displayed group and member class. */
    public void showMemberScope(String memberClass) {
        memberClassCaption = memberClass == null ? "" : memberClass;
        updateMemberScope();
    }

    void showGroupScope() {
        groupScope = true;
        showMemberScope(null);
    }

    private void updateMemberScope() {
        if (memberClassCaption == null) return;
        if (heading != null) members.remove(heading);
        heading = null;
        String caption = shownGroup == null ? "No group selected"
                : groupScope ? shownGroup.getDisplayName() : "Members of " + shownGroup.getDisplayName();
        if (shownGroup != null && !memberClassCaption.isBlank()) {
            caption += " — " + memberClassCaption;
        }
        Viewable description = shownGroup == null ? null : shownGroup.description();
        if (description == null) {
            members.setBorder(BorderFactory.createTitledBorder(caption));
        } else {
            members.setBorder(BorderFactory.createEmptyBorder(3, 5, 3, 5));
            heading = new ReferenceRow("", FieldPath.ROOT, description, renderContext, null,
                    caption, false, true, caption, null);
            heading.setName("objectview.group.description");
            members.add(heading, BorderLayout.NORTH);
        }
    }

    static JComponent withEvidence(ViewableGroup<?> group, RenderContext context, JComponent content) {
        if (group == null || group.membershipEvidenceFields().isEmpty()) return content;
        var config = Card.literal(group, null, context);
        config.getFields().keySet().retainAll(group.membershipEvidenceFields());
        if (config.getFields().isEmpty()) return content;
        var evidence = new Card(group, config.rootsFolded(false), context, false, true) {
            private Runnable detach = () -> {};

            @Override public void addNotify() {
                super.addNotify();
                refresh();
                detach = context.onDisplayOptionsChanged(this::refresh);
            }

            @Override public void removeNotify() {
                detach.run();
                super.removeNotify();
            }
        };
        // Expanded evidence can be long. Keep the member browser visible underneath it.
        var scroll = new JScrollPane(evidence, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER) {
            @Override public Dimension getPreferredSize() {
                var size = super.getPreferredSize();
                return new Dimension(size.width, Math.min(size.height, 180));
            }
        };
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setName("objectview.group.membershipEvidence");
        var result = new JPanel(new BorderLayout());
        result.add(scroll, BorderLayout.NORTH);
        result.add(content, BorderLayout.CENTER);
        return result;
    }

    public void showGroup(ViewableGroup<?> group) {
        if (disposed) return;
        JComponent content = group == null ? null : memberView.apply(group);
        shownGroup = group;
        members.removeAll();
        if (content != null) members.add(content, BorderLayout.CENTER);
        updateMemberScope();
        members.revalidate();
        members.repaint();
    }

    public boolean selectGroup(ViewableGroup<?> group, boolean show) {
        if (disposed || !groups.selectGroup(group, false)) return false;
        if (show && (!showOnSelection || shownGroup != group)) showGroup(group);
        return true;
    }

    /** Detach this outline from its render context. The host owns disposal of member content. */
    public void dispose() {
        if (disposed) return;
        disposed = true;
        detachNavigation.forEach(Runnable::run);
        detachNavigation.clear();
        setSelectionHandler(null);
        groups.dispose();
        shownGroup = null;
        members.removeAll();
    }
}

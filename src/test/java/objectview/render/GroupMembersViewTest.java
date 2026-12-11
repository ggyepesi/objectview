package objectview.render;

import objectview.EdtTests;
import objectview.ViewableAdapter;
import objectview.field.FieldPath;
import objectview.field.FieldProperties;
import objectview.group.DefaultViewableGroup;
import objectview.group.GroupNode;
import objectview.search.MultiSearchBar;
import objectview.virtual.VirtualizedCardList;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.JToggleButton;
import javax.swing.plaf.basic.BasicTreeUI;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.prefs.Preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class GroupMembersViewTest {
    @Test void oneComponentOwnsTreeSelectionAndMemberReplacement() {
        Group root = new Group("All");
        Group child = root.getOrCreateChild("Entity relations");
        child.addMember(new Item("P31"), false);
        AtomicReference<String> rendered = new AtomicReference<>();
        AtomicReference<String> selected = new AtomicReference<>();

        GroupMembersView view = new GroupMembersView(
                root,
                group -> {
                    rendered.set(group.getDisplayName());
                    return new JLabel(group.getDisplayName());
                },
                JSplitPane.HORIZONTAL_SPLIT, false, 0.25, false);
        view.setSelectionHandler(group -> selected.set(group.getDisplayName()));

        assertTrue(view.selectGroup(child, true));
        assertEquals("Entity relations", selected.get());
        assertEquals("Entity relations", rendered.get());
        assertEquals("Entity relations (1)", new GroupNode(child).toString());
    }

    @Test void everyOutlineRowCountsDistinctMembersInItsWholeBranch() {
        EdtTests.onEdt(() -> {
            var root = new OrderedGroup("All");
            var branch = root.child("Biota");
            var first = branch.child("First family");
            var second = branch.child("Second family");
            var shared = first.child("Shared group");
            second.linkChild(shared);
            var empty = branch.child("Empty group");
            shared.addMember(new Item("Q1"));
            first.addMember(new Item("Q2"));
            second.addMember(new Item("Q2"));
            root.addMember(new Item("Q3"));

            var outline = new GroupTreeView(root);
            assertEquals("All (3)", outline.getTree().getModel().getRoot().toString());
            assertTrue(outline.selectGroup(branch, false));
            assertEquals("Biota (2)", outline.getTree().getLastSelectedPathComponent().toString());
            assertTrue(branch.getMembers().isEmpty(), "the row count leaves the group's members as declared");
            assertTrue(outline.selectGroup(first, false));
            assertEquals("First family (2)", outline.getTree().getLastSelectedPathComponent().toString());
            assertTrue(outline.selectGroup(second, false));
            assertEquals("Second family (2)", outline.getTree().getLastSelectedPathComponent().toString());
            assertTrue(outline.selectGroup(shared, false));
            assertEquals("Shared group (1)", outline.getTree().getLastSelectedPathComponent().toString());
            assertTrue(outline.selectGroup(empty, false));
            var tree = outline.getTree();
            var node = tree.getLastSelectedPathComponent();
            assertEquals("Empty group (0)", node.toString());
            var row = (JLabel) tree.getCellRenderer().getTreeCellRendererComponent(
                    tree, node, true, false, true, tree.getLeadSelectionRow(), false);
            assertEquals("Empty group (0)", row.getText());
        });
    }

    @Test void hierarchyAndOrdinaryGroupFieldsExpandIndependently() {
        Group root = new Group("All");
        Group child = root.getOrCreateChild("Entity relations");
        child.addMember(new Item("P31"), false);
        GroupTreeView tree = new GroupTreeView(root);

        assertTrue(tree.isGroupExpanded(root));
        assertTrue(tree.setGroupExpanded(root, false));
        assertTrue(tree.setGroupDetailsExpanded(root, true));

        assertTrue(tree.isGroupDetailsExpanded(root));
        assertTrue(!tree.isGroupExpanded(root));
        assertTrue(tree.groupDetailsComponent(root) instanceof Card);
        Card card = (Card) tree.groupDetailsComponent(root);
        assertEquals(root, card.renderedInstance());
        assertTrue(card.getComponentCount() > 0,
                "the details disclosure must contain rendered ObjectView fields");
        assertTrue(card.getPreferredSize().height > 0);
    }

    @Test void clickingACaptionSelectsTheGroupAndOnlyTheArrowTogglesItsBranch() {
        EdtTests.onEdt(() -> {
            Group root = new Group("All");
            Group branch = root.getOrCreateChild("Felidae");
            branch.getOrCreateChild("Pantherinae");
            Group sibling = root.getOrCreateChild("Other family");
            var shown = new AtomicReference<String>();
            var view = new GroupMembersView(root, group -> {
                shown.set(group.getDisplayName());
                return new JLabel(group.getDisplayName());
            }, JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true);
            var outline = view.groups();
            var tree = outline.getTree();
            var ui = new BasicTreeUI() {
                @Override protected boolean isToggleSelectionEvent(MouseEvent event) {
                    // This test uses plain clicks and can also run without a screen toolkit.
                    return false;
                }
            };
            tree.setUI(ui);
            tree.setSize(300, 240);
            assertTrue(outline.setGroupExpanded(branch, true));

            var row = tree.getRowBounds(1);
            int y = row.y + row.height / 2;
            click(tree, row.x + 2, y, 1);
            assertEquals(branch, outline.selectedGroup());
            assertEquals("Felidae", shown.get());
            assertTrue(outline.isGroupExpanded(branch));
            click(tree, row.x + 2, y, 2);
            assertTrue(outline.isGroupExpanded(branch));

            assertTrue(view.selectGroup(sibling, false));
            int arrowX = row.x - ui.getRightChildIndent() + 1;
            click(tree, arrowX, y, 1);
            assertFalse(outline.isGroupExpanded(branch));
            assertEquals(sibling, outline.selectedGroup());
            assertEquals("Other family", shown.get());
            click(tree, arrowX, y, 1);
            assertTrue(outline.isGroupExpanded(branch));
        });
    }

    private static void click(JTree tree, int x, int y, int count) {
        for (int id : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
            tree.dispatchEvent(new MouseEvent(tree, id, 0, 0, x, y, count, false, MouseEvent.BUTTON1));
        }
    }

    @Test void captionsOnlyUpdatesTheGroupMembersAcrossSelections() {
        EdtTests.onEdt(() -> {
            Group root = new Group("All");
            Item first = new Item("Q1");
            root.addMember(first, false);
            Group child = root.getOrCreateChild("Second group");
            Item second = new Item("Q2");
            child.addMember(second, false);
            RenderContext context = new RenderContext();
            GroupView view = new GroupView(root, context);
            view.showSelectedGroup();
            GroupMembersView group = find(view, GroupMembersView.class);

            // A group-only window has no separate class search engine.
            var toggle = findToggle(new MultiSearchBar(List.of(), context), "Top-level captions only");
            var groupTabs = find(view, javax.swing.JTabbedPane.class);
            var members = (Container) groupTabs.getComponentAt(groupTabs.indexOfTab("Members"));
            var cards = find(members, VirtualizedCardList.class);
            assertTrue(hasRenderedField(cards.buildIfNeeded(first), "detail"));
            assertTrue(toggle.isEnabled());
            toggle.doClick();
            assertFalse(hasRenderedField(cards.buildIfNeeded(first), "detail"));

            assertTrue(group.selectGroup(child, true));
            cards = find(view, VirtualizedCardList.class);
            assertFalse(hasRenderedField(cards.buildIfNeeded(second), "detail"),
                    "members shown after the toggle use the same choice");
            assertEquals(-1, groupTabs.indexOfTab("Group fields"));
            var split = find(view, JSplitPane.class);
            var heading = ((JPanel) split.getRightComponent()).getBorder();
            assertTrue(heading instanceof javax.swing.border.TitledBorder,
                    "A text group has a plain heading");

            toggle.doClick();
            assertTrue(hasRenderedField(cards.buildIfNeeded(second), "detail"));
        });
    }

    @Test void structuralGroupsCanExposeTheirNestedHierarchyInitially() {
        ExpandingGroup root = new ExpandingGroup("All characters");
        ExpandingGroup giant = root.getOrCreateChild("Giants");
        giant.getOrCreateChild("Jotunn");

        GroupTreeView tree = new GroupTreeView(root);

        assertEquals(3, tree.getTree().getRowCount());
        assertTrue(tree.isGroupExpanded(giant));
    }

    @Test void enabledGroupFieldsFollowTheSelectedTreeNode() {
        Group root = new Group("All");
        Group child = root.getOrCreateChild("Entity relations");
        GroupTreeView tree = new GroupTreeView(root);

        assertTrue(tree.setGroupDetailsExpanded(root, true));
        assertTrue(tree.selectGroup(child, false));

        assertTrue(tree.isGroupDetailsExpanded(child),
                "Show group fields is one toggle whose card follows selection");
        assertEquals(child, ((Card) tree.groupDetailsComponent(child)).renderedInstance());
    }

    @Test void groupFieldsUseTheirHostsSharedRenderContext() {
        Group root = new Group("All");
        RenderContext shared = new RenderContext();
        GroupTreeView tree = new GroupTreeView(root, shared);

        assertEquals(shared, tree.detailsRenderContext(),
                "links and references in group fields obey the surrounding view");
    }

    @Test void groupAndParallelMembersCanUseOneRenderContext() {
        Group root = new Group("All");
        RenderContext shared = new RenderContext();
        GroupMembersView view = new GroupMembersView(
                root, ignored -> new JLabel("members"), JSplitPane.HORIZONTAL_SPLIT,
                false, 0.3, true, shared);

        assertEquals(shared, view.groups().detailsRenderContext(),
                "member references in group fields must see the member panel's cards");
    }

    @Test void aReferenceToAnotherGroupRevealsItsMemberPanelBeforeNavigation() {
        Group root = new Group("All");
        Group first = root.getOrCreateChild("First group");
        Group second = root.getOrCreateChild("Second group");
        Item one = new Item("Q1");
        Item two = new Item("Q2");
        first.addMember(one, true);
        second.addMember(two, true);
        RenderContext shared = new RenderContext();
        AtomicReference<objectview.group.ViewableGroup<?>> shown = new AtomicReference<>();
        GroupMembersView view = new GroupMembersView(
                root,
                group -> {
                    shown.set(group);
                    return new JLabel(group.getDisplayName());
                },
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, shared);
        shared.addTopLevelResolver(target -> shown.get() != null
                && shown.get().getMembers().contains(target) ? new JPanel() : null);

        assertTrue(view.selectGroup(first, true));
        assertTrue(shared.focusTopLevel(two));

        assertEquals(second, view.groups().selectedGroup(),
                "navigation selects a concrete group that contains the target");
        assertEquals(second, shown.get(),
                "the target group's member panel exists before card resolution");
    }

    @Test void disposingAnOutlineDetachesItFromSharedNavigation() {
        EdtTests.onEdt(() -> {
            Group root = new Group("All");
            Group child = root.getOrCreateChild("Child");
            Item member = new Item("Q1");
            child.addMember(member, true);
            RenderContext context = new RenderContext();
            var oldShows = new java.util.concurrent.atomic.AtomicInteger();
            var outerShows = new java.util.concurrent.atomic.AtomicInteger();
            GroupMembersView old = new GroupMembersView(root, group -> {
                oldShows.incrementAndGet();
                return new JLabel(group.getDisplayName());
            }, JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, context);
            context.prependTopLevelRevealer(member, outerShows::incrementAndGet);
            context.focusTopLevel(member);
            assertEquals(1, oldShows.get());

            old.dispose();
            assertFalse(old.selectGroup(child, true));
            var shown = new AtomicReference<objectview.group.ViewableGroup<?>>();
            GroupMembersView replacement = new GroupMembersView(root, group -> {
                shown.set(group);
                return new JLabel(group.getDisplayName());
            }, JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, context);
            context.focusTopLevel(member);
            assertEquals(child, shown.get(), "the replacement outline owns the member");
            assertEquals(1, oldShows.get());
            assertEquals(2, outerShows.get(), "disposing the inner presenter keeps its enclosing tab");
            replacement.dispose();
        });
    }

    @Test void aReferenceToAMemberAlreadyShownKeepsTheCurrentGroup() {
        Group root = new Group("All");
        Group first = root.getOrCreateChild("First group");
        Group second = root.getOrCreateChild("Second group");
        Item one = new Item("Q1");
        Item two = new Item("Q2");
        first.addMember(one, true);
        second.addMember(two, true);
        RenderContext shared = new RenderContext();
        AtomicReference<objectview.group.ViewableGroup<?>> shown = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger builds =
                new java.util.concurrent.atomic.AtomicInteger();
        GroupMembersView view = new GroupMembersView(
                root,
                group -> {
                    shown.set(group);
                    builds.incrementAndGet();
                    return new JLabel(group.getDisplayName());
                },
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true, shared);
        shared.addTopLevelResolver(target -> shown.get() != null
                && shown.get().getMembers().contains(target) ? new JPanel() : null);
        view.groups().setMultipleSelectionEnabled(true);

        assertTrue(view.selectGroup(root, true));
        int before = builds.get();
        assertTrue(shared.focusTopLevel(two));
        assertEquals(root, view.groups().selectedGroup(),
                "the overview already shows the target; navigation must not narrow it");
        assertEquals(before, builds.get(), "the shown member panel is not rebuilt");

        view.groups().getTree().setSelectionRows(new int[] { 1, 2 });
        java.util.List<objectview.group.ViewableGroup<?>> batch =
                view.groups().selectedGroups();
        Object leadMember = view.groups().selectedGroup().getMembers().iterator().next();
        assertTrue(shared.focusTopLevel(leadMember));
        assertEquals(batch, view.groups().selectedGroups(),
                "following a link to a shown member keeps a multi-group selection");
    }

    @Test void manualShowUsesTheDisplayedGroupWhenRevealingAReference() {
        Group root = new Group("All");
        Group first = root.getOrCreateChild("First group");
        Group second = root.getOrCreateChild("Second group");
        Item one = new Item("Q1");
        Item two = new Item("Q2");
        first.addMember(one, true);
        second.addMember(two, true);
        RenderContext shared = new RenderContext();
        AtomicReference<objectview.group.ViewableGroup<?>> shown = new AtomicReference<>();
        GroupMembersView view = new GroupMembersView(
                root,
                group -> {
                    shown.set(group);
                    return new JLabel(group.getDisplayName());
                },
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, false, shared);
        shared.addTopLevelResolver(target -> shown.get() != null
                && shown.get().getMembers().contains(target) ? new JPanel() : null);

        assertTrue(view.selectGroup(first, true));
        assertTrue(view.selectGroup(second, false));
        assertEquals(first, shown.get(),
                "selection alone does not replace an explicit Show instances panel");

        assertTrue(shared.focusTopLevel(two));
        assertEquals(second, shown.get(),
                "navigation builds the selected target's actual member panel first");
    }

    @Test void selectionDrivenMemberViewHasNoRedundantShowButton() {
        Group root = new Group("All");
        Group child = root.getOrCreateChild("Colliding name");
        AtomicReference<String> rendered = new AtomicReference<>();

        GroupMembersView view = new GroupMembersView(
                root,
                group -> {
                    rendered.set(group.getDisplayName());
                    return new JLabel(group.getDisplayName());
                },
                JSplitPane.HORIZONTAL_SPLIT, false, 0.25, true);

        assertTrue(view.selectGroup(child, false));
        assertEquals("Colliding name", rendered.get());
        assertTrue(buttons(view, "Show instances").isEmpty());
    }

    @Test void batchSelectionKeepsOneLeadGroupForInspection() {
        Group root = new Group("All");
        Group first = root.getOrCreateChild("First group");
        Group second = root.getOrCreateChild("Second group");
        AtomicReference<java.util.List<objectview.group.ViewableGroup<?>>> selected =
                new AtomicReference<>(java.util.List.of());
        AtomicReference<objectview.group.ViewableGroup<?>> rendered =
                new AtomicReference<>();
        GroupMembersView view = new GroupMembersView(
                root, group -> {
                    rendered.set(group);
                    return new JLabel(group.getDisplayName());
                },
                JSplitPane.HORIZONTAL_SPLIT, false, 0.3, true);
        view.groups().setMultipleSelectionEnabled(true);
        view.setSelectionSetHandler(selected::set);

        view.groups().getTree().setSelectionRows(new int[] { 1, 2 });

        assertEquals(java.util.List.of(first, second), selected.get());
        assertTrue(selected.get().contains(view.groups().selectedGroup()));
        assertEquals(view.groups().selectedGroup(), rendered.get(),
                "one lead node still drives the parallel inspection panel");
    }

    @Test void enterShowsTheSelectedGroupsInstances() {
        Group root = new Group("All");
        Group child = root.getOrCreateChild("Olympians");
        child.addMember(new Item("Q34201"), false);
        GroupTreeView tree = new GroupTreeView(root);
        AtomicReference<objectview.group.ViewableGroup<?>> shown = new AtomicReference<>();
        tree.setShowGroupHandler(shown::set);

        assertTrue(tree.selectGroup(child, false));
        javax.swing.Action enter = tree.getTree().getActionMap().get("showGroup");
        enter.actionPerformed(new java.awt.event.ActionEvent(
                tree.getTree(), java.awt.event.ActionEvent.ACTION_PERFORMED, "ENTER"));

        assertEquals(child, shown.get());
    }

    @Test void groupNameSearchNavigatesTheOutlineWithoutInspectingMemberFields() {
        Group root = new Group("All");
        root.getOrCreateChild("Aesir");
        Group ravens = root.getOrCreateChild("Hugin and Munin");
        GroupTreeView tree = new GroupTreeView(root);

        find(tree, JTextField.class).setText("munin");

        assertEquals(ravens, tree.selectedGroup());
        assertEquals("1 of 1", labels(tree).stream()
                .map(JLabel::getText).filter("1 of 1"::equals).findFirst().orElseThrow());
    }

    @Test void sortingGroupNamesIsAReversibleOutlineChoice() {
        OrderedGroup root = new OrderedGroup("All");
        OrderedGroup vanir = root.child("Vanir");
        OrderedGroup aesir = root.child("Aesir");
        GroupTreeView tree = new GroupTreeView(root);

        assertEquals(vanir, groupAt(tree, 1));
        findToggle(tree, "Sort groups by name").doClick();
        assertEquals(aesir, groupAt(tree, 1));
        findToggle(tree, "Sort groups by name").doClick();
        assertEquals(vanir, groupAt(tree, 1));
    }

    @Test void aRememberedFocusShowsOneBranchAndLinksCanRevealAnAncestor() throws Exception {
        var preferences = Preferences.userNodeForPackage(getClass()).node(UUID.randomUUID().toString());
        try {
            EdtTests.onEdt(() -> {
                Group root = new Group("All");
                Group parent = root.getOrCreateChild("Parent");
                Group branch = parent.getOrCreateChild("Branch");
                Group child = branch.getOrCreateChild("Child");
                root.getOrCreateChild("Other branch");
                var view = new GroupView(root);
                view.enableFocus(preferences);
                var outline = (GroupTreeView) view.getMainPanel();
                assertTrue(outline.selectGroup(branch, false));
                buttons(outline, "Focus on group").get(0).doClick();
                assertEquals(branch, groupAt(outline, 0));
                assertEquals(child, groupAt(outline, 1));
                assertEquals(branch, outline.selectedGroup());
                findToggle(outline, "Sort groups by name").doClick();
                assertEquals(branch, groupAt(outline, 0));

                // This is the reveal used by an ordinary group-entity reference.
                assertTrue(outline.selectGroup(parent, true));
                assertEquals(root, groupAt(outline, 0));
                assertEquals(parent, outline.selectedGroup());
                buttons(outline, "Return to Branch").get(0).doClick();
                assertEquals(branch, groupAt(outline, 0));
                buttons(outline, "Show full outline").get(0).doClick();
                assertEquals(root, groupAt(outline, 0));

                Group reloaded = new Group("All");
                Group reloadedBranch = reloaded.getOrCreateChild("Parent").getOrCreateChild("Branch");
                var next = new GroupView(reloaded);
                next.enableFocus(preferences);
                var reopened = (GroupTreeView) next.getMainPanel();
                assertEquals(reloadedBranch, groupAt(reopened, 0));
                assertEquals(reloadedBranch, reopened.selectedGroup());
                buttons(reopened, "Clear focus").get(0).doClick();
                assertEquals(reloaded, groupAt(reopened, 0));
                var full = new GroupView(reloaded);
                full.enableFocus(preferences);
                assertEquals(reloaded, groupAt((GroupTreeView) full.getMainPanel(), 0));
            });
        } finally {
            preferences.removeNode();
        }
    }

    @Test void aFocusedGroupThatLeavesTheOutlineIsNoLongerOffered() throws Exception {
        var preferences = Preferences.userNodeForPackage(getClass()).node(UUID.randomUUID().toString());
        try {
            EdtTests.onEdt(() -> {
                OrderedGroup root = new OrderedGroup("All");
                OrderedGroup branch = root.child("Branch");
                root.child("Other branch");
                var outline = new GroupTreeView(root);
                outline.enableFocus(preferences);
                assertTrue(outline.selectGroup(branch, false));
                buttons(outline, "Focus on group").get(0).doClick();
                assertEquals(branch, groupAt(outline, 0));

                root.drop("Branch");
                findToggle(outline, "Sort groups by name").doClick();

                assertEquals(root, groupAt(outline, 0));
                assertTrue(buttons(outline, "Show full outline").stream().noneMatch(Component::isVisible),
                        "there is no focused branch left to switch from or return to");
                assertTrue(buttons(outline, "Return to Branch").stream().noneMatch(Component::isVisible));
                assertTrue(buttons(outline, "Clear focus").stream().noneMatch(Component::isVisible));
                assertFalse(preferences.get("group", "").isEmpty(),
                        "the remembered choice applies again if the group comes back");
            });
        } finally {
            preferences.removeNode();
        }
    }

    @Test void openingAParentOrRemovingFocusKeepsTheSelectedDescendantVisible() {
        EdtTests.onEdt(() -> {
            Group root = new Group("All");
            Group parent = root.getOrCreateChild("Parent");
            Group branch = parent.getOrCreateChild("Branch");
            Group child = branch.getOrCreateChild("Child");
            var outline = new GroupTreeView(root);
            outline.enableFocus(null);
            assertTrue(outline.selectGroup(branch, false));
            buttons(outline, "Focus on group").get(0).doClick(0);
            assertTrue(outline.selectGroup(child, false));

            buttons(outline, "Open parent group").get(0).doClick(0);
            assertEquals(parent, groupAt(outline, 0));
            assertEquals(child, outline.selectedGroup());
            assertTrue(outline.getTree().getLeadSelectionRow() > 0);

            buttons(outline, "Show full outline").get(0).doClick(0);
            assertEquals(root, groupAt(outline, 0));
            assertEquals(child, outline.selectedGroup());
            assertTrue(outline.getTree().getLeadSelectionRow() > 0);

            buttons(outline, "Return to Parent").get(0).doClick(0);
            assertTrue(outline.selectGroup(child, false));
            buttons(outline, "Clear focus").get(0).doClick(0);
            assertEquals(root, groupAt(outline, 0));
            assertEquals(child, outline.selectedGroup());
            assertTrue(outline.getTree().getLeadSelectionRow() > 0);
            assertFalse(buttons(outline, "Open parent group").get(0).isVisible());
        });
    }

    @Test void commonFocusUsesTheSelectionOrAllMembersInTheCurrentBranch() {
        EdtTests.onEdt(() -> {
            Group root = new Group("All");
            Group order = root.getOrCreateChild("Carnivora");
            Group cats = order.getOrCreateChild("Felidae");
            Group dogs = order.getOrCreateChild("Canidae");
            Group otherOrder = root.getOrCreateChild("Primates");
            Item lion = new Item("Lion");
            Item lynx = new Item("Lynx");
            Item fox = new Item("Fox");
            cats.getOrCreateChild("Panthera").addMember(lion, false);
            cats.getOrCreateChild("Lynx").addMember(lynx, false);
            dogs.addMember(fox, false);
            otherOrder.addMember(new Item("Lemur"), false);

            RenderContext context = new RenderContext();
            var outline = new GroupTreeView(root, context);
            outline.enableFocus(null);
            var focus = buttons(outline, "Focus on common group").get(0);
            assertTrue(outline.selectGroup(order, false));
            assertTrue(order.getMembers().isEmpty());
            focus.doClick(0);
            assertEquals(order, groupAt(outline, 0));

            context.select(lion);
            context.select(lynx, true);
            focus.doClick(0);
            assertEquals(cats, groupAt(outline, 0));
            assertEquals(cats, outline.selectedGroup());

            context.select(fox, true);
            focus.doClick(0);
            assertEquals(order, groupAt(outline, 0), "the search still uses the full outline");

            // A card selected in another tab does not stop the search.
            context.select(new Item("Outside the outline"), true);
            focus.doClick(0);
            assertEquals(order, groupAt(outline, 0));
            assertTrue(labels(outline).stream().anyMatch(label ->
                    "1 selected instance outside this outline was ignored.".equals(label.getText())));

            context.select(new Item("Only outside"));
            focus.doClick(0);
            assertEquals(order, groupAt(outline, 0));
            assertTrue(labels(outline).stream().anyMatch(label ->
                    "None of the selected instances is a member in this outline.".equals(label.getText())));
        });
    }

    @Test void commonFocusFindsBothLowestParentsBeforeEitherPathIsExpanded() {
        EdtTests.onEdt(() -> {
            OrderedGroup root = new OrderedGroup("All");
            OrderedGroup first = root.child("Taxon A");
            OrderedGroup second = root.child("Taxon B");
            OrderedGroup left = first.child("Taxon C");
            OrderedGroup right = first.child("Taxon D");
            second.linkChild(left);
            second.linkChild(right);
            Item one = new Item("One");
            Item two = new Item("Two");
            left.addMember(one);
            right.addMember(two);

            var outline = new GroupTreeView(root);
            assertEquals(List.of(first, second), outline.lowestCommonGroups(List.of(one, two)));
            assertEquals(List.of(left), outline.lowestCommonGroups(List.of(one)));
        });
    }

    @Test void eachParentCanExpandTheSameTaxonAndItsChildren() {
        EdtTests.onEdt(() -> {
            OrderedGroup root = new OrderedGroup("Taxa");
            OrderedGroup pinales = root.child("Pinales");
            OrderedGroup cupressales = root.child("Cupressales");
            OrderedGroup family = pinales.child("Cupressaceae");
            cupressales.linkChild(family);
            OrderedGroup genus = family.child("Cupressus");
            genus.linkChild(family);
            GroupTreeView outline = new GroupTreeView(root);

            var tree = outline.getTree();
            var top = (DefaultMutableTreeNode) tree.getModel().getRoot();
            assertEquals(2, top.getChildCount());
            for (int branch = 0; branch < top.getChildCount(); branch++) {
                var parentNode = (DefaultMutableTreeNode) top.getChildAt(branch);
                var familyNode = (DefaultMutableTreeNode) parentNode.getChildAt(0);
                assertEquals(family, outline.getViewableGroup(familyNode));
                assertFalse(tree.getModel().isLeaf(familyNode), parentNode.toString());
                tree.expandPath(new TreePath(familyNode.getPath()));
                assertEquals(1, familyNode.getChildCount(), parentNode.toString());
                var genusNode = (DefaultMutableTreeNode) familyNode.getChildAt(0);
                assertEquals(genus, outline.getViewableGroup(genusNode));
                assertTrue(tree.getRowForPath(new TreePath(genusNode.getPath())) >= 0);

                tree.expandPath(new TreePath(genusNode.getPath()));
                var backEdge = (DefaultMutableTreeNode) genusNode.getChildAt(0);
                assertEquals(family, outline.getViewableGroup(backEdge));
                assertTrue(backEdge.isLeaf(), "only a repeat on the current path stops expansion");
            }
        });
    }

    @Test void theInitialOutlineDoesNotUnfoldAllAlternateAncestryPaths() {
        EdtTests.onEdt(() -> {
            OrderedGroup root = new OrderedGroup("Taxa");
            OrderedGroup current = root;
            int levels = 10;
            for (int level = 0; level < levels; level++) {
                var left = current.child("First parent " + level);
                var right = current.child("Other parent " + level);
                current = left.child("Shared descendant " + level);
                right.linkChild(current);
            }

            var tree = new GroupTreeView(root).getTree();
            var top = (DefaultMutableTreeNode) tree.getModel().getRoot();
            assertEquals(1 + 4 * levels, Collections.list(top.breadthFirstEnumeration()).size(),
                    "each shared descendant initially builds descendants in just one placement");
        });
    }

    @Test void aFieldValueGroupAppearsBelowItsUniqueStrictMemberSuperset() {
        Group root = new Group("All characters");
        Group giants = root.getOrCreateChild("Giants");
        Group jotunn = root.getOrCreateChild("Jotunn");
        Item ymir = new Item("Q214081");
        Item thrym = new Item("Q132587");
        giants.addMember(ymir, false);
        giants.addMember(thrym, false);
        jotunn.addMember(thrym, false);

        GroupTreeView tree = new GroupTreeView(root);
        assertTrue(tree.setGroupExpanded(giants, true));
        javax.swing.tree.TreePath jotunnPath = tree.getTree().getPathForRow(2);

        assertEquals(giants, groupAt(tree, 1));
        assertEquals(jotunn, tree.getViewableGroup(
                (javax.swing.tree.DefaultMutableTreeNode)
                        jotunnPath.getLastPathComponent()));
        assertEquals(giants, tree.getViewableGroup(
                (javax.swing.tree.DefaultMutableTreeNode)
                        jotunnPath.getParentPath().getLastPathComponent()));
    }

    @Test void competingEqualSizeSupersetsDoNotInventAParent() {
        Group root = new Group("All characters");
        Group giants = root.getOrCreateChild("Giants");
        Group frost = root.getOrCreateChild("Frost beings");
        Group jotunn = root.getOrCreateChild("Jotunn");
        Item thrym = new Item("Q132587");
        giants.addMember(thrym, false);
        giants.addMember(new Item("Q214081"), false);
        frost.addMember(thrym, false);
        frost.addMember(new Item("Q1"), false);
        jotunn.addMember(thrym, false);

        GroupTreeView tree = new GroupTreeView(root);

        assertEquals(4, tree.getTree().getRowCount());
        assertEquals(jotunn, groupAt(tree, 3));
    }

    private static java.util.List<JButton> buttons(Component component, String text) {
        java.util.List<JButton> found = new java.util.ArrayList<>();
        if (component instanceof JButton button && text.equals(button.getText())) {
            found.add(button);
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                found.addAll(buttons(child, text));
            }
        }
        return found;
    }

    private static objectview.group.ViewableGroup<?> groupAt(
            GroupTreeView tree, int row) {
        javax.swing.tree.DefaultMutableTreeNode node =
                (javax.swing.tree.DefaultMutableTreeNode) tree.getTree()
                        .getPathForRow(row).getLastPathComponent();
        return tree.getViewableGroup(node);
    }

    private static JToggleButton findToggle(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof JToggleButton button && text.equals(button.getText())) {
                return button;
            }
            if (child instanceof Container nested) {
                JToggleButton found = findToggleOrNull(nested, text);
                if (found != null) return found;
            }
        }
        throw new AssertionError("No toggle: " + text);
    }

    private static JToggleButton findToggleOrNull(Container root, String text) {
        for (Component child : root.getComponents()) {
            if (child instanceof JToggleButton button && text.equals(button.getText())) {
                return button;
            }
            if (child instanceof Container nested) {
                JToggleButton found = findToggleOrNull(nested, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static java.util.List<JLabel> labels(Container root) {
        java.util.List<JLabel> result = new java.util.ArrayList<>();
        for (Component child : root.getComponents()) {
            if (child instanceof JLabel label) result.add(label);
            if (child instanceof Container nested) result.addAll(labels(nested));
        }
        return result;
    }

    private static <T extends Component> T find(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container nested) {
                T found = findOrNull(nested, type);
                if (found != null) return found;
            }
        }
        throw new AssertionError("No " + type.getSimpleName());
    }

    private static <T extends Component> T findOrNull(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container nested) {
                T found = findOrNull(nested, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasRenderedField(Component component, String field) {
        if (component instanceof TextBlock block
                && block.hasMatchingRow(FieldPath.of(field), List.of("Member detail"))) {
            return true;
        }
        if (component instanceof JComponent item
                && field.equals(item.getClientProperty(FieldProperties.FIELD_NAME_PROPERTY))) {
            return true;
        }
        return component instanceof Container container
                && java.util.Arrays.stream(container.getComponents())
                        .anyMatch(child -> hasRenderedField(child, field));
    }

    private static final class Group extends DefaultViewableGroup<Item, Group> {
        private Group(String name) { super(name); }
        @Override protected Group newChild(String name) { return new Group(name); }
    }

    private static final class ExpandingGroup
            extends DefaultViewableGroup<Item, ExpandingGroup> {
        private ExpandingGroup(String name) { super(name); }
        @Override protected ExpandingGroup newChild(String name) {
            return new ExpandingGroup(name);
        }
        @Override public boolean initiallyExpanded() { return true; }
    }

    private static final class OrderedGroup
            extends objectview.group.ViewableGroupAdapter {
        private OrderedGroup(String name) { super(name, name); }
        private OrderedGroup child(String name) {
            OrderedGroup child = new OrderedGroup(name);
            child.parent(this);
            putChild(child);
            return child;
        }
        private void linkChild(OrderedGroup child) { putChild(child); }
        private void addMember(Item member) { putMember(member); }
        private void drop(String name) { removeChild(name); }
    }

    private static final class Item extends ViewableAdapter {
        private final String id;
        private final String detail = "Member detail";
        private Item(String id) { this.id = id; }
        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return id; }
    }
}

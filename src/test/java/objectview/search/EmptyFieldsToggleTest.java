package objectview.search;

import objectview.EdtTests;
import objectview.ViewableAdapter;
import objectview.annotations.Hidden;
import objectview.demo.MultiView;
import objectview.group.DefaultViewableGroup;
import objectview.field.FieldPath;
import objectview.field.FieldProperties;
import objectview.render.Card;
import objectview.render.GroupView;
import objectview.render.TextBlock;
import objectview.view.SearchableView;
import org.junit.jupiter.api.Test;

import javax.swing.JCheckBox;
import javax.swing.JTabbedPane;
import javax.swing.Timer;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The empty-field presentation choice is an ordinary persisted View setting (#568). */
class EmptyFieldsToggleTest {

    @Test void aReaderCanShowEmptySelectedFieldsAndApplyThatChoice() {
        EdtTests.onEdt(() -> {
            Item item = new Item();
            AtomicReference<SearchPanel.ConfigState> saved = new AtomicReference<>();
            SearchableView view = SearchableView.builder(List.of(item)).sample(item)
                    .configListener(saved::set).build();

            JCheckBox box = find(view.search().viewEditor());
            assertNotNull(box, "View Config offers the empty-field choice");
            assertFalse(box.isSelected(), "empty fields start hidden");

            box.doClick();
            view.search().applyView();

            assertEquals(Boolean.TRUE, saved.get().view().emptyFieldsVisible());
        });
    }

    @Test void togglingShowsAndHidesEmptyRowsAndTheirDisclosure() {
        EdtTests.onEdt(() -> {
            Item item = new Item();
            SearchableView view = SearchableView.builder(List.of(item)).sample(item).build();
            JCheckBox box = find(view.search().viewEditor());
            assertNull(field(card(view, item), "empty"));
            box.doClick();
            view.search().applyView();

            Card shown = card(view, item);
            assertTrue(text(shown).hasMatchingRow(
                    FieldPath.of("note"), List.of(), true));
            assertNotNull(field(shown, "values"));
            assertNotNull(field(shown, "empty"));
            assertNotNull(field(shown, "populated"));

            box.doClick();
            view.search().applyView();

            Card hidden = card(view, item);
            TextBlock remaining = find(hidden, TextBlock.class);
            assertTrue(remaining == null || !remaining.hasMatchingRow(
                    FieldPath.of("note"), List.of(), true));
            assertNull(field(hidden, "values"));
            assertNull(field(hidden, "empty"));
            assertNotNull(field(hidden, "populated"));
        });
    }

    @Test void showingEmptyFieldsKeepsTheVisibleCardDuringAnActiveSearch() {
        Item first = new Item("match first");
        Item second = new Item("match second");
        AtomicBoolean debounceElapsed = new AtomicBoolean();
        AtomicReference<SearchableView> browser = new AtomicReference<>();
        EdtTests.onEdt(() -> {
            SearchableView view = SearchableView.builder(List.of(first, second)).sample(first).build();
            browser.set(view);
            var scroll = view.cardList().getCardsScrollPane();
            scroll.setSize(400, 200);
            scroll.doLayout();
            view.search().runCoordinatedSearch("match");
            assertEquals(List.of(first, second), view.search().currentHits());
            view.cardList().getVirtualList().pinToTop(second);
            view.renderContext().showEmptyFields(true);

            Timer timer = new Timer(250, event -> debounceElapsed.set(true));
            timer.setRepeats(false);
            timer.start();
        });
        EdtTests.awaitOnEdt(debounceElapsed::get, Duration.ofSeconds(3), "search debounce window passes");
        EdtTests.onEdt(() -> {
            SearchableView view = browser.get();
            assertSame(second, view.cardList().getVirtualList().topVisibleItem());
            assertEquals(List.of(first, second), view.search().currentHits());
        });
    }

    @Test void allTabsToggleRepaintsGroupMembersAndOpenGroupDetailsWithoutAnOuterSearchEngine() {
        EdtTests.onEdt(() -> {
            Item item = new Item();
            Group root = new Group("Group");
            root.addMember(item, false);
            Group child = root.getOrCreateChild("Child");
            Item childItem = new Item("child");
            child.addMember(childItem, false);
            MultiView multi = new MultiView();
            GroupView group = new GroupView(root, multi.context());
            multi.addSection("Group", group, List.of(item));
            multi.build(1);
            group.getTree().getActionMap().get("showGroup").actionPerformed(
                    new ActionEvent(group.getTree(), ActionEvent.ACTION_PERFORMED, "showGroup"));
            var groupTabs = find(group, JTabbedPane.class);
            var members = (SearchableView) groupTabs.getComponentAt(groupTabs.indexOfTab("Members"));
            assertTrue(members.search().viewEditor().uncheckFieldPath(FieldPath.of("unselected")));
            members.search().applyView();
            JCheckBox showEmpty = find(multi);
            assertTrue(showEmpty.isEnabled(), "group-only pages still offer the shared choice");
            assertFalse(showEmpty.isSelected());
            assertNull(field(card(members, item), "empty"));
            showEmpty.doClick();
            assertNotNull(field(card(members, item), "empty"));
            assertNull(field(card(members, item), "unselected"));
            assertEquals(-1, groupTabs.indexOfTab("Group fields"));

            showEmpty.doClick();

            assertNull(field(card(members, item), "empty"));
            assertNotNull(field(card(members, item), "populated"));
            assertNull(field(card(members, item), "unselected"),
                    "refreshing member cards must keep their field selection");

            group.getTree().setSelectionRow(1);
            var childMembers = find(group, SearchableView.class);
            assertNull(field(card(childMembers, childItem), "empty"),
                    "a newly shown group inherits the current empty-field choice");
            assertNull(field(card(childMembers, childItem), "unselected"),
                    "switching groups must keep the member view's field selection");
            showEmpty.doClick();
            assertNotNull(field(card(childMembers, childItem), "empty"));
            assertNull(field(card(childMembers, childItem), "unselected"));
        });
    }

    @Test void allTabsChoiceSurvivesShowingAHiddenClassAndReachesNestedTabs() {
        EdtTests.onEdt(() -> {
            Item item = new Item();
            MultiView multi = new MultiView();
            multi.sectionsPerTab(1);
            SearchableView nested = SearchableView.builder(List.of(item))
                    .sample(item).renderContext(multi.context()).coordinated(true).build();
            multi.addSection("Ordinary", Item.class, List.of(item));
            multi.addDedicatedTab("Decisions", "Decisions", () -> nested, List.of(item));
            multi.visibleSections(Set.of("Ordinary"));
            multi.build(1);

            find(multi).doClick();
            multi.visibleSections(Set.of("Ordinary", "Decisions"));

            assertTrue(find(multi).isSelected(), "showing a class keeps the all-tabs choice");
            assertNotNull(field(card(nested, item), "empty"));
            assertNotNull(field(card(nested, item), "populated"));
        });
    }

    private static final class Group extends DefaultViewableGroup<Item, Group> {
        private Group(String name) { super(name); }
        @Override protected Group newChild(String name) { return new Group(name); }
    }

    private static Card card(SearchableView view, Item item) {
        return (Card) view.cardList().getVirtualList().ensureVisible(item);
    }

    private static TextBlock text(Container root) {
        TextBlock found = find(root, TextBlock.class);
        if (found == null) throw new AssertionError("No rendered text block");
        return found;
    }

    private static Component field(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (child instanceof javax.swing.JComponent component
                    && name.equals(component.getClientProperty(
                    FieldProperties.FIELD_NAME_PROPERTY))) return component;
            if (child instanceof Container nested) {
                Component found = field(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static <T> T find(Container root, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) return type.cast(child);
            if (child instanceof Container nested) {
                T found = find(nested, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static JCheckBox find(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JCheckBox box
                    && "Show empty fields".equals(box.getText())) return box;
            if (child instanceof Container nested) {
                JCheckBox found = find(nested);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static final class Item extends ViewableAdapter {
        @Hidden private final String id;
        @SuppressWarnings("unused") private final String note = "   ";
        @SuppressWarnings("unused") private final List<String> values = List.of(" ");
        @SuppressWarnings("unused") private final List<String> empty = List.of();
        @SuppressWarnings("unused") private final List<String> populated = List.of("present");
        @SuppressWarnings("unused") private final List<String> unselected = List.of("not selected");
        private Item() { this("item"); }
        private Item(String id) { this.id = id; }
        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return id; }
    }
}

package objectview.search;

import org.junit.jupiter.api.Test;

import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JFrame;
import javax.swing.border.TitledBorder;
import objectview.ViewableAdapter;
import objectview.EdtTests;
import objectview.view.SearchableView;
import java.awt.Component;
import java.awt.Container;
import java.awt.BorderLayout;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/** The class visible in a shared configuration dialog is the only class Apply changes. */
class MultiSearchBarTest {

    private static final java.time.Duration SETTLE = java.time.Duration.ofSeconds(5);

    private static class DynamicGraphRecord extends ViewableAdapter {
        @Override public String getIdentifier() { return "Q1"; }
        @Override public String getDisplayName() { return "accepted office"; }
        @Override public String typeName() { return "PositionReplacementExpansion"; }
    }

    private static final class RecordingSearchPanel extends SearchPanel {
        private int sortApplications;

        private RecordingSearchPanel(ViewableAdapter sample) {
            super(sample.getClass(), sample);
        }

        @Override public void applySort() { sortApplications++; }
    }

    @Test void aDynamicSectionIsNamedByItsSemanticClassNotItsJavaCarrier() {
        DynamicGraphRecord sample = new DynamicGraphRecord();
        SearchPanel panel = new SearchPanel(DynamicGraphRecord.class, sample);

        assertEquals("PositionReplacementExpansion", panel.sectionTypeName());
    }

    @Test void applyAffectsOnlyTheSelectedClassTab() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Position", new JPanel());
        tabs.addTab("PositionWithHolders", new JPanel());
        tabs.addTab("OfficeHolding", new JPanel());
        tabs.setSelectedIndex(1);
        List<String> applied = new ArrayList<>();

        MultiSearchBar.applySelected(
                tabs,
                List.of("Position", "PositionWithHolders", "OfficeHolding"),
                applied::add);

        assertEquals(List.of("PositionWithHolders"), applied);
    }

    @Test void eachClassOwnsAHitNavigationTab() {
        SearchPanel position = new SearchPanel(DynamicGraphRecord.class,
                new DynamicGraphRecord());
        SearchPanel office = new SearchPanel(DynamicGraphRecord.class,
                new DynamicGraphRecord() {
                    @Override public String typeName() { return "OfficeHolding"; }
                });

        MultiSearchBar bar = new MultiSearchBar(List.of(position, office));
        JTabbedPane tabs = bar.hitNavigationTabs();

        assertEquals(2, tabs.getTabCount());
        assertEquals("PositionReplacementExpansion", tabs.getTitleAt(0));
        assertEquals("OfficeHolding", tabs.getTitleAt(1));
        assertFalse(tabs.isVisible(), "hit navigation stays out of the way before a search");
    }

    @Test void configurationOpensOnTheClassSelectedInHitNavigation() {
        EdtTests.onEdt(() -> {
            SearchPanel venue = new SearchPanel(DynamicGraphRecord.class, new DynamicGraphRecord());
            venue.sectionName("Venue");
            SearchPanel team = new SearchPanel(DynamicGraphRecord.class, new DynamicGraphRecord());
            team.sectionName("SportTeam");
            var searches = List.of(venue, team);
            MultiSearchBar bar = new MultiSearchBar(searches);
            bar.selectNavigator(team);

            for (var editor : List.<java.util.function.Function<SearchPanel, javax.swing.JComponent>>of(
                    SearchPanel::searchEditor, SearchPanel::sortEditor, SearchPanel::viewEditor)) {
                JTabbedPane tabs = bar.configTabs(searches, editor);
                assertEquals("Venue", tabs.getTitleAt(0));
                assertEquals("SportTeam", tabs.getTitleAt(tabs.getSelectedIndex()));
                assertSame(editor.apply(team), tabs.getSelectedComponent());
            }
        });
    }

    @Test void movingTheEngineKeepsSeparateWindowAndDockSearches() {
        AtomicReference<MultiSearchBar> docked = new AtomicReference<>();
        AtomicReference<MultiSearchBar> floating = new AtomicReference<>();
        AtomicReference<SearchPanel> dockedEngine = new AtomicReference<>();
        AtomicReference<SearchPanel> movedEngine = new AtomicReference<>();
        EdtTests.onEdt(() -> {
            dockedEngine.set(SearchableView.builder(List.of(new DynamicGraphRecord()))
                    .coordinated(true).build().search());
            movedEngine.set(SearchableView.builder(List.of(new DynamicGraphRecord() {
                @Override public String getDisplayName() { return "floating answer"; }
            })).coordinated(true).build().search());
            docked.set(new MultiSearchBar(List.of(dockedEngine.get(), movedEngine.get())));
            floating.set(new MultiSearchBar(List.of()));
            assertEquals("All tabs", displayToolbarTitle(docked.get()));
            queryField(docked.get()).setText("accepted office");
            docked.get().moveEngines(List.of(dockedEngine.get()));
            floating.get().startFrom(docked.get());
            floating.get().moveEngines(List.of(movedEngine.get()));
            assertNull(displayToolbarTitle(docked.get()));
            assertNull(displayToolbarTitle(floating.get()));
            assertSame(movedEngine.get(), floating.get().hitNavigationTabs().getComponentAt(0));
            queryField(floating.get()).setText("floating answer");
        });
        EdtTests.awaitOnEdt(() -> movedEngine.get().hasSearchHits(), SETTLE, "the floating engine finds its own value");
        EdtTests.onEdt(() -> {
            assertEquals("accepted office", queryField(docked.get()).getText());
            assertTrue(dockedEngine.get().hasSearchHits());
            assertSame(dockedEngine.get(), docked.get().hitNavigationTabs().getComponentAt(0));

            queryField(docked.get()).setText("no results");
        });
        EdtTests.awaitOnEdt(() -> !dockedEngine.get().hasSearchHits(), SETTLE, "the docked engine updates alone");
        EdtTests.onEdt(() -> {
            assertTrue(movedEngine.get().hasSearchHits(), "docked search cannot change floating hits");
            floating.get().moveEngines(List.of());
            docked.get().moveEngines(List.of(dockedEngine.get(), movedEngine.get()));
            assertEquals("All tabs", displayToolbarTitle(docked.get()));
            assertEquals(0, floating.get().hitNavigationTabs().getTabCount());
            assertSame(movedEngine.get(), docked.get().hitNavigationTabs().getComponentAt(1));
            assertEquals("no results", movedEngine.get().searchText(), "the docked query applies on return");
        });
    }

    private static JTextField queryField(MultiSearchBar bar) {
        return allComponents(bar).stream().filter(JTextField.class::isInstance)
                .map(JTextField.class::cast)
                .filter(field -> field.getBorder() instanceof javax.swing.border.TitledBorder border
                        && "Search".equals(border.getTitle()))
                .findFirst().orElseThrow();
    }

    @Test void everyDisplayControlIsVisibleOnItsOwnToolbarRow() {
        MultiSearchBar bar = new MultiSearchBar(List.of(
                new SearchPanel(DynamicGraphRecord.class, new DynamicGraphRecord())));

        List<Component> components = allComponents(bar);
        assertTrue(components.stream().filter(javax.swing.JButton.class::isInstance)
                .map(javax.swing.JButton.class::cast)
                .anyMatch(button -> "Sort".equals(button.getText())
                        && button.isVisible()));
        assertTrue(components.stream().filter(javax.swing.JCheckBox.class::isInstance)
                .map(javax.swing.JCheckBox.class::cast)
                .anyMatch(box -> "Show empty fields".equals(box.getText())
                        && box.isVisible()));
        assertTrue(components.stream().filter(javax.swing.JCheckBox.class::isInstance)
                .map(javax.swing.JCheckBox.class::cast)
                .anyMatch(box -> "Top-level captions only".equals(box.getText())
                        && box.isVisible()));
    }

    @Test void sharedViewControlsImmediatelyApplyToEveryTab() {
        SearchPanel first = new SearchPanel(DynamicGraphRecord.class,
                new DynamicGraphRecord());
        SearchPanel second = new SearchPanel(DynamicGraphRecord.class,
                new DynamicGraphRecord() {
                    @Override public String typeName() { return "OfficeHolding"; }
                });
        first.viewEditor().offerRootsFolded(false);
        second.viewEditor().offerRootsFolded(false);
        MultiSearchBar bar = new MultiSearchBar(List.of(first, second));

        checkbox(bar, "Show empty fields").doClick();
        checkbox(bar, "Top-level captions only").doClick();

        assertTrue(first.viewEditor().emptyFieldsVisibleChoice());
        assertTrue(second.viewEditor().emptyFieldsVisibleChoice());
        assertTrue(first.viewEditor().rootsFoldedChoice());
        assertTrue(second.viewEditor().rootsFoldedChoice());
    }

    @Test void captionsOnlyShowsTheSearchOverrideWithoutResettingTheViewPreference() throws Exception {
        AtomicReference<MultiSearchBar> shared = new AtomicReference<>();
        AtomicReference<SearchPanel> section = new AtomicReference<>();
        EdtTests.onEdt(() -> {
            var sample = new DynamicGraphRecord();
            var view = SearchableView.builder(List.of(sample)).sample(sample).collapsible(true).build();
            section.set(view.search());
            var bar = new MultiSearchBar(List.of(view.search()), view.cardList().getRenderContext());
            shared.set(bar);
            assertTrue(checkbox(bar, "Top-level captions only").isSelected());
            queryField(bar).setText("accepted office");
        });
        EdtTests.awaitOnEdt(() -> section.get().hasSearchHits(), SETTLE, "the search found the card");
        EdtTests.onEdt(() -> {
            var bar = shared.get();
            var captions = checkbox(bar, "Top-level captions only");
            assertFalse(captions.isSelected());
            assertFalse(captions.isEnabled());
            assertTrue(section.get().viewEditor().rootsFoldedChoice());
            queryField(bar).setText("");
            assertTrue(section.get().hasSearchHits(), "the previous query still has hits before the debounce");
            assertTrue(captions.isEnabled());
            assertTrue(captions.isSelected());
        });
        EdtTests.awaitOnEdt(() -> !section.get().hasSearchHits(),
                SETTLE, "clearing the search removed the previous query's hits");
    }

    @Test void sortAllTabsRunsEveryTabsOwnSortAction() throws Exception {
        RecordingSearchPanel first = new RecordingSearchPanel(new DynamicGraphRecord());
        RecordingSearchPanel second = new RecordingSearchPanel(new DynamicGraphRecord());
        MultiSearchBar bar = new MultiSearchBar(List.of(first, second));

        EdtTests.onEdt(() -> button(bar, "Sort").doClick());
        EdtTests.awaitOnEdt(() -> first.sortApplications == 1
                        && second.sortApplications == 1,
                SETTLE, "the shared sort action has reached every visible tab");
    }

    @Test void aHiddenClassStopsContributingSearchHits() throws Exception {
        AtomicReference<MultiSearchBar> shared = new AtomicReference<>();
        AtomicReference<SearchPanel> shown = new AtomicReference<>();
        AtomicReference<SearchPanel> hidden = new AtomicReference<>();
        EdtTests.onEdt(() -> {
            DynamicGraphRecord first = new DynamicGraphRecord();
            DynamicGraphRecord second = new DynamicGraphRecord() {
                @Override public String typeName() { return "OfficeHolding"; }
            };
            SearchPanel firstSearch = SearchableView.builder(List.of(first))
                    .sample(first).build().search();
            SearchPanel secondSearch = SearchableView.builder(List.of(second))
                    .sample(second).build().search();
            MultiSearchBar bar = new MultiSearchBar(List.of(firstSearch, secondSearch));
            shared.set(bar);
            shown.set(firstSearch);
            hidden.set(secondSearch);
            textField(bar).setText("accepted");
        });
        EdtTests.awaitOnEdt(() -> shown.get().virtualHitTotal() == 1
                        && hidden.get().virtualHitTotal() == 1,
                SETTLE, "both visible classes have answered the query");

        EdtTests.onEdt(() -> {
            int shownListeners = shown.get().getPropertyChangeListeners(SearchPanel.HAS_SEARCH_HITS).length;
            int hiddenListeners = hidden.get().getPropertyChangeListeners(SearchPanel.HAS_SEARCH_HITS).length;
            shared.get().showEngines(List.of(shown.get()));
            assertEquals(1, shared.get().hitNavigationTabs().getTabCount());
            assertNotNull(shared.get().hitNavigationTabs().getIconAt(0));
            assertEquals(shownListeners, shown.get().getPropertyChangeListeners(SearchPanel.HAS_SEARCH_HITS).length);
            assertEquals(hiddenListeners - 1, hidden.get().getPropertyChangeListeners(SearchPanel.HAS_SEARCH_HITS).length);
            assertEquals(1, shown.get().virtualHitTotal());
            assertEquals(0, hidden.get().virtualHitTotal(),
                    "a hidden class must not leave an invisible active result");
        });
    }

    @Test void typingInTheSharedFieldShowsTheSelectedClassNavigationRows()
            throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        AtomicReference<MultiSearchBar> shared = new AtomicReference<>();
        AtomicReference<SearchPanel> engine = new AtomicReference<>();
        AtomicReference<JFrame> window = new AtomicReference<>();
        EdtTests.onEdt(() -> {
            DynamicGraphRecord item = new DynamicGraphRecord();
            SearchPanel search = SearchableView.builder(List.of(item))
                    .sample(item).build().search();
            MultiSearchBar bar = new MultiSearchBar(List.of(search));
            JFrame frame = new JFrame("search-navigation-layout-test");
            frame.setLayout(new BorderLayout());
            frame.add(bar, BorderLayout.NORTH);
            frame.add(new JPanel(), BorderLayout.CENTER);
            frame.setSize(900, 600);
            frame.setLocation(-10_000, -10_000);
            frame.setVisible(true);
            shared.set(bar);
            engine.set(search);
            window.set(frame);
            textField(bar).setText("accepted");
        });

        // The 150 ms debounce, the search and the layout it triggers are later EDT
        // events; wait for the state itself rather than a fixed time (#520).
        EdtTests.awaitOnEdt(() -> shared.get().hitNavigationTabs().getHeight() > 0,
                SETTLE, "showing hit navigation allocates it visible space");

        EdtTests.onEdt(() -> {
            JTabbedPane tabs = shared.get().hitNavigationTabs();
            assertTrue(tabs.isVisible());
            assertEquals(1, engine.get().virtualHitTotal());
            Container rows = resultRows(engine.get());
            assertTrue(rows.getComponentCount() > 0,
                    "a highlighted hit must publish a navigation row in its selected tab");
            assertTrue(rows.getComponent(0).getHeight() > 0,
                    "the published navigation row must be laid out, not only retained in memory");
            window.get().dispose();
        });
    }

    @Test void theSelectedClassTabOwnsTheOnlyVisibleNavigationPanel()
            throws Exception {
        AtomicReference<MultiSearchBar> shared = new AtomicReference<>();
        AtomicReference<SearchPanel> character = new AtomicReference<>();
        AtomicReference<SearchPanel> episode = new AtomicReference<>();
        EdtTests.onEdt(() -> {
            DynamicGraphRecord characterItem = new DynamicGraphRecord() {
                @Override public String typeName() { return "Character"; }
            };
            DynamicGraphRecord episodeItem = new DynamicGraphRecord() {
                @Override public String getDisplayName() { return "episode without the query"; }
                @Override public String typeName() { return "Episode"; }
            };
            SearchPanel characterSearch = SearchableView.builder(List.of(characterItem))
                    .sample(characterItem).build().search();
            SearchPanel episodeSearch = SearchableView.builder(List.of(episodeItem))
                    .sample(episodeItem).build().search();
            MultiSearchBar bar = new MultiSearchBar(List.of(characterSearch, episodeSearch));
            shared.set(bar);
            character.set(characterSearch);
            episode.set(episodeSearch);
            textField(bar).setText("accepted");
        });

        EdtTests.awaitOnEdt(() -> shared.get().hitNavigationTabs().isVisible(),
                SETTLE, "the debounced search has run");

        EdtTests.onEdt(() -> {
            JTabbedPane tabs = shared.get().hitNavigationTabs();
            assertEquals(character.get(), tabs.getSelectedComponent());
            assertTrue(character.get().isVisible(),
                    "the selected Character navigation must be visible");
            assertFalse(episode.get().isVisible(),
                    "an unselected empty tab must not cover the selected navigation");
            assertTrue(resultRows(character.get()).getComponentCount() > 0);
        });
    }

    private static JTextField textField(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTextField field) return field;
            if (child instanceof Container nested) {
                JTextField found = findTextField(nested);
                if (found != null) return found;
            }
        }
        throw new IllegalStateException("Shared search field not found");
    }

    private static List<Component> allComponents(Container root) {
        List<Component> found = new ArrayList<>();
        for (Component child : root.getComponents()) {
            found.add(child);
            if (child instanceof Container nested) found.addAll(allComponents(nested));
        }
        return found;
    }

    private static javax.swing.JCheckBox checkbox(Container root, String text) {
        return allComponents(root).stream()
                .filter(javax.swing.JCheckBox.class::isInstance)
                .map(javax.swing.JCheckBox.class::cast)
                .filter(box -> text.equals(box.getText()))
                .findFirst().orElseThrow();
    }

    private static javax.swing.JButton button(Container root, String text) {
        return allComponents(root).stream()
                .filter(javax.swing.JButton.class::isInstance)
                .map(javax.swing.JButton.class::cast)
                .filter(button -> text.equals(button.getText()))
                .findFirst().orElseThrow();
    }

    private static String displayToolbarTitle(MultiSearchBar bar) {
        var toolbar = (JPanel) button(bar, "Sort").getParent();
        return toolbar.getBorder() instanceof TitledBorder border ? border.getTitle() : null;
    }

    private static JTextField findTextField(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof JTextField field) return field;
            if (child instanceof Container nested) {
                JTextField found = findTextField(nested);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Container resultRows(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof javax.swing.JScrollPane scroll
                    && scroll.getVerticalScrollBarPolicy()
                    != javax.swing.JScrollPane.VERTICAL_SCROLLBAR_NEVER) {
                return (Container) scroll.getViewport().getView();
            }
            if (child instanceof Container nested) {
                Container found = findResultRows(nested);
                if (found != null) return found;
            }
        }
        throw new IllegalStateException("Search navigation rows not found");
    }

    private static Container findResultRows(Container root) {
        for (Component child : root.getComponents()) {
            if (child instanceof javax.swing.JScrollPane scroll
                    && scroll.getVerticalScrollBarPolicy()
                    != javax.swing.JScrollPane.VERTICAL_SCROLLBAR_NEVER) {
                return (Container) scroll.getViewport().getView();
            }
            if (child instanceof Container nested) {
                Container found = findResultRows(nested);
                if (found != null) return found;
            }
        }
        return null;
    }
}

package objectview.render;

import objectview.EdtTests;
import objectview.ViewableAdapter;
import objectview.virtual.VirtualizedCardList;
import objectview.viewconfig.ViewConfig;
import java.awt.Dimension;
import java.awt.Point;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import javax.swing.plaf.basic.BasicTabbedPaneUI;

import javax.swing.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** References navigate by complete logical identity, not Java object identity or QID. */
class RenderContextIdentityNavigationTest {

    @Test void aReferenceShellFindsTheMatchingTypedTopLevelInstance() {
        Item person = new Item("Person", "Q1", "Person one");
        Item position = new Item("Position", "Q1", "Position one");
        Item personReference = new Item("Person", "Q1", "Person reference");
        Item otherTypeReference = new Item("Office", "Q1", "Office reference");
        RenderContext context = new RenderContext(List.of(person, position));
        AtomicReference<Object> resolved = new AtomicReference<>();
        AtomicInteger revealed = new AtomicInteger();
        JPanel host = new JPanel();
        JPanel card = new JPanel();
        host.add(card); // a detached component is deliberately treated as stale
        context.registerTopLevelRevealer(person, revealed::incrementAndGet);
        context.addTopLevelResolver(candidate -> {
            resolved.set(candidate);
            return candidate == person ? card : null;
        });

        assertTrue(context.isTopLevel(personReference));
        assertFalse(context.isTopLevel(otherTypeReference),
                "the same identifier in another logical type is not the same object");
        assertTrue(context.focusTopLevel(personReference));
        assertSame(person, resolved.get(),
                "the resolver receives the actual top-level instance, not the shell");
        assertEquals(1, revealed.get());
    }

    @Test void aLinkRevealsEveryTabContainingItsTarget() {
        EdtTests.onEdt(() -> {
            var target = new Item("Settlement", "Q19689", "Tirana");
            var context = new RenderContext();
            var projects = new JTabbedPane();
            var origin = new JPanel();
            var countryPanels = new JTabbedPane();
            var card = new JPanel();
            projects.addTab("Languages", origin);
            projects.addTab("Countries", countryPanels);
            countryPanels.addTab("Country", new JPanel());
            countryPanels.addTab("Settlement", card);
            context.registerTopLevel(target, card);

            assertTrue(context.focusTopLevel(target, origin));

            assertSame(countryPanels, projects.getSelectedComponent());
            assertSame(card, countryPanels.getSelectedComponent());
            assertEquals("Languages", projects.getTitleAt(0));
            assertEquals("Country", countryPanels.getTitleAt(0));
            assertTrue(context.back());
            assertSame(origin, projects.getSelectedComponent());
        });
    }

    @Test void followingAReferenceScrollsAnAlreadySelectedTabBackIntoView() {
        EdtTests.onEdt(() -> {
            var target = new Item("Settlement", "Q19689", "Tirana");
            var context = new RenderContext();
            var tabs = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
            tabs.setUI(new BasicTabbedPaneUI());
            var card = new JPanel();
            tabs.addTab("Settlement", card);
            for (int i = 1; i < 10; i++) tabs.addTab("Other panel " + i, new JPanel());
            context.registerTopLevel(target, card);
            tabs.setSize(300, 240);
            tabs.doLayout();
            var strip = java.util.Arrays.stream(tabs.getComponents())
                    .filter(JViewport.class::isInstance).map(JViewport.class::cast).findFirst().orElseThrow();
            strip.setViewPosition(new Point(strip.getExtentSize().width, 0));
            assertFalse(tabs.getBoundsAt(0).intersects(strip.getBounds()));
            assertSame(card, tabs.getSelectedComponent());

            assertTrue(context.focusTopLevel(target));

            assertTrue(strip.getBounds().contains(tabs.getBoundsAt(0)));
            assertSame(card, tabs.getSelectedComponent());
            assertEquals("Settlement", tabs.getTitleAt(0));
        });
    }

    @Test void aLinkFocusesItsCardEvenWhenRevealingTheTabRecyclesIt() {
        EdtTests.onEdt(() -> {
            var items = IntStream.range(0, 100)
                    .mapToObj(index -> new Item("Country", "Q" + index, "Country " + index)).toList();
            var target = items.get(80);
            var list = new VirtualizedCardList(value -> {
                var row = new JPanel();
                row.setPreferredSize(new Dimension(240, 40));
                return row;
            });
            var scroll = new JScrollPane();
            list.install(scroll);
            list.setItems(List.copyOf(items));
            var origin = new JPanel();
            var tabs = new JTabbedPane();
            tabs.addTab("Region", origin);
            tabs.addTab("Country", scroll);

            var context = new RenderContext();
            var originalCard = list.buildIfNeeded(target);
            context.registerTopLevel(target, originalCard);
            var originalBorder = originalCard.getBorder();
            tabs.addChangeListener(ignored -> {
                if (tabs.getSelectedComponent() == scroll) {
                    // First layout of this tab materializes its top rows and recycles the
                    // off-screen card that resolving the reference had just built.
                    scroll.getViewport().setSize(240, 120);
                }
            });

            assertTrue(context.focusTopLevel(target, origin));
            assertSame(scroll, tabs.getSelectedComponent());
            assertNull(originalCard.getParent(), "first layout recycled the resolved card");
            var currentCard = list.builtCard(target);
            assertNotNull(currentCard, "the jump must bring the target back into the live viewport");
            assertEquals(currentCard.getY(), scroll.getViewport().getViewPosition().y);
            assertNotSame(originalBorder, currentCard.getBorder(), "highlight belongs to the current card");
            assertTrue(context.back());
            assertSame(origin, tabs.getSelectedComponent());
        });
    }

    @Test void backToARebuiltSectionKeepsTheOffsetWithinTheOriginalCard() {
        var verifyOffset = new AtomicReference<Runnable>();
        EdtTests.onEdt(() -> {
            var origin = new Item("Region", "Q1", "Original region");
            var oldContext = new RenderContext(List.of(origin));
            var oldCard = Card.inSection(origin, ViewConfig.leaf(), oldContext, "Place", false);
            var oldPane = new JScrollPane(oldCard);
            oldPane.getViewport().setExtentSize(new Dimension(240, 120));
            oldPane.getViewport().setViewSize(new Dimension(240, 300));
            oldPane.getViewport().setViewPosition(new Point(0, 40));

            var target = new Item("Country", "Q43", "Turkey");
            var context = new RenderContext();
            var targetCard = new JPanel();
            var tabs = new JTabbedPane();
            tabs.addTab("Place", oldPane);
            tabs.addTab("Country", targetCard);
            context.registerTopLevel(target, targetCard);

            var reopened = new Item("Region", "Q1", "Reopened region");
            var neighbouring = new Item("Region", "Q2", "Neighbouring region");
            var current = new RenderContext(List.of(neighbouring, reopened));
            var list = new VirtualizedCardList(item -> {
                var card = new JPanel();
                card.setPreferredSize(new Dimension(240, 200));
                return card;
            });
            var currentPane = new JScrollPane();
            list.install(currentPane);
            currentPane.getViewport().setSize(240, 120);
            list.setItems(List.of(neighbouring, reopened));
            current.setSectionResolver((instance, type) -> {
                assertSame(reopened, instance);
                assertEquals("Place", type);
                return list.buildIfNeeded(instance);
            });

            var point = RenderContext.captureReturnPoint(oldCard, () -> current);
            assertTrue(context.focusWithReturn(target, point));
            tabs.setComponentAt(0, currentPane);
            assertSame(targetCard, tabs.getSelectedComponent());
            assertTrue(context.back());
            assertSame(currentPane, tabs.getSelectedComponent());
            verifyOffset.set(() -> {
                var card = list.builtCard(reopened);
                assertNotNull(card);
                assertEquals(card.getY() + 40, currentPane.getViewport().getViewPosition().y);
            });
            verifyOffset.get().run();
        });
        EdtTests.onEdt(() -> verifyOffset.get().run());
    }

    @Test void backKeepsTheOffsetWithinTheOriginalCardWhenEarlierRowsChangeHeight() {
        var verifyOffset = new AtomicReference<Runnable>();
        EdtTests.onEdt(() -> {
            var items = IntStream.range(0, 100)
                    .mapToObj(index -> new Item("Country", "Q" + index, "Country " + index)).toList();
            var source = items.get(80);
            var target = items.get(20);
            var context = new RenderContext(items);
            var list = new VirtualizedCardList(item -> {
                var card = Card.inSection(item, ViewConfig.leaf(), context, "Country", false);
                card.setPreferredSize(new Dimension(240, 180));
                return card;
            });
            context.addTopLevelResolver(item -> list.buildIfNeeded((Item) item));
            var scroll = new JScrollPane();
            list.install(scroll);
            var viewport = scroll.getViewport();
            viewport.setSize(240, 120);
            list.setItems(List.copyOf(items));
            var sourceCard = list.navigateTo(source, new Point(0, 40));

            assertTrue(context.focusTopLevel(target, sourceCard));
            assertNull(sourceCard.getParent(), "following the link recycles the source card");
            list.builtCard(target).setPreferredSize(new Dimension(240, 400));
            list.remeasureCard(target);

            assertTrue(context.back());
            verifyOffset.set(() -> {
                var restored = list.builtCard(source);
                assertNotNull(restored);
                assertEquals(restored.getY() + 40, viewport.getViewPosition().y);
            });
            verifyOffset.get().run();
        });
        EdtTests.onEdt(() -> verifyOffset.get().run());
    }

    @Test void backRestoresTheOpenReaderAndFallsBackToTheStoryWhenItWasClosed() {
        EdtTests.onEdt(() -> {
            var story = new Item("Story", "1", "Odin at the well");
            var character = new Item("Character", "Q1", "Odin");
            var ctx = new RenderContext(List.of(story, character));
            var focusedStory = new AtomicInteger();
            var focusedCharacter = new AtomicInteger();
            var hosts = new JPanel();
            var characterCard = new JPanel();
            hosts.add(characterCard);
            ctx.registerTopLevelRevealer(character, focusedCharacter::incrementAndGet);
            ctx.registerTopLevelRevealer(story, focusedStory::incrementAndGet);
            ctx.addTopLevelResolver(target -> {
                if (target == character) return characterCard;
                // Resolve afresh; the text reader did not keep a story component alive.
                var rebuiltStory = new JPanel();
                hosts.add(rebuiltStory);
                return rebuiltStory;
            });

            var viewport = new JViewport();
            var text = new JPanel();
            viewport.setExtentSize(new Dimension(100, 100));
            viewport.setView(text);
            viewport.setViewSize(new Dimension(100, 900));
            var readerOpen = new AtomicBoolean(true);
            var raised = new AtomicInteger();
            Point original = new Point(0, 222);
            viewport.setViewPosition(original);
            assertTrue(ctx.focusFromReader(character, text, story, readerOpen::get, raised::incrementAndGet));
            assertEquals(1, focusedCharacter.get());
            viewport.setViewPosition(new Point(0, 440));
            assertTrue(ctx.back());
            assertEquals(original, viewport.getViewPosition());
            assertEquals(1, raised.get());
            assertEquals(0, focusedStory.get());
            assertFalse(ctx.back(), "the reader link pushed just one entry");

            assertTrue(ctx.focusFromReader(character, text, story, readerOpen::get, raised::incrementAndGet));
            readerOpen.set(false);
            ctx.updateBack();
            assertEquals("← Back to Odin at the well", ctx.backAction().getValue(Action.NAME));
            assertTrue(ctx.back());
            assertEquals(1, focusedStory.get());
            assertEquals(1, raised.get(), "Back must not reopen a closed reader");
            assertFalse(ctx.back(), "fallback must not push another entry");

            var unavailable = new RenderContext(List.of(character));
            unavailable.registerTopLevel(character, characterCard);
            assertTrue(unavailable.focusFromReader(character, text, story, readerOpen::get,
                    raised::incrementAndGet));
            assertFalse(unavailable.back(), "a closed reader and an unavailable story are skipped");

        });
    }

    private static final class Item extends ViewableAdapter {
        private final String type;
        private final String id;
        private final String label;

        private Item(String type, String id, String label) {
            this.type = type;
            this.id = id;
            this.label = label;
        }

        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return label; }
        @Override public String typeName() { return type; }
        @Override public String identityTypeName() { return type; }
    }
}

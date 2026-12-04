package objectview.search;

import objectview.Viewable;
import objectview.EdtTests;
import objectview.ViewableAdapter;
import objectview.render.RenderedInstanceHost;
import objectview.render.RenderingMode;
import objectview.view.SearchableView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A virtualized view highlights EVERY hit that currently has a component — not
 * just the one the search navigated to, and not just the ones that happen to be
 * (re)built afterwards.
 *
 * <p>Every assertion runs against BOTH rendering modes through the same
 * {@link RenderedInstanceHost} contract: search highlighting is one code path, and
 * a mode that grows its own is a regression, not a variation.
 */
class VirtualSearchHighlightTest {

    @Test void recursiveSearchSelectsTheRenderedLeafRatherThanItsAncestorCollection() {
        EdtTests.onEdt(() -> {
            RecursiveStep request = new RecursiveStep("API 17");
            request.request = "https://www.wikidata.org/w/api.php?ids=Q29971182";
            RecursiveStep root = new RecursiveStep("Generate History")
                    .with(new RecursiveStep("Generate classes")
                            .with(new RecursiveStep("Load referent fields")
                                    .with(new RecursiveStep("Wikidata API requests")
                                            .with(request))));

            objectview.viewconfig.ViewConfig recursive = recursiveStepConfig(6);

            SearchableView view = SearchableView.builder(List.of(root))
                    .sample(root)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(
                            recursive, null, recursive))
                    .build();
            materialize(view, root);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("Q29971182");

            JComponent row = view.search().currentHitRow();
            assertNotNull(row, "the matching request must be selected, not only counted");
            Object path = row.getClientProperty(
                    objectview.field.FieldProperties.FIELD_PATH_PROPERTY);
            assertTrue(path instanceof objectview.field.FieldPath fieldPath
                            && "request".equals(fieldPath.leaf()),
                    "navigation must reach the request field, was " + path);
            assertTrue(hasHighlightedPath(row, (objectview.field.FieldPath) path,
                            List.of("q29971182")),
                    "the visible request text must carry the search highlight");

            view.search().setFieldHighlight(false);
            assertSame(row, view.search().currentHitRow(),
                    "turning highlighting off must retain the addressed request row");
            view.search().setFieldHighlight(true);
            JComponent highlightedAgain = view.search().currentHitRow();
            assertNotNull(highlightedAgain);
            Object highlightedPath = highlightedAgain.getClientProperty(
                    objectview.field.FieldProperties.FIELD_PATH_PROPERTY);
            assertTrue(highlightedPath instanceof objectview.field.FieldPath fieldPath
                            && "request".equals(fieldPath.leaf()),
                    "turning highlighting on must retain the addressed request field");
        });
    }

    @ParameterizedTest
    @EnumSource(RenderingMode.class)
    void equalsPrefixMatchesOneCompleteFieldValue(RenderingMode mode) {
        EdtTests.onEdt(() -> {
            Element p39 = new Element("P39");
            Element p390 = new Element("P390");
            Element decorated = new Element("property P39");
            List<Element> items = List.of(p39, p390, decorated);
            SearchableView view = build(items, p39, mode);
            materializeAll(view, items);

            view.search().runCoordinatedSearch("=P39");

            assertTrue(host(view, p39).isHighlighted());
            assertFalse(host(view, p390).isHighlighted());
            assertFalse(host(view, decorated).isHighlighted());
        });
    }

    @ParameterizedTest
    @EnumSource(RenderingMode.class)
    void highlightsEveryAlreadyBuiltHit(RenderingMode mode) {
        EdtTests.onEdt(() -> {
            Element neptunium = new Element("neptunium");
            Element tungsten = new Element("tungsten");
            Element unbibium = new Element("unbibium");
            Element unbiennium = new Element("unbiennium");
            Element helium = new Element("helium");
            List<Element> items =
                    List.of(neptunium, tungsten, unbibium, unbiennium, helium);

            SearchableView view = build(items, neptunium, mode);

            // Every component exists BEFORE the query — the on-screen state when you
            // type into the search box. Nothing is materialized during the search, so
            // build-time re-highlighting cannot mask a missing highlight pass.
            materializeAll(view, items);

            view.search().runCoordinatedSearch("un");

            // neptunium, tungsten, unbibium and unbiennium all contain "un".
            List<String> unhighlighted = new ArrayList<>();
            for (Element hit : List.of(neptunium, tungsten, unbibium, unbiennium)) {
                if (!host(view, hit).isHighlighted()) {
                    unhighlighted.add(hit.getDisplayName());
                }
            }

            assertFalse(host(view, helium).isHighlighted(),
                    mode + ": a non-matching instance must stay untinted");
            assertTrue(host(view, neptunium).isHighlighted(),
                    mode + ": the navigated-to first hit is highlighted");
            if (!unhighlighted.isEmpty()) {
                throw new AssertionError(mode
                        + ": every hit with a built component must be highlighted, "
                        + "but these were not: " + unhighlighted);
            }
            });
    }

    @ParameterizedTest
    @EnumSource(RenderingMode.class)
    void navigatingToTheNextHitKeepsTheOtherHitsHighlighted(RenderingMode mode) {
        EdtTests.onEdt(() -> {
            Element neptunium = new Element("neptunium");
            Element tungsten = new Element("tungsten");
            Element unbibium = new Element("unbibium");
            List<Element> items = List.of(neptunium, tungsten, unbibium);

            SearchableView view = build(items, neptunium, mode);
            materializeAll(view, items);
            view.search().runCoordinatedSearch("un");

            // Stepping to the next hit scrolls it to the top; the hits left behind are
            // still hits and must stay tinted (navigation moves through the matches, it
            // does not narrow them to one).
            nextHitButton(view.search()).doClick();

            for (Element hit : items) {
                assertTrue(host(view, hit).isHighlighted(),
                        mode + ": " + hit.getDisplayName()
                                + " lost its highlight on navigate");
            }
            });
    }

    @Test void clearingTheQueryClearsEveryHighlight() {
        EdtTests.onEdt(() -> {
            for (RenderingMode mode : RenderingMode.values()) {
                Element neptunium = new Element("neptunium");
                Element tungsten = new Element("tungsten");
                List<Element> items = List.of(neptunium, tungsten);

                SearchableView view = build(items, neptunium, mode);
                materializeAll(view, items);
                view.search().runCoordinatedSearch("un");
                view.search().runCoordinatedSearch("");

                for (Element item : items) {
                    assertFalse(host(view, item).isHighlighted(),
                            mode + ": " + item.getDisplayName()
                                    + " kept its highlight after the query was cleared");
                }
            }
            });
    }

    @Test void aMultiwordQueryHighlightsOnlyTheContinuousPhrase() {
        EdtTests.onEdt(() -> {
            Element phrase = new Element("king of Hungary");
            Element embeddedWord = new Element("kingdom of Hungary");
            SearchableView view = build(List.of(phrase, embeddedWord), phrase,
                    RenderingMode.CARD);
            materializeAll(view, List.of(phrase, embeddedWord));

            view.search().runCoordinatedSearch("king of");

            assertTrue(host(view, phrase).isHighlighted());
            assertFalse(host(view, embeddedWord).isHighlighted(),
                    "spaces are part of the searched substring, not token separators");
        });
    }

    @Test void retargetingDetachesThePreviousMaterializationListener() {
        EdtTests.onEdt(() -> {
            SearchPanel search = new SearchPanel(Element.class);
            TrackingVirtualContainer first = new TrackingVirtualContainer();
            TrackingVirtualContainer second = new TrackingVirtualContainer();

            search.setTargetAndApplyViewConfig(
                    first, new JPanel(), new JScrollPane());
            assertNotNull(first.listener);

            search.setTargetAndApplyViewConfig(
                    second, new JPanel(), new JScrollPane());

            assertTrue(first.listener == null,
                    "the old presentation must no longer call into this SearchPanel");
            assertNotNull(second.listener);
            });
    }

    /** Search configuration selects content; changing its presentation cannot
     * silently remove that content from the search index. */
    @ParameterizedTest
    @EnumSource(RenderingMode.class)
    void searchConfigurationIsIndependentOfViewConfiguration(RenderingMode mode) {
        EdtTests.onEdt(() -> {
            assertTrue(matches(mode, viewOf(DISPLAY_ONLY)),
                    mode + ": configured field content remains searchable when its "
                            + "presentation changes");

            assertTrue(matches(mode, viewOf(DISPLAY_AND_NOTE)),
                    mode + ": the same content also matches when shown as text");
            });
    }

    @ParameterizedTest
    @EnumSource(RenderingMode.class)
    void highlightsNestedFieldReachedThroughACollection(RenderingMode mode) {
        EdtTests.onEdt(() -> {
            Element item = new Element("alpha");
            item.details = List.of(new Detail("resonant"));

            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField("note", objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Element.class);
            config.setAllFields(false);
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(mode)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("resonant");

            assertTrue(host(view, item).isHighlighted(),
                    mode + ": the matching instance is highlighted");
            assertTrue(hasHighlightedPath(
                            materialize(view, item),
                            objectview.field.FieldPath.of("details", "note"),
                            List.of("resonant")),
                    mode + ": the nested matching field itself is highlighted");
        });
    }

    @ParameterizedTest
    @EnumSource(value = RenderingMode.class, names = "CARD")
    void highlightsDisplayLabelOfNestedValue(RenderingMode mode) {
        EdtTests.onEdt(() -> {
            Element item = new Element("alpha");
            item.details = List.of(new Detail("resonant"));
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField(display, objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Element.class);
            config.setAllFields(false);
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(mode)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("resonant");

            assertTrue(host(view, item).isHighlighted());
            assertTrue(hasHighlightedPath(materialize(view, item),
                            objectview.field.FieldPath.of("details", display),
                            List.of("resonant")),
                    mode + ": the rendered nested label row receives the leaf highlight");
        });
    }

    @Test void searchFindsTheSameFieldWhenItsValueIsRenderedAsANavigableLink() {
        EdtTests.onEdt(() -> {
            CustomNamed christian = new CustomNamed("Christian de Duve");
            ReferencingRecord prize = new ReferencingRecord("Medicine 1974", christian);
            objectview.viewconfig.ViewConfig person =
                    objectview.viewconfig.ViewConfig.of(CustomNamed.class);
            person.setAllFields(false);
            person.addField("title", objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig search =
                    objectview.viewconfig.ViewConfig.of(ReferencingRecord.class);
            search.setAllFields(false);
            search.addField("laureates", person);
            objectview.viewconfig.ViewConfig viewConfig =
                    objectview.viewconfig.ViewConfig.of(ReferencingRecord.class);
            viewConfig.setAllFields(false);
            viewConfig.addField("laureates", person);

            objectview.render.RenderContext context = new objectview.render.RenderContext();
            context.addTopLevel(prize);
            context.addTopLevel(christian);
            SearchableView view = SearchableView.builder(List.of(prize))
                    .sample(prize)
                    .renderContext(context)
                    .configState(new SearchPanel.ConfigState(search, null, viewConfig))
                    .build();
            JComponent rendered = materialize(view, prize);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("duve");
            rendered = materialize(view, prize);

            assertTrue(host(view, prize).isHighlighted(),
                    "search finds the containing instance before rendering highlights it");
            assertTrue(hasHighlightedPath(rendered,
                            objectview.field.FieldPath.of("laureates", "title"),
                            List.of("duve")),
                    "the ordinary rendered DISPLAY field owns its highlight");
            writeArtifact(rendered, "multi-instance-reference-search.png");
        });
    }

    @Test void aHitInsideAVirtualizedNestedCollectionIsRevealed() {
        // Virtualizing a card's collections stopped it freezing on 40,193 members and
        // took the matching row's component with it, so search reported an honest hit
        // and had nothing to scroll to. Expanding the collection is not enough once
        // the member itself is virtual.
        EdtTests.onEdt(() -> {
            Referencing item = new Referencing("mayor of a place in France");
            Detail deep = new Detail("Mayor of Kingersheim");
            for (int i = 0; i < 14_000; i++) {
                item.details.add(i == 9_137 ? deep
                        : new Detail("Mayor of Commune " + i));
            }
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField(display, objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Referencing.class);
            config.setAllFields(false);
            config.addField(display, objectview.viewconfig.ViewConfig.leaf());
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("kingersheim");

            // Guard the guard: if the collection is not virtualized the rows all
            // exist and revealing is trivial, so this test would pass while proving
            // nothing about the case it is named for.
            assertNotNull(findVirtual(materialize(view, item)),
                    "the nested collection must be virtualized for this to mean anything");
            // The root card itself may be rematerialized by the outer virtual list; the
            // navigation result is the live rendered row and must retain the exact member.
            JComponent row = view.search().currentHitRow();
            assertNotNull(row, "the matching member must have a rendered hit row");
            assertTrue(containingRenderedValue(row) == deep,
                    "the row must belong to the member the field-path match identified");
            assertTrue(hasHighlightedPath(row,
                            objectview.field.FieldPath.of("details", display),
                            List.of("kingersheim")),
                    "the hit must be brought into view, not badged as hidden");
        });
    }

    @Test void aNestedFieldHitRevealsItsMemberEvenWhenTheMemberNameDoesNotMatch() {
        // The index found details.note, but member revelation used to search only the
        // Detail's display name. The counter advanced while the actual member remained
        // virtual and therefore had no row that could be highlighted or scrolled to.
        EdtTests.onEdt(() -> {
            Referencing item = new Referencing("office holder");
            Detail deep = new Detail("ordinary position", "apostolic qualifier");
            for (int i = 0; i < 14_000; i++) {
                item.details.add(i == 9_137 ? deep
                        : new Detail("position " + i, "qualifier " + i));
            }
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField("note", objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Referencing.class);
            config.setAllFields(false);
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("apostolic qualifier");

            objectview.virtual.VirtualizedCardList nested =
                    (objectview.virtual.VirtualizedCardList)
                            findVirtual(materialize(view, item));
            assertNotNull(nested.builtCard(deep),
                    "the field-path match must identify its containing member");
            assertTrue(javax.swing.SwingUtilities.isDescendingFrom(
                            view.search().currentHitRow(), nested.builtCard(deep)),
                    "navigation must select a row inside that exact member");
        });
    }

    @Test void deferredNavigationLeavesTheExactNestedHitVisibleInEveryViewport() {
        SearchableView[] view = new SearchableView[1];
        EdtTests.onEdt(() -> {
            Referencing item = new Referencing("office holder");
            for (int i = 0; i < 14_000; i++) {
                item.details.add(new Detail(
                        "position " + i,
                        i == 9_137 ? "apostolic qualifier" : "qualifier " + i));
            }
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField("note", objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Referencing.class);
            config.setAllFields(false);
            config.addField("details", detail);
            view[0] = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view[0]);
            materialize(view[0], item);
            view[0].search().setFieldHighlight(true);
            view[0].search().runCoordinatedSearch("apostolic qualifier");
        });

        // scrollTo is deliberately deferred until revealed components have their
        // final bounds. Cross the EDT boundary before observing the viewport.
        EdtTests.onEdt(() -> { });
        EdtTests.onEdt(() -> {
            assertVisibleInEveryViewport(view[0].search().currentHitRow());
            writeArtifact(view[0], "nested-search-navigation.png");
        });
    }

    @ParameterizedTest
    @EnumSource(RenderingMode.class)
    void everyMatchInsideOneRenderedInstanceIsCountedAndNavigable(
            RenderingMode mode) {
        // A card was one hit however many times it matched: 26 of head of state's 349
        // positions contained "king" and all 26 reported as a single stop, with no way
        // to walk them. Counted from the values, so a virtualized collection is counted
        // as fully as a small one.
        EdtTests.onEdt(() -> {
            Referencing item = new Referencing("head of state");
            for (int i = 0; i < 349; i++) {
                item.details.add(new Detail(
                        i % 13 == 0 ? "King of Somewhere " + i : "position " + i));
            }
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField(display, objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Referencing.class);
            config.setAllFields(false);
            config.addField(display, objectview.viewconfig.ViewConfig.leaf());
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(mode)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("king");

            assertEquals(27, view.search().virtualHitTotal(),
                    mode + ": one instance, 27 matching values, 27 navigable hits");

            java.util.Set<JComponent> visited = new java.util.LinkedHashSet<>();
            for (int i = 0; i < 5; i++) {
                JComponent row = view.search().currentHitRow();
                visited.add(row);
                if (mode == RenderingMode.CARD) {
                    assertTrue(containingRenderedValue(row) == item.details.get(i * 13),
                            mode + ": the counter and rendered member must agree");
                } else {
                    assertEquals(item.details.get(i * 13).getDisplayName(),
                            row.getClientProperty(objectview.field.FieldProperties
                                    .FIELD_VALUE_PROPERTY),
                            mode + ": the counter and flattened table occurrence must agree");
                }
                assertTrue(row instanceof objectview.render.TextRow textRow
                                && textRow.selectedOccurrenceValue() != null,
                        "a Viewable member route uses occurrence zero inside its "
                                + "already-selected member row");
                view.search().navigateVirtualForTest(1);
            }
            assertEquals(5, visited.size(),
                    mode + ": each step must land on a different match, not repeat the first");
        });
    }

    @Test void aFieldsNavigatorSelectsThatFieldsOccurrenceNotAnotherMatchingField() {
        EdtTests.onEdt(() -> {
            Referencing item = new Referencing("king at the root");
            Detail first = new Detail("King of First");
            Detail second = new Detail("King of Second");
            item.details.add(first);
            item.details.add(second);
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField(display, objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Referencing.class);
            config.setAllFields(false);
            config.addField(display, objectview.viewconfig.ViewConfig.leaf());
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("king");

            view.search().navigateVirtualForTest(
                    objectview.field.FieldPath.of("details", display), 1);

            assertEquals("King of Second", view.search().currentHitRow()
                            .getClientProperty(
                                    objectview.field.FieldProperties.FIELD_VALUE_PROPERTY),
                    "the details navigator must target its second detail, not the "
                            + "root display field or another matching group");
        });
    }

    @Test void consecutiveMatchesShowWhichOccurrenceNavigationSelected() {
        // Both rows are already visible, and every match is deliberately tinted. A
        // scroll-only navigator therefore made Next appear to show the first occurrence
        // twice even though its counter advanced to the adjacent row.
        EdtTests.onEdt(() -> {
            ScalarReferencing item = new ScalarReferencing("head of government");
            ScalarReferencing next = new ScalarReferencing("another office");
            String italy = "Prime Minister of the Kingdom of Italy";
            String sardinia = "Prime Minister of the Kingdom of Sardinia";
            String third = "Prime Minister of the Kingdom of Elsewhere";
            for (int i = 0; i < 349; i++) {
                item.offices.add(i == 177 ? italy : i == 178 ? sardinia
                        : "position " + i);
            }
            next.offices.add(third);
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(ScalarReferencing.class);
            config.setAllFields(false);
            config.addField("offices", objectview.viewconfig.ViewConfig.leaf());

            SearchableView view = SearchableView.builder(List.of(item, next))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            materialize(view, next);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("Prime Minister of the Kingdom");

            JComponent firstRow = view.search().currentHitRow();
            assertTrue(firstRow instanceof objectview.render.TextRow,
                    () -> "expected TextRow, got "
                            + (firstRow == null ? "null" : firstRow.getClass().getName()));
            assertEquals("• " + italy, ((objectview.render.TextRow) firstRow)
                    .selectedOccurrenceValue());

            view.search().navigateVirtualForTest(1);

            JComponent secondRow = view.search().currentHitRow();
            assertTrue(secondRow instanceof objectview.render.TextRow);
            assertEquals("• " + sardinia, ((objectview.render.TextRow) secondRow)
                            .selectedOccurrenceValue(),
                    "Next selects Sardinia, not the Italy row again");
            BufferedImage selectedImage = renderImage(secondRow);
            assertEquals(1, countVerticalColorBands(selectedImage,
                            objectview.render.InstancePaint
                                    .SEARCH_OCCURRENCE_BORDER.getRGB()),
                    "exactly one occurrence must carry the current marker; painting "
                            + "every match would make Next visually meaningless");
            writeArtifact(materialize(view, item),
                    "consecutive-search-hit-navigation.png");

            view.search().navigateVirtualForTest(1);

            JComponent thirdRow = view.search().currentHitRow();
            assertTrue(thirdRow instanceof objectview.render.TextRow);
            assertEquals(third, ((objectview.render.TextRow) thirdRow)
                            .selectedOccurrenceValue());
            assertFalse(containsLineBorderColor(
                            materialize(view, next).getBorder(),
                            new java.awt.Color(0xFF8800)),
                    "crossing to the third hit must not add an orange card border "
                            + "beside the blue collapse gutter");
            writeArtifact(materialize(view, next),
                    "third-search-hit-navigation.png");
        });
    }

    @Test void anIndexedPhraseAcrossAdjacentValuesRemainsACardLevelHit() {
        EdtTests.onEdt(() -> {
            ScalarReferencing item = new ScalarReferencing("offices");
            item.offices.add("Mayor of Aast");
            item.offices.add("King of Spain");
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(ScalarReferencing.class);
            config.setAllFields(false);
            config.addField("offices", objectview.viewconfig.ViewConfig.leaf());

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("aast king");

            assertEquals(1, view.search().virtualHitTotal(),
                    "the index decides that the flattened path matches even when "
                            + "no individual scalar contains the whole phrase");
            assertTrue(host(view, item).isHighlighted());
        });
    }

    @Test void thirdTextHitDoesNotRecolorItsFieldComponent() {
        EdtTests.onEdt(() -> {
            Element first = new Element("King of First");
            Element second = new Element("King of Second");
            Element third = new Element("King of Third");
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Element.class);
            config.setAllFields(false);
            config.addField(display, objectview.viewconfig.ViewConfig.leaf());

            SearchableView view = SearchableView.builder(List.of(first, second, third))
                    .sample(first)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materializeAll(view, List.of(first, second, third));
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("King of");
            view.search().navigateVirtualForTest(1);
            view.search().navigateVirtualForTest(1);

            JComponent thirdCard = materialize(view, third);
            JComponent displayComponent = findFieldComponent(thirdCard,
                    objectview.field.FieldPath.of(display));
            assertNotNull(displayComponent,
                    "the third display-label hit must have a rendered address");
            assertFalse(displayComponent.isOpaque(),
                    "navigation must not turn the third hit's field component into "
                            + "a red layer over the yellow card and collapse gutter");
            writeArtifact(thirdCard, "third-display-hit-navigation.png");
        });
    }

    @Test void navigationScrollsToTheMatchingRowNotJustItsCard() {
        // A 168-member collection is below the virtualization threshold, so every row
        // exists and the match is highlighted — and navigating still stopped at the
        // card. A match near the top was visible by luck; one far down the collection
        // stayed below the fold and had to be found by scrolling.
        EdtTests.onEdt(() -> {
            Referencing item = new Referencing("official");
            Detail deep = new Detail("chief chaplain to the king");
            for (int i = 0; i < 168; i++) {
                item.details.add(i == 140 ? deep : new Detail("officer " + i));
            }
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField(display, objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Referencing.class);
            config.setAllFields(false);
            config.addField(display, objectview.viewconfig.ViewConfig.leaf());
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("chaplain");

            // Re-materialize: expanding the collection rebuilds the card, so the one
            // captured before the search is not the one the row belongs to.
            JComponent card = materialize(view, item);
            JComponent row = view.search().currentHitRow();
            assertNotNull(row, "navigation must locate the matching row, not stop at the card");
            assertTrue(row != card,
                    "the row scrolled to must be inside the card, not the card itself");
            assertTrue(javax.swing.SwingUtilities.isDescendingFrom(row, card),
                    "and it must belong to the navigated card");
        });
    }

    @Test void firstTopLevelHitAlsoRevealsTheSameCardsNestedHit() {
        EdtTests.onEdt(() -> {
            Element item = new Element("resonant");
            item.details = List.of(new Detail("resonant"));
            Element another = new Element("other");
            another.details = List.of(new Detail("resonant"), new Detail("unrelated"));
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField(display, objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Element.class);
            config.setAllFields(false);
            config.addField(display, objectview.viewconfig.ViewConfig.leaf());
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item, another))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            materialize(view, item);
            materialize(view, another);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("resonant");

            assertTrue(hasHighlightedPath(materialize(view, item),
                            objectview.field.FieldPath.of("details", display),
                            List.of("resonant")),
                    "the first top-level hit reveals and highlights its nested twin");
            assertTrue(view.renderContext().isCollectionExpanded(
                            another.details, false),
                    "every matching card banks expansion for all hit paths, even off-screen");
        });
    }

    @Test void anExpandedVirtualCollectionIsTheVisibleAddressOfItsUnbuiltHit() {
        EdtTests.onEdt(() -> {
            Element item = new Element("resonant");
            java.util.List<Detail> details = new java.util.ArrayList<>();
            for (int i = 0; i < 349; i++) {
                details.add(new Detail(i == 300 ? "resonant" : "detail " + i));
            }
            item.details = details;
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField(display, objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(Element.class);
            config.setAllFields(false);
            config.addField(display, objectview.viewconfig.ViewConfig.leaf());
            config.addField("details", detail);

            SearchableView view = SearchableView.builder(List.of(item))
                    .sample(item)
                    .mode(RenderingMode.CARD)
                    .collapsible(true)
                    .configState(new SearchPanel.ConfigState(config, null, config))
                    .build();
            layoutView(view);
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("resonant");

            JComponent card = materialize(view, item);
            assertTrue(view.renderContext().isCollectionExpanded(details, false),
                    "the concurrently matching nested path must be expanded");
            assertFalse(hasLabelStartingWith(card, "hidden hit:"),
                    "an expanded collection header is an honest visible address while "
                            + "its matching virtual member remains unbuilt");
        });
    }

    @ParameterizedTest
    @EnumSource(RenderingMode.class)
    void subtypeNestedSearchPathIsComparedWithItsSubtypeViewBranch(RenderingMode mode) {
        EdtTests.onEdt(() -> {
            SubElement item = new SubElement("alpha");
            item.subtypeDetail = new Detail("resonant");
            objectview.viewconfig.ViewConfig base = viewOf(
                    objectview.field.ViewableContractFieldSet.DISPLAY_KEY);
            objectview.viewconfig.ViewConfig detail =
                    objectview.viewconfig.ViewConfig.of(Detail.class);
            detail.setAllFields(false);
            detail.addField("note", objectview.viewconfig.ViewConfig.leaf());
            objectview.viewconfig.ViewConfig subtype =
                    objectview.viewconfig.ViewConfig.of(SubElement.class);
            subtype.setAllFields(false);
            subtype.addField("subtypeDetail", detail);
            SearchPanel.ConfigState state = new SearchPanel.ConfigState(
                    base, null, base,
                    java.util.Map.of("SubElement", subtype), java.util.Map.of(),
                    java.util.Map.of("SubElement", subtype));

            SearchableView view = SearchableView.builder(List.of(item))
                    .type(Element.class)
                    .sample(item)
                    .mode(mode)
                    .collapsible(true)
                    .configState(state)
                    .subtypeConfigs(List.of(new SearchPanel.SubtypeConfig(
                            "SubElement", "Element", item, null,
                            java.util.Set.of("subtypeDetail"),
                            value -> value instanceof SubElement)))
                    .build();
            materialize(view, item);
            view.search().setFieldHighlight(true);
            view.search().runCoordinatedSearch("resonant");

            assertTrue(host(view, item).isHighlighted(),
                    mode + ": subtype-only nested search path must remain searchable");
        });
    }

    private static boolean hasHighlightedPath(
            java.awt.Component root, objectview.field.FieldPath path,
            List<String> tokens) {
        if (root instanceof objectview.render.TextBlock block
                && block.hasMatchingRow(path, tokens)
                && block.isHighlighting(path, tokens)) {
            return true;
        }
        if (root instanceof objectview.render.TextRow component
                && component.represents(path)
                && component.isHighlighting(tokens)) {
            return true;
        }
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                if (hasHighlightedPath(child, path, tokens)) return true;
            }
        }
        return false;
    }

    private static void writeArtifact(JComponent component, String name) {
        try {
            File artifact = new File("target/ui-artifacts", name);
            assertTrue(artifact.getParentFile().mkdirs()
                    || artifact.getParentFile().isDirectory());
            ImageIO.write(renderImage(component), "png", artifact);
        } catch (java.io.IOException e) {
            throw new AssertionError("Cannot write UI artifact", e);
        }
    }

    private static BufferedImage renderImage(JComponent component) {
        component.setSize(Math.max(420, component.getPreferredSize().width),
                Math.max(180, component.getPreferredSize().height));
        component.doLayout();
        BufferedImage image = new BufferedImage(component.getWidth(),
                component.getHeight(), BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        component.printAll(graphics);
        graphics.dispose();
        return image;
    }

    /** Counts contiguous horizontal slices containing the selected-occurrence color.
     * An outlined occurrence contributes one vertical band even though its rectangle
     * contains two horizontal edges and two vertical edges. */
    private static int countVerticalColorBands(BufferedImage image, int rgb) {
        int wanted = rgb & 0x00FFFFFF;
        int bands = 0;
        boolean inside = false;
        for (int y = 0; y < image.getHeight(); y++) {
            boolean rowContainsColor = false;
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0x00FFFFFF) == wanted) {
                    rowContainsColor = true;
                    break;
                }
            }
            if (rowContainsColor && !inside) bands++;
            inside = rowContainsColor;
        }
        return bands;
    }

    private static final String[] DISPLAY_ONLY = {
            objectview.field.ViewableContractFieldSet.DISPLAY_KEY};
    private static final String[] DISPLAY_AND_NOTE = {
            objectview.field.ViewableContractFieldSet.DISPLAY_KEY, "note"};

    private static objectview.viewconfig.ViewConfig viewOf(String... fields) {
        objectview.viewconfig.ViewConfig config =
                objectview.viewconfig.ViewConfig.of(Element.class);
        config.setAllFields(false);
        for (String field : fields) {
            config.addField(field, objectview.viewconfig.ViewConfig.leaf());
        }
        return config;
    }

    private static objectview.viewconfig.ViewConfig recursiveStepConfig(int depth) {
        objectview.viewconfig.ViewConfig config =
                objectview.viewconfig.ViewConfig.of(RecursiveStep.class);
        config.setAllFields(false);
        config.addField(objectview.field.ViewableContractFieldSet.DISPLAY_KEY,
                objectview.viewconfig.ViewConfig.leaf());
        config.addField("request", objectview.viewconfig.ViewConfig.leaf());
        if (depth > 0) config.addField("steps", recursiveStepConfig(depth - 1));
        return config;
    }

    /** Searches "resonant" — present ONLY in note — with note explicitly searchable
     *  and the given view config, and reports whether the instance was tinted. */
    private static boolean matches(
            RenderingMode mode, objectview.viewconfig.ViewConfig view) {
        Element item = new Element("alpha");
        item.note = "resonant";

        objectview.viewconfig.ViewConfig search = viewOf("note");
        SearchableView v = SearchableView.builder(List.of(item))
                .sample(item)
                .mode(mode)
                .collapsible(true)
                .configState(new SearchPanel.ConfigState(search, null, view))
                .build();
        materialize(v, item);
        v.search().runCoordinatedSearch("resonant");
        return host(v, item).isHighlighted();
    }

    private static SearchableView build(
            List<Element> items, Element sample, RenderingMode mode) {
        return SearchableView.builder(items)
                .sample(sample)
                .mode(mode)
                .collapsible(true)
                .build();
    }

    private static void materializeAll(SearchableView view, List<Element> items) {
        for (Element item : items) {
            assertNotNull(materialize(view, item),
                    "the view must be able to materialize " + item.getDisplayName());
        }
    }

    private static void layoutView(SearchableView view) {
        view.setSize(900, 700);
        layoutTree(view);
        view.refreshViewport();
        layoutTree(view);
    }

    private static void layoutTree(java.awt.Container container) {
        container.doLayout();
        for (java.awt.Component child : container.getComponents()) {
            if (child instanceof java.awt.Container nested) layoutTree(nested);
        }
    }

    private static Object containingRenderedValue(JComponent component) {
        for (java.awt.Component current = component; current != null;
             current = current.getParent()) {
            if (current instanceof JComponent jc) {
                Object value = jc.getClientProperty(
                        objectview.field.FieldProperties.FIELD_VALUE_PROPERTY);
                if (value instanceof Viewable) return value;
            }
        }
        return null;
    }

    private static void assertVisibleInEveryViewport(JComponent row) {
        assertNotNull(row, "navigation must retain the exact rendered hit row");
        int viewports = 0;
        for (java.awt.Component current = row.getParent(); current != null;
             current = current.getParent()) {
            if (!(current instanceof javax.swing.JViewport viewport)
                    || viewport.getView() == null) continue;
            viewports++;
            java.awt.Rectangle rowBounds = javax.swing.SwingUtilities.convertRectangle(
                    row.getParent(), row.getBounds(), viewport.getView());
            assertTrue(viewport.getViewRect().intersects(rowBounds),
                    "the selected hit must intersect every viewport containing it");
        }
        assertTrue(viewports >= 2,
                "the forcing case must cross both nested and outer virtual viewports: "
                        + ancestorTypes(row));
    }

    private static String ancestorTypes(java.awt.Component component) {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (java.awt.Component current = component; current != null;
             current = current.getParent()) names.add(current.getClass().getSimpleName());
        return String.join(" > ", names);
    }

    private static Object findVirtual(java.awt.Component root) {
        if (root instanceof objectview.virtual.VirtualizedCardList v) return v;
        if (root instanceof java.awt.Container c) {
            for (java.awt.Component child : c.getComponents()) {
                Object found = findVirtual(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean containsLineBorderColor(
            javax.swing.border.Border border, java.awt.Color color) {
        if (border instanceof javax.swing.border.LineBorder line) {
            return color.equals(line.getLineColor());
        }
        if (border instanceof javax.swing.border.CompoundBorder compound) {
            return containsLineBorderColor(compound.getOutsideBorder(), color)
                    || containsLineBorderColor(compound.getInsideBorder(), color);
        }
        return false;
    }

    private static JComponent findFieldComponent(
            java.awt.Component root, objectview.field.FieldPath path) {
        if (root instanceof JComponent component
                && path.equals(component.getClientProperty(
                objectview.field.FieldProperties.FIELD_PATH_PROPERTY))) {
            return component;
        }
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                JComponent found = findFieldComponent(child, path);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasLabelStartingWith(
            java.awt.Component root, String prefix) {
        if (root instanceof javax.swing.JLabel label
                && label.getText() != null
                && label.getText().startsWith(prefix)) return true;
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                if (hasLabelStartingWith(child, prefix)) return true;
            }
        }
        return false;
    }

    private static JComponent materialize(SearchableView view, Viewable item) {
        return view.mode() == RenderingMode.TABLE
                ? view.table().row(item)
                : view.cardList().getVirtualList().buildIfNeeded(item);
    }

    /** The rendered component for one instance, seen through the layout-neutral
     *  contract the search itself uses. */
    private static RenderedInstanceHost host(SearchableView view, Viewable item) {
        JComponent component = materialize(view, item);
        assertTrue(component instanceof RenderedInstanceHost,
                "a rendered instance must be a RenderedInstanceHost, was "
                        + component.getClass().getName());
        return (RenderedInstanceHost) component;
    }

    private static javax.swing.JButton nextHitButton(java.awt.Container panel) {
        for (java.awt.Component child : panel.getComponents()) {
            if (child instanceof javax.swing.JButton button
                    && ">".equals(button.getText())) {
                return button;
            }
            if (child instanceof java.awt.Container container) {
                javax.swing.JButton found = nextHitButton(container);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // Package-private: a PRIVATE nested class's fields are not reflectable, so a
    // field-level search would silently find nothing and prove nothing.
    /** A @Reference collection — the path a generated entity reference takes. */
    public static final class Referencing extends ViewableAdapter {
        private final String name;
        @objectview.annotations.Reference
        public final List<Detail> details = new java.util.ArrayList<>();

        public Referencing(String name) { this.name = name; }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    /** Loaded snapshots collapse unstamped entity references to display strings. */
    public static final class ScalarReferencing extends ViewableAdapter {
        private final String name;
        public final List<String> offices = new java.util.ArrayList<>();

        public ScalarReferencing(String name) { this.name = name; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    public static class Element extends ViewableAdapter {
        private final String name;
        public String note = "";
        public List<Detail> details = List.of();

        public Element(String name) {
            this.name = name;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    public static final class SubElement extends Element {
        public Detail subtypeDetail;
        public SubElement(String name) { super(name); }
    }

    public static final class Detail extends ViewableAdapter {
        private final String name;
        public String note;

        public Detail(String note) { this(note, note); }
        public Detail(String name, String note) {
            this.name = name;
            this.note = note;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    public static final class RecursiveStep extends ViewableAdapter {
        private final String name;
        public String request;
        @objectview.annotations.Inline
        public final List<RecursiveStep> steps = new ArrayList<>();

        RecursiveStep(String name) { this.name = name; }
        RecursiveStep with(RecursiveStep child) { steps.add(child); return this; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    public static final class ReferencingRecord extends ViewableAdapter {
        private final String name;
        public List<CustomNamed> laureates;
        ReferencingRecord(String name, CustomNamed laureate) {
            this.name = name;
            this.laureates = List.of(laureate);
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    public static final class CustomNamed extends ViewableAdapter {
        @objectview.annotations.DisplayField
        public String title;
        CustomNamed(String title) { this.title = title; }
        @Override public String getIdentifier() { return title; }
        @Override public String getDisplayName() { return title; }
    }

    private static final class TrackingVirtualContainer
            implements objectview.virtual.VirtualizedContainer {
        private Consumer<JComponent> listener;

        @Override public List<Viewable> items() { return List.of(); }
        @Override public Viewable topVisibleItem() { return null; }
        @Override public JComponent pinToTop(Viewable item) { return null; }
        @Override public JComponent navigateToTop(Viewable item) { return null; }
        @Override public void setItems(List<Viewable> orderedItems) {}
        @Override public void forEachMaterialized(
                BiConsumer<Viewable, JComponent> visitor) {}
        @Override public void setMaterializationListener(
                Consumer<JComponent> listener) {
            this.listener = listener;
        }
    }
}

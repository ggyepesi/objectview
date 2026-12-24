package objectview.render;

import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Reference;
import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;
import objectview.field.ViewableContractFieldSet;
import objectview.virtual.VirtualizedCardList;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;
import objectview.viewconfig.ViewConfigJsonIO;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.RepaintManager;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A field's value is shown if and only if the field is ticked in the ViewConfig.
 * An object field is a branch: it is shown (a collection with its "field (N)"
 * header) while something under it is ticked, and its own fields are shown exactly
 * when they are ticked; ticked alone it is not a View state and is dropped where the
 * config enters. DISPLAY is one
 * of those fields: ticking it paints the object's caption once and changes nothing else.
 *
 * <p>The fixture is History's shape — a ruler's plain list of office holdings,
 * each naming a position — and the list is deliberately not an annotated
 * reference: that is the shape that used to reach ValueRenderer's own member
 * chip, which painted every member's name with DISPLAY unticked.
 */
class RenderingFollowsTheViewConfigTest {

    @Test void fieldTabsRoundTripAndRevealTheRequestedFieldWithoutChangingItsTick() throws Exception {
        var config = ViewConfig.leaf();
        config.addField("title", ViewConfig.leaf());
        config.addField("evidence", ViewConfig.leaf());
        config.fieldTabs(List.of(
                new ViewConfig.Tab("Overview", List.of("title")),
                new ViewConfig.Tab("Details", List.of("evidence")),
                new ViewConfig.Tab("Unselected", List.of(ViewableContractFieldSet.DISPLAY_KEY))));
        var reopened = ViewConfigJsonIO.fromTree(ViewConfigJsonIO.toTree(config));
        assertEquals(config.fieldTabs(), reopened.fieldTabs());
        SwingUtilities.invokeAndWait(() -> {
            var value = new SourcedValue();
            var card = new Card(value, reopened, new RenderContext(List.of(value)), false);
            var tabs = fieldTabs(card);
            assertEquals(2, tabs.getTabCount());
            assertEquals("Overview", tabs.getTitleAt(tabs.getSelectedIndex()));
            assertTrue(paints(tabs.getSelectedComponent(), "ordinary text"));
            assertFalse(paints(card, "one source"));

            card.revealPath(FieldPath.of("evidence"));
            assertEquals("Details", tabs.getTitleAt(tabs.getSelectedIndex()));
            assertTrue(paints(tabs.getSelectedComponent(), "one source"));

            card.refresh();
            var refreshed = fieldTabs(card);
            assertEquals("Details", refreshed.getTitleAt(refreshed.getSelectedIndex()));
            assertTrue(paints(refreshed.getSelectedComponent(), "one source"));
            assertFalse(paints(card, "Source example"));
        });
    }

    private static JTabbedPane fieldTabs(Card card) {
        return Arrays.stream(card.getComponents()).filter(JTabbedPane.class::isInstance)
                .map(JTabbedPane.class::cast).findFirst().orElseThrow();
    }

    @Test void theSourceToggleUpdatesCardsAndTableColumnsWithoutChangingTheirTicks() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var value = new SourcedValue();
            var view = objectview.view.SearchableView.builder(List.of(value)).build();
            var context = view.renderContext();
            try {
                assertTrue(view.search().viewPaths().stream().anyMatch(path -> path.leaf().equals("evidence")));
                context.showSourceFields(false);
                assertFalse(view.search().viewPaths().stream().anyMatch(path -> path.leaf().equals("evidence")));
                assertTrue(view.search().viewPaths().stream().anyMatch(path -> path.leaf().equals("title")));
                assertFalse(context.executor().level(value, Card.literal(value, null, context))
                        .plan().body().stream().anyMatch(field -> field.name().equals("evidence")));
                context.showSourceFields(true);
                assertTrue(view.search().viewPaths().stream().anyMatch(path -> path.leaf().equals("evidence")));
                assertTrue(context.executor().level(value, Card.literal(value, null, context))
                        .plan().body().stream().anyMatch(field -> field.name().equals("evidence")));
            } finally {
                view.dispose();
            }
        });
    }

    @Test void theSourceToggleRefreshesTheSameDetachedCard() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var value = new SourcedValue();
            var view = objectview.view.SearchableView.builder(List.of(value)).build();
            try {
                var list = view.cardList().getVirtualList();
                var card = list.buildIfNeeded(value);
                var floating = new JPanel();
                list.openCardWindow(value, card, value.getDisplayName(), (owner, content, title, returned) -> {
                    floating.add(content);
                    return new VirtualizedCardList.CardWindow(new JPanel(), returned);
                });
                assertTrue(paints(floating, "one source"));
                view.renderContext().showSourceFields(false);
                assertFalse(paints(floating, "one source"));
                assertTrue(paints(floating, "ordinary text"));
                view.renderContext().showSourceFields(true);
                assertTrue(paints(floating, "one source"));
            } finally {
                view.dispose();
            }
        });
    }

    @Test void aDetachedCardKeepsItsIdentityAndRepaintsWhenSelectionChanges() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var value = new SourcedValue();
            var other = new Census();
            var view = objectview.view.SearchableView.builder(List.of(value, other))
                    .selectionListener(selected -> {}).build();
            var context = view.renderContext();
            var list = view.cardList().getVirtualList();
            var card = list.buildIfNeeded(value);
            var repaintManager = RepaintManager.currentManager(card);
            var detachedCardRepainted = new AtomicBoolean();
            try {
                context.select(value);
                list.openCardWindow(value, card, value.getDisplayName(), (owner, content, title, returned) -> {
                    new JPanel().add(content);
                    return new VirtualizedCardList.CardWindow(new JPanel(), returned);
                });
                assertSame(card, view.instanceComponent(value));
                assertTrue(context.isSelected(value));
                RepaintManager.setCurrentManager(new RepaintManager() {
                    @Override public void addDirtyRegion(JComponent component, int x, int y, int w, int h) {
                        if (component == card) detachedCardRepainted.set(true);
                        super.addDirtyRegion(component, x, y, w, h);
                    }
                });
                context.select(other);
                assertTrue(detachedCardRepainted.get());
                assertFalse(context.isSelected(value));
                assertSame(card, view.instanceComponent(value));
            } finally {
                RepaintManager.setCurrentManager(repaintManager);
                view.dispose();
            }
        });
    }

    private static final class SourcedValue extends objectview.ViewableAdapter {
        @objectview.annotations.Role(FieldRole.PROVENANCE) final String evidence = "one source";
        final String title = "ordinary text";
        @Override public String getIdentifier() { return "source-example"; }
        @Override public String getDisplayName() { return "Source example"; }
    }

    @Test void cardsAndTableCellsGroupDigitsInWholeNumbers() throws Exception {
        var country = new Census();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var card = new Card(country, ViewConfig.of(Census.class),
                    new RenderContext(List.of(country)), false);
            assertTrue(paints(card, "36,991,981"));
            var cell = ValueRenderer.leaf("Population", FieldPath.of("population"), country.population);
            assertTrue(paints(cell, "36,991,981"));
        });
    }

    private static final class Census extends ViewableAdapter {
        private final long population = 36_991_981L;
        @Override public String getIdentifier() { return "one"; }
        @Override public String getDisplayName() { return "Country"; }
    }

    private static final Ruler WIGMUND = new Ruler("Wigmund of Mercia", List.of(
            new Office("Wigmund's kingship",
                    new Seat("King of Mercia", "Mercia",
                            List.of(new Seat("monarch", "", List.of()))), "840"),
            new Office("Wigmund's crown",
                    new Seat("monarch", "England", List.of()), "839"),
            new Office("Wigmund's council seat",
                    new Seat("Councillor of Mercia", "Mercia", List.of()), "838")));

    /**
     * The complete object-collection selection matrix.  This deliberately uses the
     * History shape that exposed the bug: offices may also be top-level objects, but
     * expanding the selected offices collection must still project exactly its
     * selected member fields.  Each boolean has an independent visible consequence;
     * DISPLAY is never allowed to gate source or position.
     */
    @TestFactory Stream<DynamicTest> objectCollectionSelectionMatrix() {
        List<DynamicTest> cases = new ArrayList<>();
        for (boolean collectionSelected : List.of(false, true)) {
            for (boolean expanded : List.of(false, true)) {
                for (boolean memberDisplay : List.of(false, true)) {
                    for (boolean sourceSelected : List.of(false, true)) {
                        for (boolean positionSelected : List.of(false, true)) {
                            for (boolean membersTopLevel : List.of(false, true)) {
                            for (boolean membersOpened : List.of(false, true)) {
                                String name = "collection=" + collectionSelected
                                        + ", expanded=" + expanded
                                        + ", membersOpened=" + membersOpened
                                        + ", display=" + memberDisplay
                                        + ", source=" + sourceSelected
                                        + ", position=" + positionSelected
                                        + ", membersTopLevel=" + membersTopLevel;
                                cases.add(DynamicTest.dynamicTest(name, () -> {
                                    ViewConfig member = offices();
                                    if (memberDisplay) {
                                        member.addField(display(Office.class), ViewConfig.leaf());
                                    }
                                    if (sourceSelected) {
                                        member.addField("source", holderHouse());
                                    }
                                    if (positionSelected) {
                                        member.addField("position", seatCountry());
                                    }

                                    ViewConfig root = config(Ruler.class);
                                    root.addField(display(Ruler.class), ViewConfig.leaf());
                                    if (collectionSelected) root.addField("offices", member);

                                    RenderContext context = new RenderContext();
                                    context.addTopLevel(WIGMUND);
                                    if (membersTopLevel) {
                                        WIGMUND.offices.forEach(context::addTopLevel);
                                    }
                                    if (expanded) {
                                        context.setCollectionExpanded(WIGMUND.offices, true);
                                    }
                                    if (membersOpened) {
                                        WIGMUND.offices.forEach(o -> context.setExpanded(o, true));
                                    }

                                    Card card = render(root, context);
                                    // A collection with nothing ticked under it is no
                                    // View state: it is dropped, not shown as a count.
                                    boolean collectionShown = collectionSelected
                                            && (memberDisplay || sourceSelected
                                                    || positionSelected);
                                    // Opening the list is one level (#398): a captioned
                                    // member folds under its caption until it is opened;
                                    // one with no caption has nothing to fold under.
                                    boolean membersShown = collectionShown && expanded;
                                    boolean memberBodyVisible = membersShown
                                            && (!memberDisplay || membersOpened);

                                    assertEquals(collectionShown,
                                            hasFieldRow(card, "offices"), name);
                                    assertEquals(membersShown && memberDisplay,
                                            paints(card, "Wigmund's kingship"), name);
                                    assertEquals(memberBodyVisible && sourceSelected,
                                            hasFieldRow(card, "source"), name);
                                    assertEquals(memberBodyVisible && positionSelected,
                                            hasFieldRow(card, "position"), name);
                                    assertFalse(paints(card, "King of Mercia"),
                                            "position DISPLAY is unticked: " + name);
                                }));
                            }
                            }
                        }
                    }
                }
            }
        }
        return cases.stream();
    }

    /** Scalar references deliberately differ from collection members: once their
     * target has its own top-level card, the occurrence is only a navigation link. */
    @TestFactory Stream<DynamicTest> scalarReferenceSelectionMatrix() {
        List<DynamicTest> cases = new ArrayList<>();
        for (boolean targetTopLevel : List.of(false, true)) {
            for (boolean targetDisplay : List.of(false, true)) {
                for (boolean childSelected : List.of(false, true)) {
                for (boolean opened : List.of(false, true)) {
                    String name = "targetTopLevel=" + targetTopLevel
                            + ", display=" + targetDisplay
                            + ", child=" + childSelected
                            + ", opened=" + opened;
                    cases.add(DynamicTest.dynamicTest(name, () -> {
                        Crowned owner = new Crowned(WIGMUND);
                        ViewConfig nestedRuler = config(Ruler.class);
                        if (targetDisplay) {
                            nestedRuler.addField(
                                    display(Ruler.class), ViewConfig.leaf());
                        }
                        if (childSelected) {
                            nestedRuler.addField("offices", labelledOffices());
                        }
                        ViewConfig ownerConfig = config(Crowned.class);
                        ownerConfig.addField("ruler", nestedRuler);
                        RenderContext context = new RenderContext();
                        context.addTopLevel(owner);
                        if (targetTopLevel) context.addTopLevel(WIGMUND);
                        if (opened) context.setExpanded(WIGMUND, true);

                        Card card = new Card(owner, ownerConfig, context, false);

                        // A nested object folds under its caption or field name and
                        // shows its ticked fields once opened (#398).
                        assertEquals(childSelected && !targetTopLevel && opened,
                                hasFieldRow(card, "offices"), name);
                        ReferenceRow occurrence = findReference(card, WIGMUND);
                        // The reference itself is now a terminal configured value; its
                        // child projection only controls the caption/inline fallback.
                        assertEquals(targetTopLevel,
                                occurrence != null && occurrence.navigatesToTopLevel(), name);
                        assertEquals(targetDisplay,
                                paints(card, "Wigmund of Mercia"), name);
                    }));
                }
                }
            }
        }
        return cases.stream();
    }

    @Test void anObjectListWithNothingTickedUnderItIsNotShown() throws Exception {
        Card card = renderOpen(ruler(offices()));

        assertNull(find(card, CollectionHeader.class),
                "a count alone is not a View state; an older config ticking one is converted");
        assertFalse(hasFieldRow(card, "offices"));
        assertFalse(paints(card, "Wigmund's kingship"), "office DISPLAY is not ticked");
    }

    @Test void tickingTheMembersDisplayPaintsOneConfiguredCaption()
            throws Exception {
        ViewConfig offices = offices();
        offices.addField(display(Office.class), ViewConfig.leaf());

        Card card = renderOpen(ruler(offices));

        assertTrue(paints(card, "Wigmund's kingship"));
        assertTrue(hasTextField(card, FieldPath.of("offices", "label"),
                        "Wigmund's kingship"),
                "the caption carries the DISPLAY path and value");
        assertEquals(1, paintCount(card, "Wigmund's kingship"),
                "DISPLAY has one painted occurrence, not a caption plus a body row");
        assertFalse(paints(card, "All offices/Wigmund's kingship"),
                "a reference label is not the selected DISPLAY field value");
        assertFalse(paints(card, "King of Mercia"), "position is not ticked");
        assertFalse(paints(card, "840"), "startDate is not ticked");
    }

    /** Each owner on the path is one click (#398); once opened, a ticked nested field
     *  shows whether or not the owner's DISPLAY is ticked. */
    @Test void tickedNestedFieldsShowOnceTheirOwnerIsOpenedWhetherOrNotDisplayIsTicked()
            throws Exception {
        for (boolean officeDisplay : new boolean[] {false, true}) {
            ViewConfig seat = config(Seat.class);
            seat.addField(display(Seat.class), ViewConfig.leaf());
            seat.addField("country", ViewConfig.leaf());
            ViewConfig offices = offices();
            if (officeDisplay) offices.addField(display(Office.class), ViewConfig.leaf());
            offices.addField("position", seat);

            RenderContext context = new RenderContext(List.of(WIGMUND));
            context.setCollectionExpanded(WIGMUND.offices, true);
            WIGMUND.offices.forEach(office -> context.setExpanded(office, true));
            Card folded = render(ruler(offices), context);
            assertFalse(paints(folded, "Mercia"),
                    "the position folds under its caption, office DISPLAY ticked=" + officeDisplay);

            WIGMUND.offices.forEach(office -> context.setExpanded(office.position, true));
            Card card = render(ruler(offices), context);

            assertTrue(paints(card, "King of Mercia"),
                    "position's ticked DISPLAY, office DISPLAY ticked=" + officeDisplay);
            assertTrue(paints(card, "Mercia"),
                    "position's ticked country, office DISPLAY ticked=" + officeDisplay);
            assertEquals(officeDisplay, paints(card, "Wigmund's kingship"),
                    "the office caption follows exactly its own DISPLAY tick");
        }
    }

    @Test void selectedCollectionMembersAreBuiltOnlyAfterTheCollectionIsExpanded()
            throws Exception {
        ViewConfig seat = config(Seat.class);
        seat.addField(display(Seat.class), ViewConfig.leaf());
        ViewConfig offices = offices();
        offices.addField("position", seat);

        Card closed = render(ruler(offices));

        assertNotNull(find(closed, CollectionHeader.class));
        assertFalse(paints(closed, "King of Mercia"),
                "member fields are lazy behind the collection disclosure");
        assertTrue(paints(renderOpen(ruler(offices)), "King of Mercia"));
    }

    @Test void aTickedObjectWithNothingTickedUnderItIsNotShown() throws Exception {
        ViewConfig offices = labelledOffices();
        offices.addField("position", config(Seat.class));

        Card card = renderOpen(ruler(offices));

        assertTrue(paints(card, "Wigmund's kingship"), "its ticked sibling still shows");
        assertFalse(hasFieldRow(card, "position"),
                "a field-name caption alone is not a View state");
        assertFalse(paints(card, "King of Mercia"), "position DISPLAY is not ticked");
        assertFalse(paints(card, "Mercia"), "country is not ticked");
    }

    @Test void anUntickedMemberDisplayDoesNotDisableItsSelectedObjectFields()
            throws Exception {
        ViewConfig offices = offices();
        offices.addField("source", holderHouse());
        offices.addField("position", seatCountry());

        RenderContext context = new RenderContext();
        context.addTopLevel(WIGMUND);
        WIGMUND.offices.forEach(context::addTopLevel);
        context.setCollectionExpanded(WIGMUND.offices, true);
        Card card = render(ruler(offices), context);

        assertFalse(paints(card, "Wigmund's kingship"),
                "unticked office DISPLAY must not leak as a caption");
        assertTrue(hasFieldRow(card, "source"),
                "the office remains present and renders its selected source field");
        assertTrue(hasFieldRow(card, "position"),
                "the office remains present and renders its selected position field");
        assertFalse(paints(card, "King of Mercia"),
                "unticked position DISPLAY must not leak as a caption");
    }

    @Test void aReferenceCollectionMemberKeepsItsProjectionAndNavigatesToItsCard()
            throws Exception {
        Office office = WIGMUND.offices.get(0);
        ViewConfig offices = labelledOffices();
        offices.addField("startDate", ViewConfig.leaf());
        RenderContext context = new RenderContext(List.of(WIGMUND));
        WIGMUND.offices.forEach(context::addTopLevel);
        context.setCollectionExpanded(WIGMUND.offices, true);

        Card folded = render(ruler(offices), context);
        assertFalse(paints(folded, "840"),
                "the captioned member starts folded under its caption (#398)");

        context.setExpanded(office, true);
        Card card = render(ruler(offices), context);
        ReferenceRow member = findReference(card, office);

        assertNotNull(member);
        assertTrue(member.navigatesToTopLevel(),
                "a reference remains a reference when it occurs inside a collection");
        assertTrue(paints(card, "840"),
                "navigation must not replace the member's configured projection");
    }

    @Test void theSameNestedConfigRendersDisplayInPositionAndSuperclasses()
            throws Exception {
        Seat king = WIGMUND.offices.get(0).position;
        ViewConfig superclass = config(Seat.class);
        superclass.addField(display(Seat.class), ViewConfig.leaf());
        ViewConfig seat = config(Seat.class);
        seat.addField(display(Seat.class), ViewConfig.leaf());
        seat.addField("superClasses", superclass);
        ViewConfig offices = offices();
        offices.addField("position", seat);

        RenderContext context = new RenderContext(List.of(WIGMUND));
        context.setCollectionExpanded(WIGMUND.offices, true);
        context.setCollectionExpanded(king.superClasses, true);
        context.setExpanded(king, true);
        Card card = render(ruler(offices), context);

        assertTrue(hasTextField(card,
                FieldPath.of("offices", "position", "name"), "King of Mercia"));
        assertTrue(hasTextField(card,
                FieldPath.of("offices", "position", "superClasses", "name"),
                "monarch"));
    }

    @Test void aCaptionlessTopLevelTargetRemainsANavigableReference()
            throws Exception {
        Office office = WIGMUND.offices.get(0);
        ViewConfig offices = offices();
        offices.addField("source", holderHouse());
        RenderContext context = new RenderContext(List.of(WIGMUND));
        context.addTopLevel(office.source);
        context.setCollectionExpanded(WIGMUND.offices, true);

        Card card = render(ruler(offices), context);
        ReferenceRow source = findReference(card, office.source);

        assertNotNull(source);
        assertTrue(source.navigatesToTopLevel(),
                "caption selection must not control top-level navigation");
        assertTrue(source.matchesRenderedText(
                        List.of(ReferenceRow.NAVIGATION_LABEL), true),
                "the link names the action, not the unticked display");
        assertEquals(1, paintCount(card, "Wigmund of Mercia"),
                "the ruler's own title only; the source's unticked name is not painted");
    }

    @Test void aCaptionlessRepeatedObjectJumpsToItsVisibleCardAndBackRestoresTheScroll()
            throws Exception {
        Twin first = new Twin("first");
        Twin second = new Twin("second");
        first.other = second;
        second.other = first;
        ViewConfig back = config(Twin.class);
        back.addField("note", ViewConfig.leaf());
        ViewConfig middle = config(Twin.class);
        middle.addField("other", back);
        ViewConfig root = config(Twin.class);
        root.addField("other", middle);
        RenderContext context = new RenderContext();
        context.setExpanded(second, true);

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            Card card = new Card(first, root, context, false);
            var view = new JPanel(null);
            view.add(card);
            card.setBounds(0, 40, 350, 600);
            var viewport = new JViewport();
            viewport.setView(view);
            viewport.setExtentSize(new Dimension(350, 100));
            viewport.setViewSize(new Dimension(350, 800));
            viewport.setViewPosition(new Point(0, 220));

            ReferenceRow link = findReference(card, first);
            assertNotNull(link);
            assertTrue(link.matchesRenderedText(List.of("Already shown"), true));
            assertFalse(paints(card, "first"), "DISPLAY is unticked on every level");
            link.valueClickedAt(new Point(10, 10));
            assertEquals(40, viewport.getViewPosition().y);
            assertTrue(context.back());
            assertEquals(220, viewport.getViewPosition().y);
        });
    }

    @Test void aScalarTopLevelTargetIsOnlyANavigationLinkNotASecondInlineCard()
            throws Exception {
        Crowned owner = new Crowned(WIGMUND);
        ViewConfig nestedRuler = config(Ruler.class);
        nestedRuler.addField(display(Ruler.class), ViewConfig.leaf());
        nestedRuler.addField("offices", offices());
        ViewConfig ownerConfig = config(Crowned.class);
        ownerConfig.addField("ruler", nestedRuler);
        RenderContext context = new RenderContext(List.of(owner, WIGMUND));

        Card card = new Card(owner, ownerConfig, context, false);

        ReferenceRow link = findReference(card, WIGMUND);
        assertNotNull(link);
        assertTrue(link.navigatesToTopLevel());
        assertTrue(paints(card, "Wigmund of Mercia"));
        assertFalse(hasFieldRow(card, "offices"),
                "the scalar target's selected fields belong to its own top-level card");
    }

    @Test void aScalarReferenceHasOneCheckboxWhileItsCollectionOwnerKeepsNestedChoices()
            throws Exception {
        ViewConfig office = ViewConfig.of(Office.class);
        ViewConfig root = ruler(office);
        ViewConfig[] edited = new ViewConfig[1];

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            ViewConfigEditor editor = new ViewConfigEditor(root, WIGMUND);
            assertTrue(editor.uncheckFieldPath(FieldPath.of("offices", "label")));
            assertFalse(editor.uncheckFieldPath(
                    FieldPath.of("offices", "position", "name")));
            assertTrue(editor.uncheckFieldPath(FieldPath.of("offices", "position")));
            edited[0] = editor.getConfig();
        });

        ViewConfig result = edited[0].getFieldConfig("offices");
        assertNotNull(result);
        assertTrue(result.hasField("source"));
        assertFalse(result.hasField("position"));
        assertFalse(result.hasField("label"));
    }

    @Test void anEmptyTickedCollectionStillShowsItsZeroSize() throws Exception {
        Ruler nobody = new Ruler("Nobody", List.of());
        ViewConfig config = ruler(labelledOffices()).emptyFieldsVisible(true);
        config.addField("epithet", ViewConfig.leaf());

        Card card = new Card(nobody, config, new RenderContext(List.of(nobody)), false);

        CollectionHeader header = find(card, CollectionHeader.class);
        assertNotNull(header);
        assertEquals("0 items", header.getToolTipText());
        assertTrue(hasFieldRow(card, "offices"));
        assertFalse(hasFieldRow(card, "epithet"));
    }

    @Test void anEmptyTickedCollectionRemainsContentBehindAReferenceCaption()
            throws Exception {
        Ruler nobody = new Ruler("Nobody", List.of());
        Crowned owner = new Crowned(nobody);
        ViewConfig ruler = config(Ruler.class);
        ruler.addField(display(Ruler.class), ViewConfig.leaf());
        ruler.addField("offices", labelledOffices());
        ViewConfig ownerConfig = config(Crowned.class).emptyFieldsVisible(true);
        ownerConfig.addField("ruler", ruler);

        RenderContext context = new RenderContext(List.of(owner));
        context.setExpanded(nobody, true);
        Card card = new Card(owner, ownerConfig, context, false);

        CollectionHeader header = find(card, CollectionHeader.class);
        assertNotNull(header, "the opened reference body contains the selected empty list");
        assertEquals("0 items", header.getToolTipText());
    }

    @Test void displayComesFromTheAuthoritativeSchemaFieldNotFromANameFallback()
            throws Exception {
        Unannotated child = new Unannotated("Schema title", "Fallback title");
        Owner owner = new Owner(child);
        FieldSchema childSchema = () -> List.of(FieldRef.described(
                "title", "Title", FieldRole.DISPLAY,
                FieldKind.TEXT, FieldKind.TEXT, "String",
                false, false, null, false, false,
                false, false, "", false));
        RenderContext context = new RenderContext(List.of(owner));
        context.setFieldSchemaResolver(value -> value == child ? childSchema : null);
        ViewConfig childConfig = config(Unannotated.class);
        childConfig.addField("title", ViewConfig.leaf());
        ViewConfig ownerConfig = config(Owner.class);
        ownerConfig.addField("child", childConfig);

        Card card = new Card(owner, ownerConfig, context, false);

        assertTrue(paints(card, "Schema title"));
        assertFalse(paints(card, "Fallback title"));
    }

    // --- configs ---

    private static ViewConfig config(Class<? extends objectview.Viewable> cls) {
        ViewConfig config = ViewConfig.leaf();
        config.setCls(cls);
        return config;
    }

    private static ViewConfig offices() {
        return config(Office.class);
    }

    /** Offices with their DISPLAY ticked: a collection with something under it. */
    private static ViewConfig labelledOffices() {
        ViewConfig offices = offices();
        offices.addField(display(Office.class), ViewConfig.leaf());
        return offices;
    }

    /** A source with a non-DISPLAY field ticked, so it is shown without its caption. */
    private static ViewConfig holderHouse() {
        ViewConfig holder = config(Holder.class);
        holder.addField("house", ViewConfig.leaf());
        return holder;
    }

    /** A position with a non-DISPLAY field ticked, so it is shown without its caption. */
    private static ViewConfig seatCountry() {
        ViewConfig seat = config(Seat.class);
        seat.addField("country", ViewConfig.leaf());
        return seat;
    }

    private static ViewConfig ruler(ViewConfig offices) {
        ViewConfig config = config(Ruler.class);
        config.addField(display(Ruler.class), ViewConfig.leaf());
        config.addField("offices", offices);
        return config;
    }

    private static String display(Class<? extends objectview.Viewable> cls) {
        return ViewableContractFieldSet.displayKey(cls);
    }

    // --- rendering ---

    private static Card render(ViewConfig config) throws Exception {
        return render(config, new RenderContext(List.of(WIGMUND)));
    }

    private static Card renderOpen(ViewConfig config) throws Exception {
        RenderContext context = new RenderContext(List.of(WIGMUND));
        context.setCollectionExpanded(WIGMUND.offices, true);
        return render(config, context);
    }

    private static Card render(ViewConfig config, RenderContext context) throws Exception {
        Card[] card = new Card[1];
        javax.swing.SwingUtilities.invokeAndWait(
                () -> card[0] = new Card(WIGMUND, config, context, false));
        return card[0];
    }

    private static boolean paints(Component root, String text) {
        if (root instanceof TextRow row && row.matchesRenderedText(List.of(text), true)) {
            return true;
        }
        if (root instanceof TextBlock block && blockPaints(block, text)) {
            return true;
        }
        if (root instanceof javax.swing.JLabel label && text.equals(label.getText())) {
            return true;
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                if (paints(child, text)) return true;
            }
        }
        return false;
    }

    private static int paintCount(Component root, String text) {
        int count = 0;
        if (root instanceof TextRow row && row.matchesRenderedText(List.of(text), true)) count++;
        if (root instanceof TextBlock block && blockPaints(block, text)) count++;
        if (root instanceof javax.swing.JLabel label && text.equals(label.getText())) count++;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                count += paintCount(child, text);
            }
        }
        return count;
    }

    @SuppressWarnings("unchecked")
    private static boolean blockPaints(TextBlock block, String text) {
        try {
            java.lang.reflect.Field rows = TextBlock.class.getDeclaredField("rows");
            rows.setAccessible(true);
            for (TextBlock.Row row : (List<TextBlock.Row>) rows.get(block)) {
                if (row.lines().contains(text)) return true;
            }
            return false;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean hasFieldRow(Component root, String fieldName) {
        if (root instanceof javax.swing.JComponent component
                && fieldName.equals(component.getClientProperty(
                        objectview.field.FieldProperties.FIELD_NAME_PROPERTY))) {
            return true;
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                if (hasFieldRow(child, fieldName)) return true;
            }
        }
        return false;
    }

    private static boolean hasTextField(
            Component root, FieldPath path, String value) {
        if (root instanceof TextBlock block
                && block.hasMatchingRow(path, List.of(value))) return true;
        if (root instanceof TextRow row
                && row.represents(path)
                && row.matchesRenderedText(List.of(value), true)) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                if (hasTextField(child, path, value)) return true;
            }
        }
        return false;
    }

    private static ReferenceRow findReference(Component root, objectview.Viewable target) {
        if (root instanceof ReferenceRow row && row.target() == target) return row;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                ReferenceRow found = findReference(child, target);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static <T extends Component> T find(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T found = find(child, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    // --- fixture ---

    private static final class Ruler extends ViewableAdapter {
        @DisplayField private final String name;
        @Reference
        private final List<Office> offices;
        private String epithet;

        private Ruler(String name, List<Office> offices) {
            this.name = name;
            this.offices = offices;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Office extends ViewableAdapter {
        @DisplayField private final String label;
        @Reference private final Holder source;
        @Reference
        private final Seat position;
        private final String startDate;

        private Office(String label, Seat position, String startDate) {
            this.label = label;
            this.source = new Holder("Wigmund of Mercia");
            this.position = position;
            this.startDate = startDate;
        }

        @Override public String getIdentifier() { return label; }
        @Override public String getDisplayName() { return label; }
        @Override public String getReferenceLabel() { return "All offices/" + label; }
    }

    private static final class Seat extends ViewableAdapter {
        @DisplayField private final String name;
        private final String country;
        @Reference private final List<Seat> superClasses;

        private Seat(String name, String country, List<Seat> superClasses) {
            this.name = name;
            this.country = country;
            this.superClasses = superClasses;
        }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Holder extends ViewableAdapter {
        @DisplayField private final String name;
        private final String house = "Iclingas";

        private Holder(String name) { this.name = name; }

        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Owner extends ViewableAdapter {
        private final Unannotated child;
        private Owner(Unannotated child) { this.child = child; }
        @Override public String getIdentifier() { return "owner"; }
        @Override public String getDisplayName() { return "Owner"; }
    }

    private static final class Crowned extends ViewableAdapter {
        private final Ruler ruler;
        private Crowned(Ruler ruler) { this.ruler = ruler; }
        @Override public String getIdentifier() { return "crowned"; }
        @Override public String getDisplayName() { return "Crowned"; }
    }

    private static final class Twin extends ViewableAdapter {
        @DisplayField private final String name;
        @SuppressWarnings("unused") private final String note = "a note";
        @objectview.annotations.Inline private Twin other;
        private Twin(String name) { this.name = name; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Unannotated extends ViewableAdapter {
        private final String title;
        private final String fallback;
        private Unannotated(String title, String fallback) {
            this.title = title;
            this.fallback = fallback;
        }
        @Override public String getIdentifier() { return title; }
        @Override public String getDisplayName() { return fallback; }
    }
}

package objectview.render;

import objectview.utils.swing.GridBagUtils;
import objectview.media.ImagePane;
import objectview.Viewable;
import objectview.text.TextSelectable;
import objectview.text.TextSelectionManager;
import objectview.virtual.VirtualizedCardList;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.FieldTypeSource;

import javax.swing.*;
import java.awt.*;
import java.util.*;
import java.util.List;

public class CardListView {
    private JFrame frame = null;

    private final List<Viewable> viewables = new ArrayList<>();
    private final List<RawImageEntry> rawImageEntries = new ArrayList<>();

    private final List<JPanel> cards = new ArrayList<>();
    private final Map<String, JPanel> cardsByName = new TreeMap<>();

    private JScrollPane cardsScrollPane;
    private VirtualizedCardList virtualList;

    // Shared across the initial render and any live additions so cards
    // resolve cross-references and class configs consistently.
    private RenderContext context;
    private java.util.function.Function<Viewable, ViewConfig> cardConfigResolver;
    private RenderContext registeredContext;
    private java.util.function.Function<Object, JComponent> topLevelResolver;
    private java.util.function.Consumer<Viewable> cardToggleHandler;
    private java.util.function.Consumer<Viewable> cardResizeHandler;
    private final List<CardListener> windowSearchListeners = new ArrayList<>();

    // Column count and trailing glue filler, remembered so a live add can
    // place the next card.
    private int columns = 1;

    private final List<CardListener> targetListeners =
            new ArrayList<>();

    // Optional externally-supplied context, shared with other views so a
    // reference click can navigate to a card in a sibling view.
    private RenderContext sharedContext;
    private boolean inPlaceNavigation;
    private boolean linkedProjection;
    private String declaredRootType;

    public void setDeclaredRootType(String type) { declaredRootType = type; }
    private Viewable fieldConfigurationSample;
    private FieldTypeSource fieldTypes;

    public CardListView() {
    }

    /**
     * Shares an external render context across views. All views using the
     * same context can resolve references to each other's cards. The owner
     * must pre-register every object (via {@link RenderContext}) so
     * cross-references render as chips rather than embedded cards.
     */
    public void setRenderContext(RenderContext context) {
        this.sharedContext = context;
    }

    /**
     * When true, single-clicking a reference whose target is a card in this
     * (or a shared) context navigates to it instead of opening a frame.
     */
    public void setInPlaceNavigation(boolean inPlaceNavigation) {
        this.inPlaceNavigation = inPlaceNavigation;
    }

    /** These cards link to top-level instances owned by another section. */
    public void setLinkedProjection(boolean linkedProjection) {
        this.linkedProjection = linkedProjection;
    }

    /** Authoritative fields for the window's Search/Sort/View configuration. */
    public void setFieldConfiguration(
            Viewable sample, FieldTypeSource fieldTypes) {
        this.fieldConfigurationSample = sample;
        this.fieldTypes = fieldTypes;
    }

    /**
     * Registers a listener notified when cards are added live (after the
     * frame is showing). {@link #createFrame} registers the internal
     * search panel automatically.
     */
    public void addTargetListener(CardListener listener) {
        if (listener != null && !targetListeners.contains(listener)) {
            targetListeners.add(listener);
        }
    }

    public void removeTargetListener(CardListener listener) {
        targetListeners.remove(listener);
    }

    public Map<String, JPanel> getCardsByName() {
        return cardsByName;
    }

    public void addViewable(Viewable viewable) {
        addViewable(viewable, true, true);
    }

    public void addViewable(Viewable viewable,
                            boolean addTitle,
                            boolean addListeners) {
        if (viewable != null) {
            viewables.add(viewable);
        }
    }

    public void addImagePane(String title, ImagePane imagePane) {
        if (imagePane != null) {
            rawImageEntries.add(new RawImageEntry(title, imagePane));
        }
    }

    public void createCardsPanel(int numColumns) {
        if (virtualList != null) virtualList.closeCardWindows();
        detachContextRegistrations();
        cards.clear();
        cardsByName.clear();
        columns = Math.max(1, numColumns);

        // Raw image entries (the enlarged-image view) are not Viewables, so they
        // can't go through the virtualized card list — give them their own panel.
        // Only ImagePane.showImageView uses this path, always without viewables.
        if (showsRawImages()) {
            createRawImagePanel();
            return;
        }

        context = resolveContext();
        // Register every viewable as top-level up front, so a reference chip
        // navigates (isTopLevel is data-based, not panel-based) even to a card
        // that hasn't been built yet; the resolver builds it on demand.
        if (!linkedProjection) context.addTopLevels(viewables);

        // Virtualized: only the cards in (or near) the viewport are built. Scroll,
        // sort and re-layout are O(visible), not O(N), so it stays fast at tens of
        // thousands of cards.
        virtualList = new VirtualizedCardList(this::buildVirtualCard);
        virtualList.setCardConfigConsumer(resolver -> {
            cardConfigResolver = resolver;
            virtualList.forEachDetachedCard((q, component) -> {
                if (component instanceof Card card) card.refreshWithConfig(cardConfiguration(q));
            });
        });
        // A card virtualized out and rebuilt on scroll-back is fresh — tell listeners
        // (the search panel) so they can re-apply a lost highlight.
        virtualList.setOnCardBuilt(card -> {
            if (card instanceof Card qp) {
                for (CardListener listener : targetListeners) {
                    listener.cardMaterialized(qp);
                }
            }
        });
        attachContextRegistrations();
        // Navigating to a card (e.g. a search hit) reveals it: a collapsed target
        // expands so a hit on a hidden field becomes visible. State lives in the
        // context, so it stays expanded on scroll-away-and-back.
        virtualList.setNavigateRevealHandler(q -> {
            ViewConfig config = cardConfigResolver == null ? null : cardConfigResolver.apply(q);
            if (!context.isCardOpen(q, config)) {
                context.setExpanded(q, true);
                virtualList.invalidateCard(q);
            }
        });

        cardsScrollPane = new JScrollPane();
        cardsScrollPane.setDoubleBuffered(true);
        cardsScrollPane.getVerticalScrollBar().setUnitIncrement(20);
        RepaintManager.currentManager(cardsScrollPane)
                .setDoubleBufferingEnabled(true);

        virtualList.install(cardsScrollPane);
        virtualList.setItems(new ArrayList<>(viewables));
    }

    /**
     * Gives up this view's registrations on the shared render context, and the
     * listeners its window's search bar installed. Safe to call more than once, and
     * called for you when the window is closed; a view shown again re-registers.
     */
    public void dispose() {
        if (virtualList != null) virtualList.closeCardWindows();
        detachContextRegistrations();
        for (CardListener listener : windowSearchListeners) {
            removeTargetListener(listener);
        }
        windowSearchListeners.clear();
    }

    /**
     * Registers this section with the shared context: ONE resolver per section, so a
     * reference to a card in ANY section resolves, and one toggle handler that rebuilds
     * the single card that changed. The list and context are captured, not read from
     * the fields, because these exact instances are what gets detached later.
     */
    private void attachContextRegistrations() {
        if (context == null || virtualList == null) return;
        detachContextRegistrations();
        VirtualizedCardList list = virtualList;
        RenderContext renderContext = context;
        if (!linkedProjection) {
            topLevelResolver = o -> {
                if (!(o instanceof Viewable q)) return null;
                var detached = list.detachedCard(q);
                return detached == null ? list.buildIfNeeded(q) : detached;
            };
            renderContext.addTopLevelResolver(topLevelResolver);
        }
        // Collapsible cards toggle by rebuilding the one card fresh (factory-driven),
        // so it re-measures at its new size instead of growing in place.
        cardToggleHandler = q -> {
            if (list.detachedCard(q) instanceof Card card) {
                card.refresh();
                return;
            }
            list.invalidateCard(q);
            // On EXPAND, scroll the now-taller card fully into view. Deferred past the
            // invalidate's relayout so the content height (and the viewport's view
            // size) has grown first — otherwise the LAST card's expanded body extends
            // past the old bottom and the scroll can't reach it until something else
            // relayouts (e.g. a new entry). Collapse needs no reveal.
            if (renderContext.collapsibleCards()
                    && renderContext.isCardExpanded(q)) {
                SwingUtilities.invokeLater(() -> list.ensureVisible(q));
            }
        };
        renderContext.addCardToggleHandler(cardToggleHandler);
        cardResizeHandler = list::remeasureCard;
        renderContext.addCardResizeHandler(cardResizeHandler);
        registeredContext = renderContext;
    }

    private void detachContextRegistrations() {
        if (registeredContext == null) return;
        registeredContext.removeTopLevelResolver(topLevelResolver);
        registeredContext.removeCardToggleHandler(cardToggleHandler);
        registeredContext.removeCardResizeHandler(cardResizeHandler);
        registeredContext = null;
        topLevelResolver = null;
        cardToggleHandler = null;
        cardResizeHandler = null;
    }

    // The enlarged-image view: one holder per raw ImagePane, filling the frame
    // (no virtualization — there is only ever a handful, usually one).
    private void createRawImagePanel() {
        JPanel panel = new JPanel(new GridBagLayout());

        int row = 0;
        for (RawImageEntry entry : rawImageEntries) {
            JPanel holder = new JPanel(new GridBagLayout());
            holder.add(entry.imagePane,
                    GridBagUtils.weighted(
                            0, 0,
                            1.0, 1.0,
                            GridBagConstraints.CENTER,
                            GridBagConstraints.BOTH));
            cards.add(holder);
            if (entry.title != null) {
                cardsByName.putIfAbsent(entry.title, holder);
            }
            panel.add(holder,
                    GridBagUtils.weighted(
                            0, row++,
                            1.0, 1.0,
                            GridBagConstraints.CENTER,
                            GridBagConstraints.BOTH));
        }

        cardsScrollPane = new JScrollPane(panel);
        cardsScrollPane.getVerticalScrollBar().setUnitIncrement(20);
    }

    // Card factory for the virtualized list: build the card, register it, and
    // index it by name for getCardsByName.
    private javax.swing.JComponent buildVirtualCard(Viewable q) {
        Card panel = buildCard(q);
        String name = q.getName();
        if (name != null && !name.isEmpty()) {
            cardsByName.putIfAbsent(name, panel);
        }
        return panel;
    }

    public VirtualizedCardList getVirtualList() {
        return virtualList;
    }

    /** Re-render every currently-built card in place, so a change to shared
     *  render state (e.g. a {@link RenderContext} disclosure choice) shows
     *  immediately. Cards not yet built pick the state up when built on scroll. */
    public void refreshBuiltCards() {
        if (virtualList == null) {
            return;
        }
        for (Viewable v : viewables) {
            javax.swing.JComponent c = virtualList.builtCard(v);
            if (c instanceof Card card) {
                card.refresh();
            }
        }
    }

    private ViewConfig cardConfiguration(Viewable q) {
        ViewConfig cfg;
        ViewConfig configured = cardConfigResolver == null
                ? null : cardConfigResolver.apply(q);
        if (configured == null) {
            cfg = ViewConfig.of(q.getClass())
                    .setAddListener(true)
                    .setThumb(true);
        } else {
            cfg = configured.copy();
            if (cfg.getCls() == null) {
                cfg.setCls(q.getClass());
            }
        }

        return cfg;
    }

    private Card buildCard(Viewable q) {
        var cfg = cardConfiguration(q);
        Card panel = Card.inSection(q, cfg, context, declaredRootType, linkedProjection);
        if (!linkedProjection) context.registerTopLevel(q, panel);

        tuneCardSize(panel);

        return panel;
    }

    /**
     * Adds a card after the frame is already showing: builds it, drops it
     * into the next grid slot, and notifies target listeners (the search
     * panel) so it stays searchable. Call on the EDT.
     *
     * Falls back to a deferred add if the cards panel hasn't been built
     * yet, in which case the card appears on the first render.
     */
    public void addViewableLive(Viewable q) {
        if (q == null) {
            return;
        }

        viewables.add(q);

        if (virtualList == null) {
            return;
        }

        if (context == null) {
            context = resolveContext();
        }
        if (!linkedProjection) context.addTopLevel(q);

        virtualList.appendItem(q);

        // The card may not have been built yet (off-screen); notify with it if it
        // was, so the search panel can index it. A data-centric listener re-reads
        // the item list anyway.
        Card panel = virtualList.builtCard(q) instanceof Card p
                ? p : null;
        for (CardListener listener : targetListeners) {
            listener.cardsAdded(panel != null ? List.of(panel) : List.of());
        }
    }

    /** Removes cards locally without rebuilding the remaining virtualized list. */
    public void removeViewablesLive(java.util.Collection<? extends Viewable> values) {
        if (values == null || values.isEmpty() || virtualList == null) return;
        // One pass over the card list, not one per removed value. Identity is the
        // membership test everywhere in this path, so the set is an identity set.
        java.util.Set<Viewable> wanted = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        for (Viewable value : values) if (value != null) wanted.add(value);
        java.util.List<Viewable> removed = new java.util.ArrayList<>();
        for (java.util.Iterator<Viewable> it = viewables.iterator(); it.hasNext(); ) {
            Viewable value = it.next();
            if (wanted.contains(value)) {
                removed.add(value);
                it.remove();
            }
        }
        if (removed.isEmpty()) return;
        virtualList.removeItems(removed);
        for (CardListener listener : targetListeners) listener.viewablesRemoved(removed);
    }

    /**
     * Re-renders the card backing {@code q} in place after its fields
     * changed, and notifies target listeners (the search panel) so they
     * re-index / re-sort it. No-op if {@code q} has no card yet. Call on
     * the EDT.
     */
    public void refreshViewable(Viewable q) {
        if (q == null || virtualList == null) {
            return;
        }

        Card card = findCard(q);

        if (card == null) {
            return;   // not on screen — it rebuilds fresh when scrolled into view
        }

        if (ownsActiveSelection(card)) {
            // The user is mid-drag selecting text INSIDE this card (e.g. copying a
            // line from a running query-log entry). refresh() rebuilds the card's
            // components and would wipe that selection. Skip the redraw — the data
            // is unchanged visually anyway, and the card re-renders on its next
            // update once the selection is released.
            return;
        }

        card.refresh();

        virtualList.revalidate();
        virtualList.repaint();

        for (CardListener listener : targetListeners) {
            listener.cardsUpdated(List.of(card));
        }
    }

    /** Refreshes only mutable inline collection titles, preserving card contents. */
    public void refreshInlineCollectionCounts(Viewable q) {
        if (q == null || virtualList == null) return;
        Card card = findCard(q);
        if (card != null) card.refreshInlineCollectionCounts();
    }

    /** Appends/replaces only changed members of an inline collection tree. */
    public void updateNestedViewables(
            Viewable root, java.util.Collection<? extends Viewable> changed) {
        if (root == null || changed == null || changed.isEmpty()
                || virtualList == null) return;
        Card card = findCard(root);
        if (card == null) return;
        card.updateInlineCollections(changed);
        virtualList.revalidate();
        virtualList.repaint();
    }

    /**
     * Refreshes {@code q}'s card if it already has one, otherwise adds it
     * live. Convenient for incremental feeds (e.g. a query log) that don't
     * track whether a given item has been rendered yet. Call on the EDT.
     */
    public void upsertViewable(Viewable q) {
        if (q == null || virtualList == null) {
            return;
        }

        boolean known = false;
        for (Viewable item : virtualList.items()) {
            if (item == q) {
                known = true;
                break;
            }
        }
        if (known) {
            refreshViewable(q);
        } else {
            addViewableLive(q);
        }
    }

    private RenderContext resolveContext() {
        RenderContext c = sharedContext != null ? sharedContext : new RenderContext();
        if (!linkedProjection) c.addTopLevels(viewables);

        if (inPlaceNavigation) {
            c.setInPlaceNavigation(true);
        }

        return c;
    }

    private Card findCard(Viewable q) {
        return virtualList != null && virtualList.builtCard(q) instanceof Card qp
                ? qp : null;
    }

    // True when the live (non-empty) text selection lives inside this card, so a
    // refresh would destroy the user's in-progress copy selection.
    private static boolean ownsActiveSelection(Component card) {
        if (card == null || !TextSelectionManager.hasActiveSelection()) {
            return false;
        }
        TextSelectable selectable = TextSelectionManager.current();
        return selectable instanceof Component c
                && SwingUtilities.isDescendingFrom(c, card);
    }

    public javax.swing.JComponent getCardsPanel() {
        return virtualList;
    }

    public JScrollPane getCardsScrollPane() {
        return cardsScrollPane;
    }

    public RenderContext getRenderContext() {
        return context;
    }

    private void createCardsBad() {
        RenderContext context =
                new RenderContext(viewables);

        for (Viewable q : viewables) {
            if (q == null) {
                continue;
            }

            ViewConfig cfg = ViewConfig.of(q.getClass())
                    .setAddListener(true)
                    .setThumb(true);

            Card panel =
                    new Card(q, cfg, context, false);

            context.registerTopLevel(q, panel);

            tuneCardSize(panel);

            cards.add(panel);

            String name = q.getName();

            if (name != null && !name.isEmpty()) {
                cardsByName.putIfAbsent(name, panel);
            }
        }

        // raw image entries unchanged
    }

    private void tuneCardSize(JPanel panel) {
        if (!containsImagePane(panel)) {
            return;
        }

        // A live card can be expanded in place (reference chips), so it must
        // keep growing past its initial size. Enforce the minimum footprint as
        // a floor that still lets the natural preferred size win, rather than
        // freezing it with setPreferredSize.
        if (panel instanceof Card card) {
            card.setCardSizeFloor(new Dimension(260, 260));
            return;
        }

        // Static holders (raw image entries) never change, so a frozen size
        // is fine.
        Dimension pref = panel.getPreferredSize();
        panel.setPreferredSize(new Dimension(
                Math.max(pref.width, 260), Math.max(pref.height, 260)));
        panel.setMinimumSize(new Dimension(220, 220));
    }

    private boolean containsImagePane(Component c) {
        if (c instanceof ImagePane) {
            return true;
        }

        if (c instanceof Container container) {
            for (Component child : container.getComponents()) {
                if (containsImagePane(child)) {
                    return true;
                }
            }
        }

        return false;
    }

    public void createFrame(String title, int numColumns) {
        if (virtualList == null) {
            createCardsPanel(numColumns);
        }
        frame = new JFrame();
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        // Closing the window ends this section's part in the shared context. Without
        // this the resolver and toggle handler stay registered for the rest of the
        // session, answering for a virtual list nobody can see — and only a later
        // rebuild, which may never come, would have detached them.
        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) {
                dispose();
            }
        });
        frame.setLayout(new BorderLayout(6, 6));
        frame.setResizable(true);
        layOutContent(title);
        if (showsRawImages()) {
            frame.pack();
            GraphicsConfiguration screen = frame.getGraphicsConfiguration();
            Rectangle bounds = screen.getBounds();
            Insets reserved = frame.getToolkit().getScreenInsets(screen);
            frame.setSize(Math.min(frame.getWidth(), bounds.width - reserved.left - reserved.right),
                    Math.min(frame.getHeight(), bounds.height - reserved.top - reserved.bottom));
        } else {
            frame.setSize(1200, 700);
        }
        frame.setLocationRelativeTo(null);
    }

    /**
     * (Re)binds the window to what this view currently holds. Rebuilding the cards
     * makes a NEW scroll pane, and the row count belongs in the title, so a window
     * kept open across runs has to be re-laid-out rather than merely re-shown —
     * otherwise it goes on displaying the run it was first opened for.
     */
    private void layOutContent(String title) {
        if (frame == null) return;
        frame.setTitle(windowTitle(title));
        frame.getContentPane().removeAll();
        for (CardListener listener : windowSearchListeners) {
            removeTargetListener(listener);
        }
        windowSearchListeners.clear();

        if (!viewables.isEmpty()) {
            CardSearchBarFactory factory = CardSearchBarFactory.active();
            int listenerCount = targetListeners.size();
            JComponent searchBar = factory == null
                    ? null
                    : factory.createSearchBar(
                            this, viewables.get(0).getClass(),
                            fieldConfigurationSample, fieldTypes);
            // The factory owns how its bar is wired. Remember every listener it
            // registered rather than assuming the returned component is itself the
            // listener; a decorated/wrapped search bar remains just as detachable.
            if (targetListeners.size() > listenerCount) {
                windowSearchListeners.addAll(new ArrayList<>(
                        targetListeners.subList(listenerCount, targetListeners.size())));
            }
            if (searchBar != null) {
                frame.add(searchBar, BorderLayout.NORTH);
            }
        }

        frame.add(cardsScrollPane, BorderLayout.CENTER);
        frame.revalidate();
        frame.repaint();
    }

    String windowTitle(String title) {
        int size = showsRawImages() ? rawImageEntries.size() : viewables.size();
        return size == 1 ? title : title + ", " + size;
    }

    private boolean showsRawImages() {
        return viewables.isEmpty() && !rawImageEntries.isEmpty();
    }

    /** Replaces the rows this view shows. A view retained so its window can be reused
     *  must be able to show the current data instead of accumulating every run's. */
    public void setViewables(java.util.Collection<? extends Viewable> rows) {
        viewables.clear();
        if (rows != null) viewables.addAll(rows);
    }

    public void show() {
        if (frame == null) return;
        // Closing the window detached this section; showing it again restores it,
        // whether or not the caller rebuilt the cards in between.
        if (registeredContext == null) attachContextRegistrations();
        // Restoring a minimized window, raising a hidden one and surviving activation
        // still leaving a window that is closing are one policy, owned in one place.
        objectview.utils.swing.SwingWindowActivation.showAndFocus(frame);
    }

    public void show(String title) {
        show(title, 1);
    }

    /** Shows these rows in this view's own window, reused across calls. */
    public void show(String title, int numColumns) {
        if (frame == null) {
            createFrame(title, numColumns);
        } else {
            layOutContent(title);
        }

        show();
    }

    private record RawImageEntry(String title,
                                 ImagePane imagePane) {
    }
}

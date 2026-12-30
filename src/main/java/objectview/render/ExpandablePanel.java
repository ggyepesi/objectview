package objectview.render;

import objectview.utils.swing.GridBagUtils;

import javax.swing.*;
import java.awt.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class ExpandablePanel extends JPanel {

    private final Supplier<JComponent> collapsedHeaderSupplier;
    private final Supplier<JComponent> expandedHeaderSupplier;
    private final Supplier<JComponent> bodySupplier;
    private final boolean bodyFillsHeight;

    private boolean expanded;
    private JComponent header;
    private JComponent body;
    private Consumer<Boolean> expansionListener = ignored -> { };

    public ExpandablePanel(
            boolean initiallyExpanded,
            Supplier<JComponent> collapsedHeaderSupplier,
            Supplier<JComponent> expandedHeaderSupplier,
            Supplier<JComponent> bodySupplier) {
        this(initiallyExpanded, collapsedHeaderSupplier, expandedHeaderSupplier, bodySupplier, false);
    }

    public ExpandablePanel(
            boolean initiallyExpanded,
            Supplier<JComponent> collapsedHeaderSupplier,
            Supplier<JComponent> expandedHeaderSupplier,
            Supplier<JComponent> bodySupplier,
            boolean bodyFillsHeight) {
        super(new GridBagLayout());

        this.expanded = initiallyExpanded;
        this.collapsedHeaderSupplier = collapsedHeaderSupplier;
        this.expandedHeaderSupplier = expandedHeaderSupplier;
        this.bodySupplier = bodySupplier;
        this.bodyFillsHeight = bodyFillsHeight;

        setOpaque(false);
        rebuildLocal();
    }

    public boolean isExpanded() {
        return expanded;
    }

    public void toggle() {
        boolean restoreFocus = header != null && header.isFocusOwner();
        expanded = !expanded;
        rebuildLocal();
        localRelayout();
        expansionListener.accept(expanded);
        if (restoreFocus && header != null) header.requestFocusInWindow();
    }

    public void onExpansionChanged(Consumer<Boolean> listener) {
        expansionListener = listener == null ? ignored -> { } : listener;
    }

    /** Rebuild the header/body without changing expansion state. Useful when a
     * supplier's label depends on mutable metadata such as a tab count. */
    public void refresh() {
        rebuildLocal();
        localRelayout();
    }

    private void rebuildLocal() {
        removeAll();

        header = expanded
                ? expandedHeaderSupplier.get()
                : collapsedHeaderSupplier.get();

        if (header != null) {
            if (header instanceof AbstractButton button) {
                button.addActionListener(event -> toggle());
            } else {
                header.addMouseListener(new java.awt.event.MouseAdapter() {
                    @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                        if (SwingUtilities.isLeftMouseButton(event)
                                && event.getClickCount() == 1 && !event.isShiftDown()) {
                            event.consume();
                            toggle();
                        }
                    }
                });
            }

            add(header, GridBagUtils.weighted(
                    0, 0,
                    1.0, 0.0,
                    GridBagConstraints.NORTHWEST,
                    GridBagConstraints.HORIZONTAL,
                    new Insets(0, 0, 0, 0)));
        }

        if (expanded) {
            body = bodySupplier.get();

            if (body != null) {
                add(body, GridBagUtils.weighted(
                        0, 1,
                        1.0, bodyFillsHeight ? 1.0 : 0.0,
                        GridBagConstraints.NORTHWEST,
                        bodyFillsHeight ? GridBagConstraints.BOTH : GridBagConstraints.HORIZONTAL,
                        new Insets(0, 16, 4, 0)));
            }
        } else {
            body = null;
        }
    }

    private void localRelayout() {
        revalidate();
        repaint();

        Container p = getParent();
        while (p instanceof JComponent jc
                && !(p instanceof JViewport)) {
            jc.revalidate();
            jc.repaint();
            p = p.getParent();
        }

        JViewport viewport =
                (JViewport) SwingUtilities.getAncestorOfClass(
                        JViewport.class,
                        this);

        if (viewport != null) {
            viewport.revalidate();
            viewport.repaint();
        }
    }
}

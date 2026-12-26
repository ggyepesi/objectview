package objectview.render;

import objectview.demo.CardFrame;
import objectview.field.FieldProperties;
import objectview.field.FieldPath;
import objectview.Viewable;
import objectview.utils.BrowserLauncher;
import objectview.viewconfig.ViewConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.util.List;

/**
 * A reference to another {@link Viewable}, rendered on top of {@link TextRow}
 * (inheriting selection, search highlight, wrapping, keyboard + popup copy) with a
 * leading expand/collapse triangle. Left-click toggles in-place expansion — or jumps
 * to the target's card when it's itself a top-level card ({@code navigate}); the copy
 * menu can open it in its own window.
 *
 * <p>Collapsed, it's just a painted text row sharing the static mouse handler — no
 * per-instance listeners, tooltips, or component baggage — so a card full of
 * references stays cheap to build. It only becomes a real nested panel once expanded
 * (handled by {@link Card}), which is the rare case.
 */
public class ReferenceRow extends TextRow {
    private String targetType;
    private boolean alreadyShown;

    ReferenceRow alreadyShown() {
        alreadyShown = true;
        setToolTipText("Jump to the already shown card");
        return this;
    }

    ReferenceRow targetType(String type) {
        targetType = type;
        return this;
    }

    private static final Logger log = LoggerFactory.getLogger(ReferenceRow.class);


    private static final Color VALUE_COLOR = new Color(0, 80, 180);
    private static final Color TRI_COLOR = new Color(120, 120, 120);

    private final Viewable target;
    private Viewable disclosureTarget;
    private final RenderContext renderContext;
    private final ViewConfig openConfig;
    private final String openTitle;
    private final boolean expanded;
    // When the target is itself a top-level card, the row navigates to it rather
    // than expanding in place (avoids the per-target expand flag being shared
    // between the card and a chip for the same object).
    private final boolean navigate;
    // A member of a reference collection is both things at once: its selected fields
    // remain an inline projection, while its caption still refers to the target's
    // top-level card.  The triangle owns disclosure; the caption owns navigation.
    private final boolean expandable;
    private final String displayFieldName;
    private final String externalUrl;

    /** The caption of a navigation link whose target has no selected DISPLAY. It names
     * the action, not the object, so nothing the ViewConfig left unticked leaks in. */
    public static final String NAVIGATION_LABEL = "Open";

    boolean navigatesToTopLevel() { return navigate; }

    Viewable target() { return target; }

    /** External destination declared by this reference's selected DISPLAY field. */
    public String url() { return externalUrl; }

    public ReferenceRow(String fieldName,
                        FieldPath fieldPath,
                        Viewable target,
                        RenderContext renderContext,
                        ViewConfig openConfig,
                        String openTitle,
                        boolean expanded) {
        this(fieldName, fieldPath, target, renderContext, openConfig,
                openTitle, expanded, false);
    }

    public ReferenceRow(String fieldName,
                        FieldPath fieldPath,
                        Viewable target,
                        RenderContext renderContext,
                        ViewConfig openConfig,
                        String openTitle,
                        boolean expanded,
                        boolean navigate) {
        this(fieldName, fieldPath, target, renderContext, openConfig,
                openTitle, expanded, navigate, referenceLabel(target),
                objectview.field.ViewableContractFieldSet.displayKey(
                        objectview.field.FieldSet.of(target)));
    }

    /** A reference whose caption has already been resolved from the selected DISPLAY
     * field through the caller's authoritative schema. */
    public ReferenceRow(String fieldName,
                        FieldPath fieldPath,
                        Viewable target,
                        RenderContext renderContext,
                        ViewConfig openConfig,
                        String openTitle,
                        boolean expanded,
                        boolean navigate,
                        String caption,
                        String displayFieldName) {
        this(fieldName, fieldPath, target, renderContext, openConfig, openTitle,
                expanded, navigate, false, caption, displayFieldName);
    }

    /** A reference that may keep an inline projection while its caption navigates. */
    public ReferenceRow(String fieldName,
                        FieldPath fieldPath,
                        Viewable target,
                        RenderContext renderContext,
                        ViewConfig openConfig,
                        String openTitle,
                        boolean expanded,
                        boolean navigate,
                        boolean expandable,
                        String caption,
                        String displayFieldName) {
        this(fieldName, fieldPath, target, renderContext, openConfig, openTitle,
                expanded, navigate, expandable, caption, displayFieldName, null);
    }

    /** A reference whose configured DISPLAY is itself a link. Its caption opens that
     *  link; the separate disclosure glyph still expands or collapses the object. */
    public ReferenceRow(String fieldName,
                        FieldPath fieldPath,
                        Viewable target,
                        RenderContext renderContext,
                        ViewConfig openConfig,
                        String openTitle,
                        boolean expanded,
                        boolean navigate,
                        boolean expandable,
                        Object caption,
                        String displayFieldName,
                        String externalUrl) {
        super(fieldName,
                fieldPath == null ? FieldPath.ROOT : fieldPath,
                navigate && displayFieldName != null && renderContext != null
                        && caption instanceof String && (externalUrl == null || externalUrl.isBlank())
                        ? renderContext.referenceCaption(target, caption)
                        : caption == null ? "" : caption);
        Card.RenderStats.referenceRows++;

        this.target = target;
        this.disclosureTarget = target;
        this.renderContext = renderContext;
        this.openConfig = openConfig;
        this.openTitle = openTitle;
        this.expanded = expanded;
        this.navigate = navigate;
        this.expandable = expandable;
        this.displayFieldName = displayFieldName;
        this.externalUrl = externalUrl == null ? "" : externalUrl.trim();

        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setToolTipText(!this.externalUrl.isBlank()
                ? "Click the linked name to open it · click the triangle to "
                        + (expanded ? "collapse" : "expand") + " · right-click for more"
                : navigate && expandable
                ? "Click the name to jump to its card · click the triangle to "
                        + (expanded ? "collapse" : "expand") + " · right-click for more"
                : navigate
                ? "Click to jump to its card · right-click for more"
                : expanded
                ? "Click to collapse · right-click for more"
                : "Click to expand in place · right-click for more");

        // A reference row represents the configured reference field itself. Its
        // display label is a value of that field, not an invented child segment.
        putClientProperty(FieldProperties.FIELD_PATH_PROPERTY,
                fieldPath == null ? FieldPath.ROOT : fieldPath);
    }

    /** A map key navigates to its own card and discloses the entry's details. */
    ReferenceRow disclosing(Viewable details) {
        disclosureTarget = details;
        return this;
    }

    @Override
    protected Color valueColor() {
        return VALUE_COLOR;
    }

    @Override
    protected boolean underlineValue() {
        return !externalUrl.isBlank();
    }

    @Override
    public boolean represents(FieldPath selectedPath) {
        if (super.represents(selectedPath)) return true;
        if (selectedPath == null) return false;
        if (!selectedPath.parent().equals(fieldPath())) return false;
        return displayFieldName != null
                && (displayFieldName.equals(selectedPath.leaf())
                || objectview.field.ViewableContractFieldSet.DISPLAY_KEY.equals(
                        selectedPath.leaf()));
    }

    @Override
    protected int leadingGlyphWidth() {
        return FIELD_GUTTER;
    }

    @Override
    protected void paintLeadingGlyph(Graphics2D g2, int x, int baseline, int ascent) {
        int triMid = baseline - ascent / 2;
        g2.setColor(TRI_COLOR);
        if (navigate && !expandable) {
            g2.drawString("→", x, baseline);   // →
        } else if (expanded) {
            g2.fillPolygon(
                    new int[]{x, x + 8, x + 4},
                    new int[]{triMid - 2, triMid - 2, triMid + 3},
                    3);
        } else {
            g2.fillPolygon(
                    new int[]{x + 1, x + 1, x + 6},
                    new int[]{triMid - 4, triMid + 4, triMid},
                    3);
        }
    }

    // Plain click: expand/collapse, or navigate to the target's own card. (Open
    // in a window stays on the right-click menu.)
    @Override
    protected void valueClicked(MouseEvent e) {
        if (!externalUrl.isBlank()) {
            BrowserLauncher.open(externalUrl);
            return;
        }
        if (NAV_DEBUG) {
            log.debug("[nav] ref valueClicked navigate=" + navigate
                    + " target='" + (target == null ? "null" : target.getDisplayName())
                    + "'");
        }
        if (navigate && !expandable) {
            openOrFocus();
        } else {
            toggleExpansion();
        }
    }

    @Override protected boolean hasLinkDestination() {
        return super.hasLinkDestination() || !externalUrl.isBlank();
    }

    /** Hover names the same destination {@link #valueClickedAt} opens. */
    @Override protected String hoverUrlAt(Point point) {
        String linked = super.hoverUrlAt(point);
        if (linked != null) return linked;
        return !externalUrl.isBlank() && isPointOverValue(point) ? externalUrl : null;
    }

    /** A combined collection reference keeps two explicit hit targets: its painted
     * caption navigates and its disclosure glyph/padding changes only disclosure. */
    @Override
    protected void valueClickedAt(Point point) {
        if (openLinkedPartAt(point)) {
            return;
        } else if (!externalUrl.isBlank() && isPointOverValue(point)) {
            BrowserLauncher.open(externalUrl);
        } else if (navigate && (!expandable || isPointOverValue(point))) {
            openOrFocus();
        } else {
            toggleExpansion();
        }
    }

    @Override
    protected void addExtraCopyMenuItems(JPopupMenu menu) {
        if (target == null) {
            return;
        }
        menu.addSeparator();
        if (!externalUrl.isBlank()) {
            JMenuItem copyUrl = new JMenuItem("Copy URL");
            copyUrl.addActionListener(e -> copyToClipboard(externalUrl));
            menu.add(copyUrl);
        }
        JMenuItem open = new JMenuItem("Open in window");
        open.addActionListener(e -> openFullObject());
        menu.add(open);
        // Only an occurrence that opens in place has anything below it here; a link
        // to another card opens that card instead.
        if (expandable || !navigate) {
            DisclosureCommands.addTo(menu, this, renderContext, disclosureTarget, openConfig,
                    this::refreshRootCard);
        }
    }

    /** Collapses this reference. The expanded body's own collapse strip runs this, so
     *  the strip and the triangle are two ways to the same action, not two of it. */
    void collapse() {
        if (renderContext == null || disclosureTarget == null) {
            return;
        }
        renderContext.setExpanded(disclosureTarget, false);
        refreshRootCard();
    }

    private void toggleExpansion() {
        if (renderContext == null || disclosureTarget == null) {
            return;
        }
        // Flip from this chip's own effective state, so a reference that renders
        // expanded-by-default (its map entry may be absent) still collapses on the
        // first click rather than needing two.
        renderContext.setExpanded(disclosureTarget, !expanded);
        refreshRootCard();
    }

    // Rebuilds the nearest card/table row so the toggled reference re-renders
    // as a chip or an inline panel.
    private void refreshRootCard() {
        RenderRefreshHost.refreshAncestor(this);
    }

    private void openOrFocus() {
        if (target == null) {
            return;
        }
        if (alreadyShown && renderContext != null) {
            renderContext.focusShownAncestor(target, this);
            return;
        }
        if (renderContext != null && renderContext.openReference(target, this)) return;
        boolean focused = renderContext != null && renderContext.focusTopLevel(target, targetType, this);
        if (NAV_DEBUG) {
            log.debug("[nav] openOrFocus target='" + target.getDisplayName()
                    + "' focused=" + focused
                    + (focused ? "" : " -> opening a window"));
        }
        if (focused) {
            return;
        }
        showFullObject(target, renderContext);
    }

    private void openFullObject() {
        if (renderContext != null && renderContext.openReference(target, this)) return;
        showFullObject(target, renderContext);
    }

    static void openFullObject(Viewable target, RenderContext context) {
        if (context != null && context.openReference(target, null)) return;
        showFullObject(target, context);
    }

    private static void showFullObject(Viewable target, RenderContext context) {
        if (target == null) return;
        new CardFrame(
                target,
                ViewConfig.allWithMinorFields(target.getClass())
                          .setAddListener(true)
                          .setThumb(true),
                context == null ? new RenderContext() : context.detachedDetailContext());
    }

    /** The text a reference to {@code target} shows. Shared with the plain-row form
     *  a contentless reference falls back to, so both spell the label the same way. */
    static java.util.List<String> referenceLabelLines(Viewable target) {
        return List.of(referenceLabel(target));
    }

    static String referenceLabel(Viewable target) {
        String n = target == null ? null : target.getReferenceLabel();
        return n == null ? "" : n;
    }
}

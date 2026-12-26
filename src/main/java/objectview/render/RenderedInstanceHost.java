package objectview.render;

import objectview.Viewable;
import objectview.field.FieldPath;

import java.awt.Color;
import java.awt.Component;

/**
 * The root component rendering one Viewable instance, independent of layout.
 * Cards and column rows implement this so selection and search can address the
 * instance without knowing its presentation.
 */
public interface RenderedInstanceHost extends RenderRefreshHost {

    Viewable renderedInstance();

    default RenderContext renderedInstanceContext() { return null; }

    /** The section in which the instance is displayed, when it has a declared type. */
    default String renderedSectionType() { return null; }

    /** The host's occurrence prefix; text in a nested card keeps the same local field address. */
    default FieldPath renderedInstancePath() { return FieldPath.ROOT; }

    /** The name the instance is shown under in this host. */
    default String renderedInstanceCaption() { return renderedInstance().getDisplayName(); }

    /** Applies the search-hit tint, or clears it with {@code null}. */
    void setHighlightColor(Color color);

    boolean isHighlighted();

    /** Reveals a value hidden along {@code path}; true means refresh is needed. */
    default boolean revealPath(FieldPath path) {
        return false;
    }

    /**
     * Scrolls the exact collection-member route for a hit on {@code path} into view.
     *
     * <p>Expanding the collection is not enough once the collection is virtualized:
     * the matching member has no component at all until its own list scrolls to it,
     * so search finds an honest hit, fails to locate a row for it, and badges it as
     * hidden. Revealing the PATH and revealing the MEMBER are therefore two steps,
     * and only the host knows whether the second one has anywhere to go.
     *
     * @return the rendered component for the deepest member, or null when this
     * host has no virtualized member to reveal
     */
    default Component revealPathMember(
            FieldPath path, java.util.List<Viewable> collectionMembers) {
        return null;
    }

    /** The nearest containing rendered-instance root, or null. */
    static RenderedInstanceHost hostOf(Component component) {
        for (Component current = component; current != null;
             current = current.getParent()) {
            if (current instanceof RenderedInstanceHost host) return host;
        }
        return null;
    }
}

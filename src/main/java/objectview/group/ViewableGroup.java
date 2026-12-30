package objectview.group;

import objectview.Viewable;
import objectview.field.FieldSet;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A named hierarchical grouping of {@link Viewable} members — the READ contract the
 * rendering side depends on. Mutation lives in {@link MutableViewableGroup}.
 *
 * @param <T> member type
 */
public interface ViewableGroup<T extends Viewable> extends Viewable {

    /** Every group implementation publishes the same ordinary ObjectView shape. */
    @Override
    default FieldSet fields() { return ViewableGroupFields.of(this); }

    /**
     * What a node means in a faceted tree:
     * <ul>
     *   <li>{@code UNIVERSE} — the root: all members (a valid scope);</li>
     *   <li>{@code FACET} — a dimension header (League, City): holds the whole
     *       universe transitively, so it's not a useful filter — the UI shows it
     *       as a non-selectable header;</li>
     *   <li>{@code BUCKET} — one facet value (NBA, Boston): the real subset.</li>
     * </ul>
     * Hand-built trees leave every node {@code UNIVERSE} (the default).
     */
    enum Role { UNIVERSE, FACET, BUCKET }

    String getIdentifier();

    String getDisplayName();

    Role getRole();

    /** For a reference bucket: the entity this bucket stands for (its members share
     *  it), so the UI can show that entity's own card. Any Viewable, not necessarily
     *  a member. */
    Viewable getKeyRef();

    /** Optional ordinary instance supplying the description of this group. */
    default Viewable description() { return null; }

    /** Group-owned evidence fields shown alongside the members. */
    default Set<String> membershipEvidenceFields() { return Set.of(); }

    /** The ordinary instance whose card belongs to this group node. */
    default Viewable recordCard() { return null; }

    /** The target of a link that reveals this group in the outline. */
    default Viewable groupCardTarget() {
        Viewable entity = getKeyRef();
        return entity != null && Objects.equals(identityTypeName(), entity.identityTypeName())
                && Objects.equals(getIdentifier(), entity.getIdentifier()) ? entity : null;
    }

    Collection<? extends ViewableGroup<T>> getChildren();

    /** Whether member containment can supplement the declared placement of this group. */
    default boolean inferParentsFromMembers() { return true; }

    /** Members explicitly assigned to this node. Children never imply membership. */
    Collection<T> getMembers();

    ViewableGroup<T> getParent();

    String getFullName();

    /**
     * The STABLE key a node is filed under among its siblings — its raw name, independent
     * of any decorated {@link #getDisplayName()} (a produced group's display name folds in
     * its rule, e.g. {@code "Regions  [facet: region]"}, which is neither stable nor unique).
     * Defaults to the display name so plain groups (name == display) are unaffected; the
     * mutable adapter overrides it with the undecorated name.
     */
    default String groupKey() { return getDisplayName(); }

    /** Whether a structural node should reveal its children when first shown. Ordinary
     * authored/facet groups stay folded; hierarchy projections can expose their shape. */
    default boolean initiallyExpanded() { return false; }

    // ---- derived reads (pure functions of getChildren()/getMembers()) -------------------
    // Defaults so every implementation shares one definition; a concrete group only supplies
    // its children/members/parent and these fall out. MutableViewableGroup re-declares the
    // child-returning ones covariantly (returning its self-type G).

    /** The loaded members reachable from this node, including members held here. */
    default Set<T> branchMembers() {
        Set<T> members = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<ViewableGroup<T>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<ViewableGroup<T>>();
        pending.add(this);
        while (!pending.isEmpty()) {
            var group = pending.removeFirst();
            if (!visited.add(group)) continue;
            members.addAll(group.getMembers());
            pending.addAll(group.getChildren());
        }
        return members;
    }

    /** The child filed under {@code name} (its {@link #groupKey()}), or null. */
    default ViewableGroup<T> getChild(String name) {
        if (name == null) {
            return null;
        }
        for (ViewableGroup<T> child : getChildren()) {
            if (child != null && name.equals(child.groupKey())) {
                return child;
            }
        }
        return null;
    }

    /** Children keyed by {@link #groupKey()} (first wins). */
    default Map<String, ? extends ViewableGroup<T>> getChildrenMap() {
        Map<String, ViewableGroup<T>> map = new LinkedHashMap<>();
        for (ViewableGroup<T> child : getChildren()) {
            if (child != null) {
                map.putIfAbsent(child.groupKey(), child);
            }
        }
        return map;
    }

    /** Members keyed by identifier (first wins). */
    default Map<String, T> getMemberMap() {
        Map<String, T> map = new LinkedHashMap<>();
        for (T member : getMembers()) {
            if (member != null) {
                map.putIfAbsent(member.getIdentifier(), member);
            }
        }
        return map;
    }

    default boolean contains(String memberName) {
        return getMemberMap().containsKey(memberName);
    }
}

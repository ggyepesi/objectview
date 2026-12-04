package objectview.field;

/**
 * The semantic role a field plays, declared as METADATA so the machinery reacts to the role
 * — never to a field's name. DISPLAY can be bound to a real field with
 * {@link objectview.annotations.DisplayField}; otherwise the Viewable contract supplies a
 * computed fallback. Discovery, rendering, search, sort and config can therefore react to
 * the role without string-matching {@code "name"} or another domain-specific key.
 */
public enum FieldRole {
    /** An ordinary field — no special semantics. */
    NONE,
    /** The object's identity ({@code getIdentifier()}). */
    IDENTITY,
    /** The object's display title ({@code getDisplayName()}). */
    DISPLAY,
    /** The reference from an owned component to the object that owns it. */
    OWNER,
    /** Inspectable origin metadata. It renders as a field but is not domain data to
     * copy, merge, index as a member, or traverse as part of the modeled graph. */
    PROVENANCE;

    /** Roles represented once by the object header rather than a body field row. */
    public boolean renderedInHeader() {
        return this == IDENTITY || this == DISPLAY;
    }

    /** Whether the field belongs to the modeled object rather than its presentation. */
    public boolean domainValue() {
        return this == NONE || this == OWNER;
    }
}

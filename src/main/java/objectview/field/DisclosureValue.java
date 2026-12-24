package objectview.field;

/** A presentation leaf with a body that starts folded. */
public interface DisclosureValue {
    /** A stable identity for the choice, independent of any transient rendering of this value. */
    default Object disclosureKey() { return this; }
}

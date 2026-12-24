package objectview.render;

import objectview.field.DisclosureValue;

/** A presentation field whose body is created only when the reader opens it. */
public interface ExpandableField extends InlineField, DisclosureValue { }

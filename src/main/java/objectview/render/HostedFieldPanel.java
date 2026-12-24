package objectview.render;

import objectview.field.DisclosureValue;

/**
 * A panel supplied by the application for a card field.
 * ObjectView requests the panel on first expansion and manages its disclosure and layout.
 * The application owns the panel's contents, controls and behavior.
 */
public interface HostedFieldPanel extends InlineField, DisclosureValue { }

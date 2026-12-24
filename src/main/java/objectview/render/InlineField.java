package objectview.render;

import javax.swing.JComponent;

/** A presentation field whose application-supplied component is created by the shared card renderer. */
public interface InlineField {
    /** Reports later size changes so the enclosing virtualized row can be measured again. */
    JComponent open(boolean thumbnails, Runnable resized);
}

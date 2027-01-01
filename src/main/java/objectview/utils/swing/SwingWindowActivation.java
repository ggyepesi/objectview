package objectview.utils.swing;

import javax.swing.SwingUtilities;
import java.awt.AWTEvent;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowEvent;
import java.util.ArrayDeque;
import java.util.function.Predicate;

/**
 * The one policy for revealing a Swing window as the result of a user action.
 *
 * <p>Calling {@link Window#toFront()} in the same event that disposes another
 * window is unreliable on some window managers (notably macOS): activation is
 * still being transferred away from the disposed window.  Request once now and
 * once after that event has drained.  Reused, hidden and minimized windows all
 * follow the same path.</p>
 */
public final class SwingWindowActivation {
    private static boolean tracking;

    private SwingWindowActivation() { }

    /** Install once at desktop application startup, before showing its first window. */
    public static synchronized void rememberApplicationWindows() {
        if (tracking) return;
        Toolkit.getDefaultToolkit().addAWTEventListener(new ApplicationWindows(),
                AWTEvent.WINDOW_EVENT_MASK | AWTEvent.COMPONENT_EVENT_MASK);
        tracking = true;
    }

    public static <W extends Window> W showAndFocus(W window) {
        if (window == null) return null;
        reveal(window);
        SwingUtilities.invokeLater(() -> {
            if (window.isDisplayable() && window.isVisible()) reveal(window);
        });
        return window;
    }

    private static void reveal(Window window) {
        if (window instanceof Frame frame
                && (frame.getExtendedState() & Frame.ICONIFIED) != 0) {
            frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
        }
        window.setAutoRequestFocus(true);
        window.setVisible(true);
        window.toFront();
        window.requestFocus();
        window.requestFocusInWindow();
    }

    private static final class ApplicationWindows implements AWTEventListener {
        private final RecentWindows<Window> recent = new RecentWindows<>();

        @Override public void eventDispatched(AWTEvent event) {
            if (!(event.getSource() instanceof Window window)) return;
            if (!(window instanceof Frame) && !(window instanceof Dialog dialog && !dialog.isModal())) return;
            switch (event.getID()) {
                case WindowEvent.WINDOW_ACTIVATED -> {
                    // The window manager may activate a fallback before the loss event arrives.
                    Window previous = recent.current();
                    if (previous != null && previous != window && !available(previous)) dismiss(previous);
                    if (available(window)) recent.activate(window);
                }
                case WindowEvent.WINDOW_ICONIFIED, WindowEvent.WINDOW_CLOSED, ComponentEvent.COMPONENT_HIDDEN ->
                    dismiss(window);
                default -> { }
            }
        }

        private void dismiss(Window window) {
            var previous = recent.dismiss(window, ApplicationWindows::available);
            if (previous != null) SwingUtilities.invokeLater(() -> {
                if (!available(window) && available(previous)) showAndFocus(previous);
            });
        }

        private static boolean available(Window window) {
            return window.isDisplayable() && window.isShowing() && (!(window instanceof Frame frame)
                    || (frame.getExtendedState() & Frame.ICONIFIED) == 0);
        }
    }

    /** Most recently activated windows, in activation order. */
    static final class RecentWindows<W> {
        private final ArrayDeque<W> windows = new ArrayDeque<>();

        void activate(W window) {
            windows.remove(window);
            windows.addLast(window);
        }

        W current() { return windows.peekLast(); }

        W dismiss(W window, Predicate<W> available) {
            boolean current = window.equals(current());
            windows.remove(window);
            if (!current) return null;
            for (var previous = windows.descendingIterator(); previous.hasNext();) {
                W candidate = previous.next();
                if (available.test(candidate)) return candidate;
            }
            return null;
        }
    }
}

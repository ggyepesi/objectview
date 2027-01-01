package objectview.utils.swing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SwingWindowActivationTest {
    @Test void dismissingTheCurrentWindowReturnsThroughTheWindowsInTheirLastUsedOrder() {
        var windows = new SwingWindowActivation.RecentWindows<String>();
        windows.activate("Projects");
        windows.activate("Configuration");
        windows.activate("Instances");

        assertEquals("Configuration", windows.dismiss("Instances", ignored -> true));
        assertEquals("Projects", windows.dismiss("Configuration", ignored -> true));
        assertNull(windows.dismiss("Projects", ignored -> true));
    }

    @Test void returningToAnExistingWindowUpdatesTheOrderAndClosingABackgroundWindowLeavesFocusAlone() {
        var windows = new SwingWindowActivation.RecentWindows<String>();
        windows.activate("Projects");
        windows.activate("Configuration");
        windows.activate("Instances");
        windows.activate("Configuration");

        assertNull(windows.dismiss("Projects", ignored -> true));
        assertEquals("Configuration", windows.current());
        assertEquals("Instances", windows.dismiss("Configuration", ignored -> true));
    }

    @Test void anUnavailablePreviousWindowIsSkippedAndADuplicateCloseEventDoesNotRaiseAnother() {
        var windows = new SwingWindowActivation.RecentWindows<String>();
        windows.activate("Projects");
        windows.activate("Configuration");
        windows.activate("Instances");

        assertEquals("Projects", windows.dismiss("Instances", "Projects"::equals));
        assertNull(windows.dismiss("Instances", "Projects"::equals));
    }
}

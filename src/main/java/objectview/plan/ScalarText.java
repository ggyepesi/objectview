package objectview.plan;

import java.math.BigInteger;
import java.util.Locale;

/** Display text for scalar values shared by renderers. */
public final class ScalarText {
    private static final long DIGIT_GROUPING_MINIMUM = 10_000;

    private ScalarText() { }

    public static String of(Object value) {
        // Keep short numbers such as years in their familiar ungrouped form.
        if (value instanceof BigInteger integer
                && integer.abs().compareTo(BigInteger.valueOf(DIGIT_GROUPING_MINIMUM)) >= 0) {
            return String.format(Locale.ROOT, "%,d", value);
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short) {
            long integer = ((Number) value).longValue();
            if (integer >= DIGIT_GROUPING_MINIMUM || integer <= -DIGIT_GROUPING_MINIMUM) {
                return String.format(Locale.ROOT, "%,d", integer);
            }
        }
        return String.valueOf(value);
    }
}

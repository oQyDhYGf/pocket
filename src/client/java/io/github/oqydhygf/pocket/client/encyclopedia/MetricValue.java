package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.text.UiText;
import java.util.List;
import java.util.Locale;

/** Nonempty samples denote discrete measurements, not a continuous interval. */
public record MetricValue(double min, double max, String display, List<Double> samples) {
    public MetricValue {
        samples = List.copyOf(samples);
    }

    public MetricValue(double min, double max, String display) {
        this(min, max, display, List.of());
    }

    public static MetricValue flag(boolean value) {
        return new MetricValue(value ? 1 : 0, value ? 1 : 0, UiText.text(value ? "Yes" : "No"));
    }

    public static MetricValue number(double value) {
        return new MetricValue(value, value, format(value));
    }

    public static MetricValue unavailable() {
        return new MetricValue(Double.NaN, Double.NaN, UiText.text("N/A"));
    }

    public boolean available() {
        return Double.isFinite(min) && Double.isFinite(max);
    }

    public boolean yes() {
        return available() && min == 1;
    }

    public static String format(double value) {
        // Negative zero, such as a negated 0 offset, reads as plain 0.
        if (value == 0) value = 0;
        if (value == Math.rint(value)) return String.format(Locale.ROOT, "%.0f", value);
        return String.format(Locale.ROOT, "%.4f", value)
                .replaceAll("0+$", "")
                .replaceAll("\\.$", "");
    }
}

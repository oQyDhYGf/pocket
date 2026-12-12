package io.github.oqydhygf.pocket.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import io.github.oqydhygf.pocket.text.UiText;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** One definition drives validation, persistence, and the automatically generated menu. */
public final class Setting<T> {
    public static final int MAX_TEXT_LENGTH = 1024;

    public enum Kind {
        BOOLEAN,
        NUMBER,
        TEXT,
        CHOICE,
        COLOR
    }

    public record Option(UiText.Message message, Setting<?> setting) {
        public String label() {
            return message.text();
        }
    }

    private final String key;
    private final String category;
    private UiText.Message label;
    private UiText.Message description;
    private final Kind kind;
    private final T defaultValue;
    private final double min;
    private final double max;
    private final boolean integral;
    private final List<String> choices;
    private String section = UiText.mark("General");
    private int sectionOrder;
    private String subsection = "";
    private int subsectionOrder;
    private boolean subsectionToggle;
    private UiText.Message summary;
    private T value;
    private Setting<?> parentSetting;
    private final List<Option> options = new ArrayList<>();
    private String unit = "";
    private List<Setting<Boolean>> requirements = List.of();
    private Setting<Double> faceOpacity;
    private Setting<Boolean> faceFill;
    private Setting<Double> rangeEnd;
    private boolean fractions;
    private boolean slider;

    private Setting(
            String key,
            String category,
            String label,
            String description,
            Kind kind,
            T defaultValue,
            double min,
            double max,
            boolean integral,
            List<String> choices) {
        this.key = key;
        this.category = category;
        this.label = UiText.message(label);
        this.description = UiText.message(description);
        // A row shows a line under its label only when a summary is declared; the description
        // stays in the tooltip, so obvious rows read as a single line.
        this.summary = UiText.message("");
        this.kind = kind;
        this.defaultValue = defaultValue;
        this.value = defaultValue;
        this.min = min;
        this.max = max;
        this.integral = integral;
        this.choices = List.copyOf(choices);
    }

    public static Setting<Boolean> toggle(
            String key, String category, String label, String description, boolean value) {
        return new Setting<>(
                key, category, label, description, Kind.BOOLEAN, value, 0, 0, false, List.of());
    }

    public static Setting<Double> number(
            String key,
            String category,
            String label,
            String description,
            double value,
            double min,
            double max,
            boolean integral) {
        if (!Double.isFinite(value)
                || !Double.isFinite(min)
                || !Double.isFinite(max)
                || min > max
                || value < min
                || value > max
                || (integral && value != Math.rint(value))) {
            throw new IllegalArgumentException("Invalid numeric setting: " + key);
        }
        return new Setting<>(
                key,
                category,
                label,
                description,
                Kind.NUMBER,
                value,
                min,
                max,
                integral,
                List.of());
    }

    public static Setting<String> text(
            String key, String category, String label, String description, String value) {
        validateText(value);
        return new Setting<>(
                key, category, label, description, Kind.TEXT, value, 0, 0, false, List.of());
    }

    public static Setting<String> choice(
            String key,
            String category,
            String label,
            String description,
            String value,
            List<String> choices) {
        choices.forEach(Setting::validateText);
        if (!choices.contains(value))
            throw new IllegalArgumentException("Missing default choice: " + key);
        return new Setting<>(
                key, category, label, description, Kind.CHOICE, value, 0, 0, false, choices);
    }

    public static Setting<Integer> color(
            String key, String category, String label, String description, int value) {
        return new Setting<>(
                key, category, label, description, Kind.COLOR, value, 0, 0, false, List.of());
    }

    public String key() {
        return key;
    }

    public String category() {
        return category;
    }

    public String label() {
        return label.text();
    }

    public String description() {
        return description.text();
    }

    public String section() {
        return parentSetting == null ? section : parentSetting.section();
    }

    public int sectionOrder() {
        return parentSetting == null ? sectionOrder : parentSetting.sectionOrder();
    }

    public String subsection() {
        return parentSetting == null ? subsection : parentSetting.subsection();
    }

    public int subsectionOrder() {
        return parentSetting == null ? subsectionOrder : parentSetting.subsectionOrder();
    }

    public boolean isSubsectionToggle() {
        return subsectionToggle;
    }

    public String summary() {
        return summary.text();
    }

    /** Declared metadata, including nested templates, for catalog validation. */
    public List<UiText.Message> messages() {
        List<UiText.Message> messages =
                new ArrayList<>(
                        List.of(
                                label,
                                description,
                                summary,
                                UiText.message(category),
                                UiText.message(section()),
                                UiText.message(subsection())));
        choices.forEach(choice -> messages.add(UiText.message(choice)));
        if (!unit.isEmpty()) messages.add(UiText.message(unit));
        options.forEach(option -> messages.add(option.message()));
        return List.copyOf(messages);
    }

    public Setting<T> inSection(String section) {
        this.section = section;
        return this;
    }

    public Setting<T> inSection(String section, int order) {
        this.section = section;
        this.sectionOrder = order;
        return this;
    }

    public Setting<T> summarizedAs(String summary) {
        return summarizedAs(UiText.message(summary));
    }

    public Setting<T> summarizedAs(UiText.Message summary) {
        this.summary = summary;
        return this;
    }

    public Setting<T> labelledAs(UiText.Message label) {
        this.label = label;
        return this;
    }

    public Setting<T> describedAs(UiText.Message description) {
        this.description = description;
        return this;
    }

    public Setting<T> inSubsection(String subsection, int order) {
        this.subsection = subsection;
        this.subsectionOrder = order;
        return this;
    }

    /** Present a boolean control beside its subsection heading instead of in a separate row. */
    public Setting<T> asSubsectionToggle() {
        if (kind != Kind.BOOLEAN
                || subsection.isBlank()
                || parentSetting != null
                || !options.isEmpty())
            throw new IllegalArgumentException("Invalid subsection toggle: " + key);
        subsectionToggle = true;
        return this;
    }

    public Kind kind() {
        return kind;
    }

    public Setting<?> parentSetting() {
        return parentSetting;
    }

    public List<Option> options() {
        return List.copyOf(options);
    }

    public Setting<T> withOption(Setting<?> option) {
        return withOption(option.label, option);
    }

    public Setting<T> withOption(String label, Setting<?> option) {
        return withOption(UiText.message(label), option);
    }

    public Setting<T> withOption(UiText.Message label, Setting<?> option) {
        if (option == this
                || parentSetting != null
                || option.parentSetting != null
                || subsectionToggle
                || option.subsectionToggle
                || !option.options.isEmpty()
                || !category.equals(option.category)
                || (option.kind != Kind.COLOR && option.kind != Kind.BOOLEAN)) {
            throw new IllegalArgumentException("Invalid adjacent option: " + option.key);
        }
        option.parentSetting = this;
        options.add(new Option(label, option));
        return this;
    }

    public T get() {
        return value;
    }

    public double min() {
        return min;
    }

    public double max() {
        return max;
    }

    public boolean integral() {
        return integral;
    }

    public Setting<T> withUnit(String unit) {
        if (kind != Kind.NUMBER) throw new IllegalArgumentException("Units require a number");
        if (rangeEnd != null) throw new IllegalArgumentException("Set the unit before the range");
        this.unit = UiText.mark(unit);
        return this;
    }

    /**
     * Shows values below 1 that are one over a whole number as a fraction (1/128 rather than
     * 0.0078125), and accepts fractions such as 1/128 when edited.
     */
    public Setting<T> withFractions() {
        if (kind != Kind.NUMBER || integral)
            throw new IllegalArgumentException("Fractions require a decimal number");
        fractions = true;
        return this;
    }

    /** Adds prerequisites; repeated calls accumulate, so a page switch can be added later. */
    @SafeVarargs
    public final Setting<T> requires(Setting<Boolean>... requirements) {
        if (Arrays.asList(requirements).contains(this))
            throw new IllegalArgumentException("A setting cannot require itself");
        List<Setting<Boolean>> combined = new ArrayList<>(this.requirements);
        for (Setting<Boolean> requirement : requirements)
            if (!combined.contains(requirement)) combined.add(requirement);
        this.requirements = List.copyOf(combined);
        return this;
    }

    /**
     * Pairs a color with the opacity of the faces drawn in that color. The opacity has no row of
     * its own; the color picker edits it beside the outline's channels.
     */
    public Setting<T> withFaceOpacity(Setting<Double> opacity) {
        if (kind != Kind.COLOR
                || faceOpacity != null
                || opacity.kind != Kind.NUMBER
                || opacity.parentSetting != null
                || !opacity.options.isEmpty()
                || opacity.min != 0
                || opacity.max != 255
                || !opacity.integral
                || !category.equals(opacity.category))
            throw new IllegalArgumentException("Invalid face opacity: " + opacity.key);
        faceOpacity = opacity;
        opacity.parentSetting = this;
        opacity.label = UiText.message("%s: face opacity", label);
        return this;
    }

    public Setting<Double> faceOpacity() {
        return faceOpacity;
    }

    /**
     * Pairs a color with its own "Faces" switch, edited in the color picker beside the opacity.
     * Every fillable shape decides its faces through its color, never through a shared switch.
     */
    public Setting<T> withFaceFill(Setting<Boolean> fill) {
        if (faceOpacity == null
                || faceFill != null
                || fill.kind != Kind.BOOLEAN
                || fill.parentSetting != null
                || !fill.options.isEmpty()
                || !category.equals(fill.category))
            throw new IllegalArgumentException("Invalid face fill: " + fill.key);
        faceFill = fill;
        fill.parentSetting = this;
        fill.label = UiText.message("%s: faces", label);
        return this;
    }

    public Setting<Boolean> faceFill() {
        return faceFill;
    }

    /**
     * Makes this number the low end of a range whose high end is edited beside it in the same row.
     * The ends' allowed values must not overlap, so the low end never passes the high end.
     */
    public Setting<T> withRangeEnd(Setting<Double> end) {
        if (kind != Kind.NUMBER
                || rangeEnd != null
                || parentSetting != null
                || !options.isEmpty()
                || end == this
                || end.kind != Kind.NUMBER
                || end.parentSetting != null
                || !end.options.isEmpty()
                || end.rangeEnd != null
                || max > end.min
                || !category.equals(end.category))
            throw new IllegalArgumentException("Invalid range end: " + end.key);
        rangeEnd = end;
        end.parentSetting = this;
        return this;
    }

    public Setting<Double> rangeEnd() {
        return rangeEnd;
    }

    /**
     * Edits this range with one slider that stops at each power of two, instead of two number
     * fields. Both ends' limits must be powers of two.
     */
    public Setting<T> withPowerOfTwoSlider() {
        if (rangeEnd == null
                || !powerOfTwo(min)
                || !powerOfTwo(max)
                || !powerOfTwo(rangeEnd.min)
                || !powerOfTwo(rangeEnd.max))
            throw new IllegalArgumentException("Invalid power-of-two slider: " + key);
        slider = true;
        return this;
    }

    private static boolean powerOfTwo(double value) {
        return value > 0 && value == Math.scalb(1.0, Math.getExponent(value));
    }

    public boolean slider() {
        return slider;
    }

    /**
     * This color's RGB with its face opacity; fully transparent while its faces are off. Colors
     * without face settings return the outline color.
     */
    public int faceColor() {
        int color = (Integer) value;
        if (faceFill != null && !faceFill.get()) return 0;
        return faceOpacity == null ? color : withAlpha(color, faceOpacity.get().intValue());
    }

    public static int withAlpha(int color, int alpha) {
        return Math.clamp(alpha, 0, 255) << 24 | color & 0xFFFFFF;
    }

    public String unit() {
        return UiText.text(unit);
    }

    /** The first disabled switch this setting depends on, including a page or global switch. */
    public String prerequisite() {
        for (Setting<Boolean> requirement : requirements) {
            if (!requirement.get()) return requirement.label();
            String inherited = requirement.prerequisite();
            if (!inherited.isEmpty()) return inherited;
        }
        return parentSetting == null ? "" : parentSetting.prerequisite();
    }

    public List<String> choices() {
        return choices;
    }

    public void reset() {
        value = defaultValue;
    }

    public String displayValue() {
        if (kind == Kind.COLOR) return colorHex((Integer) value);
        if (value instanceof Double number) return format(number);
        return value.toString();
    }

    /** A value of this number setting as its field shows it, and accepts it again. */
    public String format(double number) {
        if (integral) return Long.toString((long) number);
        if (fractions && number > 0 && number < 1) {
            double denominator = 1 / number;
            if (denominator == Math.rint(denominator) && denominator <= 1 << 20)
                return "1/" + (long) denominator;
        }
        // Plain notation that number fields accept again: 3 rather than 3.0, never 1.0E-4.
        return BigDecimal.valueOf(number).stripTrailingZeros().toPlainString();
    }

    /** RGB hex for opaque colors; RGBA hex includes the alpha channel last. */
    public static String colorHex(int color) {
        return (color >>> 24) == 255
                ? String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF)
                : String.format(Locale.ROOT, "#%08X", Integer.rotateLeft(color, 8));
    }

    private static final Pattern PLAIN_NUMBER = Pattern.compile("[-+]?(\\d+([.,]\\d*)?|[.,]\\d+)");

    private static double plainNumber(String text) {
        String number = text.strip();
        if (!PLAIN_NUMBER.matcher(number).matches())
            throw new IllegalArgumentException("Expected a plain number");
        return Double.parseDouble(number.replace(',', '.'));
    }

    /** Invalid edits leave the last valid value intact; the menu marks them in red. */
    public boolean edit(String text) {
        try {
            JsonElement json =
                    switch (kind) {
                        case BOOLEAN -> {
                            if (!text.equals("true") && !text.equals("false"))
                                throw new IllegalArgumentException();
                            yield new JsonPrimitive(Boolean.parseBoolean(text));
                        }
                        case NUMBER -> {
                            // Plain decimals only: parseDouble would also take 5d, 1e1 or 0x1p3.
                            String number = text.strip();
                            int slash = fractions ? number.indexOf('/') : -1;
                            if (slash >= 0) {
                                double over = plainNumber(number.substring(0, slash));
                                double under = plainNumber(number.substring(slash + 1));
                                if (under == 0) throw new IllegalArgumentException("Divides by 0");
                                yield new JsonPrimitive(over / under);
                            }
                            yield new JsonPrimitive(plainNumber(number));
                        }
                        case TEXT, CHOICE, COLOR -> new JsonPrimitive(text);
                    };
            read(json, false);
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    public JsonElement write() {
        return switch (kind) {
            case BOOLEAN -> new JsonPrimitive((Boolean) value);
            case NUMBER -> new JsonPrimitive((Double) value);
            case TEXT, CHOICE -> new JsonPrimitive((String) value);
            case COLOR -> new JsonPrimitive(displayValue());
        };
    }

    @SuppressWarnings("unchecked")
    void read(JsonElement json, boolean clamp) {
        if (!json.isJsonPrimitive()) throw new IllegalArgumentException("Expected a primitive");
        JsonPrimitive primitive = json.getAsJsonPrimitive();
        Object decoded =
                switch (kind) {
                    case BOOLEAN -> {
                        if (!primitive.isBoolean())
                            throw new IllegalArgumentException("Expected a boolean");
                        yield primitive.getAsBoolean();
                    }
                    case NUMBER -> {
                        if (!primitive.isNumber())
                            throw new IllegalArgumentException("Expected a number");
                        double number = primitive.getAsDouble();
                        if (!Double.isFinite(number))
                            throw new IllegalArgumentException("Expected a finite number");
                        if (clamp) {
                            number = Math.clamp(number, min, max);
                        }
                        if (number < min
                                || number > max
                                || (integral && number != Math.rint(number))) {
                            throw new IllegalArgumentException("Number outside allowed range");
                        }
                        yield number;
                    }
                    case TEXT, CHOICE -> {
                        if (!primitive.isString())
                            throw new IllegalArgumentException("Expected text");
                        String text = primitive.getAsString();
                        if (text.length() > MAX_TEXT_LENGTH
                                || (kind == Kind.CHOICE && !choices.contains(text))) {
                            throw new IllegalArgumentException("Invalid text value");
                        }
                        yield text;
                    }
                    case COLOR -> {
                        if (!primitive.isString())
                            throw new IllegalArgumentException("Expected a hex color");
                        String hex = primitive.getAsString().strip();
                        if (hex.startsWith("#")) hex = hex.substring(1);
                        if (!hex.matches("[0-9a-fA-F]{6}([0-9a-fA-F]{2})?"))
                            throw new IllegalArgumentException("Expected RRGGBB or RRGGBBAA");
                        int channels = (int) Long.parseLong(hex, 16);
                        yield hex.length() == 6
                                ? 0xFF000000 | channels
                                : Integer.rotateRight(channels, 8);
                    }
                };
        value = (T) decoded;
    }

    private static void validateText(String text) {
        if (text == null || text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException(
                    "Text must contain at most " + MAX_TEXT_LENGTH + " characters");
        }
    }
}

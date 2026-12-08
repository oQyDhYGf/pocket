package io.github.oqydhygf.pocket.client.command;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * An editable target: a selector such as {@code @e[type=zombie,limit=1]}, a player name or a UUID.
 * Option values keep their command syntax so unfamiliar values survive a round trip.
 */
public final class SelectorDraft {
    public static final List<String> HEADS = List.of("@p", "@a", "@r", "@s", "@e", "@n");

    public record Option(String key, boolean negated, String value) {
        String text() {
            return key + "=" + (negated ? "!" : "") + value;
        }
    }

    private String head;
    private final List<Option> options = new ArrayList<>();

    public SelectorDraft(String head) {
        this.head = head;
    }

    public static Optional<SelectorDraft> parse(String text) {
        text = text.strip();
        if (!text.startsWith("@")) {
            if (text.indexOf('[') >= 0 || text.indexOf(' ') >= 0) return Optional.empty();
            return Optional.of(new SelectorDraft(text));
        }
        if (text.length() < 2 || !Character.isLetter(text.charAt(1))) return Optional.empty();
        SelectorDraft draft = new SelectorDraft(text.substring(0, 2));
        String rest = text.substring(2).strip();
        if (rest.isEmpty()) return Optional.of(draft);
        if (rest.charAt(0) != '[' || CommandText.closing(rest, 0) != rest.length() - 1)
            return Optional.empty();
        List<String> pieces = CommandText.splitTopLevel(rest.substring(1, rest.length() - 1), ',');
        if (pieces == null) return Optional.empty();
        for (String piece : pieces) {
            if (piece.isBlank()) continue;
            int equals = piece.indexOf('=');
            if (equals <= 0) return Optional.empty();
            String key = piece.substring(0, equals).strip();
            String value = piece.substring(equals + 1).strip();
            boolean negated = value.startsWith("!");
            if (negated) value = value.substring(1).strip();
            if (key.isEmpty() || !key.chars().allMatch(c -> CommandText.unquotedAllowed((char) c)))
                return Optional.empty();
            draft.options.add(new Option(key, negated, value));
        }
        return Optional.of(draft);
    }

    public String head() {
        return head;
    }

    public void setHead(String head) {
        this.head = head;
    }

    public boolean usesSelector() {
        return head.startsWith("@");
    }

    public List<Option> options() {
        return List.copyOf(options);
    }

    public void add(Option option) {
        options.add(option);
    }

    public void set(int index, Option option) {
        options.set(index, option);
    }

    public void remove(int index) {
        options.remove(index);
    }

    public boolean has(String key) {
        return options.stream().anyMatch(option -> option.key().equals(key));
    }

    /** Replaces the first option with this key, or appends one. */
    public void put(String key, String value) {
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).key().equals(key)) {
                options.set(i, new Option(key, false, value));
                return;
            }
        }
        options.add(new Option(key, false, value));
    }

    public SelectorDraft copy() {
        SelectorDraft copy = new SelectorDraft(head);
        copy.options.addAll(options);
        return copy;
    }

    /** A copy without options of these keys. */
    public SelectorDraft without(Collection<String> keys) {
        SelectorDraft copy = new SelectorDraft(head);
        options.stream().filter(option -> !keys.contains(option.key())).forEach(copy.options::add);
        return copy;
    }

    public String text() {
        if (!usesSelector() || options.isEmpty()) return head;
        return head + "[" + String.join(",", options.stream().map(Option::text).toList()) + "]";
    }

    @Override
    public String toString() {
        return text();
    }
}

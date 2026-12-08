package io.github.oqydhygf.pocket.client.command;

/** What a summoned entity type supports, and how give commands are written. */
public final class SummonOptions {
    /** How an entity type stores being a baby, if it can be one. */
    public enum Baby {
        NONE,
        /** Animals and villagers: a negative age grows up over 20 minutes. */
        AGE,
        /** Zombies, piglins and zoglins: a flag that never grows up. */
        FLAG
    }

    /** What the chosen entity supports, so unsupported data is never written. */
    public record Support(boolean mob, Baby baby, boolean chargeable) {
        public static final Support NONE = new Support(false, Baby.NONE, false);
    }

    private SummonOptions() {}

    /** A give command; a count of one is left out like the game's own usage. */
    public static String give(String target, String item, int count) {
        return "give " + target + " " + item + (count == 1 ? "" : " " + count);
    }
}

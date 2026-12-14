/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm.net;

import java.util.Locale;
import java.util.Set;

/**
 * Bot selector used by {@code .swarm to <selector> ...}, {@code .swarm select} and the GUI.
 *
 * <ul>
 *   <li>{@code all} / {@code *} - every worker</li>
 *   <li>{@code Bot1} - exact name (case-insensitive); {@code Bot*} - name prefix glob</li>
 *   <li>{@code role:miner}, {@code group:alpha}</li>
 *   <li>{@code idle} / {@code busy} - by pathing state</li>
 *   <li>Union with commas: {@code Bot1,Bot2,role:guard}; negate a term with {@code !}: {@code all,!Bot3}</li>
 * </ul>
 */
public final class SwarmSelector {
    private SwarmSelector() {}

    /** Minimal view of a worker for matching. */
    public interface Target {
        String name();
        String role();
        String group();
        boolean busy();
    }

    public static boolean matches(String selector, Target t) {
        if (selector == null || selector.isBlank()) return true;
        boolean hasPositive = false, positiveHit = false;
        for (String raw : selector.split(",")) {
            String term = raw.trim();
            if (term.isEmpty()) continue;
            if (term.startsWith("!")) {
                if (matchTerm(term.substring(1).trim(), t)) return false;
            } else {
                hasPositive = true;
                positiveHit |= matchTerm(term, t);
            }
        }
        // Only negations ("!Bot3") means "everyone except".
        return !hasPositive || positiveHit;
    }

    private static boolean matchTerm(String term, Target t) {
        String lower = term.toLowerCase(Locale.ROOT);
        if (lower.equals("all") || lower.equals("*")) return true;
        if (lower.equals("idle")) return !t.busy();
        if (lower.equals("busy")) return t.busy();
        if (lower.startsWith("role:")) return eq(lower.substring(5), t.role());
        if (lower.startsWith("group:")) return eq(lower.substring(6), t.group());
        String name = t.name() == null ? "" : t.name().toLowerCase(Locale.ROOT);
        if (lower.endsWith("*")) return name.startsWith(lower.substring(0, lower.length() - 1));
        return name.equals(lower);
    }

    private static boolean eq(String want, String have) {
        return have != null && have.toLowerCase(Locale.ROOT).equals(want);
    }

    /** Builds an explicit name-list selector from a GUI selection. */
    public static String ofNames(Set<String> names) {
        return names.isEmpty() ? "all" : String.join(",", names);
    }
}

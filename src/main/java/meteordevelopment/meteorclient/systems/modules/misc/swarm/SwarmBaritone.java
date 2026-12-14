/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.Goal;
import meteordevelopment.meteorclient.pathing.BaritoneUtils;

/** All direct Baritone API use for the swarm lives here so the rest loads without Baritone. */
final class SwarmBaritone {
    private SwarmBaritone() {}

    static boolean available() {
        return BaritoneUtils.IS_AVAILABLE;
    }

    /** Runs a Baritone command line (same syntax as {@code #...} chat commands, without the prefix). */
    static boolean execute(String args) {
        if (!available()) return false;
        IBaritone b = BaritoneAPI.getProvider().getPrimaryBaritone();
        return b.getCommandManager().execute(args);
    }

    static String process() {
        if (!available()) return "";
        try {
            return BaritoneAPI.getProvider().getPrimaryBaritone().getPathingControlManager().mostRecentInControl()
                .map(p -> p.displayName()).orElse("");
        } catch (Throwable t) {
            return "";
        }
    }

    static String goal() {
        if (!available()) return "";
        try {
            Goal g = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior().getGoal();
            return g == null ? "" : g.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}

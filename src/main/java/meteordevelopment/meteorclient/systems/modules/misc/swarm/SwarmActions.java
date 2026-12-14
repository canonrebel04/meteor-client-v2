/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.CombatBrainModule;

/** Worker-side actions shared by the command and GUI. */
public final class SwarmActions {
    private SwarmActions() {}

    public static boolean baritone(String args) {
        return SwarmBaritone.execute(args);
    }

    /** Turns on CombatBrain (the fork's fighter) if it's not already running. */
    public static void enableCombat() {
        CombatBrainModule brain = Modules.get().get(CombatBrainModule.class);
        if (brain != null && !brain.isActive()) brain.enable();
    }
}

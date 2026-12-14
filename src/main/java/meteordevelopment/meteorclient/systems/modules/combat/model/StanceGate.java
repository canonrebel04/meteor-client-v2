/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

import meteordevelopment.meteorclient.systems.modules.combat.model.ThreatModel.Stance;

/**
 * Time hysteresis for {@link ThreatModel} stances: a more aggressive stance must be proposed for {@code upgradePasses}
 * passes in a row, a safer one for {@code downgradePasses}, and a bail-out applies immediately.
 */
public final class StanceGate {
    private Stance current = Stance.BUBBLE;
    private Stance candidate;
    private int count;

    public Stance current() {
        return current;
    }

    public void reset(Stance start) {
        current = start;
        candidate = null;
        count = 0;
    }

    public Stance offer(Stance proposed, boolean bail, int upgradePasses, int downgradePasses) {
        if (bail) {
            reset(Stance.RETREAT);
            return current;
        }
        if (proposed == current) {
            candidate = null;
            count = 0;
            return current;
        }
        if (proposed == candidate) count++;
        else {
            candidate = proposed;
            count = 1;
        }
        int needed = proposed.saferThan(current) ? Math.max(1, downgradePasses) : Math.max(1, upgradePasses);
        if (count >= needed) reset(proposed);
        return current;
    }
}

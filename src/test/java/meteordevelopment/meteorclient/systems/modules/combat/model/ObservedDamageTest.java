/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ObservedDamageTest {
    @Test
    void noDamageMeansNoThreat() {
        ObservedDamage d = new ObservedDamage();
        for (int t = 0; t < 100; t++) d.sample(t, 20);
        assertEquals(0, d.recent(100), 1e-9);
        assertEquals(0, d.threat(100, 20, 0), 1e-9);
        assertTrue(Double.isInfinite(d.timeToDeath(100, 20)));
    }

    @Test
    void healthDropsCountRegenDoesNot() {
        ObservedDamage d = new ObservedDamage();
        d.sample(0, 20);
        d.sample(1, 14); // 6 damage
        d.sample(2, 16); // regen
        d.sample(3, 10); // 6 damage
        assertEquals(12, d.recent(3), 1e-9);
        assertEquals(4.0, d.dps(3), 1e-9); // 12 over 3 s
    }

    @Test
    void windowExpires() {
        ObservedDamage d = new ObservedDamage();
        d.sample(0, 20);
        d.sample(1, 10);
        assertEquals(10, d.recent(30), 1e-9);
        assertEquals(0, d.recent(1 + ObservedDamage.WINDOW_TICKS), 1e-9);
        assertEquals(0, d.threat(1 + ObservedDamage.WINDOW_TICKS, 10, 0), 1e-9);
    }

    @Test
    void fastDamageIsCriticalSlowIsLow() {
        ObservedDamage fast = new ObservedDamage();
        fast.sample(0, 20);
        fast.sample(10, 8); // 12 in 3 s window = 4 dps, 8 hp left -> 2 s to death
        assertEquals(1.0, fast.threat(10, 8, 0), 1e-9);

        ObservedDamage slow = new ObservedDamage();
        slow.sample(0, 20);
        slow.sample(10, 19); // 1 dmg -> 0.33 dps, 19 hp -> 57 s
        assertEquals(0.0, slow.threat(10, 19, 0), 1e-9);
    }

    @Test
    void totemsBuyTimeAndPopsCount() {
        ObservedDamage d = new ObservedDamage();
        d.sample(0, 20);
        d.sample(5, 8);
        double noTotem = d.threat(5, 8, 0);
        double totem = d.threat(5, 8, 1);
        assertTrue(totem < noTotem);
        d.onTotemPop(6);
        assertEquals(20, d.recent(6), 1e-9);
    }
}

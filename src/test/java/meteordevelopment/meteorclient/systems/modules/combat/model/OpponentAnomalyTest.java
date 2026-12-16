/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OpponentAnomalyTest {
    @Test
    void vanillaReachIsNotFlagged() {
        OpponentAnomaly a = new OpponentAnomaly();
        for (int i = 0; i < 10; i++) a.onHitTaken(2.9);
        assertFalse(a.reachSuspect());
        assertEquals(1.0, a.dpsMultiplier());
    }

    @Test
    void repeatedLongHitsFlagReach() {
        OpponentAnomaly a = new OpponentAnomaly();
        a.onHitTaken(4.6);
        assertFalse(a.reachSuspect(), "one long hit can be lag");
        a.onHitTaken(5.1);
        assertTrue(a.reachSuspect());
        assertTrue(a.dpsMultiplier() > 1.0);
        a.onHitTaken(30); // arrow from range is ignored
        assertEquals(5.1, a.maxHitReach(), 1e-9);
    }

    @Test
    void sprintIsVanillaSpeedTwoIsNot() {
        OpponentAnomaly sprint = new OpponentAnomaly();
        for (int i = 0; i < 60; i++) sprint.onGroundSpeed(i % 4 == 0 ? 0.36 : 0.28);
        assertFalse(sprint.fasterThanVanilla());
        OpponentAnomaly fast = new OpponentAnomaly();
        for (int i = 0; i < 60; i++) fast.onGroundSpeed(0.41);
        assertTrue(fast.fasterThanVanilla());
    }

    @Test
    void aerial() {
        assertTrue(OpponentAnomaly.aerialThreat(true, 10, -0.5, false, 15));
        assertTrue(OpponentAnomaly.aerialThreat(false, 8, -0.8, true, 2));
        assertFalse(OpponentAnomaly.aerialThreat(false, 8, -0.8, false, 2));
        assertFalse(OpponentAnomaly.aerialThreat(false, 1, -0.8, true, 2));
    }
}

/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

import meteordevelopment.meteorclient.systems.modules.combat.model.ThreatModel.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ThreatModelTest {
    static Side kit(double armor, double toughness, int prot, WeaponKind w, double dmg, int strength, int totems, boolean crystals, int ping) {
        return new Side(20, 0, armor, toughness, prot, 0, 0, strength, 0, 0, w, dmg, ThreatModel.defaultAttacksPerSecond(w), 0,
            false, totems, false, crystals, ping, true, false, false);
    }

    static Side netheriteSword() { return kit(20, 12, 16, WeaponKind.SWORD, 8 + 3.5, 0, 0, false, 50); } // sharp V
    static Side ironSword() { return kit(15, 0, 0, WeaponKind.SWORD, 6, 0, 0, false, 50); }

    @Test
    void outgearedOpponentMeansRetreat() {
        Assessment a = ThreatModel.assess(ironSword(), netheriteSword(), Stance.BUBBLE, Thresholds.DEFAULT);
        assertEquals(Stance.RETREAT, a.proposed(), a.explain());
        assertTrue(a.ratio() < 0.7);
    }

    @Test
    void outgearingOpponentMeansRush() {
        Assessment a = ThreatModel.assess(netheriteSword(), ironSword(), Stance.BUBBLE, Thresholds.DEFAULT);
        assertEquals(Stance.RUSH, a.proposed(), a.explain());
    }

    @Test
    void mirrorMatchHoldsTheBubble() {
        Assessment a = ThreatModel.assess(netheriteSword(), netheriteSword(), Stance.BUBBLE, Thresholds.DEFAULT);
        assertEquals(Stance.BUBBLE, a.proposed(), a.explain());
    }

    @Test
    void strengthOnTheOpponentFlipsAnEvenFight() {
        Side them = kit(20, 12, 16, WeaponKind.SWORD, 11.5, 2, 0, false, 50);
        Assessment a = ThreatModel.assess(netheriteSword(), them, Stance.BUBBLE, Thresholds.DEFAULT);
        assertTrue(a.proposed().saferThan(Stance.BUBBLE), a.explain());
    }

    @Test
    void crystalsAreABailOutForAnUnprotectedPlayer() {
        Side them = kit(20, 12, 16, WeaponKind.SWORD, 11.5, 0, 0, true, 50);
        Side me = kit(15, 0, 0, WeaponKind.SWORD, 6, 0, 0, false, 50);
        Assessment a = ThreatModel.assess(me, them, Stance.RUSH, Thresholds.DEFAULT);
        assertEquals(Stance.RETREAT, a.proposed(), a.explain());
    }

    @Test
    void lowHealthWithoutTotemsBails() {
        Side me = new Side(5, 0, 20, 12, 16, 0, 0, 0, 0, 0, WeaponKind.SWORD, 11.5, 1.6, 0, false, 0, false, false, 50, true, false, false);
        Assessment a = ThreatModel.assess(me, ironSword(), Stance.RUSH, Thresholds.DEFAULT);
        assertTrue(a.bail());
        assertEquals(Stance.RETREAT, a.proposed());
    }

    @Test
    void axeIgnoresShieldAndMaceAddsSmashDamage() {
        Side shielded = new Side(20, 0, 20, 12, 16, 0, 0, 0, 0, 0, WeaponKind.SWORD, 8, 1.6, 0, true, 0, false, false, 50, true, false, false);
        Side axe = kit(20, 12, 16, WeaponKind.AXE, 10, 0, 0, false, 50);
        Side sword = kit(20, 12, 16, WeaponKind.SWORD, 10, 0, 0, false, 50);
        assertTrue(ThreatModel.dps(axe, shielded) / ThreatModel.dps(sword, shielded) > 1.0 / 1.6);
        Side mace = kit(20, 12, 16, WeaponKind.MACE, 6, 0, 0, false, 50);
        Side maceDensity = new Side(20, 0, 20, 12, 16, 0, 0, 0, 0, 0, WeaponKind.MACE, 6, 0.6, 5, false, 0, false, false, 50, true, false, false);
        assertTrue(ThreatModel.dps(maceDensity, sword) > ThreatModel.dps(mace, sword));
    }

    @Test
    void regenerationAndPingMatter() {
        Side regen = new Side(20, 0, 20, 12, 16, 0, 0, 0, 0, 2, WeaponKind.SWORD, 11.5, 1.6, 0, false, 0, false, false, 50, true, false, false);
        assertTrue(ThreatModel.timeToKill(ironSword(), regen) > ThreatModel.timeToKill(ironSword(), netheriteSword()));
        Side laggy = kit(20, 12, 16, WeaponKind.SWORD, 11.5, 0, 0, false, 300);
        assertTrue(ThreatModel.dps(laggy, netheriteSword()) < ThreatModel.dps(netheriteSword(), netheriteSword()));
    }

    @Test
    void upgradesNeedMarginAndGateHoldsTime() {
        // ratio just above bubbleRatio but below bubbleRatio * 1.1 does not upgrade from KITE
        Thresholds t = new Thresholds(1.5, 1.0, 0.7, 6, 3, 0.1);
        Side me = netheriteSword();
        Assessment a = ThreatModel.assess(me, me, Stance.KITE, t);
        assertNotEquals(Stance.RUSH, a.proposed());
        StanceGate g = new StanceGate();
        g.reset(Stance.BUBBLE);
        assertEquals(Stance.BUBBLE, g.offer(Stance.RUSH, false, 3, 1));
        assertEquals(Stance.BUBBLE, g.offer(Stance.RUSH, false, 3, 1));
        assertEquals(Stance.RUSH, g.offer(Stance.RUSH, false, 3, 1));
        assertEquals(Stance.KITE, g.offer(Stance.KITE, false, 3, 1));
        assertEquals(Stance.RETREAT, g.offer(Stance.RUSH, true, 3, 1));
    }
}

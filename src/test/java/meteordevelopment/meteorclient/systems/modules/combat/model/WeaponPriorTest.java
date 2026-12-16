/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WeaponPriorTest {
    private final UUID id = UUID.randomUUID();

    @Test
    void foodInHandStillAssumesTierSword() {
        WeaponPrior p = new WeaponPrior();
        WeaponPrior.Weapon w = p.assume(id, WeaponKind.FOOD, 1.0, 15, 0);
        assertEquals(WeaponKind.SWORD, w.kind());
        assertEquals(6.0, w.damage());
        assertEquals(7.0, p.assume(id, WeaponKind.NONE, 1.0, 20, 8).damage());
        assertEquals(8.0, p.assume(id, WeaponKind.PEARL, 1.0, 20, 12).damage());
    }

    @Test
    void remembersStrongestWeaponSeen() {
        WeaponPrior p = new WeaponPrior();
        p.assume(id, WeaponKind.SWORD, 8.0, 0, 0);
        WeaponPrior.Weapon w = p.assume(id, WeaponKind.FOOD, 1.0, 0, 0);
        assertEquals(WeaponKind.SWORD, w.kind());
        assertEquals(8.0, w.damage());
    }

    @Test
    void axeIsNotRatedAboveSwordOfSameTier() {
        // iron axe 9 dmg at 1.0/s (9/s) vs iron sword 6 at 1.6/s (9.6/s): the sword is the bigger threat
        WeaponPrior p = new WeaponPrior();
        p.assume(id, WeaponKind.AXE, 9.0, 15, 0);
        WeaponPrior.Weapon w = p.assume(id, WeaponKind.FOOD, 1.0, 15, 0);
        assertEquals(WeaponKind.SWORD, w.kind());
        assertEquals(6.0, w.damage());
        // a sharpened axe outranks the tier sword
        p.assume(id, WeaponKind.AXE, 12.0, 15, 0);
        assertEquals(WeaponKind.AXE, p.assume(id, WeaponKind.FOOD, 1.0, 15, 0).kind());
    }

    @Test
    void heldStrongerWeaponWins() {
        WeaponPrior p = new WeaponPrior();
        assertEquals(10.0, p.assume(id, WeaponKind.AXE, 10.0, 0, 0).damage());
    }

    @Test
    void threatModelNoLongerReadsFoodAsHarmless() {
        WeaponPrior p = new WeaponPrior();
        WeaponPrior.Weapon w = p.assume(id, WeaponKind.FOOD, 1.0, 15, 0);
        assertTrue(w.damage() >= 6.0, "a player holding food must still be assumed to have a sword");
    }
}

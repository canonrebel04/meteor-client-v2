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
        p.assume(id, WeaponKind.AXE, 9.0, 15, 0);
        WeaponPrior.Weapon w = p.assume(id, WeaponKind.FOOD, 1.0, 15, 0);
        assertEquals(WeaponKind.AXE, w.kind());
        assertEquals(9.0, w.damage());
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

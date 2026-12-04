package meteordevelopment.meteorclient.commands.commands;

import meteordevelopment.meteorclient.systems.modules.combat.tactics.MeleeTiming;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CombatKitPresetTest {
    @Test
    void enablesOnlyItsSpecialty() {
        assertEquals(MeleeTiming.Tap.W_TAP, CombatKitPreset.SWORD.tap);
        assertFalse(CombatKitPreset.SWORD.explosives || CombatKitPreset.SWORD.maceLaunch);
        assertEquals(MeleeTiming.Tap.NONE, CombatKitPreset.CRYSTAL.tap);
        assertTrue(CombatKitPreset.CRYSTAL.explosives);
        assertFalse(CombatKitPreset.CRYSTAL.maceLaunch);
        assertEquals(MeleeTiming.Tap.NONE, CombatKitPreset.MACE.tap);
        assertTrue(CombatKitPreset.MACE.maceLaunch);
        assertFalse(CombatKitPreset.MACE.explosives);
    }
}

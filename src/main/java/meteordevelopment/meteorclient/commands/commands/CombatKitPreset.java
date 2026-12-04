package meteordevelopment.meteorclient.commands.commands;

import meteordevelopment.meteorclient.systems.modules.combat.tactics.MeleeTiming;

// Kit preferences, not target filters or weapon locks.
enum CombatKitPreset {
    SWORD(MeleeTiming.Tap.W_TAP, false, false),
    CRYSTAL(MeleeTiming.Tap.NONE, true, false),
    MACE(MeleeTiming.Tap.NONE, false, true);

    final MeleeTiming.Tap tap;
    final boolean explosives;
    final boolean maceLaunch;

    CombatKitPreset(MeleeTiming.Tap tap, boolean explosives, boolean maceLaunch) {
        this.tap = tap;
        this.explosives = explosives;
        this.maceLaunch = maceLaunch;
    }
}

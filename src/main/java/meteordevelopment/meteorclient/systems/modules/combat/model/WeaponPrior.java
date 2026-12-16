/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * What melee weapon another player should be assumed to fight with.
 *
 * <p>The threat model used to read an opponent's damage off whatever was in their hand at that moment. A player
 * holding food, a pearl, a golden apple, a block or nothing scored about 1 raw damage, so their DPS came out near
 * 0.15 and the fight looked like a free win; a tick later they swapped to a sword and dealt 6-7 DPS (the Dec 14
 * server death). A hotbar swap is instant, so a player's threat is the best weapon they are known or likely to
 * carry: the highest-DPS one seen in their hand this session, or else a sword matching their armour tier.
 */
public final class WeaponPrior {
    public record Weapon(WeaponKind kind, double damage) {}

    private final Map<UUID, Weapon> best = new HashMap<>();

    /** Sword a player in this armour is assumed to carry (remote inventories are not visible). */
    public static Weapon tierSword(double armor, double toughness) {
        if (toughness >= 10) return new Weapon(WeaponKind.SWORD, 8.0); // netherite set
        if (armor >= 18) return new Weapon(WeaponKind.SWORD, 7.0);     // diamond-ish
        return new Weapon(WeaponKind.SWORD, 6.0);                       // iron sword floor, also for unarmoured players
    }

    /** Remember the weapon a player is holding now if it is the strongest melee weapon seen from them. */
    public void observe(UUID id, WeaponKind kind, double damage) {
        if (id == null || !kind.melee()) return;
        Weapon prev = best.get(id);
        if (prev == null || rate(kind, damage) > rate(prev.kind(), prev.damage())) best.put(id, new Weapon(kind, damage));
    }

    /**
     * Weapon to assume for a player holding {@code heldKind}/{@code heldDamage}: the held weapon when it is melee and
     * at least as strong as anything else known, otherwise the best seen or the armour-tier sword.
     */
    public Weapon assume(UUID id, WeaponKind heldKind, double heldDamage, double armor, double toughness) {
        observe(id, heldKind, heldDamage);
        Weapon w = tierSword(armor, toughness);
        Weapon seen = id == null ? null : best.get(id);
        if (seen != null && rate(seen.kind(), seen.damage()) >= rate(w.kind(), w.damage())) w = seen;
        if (heldKind.melee() && rate(heldKind, heldDamage) >= rate(w.kind(), w.damage())) w = new Weapon(heldKind, heldDamage);
        return w;
    }

    /**
     * Damage per second at full cooldown: an axe hits harder than a sword but swings slower, so a 9-damage axe
     * (9/s) is not a bigger threat than a 6-damage sword (9.6/s). Ranking by raw hit damage over-rated axe users.
     */
    static double rate(WeaponKind kind, double damage) {
        return damage * ThreatModel.defaultAttacksPerSecond(kind);
    }

    public void clear() {
        best.clear();
    }
}

/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

/**
 * Threat assessment used before and during a fight: estimates both sides' effective DPS and time-to-kill from gear,
 * enchants, effects, totems, crystals and ping, then picks an engagement stance. Pure math so it can be unit tested.
 *
 * <p>MatchupAssessment's verdict only decided engage-or-flee and ignored crits, mace smashes, axe shield-disable,
 * regeneration, crystals and ping; the movement code then traded hits whenever we had a shield and 14+ HP, no matter
 * how hard the opponent hit. This model drives the stance (RUSH / BUBBLE / KITE / RETREAT) instead.
 */
public final class ThreatModel {
    private ThreatModel() {
    }

    /** Ordered from safest to most aggressive. */
    public enum Stance {
        RETREAT, KITE, BUBBLE, RUSH;

        public boolean saferThan(Stance other) {
            return ordinal() < other.ordinal();
        }
    }

    /** One fighter's kit as seen by the client. */
    public record Side(
        double health,
        double absorption,
        double armor,
        double toughness,
        int protectionEpf,
        int blastProtectionEpf,
        int resistance,
        int strength,
        int weakness,
        int regeneration,
        WeaponKind weapon,
        double weaponDamage,     // raw per-hit damage of the held weapon including sharpness
        double attacksPerSecond, // full-cooldown swing rate (sword 1.6, axe ~1.0, mace 0.6)
        int density,
        boolean shield,
        int totems,
        boolean gaps,
        boolean crystals,        // carries end crystals or charged anchors
        int pingMs,
        boolean player,
        boolean hasRanged,
        boolean fasterThanOther
    ) {
    }

    /** Tunables; defaults match the Combat Mode settings. */
    public record Thresholds(double rushRatio, double bubbleRatio, double kiteRatio, double bailHealth, double bailTtkSeconds,
                             double upgradeMargin) {
        public static final Thresholds DEFAULT = new Thresholds(1.5, 0.95, 0.7, 6.0, 3.0, 0.1);
    }

    public record Assessment(double myDps, double theirDps, double myTtk, double theirTtk, double ratio, boolean bail,
                             Stance proposed, String reason) {
        public String explain() {
            return String.format("stance=%s myDPS=%.2f theirDPS=%.2f I kill in %.1fs, they kill me in %.1fs (ratio %.2f)%s - %s",
                proposed, myDps, theirDps, myTtk, theirTtk, ratio, bail ? " BAIL" : "", reason);
        }
    }

    // Typical player behaviour assumptions
    static final double PLAYER_CRIT_RATE = 0.6;
    static final double PLAYER_HIT_RATE = 0.85;
    static final double MOB_HIT_RATE = 0.7;
    static final double MACE_SMASH_RATE = 0.35;
    static final double CRYSTAL_RAW = 12.0;
    static final double CRYSTALS_PER_SECOND = 1.5;

    /** Default full-cooldown swing rate for a held weapon (remote players' ATTACK_SPEED attribute is not synced). */
    public static double defaultAttacksPerSecond(WeaponKind kind) {
        return switch (kind) {
            case SWORD -> 1.6;
            case AXE -> 1.0;
            case MACE -> 0.6;
            case TRIDENT -> 1.1;
            case SPEAR -> 1.0;
            default -> 4.0;
        };
    }

    /** Effective damage per second {@code a} deals to {@code d}. */
    public static double dps(Side a, Side d) {
        double raw = Math.max(0.5, a.weaponDamage() + 3.0 * a.strength() - 4.0 * a.weakness());
        boolean critCapable = a.player() && a.weapon() != WeaponKind.TRIDENT && !a.weapon().ranged();
        double crit = critCapable ? 1.0 + 0.5 * PLAYER_CRIT_RATE : 1.0;
        double hitRaw = raw * crit;
        if (a.weapon() == WeaponKind.MACE) {
            // smash attack: +4/block for the first 3 blocks of fall, density adds 0.5/block (assume a 3-block drop)
            hitRaw += MACE_SMASH_RATE * (12.0 + 1.5 * a.density());
        }
        double hit = EffectiveDamage.effectiveHitDamage(hitRaw, d.armor(), d.toughness(), Math.min(20, d.protectionEpf()), d.resistance());
        // invulnerability frames cap landed hits at 2/s
        double swings = Math.max(0.3, Math.min(2.0, a.attacksPerSecond()));
        double accuracy = a.player() ? PLAYER_HIT_RATE : MOB_HIT_RATE;
        double shieldMult = 1.0;
        if (d.shield()) shieldMult = a.weapon() == WeaponKind.AXE ? 1.0 : 0.6; // axes disable shields for 5 s
        double dps = hit * swings * accuracy * shieldMult;
        if (a.crystals() && a.player()) {
            double crystalHit = EffectiveDamage.effectiveHitDamage(CRYSTAL_RAW, d.armor(), d.toughness(),
                Math.min(20, d.protectionEpf() + d.blastProtectionEpf()), d.resistance());
            dps += crystalHit * CRYSTALS_PER_SECOND;
        }
        // higher latency than the opponent costs trades (late hits, late reactions)
        int pingGap = Math.max(0, a.pingMs() - d.pingMs());
        dps *= 1.0 - Math.min(0.25, pingGap / 800.0);
        return Math.max(0.05, dps);
    }

    /** Health regained per second from Regeneration. */
    public static double regenPerSecond(Side s) {
        if (s.regeneration() <= 0) return 0;
        return 0.4 * Math.pow(2, Math.min(4, s.regeneration()) - 1);
    }

    /** Effective HP: health, absorption, each totem (~1 HP + 4 absorption + regen burst) and a golden apple reserve. */
    public static double effectiveHp(Side s) {
        return Math.max(0, s.health()) + Math.max(0, s.absorption()) + 10.0 * Math.max(0, s.totems()) + (s.gaps() ? 8.0 : 0.0);
    }

    public static double timeToKill(Side attacker, Side defender) {
        double net = dps(attacker, defender) - regenPerSecond(defender);
        if (net <= 0.05) return 999.0;
        return Math.min(999.0, effectiveHp(defender) / net);
    }

    /**
     * Assess and propose a stance. {@code current} is the stance in force; leaving it for a more aggressive one needs the
     * ratio to clear the threshold by {@link Thresholds#upgradeMargin()} (hysteresis), while safer stances apply at once.
     */
    public static Assessment assess(Side me, Side them, Stance current, Thresholds t) {
        double myDps = dps(me, them);
        double theirDps = dps(them, me);
        double myTtk = timeToKill(me, them);
        double theirTtk = timeToKill(them, me);
        double ratio = theirTtk / Math.max(0.05, myTtk);

        double hp = me.health() + me.absorption();
        if ((hp <= t.bailHealth() && me.totems() == 0) || theirTtk <= t.bailTtkSeconds()) {
            String why = theirTtk <= t.bailTtkSeconds() ? String.format("they can kill me in %.1fs", theirTtk) : "low health and no totems";
            return new Assessment(myDps, theirDps, myTtk, theirTtk, ratio, true, Stance.RETREAT, why);
        }

        Stance cur = current == null ? Stance.BUBBLE : current;
        Stance proposed;
        String reason;
        if (ratio >= need(t.rushRatio(), Stance.RUSH, cur, t)) {
            proposed = Stance.RUSH;
            reason = "clearly stronger: rush";
        } else if (ratio >= need(t.bubbleRatio(), Stance.BUBBLE, cur, t)) {
            proposed = Stance.BUBBLE;
            reason = "close matchup: hold spacing and strike on full cooldown";
        } else if (ratio >= need(t.kiteRatio(), Stance.KITE, cur, t) && (me.hasRanged() || me.fasterThanOther())) {
            proposed = Stance.KITE;
            reason = "weaker up close but can kite";
        } else {
            proposed = Stance.RETREAT;
            reason = "losing trade";
        }
        return new Assessment(myDps, theirDps, myTtk, theirTtk, ratio, false, proposed, reason);
    }

    private static double need(double threshold, Stance candidate, Stance current, Thresholds t) {
        return current.saferThan(candidate) ? threshold * (1.0 + t.upgradeMargin()) : threshold;
    }
}

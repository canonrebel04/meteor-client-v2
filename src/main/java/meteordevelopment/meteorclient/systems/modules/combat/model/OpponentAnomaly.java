/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

/**
 * What the current opponent has actually shown that the gear-based threat model cannot see: hits landed on us from
 * beyond vanilla reach (Reach / KillAura), ground speed beyond a vanilla sprint (Speed II+, Speed hacks), and aerial
 * approaches (elytra, mace drops). Remote players' effects and attributes are not synced, so this is measured.
 */
public final class OpponentAnomaly {
    /** Vanilla survival entity reach is 3.0; allow for latency and hitbox interpolation. */
    public static final double REACH_SUSPECT = 3.4;
    /** Vanilla sprint on flat ground is ~0.28 b/t, sprint-jumping averages ~0.32; Speed II sprint is ~0.40. */
    public static final double SPEED_SUSPECT = 0.345;

    private int longHits;
    private double maxHitReach;
    private double speedAvg;
    private int speedSamples;

    public void reset() {
        longHits = 0;
        maxHitReach = 0;
        speedAvg = 0;
        speedSamples = 0;
    }

    /** A melee hit we took from this opponent, measured from their eyes to our hitbox. */
    public void onHitTaken(double reach) {
        if (reach <= 0 || reach > 8) return; // projectile or bogus
        maxHitReach = Math.max(maxHitReach, reach);
        if (reach > REACH_SUSPECT) longHits++;
    }

    /** Their horizontal movement this tick (blocks), sampled while they are on the ground and not riding/flying. */
    public void onGroundSpeed(double blocksPerTick) {
        if (blocksPerTick < 0 || blocksPerTick > 2.0) return; // teleports / knockback spikes
        speedSamples++;
        double a = speedSamples < 20 ? 1.0 / speedSamples : 0.05; // ~1 s EMA once warmed up
        speedAvg += (blocksPerTick - speedAvg) * a;
    }

    public boolean reachSuspect() {
        return longHits >= 2;
    }

    /** Sustained speed above a vanilla sprint: a Speed effect or a speed cheat. Out-running them will not work. */
    public boolean fasterThanVanilla() {
        return speedSamples >= 20 && speedAvg > SPEED_SUSPECT;
    }

    public double maxHitReach() {
        return maxHitReach;
    }

    public double speedAvg() {
        return speedAvg;
    }

    /**
     * Multiplier on the opponent's modelled DPS. Reach beyond ours means the bubble no longer protects us and every
     * swing of theirs can land while ours cannot: count them as hitting at full rate and half again.
     */
    public double dpsMultiplier() {
        return reachSuspect() ? 1.5 : 1.0;
    }

    /** True when a player is coming at us from above: gliding, or dropping 3+ blocks above us with a mace. */
    public static boolean aerialThreat(boolean fallFlying, double heightAboveUs, double verticalSpeed, boolean holdsMace, double horizontalDist) {
        if (horizontalDist > 24) return false;
        if (fallFlying) return true;
        return holdsMace && heightAboveUs > 3.0 && verticalSpeed < 0.05 && horizontalDist < 8;
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "maxHitReach %.2f (%d long), speed %.2f b/t%s%s", maxHitReach, longHits, speedAvg,
            reachSuspect() ? " REACH" : "", fasterThanVanilla() ? " FAST" : "");
    }
}

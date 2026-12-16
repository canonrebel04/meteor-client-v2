/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.model;

import java.util.ArrayDeque;

/**
 * Damage we actually took over a sliding window, measured from health + absorption drops (so armour, resistance,
 * blocking and unseen sources such as out-of-sight arrows or invisible players are all included), turned into a
 * time-to-death based threat in [0, 1].
 */
public final class ObservedDamage {
    /** Window the damage rate is measured over (3 s). */
    public static final int WINDOW_TICKS = 60;
    /** Time-to-death at or under which observed threat is 1. */
    public static final double TTD_CRITICAL_S = 2.0;
    /** Time-to-death at or over which observed threat is 0. */
    public static final double TTD_SAFE_S = 12.0;

    private record Hit(long tick, double amount) {}

    private final ArrayDeque<Hit> hits = new ArrayDeque<>();
    private double lastEffective = Double.NaN;
    private double total;
    private long lastHitTick = Long.MIN_VALUE / 2;

    public void reset() {
        hits.clear();
        lastEffective = Double.NaN;
        total = 0;
    }

    /**
     * Samples effective health (health + absorption) once per tick. A drop counts as damage taken; rises (regen,
     * golden apples) only move the baseline.
     */
    public void sample(long tick, double effectiveHealth) {
        if (!Double.isNaN(lastEffective) && effectiveHealth < lastEffective - 1e-3) {
            record(tick, lastEffective - effectiveHealth);
        }
        lastEffective = effectiveHealth;
    }

    /** A totem pop: the hit that would have killed us is at least the effective health we had before it. */
    public void onTotemPop(long tick) {
        if (!Double.isNaN(lastEffective)) record(tick, Math.max(lastEffective, 1.0));
    }

    public void record(long tick, double amount) {
        if (amount <= 0) return;
        hits.addLast(new Hit(tick, amount));
        total += amount;
        lastHitTick = tick;
        prune(tick);
    }

    private void prune(long tick) {
        while (!hits.isEmpty() && tick - hits.peekFirst().tick() >= WINDOW_TICKS) {
            total -= hits.removeFirst().amount();
        }
        if (hits.isEmpty()) total = 0;
    }

    /** Damage taken within the window ending at {@code tick}. */
    public double recent(long tick) {
        prune(tick);
        return Math.max(0, total);
    }

    /** Damage per second over the window. */
    public double dps(long tick) {
        return recent(tick) / (WINDOW_TICKS / 20.0);
    }

    public long ticksSinceHit(long tick) {
        return tick - lastHitTick;
    }

    /** Seconds until death at the observed rate, or +infinity when nothing hit us within the window. */
    public double timeToDeath(long tick, double effectiveHealth) {
        double dps = dps(tick);
        if (dps <= 1e-6) return Double.POSITIVE_INFINITY;
        return Math.max(0, effectiveHealth) / dps;
    }

    /**
     * 1 at or under {@link #TTD_CRITICAL_S} seconds to death, 0 at or over {@link #TTD_SAFE_S}, linear in between.
     * Each totem counts as roughly one more full health bar of time.
     */
    public double threat(long tick, double effectiveHealth, int totems) {
        double ttd = timeToDeath(tick, effectiveHealth + Math.min(totems, 2) * 20.0);
        if (Double.isInfinite(ttd)) return 0;
        double t = 1.0 - (ttd - TTD_CRITICAL_S) / (TTD_SAFE_S - TTD_CRITICAL_S);
        return Math.max(0, Math.min(1, t));
    }
}

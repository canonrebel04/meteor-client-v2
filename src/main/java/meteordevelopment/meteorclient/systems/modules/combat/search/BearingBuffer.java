/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.search;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Bearings to one target and the policy for which ones to keep, kept free of Minecraft types so it can be unit tested.
 *
 * <ul>
 *   <li>A sample taken without moving (under {@link #STILL_BLOCKS}) replaces the previous one: a changed angle from the
 *   same spot means the target moved.</li>
 *   <li>Forced resamples (strafing between server updates) are only kept every {@link #RESAMPLE_SPACING} blocks.</li>
 *   <li>When full, the interior sample closest to its predecessor is dropped, so the extremes (the baseline) survive.
 *   The old drop-oldest policy collapsed the baseline of a long strafe to its last few blocks.</li>
 *   <li>When the set is inconsistent (the target moved), only the newest sample and the one farthest from it are kept.
 *   The old keep-the-newest-two policy threw the baseline away.</li>
 * </ul>
 */
public final class BearingBuffer {
    public static final double STILL_BLOCKS = 4;
    public static final double RESAMPLE_SPACING = 8;

    private final List<Triangulator.Bearing> list = new ArrayList<>();
    private final int max;
    private final long keepMs;
    private Triangulator.@Nullable Fix fix;

    public BearingBuffer(int max, long keepMs) {
        this.max = Math.max(3, max);
        this.keepMs = keepMs;
    }

    public synchronized int size() {
        return list.size();
    }

    public synchronized List<Triangulator.Bearing> snapshot() {
        return new ArrayList<>(list);
    }

    public synchronized Triangulator.@Nullable Fix fix() {
        return fix;
    }

    public synchronized void clear() {
        list.clear();
        fix = null;
    }

    /**
     * @param force a resample with the last known yaw (no new server update): only kept once we moved far enough
     * @return the fix after adding (may be null)
     */
    public synchronized Triangulator.@Nullable Fix add(double ox, double oz, double yaw, long now, boolean force, double minBaseline) {
        list.removeIf(b -> now - b.timeMs() > keepMs);
        Triangulator.Bearing last = list.isEmpty() ? null : list.get(list.size() - 1);
        double moved = last == null ? Double.MAX_VALUE : Math.hypot(last.ox() - ox, last.oz() - oz);
        if (force) {
            if (moved < RESAMPLE_SPACING) return fix;
        } else if (moved < STILL_BLOCKS) {
            list.remove(list.size() - 1);
        }
        list.add(new Triangulator.Bearing(ox, oz, yaw, now));
        while (list.size() > max) dropDensest();

        Triangulator.Fix f = Triangulator.solve(list, Triangulator.LOCATOR_QUANTUM_RAD, minBaseline);
        if (f == null && list.size() > 2) {
            Triangulator.Bearing newest = list.get(list.size() - 1);
            Triangulator.Bearing far = list.get(0);
            for (Triangulator.Bearing b : list) {
                if (Math.hypot(b.ox() - newest.ox(), b.oz() - newest.oz()) > Math.hypot(far.ox() - newest.ox(), far.oz() - newest.oz())) far = b;
            }
            List<Triangulator.Bearing> pair = List.of(far, newest);
            Triangulator.Fix p = Triangulator.solve(pair, Triangulator.LOCATOR_QUANTUM_RAD, minBaseline);
            if (p != null) {
                list.clear();
                list.addAll(pair);
            }
            f = p;
        }
        fix = f;
        return f;
    }

    private void dropDensest() {
        int drop = 1;
        double best = Double.MAX_VALUE;
        for (int i = 1; i < list.size() - 1; i++) {
            Triangulator.Bearing a = list.get(i - 1), b = list.get(i);
            double gap = Math.hypot(a.ox() - b.ox(), a.oz() - b.oz());
            if (gap < best) {
                best = gap;
                drop = i;
            }
        }
        list.remove(drop);
    }
}

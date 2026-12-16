/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.search;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BearingBufferTest {
    /** Replays the in-game strafe that came back inconclusive: ~984 blocks out, 160-block strafe, 0.5 degree resends. */
    @Test
    void longStrafeAgainstQuantisedServerUpdatesGivesAFix() {
        double tx = 900.5, tz = -399.5;
        double sx = 2.3, sz = 10.6, ex = 68.7, ez = 156.2;
        BearingBuffer buf = new BearingBuffer(24, 90_000);
        double sent = Triangulator.yawTo(sx, sz, tx, tz);
        buf.add(sx, sz, (float) sent, 0, false, 16);
        buf.add(sx, sz, (float) sent, 0, true, 16);
        int steps = (int) (Math.hypot(ex - sx, ez - sz) / 0.25);
        long t = 0;
        for (int i = 1; i <= steps; i++) {
            double x = sx + (ex - sx) * i / steps, z = sz + (ez - sz) * i / steps;
            t += 50;
            double yaw = Triangulator.yawTo(x, z, tx, tz);
            if (Math.abs(yaw - sent) > Triangulator.LOCATOR_QUANTUM_RAD) {
                sent = (float) yaw;
                buf.add(x, z, sent, t, false, 16);
            }
            if (i % 10 == 0) buf.add(x, z, sent, t, true, 16);
        }
        buf.add(ex, ez, sent, t, true, 16);
        Triangulator.Fix f = buf.fix();
        assertNotNull(f, "strafe should give a fix");
        double err = Math.hypot(f.x() - tx, f.z() - tz);
        assertTrue(err <= f.error(), "error " + err + " should be within the estimate " + f.error());
        assertTrue(f.baseline() > 120, "baseline kept: " + f.baseline());
    }

    @Test
    void standingStillReplacesSample() {
        BearingBuffer buf = new BearingBuffer(24, 90_000);
        buf.add(0, 0, 0.1, 0, false, 16);
        buf.add(1, 1, 0.2, 10, false, 16);
        assertEquals(1, buf.size());
    }

    @Test
    void forcedResampleNeedsSpacing() {
        BearingBuffer buf = new BearingBuffer(24, 90_000);
        buf.add(0, 0, 0.1, 0, false, 16);
        buf.add(3, 0, 0.1, 10, true, 16);
        assertEquals(1, buf.size());
        buf.add(10, 0, 0.1, 20, true, 16);
        assertEquals(2, buf.size());
    }

    @Test
    void fullBufferKeepsExtremes() {
        BearingBuffer buf = new BearingBuffer(5, 90_000);
        for (int i = 0; i <= 20; i++) buf.add(i * 10, 0, 0.0001 * i, i, false, 1e9);
        var s = buf.snapshot();
        assertEquals(5, s.size());
        assertEquals(0, s.get(0).ox(), 1e-9);
        assertEquals(200, s.get(s.size() - 1).ox(), 1e-9);
    }
}

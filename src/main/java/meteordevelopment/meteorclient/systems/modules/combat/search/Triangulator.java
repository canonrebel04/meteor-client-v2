/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.search;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Least-squares intersection of bearing rays. Pure maths so it can be unit tested.
 *
 * <p>A bearing is a Minecraft yaw in radians: the direction vector is (-sin yaw, cos yaw), which matches the
 * Locator Bar azimuth the server sends (see {@code WaypointTransmitter.EntityAzimuthConnection}).
 */
public final class Triangulator {
    /** Vanilla resends an azimuth only when it moved by more than this (0.5 degrees). */
    public static final double LOCATOR_QUANTUM_RAD = 0.008726646;

    private Triangulator() {
    }

    public record Bearing(double ox, double oz, double yaw, long timeMs) {
        public double dx() {
            return -Math.sin(yaw);
        }

        public double dz() {
            return Math.cos(yaw);
        }
    }

    /**
     * @param error    estimated horizontal error radius in blocks (quantisation + residual)
     * @param baseline largest distance between observation points
     */
    public record Fix(double x, double z, double error, double baseline, int samples) {
    }

    /** Yaw (radians, Minecraft convention) pointing from (fromX, fromZ) to (toX, toZ). */
    public static double yawTo(double fromX, double fromZ, double toX, double toZ) {
        return Math.atan2(-(toX - fromX), toZ - fromZ);
    }

    public static @Nullable Fix solve(List<Bearing> bearings, double quantumRad, double minBaseline) {
        int n = bearings.size();
        if (n < 2) return null;

        double baseline = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                Bearing a = bearings.get(i), b = bearings.get(j);
                baseline = Math.max(baseline, Math.hypot(a.ox - b.ox, a.oz - b.oz));
            }
        }
        if (baseline < minBaseline) return null;

        // Minimise sum of squared perpendicular distances: sum(n n^T) p = sum(n (n . o)), n = unit normal of each ray.
        double a11 = 0, a12 = 0, a22 = 0, b1 = 0, b2 = 0;
        for (Bearing b : bearings) {
            double nx = -b.dz(), nz = b.dx();
            double c = nx * b.ox + nz * b.oz;
            a11 += nx * nx;
            a12 += nx * nz;
            a22 += nz * nz;
            b1 += nx * c;
            b2 += nz * c;
        }
        double det = a11 * a22 - a12 * a12;
        if (Math.abs(det) < 1e-9 * n * n) return null; // (near) parallel rays

        double x = (b1 * a22 - b2 * a12) / det;
        double z = (a11 * b2 - a12 * b1) / det;

        double sq = 0, cx = 0, cz = 0;
        for (Bearing b : bearings) {
            double vx = x - b.ox, vz = z - b.oz;
            double along = vx * b.dx() + vz * b.dz();
            if (along < 0) return null; // intersection behind an observer: inconsistent / target moved
            double perp = vx * -b.dz() + vz * b.dx();
            sq += perp * perp;
            cx += b.ox;
            cz += b.oz;
        }
        cx /= n;
        cz /= n;
        double rms = Math.sqrt(sq / n);
        double dist = Math.hypot(x - cx, z - cz);
        // Opposite worst-case quantisation at both ends of the baseline: 2 * D^2 * dtheta / b.
        double quantErr = 2 * dist * dist * quantumRad / Math.max(1.0, baseline);
        return new Fix(x, z, Math.max(4.0, quantErr + 2 * rms), baseline, n);
    }
}

/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm.net;

/**
 * Formation slot math. Offsets are in the leader's local frame: +x = leader's right, +z = forward.
 * {@link #toWorld} rotates them by the leader yaw (Minecraft yaw: 0 = +Z/south, 90 = -X/west).
 */
public enum SwarmFormation {
    Line, Column, Wedge, Circle, Grid;

    /** @return {right, forward} offset in blocks for slot {@code i} of {@code n}. */
    public double[] slot(int i, int n, double spacing) {
        n = Math.max(n, 1);
        return switch (this) {
            case Line -> new double[]{(i - (n - 1) / 2.0) * spacing, -spacing};
            case Column -> new double[]{0, -(i + 1) * spacing};
            case Wedge -> {
                int rank = i / 2 + 1;
                int side = (i % 2 == 0) ? -1 : 1;
                yield new double[]{side * rank * spacing, -rank * spacing};
            }
            case Circle -> {
                double r = Math.max(spacing, n * spacing / (2 * Math.PI));
                double a = 2 * Math.PI * i / n;
                yield new double[]{r * Math.sin(a), r * Math.cos(a)};
            }
            case Grid -> {
                int cols = (int) Math.ceil(Math.sqrt(n));
                int row = i / cols, col = i % cols;
                yield new double[]{(col - (cols - 1) / 2.0) * spacing, -(row + 1) * spacing};
            }
        };
    }

    /**
     * Converts a local {right, forward} offset to a world {dx, dz} for a leader facing {@code yawDeg}.
     * Yaw is snapped to 45 degrees so bots don't reshuffle every time the leader glances around.
     */
    public static double[] toWorld(double[] local, float yawDeg, boolean rotate) {
        if (!rotate) return new double[]{local[0], local[1]};
        double snapped = Math.round(yawDeg / 45.0) * 45.0;
        double rad = Math.toRadians(snapped);
        // forward vector for MC yaw: (-sin, cos); right vector: (-cos, -sin)
        double fx = -Math.sin(rad), fz = Math.cos(rad);
        double rx = -Math.cos(rad), rz = -Math.sin(rad);
        return new double[]{local[0] * rx + local[1] * fx, local[0] * rz + local[1] * fz};
    }

    public static SwarmFormation byName(String s) {
        for (SwarmFormation f : values()) if (f.name().equalsIgnoreCase(s)) return f;
        return null;
    }
}

package meteordevelopment.meteorclient.systems.modules.combat.search;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class TriangulatorTest {
    /** Vanilla's EntityAzimuthConnection angle: atan2 of (receiver - source).rotateClockwise90(). */
    private static float vanillaAzimuth(Vec3 receiver, Vec3 source) {
        Vec3 direction = receiver.subtract(source).rotateClockwise90();
        return (float) Mth.atan2(direction.z(), direction.x());
    }

    @Test
    void vanillaAzimuthIsMinecraftYawTowardsTarget() {
        Random r = new Random(1);
        for (int i = 0; i < 200; i++) {
            Vec3 me = new Vec3(r.nextInt(4000) - 2000, 64, r.nextInt(4000) - 2000);
            Vec3 them = new Vec3(r.nextInt(4000) - 2000, 70, r.nextInt(4000) - 2000);
            double vanilla = vanillaAzimuth(me, them);
            double ours = Triangulator.yawTo(me.x, me.z, them.x, them.z);
            assertEquals(0, Mth.wrapDegrees(Math.toDegrees(vanilla - ours)), 1e-3);
            // and the direction vector (-sin yaw, cos yaw) points at the target
            Triangulator.Bearing b = new Triangulator.Bearing(me.x, me.z, vanilla, 0);
            double len = Math.hypot(them.x - me.x, them.z - me.z);
            assertEquals((them.x - me.x) / len, b.dx(), 1e-4);
            assertEquals((them.z - me.z) / len, b.dz(), 1e-4);
        }
        // south (+z) is yaw 0
        assertEquals(0, vanillaAzimuth(Vec3.ZERO, new Vec3(0, 0, 100)), 1e-6);
    }

    @Test
    void twoExactBearingsIntersect() {
        double tx = 900, tz = -400;
        var b1 = new Triangulator.Bearing(0, 0, Triangulator.yawTo(0, 0, tx, tz), 0);
        var b2 = new Triangulator.Bearing(0, 100, Triangulator.yawTo(0, 100, tx, tz), 0);
        Triangulator.Fix f = Triangulator.solve(List.of(b1, b2), Triangulator.LOCATOR_QUANTUM_RAD, 16);
        assertNotNull(f);
        assertEquals(tx, f.x(), 1e-6);
        assertEquals(tz, f.z(), 1e-6);
        assertEquals(100, f.baseline(), 1e-9);
    }

    @Test
    void quantisedBearingsStayWithinReportedError() {
        double tx = 1200, tz = 300;
        Random r = new Random(7);
        var list = new java.util.ArrayList<Triangulator.Bearing>();
        for (int i = 0; i <= 8; i++) {
            double ox = 0, oz = i * 16; // 128 block strafe
            double yaw = Triangulator.yawTo(ox, oz, tx, tz);
            yaw += (r.nextDouble() * 2 - 1) * Triangulator.LOCATOR_QUANTUM_RAD; // server only resends on > 0.5 deg change
            list.add(new Triangulator.Bearing(ox, oz, yaw, 0));
        }
        Triangulator.Fix f = Triangulator.solve(list, Triangulator.LOCATOR_QUANTUM_RAD, 16);
        assertNotNull(f);
        assertTrue(Math.hypot(f.x() - tx, f.z() - tz) <= f.error(), "error " + Math.hypot(f.x() - tx, f.z() - tz) + " > " + f.error());
    }

    @Test
    void rejectsShortBaselineParallelAndBehind() {
        var a = new Triangulator.Bearing(0, 0, 0, 0);
        assertNull(Triangulator.solve(List.of(a, new Triangulator.Bearing(0, 4, 0.1, 0)), Triangulator.LOCATOR_QUANTUM_RAD, 16));
        assertNull(Triangulator.solve(List.of(a, new Triangulator.Bearing(50, 0, 0, 0)), Triangulator.LOCATOR_QUANTUM_RAD, 16));
        // rays diverge: intersection lies behind both observers
        var l = new Triangulator.Bearing(0, 0, Math.toRadians(20), 0);
        var rgt = new Triangulator.Bearing(100, 0, Math.toRadians(-20), 0);
        assertNull(Triangulator.solve(List.of(l, rgt), Triangulator.LOCATOR_QUANTUM_RAD, 16));
    }
}

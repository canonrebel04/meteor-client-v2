package meteordevelopment.meteorclient.systems.modules.combat.search;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.waypoints.TrackedWaypoint;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.core.Vec3i;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LocatorFeedDecodeTest {
    private final UUID id = UUID.fromString("0f0e0d0c-0b0a-0908-0706-050403020100");

    @Test
    void decodesAllThreeTiersAndUntrack() {
        var exact = LocatorFeed.decode(TrackedWaypoint.setPosition(id, new Waypoint.Icon(), new Vec3i(123, -45, -6789)));
        assertNotNull(exact);
        assertEquals(1, exact.type());
        assertEquals(123, exact.a());
        assertEquals(-45, exact.b());
        assertEquals(-6789, exact.c());
        assertEquals(id, exact.id());

        var chunk = LocatorFeed.decode(TrackedWaypoint.setChunk(id, new Waypoint.Icon(), new ChunkPos(-12, 34)));
        assertNotNull(chunk);
        assertEquals(2, chunk.type());
        assertEquals(-12, chunk.a());
        assertEquals(34, chunk.b());

        var az = LocatorFeed.decode(TrackedWaypoint.setAzimuth(id, new Waypoint.Icon(), 1.25f));
        assertNotNull(az);
        assertEquals(3, az.type());
        assertEquals(1.25f, az.angle());

        var gone = LocatorFeed.decode(TrackedWaypoint.empty(id));
        assertNotNull(gone);
        assertEquals(0, gone.type());
    }
}

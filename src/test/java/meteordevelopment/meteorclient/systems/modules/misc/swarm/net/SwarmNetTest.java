package meteordevelopment.meteorclient.systems.modules.misc.swarm.net;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SwarmNetTest {
    record T(String name, String role, String group, boolean busy) implements SwarmSelector.Target {}

    @Test
    void linkParsing() {
        SwarmLink l = SwarmLink.parse("swarm://100.64.1.2:7000#abcd-efgh-jkmn");
        assertEquals("100.64.1.2", l.host());
        assertEquals(7000, l.port());
        assertEquals("abcd-efgh-jkmn", l.token());
        assertEquals("swarm://100.64.1.2:7000#abcd-efgh-jkmn", l.toString());
        assertEquals("swarm://100.64.1.2:7000#****", l.redacted());

        SwarmLink bare = SwarmLink.parse("cachy");
        assertEquals("cachy", bare.host());
        assertEquals(SwarmProtocol.DEFAULT_PORT, bare.port());
        assertEquals("", bare.token());

        SwarmLink v6 = SwarmLink.parse("[fd7a:115c::1]:6969#tok");
        assertEquals("fd7a:115c::1", v6.host());
        assertEquals("swarm://[fd7a:115c::1]:6969#tok", v6.toString());

        assertThrows(IllegalArgumentException.class, () -> SwarmLink.parse("host:99999"));
        assertThrows(IllegalArgumentException.class, () -> SwarmLink.parse("swarm://#tok"));
    }

    @Test
    void hmacAuth() {
        String token = SwarmProtocol.newToken();
        assertTrue(token.matches("[a-z2-9]{4}-[a-z2-9]{4}-[a-z2-9]{4}"));
        String nonce = SwarmProtocol.newNonce();
        String mac = SwarmProtocol.mac(token, nonce, "Bot1");
        assertTrue(SwarmProtocol.verify(token, nonce, "Bot1", mac));
        // forgiving input: case and dashes don't matter
        assertTrue(SwarmProtocol.verify(token.toUpperCase().replace("-", " "), nonce, "Bot1", mac));
        assertFalse(SwarmProtocol.verify(token, nonce, "Bot2", mac), "mac is bound to the name");
        assertFalse(SwarmProtocol.verify(token, SwarmProtocol.newNonce(), "Bot1", mac), "mac is bound to the nonce (no replay)");
        assertFalse(SwarmProtocol.verify("wrong-token-xxx", nonce, "Bot1", mac));
        assertFalse(SwarmProtocol.verify(token, nonce, "Bot1", null));
    }

    @Test
    void selectors() {
        T a = new T("Miner1", "miner", "alpha", true);
        T b = new T("Guard1", "guard", "alpha", false);
        T c = new T("Scout", "", "beta", false);
        assertTrue(SwarmSelector.matches("all", a));
        assertTrue(SwarmSelector.matches("", a));
        assertTrue(SwarmSelector.matches("miner1", a));
        assertFalse(SwarmSelector.matches("miner1", b));
        assertTrue(SwarmSelector.matches("role:guard", b));
        assertTrue(SwarmSelector.matches("group:alpha", a) && SwarmSelector.matches("group:alpha", b));
        assertFalse(SwarmSelector.matches("group:alpha", c));
        assertTrue(SwarmSelector.matches("Mi*", a));
        assertTrue(SwarmSelector.matches("idle", b) && !SwarmSelector.matches("idle", a));
        assertTrue(SwarmSelector.matches("busy", a));
        assertTrue(SwarmSelector.matches("Scout,role:miner", a) && SwarmSelector.matches("Scout,role:miner", c));
        assertFalse(SwarmSelector.matches("Scout,role:miner", b));
        assertTrue(SwarmSelector.matches("!Scout", a) && !SwarmSelector.matches("!Scout", c));
        assertFalse(SwarmSelector.matches("group:alpha,!role:guard", b));
        assertFalse(SwarmSelector.matches("!Scout,Miner1", b), "order of negation doesn't widen the selection");
        assertEquals("all", SwarmSelector.ofNames(Set.of()));
    }

    @Test
    void formations() {
        // Leader facing south (yaw 0): forward = +Z, right = -X.
        double[] behind = SwarmFormation.toWorld(new double[]{0, -3}, 0, true);
        assertEquals(0, behind[0], 1e-9);
        assertEquals(-3, behind[1], 1e-9);
        double[] right = SwarmFormation.toWorld(new double[]{2, 0}, 0, true);
        assertEquals(-2, right[0], 1e-9);
        // Facing west (yaw 90): forward = -X.
        double[] fwdWest = SwarmFormation.toWorld(new double[]{0, 5}, 90, true);
        assertEquals(-5, fwdWest[0], 1e-9);
        assertEquals(0, fwdWest[1], 1e-9);
        // Yaw snapping: 100 deg behaves like 90.
        assertArrayEquals(fwdWest, SwarmFormation.toWorld(new double[]{0, 5}, 100, true), 1e-9);
        // Fixed orientation ignores yaw.
        assertArrayEquals(new double[]{1, 2}, SwarmFormation.toWorld(new double[]{1, 2}, 123, false), 1e-9);

        // Every formation gives distinct slots.
        for (SwarmFormation f : SwarmFormation.values()) {
            int n = 7;
            for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) {
                double[] si = f.slot(i, n, 3), sj = f.slot(j, n, 3);
                assertTrue(Math.hypot(si[0] - sj[0], si[1] - sj[1]) > 1.0, f + " slots " + i + "/" + j + " overlap");
            }
        }
        assertEquals(SwarmFormation.Wedge, SwarmFormation.byName("WEDGE"));
        assertNull(SwarmFormation.byName("blob"));
    }

    @Test
    void channelRoundTripAndOrdering() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Socket accepted = server.accept();

            LinkedBlockingQueue<JsonObject> got = new LinkedBlockingQueue<>();
            CountDownLatch closed = new CountDownLatch(1);
            SwarmChannel a = new SwarmChannel(client, "a");
            SwarmChannel b = new SwarmChannel(accepted, "b").onFrame(got::add).onClose(r -> closed.countDown());
            a.start();
            b.start();

            // The old implementation had a single overwrite-able slot; 500 rapid frames must all arrive in order.
            for (int i = 0; i < 500; i++) {
                JsonObject f = new JsonObject();
                f.addProperty("t", "cmd");
                f.addProperty("id", i);
                f.addProperty("line", "swarm goto " + i + " 0 \u00e9\u4e2d"); // non-ASCII survives
                assertTrue(a.send(f));
            }
            for (int i = 0; i < 500; i++) {
                JsonObject f = got.poll(5, TimeUnit.SECONDS);
                assertNotNull(f, "frame " + i + " missing");
                assertEquals(i, f.get("id").getAsInt());
                assertTrue(f.get("line").getAsString().endsWith("\u00e9\u4e2d"));
            }

            a.close("test done");
            assertTrue(closed.await(5, TimeUnit.SECONDS), "peer notices the close");
            assertTrue(b.isClosed());
            assertFalse(a.send(new JsonObject()));
        }
    }

    @Test
    void channelSkipsGarbageAndOversizedFramesClose() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
            Socket accepted = server.accept();
            LinkedBlockingQueue<JsonObject> got = new LinkedBlockingQueue<>();
            LinkedBlockingQueue<String> reasons = new LinkedBlockingQueue<>();
            SwarmChannel b = new SwarmChannel(accepted, "b").onFrame(got::add).onClose(reasons::add);
            b.start();

            var out = client.getOutputStream();
            out.write("not json\n{broken\n{\"t\":\"ping\"}\n".getBytes());
            out.flush();
            JsonObject f = got.poll(5, TimeUnit.SECONDS);
            assertNotNull(f);
            assertEquals("ping", f.get("t").getAsString());

            byte[] huge = new byte[SwarmProtocol.MAX_FRAME_CHARS + 10];
            java.util.Arrays.fill(huge, (byte) 'a');
            out.write(huge);
            out.flush();
            assertEquals("frame too large", reasons.poll(5, TimeUnit.SECONDS));
            client.close();
        }
    }
}

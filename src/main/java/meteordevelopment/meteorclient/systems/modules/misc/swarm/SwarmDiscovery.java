/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmProtocol;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * Finds swarm hosts without typing IPs:
 * <ol>
 *   <li><b>LAN</b>: listens for the host's multicast beacon ({@value SwarmProtocol#MULTICAST_GROUP}).</li>
 *   <li><b>Tailscale</b>: Tailscale has no broadcast/multicast, so we ask the local {@code tailscale status --json}
 *       for online peers and probe each one's swarm port for a {@code hello} frame.</li>
 *   <li><b>Localhost</b>: probes 127.0.0.1 (several clients on one PC).</li>
 * </ol>
 */
public final class SwarmDiscovery {
    public record Found(String name, String host, int port, String source, boolean auth, int workers) {
        public String key() {
            return host + ":" + port;
        }
    }

    /** Last scan results; GUI and chat read this. */
    public static final Map<String, Found> RESULTS = new ConcurrentHashMap<>();
    public static volatile boolean scanning;
    public static volatile String lastError = "";

    private SwarmDiscovery() {}

    /** Starts a background scan (no-op if one is running). {@code onDone} runs on the scan thread. */
    public static void scan(int port, int discoveryPort, int durationMs, boolean useTailscale, Runnable onDone) {
        if (scanning) return;
        scanning = true;
        RESULTS.clear();
        lastError = "";
        Thread t = new Thread(() -> {
            try {
                ExecutorService pool = Executors.newFixedThreadPool(16, r -> {
                    Thread th = new Thread(r, "Swarm-Probe");
                    th.setDaemon(true);
                    return th;
                });
                List<Future<?>> jobs = new ArrayList<>();
                jobs.add(pool.submit(() -> listenBeacons(discoveryPort, durationMs)));
                jobs.add(pool.submit(() -> probe("127.0.0.1", port, "localhost")));
                if (useTailscale) {
                    for (String[] peer : tailscalePeers()) {
                        jobs.add(pool.submit(() -> probe(peer[0], port, "tailscale:" + peer[1])));
                    }
                }
                for (Future<?> f : jobs) {
                    try {
                        f.get(durationMs + 3000L, TimeUnit.MILLISECONDS);
                    } catch (Exception ignored) {
                    }
                }
                pool.shutdownNow();
            } finally {
                scanning = false;
                if (onDone != null) onDone.run();
            }
        }, "Swarm-Discovery");
        t.setDaemon(true);
        t.start();
    }

    private static void listenBeacons(int discoveryPort, int durationMs) {
        try (MulticastSocket sock = new MulticastSocket(null)) {
            sock.setReuseAddress(true);
            sock.bind(new InetSocketAddress(discoveryPort));
            InetAddress group = InetAddress.getByName(SwarmProtocol.MULTICAST_GROUP);
            boolean joined = false;
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                try {
                    if (nif.isUp() && nif.supportsMulticast()) {
                        sock.joinGroup(new InetSocketAddress(group, discoveryPort), nif);
                        joined = true;
                    }
                } catch (Exception ignored) {
                }
            }
            if (!joined) return;
            sock.setSoTimeout(250);
            long end = System.currentTimeMillis() + durationMs;
            byte[] buf = new byte[2048];
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                try {
                    JsonObject o = JsonParser.parseString(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8)).getAsJsonObject();
                    if (!SwarmProtocol.BEACON_MAGIC.equals(o.get("magic").getAsString())) continue;
                    String host = p.getAddress().getHostAddress();
                    int port = o.get("port").getAsInt();
                    Found f = new Found(o.get("name").getAsString(), host, port, "lan",
                        o.has("auth") && o.get("auth").getAsBoolean(), o.has("workers") ? o.get("workers").getAsInt() : 0);
                    RESULTS.putIfAbsent(f.key(), f);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            lastError = "LAN listen failed: " + e.getMessage();
        }
    }

    /** Connects, reads the host's hello frame, hangs up. */
    static void probe(String host, int port, String source) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 800);
            s.setSoTimeout(1500);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) return;
            JsonObject o = JsonParser.parseString(line).getAsJsonObject();
            if (!SwarmProtocol.HELLO.equals(o.get("t").getAsString())) return;
            Found f = new Found(o.get("name").getAsString(), host, port, source,
                o.has("auth") && o.get("auth").getAsBoolean(), 0);
            // A tailscale/localhost probe is more useful than the LAN beacon address when both exist.
            RESULTS.put(f.key(), f);
        } catch (Exception ignored) {
        }
    }

    /** @return [ip, hostname] for each online Tailscale peer (and self), empty if tailscale isn't available. */
    static List<String[]> tailscalePeers() {
        List<String[]> out = new ArrayList<>();
        for (String bin : new String[]{"tailscale", "/usr/bin/tailscale", "/usr/local/bin/tailscale",
            "C:\\Program Files\\Tailscale\\tailscale.exe", "/Applications/Tailscale.app/Contents/MacOS/Tailscale"}) {
            try {
                Process p = new ProcessBuilder(bin, "status", "--json").redirectErrorStream(true).start();
                String json;
                try (var is = p.getInputStream()) {
                    json = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                }
                if (!p.waitFor(4, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    continue;
                }
                JsonObject root = JsonParser.parseString(json).getAsJsonObject();
                addPeer(out, root.getAsJsonObject("Self"));
                if (root.has("Peer") && root.get("Peer").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("Peer").entrySet()) {
                        JsonObject peer = e.getValue().getAsJsonObject();
                        if (peer.has("Online") && !peer.get("Online").getAsBoolean()) continue;
                        addPeer(out, peer);
                    }
                }
                return out;
            } catch (Exception e) {
                // try next location
            }
        }
        MeteorClient.LOG.debug("Swarm discovery: tailscale CLI not found");
        return out;
    }

    private static void addPeer(List<String[]> out, JsonObject peer) {
        if (peer == null || !peer.has("TailscaleIPs")) return;
        String name = peer.has("HostName") ? peer.get("HostName").getAsString() : "?";
        for (JsonElement ip : peer.getAsJsonArray("TailscaleIPs")) {
            String s = ip.getAsString();
            if (s.contains(".")) { // prefer IPv4 (100.x)
                out.add(new String[]{s, name});
                return;
            }
        }
    }

    /** Addresses other machines can use to reach this host, for {@code .swarm link}. */
    public static List<String> localAddresses() {
        List<String> tail = new ArrayList<>(), lan = new ArrayList<>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress a : Collections.list(nif.getInetAddresses())) {
                    if (!(a instanceof Inet4Address)) continue;
                    String ip = a.getHostAddress();
                    if (ip.startsWith("100.") && isCgnat(a)) tail.add(ip);
                    else if (a.isSiteLocalAddress()) lan.add(ip);
                }
            }
        } catch (Exception ignored) {
        }
        List<String> out = new ArrayList<>(tail);
        out.addAll(lan);
        return out;
    }

    private static boolean isCgnat(InetAddress a) {
        int second = a.getAddress()[1] & 0xFF;
        return second >= 64 && second <= 127; // 100.64.0.0/10 = Tailscale range
    }
}

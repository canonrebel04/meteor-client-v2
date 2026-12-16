/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmChannel;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmFormation;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmProtocol;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmSelector;
import meteordevelopment.meteorclient.utils.player.ChatUtils;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Swarm host: accepts workers, authenticates them, fans commands out to a selection, aggregates status
 * and intel, and (optionally) announces itself on the LAN via multicast.
 */
public class SwarmHost {
    private final Swarm swarm;
    private final ServerSocket server;
    private final String token;
    private final boolean beacon;
    private final int discoveryPort;
    private final List<SwarmPeer> peers = new CopyOnWriteArrayList<>();
    private final Thread acceptThread, maintenanceThread;
    private volatile boolean running = true;
    private MulticastSocket beaconSocket;

    /** Selection used by commands typed without {@code .swarm to}. GUI sets it too. */
    public volatile String selection = "all";
    /** Temporary override while a {@code .swarm to <sel> ...} dispatch is running (game thread only). */
    private String selectionOverride;

    // Formation leader snapshot, written by the game thread every tick.
    public volatile SwarmFormation formation;
    public volatile double formationSpacing = 3;
    public volatile boolean formationRotate = true;
    private volatile double leaderX, leaderY, leaderZ;
    private volatile float leaderYaw;
    private volatile String leaderDim = "", leaderName = "";

    public SwarmHost(Swarm swarm, boolean bindAll, int port, String token, boolean beacon, int discoveryPort) throws IOException {
        this.swarm = swarm;
        this.token = token;
        this.beacon = beacon;
        this.discoveryPort = discoveryPort;
        this.server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(bindAll ? null : InetAddress.getLoopbackAddress(), port), 50);

        acceptThread = new Thread(this::acceptLoop, "Swarm-Host-Accept");
        maintenanceThread = new Thread(this::maintenanceLoop, "Swarm-Host-Maint");
        acceptThread.setDaemon(true);
        maintenanceThread.setDaemon(true);
        acceptThread.start();
        maintenanceThread.start();
    }

    public int port() {
        return server.getLocalPort();
    }

    public boolean isBoundToAll() {
        return !server.getInetAddress().isLoopbackAddress();
    }

    public boolean requiresToken() {
        return token != null && !token.isBlank();
    }

    public boolean isRunning() {
        return running && !server.isClosed();
    }

    // Accept & handshake ------------------------------------------------------------------------

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                SwarmChannel ch = new SwarmChannel(s, "host:" + s.getPort());
                SwarmPeer peer = new SwarmPeer(ch);
                ch.onFrame(f -> onFrame(peer, f)).onClose(reason -> onClosed(peer, reason));
                peers.add(peer);
                ch.start();

                JsonObject hello = new JsonObject();
                hello.addProperty("t", SwarmProtocol.HELLO);
                hello.addProperty("proto", SwarmProtocol.VERSION);
                hello.addProperty("name", hostName());
                hello.addProperty("nonce", peer.nonce);
                hello.addProperty("auth", requiresToken());
                ch.send(hello);
            } catch (IOException e) {
                if (running) MeteorClient.LOG.warn("Swarm host accept failed: {}", e.toString());
            }
        }
    }

    private void onFrame(SwarmPeer peer, JsonObject f) {
        String t = f.has("t") ? f.get("t").getAsString() : "";

        if (!peer.authed) {
            if (!t.equals(SwarmProtocol.AUTH)) return;
            String name = f.has("name") ? f.get("name").getAsString() : "";
            if (name.isBlank() || name.length() > 32) {
                deny(peer, "bad name");
                return;
            }
            if (requiresToken() && !SwarmProtocol.verify(token, peer.nonce, name, f.has("mac") ? f.get("mac").getAsString() : null)) {
                deny(peer, "wrong token");
                chat(() -> ChatUtils.warningPrefix("Swarm", "Rejected %s from %s: wrong token.", name, peer.channel.remoteAddress()));
                return;
            }
            // Same bot reconnecting: drop the stale link.
            for (SwarmPeer other : peers) {
                if (other != peer && other.authed && other.name.equalsIgnoreCase(name)) other.channel.close("replaced by new connection");
            }
            peer.name = name;
            peer.uuid = f.has("uuid") ? f.get("uuid").getAsString() : "";
            String[] rg = swarm.getAssignment(name);
            peer.role = rg[0];
            peer.group = rg[1];
            peer.authed = true;

            JsonObject w = new JsonObject();
            w.addProperty("t", SwarmProtocol.WELCOME);
            w.addProperty("id", name);
            w.addProperty("role", peer.role);
            w.addProperty("group", peer.group);
            w.addProperty("host", hostName());
            peer.channel.send(w);
            sendRoster();
            chat(() -> ChatUtils.infoPrefix("Swarm", "Worker (highlight)%s(default) joined from %s.", name, peer.channel.remoteAddress()));
            return;
        }

        switch (t) {
            case SwarmProtocol.STATUS -> {
                peer.status = f;
                peer.lastStatusAt = System.currentTimeMillis();
                ingestIntel(peer, f);
            }
            case SwarmProtocol.PONG -> {
                if (f.has("ts")) peer.pingMs = System.currentTimeMillis() - f.get("ts").getAsLong();
            }
            case SwarmProtocol.ACK -> {
                boolean ok = !f.has("ok") || f.get("ok").getAsBoolean();
                String msg = f.has("msg") ? f.get("msg").getAsString() : "";
                peer.lastAck = (ok ? "ok" : "error") + (msg.isEmpty() ? "" : ": " + msg);
                if (!ok && swarm.echoErrors()) chat(() -> ChatUtils.warningPrefix("Swarm", "%s: %s", peer.name, msg));
            }
            case SwarmProtocol.LOG -> {
                String msg = f.has("msg") ? f.get("msg").getAsString() : "";
                chat(() -> ChatUtils.infoPrefix("Swarm", "(highlight)%s(default): %s", peer.name, msg));
            }
            case SwarmProtocol.PING -> {
                JsonObject p = new JsonObject();
                p.addProperty("t", SwarmProtocol.PONG);
                if (f.has("ts")) p.add("ts", f.get("ts"));
                peer.channel.send(p);
            }
            default -> {}
        }
    }

    /** Disconnects a bot with a deny frame so its auto-reconnect stops (it can rejoin with .swarm reconnect). */
    public void kick(SwarmPeer peer) {
        deny(peer, "kicked by host");
    }

    private void deny(SwarmPeer peer, String reason) {
        JsonObject d = new JsonObject();
        d.addProperty("t", SwarmProtocol.DENY);
        d.addProperty("reason", reason);
        peer.channel.send(d);
        // Give the writer a moment to flush the deny before closing.
        new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
            }
            peer.channel.close("denied: " + reason);
        }, "Swarm-Deny").start();
    }

    private void onClosed(SwarmPeer peer, String reason) {
        peers.remove(peer);
        if (peer.authed) {
            swarm.intelReports.remove(peer.name);
            if (running) chat(() -> ChatUtils.infoPrefix("Swarm", "Worker (highlight)%s(default) disconnected (%s).", peer.name, reason));
            sendRoster();
        }
    }

    /** Status frames carry the bot's player sightings; keep the legacy intelReports map filled too. */
    private void ingestIntel(SwarmPeer peer, JsonObject status) {
        JsonObject legacy = new JsonObject();
        legacy.addProperty("type", "intel");
        legacy.addProperty("bot", peer.name);
        if (status.has("pos")) legacy.add("pos", status.get("pos"));
        if (status.has("health")) legacy.add("health", status.get("health"));
        if (status.has("food")) legacy.add("food", status.get("food"));
        if (status.has("dim")) legacy.add("dimension", status.get("dim"));
        if (status.has("players")) {
            legacy.add("players", status.get("players"));
            String dim = status.has("dim") ? status.get("dim").getAsString() : null;
            for (var el : status.getAsJsonArray("players")) {
                try {
                    SwarmShared.Contact c = SwarmShared.Contact.fromJson(el.getAsJsonObject(), peer.name, dim);
                    if (!SwarmShared.ALLIES.contains(c.name().toLowerCase(Locale.ROOT))) {
                        SwarmShared.CONTACTS.put(c.name().toLowerCase(Locale.ROOT), c);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        swarm.intelReports.put(peer.name, legacy);
    }

    // Maintenance: pings, timeouts, beacon, intel/roster/leader fan-out ------------------------

    private void maintenanceLoop() {
        long lastBeacon = 0, lastIntel = 0;
        while (running) {
            long now = System.currentTimeMillis();
            for (SwarmPeer peer : peers) {
                if (!peer.authed && now - peer.connectedAt > SwarmProtocol.HANDSHAKE_TIMEOUT_MS) {
                    peer.channel.close("handshake timeout");
                    continue;
                }
                if (now - peer.channel.lastReceived() > SwarmProtocol.DEAD_AFTER_MS) {
                    peer.channel.close("timed out");
                    continue;
                }
                if (peer.authed && now - peer.lastPingSent > SwarmProtocol.PING_INTERVAL_MS) {
                    peer.lastPingSent = now;
                    JsonObject p = new JsonObject();
                    p.addProperty("t", SwarmProtocol.PING);
                    p.addProperty("ts", now);
                    peer.channel.send(p);
                }
            }

            if (workerCount() > 0) sendLeader(); // formations + escort of the host beyond render distance

            if (now - lastIntel > 2000) {
                lastIntel = now;
                SwarmShared.pruneContacts(30_000);
                if (swarm.shareIntel()) {
                    JsonObject intel = new JsonObject();
                    intel.addProperty("t", SwarmProtocol.INTEL);
                    intel.add("contacts", SwarmShared.contactsJson());
                    broadcastAuthed(intel);
                }
            }

            if (beacon && isBoundToAll() && now - lastBeacon > 2000) {
                lastBeacon = now;
                sendBeacon();
            }

            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void sendBeacon() {
        try {
            if (beaconSocket == null) {
                beaconSocket = new MulticastSocket();
                beaconSocket.setTimeToLive(1);
                beaconSocket.setOption(StandardSocketOptions.IP_MULTICAST_LOOP, true);
            }
            JsonObject b = new JsonObject();
            b.addProperty("magic", SwarmProtocol.BEACON_MAGIC);
            b.addProperty("proto", SwarmProtocol.VERSION);
            b.addProperty("name", hostName());
            b.addProperty("port", port());
            b.addProperty("auth", requiresToken());
            b.addProperty("workers", workerCount());
            byte[] data = b.toString().getBytes(StandardCharsets.UTF_8);
            beaconSocket.send(new DatagramPacket(data, data.length, InetAddress.getByName(SwarmProtocol.MULTICAST_GROUP), discoveryPort));
        } catch (IOException e) {
            // No multicast route (e.g. offline/loopback-only box): beacon is best-effort.
        }
    }

    private void sendRoster() {
        JsonObject r = new JsonObject();
        r.addProperty("t", SwarmProtocol.ROSTER);
        JsonArray names = new JsonArray();
        names.add(hostName());
        for (SwarmPeer p : peers) if (p.authed) names.add(p.name);
        r.add("names", names);
        SwarmShared.ALLIES.clear();
        List<String> list = new ArrayList<>();
        for (var n : names) {
            SwarmShared.ALLIES.add(n.getAsString().toLowerCase(Locale.ROOT));
            list.add(n.getAsString());
        }
        if (swarm.saveMembersToFriends()) mc.execute(() -> swarm.saveMembersAsFriends(list));
        broadcastAuthed(r);
    }

    private void sendLeader() {
        JsonObject l = new JsonObject();
        l.addProperty("t", SwarmProtocol.LEADER);
        l.addProperty("name", leaderName);
        l.addProperty("x", leaderX);
        l.addProperty("y", leaderY);
        l.addProperty("z", leaderZ);
        l.addProperty("yaw", leaderYaw);
        l.addProperty("dim", leaderDim);
        l.addProperty("ts", System.currentTimeMillis());
        broadcastAuthed(l);
    }

    private void broadcastAuthed(JsonObject f) {
        for (SwarmPeer p : peers) if (p.authed) p.channel.send(f);
    }

    /** Game-thread tick: snapshot the host player for formation leader frames. */
    public void tick() {
        if (mc.player == null || mc.level == null) return;
        leaderX = mc.player.getX();
        leaderY = mc.player.getY();
        leaderZ = mc.player.getZ();
        leaderYaw = mc.player.getYRot();
        leaderDim = mc.level.dimension().identifier().toString();
        leaderName = mc.player.getName().getString();
    }

    // Command fan-out --------------------------------------------------------------------------

    public String effectiveSelection() {
        return selectionOverride != null ? selectionOverride : selection;
    }

    /** Runs {@code action} with a temporary selection (used by {@code .swarm to}). Game thread only. */
    public void withSelection(String sel, Runnable action) {
        String prev = selectionOverride;
        selectionOverride = sel;
        try {
            action.run();
        } finally {
            selectionOverride = prev;
        }
    }

    public List<SwarmPeer> selected() {
        String sel = effectiveSelection();
        List<SwarmPeer> out = new ArrayList<>();
        for (SwarmPeer p : peers) if (p.authed && SwarmSelector.matches(sel, p)) out.add(p);
        out.sort(Comparator.comparing(p -> p.name.toLowerCase(Locale.ROOT)));
        return out;
    }

    public List<SwarmPeer> matching(String sel) {
        List<SwarmPeer> out = new ArrayList<>();
        for (SwarmPeer p : peers) if (p.authed && SwarmSelector.matches(sel, p)) out.add(p);
        out.sort(Comparator.comparing(p -> p.name.toLowerCase(Locale.ROOT)));
        return out;
    }

    /** True if the effective selection matches the host itself (host role/group come from saved assignments). */
    public boolean selectionIncludesSelf() {
        String me = mc.player != null ? mc.player.getName().getString() : hostName();
        String[] rg = swarm.getAssignment(me);
        boolean busy = meteordevelopment.meteorclient.pathing.PathManagers.get().isPathing();
        SwarmSelector.Target self = new SwarmSelector.Target() {
            @Override public String name() { return me; }
            @Override public String role() { return rg[0]; }
            @Override public String group() { return rg[1]; }
            @Override public boolean busy() { return busy; }
        };
        return SwarmSelector.matches(effectiveSelection(), self);
    }

    /** Legacy entry point: forwards a {@code swarm ...} line to the current selection. */
    public void sendMessage(String line) {
        sendToSelected(line);
    }

    public int sendToSelected(String line) {
        int n = 0;
        for (SwarmPeer p : selected()) if (p.sendCommand(line) >= 0) n++;
        return n;
    }

    public void assign(SwarmPeer peer) {
        JsonObject a = new JsonObject();
        a.addProperty("t", SwarmProtocol.ASSIGN);
        a.addProperty("role", peer.role);
        a.addProperty("group", peer.group);
        peer.channel.send(a);
    }

    public List<SwarmPeer> getPeers() {
        List<SwarmPeer> out = new ArrayList<>();
        for (SwarmPeer p : peers) if (p.authed) out.add(p);
        out.sort(Comparator.comparing(p -> p.name.toLowerCase(Locale.ROOT)));
        return out;
    }

    public SwarmPeer byName(String name) {
        for (SwarmPeer p : peers) if (p.authed && p.name.equalsIgnoreCase(name)) return p;
        return null;
    }

    public int workerCount() {
        int n = 0;
        for (SwarmPeer p : peers) if (p.authed) n++;
        return n;
    }

    public int getConnectionCount() {
        return workerCount();
    }

    public void disconnect() {
        running = false;
        for (SwarmPeer p : peers) p.channel.close("host stopped");
        peers.clear();
        try {
            server.close();
        } catch (IOException ignored) {
        }
        if (beaconSocket != null) beaconSocket.close();
        acceptThread.interrupt();
        maintenanceThread.interrupt();
        swarm.intelReports.clear();
        SwarmShared.clearRuntime();
    }

    private static String hostName() {
        return mc.getUser() != null ? mc.getUser().getName() : "host";
    }

    private static void chat(Runnable r) {
        mc.execute(() -> {
            if (mc.player != null) r.run();
        });
    }
}

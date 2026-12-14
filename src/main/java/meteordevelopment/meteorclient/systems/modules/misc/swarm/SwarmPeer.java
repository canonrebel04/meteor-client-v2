/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import com.google.gson.JsonObject;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmChannel;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmProtocol;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmSelector;

import java.util.concurrent.atomic.AtomicInteger;

/** Host-side view of one connected worker. */
public class SwarmPeer implements SwarmSelector.Target {
    private static final AtomicInteger CMD_IDS = new AtomicInteger();

    public final SwarmChannel channel;
    public final String nonce = SwarmProtocol.newNonce();
    public final long connectedAt = System.currentTimeMillis();

    public volatile boolean authed;
    public volatile String name = "?";
    public volatile String uuid = "";
    public volatile String role = "";
    public volatile String group = "";
    public volatile JsonObject status;
    public volatile long lastStatusAt;
    public volatile long pingMs = -1;
    public volatile long lastPingSent;
    public volatile String lastAck = "";
    public volatile String lastCommand = "";

    public SwarmPeer(SwarmChannel channel) {
        this.channel = channel;
    }

    /** Sends a {@code swarm ...} command line. Returns the command id, or -1 if the link is down. */
    public int sendCommand(String line) {
        int id = CMD_IDS.incrementAndGet();
        JsonObject f = new JsonObject();
        f.addProperty("t", SwarmProtocol.CMD);
        f.addProperty("id", id);
        f.addProperty("line", line);
        lastCommand = line;
        return channel.send(f) ? id : -1;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String role() {
        return role;
    }

    @Override
    public String group() {
        return group;
    }

    @Override
    public boolean busy() {
        JsonObject s = status;
        return s != null && s.has("pathing") && s.get("pathing").getAsBoolean();
    }

    // Convenience accessors for GUI/chat ------------------------------------------------------

    public double num(String key, double def) {
        JsonObject s = status;
        return s != null && s.has(key) && s.get(key).isJsonPrimitive() ? s.get(key).getAsDouble() : def;
    }

    public String str(String key, String def) {
        JsonObject s = status;
        return s != null && s.has(key) && s.get(key).isJsonPrimitive() ? s.get(key).getAsString() : def;
    }

    public double[] pos() {
        JsonObject s = status;
        if (s == null || !s.has("pos")) return null;
        JsonObject p = s.getAsJsonObject("pos");
        return new double[]{p.get("x").getAsDouble(), p.get("y").getAsDouble(), p.get("z").getAsDouble()};
    }
}

/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmChannel;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmFormation;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmLink;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmProtocol;
import meteordevelopment.meteorclient.systems.modules.world.InfinityMiner;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Swarm worker: keeps a link to the host (with auto-reconnect), runs host commands on the game thread,
 * streams status, keeps formation slots and runs a local task queue.
 */
public class SwarmWorker {
    public enum State {Connecting, Authenticating, Connected, Waiting, Denied, Stopped}

    private final Swarm swarm;
    public final SwarmLink link;
    private final boolean autoReconnect;
    private final Thread connectThread;
    private volatile boolean stopped;
    private volatile SwarmChannel channel;
    public volatile State state = State.Connecting;
    public volatile String stateDetail = "";
    public volatile String hostName = "";
    public volatile String role = "", group = "";
    public volatile long nextRetryAt;
    private int attempts;

    /** Legacy {@code .swarm mine} target, consumed on the next tick. */
    public Block target;

    // Formation slot (set by "swarm slot"); leader snapshot from LEADER frames.
    public volatile double[] slot; // {right, forward}
    public volatile boolean slotRotate = true;
    private volatile double lx, ly, lz;
    private volatile float lyaw;
    private volatile String ldim = "";
    private volatile long leaderAt;
    private BlockPos lastFormationGoal;

    // Task queue ("swarm queue add ...").
    public final Deque<String> queue = new ArrayDeque<>();
    public volatile String currentTask = "";
    private int idleTicks;
    private int statusTicks;
    private int tickCount;

    public SwarmWorker(Swarm swarm, SwarmLink link, boolean autoReconnect) {
        this.swarm = swarm;
        this.link = link;
        this.autoReconnect = autoReconnect;
        connectThread = new Thread(this::connectLoop, "Swarm-Worker-Connect");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    // Connection lifecycle ---------------------------------------------------------------------

    private void connectLoop() {
        while (!stopped) {
            state = State.Connecting;
            stateDetail = link.address();
            SwarmChannel ch = null;
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(link.host(), link.port()), 5000);
                ch = new SwarmChannel(s, "worker");
                Object closedLock = new Object();
                final SwarmChannel fch = ch;
                ch.onFrame(f -> onFrame(fch, f)).onClose(reason -> {
                    stateDetail = reason;
                    synchronized (closedLock) {
                        closedLock.notifyAll();
                    }
                });
                channel = ch;
                state = State.Authenticating;
                ch.start();

                // Block this thread until the link dies; a watchdog closes silent links.
                synchronized (closedLock) {
                    while (!ch.isClosed() && !stopped) {
                        closedLock.wait(1000);
                        long silent = System.currentTimeMillis() - ch.lastReceived();
                        if (silent > SwarmProtocol.DEAD_AFTER_MS) ch.close("host timed out");
                        if (state == State.Authenticating && silent > SwarmProtocol.HANDSHAKE_TIMEOUT_MS) ch.close("no handshake (old host or wrong port?)");
                    }
                }
                if (state == State.Connected) {
                    attempts = 0; // was a good session; retry fast
                    String why = stateDetail;
                    chat(() -> ChatUtils.warningPrefix("Swarm", "Lost connection to host (%s).", why));
                }
            } catch (IOException e) {
                stateDetail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                if (attempts == 0) {
                    String why = stateDetail;
                    chat(() -> ChatUtils.warningPrefix("Swarm", "Couldn't reach host at %s (%s).", link.address(), why));
                }
            } catch (InterruptedException e) {
                break;
            } finally {
                if (ch != null) ch.close("reconnecting");
                channel = null;
            }

            if (state == State.Denied || !autoReconnect || stopped) break;

            long delay = Math.min(30_000L, 1000L << Math.min(attempts, 5));
            attempts++;
            state = State.Waiting;
            nextRetryAt = System.currentTimeMillis() + delay;
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                break;
            }
        }
        if (state != State.Denied) state = State.Stopped;
    }

    private void onFrame(SwarmChannel ch, JsonObject f) {
        String t = f.has("t") ? f.get("t").getAsString() : "";
        switch (t) {
            case SwarmProtocol.HELLO -> {
                int proto = f.has("proto") ? f.get("proto").getAsInt() : 0;
                if (proto != SwarmProtocol.VERSION) {
                    state = State.Denied;
                    stateDetail = "host speaks protocol " + proto + ", we speak " + SwarmProtocol.VERSION;
                    ch.close(stateDetail);
                    return;
                }
                hostName = f.has("name") ? f.get("name").getAsString() : "";
                String name = myName();
                JsonObject a = new JsonObject();
                a.addProperty("t", SwarmProtocol.AUTH);
                a.addProperty("proto", SwarmProtocol.VERSION);
                a.addProperty("kind", "worker");
                a.addProperty("name", name);
                a.addProperty("uuid", mc.getUser() != null && mc.getUser().getProfileId() != null ? mc.getUser().getProfileId().toString() : "");
                String nonce = f.get("nonce").getAsString();
                a.addProperty("mac", SwarmProtocol.mac(link.token(), nonce, name));
                ch.send(a);
            }
            case SwarmProtocol.WELCOME -> {
                state = State.Connected;
                stateDetail = link.address();
                role = f.has("role") ? f.get("role").getAsString() : "";
                group = f.has("group") ? f.get("group").getAsString() : "";
                attempts = 0;
                swarm.rememberHost(link);
                chat(() -> ChatUtils.infoPrefix("Swarm", "Connected to host (highlight)%s(default) at %s.", hostName, link.address()));
            }
            case SwarmProtocol.DENY -> {
                state = State.Denied;
                stateDetail = f.has("reason") ? f.get("reason").getAsString() : "denied";
                String why = stateDetail;
                chat(() -> ChatUtils.errorPrefix("Swarm", "Host refused the connection: %s.", why));
                ch.close("denied");
            }
            case SwarmProtocol.PING -> {
                JsonObject p = new JsonObject();
                p.addProperty("t", SwarmProtocol.PONG);
                if (f.has("ts")) p.add("ts", f.get("ts"));
                ch.send(p);
            }
            case SwarmProtocol.CMD -> {
                String line = f.has("line") ? f.get("line").getAsString() : "";
                int id = f.has("id") ? f.get("id").getAsInt() : 0;
                mc.execute(() -> runCommand(line, id));
            }
            case SwarmProtocol.ASSIGN -> {
                role = f.has("role") ? f.get("role").getAsString() : "";
                group = f.has("group") ? f.get("group").getAsString() : "";
            }
            case SwarmProtocol.ROSTER -> {
                SwarmShared.ALLIES.clear();
                List<String> list = new ArrayList<>();
                for (var n : f.getAsJsonArray("names")) {
                    SwarmShared.ALLIES.add(n.getAsString().toLowerCase(Locale.ROOT));
                    list.add(n.getAsString());
                }
                if (swarm.saveMembersToFriends()) mc.execute(() -> swarm.saveMembersAsFriends(list));
            }
            case SwarmProtocol.INTEL -> {
                SwarmShared.CONTACTS.clear();
                for (var el : f.getAsJsonArray("contacts")) {
                    try {
                        SwarmShared.Contact c = SwarmShared.Contact.fromJson(el.getAsJsonObject(), hostName, null);
                        SwarmShared.CONTACTS.put(c.name().toLowerCase(Locale.ROOT), c);
                    } catch (Exception ignored) {
                    }
                }
            }
            case SwarmProtocol.LEADER -> {
                lx = f.get("x").getAsDouble();
                ly = f.get("y").getAsDouble();
                lz = f.get("z").getAsDouble();
                lyaw = f.get("yaw").getAsFloat();
                ldim = f.has("dim") ? f.get("dim").getAsString() : "";
                leaderAt = System.currentTimeMillis();
            }
            default -> {}
        }
    }

    /** Game thread. Only {@code swarm ...} lines are accepted from the host. */
    private void runCommand(String line, int id) {
        String trimmed = line.trim();
        if (trimmed.startsWith(".")) trimmed = trimmed.substring(1);
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("swarm ")) {
            ack(id, false, "only swarm commands are accepted");
            return;
        }
        if (swarm.logCommands()) ChatUtils.infoPrefix("Swarm", "Host: (highlight)%s", trimmed);
        currentTask = trimmed.substring(6);
        try {
            Commands.dispatch(trimmed);
            ack(id, true, "");
        } catch (CommandSyntaxException e) {
            ack(id, false, e.getMessage());
        } catch (Exception e) {
            MeteorClient.LOG.error("Swarm command failed: {}", trimmed, e);
            ack(id, false, e.toString());
        }
    }

    private void ack(int id, boolean ok, String msg) {
        JsonObject a = new JsonObject();
        a.addProperty("t", SwarmProtocol.ACK);
        a.addProperty("id", id);
        a.addProperty("ok", ok);
        if (msg != null && !msg.isEmpty()) a.addProperty("msg", msg);
        send(a);
    }

    /** Sends a free-text line that the host prints in chat (replies to {@code .swarm report}, queue notices...). */
    public void report(String msg) {
        JsonObject l = new JsonObject();
        l.addProperty("t", SwarmProtocol.LOG);
        l.addProperty("msg", msg);
        send(l);
    }

    public boolean send(JsonObject f) {
        SwarmChannel ch = channel;
        return ch != null && state == State.Connected && ch.send(f);
    }

    // Game-thread tick -------------------------------------------------------------------------

    public void tick() {
        tickCount++;
        if (mc.player == null || mc.level == null) return;

        if (target != null) {
            PathManagers.get().stop();
            PathManagers.get().mine(target);
            target = null;
        }

        if (++statusTicks >= swarm.statusInterval()) {
            statusTicks = 0;
            if (state == State.Connected) {
                try {
                    send(SwarmStatus.build(this));
                } catch (Exception e) {
                    MeteorClient.LOG.error("Swarm status build failed", e);
                }
            }
        }

        if (slot != null && tickCount % 10 == 0) keepFormation();
        if (SwarmShared.protectTarget != null && tickCount % 40 == 0) keepEscort();
        runQueue();
    }

    private void keepFormation() {
        if (System.currentTimeMillis() - leaderAt > 3000) return;
        if (!mc.level.dimension().identifier().toString().equals(ldim)) return;
        double[] d = SwarmFormation.toWorld(slot, lyaw, slotRotate);
        double tx = lx + d[0], tz = lz + d[1];
        double dx = mc.player.getX() - tx, dz = mc.player.getZ() - tz;
        double dist = Math.sqrt(dx * dx + dz * dz);
        BlockPos goal = BlockPos.containing(tx, ly, tz);
        if (dist < 1.5) {
            if (PathManagers.get().isPathing() && lastFormationGoal != null) {
                PathManagers.get().stop();
                lastFormationGoal = null;
            }
            return;
        }
        if (lastFormationGoal == null || lastFormationGoal.distManhattan(goal) > 2 || !PathManagers.get().isPathing()) {
            lastFormationGoal = goal;
            PathManagers.get().moveTo(goal, true);
        }
    }

    /** Re-follow the escorted player when a fight or a stop dropped the follow process. */
    private void keepEscort() {
        if (PathManagers.get().isPathing()) return;
        String name = SwarmShared.protectTarget;
        for (var p : mc.level.players()) {
            if (p == mc.player || !p.getName().getString().equalsIgnoreCase(name)) continue;
            if (p.distanceToSqr(mc.player) > 36) {
                PathManagers.get().follow(e -> e.getName().getString().equalsIgnoreCase(name));
            }
            return;
        }
        // Out of render distance: walk toward the last shared position if we have one.
        SwarmShared.Contact c = SwarmShared.CONTACTS.get(name.toLowerCase(Locale.ROOT));
        if (c == null && name.equalsIgnoreCase(hostName) && System.currentTimeMillis() - leaderAt < 3000) {
            PathManagers.get().moveTo(BlockPos.containing(lx, ly, lz), true);
        } else if (c != null) {
            PathManagers.get().moveTo(BlockPos.containing(c.x(), c.y(), c.z()), true);
        }
    }

    public void clearFormation() {
        slot = null;
        if (lastFormationGoal != null) {
            PathManagers.get().stop();
            lastFormationGoal = null;
        }
    }

    private void runQueue() {
        if (queue.isEmpty()) {
            idleTicks = 0;
            return;
        }
        boolean busy = PathManagers.get().isPathing() || Modules.get().get(InfinityMiner.class).isActive() || slot != null;
        idleTicks = busy ? 0 : idleTicks + 1;
        if (idleTicks < 40) return; // 2s of idleness between tasks so a fresh path has time to start
        idleTicks = 0;
        String next = queue.pollFirst();
        currentTask = next;
        try {
            Commands.dispatch(next);
            report("queue -> " + next + " (" + queue.size() + " left)");
        } catch (Exception e) {
            report("queue task failed: " + next + " (" + e.getMessage() + ")");
        }
    }

    public List<String> queueSnapshot() {
        return new ArrayList<>(queue);
    }

    public boolean hasConnection() {
        return state == State.Connected;
    }

    public String getConnection() {
        return link.address();
    }

    public void disconnect() {
        stopped = true;
        SwarmChannel ch = channel;
        if (ch != null) ch.close("worker stopped");
        connectThread.interrupt();
        state = State.Stopped;
        clearFormation();
        queue.clear();
        SwarmShared.clearRuntime();
    }

    public boolean isStopped() {
        return stopped;
    }

    static String myName() {
        return mc.getUser() != null ? mc.getUser().getName() : "worker";
    }

    private static void chat(Runnable r) {
        mc.execute(() -> {
            if (mc.player != null) r.run();
        });
    }
}

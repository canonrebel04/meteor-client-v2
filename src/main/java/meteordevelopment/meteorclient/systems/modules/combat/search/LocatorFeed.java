/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.search;

import com.mojang.datafixers.util.Either;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.debug.DebugLog;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.waypoints.TrackedWaypoint;
import net.minecraft.world.waypoints.Waypoint;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Passive listener for the vanilla Locator Bar ({@link ClientboundTrackedWaypointPacket}). Always subscribed so the
 * combat brain's search mode has data even when the LocatorTracker UI module is off.
 *
 * <p>Server behaviour (MC 26.3, {@code LivingEntity.makeWaypointConnectionWith}): over 332 blocks the server sends an
 * azimuth (yaw towards the player, radians, resent on a 0.5 degree change); within 332 blocks it sends the chunk when
 * the player's chunk is outside our view distance, otherwise the exact block position. Crouching, a carved pumpkin or
 * mob head, invisibility, spectator mode or {@code gamerule locator_bar false} suppress it.
 */
public final class LocatorFeed {
    public enum Tier {
        EXACT, CHUNK, AZIMUTH, HIDDEN
    }

    public static final class Track {
        public final UUID id;
        public volatile String name;
        public volatile Tier tier = Tier.HIDDEN;
        public volatile @Nullable BlockPos exact;
        public volatile @Nullable ChunkPos chunk;
        public volatile double yaw;
        public volatile double obsX, obsZ;
        public volatile long updatedMs;
        public volatile Triangulator.@Nullable Fix fix;
        public volatile String dimension = "";
        final ArrayDeque<Triangulator.Bearing> bearings = new ArrayDeque<>();

        Track(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        /** Best horizontal estimate {x, z, errorRadius}, or null if only a bearing is known. */
        public double @Nullable [] estimate() {
            BlockPos e = exact;
            if (tier == Tier.EXACT && e != null) return new double[]{e.getX() + 0.5, e.getZ() + 0.5, 1};
            ChunkPos c = chunk;
            if (tier == Tier.CHUNK && c != null) return new double[]{c.getMiddleBlockX(), c.getMiddleBlockZ(), 12};
            Triangulator.Fix f = fix;
            if (f != null) return new double[]{f.x(), f.z(), f.error()};
            return null;
        }

        public int bearingCount() {
            synchronized (bearings) {
                return bearings.size();
            }
        }

        public String describe(double px, double pz) {
            return switch (tier) {
                case EXACT -> {
                    BlockPos e = exact;
                    yield e == null ? "exact ?" : String.format("exact %d %d %d (%.0fm)", e.getX(), e.getY(), e.getZ(), Math.hypot(e.getX() - px, e.getZ() - pz));
                }
                case CHUNK -> {
                    ChunkPos c = chunk;
                    yield c == null ? "chunk ?" : String.format("chunk %d %d (~%d %d, %.0fm)", c.x(), c.z(), c.getMiddleBlockX(), c.getMiddleBlockZ(),
                        Math.hypot(c.getMiddleBlockX() - px, c.getMiddleBlockZ() - pz));
                }
                case AZIMUTH -> {
                    Triangulator.Fix f = fix;
                    String s = String.format("bearing %.1f°", Math.toDegrees(yaw));
                    if (f != null) s += String.format(" fix ~%.0f %.0f ±%.0f (%.0fm)", f.x(), f.z(), f.error(), Math.hypot(f.x() - px, f.z() - pz));
                    yield s;
                }
                case HIDDEN -> "hidden";
            };
        }
    }

    record Raw(UUID id, int type, int a, int b, int c, float angle) {
    }

    private static final LocatorFeed INSTANCE = new LocatorFeed();
    private static final int TYPE_EMPTY = 0, TYPE_VEC3I = 1, TYPE_CHUNK = 2, TYPE_AZIMUTH = 3;
    private static final long BEARING_KEEP_MS = 90_000;
    private static final int MAX_BEARINGS = 24;
    private static final long HIDDEN_KEEP_MS = 120_000;

    private final ConcurrentLinkedQueue<Raw> inbox = new ConcurrentLinkedQueue<>();
    private final Map<UUID, Track> tracks = new ConcurrentHashMap<>();
    private @Nullable ClientLevel level;
    private volatile double minBaseline = 16;
    private volatile long packets;
    private boolean subscribed;

    private LocatorFeed() {
    }

    public static LocatorFeed get() {
        return INSTANCE;
    }

    /** Idempotent; called from module construction. */
    public static void init() {
        if (INSTANCE.subscribed) return;
        INSTANCE.subscribed = true;
        MeteorClient.EVENT_BUS.subscribe(INSTANCE);
    }

    public void setMinBaseline(double v) {
        minBaseline = v;
    }

    public long packetCount() {
        return packets;
    }

    public List<Track> tracks() {
        return new ArrayList<>(tracks.values());
    }

    public @Nullable Track find(String name) {
        String q = name.startsWith("?") ? UNKNOWN_PREFIX + name.substring(1) : name;
        for (Track t : tracks.values()) if (t.name.equalsIgnoreCase(q)) return t;
        // Also accept a UUID or UUID prefix (at least 4 hex chars), for transmitters that aren't on the tab list.
        String lower = q.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith(UNKNOWN_PREFIX)) lower = lower.substring(UNKNOWN_PREFIX.length());
        if (lower.length() >= 4) for (Track t : tracks.values()) if (t.id.toString().startsWith(lower)) return t;
        return null;
    }

    public void clear() {
        tracks.clear();
        inbox.clear();
    }

    /** Records an extra bearing (e.g. during an active strafe) for a track at the current observer position. */
    public void resample(Track t) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || t.tier != Tier.AZIMUTH) return;
        addBearing(t, mc.player.getX(), mc.player.getZ(), t.yaw, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    private void onPacket(PacketEvent.Receive event) {
        if (!(event.packet instanceof ClientboundTrackedWaypointPacket packet)) return;
        try {
            Raw raw = decode(packet.waypoint());
            if (raw != null) {
                inbox.add(raw);
                packets++;
            }
        } catch (RuntimeException e) {
            DebugLog.warn("LocatorFeed", "could not decode waypoint packet", e);
        }
    }

    /** Re-encodes the waypoint with its own codec; the subclasses and fields are private in vanilla. */
    static @Nullable Raw decode(TrackedWaypoint waypoint) {
        Either<UUID, String> id = waypoint.id();
        if (id.left().isEmpty()) return null; // named (command) waypoints are not players
        ByteBuf buf = Unpooled.buffer();
        try {
            TrackedWaypoint.STREAM_CODEC.encode(buf, waypoint);
            FriendlyByteBuf f = new FriendlyByteBuf(buf);
            f.readEither(UUIDUtil.STREAM_CODEC, FriendlyByteBuf::readUtf);
            Waypoint.Icon.STREAM_CODEC.decode(f);
            int type = f.readVarInt();
            UUID uuid = id.left().get();
            return switch (type) {
                case TYPE_VEC3I -> new Raw(uuid, type, f.readVarInt(), f.readVarInt(), f.readVarInt(), 0);
                case TYPE_CHUNK -> new Raw(uuid, type, f.readVarInt(), f.readVarInt(), 0, 0);
                case TYPE_AZIMUTH -> new Raw(uuid, type, 0, 0, 0, f.readFloat());
                default -> new Raw(uuid, TYPE_EMPTY, 0, 0, 0, 0);
            };
        } finally {
            buf.release();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        var mc = Minecraft.getInstance();
        if (mc.level != level) {
            level = mc.level;
            clear();
            return;
        }
        if (mc.player == null || mc.level == null) {
            inbox.clear();
            return;
        }
        String dim = SearchIntel.currentDimension();
        long now = System.currentTimeMillis();
        Raw raw;
        while ((raw = inbox.poll()) != null) apply(raw, mc, dim, now);
        tracks.values().removeIf(t -> t.tier == Tier.HIDDEN && now - t.updatedMs > HIDDEN_KEEP_MS);
    }

    private void apply(Raw raw, Minecraft mc, String dim, long now) {
        if (mc.player == null) return;
        if (raw.id.equals(mc.player.getUUID())) return;
        Track t = tracks.computeIfAbsent(raw.id, id -> new Track(id, nameOf(mc, id)));
        if (t.name.startsWith(UNKNOWN_PREFIX)) t.name = nameOf(mc, raw.id);
        t.dimension = dim;
        t.updatedMs = now;
        SearchIntel intel = SearchIntel.get();
        String key = "loc:" + raw.id;
        switch (raw.type) {
            case TYPE_VEC3I -> {
                t.tier = Tier.EXACT;
                t.exact = new BlockPos(raw.a, raw.b, raw.c);
                clearBearings(t);
                intel.publishPoint(key, SearchIntel.Kind.LOCATOR_EXACT, raw.a + 0.5, (double) raw.b, raw.c + 0.5, 2, raw.id, t.name);
            }
            case TYPE_CHUNK -> {
                t.tier = Tier.CHUNK;
                t.chunk = new ChunkPos(raw.a, raw.b);
                clearBearings(t);
                intel.publishPoint(key, SearchIntel.Kind.LOCATOR_CHUNK, t.chunk.getMiddleBlockX(), null, t.chunk.getMiddleBlockZ(), 12, raw.id, t.name);
            }
            case TYPE_AZIMUTH -> {
                t.tier = Tier.AZIMUTH;
                t.yaw = raw.angle;
                t.obsX = mc.player.getX();
                t.obsZ = mc.player.getZ();
                addBearing(t, t.obsX, t.obsZ, raw.angle, false);
                intel.publishBearing(key, raw.id, t.name, t.obsX, t.obsZ, raw.angle);
                Triangulator.Fix f = t.fix;
                if (f != null) intel.publishPoint("locfix:" + raw.id, SearchIntel.Kind.LOCATOR_FIX, f.x(), null, f.z(), f.error(), raw.id, t.name);
            }
            default -> {
                t.tier = Tier.HIDDEN;
                clearBearings(t);
            }
        }
    }

    private void addBearing(Track t, double ox, double oz, double yaw, boolean force) {
        long now = System.currentTimeMillis();
        synchronized (t.bearings) {
            t.bearings.removeIf(b -> now - b.timeMs() > BEARING_KEEP_MS);
            Triangulator.Bearing last = t.bearings.peekLast();
            if (!force && last != null && Math.hypot(last.ox() - ox, last.oz() - oz) < 4) {
                // We did not move, so a changed angle means the target moved: replace the last sample.
                t.bearings.pollLast();
            }
            t.bearings.addLast(new Triangulator.Bearing(ox, oz, yaw, now));
            while (t.bearings.size() > MAX_BEARINGS) t.bearings.pollFirst();
            Triangulator.Fix f = Triangulator.solve(new ArrayList<>(t.bearings), Triangulator.LOCATOR_QUANTUM_RAD, minBaseline);
            if (f == null && t.bearings.size() > 2) {
                // Inconsistent (target moved): keep only the newest two samples and retry.
                while (t.bearings.size() > 2) t.bearings.pollFirst();
                f = Triangulator.solve(new ArrayList<>(t.bearings), Triangulator.LOCATOR_QUANTUM_RAD, minBaseline);
            }
            t.fix = f;
        }
    }

    private static void clearBearings(Track t) {
        synchronized (t.bearings) {
            t.bearings.clear();
        }
        t.fix = null;
    }

    private static String nameOf(Minecraft mc, UUID id) {
        var conn = mc.getConnection();
        if (conn != null) {
            PlayerInfo info = conn.getPlayerInfo(id);
            if (info != null) return info.getProfile().name();
        }
        // Brigadier word arguments only allow [A-Za-z0-9_.+-], so the fallback must be word-safe (a "?" prefix
        // made ".locator triangulate ?abcd1234" a syntax error).
        return UNKNOWN_PREFIX + id.toString().substring(0, 8);
    }

    /** Prefix for transmitters whose UUID isn't on the tab list (mobs given waypoint_transmit_range, vanished players). */
    public static final String UNKNOWN_PREFIX = "id-";
}

/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.search;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Shared store of "where might a player be" signals. Finder modules publish into it; the combat brain's search mode
 * reads it. Thread safe: FleetIntel publishes from its socket thread.
 */
public final class SearchIntel {
    public enum Kind {
        LOCATOR_EXACT(1.0, 30_000, 1.0),
        LOCATOR_CHUNK(0.9, 30_000, 1.0),
        LOCATOR_FIX(0.8, 60_000, 1.0),
        LOCATOR_BEARING(0.6, 20_000, 0.9),
        SIGHTING(0.7, 120_000, 1.0),
        FLEET(0.8, 120_000, 1.0),
        LOGOUT(0.3, 600_000, 0.6),
        BASE(0.4, 1_800_000, 0.5),
        STASH(0.3, 1_800_000, 0.4);

        public final double defaultConfidence;
        public final long halfLifeMs;
        public final double weight;

        Kind(double defaultConfidence, long halfLifeMs, double weight) {
            this.defaultConfidence = defaultConfidence;
            this.halfLifeMs = halfLifeMs;
            this.weight = weight;
        }

        public boolean isPlayerSignal() {
            return this != BASE && this != STASH;
        }
    }

    public static final class Candidate {
        public final String key;
        public final Kind kind;
        public final String dimension;
        public volatile double x, z;
        public volatile @Nullable Double y;
        public volatile double radius;
        public volatile double confidence;
        public volatile long updatedMs;
        /** Only for LOCATOR_BEARING: yaw in radians from (x, z). */
        public volatile double yaw;
        public final @Nullable UUID player;
        public final @Nullable String name;

        Candidate(String key, Kind kind, String dimension, @Nullable UUID player, @Nullable String name) {
            this.key = key;
            this.kind = kind;
            this.dimension = dimension;
            this.player = player;
            this.name = name;
        }

        public double decayedConfidence(long now) {
            double age = Math.max(0, now - updatedMs);
            return confidence * Math.pow(0.5, age / kind.halfLifeMs);
        }

        public String describe() {
            String who = name != null ? name + " " : "";
            if (kind == Kind.LOCATOR_BEARING) return who + kind.name().toLowerCase() + String.format(" yaw %.1f", Math.toDegrees(yaw));
            return who + kind.name().toLowerCase() + String.format(" %.0f %.0f", x, z);
        }
    }

    /** Query context. {@code px/pz} is the searcher's position. */
    public record Query(String dimension, double px, double pz, double maxRadius, Predicate<Candidate> filter) {
    }

    public record Scored(Candidate candidate, double score) {
    }

    private static final SearchIntel INSTANCE = new SearchIntel();
    private static final long EXPLORED_MS = 5 * 60_000;

    private final Map<String, Candidate> candidates = new ConcurrentHashMap<>();
    private final Map<String, Long> failedUntil = new ConcurrentHashMap<>();
    private final Map<Long, Long> explored = new ConcurrentHashMap<>();

    private SearchIntel() {
    }

    public static SearchIntel get() {
        return INSTANCE;
    }

    public static String currentDimension() {
        var mc = Minecraft.getInstance();
        var level = mc.level;
        return level == null ? "" : level.dimension().identifier().toString();
    }

    // ---------------------------------------------------------------- publishing

    public void publishPoint(String key, Kind kind, double x, @Nullable Double y, double z, double radius,
                             double confidence, @Nullable UUID player, @Nullable String name) {
        String dim = currentDimension();
        if (dim.isEmpty()) return;
        Candidate c = candidates.compute(key, (k, old) -> old != null && old.kind == kind && old.dimension.equals(dim)
            ? old : new Candidate(k, kind, dim, player, name));
        c.x = x;
        c.y = y;
        c.z = z;
        c.radius = radius;
        c.confidence = confidence;
        c.updatedMs = System.currentTimeMillis();
    }

    public void publishPoint(String key, Kind kind, double x, @Nullable Double y, double z, double radius,
                             @Nullable UUID player, @Nullable String name) {
        publishPoint(key, kind, x, y, z, radius, kind.defaultConfidence, player, name);
    }

    public void publishBearing(String key, UUID player, @Nullable String name, double ox, double oz, double yaw) {
        publishPoint(key, Kind.LOCATOR_BEARING, ox, null, oz, 0, player, name);
        Candidate c = candidates.get(key);
        if (c != null) c.yaw = yaw;
    }

    /** Convenience for modules that see a player entity (sightings). */
    public void publishSighting(Player player) {
        publishPoint("sight:" + player.getUUID(), Kind.SIGHTING, player.getX(), player.getY(), player.getZ(), 16,
            player.getUUID(), player.getGameProfile().name());
    }

    public void remove(String key) {
        candidates.remove(key);
    }

    public void removeIf(Predicate<Candidate> predicate) {
        candidates.values().removeIf(predicate);
    }

    public void markFailed(String key, long forMs) {
        failedUntil.put(key, System.currentTimeMillis() + forMs);
    }

    public boolean isFailed(String key, long now) {
        Long until = failedUntil.get(key);
        return until != null && until > now;
    }

    public void markExplored(double x, double z) {
        explored.put(chunkKey((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4), System.currentTimeMillis());
    }

    public boolean isExplored(double x, double z, long now) {
        Long t = explored.get(chunkKey((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4));
        return t != null && now - t < EXPLORED_MS;
    }

    public void clear() {
        candidates.clear();
        failedUntil.clear();
        explored.clear();
    }

    // ---------------------------------------------------------------- querying

    public List<Candidate> snapshot() {
        return new ArrayList<>(candidates.values());
    }

    public int size() {
        return candidates.size();
    }

    /** Drops expired entries; call periodically from the client thread. */
    public void prune() {
        long now = System.currentTimeMillis();
        candidates.values().removeIf(c -> c.decayedConfidence(now) < 0.02);
        failedUntil.values().removeIf(t -> t < now);
        explored.values().removeIf(t -> now - t > EXPLORED_MS);
    }

    public double score(Candidate c, Query q, long now) {
        if (!c.dimension.equals(q.dimension())) return 0;
        if (isFailed(c.key, now)) return 0;
        double dist = c.kind == Kind.LOCATOR_BEARING ? 400 : Math.hypot(c.x - q.px(), c.z - q.pz());
        if (c.kind != Kind.LOCATOR_BEARING && dist > q.maxRadius()) return 0;
        double s = c.decayedConfidence(now) * c.kind.weight / (1.0 + dist / 1000.0);
        boolean live = c.kind == Kind.LOCATOR_EXACT || c.kind == Kind.LOCATOR_CHUNK || c.kind == Kind.LOCATOR_BEARING;
        if (!live && isExplored(c.x, c.z, now)) s *= 0.3;
        return s;
    }

    public @Nullable Scored best(Query q) {
        long now = System.currentTimeMillis();
        Candidate best = null;
        double bestScore = 0;
        for (Candidate c : candidates.values()) {
            if (!q.filter().test(c)) continue;
            double s = score(c, q, now);
            if (s > bestScore) {
                bestScore = s;
                best = c;
            }
        }
        return best == null ? null : new Scored(best, bestScore);
    }

    public List<Scored> ranked(Query q, int limit) {
        long now = System.currentTimeMillis();
        List<Scored> out = new ArrayList<>();
        for (Candidate c : candidates.values()) {
            if (!q.filter().test(c)) continue;
            double s = score(c, q, now);
            if (s > 0) out.add(new Scored(c, s));
        }
        out.sort((a, b) -> Double.compare(b.score(), a.score()));
        return out.size() > limit ? out.subList(0, limit) : out;
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xffffffffL);
    }
}

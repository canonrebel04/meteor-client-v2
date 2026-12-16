/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat.search;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalXZ;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Drives Baritone while the combat brain has no target and "search-when-idle" is on: pursue the best
 * {@link SearchIntel} lead, optionally strafe to triangulate a Locator Bar bearing, and fall back to a random wander
 * around the start point (port of Wurst's AntiAFK idea onto Baritone goals). Any user input hands control back.
 */
public final class SearchController {
    public enum Triangulate {
        Off, Opportunistic, Active
    }

    public enum Phase {
        NONE, PURSUE, LOCATE, WANDER, PAUSED
    }

    public enum Result {
        CONTINUE, STOP
    }

    public record Config(boolean locator, boolean sightings, boolean logouts, boolean fleet, boolean bases,
                         boolean wander, int wanderRadius, double wanderWaitSec, double wanderWaitRandSec,
                         int maxRadius, int resumeAfterInputTicks, Triangulate triangulate, int strafeBaseline,
                         boolean useElytra, double healthFloor, boolean requireTotem, boolean avoidNetherRoof,
                         boolean announce, Predicate<String> isFriend) {
    }

    private static final int REPLAN_TICKS = 40;
    private static final int NO_PROGRESS_TICKS = 300;
    private static final int LOCATE_TIMEOUT_TICKS = 600;
    private static final double BEARING_PROJECT = 256;

    private final Minecraft mc = Minecraft.getInstance();
    private final Consumer<String> say;

    private boolean active;
    private Phase phase = Phase.NONE;
    private long lastInputTick = Long.MIN_VALUE / 4;
    private @Nullable Goal ourGoal;
    private long goalSetTick;
    private double bestGoalDist;
    private long lastProgressTick;
    private long lastReplanTick;
    private @Nullable String currentKey;
    private double currentScore;
    private double goalX, goalZ;
    private @Nullable BlockPos anchor;
    private @Nullable BlockPos wanderTarget;
    private long waitUntil;
    private @Nullable UUID locateFor;
    private long locateStartTick;
    private final Map<UUID, Long> lastLocate = new HashMap<>();
    private String status = "off";

    public SearchController(Consumer<String> say) {
        this.say = say;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isLocating() {
        return active && phase == Phase.LOCATE;
    }

    public Phase phase() {
        return phase;
    }

    public String status() {
        return status;
    }

    /** Real user input (movement / jump / sneak keys, attack / use). Releases Baritone immediately. */
    public void noteInput(long tick) {
        lastInputTick = tick;
        if (active && phase != Phase.PAUSED) {
            releaseGoal();
            phase = Phase.PAUSED;
            currentKey = null;
            wanderTarget = null;
            locateFor = null;
            status = "paused (manual control)";
        }
    }

    public boolean inputQuiet(long tick, int resumeAfterTicks) {
        return tick - lastInputTick >= resumeAfterTicks;
    }

    /** Why search may not run right now, or null when it may. */
    public @Nullable String blockReason(Config c, float health, int totems) {
        if (mc.player == null || mc.level == null) return "no world";
        if (health < c.healthFloor()) return "health below floor";
        if (c.requireTotem() && totems == 0) return "no totem";
        if (c.avoidNetherRoof() && mc.level.dimension() == Level.NETHER && mc.player.getY() >= 127) return "on nether roof";
        return null;
    }

    public void start(long tick) {
        if (active) return;
        active = true;
        phase = Phase.NONE;
        currentKey = null;
        wanderTarget = null;
        waitUntil = 0;
        anchor = mc.player != null ? mc.player.blockPosition() : null;
        lastReplanTick = tick - REPLAN_TICKS;
        status = "starting";
    }

    public void stop() {
        releaseGoal();
        active = false;
        phase = Phase.NONE;
        currentKey = null;
        wanderTarget = null;
        locateFor = null;
        status = "off";
    }

    public Result tick(Config c, long tick, float health, int totems) {
        if (!active) start(tick);
        if (mc.player == null || mc.level == null) {
            stop();
            return Result.STOP;
        }
        String reason = blockReason(c, health, totems);
        if (reason != null) {
            if (c.announce()) say.accept("Search stopped: " + reason + ".");
            stop();
            status = reason;
            return Result.STOP;
        }

        IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        Goal current = baritone.getCustomGoalProcess().getGoal();
        if (ourGoal != null && current != null && current != ourGoal) {
            // Someone else (the user via #goto, another module) took Baritone: treat it like manual input.
            ourGoal = null;
            noteInput(tick);
        }

        if (phase == Phase.PAUSED) {
            if (!inputQuiet(tick, c.resumeAfterInputTicks())) return Result.CONTINUE;
            phase = Phase.NONE;
            anchor = mc.player.blockPosition();
        }

        if (tick % 100 == 0) SearchIntel.get().prune();
        if (tick % 20 == 0) SearchIntel.get().markExplored(mc.player.getX(), mc.player.getZ());

        if (phase == Phase.LOCATE) {
            tickLocate(c, tick);
            return Result.CONTINUE;
        }

        SearchIntel.Scored best = SearchIntel.get().best(query(c));
        if (best == null) {
            currentKey = null;
            if (c.wander()) tickWander(c, tick);
            else {
                releaseGoal();
                phase = Phase.NONE;
                status = "no leads";
            }
            return Result.CONTINUE;
        }
        if (phase == Phase.WANDER) {
            releaseGoal();
            wanderTarget = null;
        }
        phase = Phase.PURSUE;
        tickPursue(c, tick, best);
        return Result.CONTINUE;
    }

    // ------------------------------------------------------------------ pursue

    private void tickPursue(Config c, long tick, SearchIntel.Scored best) {
        SearchIntel intel = SearchIntel.get();
        long now = System.currentTimeMillis();
        SearchIntel.Candidate cur = currentKey == null ? null : intel.snapshot().stream().filter(x -> x.key.equals(currentKey)).findFirst().orElse(null);
        double curScore = cur == null ? 0 : intel.score(cur, query(c), now);
        boolean curValid = cur != null && curScore > 0;

        SearchIntel.Candidate target;
        if (!curValid || (!best.candidate().key.equals(currentKey) && best.score() > curScore * 1.25)) {
            target = best.candidate();
            if (c.announce() && !target.key.equals(currentKey)) say.accept("Searching: " + target.describe());
            currentKey = target.key;
            currentScore = best.score();
            lastReplanTick = tick - REPLAN_TICKS; // force goal now
        } else {
            target = cur;
            currentScore = curScore;
        }

        // Active triangulation of a bare bearing.
        if (target.kind == SearchIntel.Kind.LOCATOR_BEARING && target.player != null && c.triangulate() == Triangulate.Active) {
            LocatorFeed.Track t = LocatorFeed.get().tracks().stream().filter(x -> x.id.equals(target.player)).findFirst().orElse(null);
            Long last = lastLocate.get(target.player);
            if (t != null && t.fix == null && (last == null || tick - last > 1200)) {
                startLocate(c, tick, t);
                return;
            }
        }

        double px = mc.player.getX(), pz = mc.player.getZ();
        if (target.kind != SearchIntel.Kind.LOCATOR_BEARING) {
            double reach = Math.max(6, target.radius);
            if (Math.hypot(target.x - px, target.z - pz) <= reach) {
                intel.markExplored(target.x, target.z);
                boolean live = target.kind == SearchIntel.Kind.LOCATOR_EXACT || target.kind == SearchIntel.Kind.LOCATOR_CHUNK;
                intel.markFailed(target.key, live ? 20_000 : 10 * 60_000);
                status = "reached " + target.describe() + ", nobody here";
                currentKey = null;
                releaseGoal();
                return;
            }
        }

        if (tick - lastReplanTick >= REPLAN_TICKS) {
            lastReplanTick = tick;
            double gx, gz;
            Goal goal;
            if (target.kind == SearchIntel.Kind.LOCATOR_BEARING) {
                gx = px - Math.sin(target.yaw) * BEARING_PROJECT;
                gz = pz + Math.cos(target.yaw) * BEARING_PROJECT;
                goal = new GoalXZ((int) Math.floor(gx), (int) Math.floor(gz));
            } else {
                gx = target.x;
                gz = target.z;
                Double y = target.y;
                goal = y != null && target.radius <= 4
                    ? new GoalNear(BlockPos.containing(gx, y, gz), 3)
                    : new GoalXZ((int) Math.floor(gx), (int) Math.floor(gz));
            }
            boolean moved = Math.hypot(gx - goalX, gz - goalZ) > 8;
            if (ourGoal == null || moved) {
                if (!isColumnSafe(gx, gz)) {
                    intel.markFailed(target.key, 5 * 60_000);
                    status = "unsafe goal skipped: " + target.describe();
                    if (c.announce()) say.accept("Skipping " + target.describe() + ": goal over lava or void.");
                    currentKey = null;
                    return;
                }
                setGoal(c, goal, gx, gz, tick);
            }
            status = "pursuing " + target.describe() + String.format(" (%.0fm)", Math.hypot(gx - px, gz - pz));
        }

        if (ourGoal != null && ((tick - goalSetTick > NO_PROGRESS_TICKS && !isBaritoneBusy()) || stalled(tick))) {
            intel.markFailed(target.key, 2 * 60_000);
            status = "no path to " + target.describe();
            if (c.announce()) say.accept("No progress towards " + target.describe() + "; trying elsewhere for 2 min.");
            currentKey = null;
            releaseGoal();
        }
    }

    // ------------------------------------------------------------------ locate (active triangulation)

    private void startLocate(Config c, long tick, LocatorFeed.Track t) {
        double dx = -Math.sin(t.yaw), dz = Math.cos(t.yaw);
        double side = ThreadLocalRandom.current().nextBoolean() ? 1 : -1;
        double gx = mc.player.getX() + dz * side * c.strafeBaseline();
        double gz = mc.player.getZ() - dx * side * c.strafeBaseline();
        if (!isColumnSafe(gx, gz)) {
            side = -side;
            gx = mc.player.getX() + dz * side * c.strafeBaseline();
            gz = mc.player.getZ() - dx * side * c.strafeBaseline();
        }
        locateFor = t.id;
        locateStartTick = tick;
        phase = Phase.LOCATE;
        LocatorFeed.get().resample(t);
        setGoal(c, new GoalXZ((int) Math.floor(gx), (int) Math.floor(gz)), gx, gz, tick);
        status = "triangulating " + t.name;
        if (c.announce()) say.accept("Triangulating " + t.name + ": strafing " + c.strafeBaseline() + " blocks across the bearing.");
    }

    private void tickLocate(Config c, long tick) {
        LocatorFeed.Track t = locateFor == null ? null : LocatorFeed.get().tracks().stream().filter(x -> x.id.equals(locateFor)).findFirst().orElse(null);
        boolean done = t == null || t.tier != LocatorFeed.Tier.AZIMUTH || tick - locateStartTick > LOCATE_TIMEOUT_TICKS
            || (ourGoal != null && ourGoal.isInGoal(mc.player.blockPosition()))
            || (tick - goalSetTick > 100 && !isBaritoneBusy());
        if (t != null && tick % 10 == 0) LocatorFeed.get().resample(t);
        if (!done) return;
        if (t != null) {
            LocatorFeed.get().resample(t);
            lastLocate.put(t.id, tick);
            Triangulator.Fix f = t.fix;
            if (c.announce()) {
                if (f != null) say.accept(String.format("%s is near %.0f %.0f (±%.0f).", t.name, f.x(), f.z(), f.error()));
                else say.accept("Triangulation of " + t.name + " inconclusive; following the bearing.");
            }
        }
        releaseGoal();
        locateFor = null;
        phase = Phase.NONE;
    }

    // ------------------------------------------------------------------ wander (Wurst AntiAFK style)

    private void tickWander(Config c, long tick) {
        if (phase != Phase.WANDER) {
            releaseGoal();
            phase = Phase.WANDER;
            wanderTarget = null;
            waitUntil = 0;
            if (anchor == null) anchor = mc.player.blockPosition();
        }
        if (wanderTarget == null) {
            if (tick < waitUntil) {
                status = "wandering (waiting)";
                return;
            }
            BlockPos pick = pickWanderTarget(c);
            if (pick == null) {
                status = "wander: no safe spot";
                waitUntil = tick + 100;
                return;
            }
            wanderTarget = pick;
            setGoal(c, new GoalXZ(pick.getX(), pick.getZ()), pick.getX(), pick.getZ(), tick);
            status = "wandering to " + pick.getX() + " " + pick.getZ();
            return;
        }
        boolean arrived = Math.hypot(wanderTarget.getX() + 0.5 - mc.player.getX(), wanderTarget.getZ() + 0.5 - mc.player.getZ()) < 3;
        boolean stuck = (tick - goalSetTick > NO_PROGRESS_TICKS && !isBaritoneBusy()) || stalled(tick);
        if (arrived || stuck) {
            SearchIntel.get().markExplored(wanderTarget.getX(), wanderTarget.getZ());
            releaseGoal();
            wanderTarget = null;
            double wait = c.wanderWaitSec() + (ThreadLocalRandom.current().nextDouble() * 2 - 1) * c.wanderWaitRandSec();
            waitUntil = tick + Math.max(0, Math.round(wait * 20));
        }
    }

    private @Nullable BlockPos pickWanderTarget(Config c) {
        BlockPos a = anchor != null ? anchor : mc.player.blockPosition();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        long now = System.currentTimeMillis();
        BlockPos fallback = null;
        for (int i = 0; i < 16; i++) {
            double ang = rnd.nextDouble() * Math.PI * 2;
            double r = c.wanderRadius() * (0.33 + 0.67 * rnd.nextDouble());
            int x = (int) Math.floor(a.getX() + Math.cos(ang) * r);
            int z = (int) Math.floor(a.getZ() + Math.sin(ang) * r);
            if (!isColumnSafe(x, z)) continue;
            BlockPos p = new BlockPos(x, a.getY(), z);
            if (!SearchIntel.get().isExplored(x, z, now)) return p;
            if (fallback == null) fallback = p;
        }
        return fallback;
    }

    // ------------------------------------------------------------------ helpers

    private SearchIntel.Query query(Config c) {
        UUID self = mc.player != null ? mc.player.getUUID() : null;
        return new SearchIntel.Query(SearchIntel.currentDimension(),
            mc.player != null ? mc.player.getX() : 0, mc.player != null ? mc.player.getZ() : 0, c.maxRadius(),
            cand -> kindEnabled(c, cand.kind)
                && (cand.player == null || !cand.player.equals(self))
                && (cand.name == null || !c.isFriend().test(cand.name)));
    }

    private static boolean kindEnabled(Config c, SearchIntel.Kind k) {
        return switch (k) {
            case LOCATOR_EXACT, LOCATOR_CHUNK, LOCATOR_FIX, LOCATOR_BEARING -> c.locator();
            case SIGHTING -> c.sightings();
            case LOGOUT -> c.logouts();
            case FLEET -> c.fleet();
            case BASE, STASH -> c.bases();
        };
    }

    /** Rejects goals over lava or void when the column is loaded; unloaded columns are left to Baritone. */
    private boolean isColumnSafe(double x, double z) {
        Level level = mc.level;
        if (level == null) return false;
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (level.dimension() == Level.NETHER) return true; // heightmap hits the bedrock roof; Baritone avoids lava itself
        var chunk = level.getChunkSource().getChunkNow(bx >> 4, bz >> 4);
        if (chunk == null || chunk.isEmpty()) return true; // not loaded (or the empty placeholder): leave it to Baritone
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
        if (top <= level.getMinY() + 1) return false; // void column
        var state = level.getBlockState(new BlockPos(bx, top - 1, bz));
        return !state.getFluidState().is(FluidTags.LAVA);
    }

    private void setGoal(Config c, Goal goal, double gx, double gz, long tick) {
        IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        goalX = gx;
        goalZ = gz;
        goalSetTick = tick;
        double dist = Math.hypot(gx - mc.player.getX(), gz - mc.player.getZ());
        bestGoalDist = dist;
        lastProgressTick = tick;
        if (c.useElytra() && dist > 500 && mc.player.isFallFlying()) {
            var elytra = baritone.getElytraProcess();
            if (elytra.isLoaded()) {
                elytra.pathTo(goal);
                ourGoal = null;
                return;
            }
        }
        baritone.getCustomGoalProcess().setGoalAndPath(goal);
        ourGoal = goal;
    }

    private void releaseGoal() {
        if (ourGoal == null) return;
        IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (baritone.getCustomGoalProcess().getGoal() == ourGoal) baritone.getPathingBehavior().cancelEverything();
        ourGoal = null;
    }

    /**
     * True when we haven't got 2 blocks closer to the goal for {@link #NO_PROGRESS_TICKS}. Catches Baritone "busy"
     * but going nowhere (bobbing in water, re-planning in place), which the isBaritoneBusy() check alone missed.
     */
    private boolean stalled(long tick) {
        if (mc.player == null) return false;
        double d = Math.hypot(goalX - mc.player.getX(), goalZ - mc.player.getZ());
        if (d < bestGoalDist - 2) {
            bestGoalDist = d;
            lastProgressTick = tick;
        }
        return tick - lastProgressTick > NO_PROGRESS_TICKS;
    }

    private static boolean isBaritoneBusy() {
        var pb = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior();
        return pb.isPathing() || pb.getInProgress().isPresent();
    }
}

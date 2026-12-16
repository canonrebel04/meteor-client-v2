/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.world;

import baritone.api.BaritoneAPI;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalXZ;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.combat.search.LocatorFeed;
import meteordevelopment.meteorclient.systems.modules.combat.search.SearchIntel;
import meteordevelopment.meteorclient.systems.modules.combat.search.Triangulator;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Shows players the server reveals through the vanilla Locator Bar (all three tiers: exact block, chunk, and azimuth
 * bearing), triangulates bearings from your own movement, and can walk or strafe with Baritone to fix a position.
 * The packet listener ({@link LocatorFeed}) runs even while this module is off so combat search can use it.
 */
public class LocatorTracker extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final Setting<Boolean> notifyNew = sgGeneral.add(new BoolSetting.Builder()
        .name("notify-new")
        .description("Chat message when a player first appears on the locator.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> ignoreFriends = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-friends")
        .description("Don't render or notify friends.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> minBaseline = sgGeneral.add(new IntSetting.Builder()
        .name("min-baseline")
        .description("Minimum distance between observation points before a bearing fix is computed.")
        .defaultValue(16)
        .range(4, 256)
        .sliderRange(8, 128)
        .onChanged(v -> LocatorFeed.get().setMinBaseline(v))
        .build()
    );

    private final Setting<Integer> strafeBaseline = sgGeneral.add(new IntSetting.Builder()
        .name("strafe-baseline")
        .description("How far .locator triangulate strafes perpendicular to the bearing. Error ~ distance^2 x 0.0087 / baseline.")
        .defaultValue(64)
        .range(16, 512)
        .sliderRange(16, 256)
        .build()
    );

    private final Setting<Integer> rayLength = sgRender.add(new IntSetting.Builder()
        .name("bearing-ray-length")
        .description("Length of the rendered bearing ray.")
        .defaultValue(128)
        .range(16, 1024)
        .sliderRange(32, 512)
        .build()
    );

    private final Setting<SettingColor> exactColor = sgRender.add(new ColorSetting.Builder()
        .name("exact-color")
        .description("Exact positions (player within view distance and 332 blocks).")
        .defaultValue(new SettingColor(255, 60, 60, 200))
        .build()
    );

    private final Setting<SettingColor> chunkColor = sgRender.add(new ColorSetting.Builder()
        .name("chunk-color")
        .description("Chunk positions (player within 332 blocks, outside view distance).")
        .defaultValue(new SettingColor(255, 170, 40, 160))
        .build()
    );

    private final Setting<SettingColor> bearingColor = sgRender.add(new ColorSetting.Builder()
        .name("bearing-color")
        .description("Bearings (player more than 332 blocks away) and their fixes.")
        .defaultValue(new SettingColor(120, 180, 255, 200))
        .build()
    );

    private final Set<UUID> announced = new HashSet<>();
    private @Nullable UUID strafeFor;
    private @Nullable Goal strafeGoal;
    private int strafeTicks;

    public LocatorTracker() {
        super(Categories.World, "locator-tracker", "Tracks players revealed by the vanilla Locator Bar, including bearings beyond 332 blocks, and triangulates them.");
        LocatorFeed.init();
    }

    @Override
    public void onActivate() {
        announced.clear();
        LocatorFeed.get().setMinBaseline(minBaseline.get());
    }

    @Override
    public void onDeactivate() {
        stopStrafe(false);
    }

    private boolean shown(LocatorFeed.Track t) {
        return !(ignoreFriends.get() && Friends.get().get(t.name) != null);
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;
        if (notifyNew.get()) {
            for (LocatorFeed.Track t : LocatorFeed.get().tracks()) {
                if (t.tier == LocatorFeed.Tier.HIDDEN || !shown(t) || !announced.add(t.id)) continue;
                info("(highlight)%s(default) on locator: %s", t.name, t.describe(mc.player.getX(), mc.player.getZ()));
            }
        }
        if (strafeFor != null) tickStrafe();
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (mc.player == null) return;
        String dim = SearchIntel.currentDimension();
        double px = mc.player.getX(), py = mc.player.getY() + 1, pz = mc.player.getZ();
        for (LocatorFeed.Track t : LocatorFeed.get().tracks()) {
            if (!t.dimension.equals(dim) || !shown(t)) continue;
            switch (t.tier) {
                case EXACT -> {
                    BlockPos e = t.exact;
                    if (e != null) event.renderer.box(e.getX(), e.getY(), e.getZ(), e.getX() + 1, e.getY() + 2, e.getZ() + 1,
                        exactColor.get(), exactColor.get(), ShapeMode.Lines, 0);
                }
                case CHUNK -> {
                    ChunkPos c = t.chunk;
                    if (c != null) event.renderer.box(c.getMinBlockX(), mc.level.getMinY(), c.getMinBlockZ(), c.getMaxBlockX() + 1, mc.level.getMaxY(), c.getMaxBlockZ() + 1,
                        chunkColor.get(), chunkColor.get(), ShapeMode.Lines, 0);
                }
                case AZIMUTH -> {
                    double len = rayLength.get();
                    event.renderer.line(px, py, pz, px - Math.sin(t.yaw) * len, py, pz + Math.cos(t.yaw) * len, bearingColor.get());
                    Triangulator.Fix f = t.fix;
                    if (f != null) {
                        double r = Math.min(f.error(), 256);
                        event.renderer.box(f.x() - r, py - 1, f.z() - r, f.x() + r, py + 1, f.z() + r, bearingColor.get(), bearingColor.get(), ShapeMode.Lines, 0);
                    }
                }
                default -> {
                }
            }
        }
    }

    // ------------------------------------------------------------------ command helpers

    /** Paths to the best estimate, or along the bearing. Returns a human readable result. */
    public String goTo(LocatorFeed.Track t) {
        if (mc.player == null) return "Not in game.";
        double[] est = t.estimate();
        Goal goal;
        String what;
        if (est != null) {
            BlockPos e = t.exact;
            goal = t.tier == LocatorFeed.Tier.EXACT && e != null ? new GoalNear(e, 3) : new GoalXZ((int) Math.floor(est[0]), (int) Math.floor(est[1]));
            what = String.format("%.0f %.0f", est[0], est[1]);
        } else if (t.tier == LocatorFeed.Tier.AZIMUTH) {
            int gx = (int) Math.floor(mc.player.getX() - Math.sin(t.yaw) * 256);
            int gz = (int) Math.floor(mc.player.getZ() + Math.cos(t.yaw) * 256);
            goal = new GoalXZ(gx, gz);
            what = "256 blocks along the bearing (" + gx + " " + gz + ")";
        } else {
            return t.name + " is hidden right now.";
        }
        stopStrafe(false);
        BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().setGoalAndPath(goal);
        return "Pathing towards " + t.name + ": " + what + ".";
    }

    /** Strafes perpendicular to the bearing while sampling it; reports the fix when done. */
    public String triangulate(LocatorFeed.Track t) {
        if (mc.player == null) return "Not in game.";
        if (t.tier != LocatorFeed.Tier.AZIMUTH) return t.name + " is not bearing-only (" + t.tier.name().toLowerCase() + "); no triangulation needed.";
        if (!isActive()) toggle();
        double dx = -Math.sin(t.yaw), dz = Math.cos(t.yaw);
        double side = ThreadLocalRandom.current().nextBoolean() ? 1 : -1;
        int gx = (int) Math.floor(mc.player.getX() + dz * side * strafeBaseline.get());
        int gz = (int) Math.floor(mc.player.getZ() - dx * side * strafeBaseline.get());
        LocatorFeed.get().resample(t);
        strafeFor = t.id;
        strafeTicks = 0;
        strafeGoal = new GoalXZ(gx, gz);
        BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess().setGoalAndPath(strafeGoal);
        return "Strafing " + strafeBaseline.get() + " blocks to " + gx + " " + gz + " to triangulate " + t.name + ".";
    }

    private void tickStrafe() {
        LocatorFeed.Track t = LocatorFeed.get().tracks().stream().filter(x -> x.id.equals(strafeFor)).findFirst().orElse(null);
        strafeTicks++;
        if (t != null && strafeTicks % 10 == 0) LocatorFeed.get().resample(t);
        var process = BaritoneAPI.getProvider().getPrimaryBaritone().getCustomGoalProcess();
        String reason = null;
        if (t == null) reason = "track lost";
        else if (t.tier != LocatorFeed.Tier.AZIMUTH) reason = "target came within 332 blocks (" + t.tier.name().toLowerCase() + ")";
        else if (strafeTicks > 1200) reason = "strafe timed out";
        else if (process.getGoal() != strafeGoal) reason = "strafe goal was replaced or cancelled";
        else if (strafeGoal != null && strafeGoal.isInGoal(mc.player.blockPosition())) reason = "strafe complete";
        if (reason == null) return;
        if (t != null) {
            LocatorFeed.get().resample(t);
            Triangulator.Fix f = t.fix;
            if (f != null) info("(highlight)%s(default) is near (highlight)%.0f %.0f(default) (±%.0f, %d bearings, baseline %.0f; %s).", t.name, f.x(), f.z(), f.error(), f.samples(), f.baseline(), reason);
            else info("Triangulation of %s inconclusive (%s; %d bearings). The target may be moving or the baseline too short.", t.name, reason, t.bearingCount());
        }
        stopStrafe(true);
    }

    private void stopStrafe(boolean cancelGoal) {
        if (strafeFor != null && cancelGoal) {
            var b = BaritoneAPI.getProvider().getPrimaryBaritone();
            if (b.getCustomGoalProcess().getGoal() == strafeGoal) b.getPathingBehavior().cancelEverything();
        }
        strafeFor = null;
        strafeGoal = null;
    }

    @Override
    public String getInfoString() {
        int n = 0;
        for (LocatorFeed.Track t : LocatorFeed.get().tracks()) if (t.tier != LocatorFeed.Tier.HIDDEN) n++;
        return Integer.toString(n);
    }
}

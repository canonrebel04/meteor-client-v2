/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import baritone.api.BaritoneAPI;
import baritone.api.Settings;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.systems.config.Config;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.movement.*;
import meteordevelopment.meteorclient.systems.modules.movement.elytrafly.ElytraFly;
import meteordevelopment.meteorclient.systems.modules.movement.speed.Speed;
import meteordevelopment.meteorclient.systems.modules.player.Reach;
import meteordevelopment.meteorclient.utils.player.smooth.SmoothProfile;
import meteordevelopment.meteorclient.utils.debug.DebugLog;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Anticheat-safe profile for Combat Mode. While active it clamps KillAura, Baritone and the look profile to
 * vanilla-plausible behaviour, turns off modules whose movement or packets no vanilla client can produce, and
 * restores everything it changed when Combat Mode is turned off.
 *
 * <p>Checks addressed (typical names): reach (Grim Reach, NCP Reach, Vulcan Reach) via max-reach 2.9 / range 3.0 /
 * walls-range 0; aim and rotation (Grim AimModulo/AimDuplicateLook, Vulcan Aim, Polar rotation heuristics) via camera
 * aim through the Legit-Smooth look profile and Baritone freeLook off so look and movement agree; autoclicker and
 * killaura cadence (Vulcan/Intave AutoClicker, Grim/Polar KillAura) via cooldown-based attacks with cadence jitter and
 * a CPS cap; critical packets (NCP/Grim Criticals) by disabling Criticals; post-swap attacks (Grim BadPackets/autoswap
 * heuristics) by disabling the silent axe shield-break; prediction and simulation checks (Grim Simulation, NCP
 * SurvivalFly/NoFall, Vulcan Speed/Fly/Jesus/Velocity) by disabling Velocity, NoFall, Flight, Jesus, Step, Speed,
 * ElytraFly, Reach, Hitboxes, Scaffold, Burrow, ChorusControl (held teleport packets) and Timer, and by Baritone legit movement (no parkour, no assumed step/safe-walk/
 * water-walk, vanilla block reach, paced clicks). No setting guarantees zero bans.
 */
public final class AnticheatProfile {
    public enum Mode { Auto, On, Off }

    private static final List<Runnable> restore = new ArrayList<>();
    private static final Map<Class<? extends Module>, Boolean> disabledModules = new LinkedHashMap<>();
    private static boolean applied;

    private AnticheatProfile() {
    }

    /** Auto: on for multiplayer servers, off in singleplayer or a LAN world you host. */
    public static boolean wanted(Mode mode) {
        if (mode == Mode.On) return true;
        if (mode == Mode.Off) return false;
        Minecraft mc = Minecraft.getInstance();
        return !mc.hasSingleplayerServer();
    }

    public static boolean isApplied() {
        return applied;
    }

    public static void apply() {
        if (applied) return;
        applied = true;

        Module ka = Modules.get().get(KillAura.class);
        if (ka != null) {
            set(ka, "rotate", "Always");
            set(ka, "aim-mode", "Camera");      // real camera turns, never silent packet rotations
            set(ka, "limit-reach", "true");
            capNum(ka, "max-reach", 2.9);       // 3.0 vanilla minus margin for latency/hitbox interpolation
            capNum(ka, "range", 3.0);
            capNum(ka, "walls-range", 0.0);     // no hits through blocks
            capNum(ka, "max-cps", 8);
            floorNum(ka, "cadence-jitter", 2);
            set(ka, "custom-delay", "false");   // vanilla attack cooldown, full charge
            set(ka, "auto-shield-break", "false"); // silent slot swap + hit in one tick
            set(ka, "TPS-sync", "true");
        }

        for (Class<? extends Module> c : List.of(Criticals.class, Velocity.class, NoFall.class, Flight.class, Jesus.class, Step.class,
            Speed.class, ElytraFly.class, Reach.class, Hitboxes.class, Scaffold.class, Burrow.class, ChorusControl.class,
            meteordevelopment.meteorclient.systems.modules.world.Timer.class)) {
            Module m = Modules.get().get(c);
            if (m != null && m.isActive()) {
                disabledModules.put(c, true);
                m.toggle();
            }
        }

        Settings bs = BaritoneAPI.getSettings();
        setB(bs.freeLook, false);               // movement direction matches the visible look
        setB(bs.antiCheatCompatibility, true);
        setB(bs.allowParkour, false);
        setB(bs.allowParkourPlace, false);
        setB(bs.allowParkourAscend, false);
        setB(bs.assumeWalkOnWater, false);
        setB(bs.assumeStep, false);
        setB(bs.assumeSafeWalk, false);
        setB(bs.smoothLook, true);
        if (bs.blockReachDistance.value > 4.5f) {
            float old = bs.blockReachDistance.value;
            bs.blockReachDistance.value = 4.5f;
            restore.add(() -> bs.blockReachDistance.value = old);
        }
        if (bs.rightClickSpeed.value < 4) {
            int old = bs.rightClickSpeed.value;
            bs.rightClickSpeed.value = 4;
            restore.add(() -> bs.rightClickSpeed.value = old);
        }
        if (bs.blockBreakSpeed.value < 6) {
            int old = bs.blockBreakSpeed.value;
            bs.blockBreakSpeed.value = 6;
            restore.add(() -> bs.blockBreakSpeed.value = old);
        }

        Setting<SmoothProfile> look = Config.get().lookProfile;
        if (look.get() != SmoothProfile.LegitSmooth) {
            SmoothProfile old = look.get();
            look.set(SmoothProfile.LegitSmooth);
            restore.add(() -> look.set(old));
        }
        DebugLog.debug("Anticheat", "profile applied; disabled {}", disabledModules.keySet());
    }

    public static void revert() {
        if (!applied) return;
        applied = false;
        for (int i = restore.size() - 1; i >= 0; i--) {
            try { restore.get(i).run(); } catch (RuntimeException ignored) {}
        }
        restore.clear();
        for (Class<? extends Module> c : disabledModules.keySet()) {
            Module m = Modules.get().get(c);
            if (m != null && !m.isActive()) m.toggle();
        }
        disabledModules.clear();
    }

    @SuppressWarnings("unchecked")
    private static void set(Module m, String name, String value) {
        Setting<Object> s = (Setting<Object>) m.settings.get(name);
        if (s == null) return;
        Object old = s.get();
        if (String.valueOf(old).equalsIgnoreCase(value)) return;
        if (s.parse(value)) restore.add(() -> s.set(old));
    }

    @SuppressWarnings("unchecked")
    private static void capNum(Module m, String name, double max) {
        Setting<Object> s = (Setting<Object>) m.settings.get(name);
        if (s == null || !(s.get() instanceof Number n) || n.doubleValue() <= max) return;
        Object old = s.get();
        if (s.parse(old instanceof Integer ? Integer.toString((int) max) : Double.toString(max))) restore.add(() -> s.set(old));
    }

    @SuppressWarnings("unchecked")
    private static void floorNum(Module m, String name, double min) {
        Setting<Object> s = (Setting<Object>) m.settings.get(name);
        if (s == null || !(s.get() instanceof Number n) || n.doubleValue() >= min) return;
        Object old = s.get();
        if (s.parse(old instanceof Integer ? Integer.toString((int) min) : Double.toString(min))) restore.add(() -> s.set(old));
    }

    private static void setB(Settings.Setting<Boolean> s, boolean v) {
        if (s.value == v) return;
        boolean old = s.value;
        s.value = v;
        restore.add(() -> s.value = old);
    }
}

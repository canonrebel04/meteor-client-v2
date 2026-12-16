/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.render;

import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.text.TextRenderer;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.combat.search.SearchIntel;
import meteordevelopment.meteorclient.utils.entity.fakeplayer.FakePlayerEntity;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Remembers every player the server tracked for us and where they were last seen once tracking ends (they walked out
 * of entity-tracking range, vanished or logged). With feed-search on, live sightings and last-known positions go into
 * {@link SearchIntel}, so Combat Brain's search-when-idle can head for them.
 */
public class PlayerSightings extends Module {
    private static final long RETENTION = TimeUnit.MINUTES.toNanos(5);
    private static final int MAX_SIGHTINGS = 256;
    private static final Color TRACKED = new Color(212, 194, 255);
    private static final Color STALE = new Color(180, 180, 195);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> feedSearch = sgGeneral.add(new BoolSetting.Builder()
        .name("feed-search")
        .description("Publish sightings and last-known positions to Combat Brain's search intel.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> extrapolate = sgGeneral.add(new IntSetting.Builder()
        .name("extrapolate-seconds")
        .description("When a player leaves tracking range, project their last heading this many seconds ahead for the search lead (0 = last position only).")
        .defaultValue(4)
        .range(0, 30)
        .sliderRange(0, 15)
        .build()
    );

    private final Setting<Boolean> ignoreFriends = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-friends")
        .description("Don't list or publish friends.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> hud = sgGeneral.add(new BoolSetting.Builder()
        .name("show-list")
        .description("Draw the sightings list on screen.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> maxRows = sgGeneral.add(new IntSetting.Builder()
        .name("max-rows")
        .description("Rows in the on-screen list.")
        .defaultValue(8)
        .range(1, 32)
        .sliderRange(1, 16)
        .visible(hud::get)
        .build()
    );

    private final Map<UUID, Sighting> sightings = new HashMap<>();
    private final Set<UUID> trackedLastTick = new HashSet<>();
    private @Nullable ClientLevel level;
    private List<Sighting> rows = List.of();
    private int ticks;

    public PlayerSightings() {
        super(Categories.Render, "player-sightings", "Lists server-tracked players and their last known positions after tracking ends.");
    }

    @Override
    public void onDeactivate() {
        reset();
    }

    private void reset() {
        level = null;
        sightings.clear();
        trackedLastTick.clear();
        rows = List.of();
    }

    public List<Sighting> sightings() {
        return List.copyOf(sightings.values());
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        var world = mc.level;
        var self = mc.player;
        if (world != level) {
            reset();
            level = world;
        }
        if (world == null || self == null) return;
        ticks++;

        long now = System.nanoTime();
        boolean publishLive = feedSearch.get() && ticks % 10 == 0;
        Set<UUID> trackedNow = new HashSet<>();
        for (Player player : world.players()) {
            if (player == self || player.isRemoved() || player instanceof FakePlayerEntity) continue;
            if (ignoreFriends.get() && Friends.get().isFriend(player)) continue;
            UUID id = player.getUUID();
            trackedNow.add(id);
            Vec3 vel = player.position().subtract(player.xo, player.yo, player.zo);
            sightings.put(id, new Sighting(id, player.getGameProfile().name(), player.blockPosition(), vel, now));
            if (publishLive) SearchIntel.get().publishSighting(player);
        }

        // Tracking ended this tick: publish the last-known position (optionally projected along the last heading).
        for (UUID id : trackedLastTick) {
            if (trackedNow.contains(id)) continue;
            Sighting s = sightings.get(id);
            if (s == null || !feedSearch.get()) continue;
            double secs = extrapolate.get();
            double h = Math.min(Math.hypot(s.vel().x, s.vel().z), 1.0); // blocks/tick, cap at elytra-ish speeds
            double dx = 0, dz = 0;
            if (h > 0.02 && secs > 0) {
                dx = s.vel().x / Math.hypot(s.vel().x, s.vel().z) * h * 20 * secs;
                dz = s.vel().z / Math.hypot(s.vel().x, s.vel().z) * h * 20 * secs;
            }
            double radius = 24 + Math.hypot(dx, dz) * 0.5;
            SearchIntel.get().publishPoint("sight:" + id, SearchIntel.Kind.SIGHTING,
                s.pos().getX() + 0.5 + dx, (double) s.pos().getY(), s.pos().getZ() + 0.5 + dz, radius, id, s.name());
        }
        trackedLastTick.clear();
        trackedLastTick.addAll(trackedNow);

        sightings.values().removeIf(sighting -> now - sighting.seen() >= RETENTION);
        if (sightings.size() > MAX_SIGHTINGS) {
            sightings.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(Comparator.comparingLong(Sighting::seen)))
                .limit(sightings.size() - MAX_SIGHTINGS).map(Map.Entry::getKey).toList().forEach(sightings::remove);
        }
        var origin = self.blockPosition();
        rows = sightings.values().stream()
            .sorted(Comparator.comparing((Sighting sighting) -> !trackedNow.contains(sighting.id()))
                .thenComparingDouble(sighting -> trackedNow.contains(sighting.id()) ? sighting.pos().distSqr(origin) : now - sighting.seen())
                .thenComparing(Sighting::name))
            .limit(maxRows.get()).toList();
    }

    @EventHandler
    private void onRender(Render2DEvent event) {
        if (!hud.get() || mc.level != level || mc.player == null || rows.isEmpty()) return;
        var text = TextRenderer.get();
        long now = System.nanoTime();
        text.beginBig(event.graphics);
        double y = 30;
        for (Sighting sighting : rows) {
            boolean live = trackedLastTick.contains(sighting.id());
            long age = TimeUnit.NANOSECONDS.toSeconds(now - sighting.seen());
            String label = sighting.name() + " · " + (live ? "Tracked" : "Last seen " + age + "s ago") + " · " + sighting.pos().toShortString();
            text.render(label, 6, y, live ? TRACKED : STALE, true);
            y += text.getHeight() + 2;
        }
        text.end();
    }

    @Override
    public String getInfoString() {
        return sightings.isEmpty() ? null : Integer.toString(sightings.size());
    }

    public record Sighting(UUID id, String name, BlockPos pos, Vec3 vel, long seen) {}
}

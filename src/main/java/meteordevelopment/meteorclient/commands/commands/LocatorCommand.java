/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.commands.commands;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import meteordevelopment.meteorclient.commands.Command;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.search.LocatorFeed;
import meteordevelopment.meteorclient.systems.modules.combat.search.SearchIntel;
import meteordevelopment.meteorclient.systems.modules.world.LocatorTracker;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;
import net.minecraft.commands.SharedSuggestionProvider;

import java.util.List;

public class LocatorCommand extends Command {
    public LocatorCommand() {
        super("locator", "Locator Bar player tracking: list, goto, triangulate.", "loc");
    }

    @Override
    public void build(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.executes(ctx -> list());
        builder.then(literal("list").executes(ctx -> list()));
        builder.then(literal("clear").executes(ctx -> {
            LocatorFeed.get().clear();
            info("Cleared locator tracks.");
            return SINGLE_SUCCESS;
        }));
        builder.then(literal("intel").executes(ctx -> intel()));
        builder.then(literal("goto").then(argument("player", StringArgumentType.greedyString())
            .suggests((ctx, b) -> SharedSuggestionProvider.suggest(names(), b))
            .executes(ctx -> {
                LocatorFeed.Track t = track(ctx);
                if (t != null) info(Modules.get().get(LocatorTracker.class).goTo(t));
                return SINGLE_SUCCESS;
            })));
        builder.then(literal("triangulate").then(argument("player", StringArgumentType.greedyString())
            .suggests((ctx, b) -> SharedSuggestionProvider.suggest(names(), b))
            .executes(ctx -> {
                LocatorFeed.Track t = track(ctx);
                if (t != null) info(Modules.get().get(LocatorTracker.class).triangulate(t));
                return SINGLE_SUCCESS;
            })));
    }

    private static List<String> names() {
        return LocatorFeed.get().tracks().stream().map(t -> t.name).toList();
    }

    private LocatorFeed.Track track(CommandContext<ClientSuggestionProvider> ctx) {
        String name = StringArgumentType.getString(ctx, "player");
        LocatorFeed.Track t = LocatorFeed.get().find(name);
        if (t == null) error("No locator track for %s.", name);
        return t;
    }

    private int list() {
        List<LocatorFeed.Track> tracks = LocatorFeed.get().tracks();
        if (tracks.isEmpty()) {
            info("No players on the locator (%d waypoint packets seen). The server may have gamerule locator_bar off, or nobody is transmitting.", LocatorFeed.get().packetCount());
            return SINGLE_SUCCESS;
        }
        double px = mc.player != null ? mc.player.getX() : 0, pz = mc.player != null ? mc.player.getZ() : 0;
        for (LocatorFeed.Track t : tracks) info("(highlight)%s(default): %s", t.name, t.describe(px, pz));
        return SINGLE_SUCCESS;
    }

    private int intel() {
        var all = SearchIntel.get().snapshot();
        info("Search intel: %d candidates.", all.size());
        long now = System.currentTimeMillis();
        all.stream().sorted((a, b) -> Double.compare(b.decayedConfidence(now), a.decayedConfidence(now))).limit(12)
            .forEach(c -> info(" - %s (conf %.2f)", c.describe(), c.decayedConfidence(now)));
        return SINGLE_SUCCESS;
    }
}

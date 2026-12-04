/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.commands.commands;

import baritone.api.BaritoneAPI;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import meteordevelopment.meteorclient.commands.Command;
import meteordevelopment.meteorclient.utils.world.BuildCapture;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;

import java.io.IOException;

public final class BuildCaptureCommand extends Command {
    public BuildCaptureCommand() {
        super("build-capture", "Save the latest Baritone selection as a schematic.");
    }

    @Override
    public void build(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.then(argument("name", StringArgumentType.word())
            .executes(context -> capture(StringArgumentType.getString(context, "name"))));
    }

    private int capture(String name) {
        var server = mc.getSingleplayerServer();
        var level = mc.level;
        if (level == null || server == null || server.isPublished()) {
            error("Build capture requires a private singleplayer world.");
            return 0;
        }
        var selection = BaritoneAPI.getProvider().getPrimaryBaritone().getSelectionManager().getLastSelection();
        if (selection == null) {
            error("Select two corners with Baritone first.");
            return 0;
        }
        try {
            var tag = BuildCapture.snapshot(selection.min(), selection.max(), pos -> {
                if (level.isOutsideBuildHeight(pos) || !level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                    throw new IllegalArgumentException("Unloaded or out-of-bounds block at " + pos + ".");
                }
                return level.getBlockState(pos);
            });
            var output = BuildCapture.save(mc.gameDirectory.toPath(), name, tag);
            info("Saved %s in schematics.", output.getFileName().toString());
            return SINGLE_SUCCESS;
        } catch (IOException | IllegalArgumentException e) {
            error("Build capture failed: %s", e.getMessage());
            return 0;
        }
    }
}

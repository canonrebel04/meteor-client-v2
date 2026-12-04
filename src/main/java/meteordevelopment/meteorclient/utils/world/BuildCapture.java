/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.world;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class BuildCapture {
    private BuildCapture() {}

    public static CompoundTag snapshot(BlockPos a, BlockPos b, Function<BlockPos, BlockState> read) {
        int x0 = Math.min(a.getX(), b.getX());
        int y0 = Math.min(a.getY(), b.getY());
        int z0 = Math.min(a.getZ(), b.getZ());
        long width = (long) Math.max(a.getX(), b.getX()) - x0 + 1;
        long height = (long) Math.max(a.getY(), b.getY()) - y0 + 1;
        long length = (long) Math.max(a.getZ(), b.getZ()) - z0 + 1;
        if (width > 32 || height > 32 || length > 32 || width * height * length > 4096) {
            throw new IllegalArgumentException("Selection limit: 32 per axis and 4096 blocks total.");
        }
        var palette = new LinkedHashMap<String, Integer>();
        var data = new ByteArrayOutputStream((int) (width * height * length));
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    var pos = new BlockPos(x0 + x, y0 + y, z0 + z);
                    BlockState state = read.apply(pos);
                    if (state.hasBlockEntity()) throw new IllegalArgumentException("Block entity at " + pos + ".");
                    int index = palette.computeIfAbsent(key(state), _ -> palette.size());
                    while (index > 127) {
                        data.write((index & 127) | 128);
                        index >>>= 7;
                    }
                    data.write(index);
                }
            }
        }
        var entries = new CompoundTag();
        palette.forEach(entries::putInt);
        var tag = new CompoundTag();
        tag.putInt("Version", 2);
        tag.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        tag.putShort("Width", (short) width);
        tag.putShort("Height", (short) height);
        tag.putShort("Length", (short) length);
        tag.putInt("PaletteMax", palette.size());
        tag.put("Palette", entries);
        tag.putByteArray("BlockData", data.toByteArray());
        return tag;
    }

    public static Path save(Path gameDir, String name, CompoundTag tag) throws IOException {
        if (!name.matches("[a-zA-Z0-9_-]{1,48}")) {
            throw new IllegalArgumentException("Use 1–48 letters, digits, underscores, or hyphens.");
        }
        Path directory = gameDir.toRealPath().resolve("schematics");
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Not a real schematics directory");
        }
        Path output = directory.resolve(name + ".schem");
        OutputStream stream = Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try (stream) {
            NbtIo.writeCompressed(tag, stream);
        } catch (IOException failure) {
            try {
                Files.deleteIfExists(output);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        return output;
    }

    private static String key(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (!id.matches("\\w+:\\w+")) throw new IllegalArgumentException("Unsupported block ID: " + id);
        if (state.getProperties().isEmpty()) return id;
        return state.getProperties().stream().sorted(Comparator.comparing(Property::getName))
            .map(property -> entry(state, property)).collect(Collectors.joining(",", id + "[", "]"));
    }

    private static <T extends Comparable<T>> String entry(BlockState state, Property<T> property) {
        return property.getName() + "=" + property.getName(state.getValue(property));
    }
}

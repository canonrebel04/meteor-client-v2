/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.utils.world;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BuildCaptureTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void encodesXThenZThenYAndPreservesProperties() {
        var result = BuildCapture.snapshot(new BlockPos(11, 21, 31), new BlockPos(10, 20, 30), p -> {
            if (p.equals(new BlockPos(11, 20, 30))) return Blocks.STONE.defaultBlockState();
            if (p.equals(new BlockPos(10, 20, 31))) return Blocks.OAK_LOG.defaultBlockState()
                .setValue(BlockStateProperties.AXIS, Direction.Axis.X);
            if (p.equals(new BlockPos(10, 21, 30))) return Blocks.DIRT.defaultBlockState();
            return Blocks.AIR.defaultBlockState();
        });
        assertEquals(2, result.getIntOr("Version", 0));
        assertEquals(2, result.getShortOr("Width", (short) 0));
        assertEquals(2, result.getShortOr("Height", (short) 0));
        assertEquals(2, result.getShortOr("Length", (short) 0));
        assertArrayEquals(new byte[] {0, 1, 2, 0, 3, 0, 0, 0}, result.getByteArray("BlockData").orElseThrow());
        assertEquals(2, result.getCompound("Palette").orElseThrow().getIntOr("minecraft:oak_log[axis=x]", -1));
    }

    @Test
    void rejectsOversizeAndBlockEntities() {
        assertThrows(IllegalArgumentException.class, () -> BuildCapture.snapshot(BlockPos.ZERO,
            new BlockPos(31, 31, 4), _ -> fail("oversize selection must not read any block")));
        assertThrows(IllegalArgumentException.class, () -> BuildCapture.snapshot(BlockPos.ZERO, BlockPos.ZERO,
            _ -> Blocks.CHEST.defaultBlockState()));
    }

    @Test
    void writesCompressedFileWithoutOverwriting(@TempDir Path dir) throws Exception {
        var tag = BuildCapture.snapshot(BlockPos.ZERO, BlockPos.ZERO, _ -> Blocks.STONE.defaultBlockState());
        assertThrows(IllegalArgumentException.class, () -> BuildCapture.save(dir, "../escape", tag));
        assertFalse(Files.exists(dir.resolve("schematics")));
        var saved = BuildCapture.save(dir, "fixture", tag);
        assertEquals(dir.toRealPath().resolve("schematics/fixture.schem"), saved);
        assertEquals(tag, NbtIo.readCompressed(saved, NbtAccounter.create(1_048_576)));
        assertThrows(FileAlreadyExistsException.class, () -> BuildCapture.save(dir, "fixture", tag));
        assertEquals(tag, NbtIo.readCompressed(saved, NbtAccounter.create(1_048_576)));
    }
}

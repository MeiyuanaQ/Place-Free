package com.youthxin.placefree.placement;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/**
 * Block center in 1/64-block fixed-point world coordinates: every component is the
 * world coordinate multiplied by {@link #UNITS_PER_BLOCK}.
 */
public record PlacementPos(int x, int y, int z) {
    public static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * SectionPos.SECTION_SIZE;

    public double blockX() {
        return x / (double) UNITS_PER_BLOCK;
    }

    public double blockY() {
        return y / (double) UNITS_PER_BLOCK;
    }

    public double blockZ() {
        return z / (double) UNITS_PER_BLOCK;
    }

    public BlockPos blockPos() {
        return BlockPos.containing(blockX(), blockY(), blockZ());
    }

    public ChunkPos chunkPos() {
        return new ChunkPos(
                Math.floorDiv(x, UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(z, UNITS_PER_CHUNK_SECTION));
    }

    public SectionPos sectionPos() {
        return SectionPos.of(
                Math.floorDiv(x, UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(y, UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(z, UNITS_PER_CHUNK_SECTION));
    }
}

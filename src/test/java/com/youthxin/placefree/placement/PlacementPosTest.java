package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

class PlacementPosTest {
    @Test
    void centerOwnsExactlyOneSectionAtBoundaries() {
        // 64 units per block * 16 blocks per section = 1024 units per section edge.
        PlacementPos lowerEdge = new PlacementPos(1023, 40, 17);
        assertEquals(new ChunkPos(0, 0), lowerEdge.chunkPos());
        assertEquals(SectionPos.of(0, 0, 0), lowerEdge.sectionPos());

        PlacementPos upperEdge = new PlacementPos(1024, 40, 17);
        assertEquals(new ChunkPos(1, 0), upperEdge.chunkPos());
        assertEquals(SectionPos.of(1, 0, 0), upperEdge.sectionPos());

        PlacementPos origin = new PlacementPos(0, 0, 0);
        assertEquals(new ChunkPos(0, 0), origin.chunkPos());
        assertEquals(SectionPos.of(0, 0, 0), origin.sectionPos());
    }

    @Test
    void negativeCoordinatesFloorIntoTheContainingSectionAndChunk() {
        // One unit below zero already belongs to section/chunk -1, not 0.
        PlacementPos belowZero = new PlacementPos(-1, -1, -1);
        assertEquals(new ChunkPos(-1, -1), belowZero.chunkPos());
        assertEquals(SectionPos.of(-1, -1, -1), belowZero.sectionPos());

        // The exact negative edge stays in section -1; one unit past it drops to -2.
        PlacementPos negativeEdge = new PlacementPos(-1024, -1024, -1024);
        assertEquals(new ChunkPos(-1, -1), negativeEdge.chunkPos());
        assertEquals(SectionPos.of(-1, -1, -1), negativeEdge.sectionPos());

        PlacementPos pastNegativeEdge = new PlacementPos(-1025, 40, -1025);
        assertEquals(new ChunkPos(-2, -2), pastNegativeEdge.chunkPos());
        assertEquals(SectionPos.of(-2, 0, -2), pastNegativeEdge.sectionPos());
    }

    @Test
    void componentsConvertAtSixtyFourUnitsPerBlock() {
        PlacementPos pos = new PlacementPos(96, -32, 1);
        assertEquals(1.5, pos.blockX());
        assertEquals(-0.5, pos.blockY());
        assertEquals(1.0 / 64.0, pos.blockZ());
    }

    @Test
    void blockPosFloorsHalfAndWholeBlockBoundaries() {
        // Half a block (32 units) stays in the lower cell; a whole block (64) enters the next.
        assertEquals(new BlockPos(0, 0, 0), new PlacementPos(32, 32, 32).blockPos());
        assertEquals(new BlockPos(1, 1, 1), new PlacementPos(64, 64, 64).blockPos());
        assertEquals(new BlockPos(-1, -1, -1), new PlacementPos(-1, -1, -1).blockPos());
        assertEquals(new BlockPos(-1, 0, -1), new PlacementPos(-32, 32, -32).blockPos());
    }
}

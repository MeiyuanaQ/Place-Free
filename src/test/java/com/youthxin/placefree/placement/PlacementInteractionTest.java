package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The fail-closed capture contract shared by the Level, LevelTicks and ServerLevel mixins. */
class PlacementInteractionTest {
    private static final BlockPos ORIGIN = new BlockPos(3, 64, -7);
    private static BlockState closedDoor;
    private static BlockState openDoor;
    private static BlockState poweredOpenDoor;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
        closedDoor = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.OPEN, false);
        openDoor = closedDoor.setValue(DoorBlock.OPEN, true);
        poweredOpenDoor = openDoor.setValue(DoorBlock.POWERED, true);
    }

    private static PlacementInteraction.Capture capture() {
        // Capture identity checks need no world or player; native execution itself is GameTest-covered.
        return new PlacementInteraction.Capture(null, null, ORIGIN, closedDoor);
    }

    @Test
    void acceptsStateAndSuppressesExpectedSideEffects() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertTrue(PlacementInteraction.captureGameEvent(null, null, null, ORIGIN));

            PlacementInteraction.Captured captured = capture.finish(InteractionResult.SUCCESS).orElseThrow();
            assertSame(openDoor, captured.state());
            assertTrue(captured.sounds().isEmpty());
            assertEquals(1, captured.gameEvents().size());
        }
    }

    @Test
    void rejectsWrongOrigin() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertFalse(PlacementInteraction.captureSetBlock(null, ORIGIN.above(), openDoor, 10, 512));
            assertTrue(capture.finish(InteractionResult.SUCCESS).isEmpty());
        }
    }

    @Test
    void acceptsDifferentBlock() {
        try (PlacementInteraction.Capture capture = capture()) {
            BlockState flowerPot = Blocks.FLOWER_POT.defaultBlockState();
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, flowerPot, 10, 512));

            PlacementInteraction.Captured captured = capture.finish(InteractionResult.SUCCESS).orElseThrow();
            assertSame(flowerPot, captured.state());
        }
    }

    @Test
    void acceptsAirAsTheCommittedDeletionState() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertTrue(PlacementInteraction.captureSetBlock(
                    null, ORIGIN, Blocks.AIR.defaultBlockState(), 10, 512));

            PlacementInteraction.Captured captured = capture.finish(InteractionResult.SUCCESS).orElseThrow();
            assertTrue(captured.state().isAir());
        }
    }

    @Test
    void acceptsSequentialSameBlockWritesAndKeepsTheFinalState() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, poweredOpenDoor, 10, 512));
            assertSame(poweredOpenDoor, PlacementInteraction.captureBlockState(null, ORIGIN));

            PlacementInteraction.Captured captured = capture.finish(InteractionResult.SUCCESS).orElseThrow();
            assertSame(poweredOpenDoor, captured.state());
        }
    }

    @Test
    void illegalWriteAfterAnAcceptedWriteFailsTheWholeSession() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertFalse(PlacementInteraction.captureSetBlock(null, ORIGIN.above(), openDoor, 10, 512));
            assertFalse(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertTrue(capture.finish(InteractionResult.SUCCESS).isEmpty());
        }
    }

    @Test
    void virtualReadsReturnOriginalStateBeforeFirstWriteAndLatestAfterIt() {
        assertNull(PlacementInteraction.captureBlockState(null, ORIGIN));
        try (PlacementInteraction.Capture capture = capture()) {
            assertSame(closedDoor, PlacementInteraction.captureBlockState(null, ORIGIN));
            assertNull(PlacementInteraction.captureBlockState(null, ORIGIN.above()));
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertSame(openDoor, PlacementInteraction.captureBlockState(null, ORIGIN));
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, poweredOpenDoor, 10, 512));
            assertSame(poweredOpenDoor, PlacementInteraction.captureBlockState(null, ORIGIN));
        }
        assertNull(PlacementInteraction.captureBlockState(null, ORIGIN));
    }

    @Test
    void virtualFluidStateDerivesFromTheVirtualBlockState() {
        BlockState water = Blocks.WATER.defaultBlockState();
        assertFalse(water.getFluidState().isEmpty());
        try (PlacementInteraction.Capture capture =
                new PlacementInteraction.Capture(null, null, ORIGIN, water)) {
            BlockState virtual = PlacementInteraction.captureBlockState(null, ORIGIN);
            assertSame(water, virtual);
            assertSame(water.getFluidState(), virtual.getFluidState());
        }
    }

    @Test
    void nonConsumingResultWithActivityFailsAndRequiresRollback() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertTrue(capture.hasActivity());
            assertTrue(capture.finish(InteractionResult.PASS).isEmpty());
        }
    }

    @Test
    void nonConsumingResultWithoutActivityIsAnOrdinaryPass() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertFalse(capture.hasActivity());
            assertTrue(capture.finish(InteractionResult.PASS).isEmpty());
            assertFalse(capture.isInvalid());
        }
    }

    @Test
    void scheduledTickInvalidatesAnOtherwiseConsumingInteraction() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertTrue(PlacementInteraction.captureScheduleTick(ORIGIN));

            assertTrue(capture.isInvalid());
            assertTrue(capture.finish(InteractionResult.SUCCESS).isEmpty());
        }
    }

    @Test
    void capturesSoundForPostCommitReplay() {
        try (PlacementInteraction.Capture capture = capture()) {
            assertTrue(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
            assertTrue(PlacementInteraction.captureSound(
                    null, null, ORIGIN, SoundEvents.WOODEN_DOOR_OPEN, SoundSource.BLOCKS, 1.0F, 0.93F));

            PlacementInteraction.Captured captured = capture.finish(InteractionResult.SUCCESS).orElseThrow();
            assertEquals(1, captured.sounds().size());
            PlacementInteraction.CapturedSound sound = captured.sounds().get(0);
            assertEquals(net.minecraft.world.phys.Vec3.atCenterOf(ORIGIN), sound.pos());
            assertSame(SoundEvents.WOODEN_DOOR_OPEN, sound.sound().value());
            assertEquals(SoundSource.BLOCKS, sound.source());
            assertEquals(1.0F, sound.volume());
            assertEquals(0.93F, sound.pitch());
        }
    }

    @Test
    void stateReplacementKeepsOriginTransformOutlineMarkerAndSnapshot() {
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(17.0F, 43.0F, 9.0F), 0.5F);
        net.minecraft.nbt.CompoundTag snapshot = new net.minecraft.nbt.CompoundTag();
        snapshot.putInt("Content", 37);
        BlockPlacement original = new BlockPlacement(
                new PlacementPos(193, 4_097, -449), closedDoor, transform, true, snapshot);

        BlockPlacement replaced = PlacementInteraction.replaceState(original, openDoor);

        assertEquals(original.center(), replaced.center());
        assertEquals(original.transform(), replaced.transform());
        assertTrue(replaced.rememberOutline());
        assertEquals(snapshot, replaced.blockEntityData());
        assertSame(openDoor, replaced.state());
    }

    @Test
    void crossBlockReplacementDropsTheOldBlockEntitySnapshot() {
        BlockPlacement original = new BlockPlacement(
                new PlacementPos(193, 4_097, -449),
                closedDoor,
                PlacementTransform.IDENTITY,
                true,
                new net.minecraft.nbt.CompoundTag());

        BlockPlacement replaced = PlacementInteraction.replaceState(
                original, Blocks.POTTED_POPPY.defaultBlockState());

        assertEquals(original.center(), replaced.center());
        assertEquals(original.transform(), replaced.transform());
        assertTrue(replaced.rememberOutline());
        assertNull(replaced.blockEntityData());
        assertSame(Blocks.POTTED_POPPY.defaultBlockState(), replaced.state());
    }

    @Test
    void closeRestoresOrdinaryWorldBehavior() {
        try (PlacementInteraction.Capture ignored = capture()) {
            assertTrue(PlacementInteraction.captureScheduleTick(ORIGIN));
        }
        assertNull(PlacementInteraction.captureSetBlock(null, ORIGIN, openDoor, 10, 512));
        assertNull(PlacementInteraction.captureBlockState(null, ORIGIN));
        assertFalse(PlacementInteraction.captureScheduleTick(ORIGIN));
        assertFalse(PlacementInteraction.captureSound(
                null, null, ORIGIN, SoundEvents.WOODEN_DOOR_OPEN, SoundSource.BLOCKS, 1.0F, 1.0F));
    }
}

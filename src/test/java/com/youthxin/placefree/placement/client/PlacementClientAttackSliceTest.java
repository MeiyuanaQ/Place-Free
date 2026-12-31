package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.BreakPlacementPayload;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PlacementClientAttackSliceTest {
    private static final double DELTA = 1.0E-7;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void updateTargetOverloadsArePreserved() throws Exception {
        Method legacy = PlacementClientAttack.class.getDeclaredMethod("updateTarget", Minecraft.class);
        Method interpolated = PlacementClientAttack.class.getDeclaredMethod(
                "updateTarget", Minecraft.class, float.class);
        assertNotNull(legacy);
        assertNotNull(interpolated);
    }

    @Test
    void pickSegmentEndAlignsWithVanillaGameRendererPickDistance() {
        Vec3 from = new Vec3(10.0, 64.5, 20.0);
        Vec3 view = new Vec3(0.0, 0.0, 1.0);
        double blockRange = 4.5;

        BlockHitResult miss = BlockHitResult.miss(from.add(0.0, 0.0, blockRange), Direction.SOUTH, BlockPos.ZERO);
        Vec3 missEnd = PlacementClientAttack.pickSegmentEnd(from, view, miss, blockRange);
        assertEquals(from.z + blockRange, missEnd.z, DELTA);
        assertEquals(0.0, missEnd.x - from.x, DELTA);

        double hitDistance = 2.25;
        Vec3 hitLocation = from.add(0.0, 0.0, hitDistance);
        BlockHitResult blockHit = new BlockHitResult(hitLocation, Direction.SOUTH, BlockPos.ZERO, false);
        Vec3 hitEnd = PlacementClientAttack.pickSegmentEnd(from, view, blockHit, blockRange);
        assertEquals(Math.sqrt(hitLocation.distanceToSqr(from)), hitEnd.distanceTo(from), DELTA);
        assertEquals(hitDistance, hitEnd.distanceTo(from), DELTA);
        assertEquals(hitLocation.x, hitEnd.x, DELTA);
        assertEquals(hitLocation.z, hitEnd.z, DELTA);

        Vec3 diagonalView = new Vec3(1.0, 0.0, 1.0).normalize();
        Vec3 diagonalHit = from.add(diagonalView.scale(3.0));
        BlockHitResult diagonalOriginal = new BlockHitResult(diagonalHit, Direction.WEST, BlockPos.ZERO, false);
        Vec3 diagonalEnd = PlacementClientAttack.pickSegmentEnd(from, diagonalView, diagonalOriginal, blockRange);
        assertEquals(diagonalHit.x, diagonalEnd.x, DELTA);
        assertEquals(diagonalHit.y, diagonalEnd.y, DELTA);
        assertEquals(diagonalHit.z, diagonalEnd.z, DELTA);

        Vec3 nullOriginalEnd = PlacementClientAttack.pickSegmentEnd(from, view, null, blockRange);
        assertEquals(from.z + blockRange, nullOriginalEnd.z, DELTA);
    }

    @Test
    void blockTargetForHandlesMissingTargetsWithoutThrowing() {
        BlockPlacement active = new BlockPlacement(
                new PlacementPos(10, 640, 0), Blocks.STONE.defaultBlockState());
        BlockPlacement current = new BlockPlacement(
                new PlacementPos(20, 640, 0), Blocks.DIRT.defaultBlockState());
        PlacementTargeting.Target currentTarget = new PlacementTargeting.Target(
                current, new Vec3(2.0, 64.5, 0.0), new Vec3(0.0, 1.0, 0.0), 4.0);

        assertEquals(current, PlacementClientAttack.blockTargetFor(
                active, currentTarget, BreakPlacementPayload.Action.START));
        assertEquals(active, PlacementClientAttack.blockTargetFor(
                active, currentTarget, BreakPlacementPayload.Action.STOP));
        assertEquals(active, PlacementClientAttack.blockTargetFor(
                active, null, BreakPlacementPayload.Action.START));
        assertEquals(current, PlacementClientAttack.blockTargetFor(
                null, currentTarget, BreakPlacementPayload.Action.STOP));
        assertNull(PlacementClientAttack.blockTargetFor(
                null, null, BreakPlacementPayload.Action.START));
        assertNull(PlacementClientAttack.blockTargetFor(
                null, null, BreakPlacementPayload.Action.STOP));
    }

    @Test
    void routeBreakPacketSwallowsMissingStartAndStopTargets() {
        assertThrows(IllegalArgumentException.class,
                () -> new BreakPlacementPayload(BreakPlacementPayload.Action.START, null),
                "payload constructor is what would throw if routing did not swallow");

        for (BreakPlacementPayload.Action action : List.of(
                BreakPlacementPayload.Action.START, BreakPlacementPayload.Action.STOP)) {
            List<BreakPlacementPayload> sent = new ArrayList<>();
            boolean consumed = PlacementClientAttack.routeBreakPacket(action, true, null, sent::add);
            assertTrue(consumed, "must consume vanilla send for " + action + " so packet never hits block behind");
            assertTrue(sent.isEmpty(), "must not send a payload with a null target for " + action);
        }
    }

    @Test
    void routeBreakPacketPreservesNormalAndVanillaPaths() {
        BlockPlacement placement = new BlockPlacement(
                new PlacementPos(0, 640, 0), Blocks.STONE.defaultBlockState());

        List<BreakPlacementPayload> sent = new ArrayList<>();
        assertTrue(PlacementClientAttack.routeBreakPacket(
                BreakPlacementPayload.Action.START, true, placement, sent::add));
        assertEquals(1, sent.size());
        assertEquals(BreakPlacementPayload.Action.START, sent.get(0).action());
        assertEquals(placement, sent.get(0).target());

        sent.clear();
        assertTrue(PlacementClientAttack.routeBreakPacket(
                BreakPlacementPayload.Action.STOP, true, placement, sent::add));
        assertEquals(1, sent.size());
        assertEquals(placement, sent.get(0).target());

        sent.clear();
        assertTrue(PlacementClientAttack.routeBreakPacket(
                BreakPlacementPayload.Action.ABORT, true, null, sent::add));
        assertEquals(1, sent.size());
        assertEquals(BreakPlacementPayload.Action.ABORT, sent.get(0).action());
        assertNull(sent.get(0).target());

        sent.clear();
        assertFalse(PlacementClientAttack.routeBreakPacket(
                BreakPlacementPayload.Action.START, false, placement, sent::add));
        assertFalse(PlacementClientAttack.routeBreakPacket(
                BreakPlacementPayload.Action.START, false, null, sent::add));
        assertFalse(PlacementClientAttack.routeBreakPacket(null, true, placement, sent::add));
        assertTrue(sent.isEmpty(), "out-of-context or non-destroy packets pass through to vanilla");
    }
}

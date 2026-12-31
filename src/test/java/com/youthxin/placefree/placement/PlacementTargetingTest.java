package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Tie-breaking for placement ray targets independent of storage visit order. */
class PlacementTargetingTest {
    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void exactDistanceTiePrefersLowerAnchorRegardlessOfVisitOrder() {
        BlockPlacement lower = new BlockPlacement(
                new PlacementPos(32, 64, 32), Blocks.STONE.defaultBlockState());
        BlockPlacement higher = new BlockPlacement(
                new PlacementPos(96, 64, 32), Blocks.STONE.defaultBlockState());
        PlacementTargeting.Target higherTarget = target(higher, 4.0);
        PlacementTargeting.Target lowerTarget = target(lower, 4.0);

        assertTrue(PlacementTargeting.isPreferred(lower, 4.0, higherTarget));
        assertFalse(PlacementTargeting.isPreferred(higher, 4.0, lowerTarget));
    }

    @Test
    void strictlyCloserDistanceStillBeatsTheTieOrder() {
        BlockPlacement first = new BlockPlacement(
                new PlacementPos(32, 64, 32), Blocks.STONE.defaultBlockState());
        BlockPlacement second = new BlockPlacement(
                new PlacementPos(96, 64, 32), Blocks.STONE.defaultBlockState());

        assertTrue(PlacementTargeting.isPreferred(second, 1.0, target(first, 4.0)));
        assertFalse(PlacementTargeting.isPreferred(second, 9.0, target(first, 4.0)));
    }

    @Test
    void pickPrefilterDoesNotDropQuadProtrudingBeyondCoarseBox() {
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(0.4, 0.05, 0.05), new Vec3(0.4, 0.15, 0.05),
                new Vec3(0.4, 0.15, 0.15), new Vec3(0.4, 0.05, 0.15));
        ItemPlacement placement = item(new PlacementPos(32, 32, 32), new Vec3(0.2, 0.2, 0.2), quad);

        Vec3 from = new Vec3(0.95, 0.6, 0.6);
        Vec3 to = new Vec3(0.85, 0.6, 0.6);
        AABB segmentBox = new AABB(from, to);
        PlacementTargeting.Target target = PlacementTargeting.preferCandidate(
                placement, from, to, segmentBox, Double.MAX_VALUE, null);

        assertNotNull(target, "a ray hitting a pick quad outside the coarse OBB must still select the item");
        assertEquals(new Vec3(0.9, 0.6, 0.6), target.location());
        assertEquals(new Vec3(1.0, 0.0, 0.0), target.normal());
        assertEquals(0.05 * 0.05, target.distanceSquared(), 1.0E-9);
        assertNull(PlacementTargeting.preferCandidate(
                placement, from, to, new AABB(0.3, 0.6, 0.6, 0.7, 0.6, 0.6),
                Double.MAX_VALUE, null), "a segment inside the coarse box that never reaches the quad must miss");
    }

    @Test
    void eyeInsideCoarseBoxKeepsZeroDistancePickAgainstCloseVanillaHit() {
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(0.35, 0.05, 0.05), new Vec3(0.35, 0.15, 0.05),
                new Vec3(0.35, 0.15, 0.15), new Vec3(0.35, 0.05, 0.15));
        ItemPlacement placement = item(new PlacementPos(32, 32, 32), new Vec3(0.2, 0.2, 0.2), quad);
        Vec3 eye = new Vec3(0.65, 0.6, 0.6);
        Vec3 to = new Vec3(1.15, 0.6, 0.6);
        HitResult closeVanilla = new BlockHitResult(
                eye.add(0.01, 0.0, 0.0), Direction.UP, BlockPos.containing(eye), false);

        PlacementTargeting.Target target = PlacementTargeting.preferCandidate(
                placement, eye, to, new AABB(eye, to),
                closeVanilla.getLocation().distanceToSqr(eye), null);

        assertNotNull(target, "eye inside the placement's coarse box must keep its containment pick");
        assertEquals(0.0, target.distanceSquared());
        assertEquals(new Vec3(0.85, 0.6, 0.6), target.location());
    }

    @Test
    void equalDistanceTieResolvesIdenticallyInBothCandidateOrders() {
        ItemPlacement left = item(new PlacementPos(32, 32, 32), new Vec3(0.5, 0.5, 0.5),
                quadAtLocalX(0.25));
        ItemPlacement right = item(new PlacementPos(64, 32, 32), new Vec3(0.5, 0.5, 0.5),
                quadAtLocalX(-0.25));
        Vec3 from = new Vec3(1.75, 0.6, 0.6);
        Vec3 to = new Vec3(-0.25, 0.6, 0.6);

        assertEquals(left, reduce(from, to, List.of(left, right)).orElseThrow().placement());
        assertEquals(left, reduce(from, to, List.of(right, left)).orElseThrow().placement());
    }

    @Test
    void strictlyCloserCandidateBeatsTieOrderWinnerInBothCandidateOrders() {
        ItemPlacement fartherLowerAnchor = item(
                new PlacementPos(32, 32, 32), new Vec3(0.5, 0.5, 0.5), quadAtLocalX(0.25));
        ItemPlacement closerHigherAnchor = item(
                new PlacementPos(64, 32, 32), new Vec3(0.5, 0.5, 0.5), quadAtLocalX(0.0));
        Vec3 from = new Vec3(1.75, 0.6, 0.6);
        Vec3 to = new Vec3(-0.25, 0.6, 0.6);

        assertEquals(closerHigherAnchor, reduce(from, to, List.of(fartherLowerAnchor, closerHigherAnchor))
                .orElseThrow().placement());
        assertEquals(closerHigherAnchor, reduce(from, to, List.of(closerHigherAnchor, fartherLowerAnchor))
                .orElseThrow().placement());
    }

    private static java.util.Optional<PlacementTargeting.Target> reduce(
            Vec3 from, Vec3 to, List<Placement> candidates) {
        AABB segmentBox = new AABB(from, to);
        PlacementTargeting.Target best = null;
        for (Placement candidate : candidates) {
            PlacementTargeting.Target next = PlacementTargeting.preferCandidate(
                    candidate, from, to, segmentBox, Double.MAX_VALUE, best);
            if (next != null) {
                best = next;
            }
        }
        return java.util.Optional.ofNullable(best);
    }

    private static ItemGeometry.PickQuad quadAtLocalX(double x) {
        return new ItemGeometry.PickQuad(
                new Vec3(x, 0.05, 0.05), new Vec3(x, 0.15, 0.05),
                new Vec3(x, 0.15, 0.15), new Vec3(x, 0.05, 0.15));
    }

    private static ItemPlacement item(PlacementPos center, Vec3 halfExtents, ItemGeometry.PickQuad quad) {
        return new ItemPlacement(center, new ItemStack(Items.APPLE), PlacementTransform.IDENTITY,
                new ItemGeometry(halfExtents, 1.0F, List.of(quad)));
    }

    private static PlacementTargeting.Target target(Placement placement, double distanceSquared) {
        return new PlacementTargeting.Target(
                placement, Vec3.ZERO, new Vec3(0.0, 1.0, 0.0), distanceSquared);
    }
}

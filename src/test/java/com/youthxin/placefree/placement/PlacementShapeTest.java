package com.youthxin.placefree.placement;

import static com.youthxin.placefree.placement.PlacementShape.LocalBox.UNIT_CUBE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Issue 08 geometry: exact OBB picking/adjacency/overlap and the 1/16 voxelized collision shape.
 * Issue 10 adds the depth offset along the struck face normal. Issue 36 generalizes the box to
 * per-axis half extents plus a local center offset; every unit-cube expectation is unchanged.
 * Issue 12 adds the scale combinations: scaled support, scale-rotation-depth composition,
 * scaled-face clipping and the scaled offset box.
 * Slice 1 adds the inverse mapping to origin-cell local coordinates (toBlockLocal /
 * toLocalNormal) and Target.localHit's write-back at the anchor cell.
 * Position quantization runs on the 1/64 lattice while collision sampling stays 1/16.
 * Every expected number is hand-computed from the transform, never from the production math.
 */
class PlacementShapeTest {
    @BeforeAll
    static void bootstrap() {
        // The two-part door/bed regressions construct real vanilla block states; the plain-JVM
        // bootstrap registers and freezes the vanilla registries headlessly.
        NeoForgeTestBootstrap.bootstrap();
    }

    private static final double COS45 = Math.sqrt(0.5);
    private static final PlacementPos CENTER = new PlacementPos(32, 32, 32);
    private static final PlacementTransform YAW45 =
            new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F);
    private static final PlacementTransform ROLL45 =
            new PlacementTransform(new PlacementRotation(0.0F, 0.0F, 45.0F), 1.0F);
    private static final PlacementTransform PITCH45 =
            new PlacementTransform(new PlacementRotation(45.0F, 0.0F, 0.0F), 1.0F);
    private static final PlacementTransform HALF = new PlacementTransform(PlacementRotation.IDENTITY, 0.5F);
    /** Bottom half of the anchor cell: box [0,1] x [0,0.5] x [0,1] around CENTER, unrotated. */
    private static final PlacementShape.LocalBox BOTTOM_HALF =
            new PlacementShape.LocalBox(new Vec3(0.5, 0.25, 0.5), new Vec3(0.0, -0.25, 0.0));
    /** Top half of the anchor cell: box [0,1] x [0.5,1] x [0,1] around CENTER, unrotated. */
    private static final PlacementShape.LocalBox TOP_HALF =
            new PlacementShape.LocalBox(new Vec3(0.5, 0.25, 0.5), new Vec3(0.0, 0.25, 0.0));

    @Test
    void axisAlignedFaceKeepsTheAimedTangentialPosition() {
        // The pre-transform rule: hit + normal * 0.5, quantized. round(1.06*64)=68,
        // round(2.5*64)=160, round(-2.94*64)=-188.
        PlacementShape.Hit hit = new PlacementShape.Hit(new Vec3(1.06, 2.0, -2.94), new Vec3(0.0, 1.0, 0.0));

        PlacementPos center = PlacementShape.placeAgainst(hit, PlacementTransform.IDENTITY, UNIT_CUBE, 0.0);

        assertEquals(new PlacementPos(68, 160, -188), center);
    }

    @Test
    void rotatedTargetFaceIsStruckAtItsRealPlaneAndPlacedFlush() {
        // Yaw 45 about Y maps the local +X axis to (cos45, 0, -sin45). A ray along +X at y=0.5,
        // z=0.7 meets the -X face where (x-0.5)*cos45 - (0.7-0.5)*sin45 = -0.5.
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);

        Optional<PlacementShape.Hit> hit = shape.clip(new Vec3(-2.0, 0.5, 0.7), new Vec3(2.0, 0.5, 0.7));

        assertTrue(hit.isPresent(), "the ray must strike the rotated face");
        assertEquals(0.5 - (0.5 - 0.2 * COS45) / COS45, hit.get().location().x, 1.0E-6);
        assertEquals(0.5, hit.get().location().y, 1.0E-6);
        assertEquals(0.7, hit.get().location().z, 1.0E-6);
        assertEquals(-COS45, hit.get().normal().x, 1.0E-6);
        assertEquals(0.0, hit.get().normal().y, 1.0E-6);
        assertEquals(COS45, hit.get().normal().z, 1.0E-6);
        // Flush against that face: the incoming axis-aligned unit box touches the 45-degree face
        // with its own edge, so its support along n̂ is 0.5*(cos45+sin45) = 0.70711:
        // hit + n̂ * 0.70711 = (-0.50711, 0.5, 1.2) -> (-32, 32, 77).
        assertEquals(
                new PlacementPos(-32, 32, 77),
                PlacementShape.placeAgainst(hit.get(), PlacementTransform.IDENTITY, UNIT_CUBE, 0.0));
    }

    @Test
    void rotatedIncomingBoxUsesItsSupportAlongTheFaceNormal() {
        // Roll 45 about Z tilts both in-plane axes 45 from vertical, so the support along UP is
        // 0.5 * (sin45 + cos45) = 0.70711: the center lands at 1.70711 -> round(109.25) = 109.
        PlacementShape.Hit hit = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));

        PlacementPos center = PlacementShape.placeAgainst(hit, ROLL45, UNIT_CUBE, 0.0);

        assertEquals(new PlacementPos(32, 109, 32), center);
    }

    @Test
    void scaledIncomingBoxHalvesTheFaceOffset() {
        PlacementShape.Hit hit = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));

        assertEquals(
                new PlacementPos(32, 80, 32),
                PlacementShape.placeAgainst(hit, HALF, UNIT_CUBE, 0.0));
    }

    @Test
    void depthPushesAndPullsTheCenterAlongTheAxisAlignedFaceNormal() {
        PlacementShape.Hit hit = new PlacementShape.Hit(new Vec3(1.06, 2.0, -2.94), new Vec3(0.0, 1.0, 0.0));

        // +8/64: y = 2.0 + 0.5 + 0.125 = 2.625 -> 168; the tangential aim is untouched.
        assertEquals(
                new PlacementPos(68, 168, -188),
                PlacementShape.placeAgainst(hit, PlacementTransform.IDENTITY, UNIT_CUBE, 0.125));
        // -4/64 pulls toward the target: y = 2.4375 -> 156.
        assertEquals(
                new PlacementPos(68, 156, -188),
                PlacementShape.placeAgainst(hit, PlacementTransform.IDENTITY, UNIT_CUBE, -0.0625));
    }

    @Test
    void depthPushesAlongTheObliqueFaceNormal() {
        // Same yaw-45 strike as above: hit (-0.00710678, 0.5, 0.7), n̂ (-cos45, 0, cos45),
        // flush support cos45. With depth 0.25 the offset along n̂ is 0.95710678:
        // center (-0.68388348, 0.5, 1.37677670) -> round(-43.77) = -44, round(88.11) = 88.
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);
        Optional<PlacementShape.Hit> hit = shape.clip(new Vec3(-2.0, 0.5, 0.7), new Vec3(2.0, 0.5, 0.7));
        assertTrue(hit.isPresent(), "the ray must strike the rotated face");

        assertEquals(
                new PlacementPos(-44, 32, 88),
                PlacementShape.placeAgainst(hit.get(), PlacementTransform.IDENTITY, UNIT_CUBE, 0.25));
    }

    @Test
    void subLatticeFineDepthQuantizesToTheSixtyFourthLattice() {
        PlacementShape.Hit hit = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));

        // 0.6/64 past flush: y = 1.509375 -> round(96.6) = 97.
        assertEquals(
                new PlacementPos(32, 97, 32),
                PlacementShape.placeAgainst(hit, PlacementTransform.IDENTITY, UNIT_CUBE, 0.009375));
        // 0.4/64 stays below half a lattice cell: y = 1.50625 -> round(96.4) = 96, flush.
        assertEquals(
                new PlacementPos(32, 96, 32),
                PlacementShape.placeAgainst(hit, PlacementTransform.IDENTITY, UNIT_CUBE, 0.00625));
        // Exactly one fine notch (1/64) lands on the next lattice point: y = 1.515625 -> 97.
        assertEquals(
                new PlacementPos(32, 97, 32),
                PlacementShape.placeAgainst(hit, PlacementTransform.IDENTITY, UNIT_CUBE, 0.015625));
    }

    @Test
    void halfLatticeTiesRoundTowardPositiveInfinity() {
        // Math.round semantics on the 1/64 lattice: +96.5 -> 97, but -160.5 -> -160.
        PlacementShape.Hit up = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));
        // depth 0.5/64: y = 1.5078125 -> 96.5 -> 97.
        assertEquals(
                new PlacementPos(32, 97, 32),
                PlacementShape.placeAgainst(up, PlacementTransform.IDENTITY, UNIT_CUBE, 0.0078125));
        PlacementShape.Hit down = new PlacementShape.Hit(new Vec3(0.5, -2.0, 0.5), new Vec3(0.0, -1.0, 0.0));
        // Flush y = -2.5 -> -160; depth 0.5/64 along DOWN: y = -2.5078125 -> -160.5 -> -160.
        assertEquals(
                new PlacementPos(32, -160, 32),
                PlacementShape.placeAgainst(down, PlacementTransform.IDENTITY, UNIT_CUBE, 0.0078125));
    }

    @Test
    void subLatticeFineDepthOnAnObliqueFaceRoundsEachAxisIndependently() {
        // Same yaw-45 strike: hit (-0.00710678, 0.5, 0.7), n̂ (-cos45, 0, cos45), support cos45.
        // depth 0.0375 (2.4/64): offset along n̂ 0.74460678 -> center (-0.53362329, 0.5, 1.22651650)
        // -> round(-34.15) = -34 and round(78.497) = 78: each axis crosses its own lattice boundary.
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);
        Optional<PlacementShape.Hit> hit = shape.clip(new Vec3(-2.0, 0.5, 0.7), new Vec3(2.0, 0.5, 0.7));
        assertTrue(hit.isPresent(), "the ray must strike the rotated face");

        assertEquals(
                new PlacementPos(-34, 32, 78),
                PlacementShape.placeAgainst(hit.get(), PlacementTransform.IDENTITY, UNIT_CUBE, 0.0375));
        // One fine notch (1/64) advances each axis by its own lattice step:
        // center (-0.51815532, 0.5, 1.21104854) -> (-33, 32, 78).
        assertEquals(
                new PlacementPos(-33, 32, 78),
                PlacementShape.placeAgainst(hit.get(), PlacementTransform.IDENTITY, UNIT_CUBE, 0.015625));
    }

    @Test
    void clipMissesOutsideTheSegmentAndReturnsTheExitFaceFromInside() {
        PlacementShape shape = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, UNIT_CUBE);

        assertTrue(shape.clip(new Vec3(-2.0, 0.5, 0.5), new Vec3(-1.0, 0.5, 0.5)).isEmpty());
        assertTrue(shape.clip(new Vec3(0.5, 0.5, 0.5), new Vec3(0.5, 0.75, 0.5)).isEmpty());

        Optional<PlacementShape.Hit> exit = shape.clip(new Vec3(0.5, 0.5, 0.5), new Vec3(0.5, -3.0, 0.5));
        assertTrue(exit.isPresent(), "a ray starting inside must report the exit face");
        assertEquals(0.0, exit.get().location().y, 1.0E-9);
        assertEquals(0.0, exit.get().normal().x, 1.0E-9);
        assertEquals(-1.0, exit.get().normal().y, 1.0E-9);
        assertEquals(0.0, exit.get().normal().z, 1.0E-9);
    }

    @Test
    void overlapTestRejectsTheBoundingBoxCornerTheRotatedBoxDoesNotReach() {
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);
        // The diamond |x-0.5| + |z-0.5| <= 0.7071 never reaches [1.0,1.2] x [1.0,1.2],
        // although the rotated bounding box [-0.207,1.207] does.
        AABB corner = new AABB(1.0, 0.4, 1.0, 1.2, 0.6, 1.2);
        assertTrue(shape.bounds().intersects(corner), "the bounding boxes must overlap for this case");
        assertFalse(shape.intersects(corner), "the exact OBB must reject its own bounding-box corner");
        assertTrue(shape.intersects(new AABB(0.4, 0.4, 0.4, 0.6, 0.6, 0.6)));
    }

    @Test
    void unrotatedCollisionShapeIsExactAtFullAndHalfScale() {
        VoxelShape full = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, UNIT_CUBE).collisionShape();
        assertEquals(new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), full.bounds());

        VoxelShape half = PlacementShape.of(CENTER, HALF, UNIT_CUBE).collisionShape();
        assertEquals(new AABB(0.25, 0.25, 0.25, 0.75, 0.75, 0.75), half.bounds());
    }

    @Test
    void voxelizedRotationStaysWithinOneSixteenthAndFillsNoCorner() {
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);
        VoxelShape voxels = shape.collisionShape();
        AABB exact = shape.bounds();
        AABB approx = voxels.bounds();
        double sixth = 1.0 / 16.0;
        assertTrue(approx.minX >= exact.minX - sixth && approx.maxX <= exact.maxX + sixth);
        assertTrue(approx.minY >= exact.minY - sixth && approx.maxY <= exact.maxY + sixth);
        assertTrue(approx.minZ >= exact.minZ - sixth && approx.maxZ <= exact.maxZ + sixth);
        // No invisible fill: the bounding-box corner the OBB misses stays empty.
        assertFalse(Shapes.joinIsNotEmpty(
                voxels, Shapes.create(new AABB(1.0, 0.4, 1.0, 1.2, 0.6, 1.2)), BooleanOp.AND));
        // Every merged voxel box is sampled from inside the exact OBB.
        List<AABB> boxes = voxels.toAabbs();
        assertFalse(boxes.isEmpty());
        for (AABB box : boxes) {
            assertTrue(shape.contains(box.getCenter()), "voxel box outside the OBB: " + box);
        }
    }

    @Test
    void collisionContributionProtrudesNoMoreThanTheBroadphaseWidening() {
        // The collision broadphase tests the exact OBB against a box widened by VOXEL_PROTRUSION;
        // that stays conservative only while the sampled cells stay inside the same widening.
        // Protrusion is half a 1/16 collision cell, independent of the 1/64 position lattice.
        assertEquals(1.0 / 32.0, PlacementShape.VOXEL_PROTRUSION, 0.0);
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);
        AABB allowed = shape.bounds().inflate(PlacementShape.VOXEL_PROTRUSION);
        AABB voxels = shape.collisionShape().bounds();

        assertTrue(allowed.contains(new Vec3(voxels.minX, voxels.minY, voxels.minZ)),
                "voxel min corner escaped the broadphase widening: " + voxels);
        assertTrue(allowed.contains(new Vec3(voxels.maxX, voxels.maxY, voxels.maxZ)),
                "voxel max corner escaped the broadphase widening: " + voxels);
    }

    @Test
    void collisionShapeFollowsThePlacementCenter() {
        VoxelShape origin = PlacementShape.of(CENTER, YAW45, UNIT_CUBE).collisionShape();
        VoxelShape moved = PlacementShape.of(new PlacementPos(32 + 128, 32 - 64, 32 + 192), YAW45, UNIT_CUBE)
                .collisionShape();

        assertEquals(origin.bounds().move(2.0, -1.0, 3.0), moved.bounds());
    }

    @Test
    void collisionVoxelsStayOneSixteenthWideAtAFineAnchor() {
        // A 1/64 anchor offset (1/64, 0, 3/64) is not 1/16-aligned: the cached template merely
        // translates, so the voxel pattern keeps its 1/16 cell structure instead of re-sampling
        // on the world lattice.
        PlacementShape base = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);
        PlacementShape moved = PlacementShape.of(new PlacementPos(32 + 1, 32, 32 + 3), YAW45, UNIT_CUBE);
        double dx = 1.0 / 64.0;
        double dz = 3.0 / 64.0;

        assertEquals(base.bounds().move(dx, 0.0, dz), moved.bounds());
        assertEquals(base.collisionShape().bounds().move(dx, 0.0, dz), moved.collisionShape().bounds());
        List<AABB> baseBoxes = base.collisionShape().toAabbs();
        List<AABB> movedBoxes = moved.collisionShape().toAabbs();
        assertFalse(baseBoxes.isEmpty());
        assertEquals(baseBoxes.size(), movedBoxes.size());
        for (int i = 0; i < baseBoxes.size(); i++) {
            assertEquals(baseBoxes.get(i).move(dx, 0.0, dz), movedBoxes.get(i));
        }
        // Every merged voxel box spans whole 1/16 cells, never 1/64 fragments.
        for (AABB box : movedBoxes) {
            assertEquals(Math.round(box.getXsize() * 16.0) / 16.0, box.getXsize(), 1.0E-9);
            assertEquals(Math.round(box.getYsize() * 16.0) / 16.0, box.getYsize(), 1.0E-9);
            assertEquals(Math.round(box.getZsize() * 16.0) / 16.0, box.getZsize(), 1.0E-9);
        }
    }

    @Test
    void voxelizedTiltAboutXAndZStaysWithinOneSixteenthAndFillsNoCorner() {
        // Issue 11: X45 diamonds the Y/Z cross-section and Z45 the X/Y one, exactly as yaw
        // diamonds X/Z. CENTER is (0.5, 0.5, 0.5) and each tilt's extents are (0.5, c, c) up to
        // axis permutation, c = 0.70710678. The probed corners sit at two offsets >= 0.5 each,
        // so |d1| + |d2| >= 1.0 > c + 1/16 = 0.7696: outside even the voxelized diamond.
        assertVoxelizedTilt(PlacementShape.of(CENTER, PITCH45, UNIT_CUBE), new AABB(0.4, 1.0, 1.0, 0.6, 1.2, 1.2));
        assertVoxelizedTilt(PlacementShape.of(CENTER, ROLL45, UNIT_CUBE), new AABB(1.0, 1.0, 0.4, 1.2, 1.2, 0.6));
    }

    @Test
    void offsetBoxBoundsAndCollisionFollowTheLocalBox() {
        // Issue 36: bottom half of the anchor cell. Box center (0.5, 0.25, 0.5), half extents
        // (0.5, 0.25, 0.5) -> [0,1] x [0,0.5] x [0,1]; lattice-aligned, so voxelization is exact.
        PlacementShape shape = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, BOTTOM_HALF);

        assertEquals(new AABB(0.0, 0.0, 0.0, 1.0, 0.5, 1.0), shape.bounds());
        assertEquals(new AABB(0.0, 0.0, 0.0, 1.0, 0.5, 1.0), shape.collisionShape().bounds());
        assertTrue(shape.contains(new Vec3(0.5, 0.25, 0.5)));
        assertFalse(shape.contains(new Vec3(0.5, 0.75, 0.5)));
        // SAT against the offset box: the empty upper half of the cell is rejected.
        assertFalse(shape.intersects(new AABB(0.4, 0.6, 0.4, 0.6, 0.8, 0.6)));
        assertTrue(shape.intersects(new AABB(0.4, 0.1, 0.4, 0.6, 0.3, 0.6)));
    }

    @Test
    void clipStrikesTheOffsetBoxAtItsRealFaces() {
        PlacementShape shape = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, BOTTOM_HALF);

        // A downward ray meets the box top y=0.5, not the anchor cell's y=1.
        Optional<PlacementShape.Hit> top = shape.clip(new Vec3(0.5, 2.0, 0.5), new Vec3(0.5, -1.0, 0.5));
        assertTrue(top.isPresent(), "the ray must strike the offset box top");
        assertEquals(0.5, top.get().location().y, 1.0E-9);
        assertEquals(1.0, top.get().normal().y, 1.0E-9);
        // From inside the half box the exit face is the bottom y=0.
        Optional<PlacementShape.Hit> exit = shape.clip(new Vec3(0.5, 0.25, 0.5), new Vec3(0.5, -3.0, 0.5));
        assertTrue(exit.isPresent(), "a ray starting inside must report the exit face");
        assertEquals(0.0, exit.get().location().y, 1.0E-9);
        assertEquals(-1.0, exit.get().normal().y, 1.0E-9);
        // A ray through the empty upper half of the anchor cell misses.
        assertTrue(shape.clip(new Vec3(-2.0, 0.75, 0.5), new Vec3(2.0, 0.75, 0.5)).isEmpty());
    }

    @Test
    void placeAgainstUsesRealExtentsAndTheOffsetNormalProjection() {
        PlacementShape.Hit ground = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));

        // Bottom half: support along UP = 0.25, rotated offset projects to -0.25 on UP:
        // anchor y = 1 + 0.25 - (-0.25) = 1.5 -> 96; the box itself spans [1, 1.5].
        assertEquals(
                new PlacementPos(32, 96, 32),
                PlacementShape.placeAgainst(ground, PlacementTransform.IDENTITY, BOTTOM_HALF, 0.0));
        // Top half: support 0.25, offset projection +0.25: anchor y = 1.0 -> 64; box [1, 1.5].
        assertEquals(
                new PlacementPos(32, 64, 32),
                PlacementShape.placeAgainst(ground, PlacementTransform.IDENTITY, TOP_HALF, 0.0));
        // Roll 45 about Z: axes X=(c,s,0), Y=(-s,c,0), c=s=0.70710678. Support along UP is
        // 0.5*s + 0.25*c = 0.53033; the rotated offset (0.25*s, -0.25*c, 0) projects to
        // -0.17678 on UP: anchor y = 1 + 0.53033 + 0.17678 = 1.70711 -> round(109.25) = 109.
        // Only the normal projection is subtracted, so the tangential aim x=0.5 stays 32
        // despite the rotated offset's x component.
        assertEquals(
                new PlacementPos(32, 109, 32),
                PlacementShape.placeAgainst(ground, ROLL45, BOTTOM_HALF, 0.0));
    }

    @Test
    void differentLocalBoxesDoNotShareVoxelTemplates() {
        // Same identity transform, two different local boxes: the cache key includes the box,
        // so each voxelizes its own geometry instead of reusing the other's template.
        VoxelShape bottom = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, BOTTOM_HALF).collisionShape();
        VoxelShape top = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, TOP_HALF).collisionShape();

        assertEquals(new AABB(0.0, 0.0, 0.0, 1.0, 0.5, 1.0), bottom.bounds());
        assertEquals(new AABB(0.0, 0.5, 0.0, 1.0, 1.0, 1.0), top.bounds());
    }

    @Test
    void voxelizedOffsetBoxStaysWithinOneSixteenth() {
        // Yaw 45 diamonds the X/Z cross-section (extent 0.70711) while the Y extent stays 0.25
        // around the box center y=0.25: exact bounds [-0.20711,1.20711] x [0,0.5] x [-0.20711,1.20711].
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, BOTTOM_HALF);
        VoxelShape voxels = shape.collisionShape();
        AABB exact = shape.bounds();
        AABB approx = voxels.bounds();
        double sixth = 1.0 / 16.0;
        assertTrue(approx.minX >= exact.minX - sixth && approx.maxX <= exact.maxX + sixth);
        assertTrue(approx.minY >= exact.minY - sixth && approx.maxY <= exact.maxY + sixth);
        assertTrue(approx.minZ >= exact.minZ - sixth && approx.maxZ <= exact.maxZ + sixth);
        List<AABB> boxes = voxels.toAabbs();
        assertFalse(boxes.isEmpty());
        for (AABB box : boxes) {
            assertTrue(shape.contains(box.getCenter()), "voxel box outside the OBB: " + box);
        }
    }

    @Test
    void scaledIncomingBoxSupportsItselfAtThreeQuartersScale() {
        // Issue 12: scale 0.75 unit cube on the UP face: support = 0.5 * 0.75 = 0.375.
        // Flush: y = 1 + 0.375 = 1.375 -> 88; depth +0.125: y = 1.5 -> 96. x/z stay at the aim's 32.
        PlacementShape.Hit hit = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));
        PlacementTransform threeQuarters = new PlacementTransform(PlacementRotation.IDENTITY, 0.75F);

        assertEquals(
                new PlacementPos(32, 88, 32),
                PlacementShape.placeAgainst(hit, threeQuarters, UNIT_CUBE, 0.0));
        assertEquals(
                new PlacementPos(32, 96, 32),
                PlacementShape.placeAgainst(hit, threeQuarters, UNIT_CUBE, 0.125));
    }

    @Test
    void scaleRotationAndDepthComposeInTheIncomingSupport() {
        PlacementShape.Hit hit = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));
        // Yaw 45 at scale 0.5 keeps axisY vertical: support along UP = 0.5 * 0.5 = 0.25.
        // Flush y = 1.25 -> 80; depth +0.125: y = 1.375 -> 88; depth -0.0625: y = 1.1875 -> 76.
        PlacementTransform halfYaw = new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        assertEquals(new PlacementPos(32, 80, 32), PlacementShape.placeAgainst(hit, halfYaw, UNIT_CUBE, 0.0));
        assertEquals(new PlacementPos(32, 88, 32), PlacementShape.placeAgainst(hit, halfYaw, UNIT_CUBE, 0.125));
        assertEquals(new PlacementPos(32, 76, 32), PlacementShape.placeAgainst(hit, halfYaw, UNIT_CUBE, -0.0625));
        // Roll 45 at scale 0.5 tilts both in-plane axes: support = 0.25 * (sin45 + cos45)
        // = 0.35355339; y = 1.35355339 -> *64 = 86.627 -> 87, distinct from yaw's flush 80.
        PlacementTransform halfRoll = new PlacementTransform(new PlacementRotation(0.0F, 0.0F, 45.0F), 0.5F);
        assertEquals(new PlacementPos(32, 87, 32), PlacementShape.placeAgainst(hit, halfRoll, UNIT_CUBE, 0.0));
    }

    @Test
    void clipStrikesTheScaledRotatedFaceAtItsRealPlane() {
        // Yaw 45 at scale 0.5: the diamond |dx| + |dz| <= 0.25 * sqrt(2) = 0.35355339 around
        // (0.5, 0.5). A ray along +X at y=0.5, z=0.7 meets the -X face where
        // (x-0.5)*cos45 - 0.2*sin45 = -0.25: x = 0.7 - 0.25/cos45 = 0.34644661 (the unscaled
        // plane would strike at -0.00710678). Outward normal (-cos45, 0, cos45).
        PlacementTransform halfYaw = new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        PlacementShape shape = PlacementShape.of(CENTER, halfYaw, UNIT_CUBE);

        Optional<PlacementShape.Hit> hit = shape.clip(new Vec3(-2.0, 0.5, 0.7), new Vec3(2.0, 0.5, 0.7));

        assertTrue(hit.isPresent(), "the ray must strike the scaled rotated face");
        assertEquals(0.34644661, hit.get().location().x, 1.0E-6);
        assertEquals(0.5, hit.get().location().y, 1.0E-6);
        assertEquals(0.7, hit.get().location().z, 1.0E-6);
        assertEquals(-COS45, hit.get().normal().x, 1.0E-6);
        assertEquals(0.0, hit.get().normal().y, 1.0E-6);
        assertEquals(COS45, hit.get().normal().z, 1.0E-6);
        // Flush against the scaled face: the incoming axis-aligned unit box support along n̂ is
        // 0.5 * (cos45 + sin45) = 0.70710678: hit + n̂ * 0.70710678 = (-0.15355339, 0.5, 1.2)
        // -> round(-9.827) = -10, 32, round(76.8) = 77.
        assertEquals(
                new PlacementPos(-10, 32, 77),
                PlacementShape.placeAgainst(hit.get(), PlacementTransform.IDENTITY, UNIT_CUBE, 0.0));
    }

    @Test
    void unrotatedCollisionShapeIsExactAtThreeQuartersScale() {
        // Scale 0.75 around the anchor 0.5: exact box [0.125, 0.875] on every axis. Both edges
        // are lattice multiples (2/16 and 14/16), so the identity voxelization is exact:
        // min = ceil(0.125*16 - 0.5) = 2, max = floor(0.875*16 - 0.5) = 13 -> [2/16, 14/16].
        PlacementTransform threeQuarters = new PlacementTransform(PlacementRotation.IDENTITY, 0.75F);

        VoxelShape shape = PlacementShape.of(CENTER, threeQuarters, UNIT_CUBE).collisionShape();

        assertEquals(new AABB(0.125, 0.125, 0.125, 0.875, 0.875, 0.875), shape.bounds());
    }

    @Test
    void scaledOffsetBoxPlaceAgainstScalesTheOffsetToo() {
        PlacementShape.Hit ground = new PlacementShape.Hit(new Vec3(0.5, 1.0, 0.5), new Vec3(0.0, 1.0, 0.0));
        // BOTTOM_HALF at scale 0.5: half extents (0.25, 0.125, 0.25), offset (0, -0.125, 0).
        // Support along UP = 0.125, offset projection -0.125: anchor y = 1 + 0.125 + 0.125
        // = 1.25 -> 80; the box itself spans [1.0, 1.25].
        assertEquals(new PlacementPos(32, 80, 32), PlacementShape.placeAgainst(ground, HALF, BOTTOM_HALF, 0.0));
        // Scale 0.75: half extent y 0.1875, offset y -0.1875: anchor y = 1 + 0.1875 + 0.1875
        // = 1.375 -> 88.
        PlacementTransform threeQuarters = new PlacementTransform(PlacementRotation.IDENTITY, 0.75F);
        assertEquals(
                new PlacementPos(32, 88, 32),
                PlacementShape.placeAgainst(ground, threeQuarters, BOTTOM_HALF, 0.0));
        // The scaled offset box voxelizes exactly on the lattice: center (0.5, 0.375, 0.5),
        // extents (0.25, 0.125, 0.25) -> [0.25, 0.75] x [0.25, 0.5] x [0.25, 0.75].
        assertEquals(
                new AABB(0.25, 0.25, 0.25, 0.75, 0.5, 0.75),
                PlacementShape.of(CENTER, HALF, BOTTOM_HALF).collisionShape().bounds());
    }

    @Test
    void doorLowerBoxSpansBothHalves() {
        // Vanilla closed NORTH door: box(0,0,13,16,16,16). The derived UPPER half shifts +1Y,
        // so the union is [0,1] x [0,2] x [13/16,1]: half extents (0.5, 1, 3/32), center
        // (0.5, 1, 29/32), offset = center - (0.5,0.5,0.5) = (0, 0.5, 13/32).
        BlockState lower = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);

        PlacementShape.LocalBox box = PlacementShape.LocalBox.of(lower);

        assertEquals(0.5, box.halfExtents().x);
        assertEquals(1.0, box.halfExtents().y);
        assertEquals(3.0 / 32.0, box.halfExtents().z);
        assertEquals(0.0, box.offset().x);
        assertEquals(0.5, box.offset().y);
        assertEquals(13.0 / 32.0, box.offset().z);
    }

    @Test
    void doorOpenToggleFlowsIntoTheDerivedUpperHalf() {
        BlockState closed = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
        BlockState open = closed.setValue(DoorBlock.OPEN, true);

        PlacementShape.SecondPart closedSecond = PlacementShape.secondPart(closed);
        PlacementShape.SecondPart openSecond = PlacementShape.secondPart(open);

        assertNotNull(closedSecond);
        assertNotNull(openSecond);
        assertEquals(DoubleBlockHalf.UPPER, closedSecond.state().getValue(DoorBlock.HALF));
        assertEquals(new Vec3(0.0, 1.0, 0.0), closedSecond.offset());
        // FACING/OPEN/HINGE survive the derivation, so the upper half opens with the lower.
        assertFalse(closedSecond.state().getValue(DoorBlock.OPEN));
        assertTrue(openSecond.state().getValue(DoorBlock.OPEN));
        assertEquals(closed.getValue(DoorBlock.FACING), openSecond.state().getValue(DoorBlock.FACING));
        assertEquals(closed.getValue(DoorBlock.HINGE), openSecond.state().getValue(DoorBlock.HINGE));
        // OPEN NORTH door, LEFT hinge: box(0,0,0,3,16,16). Union with the +1Y upper half:
        // [0,3/16] x [0,2] x [0,1] -> half extents (3/32, 1, 0.5), offset (-13/32, 0.5, 0).
        // Both OPEN states span two blocks in Y with the same +0.5 center offset.
        PlacementShape.LocalBox openBox = PlacementShape.LocalBox.of(open);
        assertEquals(3.0 / 32.0, openBox.halfExtents().x);
        assertEquals(1.0, openBox.halfExtents().y);
        assertEquals(0.5, openBox.halfExtents().z);
        assertEquals(-13.0 / 32.0, openBox.offset().x);
        assertEquals(0.5, openBox.offset().y);
        assertEquals(0.0, openBox.offset().z);
    }

    @Test
    void doorUpperIsSinglePart() {
        BlockState upper = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);

        assertNull(PlacementShape.secondPart(upper));

        // One half only: [0,1] x [0,1] x [13/16,1] -> half extents (0.5, 0.5, 3/32),
        // offset (0, 0, 13/32).
        PlacementShape.LocalBox box = PlacementShape.LocalBox.of(upper);
        assertEquals(0.5, box.halfExtents().x);
        assertEquals(0.5, box.halfExtents().y);
        assertEquals(3.0 / 32.0, box.halfExtents().z);
        assertEquals(0.0, box.offset().x);
        assertEquals(0.0, box.offset().y);
        assertEquals(13.0 / 32.0, box.offset().z);
    }

    @Test
    void doubleBlockHalfGeneralizesToTallPlants() {
        BlockState lower = Blocks.TALL_GRASS.defaultBlockState()
                .setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);

        PlacementShape.SecondPart second = PlacementShape.secondPart(lower);

        assertNotNull(second);
        assertEquals(DoubleBlockHalf.UPPER, second.state().getValue(BlockStateProperties.DOUBLE_BLOCK_HALF));
        assertEquals(new Vec3(0.0, 1.0, 0.0), second.offset());
        assertNull(PlacementShape.secondPart(second.state()));
        assertFalse(PlacementShape.hasCollision(lower));
        assertFalse(PlacementShape.hasCollision(second.state()));
    }

    @Test
    void collisionEligibilityComesFromVanillaStateRatherThanVisualBox() {
        assertTrue(PlacementShape.hasCollision(Blocks.STONE.defaultBlockState()));
        assertTrue(PlacementShape.hasCollision(Blocks.OAK_DOOR.defaultBlockState()));
        assertFalse(PlacementShape.hasCollision(Blocks.TORCH.defaultBlockState()));
        assertFalse(PlacementShape.hasCollision(Blocks.REDSTONE_WIRE.defaultBlockState()));
        assertFalse(PlacementShape.hasCollision(Blocks.OAK_SAPLING.defaultBlockState()));
        assertFalse(PlacementShape.hasCollision(Blocks.OAK_BUTTON.defaultBlockState()));
        assertFalse(PlacementShape.hasCollision(Blocks.LEVER.defaultBlockState()));
    }

    @Test
    void bedFootBoxExtendsOneBlockAlongFacing() {
        // Each bed part's shape bounds are [0,1] x [0,9/16] x [0,1] (base y 3..9 plus corner
        // legs y 0..3). FOOT FACING=NORTH derives HEAD at (0,0,-1): union
        // [0,1] x [0,9/16] x [-1,1] -> half extents (0.5, 9/32, 1), offset (0, -7/32, -0.5).
        BlockState foot = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH);

        PlacementShape.SecondPart second = PlacementShape.secondPart(foot);
        assertNotNull(second);
        assertEquals(BedPart.HEAD, second.state().getValue(BedBlock.PART));
        assertEquals(foot.getValue(BedBlock.FACING), second.state().getValue(BedBlock.FACING));
        assertEquals(new Vec3(0.0, 0.0, -1.0), second.offset());

        PlacementShape.LocalBox box = PlacementShape.LocalBox.of(foot);
        assertEquals(0.5, box.halfExtents().x);
        assertEquals(9.0 / 32.0, box.halfExtents().y);
        assertEquals(1.0, box.halfExtents().z);
        assertEquals(0.0, box.offset().x);
        assertEquals(-7.0 / 32.0, box.offset().y);
        assertEquals(-0.5, box.offset().z);

        // EAST extends along +X instead: union [0,2] x [0,9/16] x [0,1].
        BlockState eastFoot = foot.setValue(BedBlock.FACING, Direction.EAST);
        assertEquals(new Vec3(1.0, 0.0, 0.0), PlacementShape.secondPart(eastFoot).offset());
        PlacementShape.LocalBox eastBox = PlacementShape.LocalBox.of(eastFoot);
        assertEquals(1.0, eastBox.halfExtents().x);
        assertEquals(9.0 / 32.0, eastBox.halfExtents().y);
        assertEquals(0.5, eastBox.halfExtents().z);
        assertEquals(0.5, eastBox.offset().x);
        assertEquals(-7.0 / 32.0, eastBox.offset().y);
        assertEquals(0.0, eastBox.offset().z);
    }

    @Test
    void bedHeadIsSinglePart() {
        BlockState head = Blocks.RED_BED.defaultBlockState()
                .setValue(BedBlock.FACING, Direction.NORTH)
                .setValue(BedBlock.PART, BedPart.HEAD);

        assertNull(PlacementShape.secondPart(head));

        // One part: [0,1] x [0,9/16] x [0,1] -> half extents (0.5, 9/32, 0.5),
        // offset (0, -7/32, 0).
        PlacementShape.LocalBox box = PlacementShape.LocalBox.of(head);
        assertEquals(0.5, box.halfExtents().x);
        assertEquals(9.0 / 32.0, box.halfExtents().y);
        assertEquals(0.5, box.halfExtents().z);
        assertEquals(0.0, box.offset().x);
        assertEquals(-7.0 / 32.0, box.offset().y);
        assertEquals(0.0, box.offset().z);
    }

    @Test
    void emptyCollisionAndVisualShapesProduceNoSolidBox() {
        assertEquals(
                new PlacementShape.LocalBox(Vec3.ZERO, Vec3.ZERO),
                PlacementShape.LocalBox.of(Blocks.AIR.defaultBlockState()));
    }

    @Test
    void plainBlocksKeepTheSinglePartBox() {
        assertNull(PlacementShape.secondPart(Blocks.STONE.defaultBlockState()));
        assertNull(PlacementShape.secondPart(Blocks.OAK_SLAB.defaultBlockState()));
        assertEquals(UNIT_CUBE, PlacementShape.LocalBox.of(Blocks.STONE.defaultBlockState()));
        // Default OAK_SLAB is TYPE=BOTTOM: box(0,0,0,16,8,16) -> the bottom-half box.
        assertEquals(BOTTOM_HALF, PlacementShape.LocalBox.of(Blocks.OAK_SLAB.defaultBlockState()));
    }

    @Test
    void stairOutlineNotchMissesInsteadOfHittingOuterBox() {
        BlockState state = Blocks.OAK_STAIRS.defaultBlockState();
        PlacementShape shape = PlacementShape.of(
                new BlockPlacement(CENTER, state, PlacementTransform.IDENTITY));
        // Identity scale about cell center (0.5,0.5,0.5): cell-local and world numbers coincide.
        Vec3 from = new Vec3(-0.5, 0.75, 0.75);
        Vec3 to = new Vec3(1.5, 0.75, 0.75);
        assertNull(state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                .clip(from, to, BlockPos.ZERO), "the ray must pass above the slab and south of the step");

        assertTrue(shape.clip(from, to).isEmpty(),
                "a ray through the stair's open upper-south notch must miss its pick shape");
    }

    @Test
    void stairOutlineSubpartStillHits() {
        BlockState state = Blocks.OAK_STAIRS.defaultBlockState();
        PlacementShape shape = PlacementShape.of(
                new BlockPlacement(CENTER, state, PlacementTransform.IDENTITY));
        Vec3 from = new Vec3(-0.5, 0.75, 0.25);
        Vec3 to = new Vec3(1.5, 0.75, 0.25);
        assertNotNull(state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                .clip(from, to, BlockPos.ZERO), "the ray must cross the raised step");

        PlacementShape.Hit hit = shape.clip(from, to).orElseThrow();
        assertEquals(0.0, hit.location().x, 1.0E-6);
        assertEquals(0.75, hit.location().y, 1.0E-6);
        assertEquals(0.25, hit.location().z, 1.0E-6);
        assertEquals(-1.0, hit.normal().x, 1.0E-6);
        assertEquals(0.0, hit.normal().y, 1.0E-6);
        assertEquals(0.0, hit.normal().z, 1.0E-6);
    }

    @Test
    void rotatedScaledStairOutlineNotchMissesInsteadOfHittingOuterBox() {
        BlockState state = Blocks.OAK_STAIRS.defaultBlockState();
        PlacementTransform halfYaw = new PlacementTransform(
                new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        PlacementShape shape = PlacementShape.of(new BlockPlacement(CENTER, state, halfYaw));
        Vec3 localFrom = new Vec3(-0.5, 0.75, 0.75);
        Vec3 localTo = new Vec3(1.5, 0.75, 0.75);
        assertNull(state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                .clip(localFrom, localTo, BlockPos.ZERO));

        // anchor + 0.5 * R_y(45) * (cellLocal - (0.5,0.5,0.5)); R_y maps local +X to (q,0,-q).
        Vec3 from = new Vec3(0.5 - 0.375 * COS45, 0.625, 0.5 + 0.625 * COS45);
        Vec3 to = new Vec3(0.5 + 0.625 * COS45, 0.625, 0.5 - 0.375 * COS45);

        assertTrue(shape.clip(from, to).isEmpty(),
                "the rotated, scaled notch ray must miss the visual shape rather than the outer OBB");
    }

    @Test
    void blockPickUsesSubBoxesWithoutChangingCoarsePhysicalBox() {
        BlockState state = Blocks.OAK_STAIRS.defaultBlockState();
        PlacementShape shape = PlacementShape.of(new BlockPlacement(CENTER, state, PlacementTransform.IDENTITY));
        PlacementShape.LocalBox coarse = PlacementShape.LocalBox.of(state);
        PlacementShape coarseShape = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, coarse);

        assertEquals(coarseShape.bounds(), shape.bounds());
        assertEquals(coarseShape.collisionShape().bounds(), shape.collisionShape().bounds());
        assertTrue(shape.intersects(new AABB(0.1, 0.7, 0.7, 0.2, 0.8, 0.8)));
        assertTrue(shape.contains(new Vec3(0.5, 0.25, 0.25)));
    }

    @Test
    void blockPickPrefilterCoversCactusTopAboveCoarseBox() {
        BlockState state = Blocks.CACTUS.defaultBlockState();
        PlacementShape shape = PlacementShape.of(
                new BlockPlacement(CENTER, state, PlacementTransform.IDENTITY));

        // Cactus collision is box(1,0,1,15,15,15) while its outline shape is box(1,0,1,15,16,15):
        // around anchor (0.5,0.5,0.5) the coarse box tops out at 15/16 while the visual box
        // reaches 1.0.
        Vec3 from = new Vec3(-0.5, 0.96875, 0.5);
        Vec3 to = new Vec3(1.5, 0.96875, 0.5);
        AABB segmentBox = new AABB(from, to);
        assertFalse(shape.intersects(segmentBox),
                "cactus top band above 15/16 lies outside the collision-derived coarse box");
        assertTrue(shape.intersectsPick(segmentBox),
                "block pick prefilter must cover the visual top rim outside the coarse box");
        PlacementShape.Hit hit = shape.clip(from, to).orElseThrow();
        assertEquals(0.0625, hit.location().x, 1.0E-6);
        assertEquals(0.96875, hit.location().y, 1.0E-6);
        assertEquals(0.5, hit.location().z, 1.0E-6);
        assertEquals(new Vec3(-1.0, 0.0, 0.0), hit.normal());

        assertFalse(shape.intersectsPick(new AABB(0.2, 1.01, 0.4, 0.3, 1.05, 0.6)),
                "block prefilter stays bounded by the visual sub-box union above the outline top");

        PlacementTransform halfYaw = new PlacementTransform(
                new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        PlacementShape rotated = PlacementShape.of(new BlockPlacement(CENTER, state, halfYaw));
        Vec3 rotatedFrom = rotated.toBlockWorld(new Vec3(-0.5, 0.96875, 0.5));
        Vec3 rotatedTo = rotated.toBlockWorld(new Vec3(1.5, 0.96875, 0.5));
        AABB rotatedSegment = new AABB(rotatedFrom, rotatedTo);
        assertTrue(rotated.intersectsPick(rotatedSegment));
        assertFalse(rotated.intersects(rotatedSegment));
        PlacementShape.Hit rotatedHit = rotated.clip(rotatedFrom, rotatedTo).orElseThrow();
        Vec3 expectedRotated = rotated.toBlockWorld(new Vec3(0.0625, 0.96875, 0.5));
        assertEquals(expectedRotated.x, rotatedHit.location().x, 1.0E-6);
        assertEquals(expectedRotated.y, rotatedHit.location().y, 1.0E-6);
        assertEquals(expectedRotated.z, rotatedHit.location().z, 1.0E-6);
    }

    @Test
    void blockPickBoxesAndPrefilterIncludeSecondPartAndKeepConcaveNotches() {
        BlockState foot = Blocks.RED_BED.defaultBlockState()
                .setValue(BedBlock.FACING, Direction.EAST);
        PlacementShape.SecondPart second = PlacementShape.secondPart(foot);
        assertNotNull(second);
        assertEquals(new Vec3(1.0, 0.0, 0.0), second.offset());

        List<AABB> boxes = PlacementShape.blockPickBoxes(foot);
        List<AABB> expected = new ArrayList<>();
        for (AABB box : foot.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            expected.add(new AABB(box.minX - 0.5, box.minY - 0.5, box.minZ - 0.5,
                    box.maxX - 0.5, box.maxY - 0.5, box.maxZ - 0.5));
        }
        for (AABB box : second.state().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            expected.add(new AABB(
                    box.minX + second.offset().x - 0.5,
                    box.minY + second.offset().y - 0.5,
                    box.minZ + second.offset().z - 0.5,
                    box.maxX + second.offset().x - 0.5,
                    box.maxY + second.offset().y - 0.5,
                    box.maxZ + second.offset().z - 0.5));
        }
        assertEquals(expected.size(), boxes.size());
        assertTrue(boxes.containsAll(expected), "shared pick boxes shift primary and second visual sub-boxes");

        PlacementShape shape = PlacementShape.of(new BlockPlacement(CENTER, foot));
        // Head BASE spans world y [3/16, 9/16] in the second cell: top-down strike lands at 9/16.
        Vec3 headFrom = new Vec3(1.5, 2.0, 0.5);
        Vec3 headTo = new Vec3(1.5, -1.0, 0.5);
        assertTrue(shape.intersectsPick(new AABB(headFrom, headTo)));
        PlacementShape.Hit headHit = shape.clip(headFrom, headTo).orElseThrow();
        assertEquals(1.5, headHit.location().x, 1.0E-6);
        assertEquals(9.0 / 16.0, headHit.location().y, 1.0E-6);
        assertEquals(0.5, headHit.location().z, 1.0E-6);
        assertEquals(new Vec3(0.0, 1.0, 0.0), headHit.normal());

        // Between the legs at x=0.5 and below the base (y=0.1 < 3/16) the ray crosses the concave
        // leg notch of both parts: the conservative prefilter admits it and clip still misses.
        Vec3 notchFrom = new Vec3(0.5, 0.1, -0.5);
        Vec3 notchTo = new Vec3(0.5, 0.1, 2.5);
        assertTrue(shape.intersectsPick(new AABB(notchFrom, notchTo)),
                "conservative prefilter may admit the union AABB's concave gaps");
        assertTrue(shape.clip(notchFrom, notchTo).isEmpty(),
                "prefilter coverage must not turn the leg notch into a false hit");

        assertFalse(shape.intersectsPick(new AABB(2.2, 0.2, 0.2, 2.3, 0.3, 0.3)),
                "prefilter still rejects segments wholly past the second part's far side");
    }

    @Test
    void itemPickPrefilterKeepsQuadBoundsAndEmptyGridCoarseFallback() {
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(0.4, 0.05, 0.05), new Vec3(0.4, 0.15, 0.05),
                new Vec3(0.4, 0.15, 0.15), new Vec3(0.4, 0.05, 0.15));
        ItemPlacement quadItem = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE), PlacementTransform.IDENTITY,
                new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F, List.of(quad)));
        PlacementShape quadShape = PlacementShape.of(quadItem);
        AABB protruding = new AABB(0.85, 0.56, 0.56, 0.95, 0.66, 0.66);
        assertTrue(quadShape.intersectsPick(protruding));
        assertFalse(quadShape.intersectsPick(new AABB(0.2, 0.8, 0.2, 0.25, 0.85, 0.25)));

        ItemPlacement emptyItem = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE), PlacementTransform.IDENTITY,
                new ItemGeometry(new Vec3(0.25, 0.5, 0.5), 1.0F, List.of()));
        PlacementShape emptyShape = PlacementShape.of(emptyItem);
        for (AABB probe : List.of(
                new AABB(0.2, 0.2, 0.2, 0.4, 0.4, 0.4),
                new AABB(0.6, 0.2, 0.2, 0.8, 0.4, 0.4),
                new AABB(-0.2, 0.2, 0.2, 0.1, 0.4, 0.4))) {
            assertEquals(emptyShape.intersects(probe), emptyShape.intersectsPick(probe),
                    "an empty item pick grid keeps the coarse box prefilter");
        }
    }

    @Test
    void itemPickQuadsClipNearestTriangleAndMapNormalToWorld() {
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(0.0, 0.2, 0.2), new Vec3(0.0, 0.4, 0.2),
                new Vec3(0.0, 0.4, 0.4), new Vec3(0.0, 0.2, 0.4));
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.5, 0.5, 0.5), 1.0F, List.of(quad));
        ItemPlacement placement = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE), PlacementTransform.IDENTITY, geometry);
        PlacementShape shape = PlacementShape.of(placement);

        assertTrue(shape.clip(new Vec3(-0.5, 0.5, 0.5), new Vec3(1.5, 0.5, 0.5)).isEmpty(),
                "the hole beside the quad must miss even though the coarse box covers it");

        PlacementShape.Hit hit = shape.clip(new Vec3(-0.5, 0.8, 0.8), new Vec3(1.5, 0.8, 0.8)).orElseThrow();
        assertEquals(0.5, hit.location().x, 1.0E-6);
        assertEquals(0.8, hit.location().y, 1.0E-6);
        assertEquals(0.8, hit.location().z, 1.0E-6);
        assertEquals(new Vec3(-1.0, 0.0, 0.0), hit.normal());
    }

    @Test
    void itemPickQuadHitAndExitRotateAndScaleWithThePlacement() {
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(0.0, 0.2, 0.2), new Vec3(0.0, 0.4, 0.2),
                new Vec3(0.0, 0.4, 0.4), new Vec3(0.0, 0.2, 0.4));
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.5, 0.5, 0.5), 1.0F, List.of(quad));
        PlacementTransform halfYaw = new PlacementTransform(
                new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        ItemPlacement placement = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE), halfYaw, geometry);
        PlacementShape shape = PlacementShape.of(placement);

        Vec3 localFrom = shape.toBlockWorld(new Vec3(-1.0, 0.8, 0.8));
        Vec3 localTo = shape.toBlockWorld(new Vec3(2.0, 0.8, 0.8));
        PlacementShape.Hit hit = shape.clip(localFrom, localTo).orElseThrow();
        assertEquals(0.5 + 0.15 * COS45, hit.location().x, 1.0E-6);
        assertEquals(0.65, hit.location().y, 1.0E-6);
        assertEquals(0.5 + 0.15 * COS45, hit.location().z, 1.0E-6);
        assertEquals(-COS45, hit.normal().x, 1.0E-6);
        assertEquals(0.0, hit.normal().y, 1.0E-6);
        assertEquals(COS45, hit.normal().z, 1.0E-6);

        Vec3 eyeInside = shape.toBlockWorld(new Vec3(0.25, 0.8, 0.8));
        PlacementShape.Hit exit = shape.clip(eyeInside, localTo).orElseThrow();
        assertEquals(hit.location().x, exit.location().x, 1.0E-6);
        assertEquals(hit.location().y, exit.location().y, 1.0E-6);
        assertEquals(hit.location().z, exit.location().z, 1.0E-6);
        assertEquals(COS45, exit.normal().x, 1.0E-6);
        assertEquals(0.0, exit.normal().y, 1.0E-6);
        assertEquals(-COS45, exit.normal().z, 1.0E-6);
    }

    @Test
    void itemWithEmptyPickGridFallsBackToCoarseBox() {
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.5, 0.5), 1.0F, List.of());
        ItemPlacement placement = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE), PlacementTransform.IDENTITY, geometry);
        PlacementShape.Hit hit = PlacementShape.of(placement)
                .clip(new Vec3(-1.0, 0.5, 0.5), new Vec3(2.0, 0.5, 0.5)).orElseThrow();
        assertEquals(0.25, hit.location().x, 1.0E-6);
        assertEquals(new Vec3(-1.0, 0.0, 0.0), hit.normal());
    }

    @Test
    void pickPrefilterBoundsQuadsWithoutWideningCoarsePhysicsBox() {
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(0.4, 0.05, 0.05), new Vec3(0.4, 0.15, 0.05),
                new Vec3(0.4, 0.15, 0.15), new Vec3(0.4, 0.05, 0.15));
        ItemPlacement placement = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE), PlacementTransform.IDENTITY,
                new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F, List.of(quad)));
        PlacementShape shape = PlacementShape.of(placement);

        Vec3 from = new Vec3(0.95, 0.6, 0.6);
        Vec3 to = new Vec3(0.85, 0.6, 0.6);
        AABB segmentBox = new AABB(from, to);
        assertTrue(shape.intersectsPick(segmentBox));
        assertFalse(shape.intersectsPick(new AABB(0.3, 0.6, 0.6, 0.7, 0.6, 0.6)),
                "pick prefilter must stay tight enough to reject segments off the quad grid");
        assertFalse(shape.intersectsPick(new AABB(0.85, 0.85, 0.6, 0.95, 0.85, 0.6)),
                "pick prefilter must stay tight enough to reject segments off the quad grid");
        assertFalse(shape.intersects(segmentBox),
                "coarse physics OBB and its intersects prefilter must not grow to cover protruding quads");
        assertEquals(new AABB(0.3, 0.3, 0.3, 0.7, 0.7, 0.7), shape.bounds());
        assertTrue(shape.clip(from, to).isPresent());
    }

    @Test
    void rotatedAndScaledPickPrefilterMatchesProtrudingQuadHits() {
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(0.4, 0.05, 0.05), new Vec3(0.4, 0.15, 0.05),
                new Vec3(0.4, 0.15, 0.15), new Vec3(0.4, 0.05, 0.15));
        PlacementTransform halfYaw = new PlacementTransform(
                new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        ItemPlacement placement = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE), halfYaw,
                new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F, List.of(quad)));
        PlacementShape shape = PlacementShape.of(placement);

        Vec3 localFrom = shape.toBlockWorld(new Vec3(1.3, 0.6, 0.6));
        Vec3 localTo = shape.toBlockWorld(new Vec3(0.8, 0.6, 0.6));
        Optional<PlacementShape.Hit> hit = shape.clip(localFrom, localTo);
        assertTrue(hit.isPresent());
        Vec3 expectedLocation = shape.toBlockWorld(new Vec3(0.9, 0.6, 0.6));
        assertEquals(expectedLocation.x, hit.get().location().x, 1.0E-6);
        assertEquals(expectedLocation.y, hit.get().location().y, 1.0E-6);
        assertEquals(expectedLocation.z, hit.get().location().z, 1.0E-6);
        assertTrue(shape.intersectsPick(new AABB(localFrom, localTo)));
        assertFalse(shape.intersects(new AABB(localFrom, localTo)));
    }

    @Test
    void identityTransformMapsWorldPointsAndNormalsToCellLocal() {
        PlacementShape shape = PlacementShape.of(CENTER, PlacementTransform.IDENTITY, UNIT_CUBE);

        // CENTER anchors cell (0,0,0) at its center (0.5,0.5,0.5): the anchor is the cell
        // center, corners stay corners, and an in-cell aim keeps its fractional position.
        assertEquals(new Vec3(0.5, 0.5, 0.5), shape.toBlockLocal(new Vec3(0.5, 0.5, 0.5)));
        assertEquals(new Vec3(0.0, 0.0, 0.0), shape.toBlockLocal(new Vec3(0.0, 0.0, 0.0)));
        assertEquals(new Vec3(1.0, 1.0, 1.0), shape.toBlockLocal(new Vec3(1.0, 1.0, 1.0)));
        assertEquals(new Vec3(0.25, 0.75, 0.125), shape.toBlockLocal(new Vec3(0.25, 0.75, 0.125)));
        assertEquals(new Vec3(0.0, 1.0, 0.0), shape.toLocalNormal(new Vec3(0.0, 1.0, 0.0)));
        assertEquals(new Vec3(-1.0, 0.0, 0.0), shape.toLocalNormal(new Vec3(-1.0, 0.0, 0.0)));
    }

    @Test
    void yawRotationMapsTheStruckFaceAndAimBackToTheirLocalAxes() {
        PlacementShape shape = PlacementShape.of(CENTER, YAW45, UNIT_CUBE);

        // Yaw 45 maps local +X to (c,0,-s), c=s=COS45. The world point anchor + 0.5*(c,0,-s)
        // sits on the rotated +X face: R^T recovers the displacement (0.5,0,0) -> (1,0.5,0.5).
        Vec3 face = shape.toBlockLocal(new Vec3(0.5 + 0.5 * COS45, 0.5, 0.5 - 0.5 * COS45));
        assertEquals(1.0, face.x, 1.0E-6);
        assertEquals(0.5, face.y, 1.0E-6);
        assertEquals(0.5, face.z, 1.0E-6);
        // A general in-cell aim, forward-rotated by hand: R·(0.25,-0.25,0.125) =
        // (0.25c+0.125s, -0.25, -0.25s+0.125c); the inverse must return (0.75,0.25,0.625).
        Vec3 aim = shape.toBlockLocal(new Vec3(
                0.5 + 0.25 * COS45 + 0.125 * COS45, 0.25, 0.5 - 0.25 * COS45 + 0.125 * COS45));
        assertEquals(0.75, aim.x, 1.0E-6);
        assertEquals(0.25, aim.y, 1.0E-6);
        assertEquals(0.625, aim.z, 1.0E-6);
        // The rotated -X face normal (-c,0,c) is the local -X axis; yaw leaves UP untouched.
        Vec3 localNormal = shape.toLocalNormal(new Vec3(-COS45, 0.0, COS45));
        assertEquals(-1.0, localNormal.x, 1.0E-6);
        assertEquals(0.0, localNormal.y, 1.0E-6);
        assertEquals(0.0, localNormal.z, 1.0E-6);
        assertEquals(new Vec3(0.0, 1.0, 0.0), shape.toLocalNormal(new Vec3(0.0, 1.0, 0.0)));
    }

    @Test
    void nonUnitScaleDividesTheDisplacementBeforeTheCellShift() {
        PlacementShape half = PlacementShape.of(CENTER, HALF, UNIT_CUBE);

        // Scale 0.5 shrinks the unit cube to [0.25,0.75]: the world +X face 0.75 is the local
        // face 1, and the aim z=0.625 doubles its distance from the center: 0.5+0.125/0.5=0.75.
        Vec3 face = half.toBlockLocal(new Vec3(0.75, 0.5, 0.625));
        assertEquals(1.0, face.x, 1.0E-9);
        assertEquals(0.5, face.y, 1.0E-9);
        assertEquals(0.75, face.z, 1.0E-9);
        assertEquals(new Vec3(0.0, 0.0, 0.0), half.toBlockLocal(new Vec3(0.25, 0.25, 0.25)));
        // Scale 2 grows the cube to [-0.5,1.5]: the far world face 1.5 is still local face 1.
        PlacementShape doubled = PlacementShape.of(
                CENTER, new PlacementTransform(PlacementRotation.IDENTITY, 2.0F), UNIT_CUBE);
        Vec3 far = doubled.toBlockLocal(new Vec3(1.5, -0.5, 0.5));
        assertEquals(1.0, far.x, 1.0E-9);
        assertEquals(0.0, far.y, 1.0E-9);
        assertEquals(0.5, far.z, 1.0E-9);
        // Normals carry direction only: the scale never divides them.
        assertEquals(new Vec3(0.0, 1.0, 0.0), half.toLocalNormal(new Vec3(0.0, 1.0, 0.0)));
    }

    @Test
    void rotationAndScaleComposeInTheInverseMapping() {
        PlacementTransform halfYaw = new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        PlacementShape shape = PlacementShape.of(CENTER, halfYaw, UNIT_CUBE);

        // The scaled rotated +X face sits at anchor + 0.25*(c,0,-s): inverse rotation gives
        // (0.25,0,0), inverse scale doubles it to (0.5,0,0) -> cell-local (1,0.5,0.5).
        Vec3 face = shape.toBlockLocal(new Vec3(0.5 + 0.25 * COS45, 0.5, 0.5 - 0.25 * COS45));
        assertEquals(1.0, face.x, 1.0E-6);
        assertEquals(0.5, face.y, 1.0E-6);
        assertEquals(0.5, face.z, 1.0E-6);
        Vec3 localNormal = shape.toLocalNormal(new Vec3(COS45, 0.0, -COS45));
        assertEquals(1.0, localNormal.x, 1.0E-6);
        assertEquals(0.0, localNormal.y, 1.0E-6);
        assertEquals(0.0, localNormal.z, 1.0E-6);
    }

    @Test
    void localHitKeepsTheIdentityStrikeAtTheOriginCell() {
        // Anchor (2.5,1.5,-2.5) centers cell (2,1,-3). An identity strike on the top face keeps
        // its world numbers; the hit is reported at the origin cell with the UP face.
        BlockPlacement placement = new BlockPlacement(
                new PlacementPos(160, 96, -160), Blocks.STONE.defaultBlockState());
        PlacementTargeting.Target target = new PlacementTargeting.Target(
                placement, new Vec3(2.25, 2.0, -2.75), new Vec3(0.0, 1.0, 0.0), 1.0);

        BlockHitResult local = target.localHit();

        assertEquals(new BlockPos(2, 1, -3), local.getBlockPos());
        assertEquals(Direction.UP, local.getDirection());
        assertEquals(new Vec3(2.25, 2.0, -2.75), local.getLocation());
        assertFalse(local.isInside());
        // surfaceHit stays world-space; the numbers coincide only because the transform is identity.
        assertEquals(new Vec3(2.25, 2.0, -2.75), target.surfaceHit().getLocation());
    }

    @Test
    void localHitRecoversTheLocalFaceAndInCellAimUnderRotation() {
        BlockPlacement placement = new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState(), YAW45);
        // The yaw-45 -X face strike at world z=0.7: the plane equation gives x = 0.7 - 0.5/c.
        // R^T of the displacement (0.2-0.5/c, 0, 0.2) is (-0.5, 0, 0.4c-0.5), so the cell-local
        // point is (0, 0.5, 0.4c) and the struck face is local WEST, not a world-snapped diagonal.
        Vec3 worldHit = new Vec3(0.7 - 0.5 / COS45, 0.5, 0.7);
        PlacementTargeting.Target target = new PlacementTargeting.Target(
                placement, worldHit, new Vec3(-COS45, 0.0, COS45), 1.0);

        BlockHitResult local = target.localHit();

        assertEquals(new BlockPos(0, 0, 0), local.getBlockPos());
        assertEquals(Direction.WEST, local.getDirection());
        assertEquals(0.0, local.getLocation().x, 1.0E-6);
        assertEquals(0.5, local.getLocation().y, 1.0E-6);
        assertEquals(0.4 * COS45, local.getLocation().z, 1.0E-6);
        assertFalse(local.isInside());
        // The surface hit keeps the world point untouched.
        assertEquals(worldHit, target.surfaceHit().getLocation());
    }

    @Test
    void localHitInverseScalesTheFaceAndTheInCellAim() {
        BlockPlacement placement = new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState(), HALF);
        // Scale 0.5: the world +X face at 0.75 is the local face 1, and the world aim z=0.625
        // becomes 0.75 in-cell. The origin cell keeps the EAST face.
        PlacementTargeting.Target target = new PlacementTargeting.Target(
                placement, new Vec3(0.75, 0.5, 0.625), new Vec3(1.0, 0.0, 0.0), 1.0);

        BlockHitResult local = target.localHit();

        assertEquals(new BlockPos(0, 0, 0), local.getBlockPos());
        assertEquals(Direction.EAST, local.getDirection());
        assertEquals(new Vec3(1.0, 0.5, 0.75), local.getLocation());
        assertFalse(local.isInside());
        // surfaceHit keeps the shrunken world face instead of the local one.
        assertEquals(new Vec3(0.75, 0.5, 0.625), target.surfaceHit().getLocation());
        assertEquals(Direction.EAST, target.surfaceHit().getDirection());
    }

    @Test
    void localHitWritesBackAtTheOriginCellForARotatedOffCenterAnchor() {
        // Anchor (2.5,1.5,-2.5) centers cell (2,1,-3). The rotated +X face point
        // anchor + 0.5*(c,0,-s) maps to local (1,0.5,0.5), written at the origin cell as
        // (3,1.5,-2.5) — not at the world strike (2.5+0.5c, 1.5, -2.5-0.5s).
        BlockPlacement placement = new BlockPlacement(
                new PlacementPos(160, 96, -160), Blocks.STONE.defaultBlockState(), YAW45);
        Vec3 worldHit = new Vec3(2.5 + 0.5 * COS45, 1.5, -2.5 - 0.5 * COS45);
        PlacementTargeting.Target target = new PlacementTargeting.Target(
                placement, worldHit, new Vec3(COS45, 0.0, -COS45), 1.0);

        BlockHitResult local = target.localHit();

        assertEquals(new BlockPos(2, 1, -3), local.getBlockPos());
        assertEquals(Direction.EAST, local.getDirection());
        assertEquals(3.0, local.getLocation().x, 1.0E-6);
        assertEquals(1.5, local.getLocation().y, 1.0E-6);
        assertEquals(-2.5, local.getLocation().z, 1.0E-6);
        assertFalse(local.isInside());
    }

    @Test
    void blockWorldFeedbackRoundTripsRotatedScaledCellPosition() {
        PlacementTransform halfYaw = new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        PlacementShape shape = PlacementShape.of(CENTER, halfYaw, UNIT_CUBE);
        Vec3 local = new Vec3(0.75, 0.25, 0.625);

        Vec3 world = shape.toBlockWorld(local);

        // Scale the displacement by 0.5, then yaw it: R·(0.125,-0.125,0.0625) =
        // (0.1875c,-0.125,-0.0625c), relative to anchor (0.5,0.5,0.5).
        assertEquals(0.5 + 0.1875 * COS45, world.x, 1.0E-6);
        assertEquals(0.375, world.y, 1.0E-6);
        assertEquals(0.5 - 0.0625 * COS45, world.z, 1.0E-6);
        Vec3 roundTrip = shape.toBlockLocal(world);
        assertEquals(local.x, roundTrip.x, 1.0E-6);
        assertEquals(local.y, roundTrip.y, 1.0E-6);
        assertEquals(local.z, roundTrip.z, 1.0E-6);
    }

    @Test
    void worldFeedbackDirectionRotatesWithoutApplyingScale() {
        PlacementTransform halfYaw = new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 0.5F);
        PlacementShape shape = PlacementShape.of(CENTER, halfYaw, UNIT_CUBE);

        Vec3 velocity = shape.toWorldDirection(new Vec3(1.0, 0.25, 0.0));

        assertEquals(COS45, velocity.x, 1.0E-6);
        assertEquals(0.25, velocity.y, 1.0E-6);
        assertEquals(-COS45, velocity.z, 1.0E-6);
    }

    private static void assertVoxelizedTilt(PlacementShape shape, AABB emptyCorner) {
        VoxelShape voxels = shape.collisionShape();
        AABB exact = shape.bounds();
        AABB approx = voxels.bounds();
        double sixth = 1.0 / 16.0;
        assertTrue(approx.minX >= exact.minX - sixth && approx.maxX <= exact.maxX + sixth);
        assertTrue(approx.minY >= exact.minY - sixth && approx.maxY <= exact.maxY + sixth);
        assertTrue(approx.minZ >= exact.minZ - sixth && approx.maxZ <= exact.maxZ + sixth);
        assertTrue(Shapes.joinIsNotEmpty(
                voxels, Shapes.create(new AABB(0.45, 0.45, 0.45, 0.55, 0.55, 0.55)), BooleanOp.AND));
        assertFalse(Shapes.joinIsNotEmpty(voxels, Shapes.create(emptyCorner), BooleanOp.AND),
                "the voxelized tilt filled its bounding-box corner: " + emptyCorner);
        List<AABB> boxes = voxels.toAabbs();
        assertFalse(boxes.isEmpty());
        for (AABB box : boxes) {
            assertTrue(shape.contains(box.getCenter()), "voxel box outside the OBB: " + box);
        }
    }
}

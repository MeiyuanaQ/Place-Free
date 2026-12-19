package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.Test;

class PlacementFaceCullingTest {
    private static final PlacementPos CENTER = new PlacementPos(32, 32, 32);
    private static final PlacementShape.LocalBox UNIT_CUBE = PlacementShape.LocalBox.UNIT_CUBE;
    private static final PlacementShape.LocalBox BOTTOM_SLAB_BOX =
            new PlacementShape.LocalBox(new Vec3(0.5, 0.25, 0.5), new Vec3(0.0, -0.25, 0.0));
    private static final PlacementShape.LocalBox TOP_SLAB_BOX =
            new PlacementShape.LocalBox(new Vec3(0.5, 0.25, 0.5), new Vec3(0.0, 0.25, 0.0));
    private static final VoxelShape BOTTOM_SLAB = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
    private static final VoxelShape TOP_HALF = Shapes.box(0.0, 0.5, 0.0, 1.0, 1.0, 1.0);
    /** Fence-like tall box (issue 38): top plane one full cell above the anchor center. */
    private static final PlacementShape.LocalBox TALL_BOX =
            new PlacementShape.LocalBox(new Vec3(0.125, 0.75, 0.125), new Vec3(0.0, 0.25, 0.0));
    /** Lantern-like small box (issue 38): top plane 1/16 above the anchor center, bottom on the boundary. */
    private static final PlacementShape.LocalBox SMALL_BOX =
            new PlacementShape.LocalBox(new Vec3(0.1875, 0.28125, 0.1875), new Vec3(0.0, -0.21875, 0.0));
    /** Floor-button box (issue 38): 2px high, top plane 6/16 below the anchor center. */
    private static final PlacementShape.LocalBox BUTTON_BOX =
            new PlacementShape.LocalBox(new Vec3(0.1875, 0.0625, 0.125), new Vec3(0.0, -0.4375, 0.0));

    private static Function<BlockPos, VoxelShape> solidCells(Set<BlockPos> cells) {
        return pos -> cells.contains(pos) ? Shapes.block() : Shapes.empty();
    }

    private static Function<BlockPos, VoxelShape> shapeAt(BlockPos pos, VoxelShape shape) {
        return p -> p.equals(pos) ? shape : Shapes.empty();
    }

    @Test
    void cullingFollowsTheFacePlaneNotTheAnchorNeighbors() {
        // Center 3/16 west of the anchor cell center: the east face plane is still
        // inside the anchor cell, so a vanilla block east of the anchor must not cull it.
        PlacementPos offset = new PlacementPos(20, 32, 32);
        Set<BlockPos> eastNeighbor = Set.of(new BlockPos(1, 0, 0));
        assertFalse(PlacementFaceCulling.isFaceOccluded(offset, Direction.EAST, UNIT_CUBE, solidCells(eastNeighbor)));

        // Grid-aligned center: the east face is coplanar with that neighbor's west face.
        PlacementPos aligned = new PlacementPos(32, 32, 32);
        assertTrue(PlacementFaceCulling.isFaceOccluded(aligned, Direction.EAST, UNIT_CUBE, solidCells(eastNeighbor)));
    }

    @Test
    void faceBuriedInCoexistingAnchorCubeIsCulled() {
        // East face plane at 13/16 inside the anchor cell, which also holds a vanilla cube.
        PlacementPos offset = new PlacementPos(20, 32, 32);
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.EAST, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 0, 0)))));
    }

    @Test
    void westFaceTestsTheCellBeyondItsPlane() {
        // Center 3/16 east of the anchor center: west face plane at 3/16 inside the anchor cell.
        PlacementPos offset = new PlacementPos(44, 32, 32);
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.WEST, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.WEST, UNIT_CUBE, solidCells(Set.of(new BlockPos(-1, 0, 0)))));
        // East face plane at 19/16 lies inside the next cell east.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.EAST, UNIT_CUBE, solidCells(Set.of(new BlockPos(1, 0, 0)))));
    }

    @Test
    void boundaryPlanesResolveAtNegativeCoordinates() {
        PlacementPos aligned = new PlacementPos(-32, -32, -32);
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                aligned, Direction.WEST, UNIT_CUBE, solidCells(Set.of(new BlockPos(-2, -1, -1)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                aligned, Direction.EAST, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, -1, -1)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                aligned, Direction.DOWN, UNIT_CUBE, solidCells(Set.of(new BlockPos(-1, -2, -1)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                aligned, Direction.UP, UNIT_CUBE, solidCells(Set.of(new BlockPos(-1, 0, -1)))));
    }

    @Test
    void tangentOffsetFaceNeedsEveryCoveringCell() {
        // Center 4/16 below the cell center: the east face spans cells y=-1 and y=0.
        PlacementPos offset = new PlacementPos(32, 16, 32);
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.EAST, UNIT_CUBE, solidCells(Set.of(new BlockPos(1, 0, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.EAST, UNIT_CUBE, solidCells(Set.of(new BlockPos(1, 0, 0), new BlockPos(1, -1, 0)))));
    }

    @Test
    void placementsSharingAnAnchorCullIndependently() {
        Function<BlockPos, VoxelShape> eastNeighbor = solidCells(Set.of(new BlockPos(1, 0, 0)));
        assertFalse(PlacementFaceCulling.isFaceOccluded(new PlacementPos(20, 32, 32), Direction.EAST, UNIT_CUBE, eastNeighbor));
        assertTrue(PlacementFaceCulling.isFaceOccluded(new PlacementPos(44, 32, 32), Direction.EAST, UNIT_CUBE, eastNeighbor));
    }

    @Test
    void emptyCellsNeverCull() {
        PlacementPos aligned = new PlacementPos(32, 32, 32);
        for (Direction face : Direction.values()) {
            assertFalse(PlacementFaceCulling.isFaceOccluded(aligned, face, UNIT_CUBE, pos -> Shapes.empty()));
        }
    }

    @Test
    void northSouthFacesUseTheZLayer() {
        PlacementPos aligned = new PlacementPos(32, 32, 32);
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                aligned, Direction.SOUTH, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 0, 1)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                aligned, Direction.NORTH, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 0, -1)))));
        // Center 3/16 north of the anchor center: the south face plane is inside the anchor cell.
        PlacementPos offset = new PlacementPos(32, 32, 20);
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.SOUTH, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                offset, Direction.SOUTH, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 0, 1)))));
    }

    @Test
    void xAndZTangentOffsetsNeedEveryCoveringCell() {
        // UP face with x offset: spans x cells -1 and 0 in the y=1 layer.
        PlacementPos xOffset = new PlacementPos(16, 32, 32);
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                xOffset, Direction.UP, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 1, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                xOffset, Direction.UP, UNIT_CUBE, solidCells(Set.of(new BlockPos(0, 1, 0), new BlockPos(-1, 1, 0)))));
        // EAST face with z offset: spans z cells -1 and 0 in the x=1 layer.
        PlacementPos zOffset = new PlacementPos(32, 32, 16);
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                zOffset, Direction.EAST, UNIT_CUBE, solidCells(Set.of(new BlockPos(1, 0, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                zOffset, Direction.EAST, UNIT_CUBE, solidCells(Set.of(new BlockPos(1, 0, 0), new BlockPos(1, 0, -1)))));
    }

    @Test
    void faceCoplanarWithSlabSurfaceIsCulled() {
        // Placement resting on a bottom slab: center y = slab cell + 1, down face plane at
        // slab cell + 0.5, coplanar with the slab top. Vanilla culls this; so must we.
        PlacementPos resting = new PlacementPos(32, 64, 32);
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                resting, Direction.DOWN, UNIT_CUBE, shapeAt(new BlockPos(0, 0, 0), BOTTOM_SLAB)));
        // The up face of the same placement is in open air and must render.
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                resting, Direction.UP, UNIT_CUBE, shapeAt(new BlockPos(0, 0, 0), BOTTOM_SLAB)));
    }

    @Test
    void faceAgainstSlabSideStillRenders() {
        // Grid-aligned east face next to a bottom slab: the slab covers only the lower half,
        // so the face is partially visible and must not be culled.
        PlacementPos aligned = new PlacementPos(32, 32, 32);
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                aligned, Direction.EAST, UNIT_CUBE, shapeAt(new BlockPos(1, 0, 0), BOTTOM_SLAB)));
    }

    @Test
    void bottomSlabUpFaceProbesTheAnchorCell() {
        // Bottom slab top plane at y=8 (cell-local 0.5): the outward probe stays in the anchor cell.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, BOTTOM_SLAB_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        // A cube only above the anchor misses the real plane (the unit cube would have tested it).
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, BOTTOM_SLAB_BOX, solidCells(Set.of(new BlockPos(0, 1, 0)))));
    }

    @Test
    void bottomSlabDownFaceProbesTheCellBelow() {
        // Bottom slab bottom plane at y=0: the probe lands in the cell below the anchor.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.DOWN, BOTTOM_SLAB_BOX, solidCells(Set.of(new BlockPos(0, -1, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.DOWN, BOTTOM_SLAB_BOX, pos -> Shapes.empty()));
    }

    @Test
    void bottomSlabEastFaceCullsOnlyAgainstItsLowerHalf() {
        // East plane at x=16, tangent y spans only [0,8): a bottom slab neighbor covers it fully.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, BOTTOM_SLAB_BOX, shapeAt(new BlockPos(1, 0, 0), BOTTOM_SLAB)));
        // A top-half-only neighbor leaves the lower-half face visible.
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, BOTTOM_SLAB_BOX, shapeAt(new BlockPos(1, 0, 0), TOP_HALF)));
    }

    @Test
    void topSlabFacesMirrorTheBottomSlab() {
        // Top slab: up plane at y=16 probes the cell above; down plane at y=8 the anchor cell.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, TOP_SLAB_BOX, solidCells(Set.of(new BlockPos(0, 1, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, TOP_SLAB_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.DOWN, TOP_SLAB_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.DOWN, TOP_SLAB_BOX, solidCells(Set.of(new BlockPos(0, -1, 0)))));
    }

    @Test
    void slabPlanesResolveAtNegativeCoordinates() {
        PlacementPos negative = new PlacementPos(-32, -32, -32);
        // Bottom slab down plane at y=-16: the cell below the anchor cell (-1,-1,-1).
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                negative, Direction.DOWN, BOTTOM_SLAB_BOX, solidCells(Set.of(new BlockPos(-1, -2, -1)))));
        // Up plane at y=-8 stays inside the anchor cell.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                negative, Direction.UP, BOTTOM_SLAB_BOX, solidCells(Set.of(new BlockPos(-1, -1, -1)))));
    }

    @Test
    void tallBoxUpFaceProbesTheCellAboveTheAnchor() {
        // Top plane at y = 8 + (0.25+0.75)*16 = 24: the outward layer is the cell above the
        // anchor, not the anchor's own neighborhood face.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, TALL_BOX, solidCells(Set.of(new BlockPos(0, 1, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, TALL_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, TALL_BOX, pos -> Shapes.empty()));
    }

    @Test
    void tallBoxSideFaceSpansTwoCellsOfTangentHeight() {
        // East plane at x = 8 + 0.125*16 = 10 stays inside the anchor cell; tangent y spans
        // [0, 24) -> cells y=0 and y=1. Both must cover the probe; the east neighbor column
        // never touches the real plane.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, TALL_BOX,
                solidCells(Set.of(new BlockPos(0, 0, 0), new BlockPos(0, 1, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, TALL_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, TALL_BOX, solidCells(Set.of(new BlockPos(0, 1, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, TALL_BOX,
                solidCells(Set.of(new BlockPos(1, 0, 0), new BlockPos(1, 1, 0)))));
    }

    @Test
    void smallBoxFacesStayInsideTheAnchorCell() {
        // Top plane at y = 8 + (-0.21875+0.28125)*16 = 9 and east plane at x = 11: both probe
        // the anchor cell; the bottom plane at y = 0 lands on the boundary -> cell below.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, SMALL_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, SMALL_BOX, solidCells(Set.of(new BlockPos(0, 1, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, SMALL_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, SMALL_BOX, solidCells(Set.of(new BlockPos(1, 0, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.DOWN, SMALL_BOX, solidCells(Set.of(new BlockPos(0, -1, 0)))));
    }

    @Test
    void buttonBoxFacesProbeTheAnchorCellAndTheBoundaryBelow() {
        // Floor-button box: top plane at y = 8 + (-0.4375+0.0625)*16 = 2 (anchor cell), bottom
        // plane at y = 0 (boundary -> cell below), east plane at x = 11 with tangent y [0,2)
        // and z [6,10) all inside the anchor cell.
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, BUTTON_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.UP, BUTTON_BOX, solidCells(Set.of(new BlockPos(0, 1, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.DOWN, BUTTON_BOX, solidCells(Set.of(new BlockPos(0, -1, 0)))));
        assertTrue(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, BUTTON_BOX, solidCells(Set.of(new BlockPos(0, 0, 0)))));
        assertFalse(PlacementFaceCulling.isFaceOccluded(
                CENTER, Direction.EAST, BUTTON_BOX, solidCells(Set.of(new BlockPos(1, 0, 0)))));
    }
}

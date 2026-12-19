package com.youthxin.placefree.placement.client;

import static com.youthxin.placefree.placement.client.PlacementPreviewRenderer.ghostWinners;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.axisAlignedNormal;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.clip;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.faceQuads;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.positions;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.processQuad;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.subtract;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.subtractAll;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.vanillaWinners;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.worldCorners;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.inSectionHalo;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.registerQuad;
import static com.youthxin.placefree.placement.client.PlacementCoplanarCulling.registerDrawnQuads;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.client.PlacementCoplanarCulling.Index;
import com.youthxin.placefree.placement.client.PlacementCoplanarCulling.Poly;
import com.youthxin.placefree.placement.client.PlacementCoplanarCulling.Rect;
import com.youthxin.placefree.placement.client.PlacementCoplanarCulling.TiltedFace;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class PlacementCoplanarCullingTest {
    private static final PlacementTransform IDENTITY = PlacementTransform.IDENTITY;
    private static final Function<BlockPos, VoxelShape> EMPTY = pos -> Shapes.empty();
    private static final PlacementTransform YAW_45 = new PlacementTransform(new PlacementRotation(0, 45, 0), 1.0F);
    /** Half-diagonal of a unit face turned 45 degrees, in world 1/64 units. */
    private static final double HALF_DIAGONAL = 32.0 * Math.sqrt(2.0);
    /** Half-diagonal of a unit face turned 45 degrees, in model 1/16 units (model space stays 1/16). */
    private static final double MODEL_HALF_DIAGONAL = 8.0 * Math.sqrt(2.0);

    private static Rect rect(double minU, double minV, double maxU, double maxV) {
        return new Rect(minU, minV, maxU, maxV);
    }

    private static double area(Rect r) {
        return Math.max(0, r.maxU() - r.minU()) * Math.max(0, r.maxV() - r.minV());
    }

    private static double area(Poly p) {
        return Math.abs(p.signedArea());
    }

    /** A full +Y model face at y=1 with a known linear UV map, null sprite (no atlas needed). */
    private static BakedQuad topFaceQuad() {
        float[][] pos = {{0, 1, 0}, {1, 1, 0}, {1, 1, 1}, {0, 1, 1}};
        float[][] uv = {{0.1F, 0.1F}, {0.3F, 0.1F}, {0.3F, 0.3F}, {0.1F, 0.3F}};
        return quad(Direction.UP, pos, uv);
    }

    /** A bottom slab's +Y model face at y=0.5 (null sprite, no atlas needed). */
    private static BakedQuad slabTopQuad() {
        float[][] pos = {{0, 0.5F, 0}, {1, 0.5F, 0}, {1, 0.5F, 1}, {0, 0.5F, 1}};
        float[][] uv = {{0.1F, 0.1F}, {0.3F, 0.1F}, {0.3F, 0.3F}, {0.1F, 0.3F}};
        return quad(Direction.UP, pos, uv);
    }

    /** A bottom slab's -Y model face at y=0. */
    private static BakedQuad slabBottomQuad() {
        float[][] pos = {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}};
        float[][] uv = {{0.1F, 0.1F}, {0.3F, 0.1F}, {0.3F, 0.3F}, {0.1F, 0.3F}};
        return quad(Direction.DOWN, pos, uv);
    }

    /** A full -Y model face at y=0, the underside of a unit placement. */
    private static BakedQuad bottomFaceQuad() {
        float[][] pos = {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}};
        float[][] uv = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        return quad(Direction.DOWN, pos, uv);
    }

    /** A full +X model face at x=1. */
    private static BakedQuad eastFaceQuad() {
        float[][] pos = {{1, 0, 0}, {1, 1, 0}, {1, 1, 1}, {1, 0, 1}};
        float[][] uv = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        return quad(Direction.EAST, pos, uv);
    }

    /** A full +Z model face at z=1. */
    private static BakedQuad southFaceQuad() {
        float[][] pos = {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}};
        float[][] uv = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        return quad(Direction.SOUTH, pos, uv);
    }

    /** A +Y model face covering only the middle half of the cell, a hole inside a full top. */
    private static BakedQuad innerTopQuad() {
        float[][] pos = {{0.25F, 1, 0.25F}, {0.75F, 1, 0.25F}, {0.75F, 1, 0.75F}, {0.25F, 1, 0.75F}};
        float[][] uv = {{0.4F, 0.4F}, {0.6F, 0.4F}, {0.6F, 0.6F}, {0.4F, 0.6F}};
        return quad(Direction.UP, pos, uv);
    }

    private static BakedQuad quad(Direction side, float[][] pos, float[][] uv) {
        int[] v = new int[32];
        for (int k = 0; k < 4; k++) {
            v[k * 8] = Float.floatToRawIntBits(pos[k][0]);
            v[k * 8 + 1] = Float.floatToRawIntBits(pos[k][1]);
            v[k * 8 + 2] = Float.floatToRawIntBits(pos[k][2]);
            v[k * 8 + 3] = -1;
            v[k * 8 + 4] = Float.floatToRawIntBits(uv[k][0]);
            v[k * 8 + 5] = Float.floatToRawIntBits(uv[k][1]);
        }
        return new BakedQuad(v, -1, side, null, true, true);
    }

    private static float uv(int[] vertices, int k, int axis) {
        return Float.intBitsToFloat(vertices[k * 8 + 4 + axis]);
    }

    /** The four world 1/64 corners of a tangent rectangle on an UP/DOWN plane. */
    private static double[][] topWorldRect(double plane, Rect r) {
        return new double[][] {
                {r.minU(), plane, r.minV()}, {r.maxU(), plane, r.minV()},
                {r.maxU(), plane, r.maxV()}, {r.minU(), plane, r.maxV()}};
    }

    private static int[] tangentOrdinals(Direction.Axis normal) {
        int[] out = new int[2];
        int i = 0;
        for (Direction.Axis axis : Direction.Axis.values()) {
            if (axis != normal) {
                out[i++] = axis.ordinal();
            }
        }
        return out;
    }

    private static double[][] world(BakedQuad quad, PlacementPos center, PlacementTransform transform) {
        return worldCorners(center, transform, positions(quad.getVertices()));
    }

    /** Shoelace area over four corners on two axes; a degenerate fourth corner contributes nothing. */
    private static double shoelace(double[][] points, int[] axes) {
        double sum = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            sum += points[i][axes[0]] * points[j][axes[1]] - points[j][axes[0]] * points[i][axes[1]];
        }
        return Math.abs(sum) / 2;
    }

    private static double drawnArea(BakedQuad quad, PlacementPos center, PlacementTransform transform,
            Direction.Axis normal) {
        return shoelace(world(quad, center, transform), tangentOrdinals(normal));
    }

    private static double totalArea(List<BakedQuad> quads, PlacementPos center, PlacementTransform transform,
            Direction.Axis normal) {
        double total = 0;
        for (BakedQuad quad : quads) {
            total += drawnArea(quad, center, transform, normal);
        }
        return total;
    }

    /** True face area in model 1/16 units: a tilted face's world projection is foreshortened. */
    private static double modelArea(BakedQuad quad, Direction side) {
        float[][] pos = positions(quad.getVertices());
        double[][] scaled = new double[4][3];
        for (int k = 0; k < 4; k++) {
            for (int j = 0; j < 3; j++) {
                scaled[k][j] = pos[k][j] * 16;
            }
        }
        return shoelace(scaled, tangentOrdinals(side.getAxis()));
    }

    private static void assertOnPlane(List<BakedQuad> quads, PlacementPos center, PlacementTransform transform,
            Direction.Axis normal, double plane) {
        assertFalse(quads.isEmpty(), "expected surviving geometry on the contact plane");
        for (BakedQuad quad : quads) {
            for (double[] corner : world(quad, center, transform)) {
                assertEquals(plane, corner[normal.ordinal()], 1.0e-4,
                        "a yielding face must stay on its theoretical plane, never inset");
            }
        }
    }

    // ------------------------------------------------------------------
    // Rectangle and convex-polygon algebra
    // ------------------------------------------------------------------

    @Test
    void subtractWithoutOverlapKeepsSubject() {
        Poly subject = Poly.ofRect(rect(0, 0, 16, 16));
        List<Poly> pieces = subtract(subject, Poly.ofRect(rect(20, 20, 30, 30)));
        assertEquals(1, pieces.size());
        assertEquals(rect(0, 0, 16, 16), pieces.get(0).bounds());
    }

    @Test
    void subtractCenterHoleYieldsFourDisjointStripsCoveringTheRest() {
        Rect subject = rect(0, 0, 16, 16);
        Rect clip = rect(4, 4, 12, 12);
        List<Poly> pieces = subtract(Poly.ofRect(subject), Poly.ofRect(clip));
        assertEquals(4, pieces.size());
        double total = 0;
        for (Poly p : pieces) {
            assertFalse(p.bounds().overlaps(clip));
            total += area(p);
        }
        assertEquals(area(subject) - area(clip), total, 1e-6);
        for (int i = 0; i < pieces.size(); i++) {
            for (int j = i + 1; j < pieces.size(); j++) {
                assertFalse(pieces.get(i).bounds().overlaps(pieces.get(j).bounds()));
            }
        }
    }

    @Test
    void subtractFullCoverEmptiesSubject() {
        assertTrue(subtract(Poly.ofRect(rect(2, 2, 8, 8)), Poly.ofRect(rect(0, 0, 16, 16))).isEmpty());
    }

    @Test
    void subtractEdgeOverlapLeavesOneStrip() {
        List<Poly> pieces = subtract(Poly.ofRect(rect(0, 0, 16, 16)), Poly.ofRect(rect(8, 0, 24, 16)));
        assertEquals(1, pieces.size());
        assertEquals(rect(0, 0, 8, 16), pieces.get(0).bounds());
    }

    @Test
    void subtractAllRemovesEveryClip() {
        List<Poly> pieces = subtractAll(Poly.ofRect(rect(0, 0, 16, 16)),
                List.of(Poly.ofRect(rect(0, 0, 8, 16)), Poly.ofRect(rect(8, 0, 16, 8))));
        double total = 0;
        for (Poly p : pieces) {
            total += area(p);
            assertFalse(p.bounds().overlaps(rect(0, 0, 8, 16)));
            assertFalse(p.bounds().overlaps(rect(8, 0, 16, 8)));
        }
        assertEquals(64, total, 1e-6);
    }

    @Test
    void clipKeepsTheInnerHalfPlane() {
        Poly kept = clip(Poly.ofRect(rect(0, 0, 16, 16)), 1, 0, 8);
        assertEquals(rect(0, 0, 8, 16), kept.bounds());
        assertEquals(128, area(kept), 1e-6);
    }

    @Test
    void subtractDiamondFromRectLeavesTheFourCorners() {
        // A rotated winner footprint is a diamond in the loser's frame: rectangle subtraction no
        // longer applies, but the four corner pieces still cover exactly the rest of the face.
        Poly diamond = new Poly(new double[] {8, 16, 8, 0}, new double[] {0, 8, 16, 8});
        List<Poly> pieces = subtract(Poly.ofRect(rect(0, 0, 16, 16)), diamond);
        assertEquals(4, pieces.size());
        double total = 0;
        for (Poly piece : pieces) {
            total += area(piece);
            for (int k = 0; k < piece.size(); k++) {
                assertTrue(Math.abs(piece.u()[k] - 8) + Math.abs(piece.v()[k] - 8) >= 8 - 1e-6,
                        "a surviving corner drew inside the rotated winner");
            }
        }
        assertEquals(128, total, 1e-6);
    }

    // ------------------------------------------------------------------
    // Vanilla coplanar surfaces
    // ------------------------------------------------------------------

    private static Function<BlockPos, VoxelShape> shapeAt(BlockPos pos, VoxelShape shape) {
        return p -> p.equals(pos) ? shape : Shapes.empty();
    }

    @Test
    void fullCubeTopIsAWinnerOnItsPlane() {
        List<Rect> winners = vanillaWinners(
                Direction.UP, 64, rect(0, 0, 64, 64), shapeAt(new BlockPos(0, 0, 0), Shapes.block()));
        assertEquals(1, winners.size());
        assertEquals(rect(0, 0, 64, 64), winners.get(0));
    }

    @Test
    void slabTopIsAWinnerAtHalfHeight() {
        VoxelShape slab = Shapes.box(0, 0, 0, 1, 0.5, 1);
        List<Rect> winners = vanillaWinners(
                Direction.UP, 32, rect(0, 0, 64, 64), shapeAt(new BlockPos(0, 0, 0), slab));
        assertEquals(1, winners.size());
        assertEquals(rect(0, 0, 64, 64), winners.get(0));
    }

    @Test
    void cubeTopResolvesAtNegativeCoordinates() {
        List<Rect> winners = vanillaWinners(
                Direction.UP, 0, rect(-64, -64, 0, 0), shapeAt(new BlockPos(-1, -1, -1), Shapes.block()));
        assertEquals(1, winners.size());
        assertEquals(rect(-64, -64, 0, 0), winners.get(0));
    }

    @Test
    void internalBoundaryOfAUnionIsNotASurface() {
        VoxelShape stacked = Shapes.or(Shapes.box(0, 0, 0, 1, 0.5, 1), Shapes.box(0, 0.5, 0, 1, 1, 1));
        assertTrue(vanillaWinners(Direction.UP, 32, rect(0, 0, 64, 64),
                shapeAt(new BlockPos(0, 0, 0), stacked)).isEmpty());
    }

    @Test
    void emptyCellsProduceNoWinners() {
        assertTrue(vanillaWinners(Direction.UP, 64, rect(0, 0, 64, 64), EMPTY).isEmpty());
    }

    @Test
    void downwardNormalFindsTheSlabBottom() {
        VoxelShape topSlab = Shapes.box(0, 0.5, 0, 1, 1, 1);
        List<Rect> winners = vanillaWinners(
                Direction.DOWN, 32, rect(0, 0, 64, 64), shapeAt(new BlockPos(0, 0, 0), topSlab));
        assertEquals(1, winners.size());
        assertEquals(rect(0, 0, 64, 64), winners.get(0));
    }

    @Test
    void crossCellSolidSuppressesTheInternalSurface() {
        Function<BlockPos, VoxelShape> stacked = p ->
                p.equals(new BlockPos(0, 0, 0)) || p.equals(new BlockPos(0, 1, 0)) ? Shapes.block() : Shapes.empty();
        assertTrue(vanillaWinners(Direction.UP, 64, rect(0, 0, 64, 64), stacked).isEmpty());
    }

    // ------------------------------------------------------------------
    // Quad clipping
    // ------------------------------------------------------------------

    @Test
    void splitRemovesTheCoveredHalfAndRemapsUvs() {
        Index index = new Index();
        // The earlier placement owns world x [32,96]; the later one at x=32 owns [0,64], so only the
        // left half survives and the cut edge at x=32 must map to the middle of the original u range.
        registerQuad(index, IDENTITY, new PlacementPos(64, 32, 32), topFaceQuad());
        PlacementPos center = new PlacementPos(32, 32, 32);
        List<BakedQuad> result = processQuad(index, center, IDENTITY, topFaceQuad(), EMPTY);
        assertEquals(1, result.size());
        float[][] pos = positions(result.get(0).getVertices());
        int[] v = result.get(0).getVertices();
        for (int k = 0; k < 4; k++) {
            assertTrue(pos[k][0] >= -1e-5 && pos[k][0] <= 0.5F + 1e-5);
            assertEquals(1.0F, pos[k][1], 1e-5);
        }
        assertEquals(0.1F, uv(v, 0, 0), 1e-5);
        assertEquals(0.2F, uv(v, 1, 0), 1e-5);
        assertEquals(0.2F, uv(v, 2, 0), 1e-5);
        assertEquals(0.1F, uv(v, 3, 0), 1e-5);
    }

    @Test
    void splitFullyCoveredFaceDrawsNothing() {
        Index index = new Index();
        PlacementPos center = new PlacementPos(32, 32, 32);
        registerQuad(index, IDENTITY, center, topFaceQuad());
        assertTrue(processQuad(index, center, IDENTITY, topFaceQuad(), EMPTY).isEmpty());
    }

    @Test
    void dragGhostDoesNotYieldToItsSuppressedStoredRecord() {
        PlacementPos center = new PlacementPos(32, 32, 32);
        Placement stored = new BlockPlacement(center, null);
        Index index = new Index();
        for (Placement winner : ghostWinners(List.of(stored), stored)) {
            registerQuad(index, IDENTITY, winner.center(), topFaceQuad());
        }
        BakedQuad ghost = topFaceQuad();
        assertSame(ghost, processQuad(index, center, IDENTITY, ghost, EMPTY).get(0),
                "the hidden stored record must not erase its replacement ghost");
    }

    @Test
    void splitWithoutWinnersReturnsTheOriginalQuad() {
        BakedQuad original = topFaceQuad();
        List<BakedQuad> result = processQuad(new Index(), new PlacementPos(32, 32, 32), IDENTITY, original, EMPTY);
        assertEquals(1, result.size());
        assertSame(original, result.get(0));
    }

    @Test
    void splitCenterHoleYieldsFourSubQuads() {
        Index index = new Index();
        PlacementPos center = new PlacementPos(32, 32, 32);
        registerQuad(index, IDENTITY, center, innerTopQuad());
        assertEquals(4, processQuad(index, center, IDENTITY, topFaceQuad(), EMPTY).size());
    }

    @Test
    void centerHoleSubQuadsCoverTheRestWithoutOverlappingTheHole() {
        Index index = new Index();
        PlacementPos center = new PlacementPos(32, 32, 32);
        registerQuad(index, IDENTITY, center, innerTopQuad());
        Rect hole = rect(16, 16, 48, 48);
        List<BakedQuad> result = processQuad(index, center, IDENTITY, topFaceQuad(), EMPTY);
        assertEquals(4, result.size());
        double total = 0;
        for (BakedQuad q : result) {
            Rect piece = worldRect(q, center);
            assertFalse(piece.overlaps(hole));
            total += area(piece);
        }
        assertEquals(3072, total, 1e-4);
    }

    // ------------------------------------------------------------------
    // World geometry
    // ------------------------------------------------------------------

    @Test
    void identityWorldCornersShiftByCenterMinusHalf() {
        float[][] pos = {{0, 1, 0}};
        double[][] world = worldCorners(new PlacementPos(32, 32, 32), IDENTITY, pos);
        assertEquals(0, world[0][0], 1e-6);
        assertEquals(64, world[0][1], 1e-6);
        assertEquals(0, world[0][2], 1e-6);
    }

    @Test
    void quarterTurnMapsEastFaceToNorth() {
        PlacementTransform turn = new PlacementTransform(new PlacementRotation(0, 90, 0), 1.0F);
        float[][] pos = {{1, 0.5F, 0.5F}};
        double[][] world = worldCorners(new PlacementPos(32, 32, 32), turn, pos);
        assertEquals(32, world[0][0], 1e-4);
        assertEquals(32, world[0][1], 1e-4);
        assertEquals(0, world[0][2], 1e-4);
    }

    @Test
    void axisAlignedNormalDetectsTilt() {
        assertEquals(Direction.UP, axisAlignedNormal(new double[] {0, 1, 0}));
        assertEquals(Direction.WEST, axisAlignedNormal(new double[] {-1, 0, 0}));
        assertNull(axisAlignedNormal(new double[] {0, 0.7071, 0.7071}));
    }

    // ------------------------------------------------------------------
    // Arbitration through the index
    // ------------------------------------------------------------------

    @Test
    void vanillaWinnerCullsACoplanarIdentityFace() {
        Index index = new Index();
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(0, 0, 0), Shapes.block());
        List<BakedQuad> result = processQuad(index, new PlacementPos(32, 32, 32), IDENTITY, topFaceQuad(), occ);
        assertTrue(result.isEmpty());
    }

    @Test
    void earlierPlacementWinsOverALaterDuplicate() {
        Index index = new Index();
        index.addAxisAligned(Direction.UP, 64, topWorldRect(64, rect(0, 0, 64, 64)));
        List<BakedQuad> result = processQuad(index, new PlacementPos(32, 32, 32), IDENTITY, topFaceQuad(), EMPTY);
        assertTrue(result.isEmpty());
    }

    @Test
    void contactFaceYieldsToEarlierPlacementTop() {
        // Stacked bottom slabs: the lower's UP and the upper's DOWN share plane y=32 with opposite
        // normals. The outward probe only sees vanilla occluders, so arbitration must yield here.
        Index index = new Index();
        registerQuad(index, IDENTITY, new PlacementPos(32, 32, 32), slabTopQuad());
        List<BakedQuad> result =
                processQuad(index, new PlacementPos(32, 64, 32), IDENTITY, slabBottomQuad(), EMPTY);
        assertTrue(result.isEmpty());
    }

    @Test
    void partialContactSplitsAroundTheEarlierTop() {
        Index index = new Index();
        registerQuad(index, IDENTITY, new PlacementPos(32, 32, 32), slabTopQuad());
        // Upper slab shifted half a block in x: its DOWN face spans world x [32,96], the lower
        // top [0,64]; only the uncovered strip x [64,96] may draw.
        List<BakedQuad> result =
                processQuad(index, new PlacementPos(64, 64, 32), IDENTITY, slabBottomQuad(), EMPTY);
        assertEquals(1, result.size());
        float[][] pos = positions(result.get(0).getVertices());
        for (int k = 0; k < 4; k++) {
            assertTrue(pos[k][0] >= 0.5F - 1e-5, "surviving part must start at the contact edge");
        }
    }

    @Test
    void faceQuadsEmptiesProbeBuriedIdentitySide() {
        List<BakedQuad> result = PlacementCoplanarCulling.faceQuads(
                new Index(), new PlacementPos(32, 64, 32), IDENTITY,
                EnumSet.of(Direction.DOWN), Direction.DOWN, List.of(slabBottomQuad()), EMPTY);
        assertTrue(result.isEmpty());
    }

    @Test
    void faceQuadsYieldsGhostContactToEarlierTop() {
        // The ghost preview's call shape: a candidate DOWN face against an earlier placed top.
        Index index = new Index();
        registerQuad(index, IDENTITY, new PlacementPos(32, 32, 32), slabTopQuad());
        List<BakedQuad> result = PlacementCoplanarCulling.faceQuads(
                index, new PlacementPos(32, 64, 32), IDENTITY, EnumSet.noneOf(Direction.class),
                Direction.DOWN, List.of(slabBottomQuad()), EMPTY);
        assertTrue(result.isEmpty());
    }

    @Test
    void faceQuadsCullsBuriedGeneralCopiesLikeDirectionalOnes() {
        List<BakedQuad> quads = List.of(slabTopQuad());
        assertTrue(PlacementCoplanarCulling.faceQuads(
                new Index(), new PlacementPos(32, 32, 32), IDENTITY,
                EnumSet.allOf(Direction.class), null, quads, EMPTY).isEmpty());
        assertSame(quads.get(0), PlacementCoplanarCulling.faceQuads(
                new Index(), new PlacementPos(32, 32, 32), IDENTITY,
                EnumSet.noneOf(Direction.class), null, quads, EMPTY).get(0));
    }

    @Test
    void adjacentTopsSplitAtTheOverlapBoundary() {
        Index index = new Index();
        // Earlier placement centered at x=32 owns world x [0,64]; the later one at x=64 owns [32,96].
        index.addAxisAligned(Direction.UP, 64, topWorldRect(64, rect(0, 0, 64, 64)));
        List<BakedQuad> result = processQuad(index, new PlacementPos(64, 32, 32), IDENTITY, topFaceQuad(), EMPTY);
        assertEquals(1, result.size());
        float[][] pos = positions(result.get(0).getVertices());
        for (int k = 0; k < 4; k++) {
            assertTrue(pos[k][0] >= 0.5F - 1e-5, "surviving part must start at the overlap edge");
        }
    }

    @Test
    void noWinnerLeavesTheIdentityFaceUntouched() {
        BakedQuad original = topFaceQuad();
        List<BakedQuad> result = processQuad(new Index(), new PlacementPos(32, 32, 32), IDENTITY, original, EMPTY);
        assertEquals(1, result.size());
        assertSame(original, result.get(0));
    }

    // ------------------------------------------------------------------
    // Rotated faces yield exactly, never inset (issue 40)
    // ------------------------------------------------------------------

    @Test
    void quarterTurnTopFullyCoveredByVanillaDrawsNothing() {
        PlacementTransform turn = new PlacementTransform(new PlacementRotation(0, 90, 0), 1.0F);
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(0, 0, 0), Shapes.block());
        assertTrue(processQuad(new Index(), new PlacementPos(32, 32, 32), turn, topFaceQuad(), occ).isEmpty());
    }

    @Test
    void yaw45UndersideOnASupportDrawsOnlyTheOverhangOnTheContactPlane() {
        // Issue 34's scene, issue 40's contract: the underside diamond rests on a full cube. The
        // contact part yields to the support top and the four overhanging tips draw — all exactly
        // on the support plane, none inset, none outside the real diamond footprint.
        PlacementPos center = new PlacementPos(32, 96, 32);
        Function<BlockPos, VoxelShape> support = shapeAt(new BlockPos(0, 0, 0), Shapes.block());
        List<BakedQuad> drawn = processQuad(new Index(), center, YAW_45, bottomFaceQuad(), support);
        assertOnPlane(drawn, center, YAW_45, Direction.Axis.Y, 64.0);
        // Diamond area 4096 minus the part over the support square: four tips of leg 64 - 32*sqrt(2).
        double tip = 64.0 - HALF_DIAGONAL;
        assertEquals(2 * tip * tip, totalArea(drawn, center, YAW_45, Direction.Axis.Y), 1e-3);
        for (BakedQuad quad : drawn) {
            for (double[] corner : world(quad, center, YAW_45)) {
                assertTrue(Math.abs(corner[0] - 32.0) + Math.abs(corner[2] - 32.0) <= HALF_DIAGONAL + 1e-3,
                        "the underside drew outside the rotated footprint");
                assertFalse(corner[0] > 1e-3 && corner[0] < 64 - 1e-3
                                && corner[2] > 1e-3 && corner[2] < 64 - 1e-3,
                        "the contact part must yield to the support top, not draw over it");
            }
        }
    }

    @Test
    void yaw45TopBesideAVanillaCubeKeepsItsPlaneAndLosesOnlyTheOverlap() {
        // Side-by-side at the same height: the cube top shares the placement's top plane and covers
        // only the diamond tip that reaches into its cell. The rest of the top stays put.
        PlacementPos center = new PlacementPos(32, 32, 32);
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(1, 0, 0), Shapes.block());
        List<BakedQuad> drawn = processQuad(new Index(), center, YAW_45, topFaceQuad(), occ);
        assertOnPlane(drawn, center, YAW_45, Direction.Axis.Y, 64.0);
        double tip = HALF_DIAGONAL - 32.0;
        assertEquals(4096.0 - tip * tip, totalArea(drawn, center, YAW_45, Direction.Axis.Y), 1e-3);
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        for (BakedQuad quad : drawn) {
            for (double[] corner : world(quad, center, YAW_45)) {
                minX = Math.min(minX, corner[0]);
                maxX = Math.max(maxX, corner[0]);
            }
        }
        assertEquals(32.0 - HALF_DIAGONAL, minX, 1e-3, "the far edge must stay at its theoretical position");
        assertEquals(64.0, maxX, 1e-3, "the cut must land exactly on the cube's face plane");
    }

    @Test
    void winnerTouchingOnlyTheRotatedBoundingBoxLeavesTheFaceUntouched() {
        // The tangent bounding rect of a yaw-45 diamond overhangs the real face by 32*(sqrt(2)-1).
        // A cube diagonally adjacent overlaps that bounding rect but not the diamond, so the face
        // must draw unchanged — the old whole-quad inset receded it for no reason.
        BakedQuad original = topFaceQuad();
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(1, 0, 1), Shapes.block());
        List<BakedQuad> drawn = processQuad(new Index(), new PlacementPos(32, 32, 32), YAW_45, original, occ);
        assertEquals(1, drawn.size());
        assertSame(original, drawn.get(0));
    }

    @Test
    void xRotatedSideFaceYieldsExactlyToVanillaContact() {
        // X 45 degrees keeps the east face's world normal on +X; its footprint is a diamond in YZ
        // touching the cube's west face. Only the overhang draws, on the contact plane x=64.
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        PlacementPos center = new PlacementPos(32, 32, 32);
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(1, 0, 0), Shapes.block());
        List<BakedQuad> drawn = processQuad(new Index(), center, tilt, eastFaceQuad(), occ);
        assertOnPlane(drawn, center, tilt, Direction.Axis.X, 64.0);
        double tip = 64.0 - HALF_DIAGONAL;
        assertEquals(2 * tip * tip, totalArea(drawn, center, tilt, Direction.Axis.X), 1e-3);
    }

    @Test
    void zRotatedSideFaceYieldsExactlyToVanillaContact() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(0, 0, 45), 1.0F);
        PlacementPos center = new PlacementPos(32, 32, 32);
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(0, 0, 1), Shapes.block());
        List<BakedQuad> drawn = processQuad(new Index(), center, tilt, southFaceQuad(), occ);
        assertOnPlane(drawn, center, tilt, Direction.Axis.Z, 64.0);
        double tip = 64.0 - HALF_DIAGONAL;
        assertEquals(2 * tip * tip, totalArea(drawn, center, tilt, Direction.Axis.Z), 1e-3);
    }

    @Test
    void rotatedLoserKeepsTheEarlierPlacementUnchanged() {
        Index index = new Index();
        PlacementPos center = new PlacementPos(32, 32, 32);
        BakedQuad earlier = topFaceQuad();
        // The earlier record bakes first, against an index holding no later face: untouched.
        List<BakedQuad> earlierDrawn = processQuad(index, center, IDENTITY, earlier, EMPTY);
        assertEquals(1, earlierDrawn.size());
        assertSame(earlier, earlierDrawn.get(0));
        registerQuad(index, IDENTITY, center, earlier);
        // The later rotated top overlaps the earlier square only partially, and yields to it.
        List<BakedQuad> later = processQuad(index, center, YAW_45, topFaceQuad(), EMPTY);
        assertOnPlane(later, center, YAW_45, Direction.Axis.Y, 64.0);
        double tip = 64.0 - HALF_DIAGONAL;
        assertEquals(2 * tip * tip, totalArea(later, center, YAW_45, Direction.Axis.Y), 1e-3);
        // Clipping the later face must not mutate the earlier object's geometry.
        assertEquals(rect(0, 0, 64, 64), worldRect(earlierDrawn.get(0), center));
    }

    @Test
    void successiveRotatedLosersStayOnThePlaneAndNeverCoincide() {
        // Three yaw-45 tops over one support, each a quarter block apart. Every later face clips
        // against the vanilla winner and every earlier rotated footprint, so all three stay on the
        // contact plane and no two draw the same pixel.
        Function<BlockPos, VoxelShape> support = shapeAt(new BlockPos(0, 0, 0), Shapes.block());
        Index index = new Index();
        PlacementPos[] centers = {new PlacementPos(32, 32, 32), new PlacementPos(48, 32, 32), new PlacementPos(64, 32, 32)};
        for (int i = 0; i < centers.length; i++) {
            List<BakedQuad> drawn = processQuad(index, centers[i], YAW_45, topFaceQuad(), support);
            assertOnPlane(drawn, centers[i], YAW_45, Direction.Axis.Y, 64.0);
            for (BakedQuad quad : drawn) {
                for (double[] corner : world(quad, centers[i], YAW_45)) {
                    for (int j = 0; j < i; j++) {
                        assertTrue(Math.abs(corner[0] - centers[j].x()) + Math.abs(corner[2] - centers[j].z())
                                        >= HALF_DIAGONAL - 1e-3,
                                "a later rotated face drew over an earlier one on the same plane");
                    }
                }
            }
            registerQuad(index, YAW_45, centers[i], topFaceQuad());
        }
    }

    @Test
    void rotatedClippedFaceRemapsUvsProportionally() {
        // topFaceQuad's UV is linear in the model x/z, so every surviving corner must keep that
        // proportion: a per-piece UV reset would stretch the texture across the cut.
        PlacementPos center = new PlacementPos(32, 32, 32);
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(1, 0, 0), Shapes.block());
        List<BakedQuad> drawn = processQuad(new Index(), center, YAW_45, topFaceQuad(), occ);
        assertFalse(drawn.isEmpty());
        for (BakedQuad quad : drawn) {
            float[][] pos = positions(quad.getVertices());
            int[] v = quad.getVertices();
            for (int k = 0; k < 4; k++) {
                assertEquals(0.1F + 0.2F * pos[k][0], uv(v, k, 0), 1e-5);
                assertEquals(0.1F + 0.2F * pos[k][2], uv(v, k, 1), 1e-5);
            }
        }
    }

    // ------------------------------------------------------------------
    // Tilted faces: same-transform arbitration in the shared local frame
    // ------------------------------------------------------------------

    @Test
    void tiltedSameTransformDuplicateIsFullyCulled() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        Index index = new Index();
        index.addTilted(new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(32, 32, 32), rect(0, 0, 64, 64)));
        assertTrue(processQuad(index, new PlacementPos(32, 32, 32), tilt, topFaceQuad(), EMPTY).isEmpty());
    }

    @Test
    void tiltedPartialOverlapClipsOnTheSameLocalPlane() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        Index index = new Index();
        PlacementPos earlier = new PlacementPos(32, 32, 32);
        index.addTilted(new TiltedFace(tilt, Direction.UP, 64, earlier, rect(0, 0, 64, 64)));
        // Half a block along world X stays in the tilted plane: the later face loses the half over
        // the earlier one and keeps the rest exactly on the model plane y=1.
        PlacementPos later = new PlacementPos(64, 32, 32);
        List<BakedQuad> drawn = processQuad(index, later, tilt, topFaceQuad(), EMPTY);
        assertEquals(1, drawn.size());
        float[][] pos = positions(drawn.get(0).getVertices());
        for (int k = 0; k < 4; k++) {
            assertEquals(1.0F, pos[k][1], 1e-6, "a tilted loser must not inset along its normal");
            assertTrue(pos[k][0] >= 0.5F - 1e-5);
        }
        assertEquals(128, modelArea(drawn.get(0), Direction.UP), 1e-3);
    }

    @Test
    void combinedRotationTiltedFaceClipsAgainstSameTransform() {
        // X 45 + Z 45 tilts the top face to normal (-1/2, 1/2, sqrt(2)/2); the integer world delta
        // (32,32,0) lies exactly in that plane, so the two faces are coplanar and partially overlap.
        PlacementTransform combined = new PlacementTransform(new PlacementRotation(45, 0, 45), 1.0F);
        PlacementPos earlier = new PlacementPos(32, 32, 32);
        PlacementPos later = new PlacementPos(64, 64, 32);
        Index index = new Index();
        index.addTilted(new TiltedFace(combined, Direction.UP, 64, earlier, rect(0, 0, 64, 64)));
        List<BakedQuad> drawn = processQuad(index, later, combined, topFaceQuad(), EMPTY);
        assertEquals(1, drawn.size());
        float[][] pos = positions(drawn.get(0).getVertices());
        for (int k = 0; k < 4; k++) {
            assertEquals(1.0F, pos[k][1], 1e-6, "a combined-rotation loser must not inset");
            assertTrue(pos[k][0] >= (16 - MODEL_HALF_DIAGONAL) / 16 - 1e-5);
        }
        // The shift along the face's own u axis is 8*sqrt(2), leaving a 16 by 8*sqrt(2) strip.
        assertEquals(16 * MODEL_HALF_DIAGONAL, modelArea(drawn.get(0), Direction.UP), 1e-3);
    }

    @Test
    void combinedRotationKeepsAnAxisAlignedFaceExact() {
        // X 90 + Z 45 turns the top face's world normal onto +Z while its footprint stays a diamond
        // in XY: the world-axis-normal branch must clip exactly under a combined rotation too.
        PlacementTransform combined = new PlacementTransform(new PlacementRotation(90, 0, 45), 1.0F);
        PlacementPos center = new PlacementPos(32, 32, 32);
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(0, 0, 1), Shapes.block());
        List<BakedQuad> drawn = processQuad(new Index(), center, combined, topFaceQuad(), occ);
        assertOnPlane(drawn, center, combined, Direction.Axis.Z, 64.0);
        double tip = 64.0 - HALF_DIAGONAL;
        assertEquals(2 * tip * tip, totalArea(drawn, center, combined, Direction.Axis.Z), 1e-3);
    }

    @Test
    void xRotatedLoserYieldsToEarlierIdentityPlacement() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        PlacementPos center = new PlacementPos(32, 32, 32);
        Index index = new Index();
        registerQuad(index, IDENTITY, center, eastFaceQuad());
        List<BakedQuad> drawn = processQuad(index, center, tilt, eastFaceQuad(), EMPTY);
        assertOnPlane(drawn, center, tilt, Direction.Axis.X, 64.0);
        double tip = 64.0 - HALF_DIAGONAL;
        assertEquals(2 * tip * tip, totalArea(drawn, center, tilt, Direction.Axis.X), 1e-3);
    }

    @Test
    void zRotatedLoserYieldsToEarlierIdentityPlacement() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(0, 0, 45), 1.0F);
        PlacementPos center = new PlacementPos(32, 32, 32);
        Index index = new Index();
        registerQuad(index, IDENTITY, center, southFaceQuad());
        List<BakedQuad> drawn = processQuad(index, center, tilt, southFaceQuad(), EMPTY);
        assertOnPlane(drawn, center, tilt, Direction.Axis.Z, 64.0);
        double tip = 64.0 - HALF_DIAGONAL;
        assertEquals(2 * tip * tip, totalArea(drawn, center, tilt, Direction.Axis.Z), 1e-3);
    }

    @Test
    void differentTransformRotatedPairYieldsExactly() {
        // Two different yaw angles share the world top plane, so the world-polygon index arbitrates
        // them even though their transforms differ: the later face keeps its own outline outside the
        // earlier rotated square and never draws inside it.
        PlacementTransform yaw30 = new PlacementTransform(new PlacementRotation(0, 30, 0), 1.0F);
        PlacementPos center = new PlacementPos(32, 32, 32);
        Index index = new Index();
        registerQuad(index, yaw30, center, topFaceQuad());
        List<BakedQuad> drawn = processQuad(index, center, YAW_45, topFaceQuad(), EMPTY);
        assertOnPlane(drawn, center, YAW_45, Direction.Axis.Y, 64.0);
        double minX = Double.POSITIVE_INFINITY;
        for (BakedQuad quad : drawn) {
            for (double[] corner : world(quad, center, YAW_45)) {
                assertFalse(strictlyInsideTopFootprint(corner, center, yaw30),
                        "a later rotated face drew inside an earlier different-transform footprint");
                minX = Math.min(minX, corner[0]);
            }
        }
        assertEquals(32.0 - HALF_DIAGONAL, minX, 1e-3, "the non-overlapping edge must stay put");
    }

    /** Whether a world point lies strictly inside a unit-scale placement's top-face footprint. */
    private static boolean strictlyInsideTopFootprint(
            double[] world, PlacementPos center, PlacementTransform transform) {
        Vector3f local = new Vector3f(
                (float) (world[0] - center.x()), (float) (world[1] - center.y()), (float) (world[2] - center.z()));
        new Quaternionf(transform.toQuaternion()).conjugate().transform(local);
        return Math.abs(local.x()) < 32 - 1e-3 && Math.abs(local.z()) < 32 - 1e-3;
    }

    @Test
    void tiltedFaceTouchingVanillaDrawsUnchanged() {
        // A tilted plane is never coplanar with an axis-aligned vanilla surface; burial inside the
        // solid is the depth buffer's job, so arbitration must not clip or drop the face.
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        Function<BlockPos, VoxelShape> support = shapeAt(new BlockPos(0, 0, 0), Shapes.block());
        BakedQuad underside = bottomFaceQuad();
        List<BakedQuad> drawn = processQuad(new Index(), new PlacementPos(32, 96, 32), tilt, underside, support);
        assertEquals(1, drawn.size());
        assertSame(underside, drawn.get(0));
    }

    @Test
    void tiltedMatchingRequiresCoplanarityAndOverlap() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        Index index = new Index();
        index.addTilted(new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(32, 32, 32), rect(0, 0, 64, 64)));
        // Same center, same transform: coplanar and overlapping.
        assertFalse(index.tiltedWinners(
                new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(32, 32, 32), rect(0, 0, 64, 64))).isEmpty());
        // Shifted a full block along the face normal: no longer coplanar.
        assertTrue(index.tiltedWinners(
                new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(32, 96, 32), rect(0, 0, 64, 64))).isEmpty());
        // Shifted far away in the plane: coplanar but no footprint overlap.
        assertTrue(index.tiltedWinners(
                new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(800, 32, 32), rect(0, 0, 64, 64))).isEmpty());
        // A different transform never matches.
        assertTrue(index.tiltedWinners(
                new TiltedFace(IDENTITY, Direction.UP, 64, new PlacementPos(32, 32, 32), rect(0, 0, 64, 64))).isEmpty());
    }

    @Test
    void tiltedShiftedCenterPartiallyOverlaps() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        Index index = new Index();
        index.addTilted(new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(32, 32, 32), rect(0, 0, 64, 64)));
        // Half-block shift along world X stays in the tilted face plane and partially overlaps.
        assertFalse(index.tiltedWinners(
                new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(64, 32, 32), rect(0, 0, 64, 64))).isEmpty());
    }

    // ------------------------------------------------------------------
    // Cross-section halo arbitration
    // ------------------------------------------------------------------

    private static Rect worldRect(BakedQuad quad, PlacementPos center) {
        double[][] world = worldCorners(center, IDENTITY, positions(quad.getVertices()));
        double minU = Double.POSITIVE_INFINITY;
        double maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY;
        double maxV = Double.NEGATIVE_INFINITY;
        for (double[] p : world) {
            minU = Math.min(minU, p[0]);
            maxU = Math.max(maxU, p[0]);
            minV = Math.min(minV, p[2]);
            maxV = Math.max(maxV, p[2]);
        }
        return rect(minU, minV, maxU, maxV);
    }

    @Test
    void haloSpanThreeBlocksBeyondSectionBounds() {
        SectionPos section = SectionPos.of(0, 0, 0);
        assertTrue(inSectionHalo(new PlacementPos(32, 32, 32), section));
        assertTrue(inSectionHalo(new PlacementPos(-160, 32, 32), section));
        assertTrue(inSectionHalo(new PlacementPos(1212, 32, 32), section));
        assertFalse(inSectionHalo(new PlacementPos(-196, 32, 32), section));
        assertFalse(inSectionHalo(new PlacementPos(1216, 32, 32), section));
    }

    @Test
    void crossSectionChainLosersYieldToEarlierNeighbors() {
        // A horizontal chain of top faces straddling the x=1024 section boundary (960,1008 in section
        // 0; 1056,1104,1152 in section 1). Processed in one total order, every later face must cut the
        // overlap with its predecessor, including the cross-section pair 1008/1056.
        int[] xs = {960, 1008, 1056, 1104, 1152};
        Index index = new Index();
        Rect prev = null;
        for (int x : xs) {
            PlacementPos center = new PlacementPos(x, 32, 32);
            List<BakedQuad> drawn = processQuad(index, center, IDENTITY, topFaceQuad(), EMPTY);
            assertFalse(drawn.isEmpty());
            if (prev != null) {
                for (BakedQuad quad : drawn) {
                    assertFalse(worldRect(quad, center).overlaps(prev));
                }
            }
            registerQuad(index, IDENTITY, center, topFaceQuad());
            prev = rect(x - 32, 0, x + 32, 64);
        }
    }

    @Test
    void crossSectionNeighborsLieInEachOthersHalo() {
        // The boundary pair must be gathered by both sections, else only one side yields.
        PlacementPos a = new PlacementPos(1008, 32, 32);
        PlacementPos b = new PlacementPos(1056, 32, 32);
        assertTrue(inSectionHalo(b, SectionPos.of(0, 0, 0)));
        assertTrue(inSectionHalo(a, SectionPos.of(1, 0, 0)));
    }

    @Test
    void halfOffsetGhostTopYieldsTheCoveredHalfToTheBakedSlab() {
        // Logged user scene: two bottom slabs half a cell apart share their top plane; the later
        // (ghost) top must draw only the uncovered half, or the coplanar textures fight per frame.
        Index index = new Index();
        PlacementPos baked = new PlacementPos(32, 32, 32);
        registerQuad(index, IDENTITY, baked, slabTopQuad());
        PlacementPos ghost = new PlacementPos(64, 32, 32);
        List<BakedQuad> drawn = processQuad(index, ghost, IDENTITY, slabTopQuad(), EMPTY);
        assertEquals(1, drawn.size());
        assertFalse(worldRect(drawn.get(0), ghost).overlaps(worldRect(slabTopQuad(), baked)));
    }

    @Test
    void duplicateCenterLaterFaceIsFullyCulled() {
        // Logged user scene: two records share one center; the later top face is entirely covered
        // by the earlier one and must draw nothing, or the identical coplanar textures fight.
        Index index = new Index();
        PlacementPos center = new PlacementPos(32, 32, 32);
        registerQuad(index, IDENTITY, center, slabTopQuad());
        assertTrue(processQuad(index, center, IDENTITY, slabTopQuad(), EMPTY).isEmpty());
    }

    @Test
    void generalPassCopyYieldsLikeTheDirectionalPass() {
        // Vanilla hands slab tops to the general (null-side) pass too; that copy must yield to the
        // recorded winner exactly like the up pass, or the loser keeps a coplanar top drawn.
        Index index = new Index();
        PlacementPos baked = new PlacementPos(32, 32, 32);
        registerQuad(index, IDENTITY, baked, slabTopQuad());
        PlacementPos ghost = new PlacementPos(64, 32, 32);
        List<BakedQuad> drawn = faceQuads(
                index, ghost, IDENTITY, Set.of(), null, List.of(slabTopQuad()), EMPTY);
        assertEquals(1, drawn.size());
        assertFalse(worldRect(drawn.get(0), ghost).overlaps(worldRect(slabTopQuad(), baked)));
        assertTrue(faceQuads(index, baked, IDENTITY, Set.of(), null, List.of(slabTopQuad()), EMPTY)
                .isEmpty());
    }

    @Test
    void generalOnlyFacesRegisterAsWinners() {
        // Runtime log: vanilla slab tops arrive ONLY through the general pass. If registration
        // skips that pass, no winner exists and both overlapping tops stay full and fight.
        Index index = new Index();
        PlacementPos baked = new PlacementPos(32, 32, 32);
        registerDrawnQuads(index, baked, IDENTITY, Set.of(), Map.of(), List.of(slabTopQuad()));
        PlacementPos later = new PlacementPos(64, 32, 32);
        List<BakedQuad> drawn = faceQuads(
                index, later, IDENTITY, Set.of(), null, List.of(slabTopQuad()), EMPTY);
        assertEquals(1, drawn.size());
        assertFalse(worldRect(drawn.get(0), later).overlaps(worldRect(slabTopQuad(), baked)));
        assertTrue(faceQuads(index, baked, IDENTITY, Set.of(), null, List.of(slabTopQuad()), EMPTY)
                .isEmpty());
    }

    @Test
    void buriedGeneralFaceDoesNotRegister() {
        Index index = new Index();
        registerDrawnQuads(index, new PlacementPos(32, 32, 32), IDENTITY, Set.of(Direction.UP),
                Map.of(), List.of(slabTopQuad()));
        BakedQuad quad = slabTopQuad();
        assertSame(quad, faceQuads(index, new PlacementPos(64, 32, 32), IDENTITY, Set.of(),
                null, List.of(quad), EMPTY).get(0));
    }

    @Test
    void transformedGeneralQuadYieldsToTiltedWinner() {
        PlacementTransform tilt = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        Index index = new Index();
        index.addTilted(new TiltedFace(tilt, Direction.UP, 64, new PlacementPos(32, 32, 32), rect(0, 0, 64, 64)));
        assertTrue(faceQuads(index, new PlacementPos(32, 32, 32), tilt, Set.of(),
                null, List.of(topFaceQuad()), EMPTY).isEmpty());
    }

    @Test
    void rotatedGeneralQuadYieldsToVanillaOnItsPlane() {
        // The general-pass copy of a rotated face obeys the same exact clipping as its directional
        // pass, so no coplanar copy survives to fight the vanilla winner.
        Function<BlockPos, VoxelShape> occ = shapeAt(new BlockPos(1, 0, 0), Shapes.block());
        PlacementPos center = new PlacementPos(32, 32, 32);
        List<BakedQuad> drawn = faceQuads(new Index(), center, YAW_45, Set.of(),
                null, List.of(topFaceQuad()), occ);
        assertOnPlane(drawn, center, YAW_45, Direction.Axis.Y, 64.0);
        double tip = HALF_DIAGONAL - 32.0;
        assertEquals(4096.0 - tip * tip, totalArea(drawn, center, YAW_45, Direction.Axis.Y), 1e-3);
    }
}

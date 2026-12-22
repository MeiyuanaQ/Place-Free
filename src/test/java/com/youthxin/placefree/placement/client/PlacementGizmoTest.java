package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Headless geometry of the GLOBAL gizmo: nearest-handle ray hits (center sphere, axis
 * capsules, plane boxes, rotation ring bands, axis-tip scale cubes), constrained drag
 * solving without start jumps (move, world-axis rotation, scale distance ratio),
 * parallel-ray stability and commit quantization on explicit fixed-point and degree grids,
 * including half-step rounding and the full-turn wrap.
 */
class PlacementGizmoTest {
    private static final Vec3 ORIGIN = Vec3.ZERO;
    private static final double EPS = 1.0E-9;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    private static void assertVec(Vec3 expected, Vec3 actual) {
        assertEquals(expected.x, actual.x, EPS);
        assertEquals(expected.y, actual.y, EPS);
        assertEquals(expected.z, actual.z, EPS);
    }

    @Test
    void centerSphereWinsTheNearestHitAlongTheAxisRay() {
        Optional<PlacementGizmo.Hit> hit =
                PlacementGizmo.hit(new Vec3(-2, 0, 0), new Vec3(1, 0, 0), ORIGIN, 1.0F);
        assertTrue(hit.isPresent());
        assertEquals(PlacementGizmo.Handle.CENTER, hit.get().handle());
        assertVec(new Vec3(-0.12, 0, 0), hit.get().point());
        assertEquals(hit.get().point().subtract(new Vec3(-2, 0, 0)).lengthSqr(),
                hit.get().distanceSquared(), EPS);
    }

    @Test
    void axisAndScaleTipsKeepAxiomProportions() {
        assertEquals(1.5, PlacementGizmo.AXIS_LENGTH, EPS);
        assertEquals(PlacementGizmo.AXIS_LENGTH / 5.0, PlacementGizmo.CONE_LENGTH, EPS);
        assertTrue(2.0 * PlacementGizmo.AXIS_LENGTH > 2.0 * PlacementGizmo.RING_RADIUS,
                "the bidirectional rod must extend beyond both sides of the ring");
        assertEquals(1.4 * PlacementGizmo.AXIS_LENGTH, PlacementGizmo.SCALE_TIP_OFFSET, EPS,
                "Axiom places scale at axis + cone + axis/5");
        assertTrue(PlacementGizmo.SCALE_TIP_OFFSET - PlacementGizmo.SCALE_TIP_HIT_HALF
                        > PlacementGizmo.AXIS_LENGTH + PlacementGizmo.CONE_LENGTH,
                "scale hit boxes must not overlap the arrow tips");
    }

    @Test
    void axisRodHitsBeyondTheCenterSphere() {
        Optional<PlacementGizmo.Hit> hit =
                PlacementGizmo.hit(new Vec3(0.5, -2, 0.10), new Vec3(0, 1, 0), ORIGIN, 1.0F);
        assertTrue(hit.isPresent());
        assertEquals(PlacementGizmo.Handle.AXIS_X, hit.get().handle());
        assertVec(new Vec3(0.5, 0, 0.10), hit.get().point());
    }

    @Test
    void negativeAxisRodsHitBeyondTheRing() {
        Optional<PlacementGizmo.Hit> x =
                PlacementGizmo.hit(new Vec3(-1.4, -2, 0), new Vec3(0, 1, 0), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.AXIS_X, x.orElseThrow().handle());
        assertVec(new Vec3(-1.4, -0.10, 0), x.orElseThrow().point());

        Optional<PlacementGizmo.Hit> y =
                PlacementGizmo.hit(new Vec3(-2, -1.4, 0), new Vec3(1, 0, 0), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.AXIS_Y, y.orElseThrow().handle());
        assertVec(new Vec3(-0.10, -1.4, 0), y.orElseThrow().point());

        Optional<PlacementGizmo.Hit> z =
                PlacementGizmo.hit(new Vec3(0, -2, -1.4), new Vec3(0, 1, 0), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.AXIS_Z, z.orElseThrow().handle());
        assertVec(new Vec3(0, -0.10, -1.4), z.orElseThrow().point());
    }

    @Test
    void axisCapsuleCoversFarRodAndCameraFacingCone() {
        Optional<PlacementGizmo.Hit> farRod = PlacementGizmo.hit(
                new Vec3(-1, -6, 0), new Vec3(1, 3, 0).normalize(), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.AXIS_X, farRod.orElseThrow().handle());
        assertVec(new Vec3(2.9 / 3.0, -0.10, 0), farRod.orElseThrow().point());

        Optional<PlacementGizmo.Hit> cone =
                PlacementGizmo.hit(new Vec3(1.7, -2, 0), new Vec3(0, 1, 0), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.AXIS_X, cone.orElseThrow().handle());
        assertVec(new Vec3(1.7, -0.10, 0), cone.orElseThrow().point());
    }

    @Test
    void lineWidthScalesWithPhysicalWindowWidth() {
        assertEquals(6.0F, PlacementGizmoRenderer.lineWidth(1920));
        assertEquals(12.0F, PlacementGizmoRenderer.lineWidth(3840));
        assertEquals(6.0F, PlacementGizmoRenderer.lineWidth(1280), "low resolutions keep the 6px minimum");
    }

    @Test
    void planeQuadHitsOnItsMissingAxisPlane() {
        Optional<PlacementGizmo.Hit> hit =
                PlacementGizmo.hit(new Vec3(0.5, 0.5, -2), new Vec3(0, 0, 1), ORIGIN, 1.0F);
        assertTrue(hit.isPresent());
        assertEquals(PlacementGizmo.Handle.PLANE_XY, hit.get().handle());
        assertVec(new Vec3(0.5, 0.5, -0.065), hit.get().point());
    }

    @Test
    void negativeCameraQuadrantMovesAxisPlaneAndScaleHitsTogether() {
        assertEquals(new PlacementGizmo.Quadrant(-1, 1, -1),
                PlacementGizmo.quadrant(new Vec3(-2, 3, -4), ORIGIN));

        Optional<PlacementGizmo.Hit> axis = PlacementGizmo.hit(
                new Vec3(-0.5, -2, 0.10), new Vec3(0, 1, 0), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.AXIS_X, axis.orElseThrow().handle());
        assertVec(new Vec3(-0.5, 0, 0.10), axis.orElseThrow().point());

        Optional<PlacementGizmo.Hit> plane = PlacementGizmo.hit(
                new Vec3(-0.5, -0.5, 2), new Vec3(0, 0, -1), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.PLANE_XY, plane.orElseThrow().handle());
        assertVec(new Vec3(-0.5, -0.5, 0.065), plane.orElseThrow().point());

        Optional<PlacementGizmo.Hit> scale = PlacementGizmo.hit(
                new Vec3(-3, 0, 1), new Vec3(0.9, 0, -1).normalize(), ORIGIN, 1.0F);
        assertEquals(PlacementGizmo.Handle.SCALE_X, scale.orElseThrow().handle());
        assertVec(new Vec3(-2.217, 0, 0.13), scale.orElseThrow().point());
    }

    @Test
    void missAndBackwardRaysReturnEmpty() {
        assertTrue(PlacementGizmo.hit(new Vec3(5, 5, 5), new Vec3(1, 0, 0), ORIGIN, 1.0F).isEmpty());
        assertTrue(PlacementGizmo.hit(new Vec3(3, 0, 0), new Vec3(1, 0, 0), ORIGIN, 1.0F).isEmpty(),
                "handles behind the eye never hit");
    }

    @Test
    void geometryFollowsCenterAndScale() {
        Optional<PlacementGizmo.Hit> translated = PlacementGizmo.hit(
                new Vec3(10, 20, 28), new Vec3(0, 0, 1), new Vec3(10, 20, 30), 1.0F);
        assertEquals(PlacementGizmo.Handle.CENTER, translated.orElseThrow().handle());
        assertVec(new Vec3(10, 20, 29.88), translated.orElseThrow().point());
        Optional<PlacementGizmo.Hit> scaled =
                PlacementGizmo.hit(new Vec3(-4, 0, 0), new Vec3(1, 0, 0), ORIGIN, 2.0F);
        assertVec(new Vec3(-0.24, 0, 0), scaled.orElseThrow().point());
    }

    @Test
    void axisDragMovesOnlyAlongItsAxisWithoutStartJump() {
        Vec3 eye = new Vec3(0.5, -2, 0);
        Vec3 dir = new Vec3(0, 1, 0);
        Vec3 anchor = PlacementGizmo.dragCenter(PlacementGizmo.Handle.AXIS_X, eye, dir, ORIGIN, ORIGIN);
        assertVec(new Vec3(0.5, 0, 0), anchor);
        assertVec(ORIGIN, PlacementGizmo.dragCenter(PlacementGizmo.Handle.AXIS_X, eye, dir, ORIGIN, anchor));
        assertVec(new Vec3(1, 0, 0), PlacementGizmo.dragCenter(
                PlacementGizmo.Handle.AXIS_X, new Vec3(1.5, -2, 0), dir, ORIGIN, anchor));
    }

    @Test
    void planeDragKeepsTheMissingAxisFixed() {
        Vec3 dir = new Vec3(0, 0, 1);
        Vec3 eye = new Vec3(0.5, 0.5, -2);
        Vec3 anchor = PlacementGizmo.dragCenter(PlacementGizmo.Handle.PLANE_XY, eye, dir, ORIGIN, ORIGIN);
        assertVec(new Vec3(0.5, 0.5, 0), anchor);
        assertVec(new Vec3(1, 2, 0), PlacementGizmo.dragCenter(
                PlacementGizmo.Handle.PLANE_XY, new Vec3(1.5, 2.5, -2), dir, ORIGIN, anchor));
    }

    @Test
    void centerDragRidesTheViewNormalPlane() {
        Vec3 dir = new Vec3(0, 0, 1);
        Vec3 eye = new Vec3(0, 0, -2);
        Vec3 anchor = PlacementGizmo.dragCenter(PlacementGizmo.Handle.CENTER, eye, dir, ORIGIN, ORIGIN);
        assertVec(ORIGIN, anchor);
        assertVec(new Vec3(1, 1, 0), PlacementGizmo.dragCenter(
                PlacementGizmo.Handle.CENTER, new Vec3(1, 1, -2), dir, ORIGIN, anchor));
    }

    @Test
    void parallelRaysKeepTheStartCenter() {
        Vec3 start = new Vec3(2, 3, 4);
        assertVec(start, PlacementGizmo.dragCenter(
                PlacementGizmo.Handle.AXIS_X, new Vec3(0.5, -2, 0), new Vec3(1, 0, 0), start, start));
        assertVec(start, PlacementGizmo.dragCenter(
                PlacementGizmo.Handle.PLANE_XY, new Vec3(0.5, 0.5, -2), new Vec3(1, 0, 0), start, start));
    }

    @Test
    void quantizeSnapsToExplicitFixedPointSteps() {
        assertEquals(new PlacementPos(3, 5, -7),
                PlacementGizmo.quantize(new Vec3(3.0 / 64, 5.0 / 64, -7.0 / 64), 1));
        assertEquals(new PlacementPos(1, 0, 0),
                PlacementGizmo.quantize(new Vec3(0.5 / 64, 0, 0), 1), "Math.round half-up boundary");
        assertEquals(new PlacementPos(0, 0, 0),
                PlacementGizmo.quantize(new Vec3(-0.5 / 64, 0, 0), 1), "Math.round rounds -0.5 to zero");
        assertEquals(new PlacementPos(-1, 0, 0),
                PlacementGizmo.quantize(new Vec3(-1.5 / 64, 0, 0), 1),
                "Math.round rounds -1.5 toward zero, not away from it");
        assertEquals(new PlacementPos(4, 8, -4),
                PlacementGizmo.quantize(new Vec3(2.0 / 64, 6.0 / 64, -6.0 / 64), 4),
                "the normal grid has four fixed-point units per cell");
    }

    @Test
    void quantizeSnapsToWholeBlocks() {
        assertEquals(new PlacementPos(64, -64, 64),
                PlacementGizmo.quantize(new Vec3(0.51, -0.51, 1.49), PlacementPos.UNITS_PER_BLOCK));
        assertEquals(new PlacementPos(0, 0, 0),
                PlacementGizmo.quantize(new Vec3(0.49, -0.49, 0.49), PlacementPos.UNITS_PER_BLOCK));
    }

    @Test
    void ringBandHitsAndTheHoleMisses() {
        Optional<PlacementGizmo.Hit> hit =
                PlacementGizmo.hit(new Vec3(0.9, 0.9, -3), new Vec3(0, 0, 1), ORIGIN, 1.0F);
        assertTrue(hit.isPresent());
        assertEquals(PlacementGizmo.Handle.RING_Z, hit.get().handle(),
                "a +Z ray is parallel to the X/Y ring planes; only the Z ring hits");
        assertVec(new Vec3(0.9, 0.9, 0), hit.get().point());
        assertTrue(PlacementGizmo.hit(new Vec3(0.9, 0.3, -3), new Vec3(0, 0, 1), ORIGIN, 1.0F).isEmpty(),
                "a ray through the ring hole hits nothing");
    }

    @Test
    void ringDrawsCompleteCircleWithDimBackAndSplitTransitions() {
        Vec3 targetMinusCamera = new Vec3(0, 0, -1);
        for (boolean highlighted : new boolean[] {false, true}) {
            List<double[]> positions = new ArrayList<>();
            List<float[]> colors = new ArrayList<>();
            PlacementGizmoRenderer.drawRing(
                    new PoseStack(), recordingVertexConsumer(positions, colors), 0, 1.0,
                    targetMinusCamera, 0.2F, 0.4F, 0.6F, highlighted);

            assertEquals(66, positions.size() / 2,
                    "64 ring segments plus two shading transitions remain fully connected");
            assertEquals(positions.size(), colors.size());
            int frontSegments = 0;
            int backSegments = 0;
            for (int start = 0; start < positions.size(); start += 2) {
                double[] startPoint = positions.get(start);
                double[] endPoint = positions.get(start + 1);
                double startDistance = PlacementGizmo.ringPlaneDistance(
                        0, startPoint[0], startPoint[1], startPoint[2], targetMinusCamera);
                double endDistance = PlacementGizmo.ringPlaneDistance(
                        0, endPoint[0], endPoint[1], endPoint[2], targetMinusCamera);
                boolean front = PlacementGizmo.frontRingPoint((startDistance + endDistance) * 0.5);
                assertTrue(PlacementGizmo.frontRingPoint(startDistance) == front
                                || Math.abs(startDistance - PlacementGizmo.RING_CLIP_OFFSET) <= 1.0E-6,
                        "only a float-rounded transition endpoint may cross the shading plane");
                assertTrue(PlacementGizmo.frontRingPoint(endDistance) == front
                                || Math.abs(endDistance - PlacementGizmo.RING_CLIP_OFFSET) <= 1.0E-6,
                        "a segment cannot blend front and back shading");
                float brightness = front ? 1.0F : 0.45F;
                float[] expected = {
                    (highlighted ? 0.2F * 0.5F + 0.5F : 0.2F) * brightness,
                    (highlighted ? 0.4F * 0.5F + 0.5F : 0.4F) * brightness,
                    (highlighted ? 0.6F * 0.5F + 0.5F : 0.6F) * brightness,
                    highlighted ? 1.0F : 0.85F
                };
                for (int vertex = start; vertex <= start + 1; vertex++) {
                    for (int channel = 0; channel < 4; channel++) {
                        assertEquals(expected[channel], colors.get(vertex)[channel], 1.0E-6F,
                                "RGB darkens by 0.45 on the back while alpha stays fixed");
                    }
                }
                double dx = endPoint[0] - startPoint[0];
                double dy = endPoint[1] - startPoint[1];
                double dz = endPoint[2] - startPoint[2];
                assertTrue(dx * dx + dy * dy + dz * dz > 0.0,
                        "shading transitions cannot emit zero-length lines");
                if (start > 0) {
                    double[] previousEnd = positions.get(start - 1);
                    for (int axis = 0; axis < 3; axis++) {
                        assertEquals(previousEnd[axis], startPoint[axis], EPS,
                                "adjacent segments share their exact transition endpoint");
                    }
                }
                if (front) {
                    frontSegments++;
                } else {
                    backSegments++;
                }
            }
            assertTrue(frontSegments > 0);
            assertTrue(backSegments > 0);
            double[] first = positions.getFirst();
            double[] last = positions.getLast();
            for (int axis = 0; axis < 3; axis++) {
                assertEquals(first[axis], last[axis], EPS, "the ring closes after a full turn");
            }
        }
    }

    private static VertexConsumer recordingVertexConsumer(
            List<double[]> positions, List<float[]> colors) {
        return (VertexConsumer) Proxy.newProxyInstance(
                VertexConsumer.class.getClassLoader(), new Class<?>[] {VertexConsumer.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("addVertex") && args != null && args.length == 4
                            && args[0] instanceof PoseStack.Pose) {
                        positions.add(new double[] {
                            ((Number) args[1]).doubleValue(),
                            ((Number) args[2]).doubleValue(),
                            ((Number) args[3]).doubleValue()
                        });
                    } else if (method.getName().equals("setColor") && args != null && args.length == 4) {
                        colors.add(new float[] {
                            ((Number) args[0]).floatValue(),
                            ((Number) args[1]).floatValue(),
                            ((Number) args[2]).floatValue(),
                            ((Number) args[3]).floatValue()
                        });
                    }
                    return method.getReturnType().isInstance(proxy) ? proxy : null;
                });
    }

    @Test
    void scaleTipBeatsTheAxisCapFromBeyond() {
        Optional<PlacementGizmo.Hit> hit = PlacementGizmo.hit(
                new Vec3(3, 0, 1), new Vec3(-0.9, 0, -1).normalize(), ORIGIN, 1.0F);
        assertTrue(hit.isPresent());
        assertEquals(PlacementGizmo.Handle.SCALE_X, hit.get().handle());
        assertVec(new Vec3(2.217, 0, 0.13), hit.get().point());
    }

    @Test
    void ringAngleMeasuresRightHandedAndParallelRaysAreNaN() {
        assertEquals(Math.PI / 4, PlacementGizmo.ringAngle(
                PlacementGizmo.Handle.RING_Z, new Vec3(1, 1, -2), new Vec3(0, 0, 1), ORIGIN), EPS);
        assertEquals(Math.PI / 2, PlacementGizmo.ringAngle(
                PlacementGizmo.Handle.RING_Y, new Vec3(1, -2, 0), new Vec3(0, 1, 0), ORIGIN), EPS);
        assertTrue(Double.isNaN(PlacementGizmo.ringAngle(
                PlacementGizmo.Handle.RING_Z, new Vec3(1, 1, -2), new Vec3(1, 0, 0), ORIGIN)));
    }

    @Test
    void ringDragRotatesAboutTheWorldAxisWithoutStartJump() {
        Quaternionf identity = new Quaternionf();
        Vec3 dir = new Vec3(0, 0, 1);
        Vec3 eye = new Vec3(0, 1, -2);
        double anchor = PlacementGizmo.ringAngle(PlacementGizmo.Handle.RING_Z, eye, dir, ORIGIN);
        Quaternionf unchanged = PlacementGizmo.dragRotation(
                PlacementGizmo.Handle.RING_Z, eye, dir, ORIGIN, identity, anchor);
        assertEquals(0.0F, unchanged.x(), 1.0E-6F);
        assertEquals(0.0F, unchanged.y(), 1.0E-6F);
        assertEquals(0.0F, unchanged.z(), 1.0E-6F);
        assertEquals(1.0F, unchanged.w(), 1.0E-6F);
        Quaternionf quarter = PlacementGizmo.dragRotation(
                PlacementGizmo.Handle.RING_Z, eye, dir, ORIGIN, identity, 0.0);
        PlacementRotation euler = PlacementRotation.fromQuaternion(quarter);
        assertEquals(0.0F, euler.x(), 1.0E-4F);
        assertEquals(0.0F, euler.y(), 1.0E-4F);
        assertEquals(90.0F, euler.z(), 1.0E-4F);
        Quaternionf parallel = PlacementGizmo.dragRotation(
                PlacementGizmo.Handle.RING_Z, new Vec3(1, 1, -2), new Vec3(1, 0, 0),
                ORIGIN, quarter, 0.0);
        assertEquals(quarter.x(), parallel.x(), EPS);
        assertEquals(quarter.w(), parallel.w(), EPS);
    }

    @Test
    void quantizeRotationSupportsGestureAndStorageGrids() {
        assertEquals(new PlacementRotation(8.0F, 352.0F, 353.0F),
                PlacementGizmo.quantizeRotation(new PlacementRotation(7.6F, -8.0F, 352.6F), 1.0F));
        assertEquals(new PlacementRotation(7.5F, 352.5F, 352.5F),
                PlacementGizmo.quantizeRotation(
                        new PlacementRotation(7.6F, -8.0F, 352.6F),
                        PlacementRotation.NORMAL_STEP_DEGREES));
        assertEquals(new PlacementRotation(7.5F, 352.0F, 352.5F),
                PlacementGizmo.quantizeRotation(
                        new PlacementRotation(7.6F, -8.0F, 352.6F),
                        PlacementRotation.STORAGE_STEP_DEGREES));
        assertEquals(new PlacementRotation(1.0F, 0.0F, 0.0F),
                PlacementGizmo.quantizeRotation(new PlacementRotation(0.5F, -0.5F, 359.5F), 1.0F),
                "half degrees round up; the negative half and the full turn wrap to zero");
        assertEquals(new PlacementRotation(0.0F, 0.0F, 0.0F),
                PlacementGizmo.quantizeRotation(new PlacementRotation(359.6F, 0.0F, 0.0F), 1.0F),
                "a near-full turn rounds back to zero");
        assertEquals(new PlacementRotation(90.0F, 90.0F, 0.0F),
                PlacementGizmo.quantizeRotation(new PlacementRotation(46.0F, 134.0F, -1.0F), 90.0F));
        assertEquals(new PlacementRotation(0.0F, 0.0F, 0.0F),
                PlacementGizmo.quantizeRotation(
                        new PlacementRotation(Float.NaN, Float.POSITIVE_INFINITY, 0.0F), 1.0F));
    }

    @Test
    void axisParameterProjectsTheRayAndParallelRaysAreNaN() {
        assertEquals(2.0, PlacementGizmo.axisParameter(
                PlacementGizmo.Handle.SCALE_X, new Vec3(2, 1, -3), new Vec3(0, 0, 1), ORIGIN), EPS);
        assertTrue(Double.isNaN(PlacementGizmo.axisParameter(
                PlacementGizmo.Handle.SCALE_X, new Vec3(2, 1, -3), new Vec3(1, 0, 0), ORIGIN)));
    }

    @Test
    void scaleDragIsTheDistanceRatioWithDegenerateGuards() {
        assertEquals(1.5, PlacementGizmo.dragScale(1.0, 2.0, 3.0), EPS);
        assertEquals(0.5, PlacementGizmo.dragScale(1.0, 2.0, 1.0), EPS);
        assertEquals(1.0, PlacementGizmo.dragScale(1.0, 2.0, Double.NaN), EPS);
        assertEquals(1.0, PlacementGizmo.dragScale(1.0, Double.NaN, 3.0), EPS,
                "a drag started parallel to the axis keeps its scale after turning away");
        assertEquals(1.0, PlacementGizmo.dragScale(1.0, 0.0, 3.0), EPS);
    }
}

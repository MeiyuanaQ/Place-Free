package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * Pure math for the GLOBAL selection gizmo: ray hit testing against the center sphere, the
 * three world-axis move handles, the three plane handles, the three rotation rings and the
 * three axis-tip scale handles, constrained drag solving (move, world-axis rotation, uniform
 * scale distance ratio), and the commit quantization (1/64-block center, 1°/90° rotation
 * grid, whole-block sprint center). No Minecraft runtime state; every direction handed in
 * must be unit length.
 *
 * <p>Geometry, all proportional to the caller-supplied fixed world {@code scale}: axes are
 * capsules of radius {@link #AXIS_RADIUS} reaching from the negative {@link #AXIS_LENGTH} rod
 * end to the camera-facing arrow tip at {@link #AXIS_LENGTH}+{@link #CONE_LENGTH}; plane handles
 * are flat boxes spanning {@link #PLANE_INNER}..{@link #PLANE_OUTER}
 * on their two camera-facing in-plane axes, centered on the missing axis
 * ({@link #PLANE_OFFSET}=0) with half-thickness {@link #PLANE_HALF_THICKNESS}; the center is a
 * sphere of radius {@link #CENTER_RADIUS};
 * rotation rings are radial bands of radius {@link #RING_RADIUS} and half-width
 * {@link #RING_TUBE} in the plane perpendicular to their axis; scale handles are cubes of
 * half-size {@link #SCALE_TIP_HIT_HALF} centered at {@link #SCALE_TIP_OFFSET} along each axis.
 */
public final class PlacementGizmo {
    /** Axis line length from the center in each direction, times scale. */
    public static final double AXIS_LENGTH = 1.5;
    /** Wire cone length beyond the axis line: one fifth of the axis, as in Axiom. */
    public static final double CONE_LENGTH = AXIS_LENGTH / 5.0;
    /** Wire cone base radius, times scale. */
    public static final double CONE_RADIUS = 0.067;
    /** Axis hit capsule radius, times scale; negative rod to camera-facing cone tip. */
    public static final double AXIS_RADIUS = 0.10;
    /** Center hit sphere radius, times scale. */
    public static final double CENTER_RADIUS = 0.12;
    /** Center drawn cube half-size, times scale. */
    public static final double CENTER_CUBE_HALF = 0.075;
    /** Plane handle offset along its positive missing axis, times scale (Axiom: centered). */
    public static final double PLANE_OFFSET = 0.0;
    /** Plane handle inner edge on each in-plane axis, times scale. */
    public static final double PLANE_INNER = 0.42;
    /** Plane handle outer edge on each in-plane axis, times scale. */
    public static final double PLANE_OUTER = 0.64;
    /** Plane handle half-thickness along the missing axis, times scale. */
    public static final double PLANE_HALF_THICKNESS = 0.065;
    /** Rotation ring radius in its plane, times scale. */
    public static final double RING_RADIUS = 1.25;
    /** Rotation ring radial half-width, times scale. */
    public static final double RING_TUBE = 0.09;
    /** Scale handle center: axis + cone + axis/5, normalized to 1.4 axis lengths. */
    public static final double SCALE_TIP_OFFSET = 1.4 * AXIS_LENGTH;
    /** Scale handle drawn cube half-size, times scale. */
    public static final double SCALE_TIP_HALF = 0.075;
    /** Scale handle hit box half-size, times scale. */
    public static final double SCALE_TIP_HIT_HALF = 0.13;

    private static final double NO_HIT = -1.0;
    private static final double PARALLEL_EPS = 1.0E-9;

    private PlacementGizmo() {}

    /** The GLOBAL gizmo handles: move (center/axis/plane), rotation rings and axis-tip scale. */
    public enum Handle {
        CENTER,
        AXIS_X,
        AXIS_Y,
        AXIS_Z,
        PLANE_XY,
        PLANE_YZ,
        PLANE_ZX,
        RING_X,
        RING_Y,
        RING_Z,
        SCALE_X,
        SCALE_Y,
        SCALE_Z
    }

    /** A ray hit: the handle, the squared eye-to-point distance and the world surface point. */
    public record Hit(Handle handle, double distanceSquared, Vec3 point) {}

    /** Signed world-axis directions facing the camera, shared by hit testing and rendering. */
    record Quadrant(int x, int y, int z) {}

    /** Camera-facing handle placement and half-ring orientation captured together. */
    record ViewLayout(Quadrant quadrant, Vec3 targetMinusCamera) {}

    /** Axiom GLOBAL axes face the camera's octant; equality chooses the negative direction. */
    static Quadrant quadrant(Vec3 eye, Vec3 center) {
        return new Quadrant(
                eye.x > center.x ? 1 : -1,
                eye.y > center.y ? 1 : -1,
                eye.z > center.z ? 1 : -1);
    }

    /** Compute one consistent camera layout for hit testing and rendering. */
    static ViewLayout viewLayout(Vec3 cameraPos, Vec3 center) {
        Vec3 targetMinusCamera = center.subtract(cameraPos).normalize();
        targetMinusCamera = new Vec3(
                Math.round(targetMinusCamera.x * 100.0) / 100.0,
                Math.round(targetMinusCamera.y * 100.0) / 100.0,
                Math.round(targetMinusCamera.z * 100.0) / 100.0).normalize();
        return new ViewLayout(quadrant(cameraPos, center), targetMinusCamera);
    }

    /** Plane offset in Axiom's camera-half test; visible points lie strictly below it. */
    static final double RING_CLIP_OFFSET = 0.05;

    /** Dot product of an axis-plane point with the normalized target-minus-camera vector. */
    static double ringPlaneDistance(
            int axis, double along, double u, double v, Vec3 targetMinusCamera) {
        return switch (axis) {
            case 0 -> along * targetMinusCamera.x + u * targetMinusCamera.y + v * targetMinusCamera.z;
            case 1 -> along * targetMinusCamera.y + u * targetMinusCamera.z + v * targetMinusCamera.x;
            default -> along * targetMinusCamera.z + u * targetMinusCamera.x + v * targetMinusCamera.y;
        };
    }

    static boolean frontRingPoint(double planeDistance) {
        return planeDistance < RING_CLIP_OFFSET;
    }

    /** Interpolation from the first endpoint to the camera-plane crossing on a visible crossing. */
    static double ringClipFactor(double startDistance, double endDistance) {
        return (RING_CLIP_OFFSET - startDistance) / (endDistance - startDistance);
    }

    /**
     * Nearest handle hit by the unit-direction ray {@code eye + t*dir}, or empty. Only forward
     * hits (t &ge; 0) count. Axiom's center box takes priority, followed by the three scale
     * tips; the remaining handles use nearest distance with enum order breaking exact ties.
     */
    public static Optional<Hit> hit(Vec3 eye, Vec3 dir, Vec3 center, float scale) {
        return hit(eye, dir, center, scale, viewLayout(eye, center));
    }

    /** Hit test with an explicit camera layout, independent of the ray's eye position. */
    static Optional<Hit> hit(
            Vec3 eye, Vec3 dir, Vec3 center, float scale, ViewLayout layout) {
        double centerT = raySphere(eye, dir, center, CENTER_RADIUS * scale);
        if (centerT >= 0) {
            return Optional.of(hitAt(Handle.CENTER, centerT, eye, dir));
        }
        double s = scale;
        Quadrant quadrant = layout.quadrant();
        double axisRadius = AXIS_RADIUS * s;
        double axisStart = AXIS_LENGTH * s;
        double axisEnd = (AXIS_LENGTH + CONE_LENGTH) * s;
        double tipCenter = SCALE_TIP_OFFSET * s;
        double planeLo = PLANE_INNER * s;
        double planeHi = PLANE_OUTER * s;
        double planeNear = (PLANE_OFFSET - PLANE_HALF_THICKNESS) * s;
        double planeFar = (PLANE_OFFSET + PLANE_HALF_THICKNESS) * s;
        double xPlaneLo = Math.min(quadrant.x() * planeLo, quadrant.x() * planeHi);
        double xPlaneHi = Math.max(quadrant.x() * planeLo, quadrant.x() * planeHi);
        double yPlaneLo = Math.min(quadrant.y() * planeLo, quadrant.y() * planeHi);
        double yPlaneHi = Math.max(quadrant.y() * planeLo, quadrant.y() * planeHi);
        double zPlaneLo = Math.min(quadrant.z() * planeLo, quadrant.z() * planeHi);
        double zPlaneHi = Math.max(quadrant.z() * planeLo, quadrant.z() * planeHi);
        double ringRadius = RING_RADIUS * s;
        double ringTube = RING_TUBE * s;
        double tipHalf = SCALE_TIP_HIT_HALF * s;
        double scaleT = rayBox(
                eye,
                dir,
                center.add(quadrant.x() * tipCenter - tipHalf, -tipHalf, -tipHalf),
                center.add(quadrant.x() * tipCenter + tipHalf, tipHalf, tipHalf));
        Handle scaleHandle = Handle.SCALE_X;
        if (scaleT < 0) {
            scaleT = rayBox(
                    eye,
                    dir,
                    center.add(-tipHalf, quadrant.y() * tipCenter - tipHalf, -tipHalf),
                    center.add(tipHalf, quadrant.y() * tipCenter + tipHalf, tipHalf));
            scaleHandle = Handle.SCALE_Y;
        }
        if (scaleT < 0) {
            scaleT = rayBox(
                    eye,
                    dir,
                    center.add(-tipHalf, -tipHalf, quadrant.z() * tipCenter - tipHalf),
                    center.add(tipHalf, tipHalf, quadrant.z() * tipCenter + tipHalf));
            scaleHandle = Handle.SCALE_Z;
        }
        if (scaleT >= 0) {
            return Optional.of(hitAt(scaleHandle, scaleT, eye, dir));
        }
        Handle bestHandle = null;
        double bestT = NO_HIT;
        for (Handle handle : Handle.values()) {
            double t =
                    switch (handle) {
                        case CENTER -> raySphere(eye, dir, center, CENTER_RADIUS * s);
                        case AXIS_X -> rayCapsule(
                                eye, dir, center.add(quadrant.x() * axisEnd, 0, 0),
                                center.add(-quadrant.x() * axisStart, 0, 0), axisRadius);
                        case AXIS_Y -> rayCapsule(
                                eye, dir, center.add(0, quadrant.y() * axisEnd, 0),
                                center.add(0, -quadrant.y() * axisStart, 0), axisRadius);
                        case AXIS_Z -> rayCapsule(
                                eye, dir, center.add(0, 0, quadrant.z() * axisEnd),
                                center.add(0, 0, -quadrant.z() * axisStart), axisRadius);
                        case PLANE_XY -> rayBox(
                                eye,
                                dir,
                                center.add(xPlaneLo, yPlaneLo, planeNear),
                                center.add(xPlaneHi, yPlaneHi, planeFar));
                        case PLANE_YZ -> rayBox(
                                eye,
                                dir,
                                center.add(planeNear, yPlaneLo, zPlaneLo),
                                center.add(planeFar, yPlaneHi, zPlaneHi));
                        case PLANE_ZX -> rayBox(
                                eye,
                                dir,
                                center.add(xPlaneLo, planeNear, zPlaneLo),
                                center.add(xPlaneHi, planeFar, zPlaneHi));
                        case RING_X ->
                                rayRing(eye, dir, center, new Vec3(1, 0, 0), ringRadius, ringTube);
                        case RING_Y ->
                                rayRing(eye, dir, center, new Vec3(0, 1, 0), ringRadius, ringTube);
                        case RING_Z ->
                                rayRing(eye, dir, center, new Vec3(0, 0, 1), ringRadius, ringTube);
                        case SCALE_X, SCALE_Y, SCALE_Z -> NO_HIT;
                    };
            if (t >= 0 && (bestT < 0 || t < bestT)) {
                bestT = t;
                bestHandle = handle;
            }
        }
        if (bestHandle == null) {
            return Optional.empty();
        }
        return Optional.of(hitAt(bestHandle, bestT, eye, dir));
    }

    private static Hit hitAt(Handle handle, double rayT, Vec3 eye, Vec3 dir) {
        Vec3 point = eye.add(dir.scale(rayT));
        return new Hit(handle, point.subtract(eye).lengthSqr(), point);
    }

    /**
     * Free double-precision center while dragging {@code handle}: the ray's constrained point
     * (axis = closest point on the axis line through {@code startCenter}, plane = ray-plane
     * intersection, CENTER = ray intersection with the view-normal plane through
     * {@code startCenter}) minus the drag-start {@code anchor} on the same constraint, applied
     * to {@code startCenter}. Parallel or non-intersecting rays keep {@code startCenter}.
     */
    public static Vec3 dragCenter(
            Handle handle, Vec3 eye, Vec3 dir, Vec3 startCenter, Vec3 anchor) {
        Vec3 point =
                switch (handle) {
                    case AXIS_X -> axisPoint(eye, dir, startCenter, new Vec3(1, 0, 0));
                    case AXIS_Y -> axisPoint(eye, dir, startCenter, new Vec3(0, 1, 0));
                    case AXIS_Z -> axisPoint(eye, dir, startCenter, new Vec3(0, 0, 1));
                    case PLANE_XY -> planePoint(eye, dir, startCenter, new Vec3(0, 0, 1));
                    case PLANE_YZ -> planePoint(eye, dir, startCenter, new Vec3(1, 0, 0));
                    case PLANE_ZX -> planePoint(eye, dir, startCenter, new Vec3(0, 1, 0));
                    case CENTER -> planePoint(eye, dir, startCenter, dir);
                    // Ring/scale handles constrain rotation/scale, not the center.
                    default -> null;
                };
        if (point == null) {
            return startCenter;
        }
        return startCenter.add(point.subtract(anchor));
    }

    /** Snaps each component to the 1/64-block grid ({@code Math.round(v*UNITS_PER_BLOCK)}). */
    public static PlacementPos quantize(Vec3 center) {
        return new PlacementPos(
                (int) Math.round(center.x * PlacementPos.UNITS_PER_BLOCK),
                (int) Math.round(center.y * PlacementPos.UNITS_PER_BLOCK),
                (int) Math.round(center.z * PlacementPos.UNITS_PER_BLOCK));
    }

    /** Snaps each component to whole blocks (the sprint move grid). */
    public static PlacementPos quantizeBlocks(Vec3 center) {
        return new PlacementPos(
                (int) Math.round(center.x) * PlacementPos.UNITS_PER_BLOCK,
                (int) Math.round(center.y) * PlacementPos.UNITS_PER_BLOCK,
                (int) Math.round(center.z) * PlacementPos.UNITS_PER_BLOCK);
    }

    /**
     * The ring-plane angle (radians) of the ray's forward intersection, measured right-handed
     * about the ring's world axis (RING_X from +Y toward +Z, RING_Y from +Z toward +X, RING_Z
     * from +X toward +Y). NaN when the ray is parallel to the ring plane or hits it behind the eye.
     */
    public static double ringAngle(Handle ring, Vec3 eye, Vec3 dir, Vec3 center) {
        Vec3 point = planePoint(eye, dir, center, ringAxis(ring));
        if (point == null) {
            return Double.NaN;
        }
        Vec3 rel = point.subtract(center);
        return switch (ring) {
            case RING_X -> Math.atan2(rel.z, rel.y);
            case RING_Y -> Math.atan2(rel.x, rel.z);
            case RING_Z -> Math.atan2(rel.y, rel.x);
            default -> Double.NaN;
        };
    }

    /**
     * Free rotation while dragging a ring: the start orientation left-multiplied by the
     * world-axis rotation from {@code anchorAngle} to the ray's current ring angle — GLOBAL
     * semantics, the ring axis stays a world axis regardless of the placement's orientation.
     * A parallel ray (NaN angle) keeps the start orientation, so the drag never jumps.
     */
    public static Quaternionf dragRotation(
            Handle ring, Vec3 eye, Vec3 dir, Vec3 center, Quaternionf start, double anchorAngle) {
        double angle = ringAngle(ring, eye, dir, center);
        if (Double.isNaN(angle) || Double.isNaN(anchorAngle)) {
            return new Quaternionf(start);
        }
        Vec3 axis = ringAxis(ring);
        return new Quaternionf()
                .rotationAxis(
                        (float) (angle - anchorAngle),
                        (float) axis.x, (float) axis.y, (float) axis.z)
                .mul(start);
    }

    /**
     * Snaps every Euler component to the degree grid, mirroring the server's
     * {@code PlacementService.sanitizeAngle}: wrap to [0, 360), round to the nearest step,
     * a full turn becomes 0. The client prediction and the server answer share this grid.
     */
    public static PlacementRotation quantizeRotation(PlacementRotation free, float stepDegrees) {
        return new PlacementRotation(
                snapAngle(free.x(), stepDegrees),
                snapAngle(free.y(), stepDegrees),
                snapAngle(free.z(), stepDegrees));
    }

    /**
     * Signed parameter of the ray's closest point on the scale handle's axis line through
     * {@code center}, in world blocks along +X/+Y/+Z. NaN when the ray is parallel to the axis.
     */
    public static double axisParameter(Handle tip, Vec3 eye, Vec3 dir, Vec3 center) {
        return axisParameter(eye, dir, center, ringAxis(tip));
    }

    /**
     * Free uniform scale from the axis-distance ratio: dragging the tip farther from the
     * center grows the scale proportionally. A parallel ray or a degenerate anchor keeps the
     * start scale; range clamping belongs to the caller (the form's min/max).
     */
    public static double dragScale(double startScale, double anchorParam, double param) {
        if (Double.isNaN(param) || Double.isNaN(anchorParam) || Math.abs(anchorParam) < PARALLEL_EPS) {
            return startScale;
        }
        return startScale * param / anchorParam;
    }

    private static Vec3 ringAxis(Handle handle) {
        return switch (handle) {
            case RING_X, SCALE_X -> new Vec3(1, 0, 0);
            case RING_Y, SCALE_Y -> new Vec3(0, 1, 0);
            default -> new Vec3(0, 0, 1);
        };
    }

    private static float snapAngle(float degrees, float stepDegrees) {
        if (!Float.isFinite(degrees)) {
            return 0.0F;
        }
        double normalized = degrees % 360.0;
        if (normalized < 0.0) {
            normalized += 360.0;
        }
        long steps = Math.round(normalized / stepDegrees);
        return steps >= 360.0 / stepDegrees ? 0.0F : steps * stepDegrees;
    }

    /** Forward ray parameter on the ring's radial band, or NO_HIT. dir is unit. */
    private static double rayRing(
            Vec3 eye, Vec3 dir, Vec3 center, Vec3 axis, double radius, double tube) {
        Vec3 point = planePoint(eye, dir, center, axis);
        if (point == null) {
            return NO_HIT;
        }
        double radial = point.subtract(center).length();
        if (Math.abs(radial - radius) > tube) {
            return NO_HIT;
        }
        return point.subtract(eye).dot(dir);
    }

    /** Closest point on the axis line through startCenter to the ray; null when parallel. */
    private static @Nullable Vec3 axisPoint(Vec3 eye, Vec3 dir, Vec3 startCenter, Vec3 axis) {
        double s = axisParameter(eye, dir, startCenter, axis);
        if (Double.isNaN(s)) {
            return null;
        }
        return startCenter.add(axis.scale(s));
    }

    /** Signed closest-point parameter on the axis line; NaN when the ray is parallel. */
    private static double axisParameter(Vec3 eye, Vec3 dir, Vec3 startCenter, Vec3 axis) {
        double b = dir.dot(axis);
        double denom = 1.0 - b * b;
        if (Math.abs(denom) < PARALLEL_EPS) {
            return Double.NaN;
        }
        Vec3 w = eye.subtract(startCenter);
        double d = dir.dot(w);
        double e = axis.dot(w);
        double t = (b * e - d) / denom;
        if (t < 0) {
            // Closest ray point is the eye itself; project it onto the axis.
            return e;
        }
        return (e - b * d) / denom;
    }

    /** Forward ray intersection with the plane through startCenter; null when parallel/behind. */
    private static @Nullable Vec3 planePoint(Vec3 eye, Vec3 dir, Vec3 startCenter, Vec3 normal) {
        double denom = dir.dot(normal);
        if (Math.abs(denom) < PARALLEL_EPS) {
            return null;
        }
        double t = startCenter.subtract(eye).dot(normal) / denom;
        if (t < 0) {
            return null;
        }
        return eye.add(dir.scale(t));
    }

    /** Nearest forward ray parameter on the sphere, or NO_HIT. dir is unit. */
    private static double raySphere(Vec3 eye, Vec3 dir, Vec3 center, double radius) {
        Vec3 oc = eye.subtract(center);
        double b = oc.dot(dir);
        double c = oc.dot(oc) - radius * radius;
        double disc = b * b - c;
        if (disc < 0) {
            return NO_HIT;
        }
        double root = Math.sqrt(disc);
        double t = -b - root;
        if (t < 0) {
            t = -b + root;
        }
        return t >= 0 ? t : NO_HIT;
    }

    /**
     * Nearest forward ray parameter on the capsule (cylinder body plus end spheres) from a to b,
     * or NO_HIT. dir is unit.
     */
    private static double rayCapsule(Vec3 eye, Vec3 dir, Vec3 a, Vec3 b, double radius) {
        Vec3 axis = b.subtract(a);
        double length = axis.length();
        Vec3 u = axis.scale(1.0 / length);
        Vec3 m = eye.subtract(a);
        double md = m.dot(u);
        double dd = dir.dot(u);
        Vec3 mPerp = m.subtract(u.scale(md));
        Vec3 dPerp = dir.subtract(u.scale(dd));
        double aa = dPerp.dot(dPerp);
        double best = NO_HIT;
        if (aa > PARALLEL_EPS) {
            double bb = 2.0 * mPerp.dot(dPerp);
            double cc = mPerp.dot(mPerp) - radius * radius;
            double disc = bb * bb - 4.0 * aa * cc;
            if (disc >= 0) {
                double root = Math.sqrt(disc);
                double inv = 0.5 / aa;
                double tNear = (-bb - root) * inv;
                double sNear = md + dd * tNear;
                if (tNear >= 0 && sNear >= 0 && sNear <= length) {
                    best = tNear;
                } else {
                    double tFar = (-bb + root) * inv;
                    double sFar = md + dd * tFar;
                    if (tFar >= 0 && sFar >= 0 && sFar <= length) {
                        best = tFar;
                    }
                }
            }
        }
        double capA = raySphere(eye, dir, a, radius);
        if (capA >= 0 && (best < 0 || capA < best)) {
            best = capA;
        }
        double capB = raySphere(eye, dir, b, radius);
        if (capB >= 0 && (best < 0 || capB < best)) {
            best = capB;
        }
        return best;
    }

    /** Nearest forward ray parameter on the axis-aligned box (slab method), or NO_HIT. */
    private static double rayBox(Vec3 eye, Vec3 dir, Vec3 min, Vec3 max) {
        double tMin = Double.NEGATIVE_INFINITY;
        double tMax = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            double o = component(eye, i);
            double d = component(dir, i);
            double lo = component(min, i);
            double hi = component(max, i);
            if (d == 0) {
                if (o < lo || o > hi) {
                    return NO_HIT;
                }
                continue;
            }
            double t1 = (lo - o) / d;
            double t2 = (hi - o) / d;
            if (t1 > t2) {
                double swap = t1;
                t1 = t2;
                t2 = swap;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return NO_HIT;
            }
        }
        if (tMax < 0) {
            return NO_HIT;
        }
        return tMin >= 0 ? tMin : tMax;
    }

    private static double component(Vec3 v, int i) {
        return switch (i) {
            case 0 -> v.x;
            case 1 -> v.y;
            default -> v.z;
        };
    }
}

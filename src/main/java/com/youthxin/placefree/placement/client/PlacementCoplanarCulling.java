package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import javax.annotation.Nullable;

/**
 * Deterministic coplanar-face arbitration for chunk-baked placements (issues 33, 34, 40).
 *
 * <p>Two faces that share a plane and a normal fight over the same pixels. The winner is decided
 * once, at bake time: vanilla occlusion surfaces beat placements, and an earlier-recorded placement
 * beats a later one (snapshot order). The loser yields exactly — the winner footprints are
 * subtracted from the loser's <em>real</em> footprint polygon and only the surviving pieces are
 * drawn, each keeping its texture through proportional UV remapping. Nothing is inset, so a face
 * that touches a winner stays on its theoretical plane: the two objects' coincident faces read as
 * one surface from every angle, and the covered part is simply not drawn, so there is no step, no
 * flicker and no hole at any distance.
 *
 * <p>Every face is clipped in its own frame — the world images of the model's two tangent axes —
 * where its footprint is an axis-aligned rectangle whatever the rotation. Winners are projected
 * into that frame before subtraction:
 *
 * <ul>
 *   <li><b>World-axis-aligned normal</b>: vanilla occlusion surfaces plus the world polygons of
 *       earlier placements on either side of the plane. Contact surfaces face the other way (a
 *       support top under a DOWN face), so both directions count, mirroring what the identity
 *       outward probe pre-empties.
 *   <li><b>Tilted normal</b>: a tilted plane is never coplanar with an axis-aligned vanilla surface,
 *       so only earlier same-transform faces can win; they share the frame and match in the local
 *       model rectangle. Arbitrary coplanar OBB pairs of different transforms remain deferred.
 * </ul>
 *
 * <p>Polygon math runs in world 1/64-block coordinates on the face's frame; quad construction runs
 * in model space. The class never touches the level or {@code Minecraft}: the occluder lookup is
 * supplied by the caller and answered on the chunk-build worker.
 */
public final class PlacementCoplanarCulling {
    private static final double EPS = 1.0e-4;
    /** Pieces thinner than this (world 1/64 squared) are sub-pixel at any distance: drop them. */
    private static final double AREA_EPS = 1.0e-4;
    /** World fixed-point units per block; every world/model conversion below shares this 1/64 grid. */
    private static final int UNITS = PlacementPos.UNITS_PER_BLOCK;
    private static final int STRIDE = 8;

    private PlacementCoplanarCulling() {
    }

    // ------------------------------------------------------------------
    // Rectangle and convex-polygon algebra (face-frame coordinates)
    // ------------------------------------------------------------------

    /** An axis-aligned rectangle on the two tangent axes of a face normal. */
    record Rect(double minU, double minV, double maxU, double maxV) {
        boolean overlaps(Rect o) {
            return this.minU < o.maxU - EPS && this.maxU > o.minU + EPS
                    && this.minV < o.maxV - EPS && this.maxV > o.minV + EPS;
        }

        boolean degenerate() {
            return this.maxU <= this.minU + EPS || this.maxV <= this.minV + EPS;
        }

        Rect translate(double du, double dv) {
            return new Rect(this.minU + du, this.minV + dv, this.maxU + du, this.maxV + dv);
        }

        double area() {
            return Math.max(0, this.maxU - this.minU) * Math.max(0, this.maxV - this.minV);
        }
    }

    private static boolean sameRect(Rect a, Rect b) {
        return Math.abs(a.minU - b.minU) < EPS && Math.abs(a.minV - b.minV) < EPS
                && Math.abs(a.maxU - b.maxU) < EPS && Math.abs(a.maxV - b.maxV) < EPS;
    }

    /**
     * A convex polygon in a face's frame, vertices in cycle order. Clipping preserves the subject's
     * winding, so pieces cut from a quad's own corner cycle keep that quad's orientation.
     */
    record Poly(double[] u, double[] v) {
        static Poly ofRect(Rect r) {
            return new Poly(
                    new double[] {r.minU, r.maxU, r.maxU, r.minU},
                    new double[] {r.minV, r.minV, r.maxV, r.maxV});
        }

        int size() {
            return this.u.length;
        }

        double signedArea() {
            double sum = 0.0;
            for (int i = 0, n = size(); i < n; i++) {
                int j = (i + 1) % n;
                sum += this.u[i] * this.v[j] - this.u[j] * this.v[i];
            }
            return sum / 2.0;
        }

        boolean degenerate() {
            return size() < 3 || Math.abs(signedArea()) < AREA_EPS;
        }

        Poly ccw() {
            if (signedArea() >= 0.0) {
                return this;
            }
            int n = size();
            double[] ru = new double[n];
            double[] rv = new double[n];
            for (int i = 0; i < n; i++) {
                ru[i] = this.u[n - 1 - i];
                rv[i] = this.v[n - 1 - i];
            }
            return new Poly(ru, rv);
        }

        Rect bounds() {
            return PlacementCoplanarCulling.bounds(this.u, this.v);
        }
    }

    /** Drop consecutive duplicates so a clip that grazes an edge never emits a zero-length edge. */
    private static Poly poly(double[] u, double[] v, int count) {
        double[] ru = new double[count];
        double[] rv = new double[count];
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (n > 0 && Math.abs(u[i] - ru[n - 1]) < 1.0e-9 && Math.abs(v[i] - rv[n - 1]) < 1.0e-9) {
                continue;
            }
            ru[n] = u[i];
            rv[n] = v[i];
            n++;
        }
        while (n > 1 && Math.abs(ru[0] - ru[n - 1]) < 1.0e-9 && Math.abs(rv[0] - rv[n - 1]) < 1.0e-9) {
            n--;
        }
        return new Poly(Arrays.copyOf(ru, n), Arrays.copyOf(rv, n));
    }

    /** The part of {@code subject} with {@code nx*u + ny*v <= c}: Sutherland–Hodgman, one half-plane. */
    static Poly clip(Poly subject, double nx, double ny, double c) {
        int n = subject.size();
        if (n < 3) {
            return new Poly(new double[0], new double[0]);
        }
        double[] ou = new double[2 * n];
        double[] ov = new double[2 * n];
        int count = 0;
        double prevU = subject.u[n - 1];
        double prevV = subject.v[n - 1];
        double prevD = nx * prevU + ny * prevV - c;
        for (int i = 0; i < n; i++) {
            double curU = subject.u[i];
            double curV = subject.v[i];
            double curD = nx * curU + ny * curV - c;
            boolean prevIn = prevD <= EPS;
            boolean curIn = curD <= EPS;
            if (prevIn != curIn && Math.abs(prevD - curD) > 1.0e-12) {
                double t = Math.max(0.0, Math.min(1.0, prevD / (prevD - curD)));
                ou[count] = prevU + (curU - prevU) * t;
                ov[count] = prevV + (curV - prevV) * t;
                count++;
            }
            if (curIn) {
                ou[count] = curU;
                ov[count] = curV;
                count++;
            }
            prevU = curU;
            prevV = curV;
            prevD = curD;
        }
        return poly(ou, ov, count);
    }

    /**
     * The parts of {@code subject} outside the convex {@code clip}: one piece per clip edge, outside
     * that edge and inside every earlier one, so the pieces are disjoint and cover exactly
     * subject \ clip. For an axis-aligned subject and clip these are the four rectangle strips.
     */
    static List<Poly> subtract(Poly subject, Poly clip) {
        if (subject.degenerate()) {
            return List.of();
        }
        Poly c = clip.ccw();
        int n = c.size();
        if (n < 3 || c.degenerate()) {
            return List.of(subject);
        }
        List<Poly> out = new ArrayList<>(n);
        Poly rest = subject;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            // Left normal of a CCW edge points into the clip, so "outside" is nx*u + ny*v <= k.
            double nx = -(c.v[j] - c.v[i]);
            double ny = c.u[j] - c.u[i];
            double k = nx * c.u[i] + ny * c.v[i];
            Poly piece = clip(rest, nx, ny, k);
            if (!piece.degenerate()) {
                out.add(piece);
            }
            rest = clip(rest, -nx, -ny, -k);
            if (rest.degenerate()) {
                break;
            }
        }
        // An empty intersection means the subject never overlapped the clip, so it survives whole
        // instead of being tiled into one piece per clip edge.
        return rest.degenerate() ? List.of(subject) : out;
    }

    /** Subtract every clip from the subject, iteratively; the survivors never overlap any clip. */
    static List<Poly> subtractAll(Poly subject, List<Poly> clips) {
        List<Poly> pieces = List.of(subject);
        for (Poly clip : clips) {
            if (pieces.isEmpty()) {
                break;
            }
            if (clip.degenerate()) {
                continue;
            }
            List<Poly> next = new ArrayList<>();
            for (Poly piece : pieces) {
                next.addAll(subtract(piece, clip));
            }
            pieces = next;
        }
        return pieces;
    }

    private static Direction.Axis[] tangentAxes(Direction.Axis normal) {
        Direction.Axis[] tangent = new Direction.Axis[2];
        int i = 0;
        for (Direction.Axis axis : Direction.Axis.values()) {
            if (axis != normal) {
                tangent[i++] = axis;
            }
        }
        return tangent;
    }

    private static Rect tangentRect(double[][] corners, Direction.Axis[] tangent) {
        int ui = tangent[0].ordinal();
        int vi = tangent[1].ordinal();
        double[] us = new double[corners.length];
        double[] vs = new double[corners.length];
        for (int k = 0; k < corners.length; k++) {
            us[k] = corners[k][ui];
            vs[k] = corners[k][vi];
        }
        return bounds(us, vs);
    }

    private static Rect bounds(double[] us, double[] vs) {
        double minU = Double.POSITIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY;
        double maxU = Double.NEGATIVE_INFINITY;
        double maxV = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < us.length; k++) {
            minU = Math.min(minU, us[k]);
            maxU = Math.max(maxU, us[k]);
            minV = Math.min(minV, vs[k]);
            maxV = Math.max(maxV, vs[k]);
        }
        return new Rect(minU, minV, maxU, maxV);
    }

    /** The four world 1/64 corners of a tangent rectangle lying on {@code plane}. */
    private static double[][] rectWorldCorners(Direction normal, double plane, Rect rect) {
        Direction.Axis[] tangent = tangentAxes(normal.getAxis());
        int ai = normal.getAxis().ordinal();
        int ui = tangent[0].ordinal();
        int vi = tangent[1].ordinal();
        Poly cycle = Poly.ofRect(rect);
        double[][] world = new double[4][3];
        for (int k = 0; k < 4; k++) {
            world[k][ai] = plane;
            world[k][ui] = cycle.u()[k];
            world[k][vi] = cycle.v()[k];
        }
        return world;
    }

    // ------------------------------------------------------------------
    // World geometry
    // ------------------------------------------------------------------

    /** Model-space quad corners transformed to world 1/64 coordinates (center + R * (pos - 0.5) * scale * UNITS). */
    static double[][] worldCorners(PlacementPos center, PlacementTransform transform, float[][] pos) {
        Quaternionf rotation = transform.toQuaternion();
        float scale = transform.scale();
        double[][] world = new double[pos.length][3];
        for (int k = 0; k < pos.length; k++) {
            Vector3f local = new Vector3f(pos[k][0] - 0.5F, pos[k][1] - 0.5F, pos[k][2] - 0.5F).mul(scale);
            rotation.transform(local);
            world[k][0] = center.x() + local.x() * (double) UNITS;
            world[k][1] = center.y() + local.y() * (double) UNITS;
            world[k][2] = center.z() + local.z() * (double) UNITS;
        }
        return world;
    }

    private static double[] worldNormal(PlacementTransform transform, Direction side) {
        Vector3f normal = new Vector3f(side.getStepX(), side.getStepY(), side.getStepZ());
        transform.toQuaternion().transform(normal);
        return new double[] {normal.x(), normal.y(), normal.z()};
    }

    /** The world axis direction of a normal, or {@code null} when the face is tilted. */
    static Direction axisAlignedNormal(double[] normal) {
        int best = -1;
        double bestAbs = 0.0;
        for (int i = 0; i < 3; i++) {
            if (Math.abs(normal[i]) > bestAbs) {
                bestAbs = Math.abs(normal[i]);
                best = i;
            }
        }
        if (best < 0 || bestAbs < 1.0 - 1.0e-3) {
            return null;
        }
        for (int i = 0; i < 3; i++) {
            if (i != best && Math.abs(normal[i]) > 1.0e-3) {
                return null;
            }
        }
        Direction.AxisDirection sign = normal[best] > 0 ? Direction.AxisDirection.POSITIVE : Direction.AxisDirection.NEGATIVE;
        return Direction.fromAxisAndDirection(Direction.Axis.values()[best], sign);
    }

    private static Vector3f basis(int axis) {
        return new Vector3f(axis == 0 ? 1.0F : 0.0F, axis == 1 ? 1.0F : 0.0F, axis == 2 ? 1.0F : 0.0F);
    }

    // ------------------------------------------------------------------
    // Vertex IO (DefaultVertexFormat.BLOCK: pos 0-2, color 3, uv 4-5, light 6, normal 7)
    // ------------------------------------------------------------------

    static float[][] positions(int[] vertices) {
        float[][] pos = new float[4][3];
        for (int k = 0; k < 4; k++) {
            for (int j = 0; j < 3; j++) {
                pos[k][j] = Float.intBitsToFloat(vertices[k * STRIDE + j]);
            }
        }
        return pos;
    }

    private static float[][] uvs(int[] vertices) {
        float[][] uv = new float[4][2];
        for (int k = 0; k < 4; k++) {
            uv[k][0] = Float.intBitsToFloat(vertices[k * STRIDE + 4]);
            uv[k][1] = Float.intBitsToFloat(vertices[k * STRIDE + 5]);
        }
        return uv;
    }

    private static float[][] colorChannels(int[] vertices) {
        float[][] color = new float[4][4];
        for (int k = 0; k < 4; k++) {
            int packed = vertices[k * STRIDE + 3];
            for (int j = 0; j < 4; j++) {
                color[k][j] = (packed >>> (j * 8)) & 0xFF;
            }
        }
        return color;
    }

    private static float[][] lightChannels(int[] vertices) {
        float[][] light = new float[4][2];
        for (int k = 0; k < 4; k++) {
            int packed = vertices[k * STRIDE + 6];
            light[k][0] = packed & 0xFFFF;
            light[k][1] = (packed >>> 16) & 0xFFFF;
        }
        return light;
    }

    private static int packColor(float[] channels) {
        int packed = 0;
        for (int j = 0; j < 4; j++) {
            int c = Math.max(0, Math.min(255, Math.round(channels[j])));
            packed |= c << (j * 8);
        }
        return packed;
    }

    private static int packLight(float[] channels) {
        int a = Math.max(0, Math.min(0xFFFF, Math.round(channels[0])));
        int b = Math.max(0, Math.min(0xFFFF, Math.round(channels[1])));
        return a | (b << 16);
    }

    private static int[] packVertex(float[] pos, float[] uv, int color, int light, int normal) {
        return new int[] {
                Float.floatToRawIntBits(pos[0]), Float.floatToRawIntBits(pos[1]), Float.floatToRawIntBits(pos[2]),
                color,
                Float.floatToRawIntBits(uv[0]), Float.floatToRawIntBits(uv[1]),
                light, normal};
    }

    /** Order the four corner attributes as [00, 10, 01, 11] by their (u, v) side. */
    private static float[][] orderCorners(float[][] attr, boolean[] sideU, boolean[] sideV) {
        float[][] ordered = new float[4][];
        for (int k = 0; k < 4; k++) {
            ordered[(sideU[k] ? 1 : 0) + (sideV[k] ? 2 : 0)] = attr[k];
        }
        return ordered;
    }

    private static float[] bilerp(float[][] ordered, double s, double t) {
        float[] result = new float[ordered[0].length];
        for (int j = 0; j < result.length; j++) {
            double low = ordered[0][j] * (1 - s) + ordered[1][j] * s;
            double high = ordered[2][j] * (1 - s) + ordered[3][j] * s;
            result[j] = (float) (low * (1 - t) + high * t);
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Vanilla coplanar surfaces
    // ------------------------------------------------------------------

    /**
     * Outward surfaces of the vanilla occlusion shapes that lie exactly on {@code plane} with the
     * given {@code normal}, as world 1/64 tangent rectangles. A box contributes a surface where its
     * boundary reaches the plane and no other box of the same shape continues outward past it, so
     * internal boundaries of a multi-box shape never masquerade as a winner.
     */
    static List<Rect> vanillaWinners(
            Direction normal, double plane, Rect extent, Function<BlockPos, VoxelShape> occluderShape) {
        Direction.Axis na = normal.getAxis();
        int step = normal.getAxisDirection().getStep();
        Direction.Axis[] tangent = tangentAxes(na);
        int ai = na.ordinal();
        int ui = tangent[0].ordinal();
        int vi = tangent[1].ordinal();
        int nLo = (int) Math.floor((plane - UNITS) / UNITS);
        int nHi = (int) Math.floor(plane / UNITS);
        int uLo = (int) Math.floor(extent.minU / UNITS);
        int uHi = (int) Math.floor((extent.maxU - EPS) / UNITS);
        int vLo = (int) Math.floor(extent.minV / UNITS);
        int vHi = (int) Math.floor((extent.maxV - EPS) / UNITS);
        List<Rect> candidates = new ArrayList<>();
        List<Rect> covers = new ArrayList<>();
        int[] lo = new int[3];
        int[] hi = new int[3];
        lo[ai] = nLo;
        hi[ai] = nHi;
        lo[ui] = uLo;
        hi[ui] = uHi;
        lo[vi] = vLo;
        hi[vi] = vHi;
        for (int x = lo[0]; x <= hi[0]; x++) {
            for (int y = lo[1]; y <= hi[1]; y++) {
                for (int z = lo[2]; z <= hi[2]; z++) {
                    VoxelShape shape = occluderShape.apply(new BlockPos(x, y, z));
                    if (shape.isEmpty()) {
                        continue;
                    }
                    double ox = x * (double) UNITS;
                    double oy = y * (double) UNITS;
                    double oz = z * (double) UNITS;
                    for (AABB box : shape.toAabbs()) {
                        double[] bMin = {ox + box.minX * UNITS, oy + box.minY * UNITS, oz + box.minZ * UNITS};
                        double[] bMax = {ox + box.maxX * UNITS, oy + box.maxY * UNITS, oz + box.maxZ * UNITS};
                        Rect footprint = new Rect(bMin[ui], bMin[vi], bMax[ui], bMax[vi]);
                        boolean atPlane = step > 0
                                ? Math.abs(bMax[ai] - plane) < EPS
                                : Math.abs(bMin[ai] - plane) < EPS;
                        boolean coversOutward = step > 0
                                ? bMin[ai] <= plane + EPS && bMax[ai] > plane + EPS
                                : bMax[ai] >= plane - EPS && bMin[ai] < plane - EPS;
                        if (atPlane) {
                            candidates.add(footprint);
                        }
                        if (coversOutward) {
                            covers.add(footprint);
                        }
                    }
                }
            }
        }
        List<Poly> coverPolys = new ArrayList<>(covers.size());
        for (Rect cover : covers) {
            coverPolys.add(Poly.ofRect(cover));
        }
        List<Rect> winners = new ArrayList<>();
        for (Rect candidate : candidates) {
            for (Poly piece : subtractAll(Poly.ofRect(candidate), coverPolys)) {
                winners.add(piece.bounds());
            }
        }
        return winners;
    }

    // ------------------------------------------------------------------
    // The face frame
    // ------------------------------------------------------------------

    /**
     * One quad's coplanar identity and the frame it is clipped in. The frame axes are the world
     * images of the model's two tangent axes, so the quad's own footprint is the axis-aligned
     * rectangle {@link #footprint} whatever the rotation, and a frame point maps straight back to
     * model space. {@code worldDir} is null for a tilted world normal; {@code tilted} carries the
     * local-frame identity used to match earlier same-transform faces.
     */
    static final class Face {
        final PlacementPos center;
        final @Nullable Direction worldDir;
        final double plane;
        final @Nullable Rect worldExtent;
        final @Nullable TiltedFace tilted;
        final Rect footprint;
        final Poly outline;
        final double[][] world;
        final double localPlane;
        final float scale;
        final int axis0;
        final int axis1;
        final int axisN;
        final Vector3f u;
        final Vector3f v;
        final double[] origin;

        Face(PlacementPos center, PlacementTransform transform, BakedQuad quad) {
            this.center = center;
            Direction side = quad.getDirection();
            float[][] pos = positions(quad.getVertices());
            Direction.Axis[] tangent = tangentAxes(side.getAxis());
            this.axis0 = tangent[0].ordinal();
            this.axis1 = tangent[1].ordinal();
            this.axisN = side.getAxis().ordinal();
            this.scale = transform.scale();
            Quaternionf rotation = transform.toQuaternion();
            this.u = rotation.transform(basis(this.axis0));
            this.v = rotation.transform(basis(this.axis1));
            Vector3f n = rotation.transform(basis(this.axisN));
            double reach = (UNITS / 2.0) * this.scale;
            this.origin = new double[] {
                    center.x() - reach * (this.u.x + this.v.x + n.x),
                    center.y() - reach * (this.u.y + this.v.y + n.y),
                    center.z() - reach * (this.u.z + this.v.z + n.z)};
            this.localPlane = pos[0][this.axisN] * (double) UNITS;
            double[] localU = new double[4];
            double[] localV = new double[4];
            double[] frameU = new double[4];
            double[] frameV = new double[4];
            for (int k = 0; k < 4; k++) {
                localU[k] = pos[k][this.axis0] * (double) UNITS;
                localV[k] = pos[k][this.axis1] * (double) UNITS;
                frameU[k] = localU[k] * this.scale;
                frameV[k] = localV[k] * this.scale;
            }
            Rect localRect = bounds(localU, localV);
            this.footprint = bounds(frameU, frameV);
            this.outline = new Poly(frameU, frameV);
            this.world = worldCorners(center, transform, pos);
            this.worldDir = axisAlignedNormal(worldNormal(transform, side));
            if (this.worldDir != null) {
                this.plane = this.world[0][this.worldDir.getAxis().ordinal()];
                this.worldExtent = tangentRect(this.world, tangentAxes(this.worldDir.getAxis()));
                this.tilted = null;
            } else {
                this.plane = 0.0;
                this.worldExtent = null;
                this.tilted = new TiltedFace(transform, side, this.localPlane, center, localRect);
            }
        }

        /** A frame point back in model space: the face plane is constant along the model normal. */
        float[] modelPoint(double frameU, double frameV) {
            float[] pos = new float[3];
            double divisor = (double) UNITS * this.scale;
            pos[this.axis0] = (float) (frameU / divisor);
            pos[this.axis1] = (float) (frameV / divisor);
            pos[this.axisN] = (float) (this.localPlane / UNITS);
            return pos;
        }

        /** Project a world 1/64 polygon lying on this face's plane into the frame. */
        Poly project(double[][] points) {
            double[] pu = new double[points.length];
            double[] pv = new double[points.length];
            for (int k = 0; k < points.length; k++) {
                double dx = points[k][0] - this.origin[0];
                double dy = points[k][1] - this.origin[1];
                double dz = points[k][2] - this.origin[2];
                pu[k] = dx * this.u.x + dy * this.u.y + dz * this.u.z;
                pv[k] = dx * this.v.x + dy * this.v.y + dz * this.v.z;
            }
            return new Poly(pu, pv);
        }

        /**
         * An earlier same-transform tilted face's footprint in this frame. Same transform and side
         * means the axes agree, so only the center delta shifts the local rectangle.
         */
        Poly tiltedWinner(TiltedFace stored) {
            double dx = stored.center().x() - this.center.x();
            double dy = stored.center().y() - this.center.y();
            double dz = stored.center().z() - this.center.z();
            double du = dx * this.u.x + dy * this.u.y + dz * this.u.z;
            double dv = dx * this.v.x + dy * this.v.y + dz * this.v.z;
            Rect local = stored.localRect();
            return Poly.ofRect(new Rect(
                    local.minU() * this.scale + du, local.minV() * this.scale + dv,
                    local.maxU() * this.scale + du, local.maxV() * this.scale + dv));
        }
    }

    // ------------------------------------------------------------------
    // Quad clipping
    // ------------------------------------------------------------------

    /**
     * Draw the surviving pieces of a loser quad: each convex piece becomes one quad when it has four
     * corners and a triangle fan (degenerate fourth vertex) above that, with UV, color and light
     * bilinearly remapped over the original footprint so the texture stays proportional. Pieces
     * inherit the quad's corner winding, so no triangle turns back-facing.
     */
    private static List<BakedQuad> emit(Face face, BakedQuad quad, List<Poly> pieces) {
        int[] vertices = quad.getVertices();
        Rect original = face.footprint;
        double midU = (original.minU + original.maxU) / 2.0;
        double midV = (original.minV + original.maxV) / 2.0;
        boolean[] sideU = new boolean[4];
        boolean[] sideV = new boolean[4];
        for (int k = 0; k < 4; k++) {
            sideU[k] = face.outline.u[k] > midU;
            sideV[k] = face.outline.v[k] > midV;
        }
        float[][] uv = orderCorners(uvs(vertices), sideU, sideV);
        float[][] color = orderCorners(colorChannels(vertices), sideU, sideV);
        float[][] light = orderCorners(lightChannels(vertices), sideU, sideV);
        int normal = vertices[7];
        double width = original.maxU - original.minU;
        double height = original.maxV - original.minV;
        List<BakedQuad> out = new ArrayList<>();
        for (Poly piece : pieces) {
            int n = piece.size();
            int fans = n == 4 ? 1 : n - 2;
            for (int f = 0; f < fans; f++) {
                int[] corner = n == 4
                        ? new int[] {0, 1, 2, 3}
                        : new int[] {0, f + 1, f + 2, f + 2};
                int[] packed = new int[4 * STRIDE];
                for (int k = 0; k < 4; k++) {
                    double u = piece.u[corner[k]];
                    double v = piece.v[corner[k]];
                    float[] newPos = face.modelPoint(u, v);
                    double s = (u - original.minU) / width;
                    double t = (v - original.minV) / height;
                    int[] vertex = packVertex(newPos, bilerp(uv, s, t),
                            packColor(bilerp(color, s, t)), packLight(bilerp(light, s, t)), normal);
                    System.arraycopy(vertex, 0, packed, k * STRIDE, STRIDE);
                }
                out.add(new BakedQuad(packed, quad.getTintIndex(), quad.getDirection(), quad.getSprite(),
                        quad.isShade(), quad.hasAmbientOcclusion()));
            }
        }
        return out;
    }

    /**
     * Subtract the winner polygons from a loser quad's real footprint and rebuild the survivors on
     * the very same plane. Returns an empty list when fully covered, the original quad when untouched.
     */
    static List<BakedQuad> splitQuad(BakedQuad quad, Face face, List<Poly> winners) {
        if (face.footprint.degenerate()) {
            return List.of(quad);
        }
        // The attribute grid is the face's own rectangle. A model element rotation can turn a quad
        // inside its plane, leaving no corner at the grid's four sides: cutting it would mis-map
        // UVs, so it draws whole and the depth buffer handles burial.
        if (Math.abs(Math.abs(face.outline.signedArea()) - face.footprint.area()) > EPS) {
            return List.of(quad);
        }
        List<Poly> pieces = subtractAll(face.outline, winners);
        if (pieces.isEmpty()) {
            return List.of();
        }
        if (pieces.size() == 1 && sameRect(pieces.get(0).bounds(), face.footprint)
                && Math.abs(Math.abs(pieces.get(0).signedArea()) - face.footprint.area()) < EPS) {
            return List.of(quad);
        }
        return emit(face, quad, pieces);
    }

    // ------------------------------------------------------------------
    // Per-section winner index
    // ------------------------------------------------------------------

    /** A drawn world-axis-aligned face: its plane and its real world 1/64 footprint polygon. */
    private record PlanePoly(double plane, double[][] world) {
    }

    /** A tilted face in its placement's local model-pixel frame, for same-transform matching. */
    record TiltedFace(PlacementTransform transform, Direction side, double localPlane, PlacementPos center, Rect localRect) {
        /** Whether this (earlier) face is coplanar with and overlaps {@code query} (a later face). */
        boolean matches(TiltedFace query) {
            if (!this.transform.equals(query.transform) || this.side != query.side
                    || Math.abs(this.localPlane - query.localPlane) > EPS) {
                return false;
            }
            float scale = query.transform.scale();
            Quaternionf inverse = new Quaternionf(query.transform.toQuaternion()).conjugate();
            Vector3f delta = new Vector3f(
                    (query.center.x() - this.center.x()) / scale,
                    (query.center.y() - this.center.y()) / scale,
                    (query.center.z() - this.center.z()) / scale);
            inverse.transform(delta);
            Direction.Axis sa = query.side.getAxis();
            if (Math.abs(delta.get(sa.ordinal())) > 1.0e-3) {
                return false;
            }
            Direction.Axis[] tangent = tangentAxes(sa);
            double du = delta.get(tangent[0].ordinal());
            double dv = delta.get(tangent[1].ordinal());
            return this.localRect.overlaps(query.localRect.translate(du, dv));
        }
    }

    /**
     * Accumulates the faces already drawn in this section, in snapshot order. Vanilla winners are
     * resolved on demand; placement winners are registered after each placement tessellates, so a
     * placement never arbitrates against itself. Every face registers its original footprint: any
     * region it lost is covered by a winner that also beats later faces, so over-recording never
     * opens a hole, and exact clipping keeps successive losers on one plane disjoint without tiers.
     */
    static final class Index {
        private final Map<Direction, List<PlanePoly>> axisAligned = new EnumMap<>(Direction.class);
        private final List<TiltedFace> tilted = new ArrayList<>();

        void addAxisAligned(Direction normal, double plane, double[][] world) {
            this.axisAligned.computeIfAbsent(normal, d -> new ArrayList<>()).add(new PlanePoly(plane, world));
        }

        void addTilted(TiltedFace face) {
            this.tilted.add(face);
        }

        List<PlanePoly> axisPlanes(Direction normal, double plane) {
            List<PlanePoly> matches = new ArrayList<>();
            for (PlanePoly stored : this.axisAligned.getOrDefault(normal, List.of())) {
                if (Math.abs(stored.plane - plane) < EPS) {
                    matches.add(stored);
                }
            }
            return matches;
        }

        List<TiltedFace> tiltedWinners(TiltedFace query) {
            List<TiltedFace> matches = new ArrayList<>();
            for (TiltedFace stored : this.tilted) {
                if (stored.matches(query)) {
                    matches.add(stored);
                }
            }
            return matches;
        }
    }

    /** The winner polygons of one face, projected into its own frame. */
    private static List<Poly> winners(Face face, Index index, Function<BlockPos, VoxelShape> occluderShape) {
        List<Poly> winners = new ArrayList<>();
        if (face.worldDir == null) {
            for (TiltedFace stored : index.tiltedWinners(face.tilted)) {
                winners.add(face.tiltedWinner(stored));
            }
            return winners;
        }
        // Contact surfaces face the other way (a support top under a DOWN face). The outward probe
        // only sees vanilla occluders, never earlier placements, so both directions yield here.
        for (Direction normal : new Direction[] {face.worldDir, face.worldDir.getOpposite()}) {
            for (Rect rect : vanillaWinners(normal, face.plane, face.worldExtent, occluderShape)) {
                winners.add(face.project(rectWorldCorners(normal, face.plane, rect)));
            }
            for (PlanePoly stored : index.axisPlanes(normal, face.plane)) {
                winners.add(face.project(stored.world));
            }
        }
        return winners;
    }

    // ------------------------------------------------------------------
    // Entry points used by the section renderer
    // ------------------------------------------------------------------

    /** Arbitrate one loser quad against the winners recorded so far (vanilla + earlier placements). */
    static List<BakedQuad> processQuad(
            Index index, PlacementPos center, PlacementTransform transform, BakedQuad quad,
            Function<BlockPos, VoxelShape> occluderShape) {
        if (quad.getDirection() == null) {
            return List.of(quad);
        }
        Face face = new Face(center, transform, quad);
        List<Poly> winners = winners(face, index, occluderShape);
        if (winners.isEmpty()) {
            return List.of(quad);
        }
        return splitQuad(quad, face, winners);
    }

    /**
     * One side's drawn quads after culling: identity faces the outward probe found fully buried in
     * vanilla are emptied, the rest yield to recorded winners. Shared by the chunk-baked model
     * wrapper and the ghost preview so both surfaces cull identically.
     */
    static List<BakedQuad> faceQuads(
            Index index, PlacementPos center, PlacementTransform transform, Set<Direction> occluded,
            Direction side, List<BakedQuad> quads, Function<BlockPos, VoxelShape> occluderShape) {
        if (side == null) {
            // Vanilla lists some faces (slab tops among them) in the general pass as well as their
            // directional pass. They must yield to recorded winners identically, or the loser's
            // general-pass copy stays coplanar with the winner and fights it every frame.
            List<BakedQuad> general = new ArrayList<>();
            for (BakedQuad quad : quads) {
                if (buriedGeneralFace(transform, occluded, quad)) {
                    continue;
                }
                general.addAll(processQuad(index, center, transform, quad, occluderShape));
            }
            return general;
        }
        if (transform.isIdentity() && occluded.contains(side)) {
            return List.of();
        }
        List<BakedQuad> result = new ArrayList<>();
        for (BakedQuad quad : quads) {
            result.addAll(processQuad(index, center, transform, quad, occluderShape));
        }
        return result;
    }

    /**
     * Record the faces a placement actually draws, so later placements in the same section lose to
     * it. {@code occluded} carries the identity faces the outward probe found fully buried;
     * recording those would invent phantom winners and cut holes in later coplanar faces.
     * Transformed faces are never pre-culled, so every side registers. The seed is reset per side
     * exactly as vanilla tessellation does, so weighted-variant models record the drawn variant.
     */
    static void register(
            Index index, BlockPlacement placement, BakedModel model, Set<Direction> occluded,
            RandomSource random, long seed) {
        BlockState state = placement.state();
        Map<Direction, List<BakedQuad>> sided = new EnumMap<>(Direction.class);
        for (Direction side : Direction.values()) {
            random.setSeed(seed);
            sided.put(side, collectQuads(model, state, side, random));
        }
        random.setSeed(seed);
        List<BakedQuad> general = collectQuads(model, state, null, random);
        registerDrawnQuads(index, placement.center(), placement.transform(), occluded, sided, general);
    }

    /** One pass's quads across render types, with the seed already reset by the caller. */
    private static List<BakedQuad> collectQuads(
            BakedModel model, BlockState state, @Nullable Direction side, RandomSource random) {
        List<BakedQuad> quads = new ArrayList<>();
        for (RenderType renderType : model.getRenderTypes(state, random, ModelData.EMPTY)) {
            quads.addAll(model.getQuads(state, side, random, ModelData.EMPTY, renderType));
        }
        return quads;
    }

    /** General-pass copies obey the same burial rule as their directional pass. */
    private static boolean buriedGeneralFace(
            PlacementTransform transform, Set<Direction> occluded, BakedQuad quad) {
        Direction dir = quad.getDirection();
        return transform.isIdentity() && dir != null && occluded.contains(dir);
    }

    /**
     * Record a placement's drawn faces in direction order, then the general pass. Some models
     * (vanilla slabs) list a face ONLY in the general pass, so skipping it would leave that face
     * without a winner and every coplanar overlap fighting. Quads shared between passes register
     * once by identity; buried identity faces never register, exactly like the sided loop.
     */
    static void registerDrawnQuads(
            Index index, PlacementPos center, PlacementTransform transform, Set<Direction> occluded,
            Map<Direction, List<BakedQuad>> sided, List<BakedQuad> general) {
        Set<BakedQuad> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Direction side : Direction.values()) {
            if (occluded.contains(side)) {
                continue;
            }
            for (BakedQuad quad : sided.getOrDefault(side, List.of())) {
                if (seen.add(quad)) {
                    registerQuad(index, transform, center, quad);
                }
            }
        }
        for (BakedQuad quad : general) {
            if (buriedGeneralFace(transform, occluded, quad)) {
                continue;
            }
            if (seen.add(quad)) {
                registerQuad(index, transform, center, quad);
            }
        }
    }

    /** Record one drawn quad's face as a winner; null-direction general quads carry no face. */
    static void registerQuad(Index index, PlacementTransform transform, PlacementPos center, BakedQuad quad) {
        if (quad.getDirection() == null) {
            return;
        }
        Face face = new Face(center, transform, quad);
        if (face.worldDir != null) {
            index.addAxisAligned(face.worldDir, face.plane, face.world);
        } else if (!transform.isIdentity()) {
            index.addTilted(face.tilted);
        }
    }

    /**
     * Whether a center lies within the coplanar halo of a section: placements up to three blocks
     * outside can still reach in. A 2x item at 45 degrees has tangent half extents up to
     * 1/sqrt(2) per world axis and its diagonal reaches 2*sqrt(2) ~= 2.83 blocks; a rotated item
     * against a block adds 0.5. Three blocks covers every cross-section winner of a local face.
     */
    static boolean inSectionHalo(PlacementPos center, SectionPos section) {
        int margin = 3 * UNITS;
        int minX = section.minBlockX() * UNITS - margin;
        int minY = section.minBlockY() * UNITS - margin;
        int minZ = section.minBlockZ() * UNITS - margin;
        int span = SectionPos.SECTION_SIZE * UNITS + 2 * margin;
        return center.x() >= minX && center.x() < minX + span
                && center.y() >= minY && center.y() < minY + span
                && center.z() >= minZ && center.z() < minZ + span;
    }
}

package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Immutable wireframe outline extracted from item quads in {@link ItemModelEngine#captureNormalizedQuads}
 * corner-based {@code +0.5} local space (shifted back by {@code 0.5} to origin-centered local space)
 * or from precomputed segments already in origin-centered local space. Rendering emits
 * {@code POSITION_COLOR_NORMAL} line vertices.
 */
final class ItemOutlineGeometry {
    private static final int VERTEX_STRIDE = 8;
    private static final int QUAD_VERTEX_COUNT = 4;
    private static final int MAX_QUADS = 4096;
    private static final int MAX_SEGMENTS = 4096;
    private static final double QUANTIZATION = 1.0E6;
    private static final double PARALLEL_DOT = 0.999;
    private static final float LINE_ALPHA = 0.4F;

    static final ItemOutlineGeometry EMPTY = new ItemOutlineGeometry(List.of());

    private final List<Segment> segments;

    private ItemOutlineGeometry(List<Segment> segments) {
        this.segments = List.copyOf(segments);
    }

    /** Builds an outline from segments already in origin-centered local space. */
    static ItemOutlineGeometry fromSegments(List<Segment> segments) {
        return segments.isEmpty() ? EMPTY : new ItemOutlineGeometry(segments);
    }

    /**
     * Extracts outline segments. With {@code spriteSides}, keeps only non-Z quads' sides deduplicated
     * as undirected edges. Otherwise keeps boundary edges and non-coplanar creases from geometric
     * face normals, ignoring edges parallel to a single face (|dot| test, winding-independent).
     */
    static ItemOutlineGeometry fromQuads(List<BakedQuad> quads, boolean spriteSides) {
        if (quads == null || quads.isEmpty() || quads.size() > MAX_QUADS) {
            return EMPTY;
        }
        List<Segment> out = new ArrayList<>();
        if (spriteSides) {
            Map<EdgeKey, Segment> unique = new LinkedHashMap<>();
            for (BakedQuad quad : quads) {
                if (quad == null || quad.getDirection() == null
                        || quad.getDirection().getAxis() == Direction.Axis.Z) {
                    continue;
                }
                float[] pos = positions(quad);
                if (pos == null) {
                    continue;
                }
                PointKey[] keys = keys(pos);
                for (int i = 0; i < QUAD_VERTEX_COUNT; i++) {
                    int j = (i + 1) % QUAD_VERTEX_COUNT;
                    if (!keys[i].equals(keys[j])) {
                        unique.putIfAbsent(EdgeKey.of(keys[i], keys[j]), new Segment(
                                pos[i * 3], pos[i * 3 + 1], pos[i * 3 + 2],
                                pos[j * 3], pos[j * 3 + 1], pos[j * 3 + 2]));
                    }
                }
            }
            out.addAll(unique.values());
            return unique.size() > MAX_SEGMENTS ? EMPTY : new ItemOutlineGeometry(out);
        }

        Map<EdgeKey, EdgeData> edges = new LinkedHashMap<>();
        float[] normal = new float[3];
        for (BakedQuad quad : quads) {
            if (quad == null) {
                continue;
            }
            float[] pos = positions(quad);
            if (pos == null || !geometricNormal(pos, quad.getDirection(), normal)) {
                continue;
            }
            PointKey[] keys = keys(pos);
            for (int i = 0; i < QUAD_VERTEX_COUNT; i++) {
                int j = (i + 1) % QUAD_VERTEX_COUNT;
                PointKey a = keys[i];
                PointKey b = keys[j];
                if (a.equals(b)) {
                    continue;
                }
                PointKey startKey = a.compareTo(b) <= 0 ? a : b;
                int startIndex = startKey.equals(a) ? i * 3 : j * 3;
                int endIndex = startIndex == i * 3 ? j * 3 : i * 3;
                EdgeKey key = EdgeKey.of(a, b);
                EdgeData data = edges.computeIfAbsent(key, k -> new EdgeData(
                        pos[startIndex], pos[startIndex + 1], pos[startIndex + 2],
                        pos[endIndex], pos[endIndex + 1], pos[endIndex + 2]));
                data.faces.add(faceAtEdge(normal, pos, i, j));
            }
        }
        for (EdgeData data : edges.values()) {
            if (isFeature(data.faces)) {
                if (out.size() == MAX_SEGMENTS) {
                    return EMPTY;
                }
                out.add(data.toSegment());
            }
        }
        return new ItemOutlineGeometry(out);
    }

    boolean isEmpty() {
        return segments.isEmpty();
    }

    int segmentCount() {
        return segments.size();
    }

    /** Read-only view of the extracted segments in origin-centered local coordinates. */
    List<Segment> segments() {
        return segments;
    }

    /** Emits two POSITION_COLOR_NORMAL vertices per segment with black 0.4-alpha color. */
    void render(PoseStack pose, VertexConsumer consumer) {
        if (segments.isEmpty()) {
            return;
        }
        PoseStack.Pose last = pose.last();
        Matrix4f positionMatrix = last.pose();
        Matrix3f normalMatrix = last.normal();
        Vector3f pos = new Vector3f();
        Vector3f nrm = new Vector3f();
        for (Segment s : segments) {
            float dx = s.x2() - s.x1();
            float dy = s.y2() - s.y1();
            float dz = s.z2() - s.z1();
            float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            float nx = length > 0.0F ? dx / length : 0.0F;
            float ny = length > 0.0F ? dy / length : 0.0F;
            float nz = length > 0.0F ? dz / length : 0.0F;
            normalMatrix.transform(nx, ny, nz, nrm);
            float transformedLenSq = nrm.lengthSquared();
            if (transformedLenSq > 1.0E-20F && Float.isFinite(transformedLenSq)) {
                nrm.mul(1.0F / (float) Math.sqrt(transformedLenSq));
            } else {
                nrm.set(nx, ny, nz);
            }
            positionMatrix.transformPosition(s.x1(), s.y1(), s.z1(), pos);
            consumer.addVertex(pos.x, pos.y, pos.z)
                    .setColor(0.0F, 0.0F, 0.0F, LINE_ALPHA)
                    .setNormal(nrm.x, nrm.y, nrm.z);
            positionMatrix.transformPosition(s.x2(), s.y2(), s.z2(), pos);
            consumer.addVertex(pos.x, pos.y, pos.z)
                    .setColor(0.0F, 0.0F, 0.0F, LINE_ALPHA)
                    .setNormal(nrm.x, nrm.y, nrm.z);
        }
    }

    private static boolean isFeature(List<FaceNormal> faces) {
        for (int i = 0; i < faces.size(); i++) {
            for (int j = i + 1; j < faces.size(); j++) {
                FaceNormal a = faces.get(i);
                FaceNormal b = faces.get(j);
                double dot = a.nx * b.nx + a.ny * b.ny + a.nz * b.nz;
                if (Math.abs(dot) < PARALLEL_DOT) {
                    return true;
                }
            }
        }
        for (int i = 0; i < faces.size(); i++) {
            for (int j = i + 1; j < faces.size(); j++) {
                FaceNormal a = faces.get(i);
                FaceNormal b = faces.get(j);
                double inward = a.ix * b.ix + a.iy * b.iy + a.iz * b.iz;
                if (inward < -PARALLEL_DOT) {
                    return false;
                }
            }
        }
        return true;
    }

    private static float[] positions(BakedQuad quad) {
        int[] vertices = quad.getVertices();
        if (vertices == null || vertices.length < QUAD_VERTEX_COUNT * VERTEX_STRIDE) {
            return null;
        }
        float[] pos = new float[QUAD_VERTEX_COUNT * 3];
        for (int i = 0; i < QUAD_VERTEX_COUNT; i++) {
            int base = i * VERTEX_STRIDE;
            float x = Float.intBitsToFloat(vertices[base]);
            float y = Float.intBitsToFloat(vertices[base + 1]);
            float z = Float.intBitsToFloat(vertices[base + 2]);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                return null;
            }
            pos[i * 3] = x - 0.5F;
            pos[i * 3 + 1] = y - 0.5F;
            pos[i * 3 + 2] = z - 0.5F;
        }
        return pos;
    }

    private static PointKey[] keys(float[] pos) {
        PointKey[] keys = new PointKey[QUAD_VERTEX_COUNT];
        for (int i = 0; i < QUAD_VERTEX_COUNT; i++) {
            keys[i] = new PointKey(
                    Math.round(pos[i * 3] * QUANTIZATION),
                    Math.round(pos[i * 3 + 1] * QUANTIZATION),
                    Math.round(pos[i * 3 + 2] * QUANTIZATION));
        }
        return keys;
    }

    private static boolean geometricNormal(float[] p, Direction fallback, float[] out) {
        double ux = p[6] - p[0];
        double uy = p[7] - p[1];
        double uz = p[8] - p[2];
        double vx = p[9] - p[3];
        double vy = p[10] - p[4];
        double vz = p[11] - p[5];
        double nx = uy * vz - uz * vy;
        double ny = uz * vx - ux * vz;
        double nz = ux * vy - uy * vx;
        double lenSq = nx * nx + ny * ny + nz * nz;
        if (lenSq < 1.0E-24) {
            nx = p[3] - p[0];
            ny = p[4] - p[1];
            nz = p[5] - p[2];
            double bx = p[9] - p[0];
            double by = p[10] - p[1];
            double bz = p[11] - p[2];
            double tx = ny * bz - nz * by;
            double ty = nz * bx - nx * bz;
            double tz = nx * by - ny * bx;
            nx = tx;
            ny = ty;
            nz = tz;
            lenSq = nx * nx + ny * ny + nz * nz;
        }
        if (lenSq >= 1.0E-24) {
            double inv = 1.0 / Math.sqrt(lenSq);
            out[0] = (float) (nx * inv);
            out[1] = (float) (ny * inv);
            out[2] = (float) (nz * inv);
            return true;
        }
        if (fallback != null) {
            out[0] = fallback.getStepX();
            out[1] = fallback.getStepY();
            out[2] = fallback.getStepZ();
            return true;
        }
        return false;
    }

    private static FaceNormal faceAtEdge(float[] normal, float[] p, int a, int b) {
        int ai = a * 3;
        int bi = b * 3;
        double ex = p[bi] - p[ai];
        double ey = p[bi + 1] - p[ai + 1];
        double ez = p[bi + 2] - p[ai + 2];
        double edgeLengthSq = ex * ex + ey * ey + ez * ez;
        double cx = (p[0] + p[3] + p[6] + p[9]) * 0.25;
        double cy = (p[1] + p[4] + p[7] + p[10]) * 0.25;
        double cz = (p[2] + p[5] + p[8] + p[11]) * 0.25;
        double ix = cx - (p[ai] + p[bi]) * 0.5;
        double iy = cy - (p[ai + 1] + p[bi + 1]) * 0.5;
        double iz = cz - (p[ai + 2] + p[bi + 2]) * 0.5;
        if (edgeLengthSq > 1.0E-24) {
            double along = (ix * ex + iy * ey + iz * ez) / edgeLengthSq;
            ix -= ex * along;
            iy -= ey * along;
            iz -= ez * along;
        }
        double inwardLengthSq = ix * ix + iy * iy + iz * iz;
        if (inwardLengthSq > 1.0E-24) {
            double inv = 1.0 / Math.sqrt(inwardLengthSq);
            ix *= inv;
            iy *= inv;
            iz *= inv;
        } else {
            ix = 0.0;
            iy = 0.0;
            iz = 0.0;
        }
        return new FaceNormal(normal[0], normal[1], normal[2], ix, iy, iz);
    }

    record Segment(float x1, float y1, float z1, float x2, float y2, float z2) {}

    private record FaceNormal(double nx, double ny, double nz, double ix, double iy, double iz) {}

    private record PointKey(long x, long y, long z) implements Comparable<PointKey> {
        @Override
        public int compareTo(PointKey other) {
            int cmp = Long.compare(x, other.x);
            if (cmp != 0) {
                return cmp;
            }
            cmp = Long.compare(y, other.y);
            return cmp != 0 ? cmp : Long.compare(z, other.z);
        }
    }

    private record EdgeKey(PointKey a, PointKey b) {
        static EdgeKey of(PointKey p, PointKey q) {
            return p.compareTo(q) <= 0 ? new EdgeKey(p, q) : new EdgeKey(q, p);
        }
    }

    private static final class EdgeData {
        private final float x1;
        private final float y1;
        private final float z1;
        private final float x2;
        private final float y2;
        private final float z2;
        private final List<FaceNormal> faces = new ArrayList<>();

        EdgeData(float x1, float y1, float z1, float x2, float y2, float z2) {
            this.x1 = x1;
            this.y1 = y1;
            this.z1 = z1;
            this.x2 = x2;
            this.y2 = y2;
            this.z2 = z2;
        }

        Segment toSegment() {
            return new Segment(x1, y1, z1, x2, y2, z2);
        }
    }
}

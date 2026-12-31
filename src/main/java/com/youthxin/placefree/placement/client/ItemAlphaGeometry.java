package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.ItemGeometry;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Shared alpha-mask silhouette and pick grid for a flat item sprite. Built from
 * {@link ItemModelEngine#captureNormalizedQuads} corner-based {@code +0.5} Z carrier quads (shifted
 * back by {@code 0.5} to origin-centered local space) so outline and pick quads come from the same
 * mask at one sampling resolution.
 */
final class ItemAlphaGeometry {
    private static final int ALPHA_THRESHOLD = 26;
    private static final int MAX_SEGMENTS = 4096;
    private static final int MAX_INPUT_QUADS = 4096;
    private static final int[] SAMPLE_SIZES = {32, 16, 8, 4};
    private static final double UV_SPAN_TOLERANCE = 0.01;
    private static final double PLANAR_Z_TOLERANCE = 1.0E-3;
    private static final double MIN_AREA = 1.0E-6;
    private static final float HALF_EXTENT = 0.5F;

    private final List<ItemGeometry.PickQuad> pickQuads;
    private final ItemOutlineGeometry outline;

    private ItemAlphaGeometry(List<ItemGeometry.PickQuad> pickQuads, ItemOutlineGeometry outline) {
        this.pickQuads = List.copyOf(pickQuads);
        this.outline = outline;
    }

    @Nullable
    static ItemAlphaGeometry fromQuads(List<BakedQuad> quads) {
        if (quads == null || quads.isEmpty() || quads.size() > MAX_INPUT_QUADS) {
            return null;
        }
        List<Carrier> carriers = new ArrayList<>();
        for (BakedQuad quad : quads) {
            Carrier carrier = Carrier.of(quad);
            if (carrier != null) {
                carriers.add(carrier);
            }
        }
        if (carriers.isEmpty()) {
            return null;
        }

        Carrier reference = carriers.get(0);
        int texWidth = reference.texWidth;
        int texHeight = reference.texHeight;
        float minZ = Float.POSITIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        List<Float> planes = new ArrayList<>();
        for (Carrier carrier : carriers) {
            minZ = Math.min(minZ, carrier.z);
            maxZ = Math.max(maxZ, carrier.z);
            boolean known = false;
            for (float plane : planes) {
                if (Math.abs(plane - carrier.z) < 1.0E-4F) {
                    known = true;
                    break;
                }
            }
            if (!known) {
                planes.add(carrier.z);
            }
        }
        float pickZ = clampHalf((minZ + maxZ) * 0.5F);

        for (int size : SAMPLE_SIZES) {
            boolean[] opaque = new boolean[size * size];
            for (Carrier carrier : carriers) {
                for (int my = 0; my < size; my++) {
                    for (int mx = 0; mx < size; mx++) {
                        int index = my * size + mx;
                        if (!opaque[index] && carrier.sampleCell(reference, mx, my, size)) {
                            opaque[index] = true;
                        }
                    }
                }
            }

            ItemAlphaMask mask = ItemAlphaMask.of(size, size, opaque);
            List<ItemAlphaMask.Edge> edges = mask.boundaryEdges();
            if (edges.isEmpty()) {
                return null;
            }

            double paddingX = 0.5 * mask.width() / texWidth;
            double paddingY = 0.5 * mask.height() / texHeight;
            List<ItemAlphaMask.Rect> rects = mask.rectangles(paddingX, paddingY);
            if (rects.size() > ItemGeometry.MAX_PICK_QUADS) {
                continue;
            }

            List<ItemGeometry.PickQuad> pickQuads = new ArrayList<>(rects.size());
            boolean complete = true;
            for (ItemAlphaMask.Rect rect : rects) {
                ItemGeometry.PickQuad quad = reference.pickQuad(rect, mask.width(), mask.height(), pickZ);
                if (quad == null) {
                    complete = false;
                    break;
                }
                pickQuads.add(quad);
            }
            if (!complete || pickQuads.isEmpty()) {
                continue;
            }

            List<ItemOutlineGeometry.Segment> segments = new ArrayList<>();
            boolean overflow = false;
            for (float z : planes) {
                for (ItemAlphaMask.Edge edge : edges) {
                    if (segments.size() >= MAX_SEGMENTS) {
                        overflow = true;
                        break;
                    }
                    float x1 = (float) reference.mapX(edge.x1() / mask.width(), edge.y1() / mask.height());
                    float y1 = (float) reference.mapY(edge.x1() / mask.width(), edge.y1() / mask.height());
                    float x2 = (float) reference.mapX(edge.x2() / mask.width(), edge.y2() / mask.height());
                    float y2 = (float) reference.mapY(edge.x2() / mask.width(), edge.y2() / mask.height());
                    if (!Float.isFinite(x1) || !Float.isFinite(y1)
                            || !Float.isFinite(x2) || !Float.isFinite(y2)) {
                        return null;
                    }
                    segments.add(new ItemOutlineGeometry.Segment(x1, y1, z, x2, y2, z));
                }
                if (overflow) {
                    break;
                }
            }
            if (overflow || segments.isEmpty()) {
                continue;
            }
            return new ItemAlphaGeometry(pickQuads, ItemOutlineGeometry.fromSegments(segments));
        }
        return null;
    }

    List<ItemGeometry.PickQuad> pickQuads() {
        return this.pickQuads;
    }

    ItemOutlineGeometry outline() {
        return this.outline;
    }

    private static float clampHalf(float value) {
        return Math.max(-HALF_EXTENT, Math.min(HALF_EXTENT, value));
    }

    private static final class Carrier {
        private final TextureAtlasSprite sprite;
        private final int texWidth;
        private final int texHeight;
        private final int[] frames;
        private final float z;
        private final double a;
        private final double b;
        private final double c;
        private final double d;
        private final double e;
        private final double f;
        private final double inverseDet;

        private Carrier(TextureAtlasSprite sprite, int texWidth, int texHeight, int[] frames, float z,
                double a, double b, double c, double d, double e, double f, double inverseDet) {
            this.sprite = sprite;
            this.texWidth = texWidth;
            this.texHeight = texHeight;
            this.frames = frames;
            this.z = z;
            this.a = a;
            this.b = b;
            this.c = c;
            this.d = d;
            this.e = e;
            this.f = f;
            this.inverseDet = inverseDet;
        }

        @Nullable
        static Carrier of(@Nullable BakedQuad quad) {
            if (quad == null || quad.getSprite() == null || quad.getDirection() == null
                    || quad.getDirection().getAxis() != Direction.Axis.Z) {
                return null;
            }
            int[] vertices = quad.getVertices();
            if (vertices == null || vertices.length < 32) {
                return null;
            }
            TextureAtlasSprite sprite = quad.getSprite();
            SpriteContents contents = sprite.contents();
            int texWidth = contents.width();
            int texHeight = contents.height();
            if (texWidth <= 0 || texHeight <= 0) {
                return null;
            }

            double[] xs = new double[4];
            double[] ys = new double[4];
            double[] s = new double[4];
            double[] t = new double[4];
            double uMin = Double.POSITIVE_INFINITY;
            double uMax = Double.NEGATIVE_INFINITY;
            double vMin = Double.POSITIVE_INFINITY;
            double vMax = Double.NEGATIVE_INFINITY;
            float zMin = Float.POSITIVE_INFINITY;
            float zMax = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < 4; i++) {
                int base = i * 8;
                float x = Float.intBitsToFloat(vertices[base]);
                float y = Float.intBitsToFloat(vertices[base + 1]);
                float z = Float.intBitsToFloat(vertices[base + 2]);
                float u = Float.intBitsToFloat(vertices[base + 4]);
                float v = Float.intBitsToFloat(vertices[base + 5]);
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                        || !Float.isFinite(u) || !Float.isFinite(v)) {
                    return null;
                }
                xs[i] = x - 0.5F;
                ys[i] = y - 0.5F;
                uMin = Math.min(uMin, u);
                uMax = Math.max(uMax, u);
                vMin = Math.min(vMin, v);
                vMax = Math.max(vMax, v);
                zMin = Math.min(zMin, z - 0.5F);
                zMax = Math.max(zMax, z - 0.5F);
            }
            if (zMax - zMin > PLANAR_Z_TOLERANCE) {
                return null;
            }

            double su0 = sprite.getU0();
            double su1 = sprite.getU1();
            double sv0 = sprite.getV0();
            double sv1 = sprite.getV1();
            double du = su1 - su0;
            double dv = sv1 - sv0;
            if (du <= 0.0 || dv <= 0.0
                    || Math.abs(uMin - su0) > du * UV_SPAN_TOLERANCE
                    || Math.abs(uMax - su1) > du * UV_SPAN_TOLERANCE
                    || Math.abs(vMin - sv0) > dv * UV_SPAN_TOLERANCE
                    || Math.abs(vMax - sv1) > dv * UV_SPAN_TOLERANCE) {
                return null;
            }
            for (int i = 0; i < 4; i++) {
                s[i] = ((Float.intBitsToFloat(vertices[i * 8 + 4]) - su0) / du);
                t[i] = ((Float.intBitsToFloat(vertices[i * 8 + 5]) - sv0) / dv);
            }

            double ds1 = s[1] - s[0];
            double dt1 = t[1] - t[0];
            double ds2 = s[2] - s[0];
            double dt2 = t[2] - t[0];
            double det = ds1 * dt2 - ds2 * dt1;
            if (Math.abs(det) < 1.0E-8) {
                return null;
            }
            double a = ((xs[1] - xs[0]) * dt2 - (xs[2] - xs[0]) * dt1) / det;
            double b = (ds1 * (xs[2] - xs[0]) - ds2 * (xs[1] - xs[0])) / det;
            double c = xs[0] - a * s[0] - b * t[0];
            double d = ((ys[1] - ys[0]) * dt2 - (ys[2] - ys[0]) * dt1) / det;
            double e = (ds1 * (ys[2] - ys[0]) - ds2 * (ys[1] - ys[0])) / det;
            double f = ys[0] - d * s[0] - e * t[0];
            if (Math.abs((a * s[3] + b * t[3] + c) - xs[3]) > 1.0E-3
                    || Math.abs((d * s[3] + e * t[3] + f) - ys[3]) > 1.0E-3) {
                return null;
            }
            double inverseDet = a * e - b * d;
            if (Math.abs(inverseDet) < 1.0E-10) {
                return null;
            }

            return new Carrier(sprite, texWidth, texHeight, contents.getUniqueFrames().toArray(),
                    (zMin + zMax) * 0.5F, a, b, c, d, e, f, inverseDet);
        }

        double mapX(double s, double t) {
            return a * s + b * t + c;
        }

        double mapY(double s, double t) {
            return d * s + e * t + f;
        }

        boolean sampleCell(Carrier canonical, int mx, int my, int size) {
            double s0 = mx / (double) size;
            double s1 = (mx + 1) / (double) size;
            double t0 = my / (double) size;
            double t1 = (my + 1) / (double) size;
            double[] sx = {canonical.mapX(s0, t0), canonical.mapX(s1, t0),
                    canonical.mapX(s1, t1), canonical.mapX(s0, t1)};
            double[] sy = {canonical.mapY(s0, t0), canonical.mapY(s1, t0),
                    canonical.mapY(s1, t1), canonical.mapY(s0, t1)};

            double minU = Double.POSITIVE_INFINITY;
            double maxU = Double.NEGATIVE_INFINITY;
            double minV = Double.POSITIVE_INFINITY;
            double maxV = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < 4; i++) {
                double u = (this.e * (sx[i] - this.c) - this.b * (sy[i] - this.f)) / this.inverseDet;
                double v = (this.a * (sy[i] - this.f) - this.d * (sx[i] - this.c)) / this.inverseDet;
                double tx = u * this.texWidth;
                double ty = v * this.texHeight;
                minU = Math.min(minU, tx);
                maxU = Math.max(maxU, tx);
                minV = Math.min(minV, ty);
                maxV = Math.max(maxV, ty);
            }

            int x0 = Math.max(0, Math.min(this.texWidth - 1, (int) Math.floor(minU + 1.0E-6)));
            int x1 = Math.max(0, Math.min(this.texWidth, (int) Math.ceil(maxU - 1.0E-6)));
            if (x1 <= x0) {
                x0 = Math.max(0, Math.min(this.texWidth - 1, (int) ((minU + maxU) * 0.5)));
                x1 = x0 + 1;
            }
            int y0 = Math.max(0, Math.min(this.texHeight - 1, (int) Math.floor(minV + 1.0E-6)));
            int y1 = Math.max(0, Math.min(this.texHeight, (int) Math.ceil(maxV - 1.0E-6)));
            if (y1 <= y0) {
                y0 = Math.max(0, Math.min(this.texHeight - 1, (int) ((minV + maxV) * 0.5)));
                y1 = y0 + 1;
            }

            for (int frame : this.frames) {
                for (int y = y0; y < y1; y++) {
                    for (int x = x0; x < x1; x++) {
                        int rgba = this.sprite.getPixelRGBA(frame, x, y);
                        if (((rgba >>> 24) & 0xFF) >= ALPHA_THRESHOLD) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        @Nullable
        ItemGeometry.PickQuad pickQuad(ItemAlphaMask.Rect rect, int maskWidth, int maskHeight, float z) {
            double[] mx = {rect.x0(), rect.x1(), rect.x1(), rect.x0()};
            double[] my = {rect.y0(), rect.y0(), rect.y1(), rect.y1()};
            Vec3[] points = new Vec3[4];
            for (int i = 0; i < 4; i++) {
                float x = clampHalf((float) mapX(mx[i] / maskWidth, my[i] / maskHeight));
                float y = clampHalf((float) mapY(mx[i] / maskWidth, my[i] / maskHeight));
                if (!Float.isFinite(x) || !Float.isFinite(y)) {
                    return null;
                }
                points[i] = new Vec3(x, y, z);
            }
            double areaTwice = 0.0;
            for (int i = 0; i < 4; i++) {
                Vec3 current = points[i];
                Vec3 next = points[(i + 1) % 4];
                areaTwice += current.x * next.y - next.x * current.y;
            }
            if (0.5 * Math.abs(areaTwice) <= MIN_AREA) {
                return null;
            }
            return new ItemGeometry.PickQuad(points[0], points[1], points[2], points[3]);
        }
    }
}

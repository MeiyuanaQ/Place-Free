package com.youthxin.fishinglinefix.mixin.client.rod;

import com.youthxin.fishinglinefix.client.rod.LineRibbonAccess;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.pockyl.handson_fishing.look.LineStyle;
import com.pockyl.handson_fishing.look.Ramp;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Keeps braided-line phase across water sections and gives eye-aligned tangents a stable ribbon side. */
@Mixin(targets = "com.pockyl.handson_fishing.client.rod.LineRibbon")
abstract class LineRibbonMixin implements LineRibbonAccess {
    @Shadow @Final private VertexConsumer out;
    @Shadow @Final private Matrix4f pose;
    @Shadow @Final private Vector3f eye;
    @Shadow @Final private int light;
    @Shadow @Final @Nullable private Ramp ramp;
    @Shadow @Final private LineStyle style;
    @Shadow @Final private int rgb;
    @Shadow @Final private float half;
    @Shadow @Final private boolean shadow;

    /** @reason Preserve braid distance for callers that split a path; ordinary paths still start at zero. */
    @Overwrite
    void path(Vector3f[] points, float[] widths) {
        fishinglinefix$path(points, widths, 0.0F);
    }

    @Override
    public float fishinglinefix$path(Vector3f[] points, float[] widths, float travelled) {
        return fishinglinefix$path(out, pose, eye, light, ramp, style, rgb, half, shadow, points, widths, travelled);
    }

    @Unique
    private static float fishinglinefix$path(VertexConsumer out, Matrix4f pose, Vector3f eye, int light, @Nullable Ramp ramp,
            LineStyle style, int rgb, float half, boolean shadow, Vector3f[] points, @Nullable float[] widths,
            float travelled) {
        if (shadow) {
            // A line a fraction of a pixel wide is thinner than a texel of a shader's shadow map: its shadow came out broken and
            // crooked. A real line casts none worth seeing, so it casts none.
            return travelled;
        }
        Vector3f[] sides = new Vector3f[points.length];
        for (int i = 0; i < points.length; i++) {
            sides[i] = fishinglinefix$side(eye, half, points, widths, i);
        }
        boolean alternates = ramp != null && style.alternates();
        for (int i = 1; i < points.length; i++) {
            Vector3f from = points[i - 1];
            Vector3f to = points[i];
            Vector3f start = sides[i - 1];
            Vector3f end = sides[i];
            float length = new Vector3f(to).sub(from).length();
            if (start == null || end == null || length < 1.0e-4F) {
                continue;
            }
            if (!alternates) {
                fishinglinefix$quad(out, pose, light, from, start, to, end, rgb);
                travelled += length;
                continue;
            }
            // A piece per unit of the whole path, each in its own tone: the braid runs on across the bends and split sections.
            float at = 0.0F;
            while (at < 1.0F) {
                int index = (int) Math.floor(travelled + at * length);
                float next = Math.min(1.0F, Math.max(at + 1.0e-3F, (index + 1 - travelled) / length));
                fishinglinefix$quad(out, pose, light, fishinglinefix$lerp(from, to, at),
                        fishinglinefix$lerp(start, end, at), fishinglinefix$lerp(from, to, next),
                        fishinglinefix$lerp(start, end, next), style.tone(ramp, index));
                at = next;
            }
            travelled += length;
        }
        return travelled;
    }

    @Unique
    @Nullable
    private static Vector3f fishinglinefix$side(Vector3f eye, float half, Vector3f[] points, @Nullable float[] widths,
            int index) {
        Vector3f point = points[index];
        Vector3f toEye = new Vector3f(eye).sub(point);
        Vector3f along = new Vector3f(points[Math.min(index + 1, points.length - 1)])
                .sub(points[Math.max(index - 1, 0)]);
        Vector3f side = along.cross(toEye, new Vector3f());
        if (side.lengthSquared() < 1.0e-12F && index + 1 < points.length) {
            side = new Vector3f(points[index + 1]).sub(point).cross(toEye, new Vector3f());
        }
        if (side.lengthSquared() < 1.0e-12F && index > 0) {
            side = new Vector3f(point).sub(points[index - 1]).cross(toEye, new Vector3f());
        }
        if (side.lengthSquared() < 1.0e-12F) {
            // A segment pointing straight at the eye has no unique screen-facing side. Any stable perpendicular preserves its
            // width and, importantly, keeps adjacent non-degenerate segments connected instead of dropping their quads.
            Vector3f axis = Math.abs(along.x) < Math.abs(along.z) ? new Vector3f(1.0F, 0.0F, 0.0F)
                    : new Vector3f(0.0F, 0.0F, 1.0F);
            side = along.cross(axis, new Vector3f());
        }
        return side.lengthSquared() < 1.0e-12F ? null
                : side.normalize(half * (widths == null ? 1.0F : widths[index]));
    }

    @Unique
    private static void fishinglinefix$quad(VertexConsumer out, Matrix4f pose, int light, Vector3f from,
            Vector3f start, Vector3f to, Vector3f end, int color) {
        fishinglinefix$vertex(out, pose, light, from.x - start.x, from.y - start.y, from.z - start.z, color);
        fishinglinefix$vertex(out, pose, light, from.x + start.x, from.y + start.y, from.z + start.z, color);
        fishinglinefix$vertex(out, pose, light, to.x + end.x, to.y + end.y, to.z + end.z, color);
        fishinglinefix$vertex(out, pose, light, to.x - end.x, to.y - end.y, to.z - end.z, color);
    }

    @Unique
    private static Vector3f fishinglinefix$lerp(Vector3f from, Vector3f to, float t) {
        return new Vector3f(from).lerp(to, t);
    }

    @Unique
    private static void fishinglinefix$vertex(VertexConsumer out, Matrix4f pose, int light, float x, float y, float z,
            int color) {
        out.addVertex(pose, x, y, z).setColor(color >> 16 & 0xFF, color >> 8 & 0xFF, color & 0xFF, 255).setLight(light);
    }
}

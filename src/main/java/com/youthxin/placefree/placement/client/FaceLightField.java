package com.youthxin.placefree.placement.client;

import net.minecraft.client.renderer.block.model.BakedQuad;

/**
 * A face's four vanilla AO corner values resampled continuously over its UV rectangle
 * (issue 39 rework round 5).
 *
 * <p>Vanilla's {@code AmbientOcclusionFace} samples a fixed per-direction neighborhood and hands
 * the four resulting brightness/lightmap values to vertices <em>by index</em>, assuming the
 * model's canonical corner order. Coplanar clipping (issues 33/34/40) emits slivers whose corners
 * sit mid-edge or inside the face, so index assignment misplaces the corner values and adjacent
 * slivers disagree at shared positions: sharp shade boundaries whenever the four values differ
 * (an occluder nearby). Resampling the captured corner values bilinearly at each sliver vertex's
 * UV makes the field continuous across sliver boundaries by construction.
 *
 * <p>The captured tint travels with the field so emission never reads {@code Minecraft} off the
 * chunk-build worker.
 */
final class FaceLightField {
    private static final float EPS = 1.0E-4F;
    private final float u0;
    private final float v0;
    private final float u1;
    private final float v1;
    private final boolean flatU;
    private final boolean flatV;
    // Corner order: (u0,v0), (u1,v0), (u0,v1), (u1,v1).
    private final float[] brightness = new float[4];
    private final int[] lightmap = new int[4];
    private final float tintRed;
    private final float tintGreen;
    private final float tintBlue;

    private FaceLightField(float u0, float v0, float u1, float v1, float tintRed, float tintGreen, float tintBlue) {
        this.u0 = u0;
        this.v0 = v0;
        this.u1 = u1;
        this.v1 = v1;
        this.flatU = u1 - u0 < 1.0E-6F;
        this.flatV = v1 - v0 < 1.0E-6F;
        this.tintRed = tintRed;
        this.tintGreen = tintGreen;
        this.tintBlue = tintBlue;
    }

    /** Captures vanilla's per-vertex arrays against the unclipped quad's UV corners. */
    static FaceLightField of(
            BakedQuad quad, float[] cornerBrightness, int[] cornerLightmap,
            float tintRed, float tintGreen, float tintBlue) {
        int[] vertices = quad.getVertices();
        float u0 = Float.MAX_VALUE;
        float v0 = Float.MAX_VALUE;
        float u1 = -Float.MAX_VALUE;
        float v1 = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float u = Float.intBitsToFloat(vertices[i * 8 + 4]);
            float v = Float.intBitsToFloat(vertices[i * 8 + 5]);
            u0 = Math.min(u0, u);
            v0 = Math.min(v0, v);
            u1 = Math.max(u1, u);
            v1 = Math.max(v1, v);
        }
        FaceLightField field = new FaceLightField(u0, v0, u1, v1, tintRed, tintGreen, tintBlue);
        float um = (u0 + u1) * 0.5F;
        float vm = (v0 + v1) * 0.5F;
        float[] sums = new float[4];
        int[] counts = new int[4];
        int[] sky = new int[4];
        int[] block = new int[4];
        for (int i = 0; i < 4; i++) {
            float u = Float.intBitsToFloat(vertices[i * 8 + 4]);
            float v = Float.intBitsToFloat(vertices[i * 8 + 5]);
            int corner = (u > um ? 1 : 0) + (v > vm ? 2 : 0);
            sums[corner] += cornerBrightness[i];
            counts[corner]++;
            sky[corner] += (cornerLightmap[i] >> 20) & 0xFFFF;
            block[corner] += (cornerLightmap[i] >> 4) & 0xFFFF;
        }
        for (int corner = 0; corner < 4; corner++) {
            int n = Math.max(1, counts[corner]);
            field.brightness[corner] = sums[corner] / n;
            field.lightmap[corner] = (sky[corner] / n) << 20 | (block[corner] / n) << 4;
        }
        // A zero-width axis collapses two corners onto one UV slot; the field must stay single
        // valued there, so duplicate the averaged slot across the flat axis.
        if (field.flatU) {
            field.brightness[1] = field.brightness[0];
            field.brightness[3] = field.brightness[2];
            field.lightmap[1] = field.lightmap[0];
            field.lightmap[3] = field.lightmap[2];
        }
        if (field.flatV) {
            field.brightness[2] = field.brightness[0];
            field.brightness[3] = field.brightness[1];
            field.lightmap[2] = field.lightmap[0];
            field.lightmap[3] = field.lightmap[1];
        }
        return field;
    }

    static FaceLightField uniform(float cornerBrightness, int cornerLightmap) {
        FaceLightField field = new FaceLightField(0.0F, 0.0F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F);
        for (int i = 0; i < 4; i++) {
            field.brightness[i] = cornerBrightness;
            field.lightmap[i] = cornerLightmap;
        }
        return field;
    }

    boolean contains(float u, float v) {
        return u >= this.u0 - EPS && u <= this.u1 + EPS && v >= this.v0 - EPS && v <= this.v1 + EPS;
    }

    float brightness(float u, float v) {
        float su = this.su(u);
        float sv = this.sv(v);
        float bottom = this.brightness[0] + (this.brightness[1] - this.brightness[0]) * su;
        float top = this.brightness[2] + (this.brightness[3] - this.brightness[2]) * su;
        return bottom + (top - bottom) * sv;
    }

    int lightmap(float u, float v) {
        float su = this.su(u);
        float sv = this.sv(v);
        int sky = Math.round(this.channel(su, sv, 20));
        int block = Math.round(this.channel(su, sv, 4));
        return sky << 20 | block << 4;
    }

    float tintRed() {
        return this.tintRed;
    }

    float tintGreen() {
        return this.tintGreen;
    }

    float tintBlue() {
        return this.tintBlue;
    }

    private float channel(float su, float sv, int shift) {
        float c0 = (this.lightmap[0] >> shift) & 0xFFFF;
        float c1 = (this.lightmap[1] >> shift) & 0xFFFF;
        float c2 = (this.lightmap[2] >> shift) & 0xFFFF;
        float c3 = (this.lightmap[3] >> shift) & 0xFFFF;
        float bottom = c0 + (c1 - c0) * su;
        float top = c2 + (c3 - c2) * su;
        return bottom + (top - bottom) * sv;
    }

    private float su(float u) {
        return this.flatU ? 0.5F : clamp((u - this.u0) / (this.u1 - this.u0));
    }

    private float sv(float v) {
        return this.flatV ? 0.5F : clamp((v - this.v0) / (this.v1 - this.v0));
    }

    private static float clamp(float t) {
        return Math.max(0.0F, Math.min(1.0F, t));
    }
}

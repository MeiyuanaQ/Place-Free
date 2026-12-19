package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

/**
 * Issue 39 rework round 5: coplanar slivers must resample the face's captured vanilla corner
 * light continuously, so shared sliver edges carry identical shade instead of index-misassigned
 * jumps.
 */
class FaceLightFieldTest {
    private static BakedQuad quad(float[][] uvs) {
        int[] vertices = new int[32];
        for (int i = 0; i < 4; i++) {
            vertices[i * 8] = Float.floatToIntBits(uvs[i][0]);
            vertices[i * 8 + 1] = Float.floatToIntBits(uvs[i][1]);
            vertices[i * 8 + 2] = Float.floatToIntBits(0.0F);
            vertices[i * 8 + 4] = Float.floatToIntBits(uvs[i][0]);
            vertices[i * 8 + 5] = Float.floatToIntBits(uvs[i][1]);
        }
        return new BakedQuad(vertices, -1, Direction.NORTH, null, true);
    }

    private static FaceLightField field(float[] brightness, int[] lightmap) {
        return FaceLightField.of(
                quad(new float[][] {{0, 0}, {1, 0}, {1, 1}, {0, 1}}), brightness, lightmap, 1, 1, 1);
    }

    @Test
    void cornerQueriesReturnTheCapturedCornerValues() {
        float[] brightness = {0.2F, 0.4F, 0.8F, 0.6F};
        int[] lightmap = {15 << 20, 15 << 20 | 4 << 4, 13 << 20 | 4 << 4, 13 << 20};
        FaceLightField f = field(brightness, lightmap);
        assertEquals(0.2F, f.brightness(0, 0), 1e-6F);
        assertEquals(0.4F, f.brightness(1, 0), 1e-6F);
        assertEquals(0.8F, f.brightness(1, 1), 1e-6F);
        assertEquals(0.6F, f.brightness(0, 1), 1e-6F);
        assertEquals(lightmap[0], f.lightmap(0, 0));
        assertEquals(lightmap[2], f.lightmap(1, 1));
    }

    @Test
    void edgeAndCenterQueriesInterpolateTheCorners() {
        FaceLightField f = field(new float[] {0.2F, 0.4F, 0.8F, 0.6F}, new int[4]);
        // A sliver corner landing mid-edge must read the edge average, whichever sliver asks.
        assertEquals(0.3F, f.brightness(0.5F, 0), 1e-6F);
        assertEquals(0.7F, f.brightness(0.5F, 1), 1e-6F);
        assertEquals(0.4F, f.brightness(0, 0.5F), 1e-6F);
        assertEquals(0.6F, f.brightness(1, 0.5F), 1e-6F);
        assertEquals(0.5F, f.brightness(0.5F, 0.5F), 1e-6F);
    }

    @Test
    void lightmapChannelsInterpolateIndependently() {
        FaceLightField f = field(new float[4], new int[] {15 << 20, 15 << 20, 13 << 20 | 4 << 4, 13 << 20 | 4 << 4});
        assertEquals(14 << 20 | 2 << 4, f.lightmap(0.5F, 0.5F));
    }

    @Test
    void flatUvAxisAveragesAcrossIt() {
        FaceLightField f = FaceLightField.of(
                quad(new float[][] {{0.5F, 0}, {0.5F, 0}, {0.5F, 1}, {0.5F, 1}}),
                new float[] {0.2F, 0.6F, 1.0F, 0.4F}, new int[4], 1, 1, 1);
        assertEquals(0.4F, f.brightness(0.5F, 0), 1e-6F);
        assertEquals(0.7F, f.brightness(0.5F, 1), 1e-6F);
        assertEquals(0.55F, f.brightness(0.5F, 0.5F), 1e-6F);
    }

    @Test
    void containmentMatchesTheSourceQuadRectOnly() {
        FaceLightField f = FaceLightField.of(
                quad(new float[][] {{0, 0}, {0.5F, 0}, {0.5F, 0.5F}, {0, 0.5F}}),
                new float[4], new int[4], 1, 1, 1);
        assertTrue(f.contains(0.25F, 0.25F));
        assertTrue(f.contains(0.5F, 0.5F));
        assertFalse(f.contains(0.6F, 0.25F));
        assertFalse(f.contains(0.25F, -0.01F));
    }
}

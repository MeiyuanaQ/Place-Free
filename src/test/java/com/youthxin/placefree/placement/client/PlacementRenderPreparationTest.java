package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Deterministic coordinate regression for the two-part model's pure quad translation helper
 * ({@code PlacementRenderPreparation.translatedQuad}): the second part's quads move by the part
 * offset while every other field and vertex component stays verbatim. The model wrapper itself
 * reads the block dispatcher and cannot run headless.
 */
class PlacementRenderPreparationTest {
    private static final float DELTA = 1.0E-5F;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void doorUpperHalfShiftsOneBlockUp() {
        BakedQuad quad = quad(new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}});
        BakedQuad out = PlacementRenderPreparation.translatedQuad(quad, new Vec3(0.0, 1.0, 0.0));
        assertPosition(out, 0, 0.0F, 1.0F, 0.0F);
        assertPosition(out, 1, 1.0F, 1.0F, 0.0F);
        assertPosition(out, 2, 1.0F, 2.0F, 0.0F);
        assertPosition(out, 3, 0.0F, 2.0F, 0.0F);
    }

    @Test
    void bedHeadShiftsAlongFacingNormal() {
        BakedQuad quad = quad(new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}});
        BakedQuad out = PlacementRenderPreparation.translatedQuad(quad, new Vec3(0.0, 0.0, 1.0));
        assertPosition(out, 0, 0.0F, 0.0F, 1.0F);
        assertPosition(out, 2, 1.0F, 0.0F, 2.0F);
    }

    @Test
    void fractionalOffsetMovesEveryAxis() {
        BakedQuad quad = quad(new float[][] {{0.25F, 0.5F, 0.75F}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}});
        BakedQuad out = PlacementRenderPreparation.translatedQuad(quad, new Vec3(0.5, -0.25, 1.5));
        assertPosition(out, 0, 0.75F, 0.25F, 2.25F);
        assertPosition(out, 1, 1.5F, -0.25F, 1.5F);
    }

    @Test
    void keepsMetadataAndUntouchedVertexComponents() {
        BakedQuad quad = new BakedQuad(
                vertices(new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}}),
                2, Direction.SOUTH, null, false, false);
        BakedQuad out = PlacementRenderPreparation.translatedQuad(quad, new Vec3(0.0, 1.0, 0.0));
        assertEquals(2, out.getTintIndex());
        assertSame(Direction.SOUTH, out.getDirection());
        assertNull(out.getSprite());
        assertFalse(out.isShade());
        assertFalse(out.hasAmbientOcclusion());
        int[] src = quad.getVertices();
        int[] dst = out.getVertices();
        for (int v = 0; v < 4; v++) {
            // Color, uv, lightmap and packed normal are carried over verbatim; only position moves.
            assertEquals(src[v * 8 + 3], dst[v * 8 + 3]);
            assertEquals(src[v * 8 + 4], dst[v * 8 + 4]);
            assertEquals(src[v * 8 + 5], dst[v * 8 + 5]);
            assertEquals(src[v * 8 + 6], dst[v * 8 + 6]);
            assertEquals(src[v * 8 + 7], dst[v * 8 + 7]);
        }
    }

    @Test
    void zeroOffsetCopiesWithoutMutatingTheSource() {
        BakedQuad quad = quad(new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}});
        int[] before = quad.getVertices().clone();
        BakedQuad out = PlacementRenderPreparation.translatedQuad(quad, Vec3.ZERO);
        assertPosition(out, 2, 1.0F, 1.0F, 0.0F);
        assertTrue(out.getVertices() != quad.getVertices(), "the helper must not alias the source array");
        for (int i = 0; i < before.length; i++) {
            assertEquals(before[i], quad.getVertices()[i], "the source quad stays untouched");
        }
    }

    private static void assertPosition(BakedQuad quad, int vertex, float x, float y, float z) {
        int[] vertices = quad.getVertices();
        assertEquals(x, Float.intBitsToFloat(vertices[vertex * 8]), DELTA);
        assertEquals(y, Float.intBitsToFloat(vertices[vertex * 8 + 1]), DELTA);
        assertEquals(z, Float.intBitsToFloat(vertices[vertex * 8 + 2]), DELTA);
    }

    private static BakedQuad quad(float[][] pos) {
        return new BakedQuad(vertices(pos), -1, Direction.SOUTH, null, true, true);
    }

    private static int[] vertices(float[][] pos) {
        int[] out = new int[32];
        for (int v = 0; v < 4; v++) {
            out[v * 8] = Float.floatToRawIntBits(pos[v][0]);
            out[v * 8 + 1] = Float.floatToRawIntBits(pos[v][1]);
            out[v * 8 + 2] = Float.floatToRawIntBits(pos[v][2]);
            out[v * 8 + 3] = -1;
            out[v * 8 + 4] = Float.floatToRawIntBits(0.1F * v);
            out[v * 8 + 5] = Float.floatToRawIntBits(0.2F * v);
            out[v * 8 + 6] = 0x00F000F0;
            out[v * 8 + 7] = 0x00010000;
        }
        return out;
    }
}

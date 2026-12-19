package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.Optional;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.Level;
import org.joml.Quaternionf;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Deterministic coordinate regression for the normalized quad capture's pure transform helper. The
 * full {@code captureNormalizedQuads} / {@code isFlat} paths read the Minecraft client singleton and
 * cannot run headless; the capture's vertex math is isolated in {@code transformQuadForCapture} and
 * exercised here with constructed quads and poses, including the {@code +0.5} corner-space shift,
 * scaled/rotated poses and normal reorientation. The foil-free capture stack copy is pure
 * component logic and is covered here too; the draw walk itself needs the client singleton.
 */
class ItemModelEngineTest {
    private static final float DELTA = 1.0E-4F;
    /** Byte-quantized normals carry at most 1/127 ~ 0.008 error per axis. */
    private static final float NORMAL_DELTA = 0.01F;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void identityPoseShiftsEveryAxisByHalf() {
        BakedQuad quad = quad(Direction.SOUTH, new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}}, 0);
        BakedQuad out = ItemModelEngine.transformQuadForCapture(quad, new PoseStack().last());
        assertPosition(out, 0, 0.5F, 0.5F, 0.5F);
        assertPosition(out, 1, 1.5F, 0.5F, 0.5F);
        assertPosition(out, 2, 1.5F, 1.5F, 0.5F);
        assertPosition(out, 3, 0.5F, 1.5F, 0.5F);
        // Zero baked normal falls back to the face direction (+Z), unchanged by the identity pose.
        assertNormal(out, 0, 0.0F, 0.0F, 1.0F);
    }

    @Test
    void uniformScaleScalesPositionsAndKeepsNormals() {
        PoseStack pose = new PoseStack();
        pose.scale(2.0F, 2.0F, 2.0F);
        BakedQuad quad = quad(Direction.SOUTH, new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}}, 0);
        BakedQuad out = ItemModelEngine.transformQuadForCapture(quad, pose.last());
        assertPosition(out, 0, 0.5F, 0.5F, 0.5F);
        assertPosition(out, 1, 2.5F, 0.5F, 0.5F);
        assertPosition(out, 2, 2.5F, 2.5F, 0.5F);
        assertPosition(out, 3, 0.5F, 2.5F, 0.5F);
        // Uniform scale leaves the normal matrix identity, so the unit face normal is preserved.
        assertNormal(out, 0, 0.0F, 0.0F, 1.0F);
    }

    @Test
    void translationShiftsPositions() {
        PoseStack pose = new PoseStack();
        pose.translate(0.25F, -0.5F, 1.0F);
        BakedQuad quad = quad(Direction.SOUTH, new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}}, 0);
        BakedQuad out = ItemModelEngine.transformQuadForCapture(quad, pose.last());
        assertPosition(out, 0, 0.75F, 0.0F, 1.5F);
        assertPosition(out, 2, 1.75F, 1.0F, 1.5F);
        assertNormal(out, 0, 0.0F, 0.0F, 1.0F);
    }

    @Test
    void halfTurnRotatesPositionsAndNormals() {
        PoseStack pose = new PoseStack();
        pose.mulPose(new Quaternionf().rotationY((float) Math.PI));
        BakedQuad quad = quad(Direction.SOUTH, new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}}, 0);
        BakedQuad out = ItemModelEngine.transformQuadForCapture(quad, pose.last());
        // 180 degrees about Y: (x, y, z) -> (-x, y, -z), then the +0.5 corner shift.
        assertPosition(out, 0, 0.5F, 0.5F, 0.5F);
        assertPosition(out, 1, -0.5F, 0.5F, 0.5F);
        assertPosition(out, 2, -0.5F, 0.5F, -0.5F);
        assertPosition(out, 3, 0.5F, 0.5F, -0.5F);
        // The +Z face normal turns to -Z.
        assertNormal(out, 0, 0.0F, 0.0F, -1.0F);
    }

    @Test
    void nonUniformScaleReorientsBakedNormal() {
        PoseStack pose = new PoseStack();
        pose.scale(2.0F, 1.0F, 1.0F);
        // A baked (1, 1, 0) normal: the inverse-transpose normal matrix diag(0.5, 1, 1) tilts it
        // toward +Y, and the helper renormalizes before repacking.
        BakedQuad quad = quad(Direction.UP, new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}},
                packNormal(127, 127, 0));
        BakedQuad out = ItemModelEngine.transformQuadForCapture(quad, pose.last());
        float length = (float) Math.sqrt(0.5 * 0.5 + 1.0);
        assertNormal(out, 0, 0.5F / length, 1.0F / length, 0.0F);
    }

    @Test
    void bakedNormalWinsOverFaceFallback() {
        // Direction UP would fall back to +Y, but a non-zero baked +X normal must be used instead.
        BakedQuad quad = quad(Direction.UP, new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}},
                packNormal(127, 0, 0));
        BakedQuad out = ItemModelEngine.transformQuadForCapture(quad, new PoseStack().last());
        assertNormal(out, 0, 1.0F, 0.0F, 0.0F);
    }

    @Test
    void keepsMetadataAndUntouchedVertexComponents() {
        BakedQuad quad = new BakedQuad(vertices(new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}}, 0),
                2, Direction.SOUTH, null, false, false);
        BakedQuad out = ItemModelEngine.transformQuadForCapture(quad, new PoseStack().last());
        assertEquals(2, out.getTintIndex());
        assertSame(Direction.SOUTH, out.getDirection());
        assertNull(out.getSprite());
        assertFalse(out.isShade());
        assertFalse(out.hasAmbientOcclusion());
        int[] src = quad.getVertices();
        int[] dst = out.getVertices();
        for (int v = 0; v < 4; v++) {
            // Color, uv and lightmap ints are carried over verbatim; only position and normal change.
            assertEquals(src[v * 8 + 3], dst[v * 8 + 3]);
            assertEquals(src[v * 8 + 4], dst[v * 8 + 4]);
            assertEquals(src[v * 8 + 5], dst[v * 8 + 5]);
            assertEquals(src[v * 8 + 6], dst[v * 8 + 6]);
        }
    }

    @Test
    void isFlatGuardsRejectNullLevelAndEmptyStack() {
        assertFalse(ItemModelEngine.isFlat(ItemStack.EMPTY, null));
        assertFalse(ItemModelEngine.isFlat(new ItemStack(Items.APPLE), null));
    }

    @Test
    void withoutFoilSuppressesComponentAndOverrideGlint() {
        // Enchanted book glint comes from the default ENCHANTMENT_GLINT_OVERRIDE component, not
        // from enchantments: removing STORED_ENCHANTMENTS alone would leave it foiling.
        ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
        assertTrue(book.hasFoil());
        ItemStack capturedBook = ItemModelEngine.withoutFoil(book);
        assertFalse(capturedBook.hasFoil());
        assertSame(Items.ENCHANTED_BOOK, capturedBook.getItem());
        assertEquals(1, capturedBook.getCount());
        assertTrue(book.hasFoil());

        // Lodestone compass glint comes from CompassItem.isFoil reading LODESTONE_TRACKER; the
        // tracker also selects the lodestone model, so the copy must keep it.
        ItemStack compass = new ItemStack(Items.COMPASS);
        compass.set(DataComponents.LODESTONE_TRACKER,
                new LodestoneTracker(Optional.of(GlobalPos.of(Level.OVERWORLD, BlockPos.ZERO)), true));
        assertTrue(compass.hasFoil());
        ItemStack capturedCompass = ItemModelEngine.withoutFoil(compass);
        assertFalse(capturedCompass.hasFoil());
        assertTrue(capturedCompass.has(DataComponents.LODESTONE_TRACKER));
        assertTrue(compass.hasFoil());
    }

    private static void assertPosition(BakedQuad quad, int vertex, float x, float y, float z) {
        int[] xOut = quad.getVertices();
        assertEquals(x, Float.intBitsToFloat(xOut[vertex * 8]), DELTA);
        assertEquals(y, Float.intBitsToFloat(xOut[vertex * 8 + 1]), DELTA);
        assertEquals(z, Float.intBitsToFloat(xOut[vertex * 8 + 2]), DELTA);
    }

    private static void assertNormal(BakedQuad quad, int vertex, float x, float y, float z) {
        int packed = quad.getVertices()[vertex * 8 + 7];
        assertEquals(x, (byte) (packed & 0xFF) / 127.0F, NORMAL_DELTA);
        assertEquals(y, (byte) ((packed >> 8) & 0xFF) / 127.0F, NORMAL_DELTA);
        assertEquals(z, (byte) ((packed >> 16) & 0xFF) / 127.0F, NORMAL_DELTA);
    }

    private static int packNormal(int x, int y, int z) {
        return (x & 0xFF) | ((y & 0xFF) << 8) | ((z & 0xFF) << 16);
    }

    private static BakedQuad quad(Direction direction, float[][] pos, int packedNormal) {
        return new BakedQuad(vertices(pos, packedNormal), -1, direction, null, true, true);
    }

    private static int[] vertices(float[][] pos, int packedNormal) {
        int[] xOut = new int[32];
        for (int v = 0; v < 4; v++) {
            xOut[v * 8] = Float.floatToRawIntBits(pos[v][0]);
            xOut[v * 8 + 1] = Float.floatToRawIntBits(pos[v][1]);
            xOut[v * 8 + 2] = Float.floatToRawIntBits(pos[v][2]);
            xOut[v * 8 + 3] = -1;
            xOut[v * 8 + 4] = Float.floatToRawIntBits(0.1F * v);
            xOut[v * 8 + 5] = Float.floatToRawIntBits(0.2F * v);
            xOut[v * 8 + 6] = 0x00F000F0;
            xOut[v * 8 + 7] = packedNormal;
        }
        return xOut;
    }
}

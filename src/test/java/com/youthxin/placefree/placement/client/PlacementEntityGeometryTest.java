package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import org.joml.Quaternionf;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Deterministic headless regression for the ModelPart quad capture: a single 8x8x8 cube baked
 * from a 64x64 LayerDefinition at texOffs(0,0), so every face's vanilla positions and source UVs
 * are known constants. The UV-function seam stands in for the atlas sprite; no mock framework.
 */
class PlacementEntityGeometryTest {
    private static final float DELTA = 1.0E-5F;
    private static final int COLOR = 0x80FF8040;
    /** Cube.compile emits faces in this fixed order regardless of the visible-face set. */
    private static final Direction[] FACE_ORDER = {
        Direction.DOWN, Direction.UP, Direction.WEST, Direction.NORTH, Direction.EAST, Direction.SOUTH
    };

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void identityPoseKeepsVanillaCoordinatesAndRemapsUvs() {
        List<BakedQuad> quads = PlacementEntityGeometry.capture(cubePart(), new PoseStack(), null,
                u -> u * 0.5F + 0.125F, v -> v * 0.25F + 0.5F, COLOR);
        assertEquals(6, quads.size());
        for (int i = 0; i < FACE_ORDER.length; i++) {
            assertEquals(FACE_ORDER[i], quads.get(i).getDirection());
        }
        BakedQuad down = quads.get(0);
        // Vanilla 1/16 local corners of the DOWN face, no +0.5 corner shift.
        assertPosition(down, 0, 0.25F, -0.25F, 0.25F);
        assertPosition(down, 1, -0.25F, -0.25F, 0.25F);
        assertPosition(down, 2, -0.25F, -0.25F, -0.25F);
        assertPosition(down, 3, 0.25F, -0.25F, -0.25F);
        // Source DOWN UVs (16/64,0),(8/64,0),(8/64,8/64),(16/64,8/64) through the affine mappers.
        assertUv(down, 0, 0.25F, 0.5F);
        assertUv(down, 1, 0.1875F, 0.5F);
        assertUv(down, 2, 0.1875F, 0.53125F);
        assertUv(down, 3, 0.25F, 0.53125F);
        int[] vertices = down.getVertices();
        assertEquals(COLOR, vertices[IQuadTransformer.COLOR]);
        assertEquals(0x00F000F0, vertices[IQuadTransformer.UV2]);
        assertEquals(-1, down.getTintIndex());
        assertTrue(down.isShade());
        assertTrue(down.hasAmbientOcclusion());
        assertNull(down.getSprite());
        assertNormal(down, 0, 0.0F, -1.0F, 0.0F);
    }

    @Test
    void translatedPoseMovesPositionsWithoutCornerShift() {
        PoseStack pose = new PoseStack();
        pose.translate(1.5F, -2.0F, 0.25F);
        List<BakedQuad> quads = capture(cubePart(), pose);
        assertPosition(quads.get(0), 0, 1.75F, -2.25F, 0.5F);
        assertPosition(quads.get(0), 2, 1.25F, -2.25F, 0.0F);
        // Identity mappers keep the source-normalized UVs verbatim.
        assertUv(quads.get(0), 0, 0.25F, 0.0F);
    }

    @Test
    void rotatedPoseTransformsPositionsNormalsAndDirection() {
        PoseStack pose = new PoseStack();
        pose.mulPose(new Quaternionf().rotationY((float) (Math.PI / 2.0)));
        List<BakedQuad> quads = capture(cubePart(), pose);
        BakedQuad east = quads.get(4);
        // +Y 90 degrees maps (x,y,z) to (z,y,-x); the EAST normal (1,0,0) becomes NORTH.
        assertEquals(Direction.NORTH, east.getDirection());
        assertPosition(east, 0, 0.25F, -0.25F, -0.25F);
        assertPosition(east, 1, -0.25F, -0.25F, -0.25F);
        assertPosition(east, 2, -0.25F, 0.25F, -0.25F);
        assertPosition(east, 3, 0.25F, 0.25F, -0.25F);
        assertNormal(east, 0, 0.0F, 0.0F, -1.0F);
        // The DOWN normal is invariant under a Y rotation.
        assertEquals(Direction.DOWN, quads.get(0).getDirection());
        assertNormal(quads.get(0), 0, 0.0F, -1.0F, 0.0F);
    }

    @Test
    void nonUniformScaleRenormalizesNormals() {
        PoseStack pose = new PoseStack();
        pose.scale(2.0F, 1.0F, 1.0F);
        List<BakedQuad> quads = capture(cubePart(), pose);
        BakedQuad east = quads.get(4);
        assertPosition(east, 0, 0.5F, -0.25F, 0.25F);
        // The normal matrix halves the EAST normal; capture must renormalize before packing.
        assertNormal(east, 0, 1.0F, 0.0F, 0.0F);
        assertEquals(Direction.EAST, east.getDirection());
    }

    @Test
    void invisiblePartCapturesNothing() {
        ModelPart part = cubePart();
        part.visible = false;
        assertTrue(capture(part, new PoseStack()).isEmpty());
    }

    @Test
    void skipDrawOmitsOwnCubesButKeepsChildren() {
        ModelPart root = rootWithChild();
        root.skipDraw = true;
        List<BakedQuad> quads = capture(root, new PoseStack());
        assertEquals(6, quads.size());
        // Only the child's cube remains, shifted by its own 16/16 pose offset.
        assertPosition(quads.get(0), 0, 1.25F, -0.25F, 0.25F);
    }

    @Test
    void childPoseStacksOnParentAndInvisibleChildIsSkipped() {
        ModelPart root = rootWithChild();
        List<BakedQuad> quads = capture(root, new PoseStack());
        assertEquals(12, quads.size());
        assertPosition(quads.get(0), 0, 0.25F, -0.25F, 0.25F);
        assertPosition(quads.get(6), 0, 1.25F, -0.25F, 0.25F);
        root.getChild("child").visible = false;
        assertEquals(6, capture(root, new PoseStack()).size());
    }

    @Test
    void capturedListAndVertexDataAreImmutableSnapshots() {
        ModelPart part = cubePart();
        List<BakedQuad> quads = capture(part, new PoseStack());
        assertThrows(UnsupportedOperationException.class, () -> quads.add(quads.get(0)));
        int[] before = quads.get(0).getVertices().clone();
        part.setPos(100.0F, 100.0F, 100.0F);
        part.setRotation(1.0F, 1.0F, 1.0F);
        part.visible = false;
        assertArrayEquals(before, quads.get(0).getVertices());
        part.visible = true;
        part.setPos(0.0F, 0.0F, 0.0F);
        part.setRotation(0.0F, 0.0F, 0.0F);
        List<BakedQuad> again = capture(part, new PoseStack());
        assertNotSame(quads.get(0).getVertices(), again.get(0).getVertices());
        assertArrayEquals(before, again.get(0).getVertices());
    }

    /** Root cube plus a child cube offset one block along +X, sharing the same geometry. */
    private static ModelPart rootWithChild() {
        ModelPart child = cubePart();
        child.setPos(16.0F, 0.0F, 0.0F);
        return new ModelPart(List.of(cube()), Map.of("child", child));
    }

    private static List<BakedQuad> capture(ModelPart part, PoseStack pose) {
        return PlacementEntityGeometry.capture(part, pose, null,
                u -> u, u -> u, COLOR);
    }

    private static ModelPart cubePart() {
        MeshDefinition mesh = new MeshDefinition();
        mesh.getRoot().addOrReplaceChild("cube",
                CubeListBuilder.create().texOffs(0, 0)
                        .addBox(-4.0F, -4.0F, -4.0F, 8.0F, 8.0F, 8.0F),
                PartPose.ZERO);
        return LayerDefinition.create(mesh, 64, 64).bakeRoot();
    }

    private static ModelPart.Cube cube() {
        return new ModelPart.Cube(0, 0, -4.0F, -4.0F, -4.0F, 8.0F, 8.0F, 8.0F,
                0.0F, 0.0F, 0.0F, false, 64.0F, 64.0F, EnumSet.allOf(Direction.class));
    }

    private static void assertPosition(BakedQuad quad, int vertex, float x, float y, float z) {
        int[] vertices = quad.getVertices();
        int base = vertex * IQuadTransformer.STRIDE + IQuadTransformer.POSITION;
        assertEquals(x, Float.intBitsToFloat(vertices[base]), DELTA);
        assertEquals(y, Float.intBitsToFloat(vertices[base + 1]), DELTA);
        assertEquals(z, Float.intBitsToFloat(vertices[base + 2]), DELTA);
    }

    private static void assertUv(BakedQuad quad, int vertex, float u, float v) {
        int[] vertices = quad.getVertices();
        int base = vertex * IQuadTransformer.STRIDE + IQuadTransformer.UV0;
        assertEquals(u, Float.intBitsToFloat(vertices[base]), DELTA);
        assertEquals(v, Float.intBitsToFloat(vertices[base + 1]), DELTA);
    }

    private static void assertNormal(BakedQuad quad, int vertex, float x, float y, float z) {
        int packed = quad.getVertices()[vertex * IQuadTransformer.STRIDE + IQuadTransformer.NORMAL];
        assertEquals(x, (byte) (packed & 0xFF) / 127.0F, DELTA);
        assertEquals(y, (byte) ((packed >> 8) & 0xFF) / 127.0F, DELTA);
        assertEquals(z, (byte) ((packed >> 16) & 0xFF) / 127.0F, DELTA);
    }
}

package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.neoforged.neoforge.client.model.IQuadTransformer;

/**
 * Captures a posed {@link ModelPart} as block-format {@link BakedQuad}s for section baking. The
 * input pose already carries the model family's placement; output positions keep the vanilla
 * 1/16 local coordinates with no extra corner shift. Source-texture normalized UVs are remapped
 * onto the block atlas sprite. Every quad is un-tinted ({@code tintIndex=-1}), shaded and
 * ambient-occluded; normals arrive pose-transformed from {@code ModelPart.Cube.compile} and are
 * renormalized before packing, and the quad direction is the nearest axis of that normal.
 *
 * <p>{@code ModelPart.render} does the walking, so {@code visible}, {@code skipDraw} and the
 * child hierarchy behave exactly as in vanilla drawing. The returned list and every vertex array
 * are fresh copies: later edits to the source part never reach a captured quad.
 */
final class PlacementEntityGeometry {
    @FunctionalInterface
    interface UvMapper {
        float applyAsFloat(float value);
    }

    private PlacementEntityGeometry() {
    }

    static List<BakedQuad> capture(ModelPart part, PoseStack pose, TextureAtlasSprite sprite, int color) {
        return capture(part, pose, sprite, sprite::getU, sprite::getV, color);
    }

    /** Test seam: the UV mappers stand in for the atlas sprite's {@code getU}/{@code getV}. */
    static List<BakedQuad> capture(
            ModelPart part, PoseStack pose, @Nullable TextureAtlasSprite sprite,
            UvMapper uMap, UvMapper vMap, int color) {
        QuadRecorder recorder = new QuadRecorder(sprite, uMap, vMap);
        part.render(pose, recorder, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, color);
        return List.copyOf(recorder.quads);
    }

    /**
     * Collects the four-vertex polygons {@code ModelPart.Cube.compile} emits through the
     * twelve-argument {@code addVertex} into block-format quads. The primitive setters stay
     * no-ops: ModelPart never decomposes into them (same contract as ItemModelEngine's
     * QuadRecorder). Light and overlay are baked full-bright/no-overlay; the section renderer's
     * lighting pass owns the final values.
     */
    private static final class QuadRecorder implements VertexConsumer {
        final List<BakedQuad> quads = new ArrayList<>();
        @Nullable
        private final TextureAtlasSprite sprite;
        private final UvMapper uMap;
        private final UvMapper vMap;
        private final int[] vertices = new int[IQuadTransformer.STRIDE * 4];
        private int count;
        private float faceNormalX;
        private float faceNormalY;
        private float faceNormalZ;

        QuadRecorder(@Nullable TextureAtlasSprite sprite, UvMapper uMap, UvMapper vMap) {
            this.sprite = sprite;
            this.uMap = uMap;
            this.vMap = vMap;
        }

        @Override
        public void addVertex(
                float x, float y, float z, int color, float u, float v,
                int packedOverlay, int packedLight, float normalX, float normalY, float normalZ) {
            int base = count * IQuadTransformer.STRIDE;
            vertices[base + IQuadTransformer.POSITION] = Float.floatToRawIntBits(x);
            vertices[base + IQuadTransformer.POSITION + 1] = Float.floatToRawIntBits(y);
            vertices[base + IQuadTransformer.POSITION + 2] = Float.floatToRawIntBits(z);
            vertices[base + IQuadTransformer.COLOR] = color;
            vertices[base + IQuadTransformer.UV0] = Float.floatToRawIntBits(uMap.applyAsFloat(u));
            vertices[base + IQuadTransformer.UV0 + 1] = Float.floatToRawIntBits(vMap.applyAsFloat(v));
            vertices[base + IQuadTransformer.UV2] = packedLight;
            float length = (float) Math.sqrt(normalX * normalX + normalY * normalY + normalZ * normalZ);
            if (length > 1.0E-8F) {
                normalX /= length;
                normalY /= length;
                normalZ /= length;
            }
            vertices[base + IQuadTransformer.NORMAL] = (Math.round(normalX * 127.0F) & 0xFF)
                    | ((Math.round(normalY * 127.0F) & 0xFF) << 8)
                    | ((Math.round(normalZ * 127.0F) & 0xFF) << 16);
            if (count == 0) {
                // All four vertices of a polygon share one transformed normal; the first names the face.
                this.faceNormalX = normalX;
                this.faceNormalY = normalY;
                this.faceNormalZ = normalZ;
            }
            if (++count == 4) {
                quads.add(new BakedQuad(vertices.clone(), -1,
                        Direction.getNearest(this.faceNormalX, this.faceNormalY, this.faceNormalZ),
                        sprite, true, true));
                count = 0;
            }
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }
    }
}

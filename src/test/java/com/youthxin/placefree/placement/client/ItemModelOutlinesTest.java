package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ItemModelOutlinesTest {
    private static final float DELTA = 1.0E-4F;

    private final List<NativeImage> images = new ArrayList<>();
    private final List<SpriteContents> spriteContents = new ArrayList<>();

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @AfterEach
    void cleanUp() {
        for (SpriteContents contents : spriteContents) {
            contents.close();
        }
        for (NativeImage image : images) {
            image.close();
        }
        spriteContents.clear();
        images.clear();
        ItemModelShape.clearCache();
        ItemModelQuads.clearCache();
        ItemModelOutlines.clearCache();
    }

    @Test
    void generatedSpriteOutlineUsesAlphaSilhouetteWithoutSideStripLines() throws Exception {
        TextureAtlasSprite sprite = cornerCutoutSprite();
        BakedModel model = generatedModel(sprite, true, true);
        withModel(model, level -> {
            ItemStack stack = new ItemStack(Items.APPLE);
            ItemGeometry geometry = ItemModelEngine.measure(stack, level);
            assertNotNull(geometry);
            ItemPlacement placement = new ItemPlacement(
                    new PlacementPos(0, 0, 0), stack, PlacementTransform.IDENTITY, geometry);
            List<BakedQuad> quads = ItemModelEngine.captureNormalizedQuads(placement, level);

            ItemOutlineGeometry legacySides = ItemOutlineGeometry.fromQuads(quads, true);
            assertTrue(legacySides.segments().stream().anyMatch(s -> Math.abs(s.z1() - s.z2()) > DELTA),
                    "fixture side strips contribute depth-running edges on the legacy path");
            assertTrue(legacySides.segments().stream().anyMatch(this::inInteriorStripRegion),
                    "fixture interior side strips contribute interior lines on the legacy path");

            ItemOutlineGeometry outline = ItemModelOutlines.get(placement, level);
            assertNotNull(outline);
            assertFalse(outline.isEmpty());
            assertTrue(outline.segments().stream().allMatch(s -> Math.abs(s.z1() - s.z2()) < DELTA),
                    "alpha outline stays in the carrier Z planes instead of drawing side strips");
            assertTrue(outline.segments().stream().noneMatch(this::inInteriorStripRegion),
                    "outline omits interior side-strip lines");
            assertTrue(hasUndirectedXyEdge(outline.segments(), -0.5F, 0.0F, 0.0F, 0.0F),
                    "alpha cutout edge at local y=0 is present");
            return null;
        });
    }

    @Test
    void generatedSpriteAlphaFailureKeepsLegacySideStripOutline() throws Exception {
        TextureAtlasSprite sprite = cornerCutoutSprite();
        BakedModel model = generatedModel(sprite, false, true);
        withModel(model, level -> {
            ItemStack stack = new ItemStack(Items.APPLE);
            ItemGeometry geometry = ItemModelEngine.measure(stack, level);
            assertNotNull(geometry);
            ItemPlacement placement = new ItemPlacement(
                    new PlacementPos(0, 0, 0), stack, PlacementTransform.IDENTITY, geometry);
            List<BakedQuad> quads = ItemModelEngine.captureNormalizedQuads(placement, level);

            ItemOutlineGeometry legacy = ItemOutlineGeometry.fromQuads(quads, true);
            assertFalse(legacy.isEmpty());
            ItemOutlineGeometry outline = ItemModelOutlines.get(placement, level);
            assertEquals(new HashSet<>(legacy.segments()), new HashSet<>(outline.segments()));
            return null;
        });
    }

    @Test
    void nonGeneratedModelKeepsFeatureOutlineFallback() throws Exception {
        BakedModel model = solidCubeModel();
        withModel(model, level -> {
            ItemStack stack = new ItemStack(Items.APPLE);
            ItemGeometry geometry = ItemModelEngine.measure(stack, level);
            assertNotNull(geometry);
            ItemPlacement placement = new ItemPlacement(
                    new PlacementPos(0, 0, 0), stack, PlacementTransform.IDENTITY, geometry);
            List<BakedQuad> quads = ItemModelEngine.captureNormalizedQuads(placement, level);

            ItemOutlineGeometry expected = ItemOutlineGeometry.fromQuads(quads, false);
            assertFalse(expected.isEmpty());
            ItemOutlineGeometry outline = ItemModelOutlines.get(placement, level);
            assertEquals(new HashSet<>(expected.segments()), new HashSet<>(outline.segments()));
            return null;
        });
    }

    private boolean inInteriorStripRegion(ItemOutlineGeometry.Segment s) {
        float mx = (s.x1() + s.x2()) * 0.5F;
        float my = (s.y1() + s.y2()) * 0.5F;
        return mx > 0.05F && mx < 0.45F && my > -0.45F && my < -0.05F;
    }

    private static boolean hasUndirectedXyEdge(List<ItemOutlineGeometry.Segment> segments,
            float x1, float y1, float x2, float y2) {
        for (ItemOutlineGeometry.Segment s : segments) {
            boolean forward = Math.abs(s.x1() - x1) < DELTA && Math.abs(s.y1() - y1) < DELTA
                    && Math.abs(s.x2() - x2) < DELTA && Math.abs(s.y2() - y2) < DELTA;
            boolean backward = Math.abs(s.x1() - x2) < DELTA && Math.abs(s.y1() - y2) < DELTA
                    && Math.abs(s.x2() - x1) < DELTA && Math.abs(s.y2() - y1) < DELTA;
            if ((forward || backward) && Math.abs(s.z1() - s.z2()) < DELTA) {
                return true;
            }
        }
        return false;
    }

    private TextureAtlasSprite cornerCutoutSprite() {
        NativeImage image = new NativeImage(16, 16, true);
        images.add(image);
        SpriteContents contents = new SpriteContents(
                ResourceLocation.parse("placefree:test/outline_corner"), new FrameSize(16, 16), image,
                ResourceMetadata.EMPTY);
        spriteContents.add(contents);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int alpha = x < 8 && y < 8 ? 0 : 255;
                image.setPixelRGBA(x, y, (alpha << 24) | 0x00FFFFFF);
            }
        }
        return new TextureAtlasSprite(
                TextureAtlas.LOCATION_BLOCKS, contents, 256, 256, 64, 32) {
        };
    }

    private static BakedModel generatedModel(TextureAtlasSprite sprite, boolean fullUvZ, boolean extraInteriorStrips) {
        List<BakedQuad> all = new ArrayList<>();
        float z0 = 0.49F;
        float z1 = 0.53F;
        all.add(spriteQuad(Direction.NORTH,
                new float[][] {{1, 1, z0}, {1, 0, z0}, {0, 0, z0}, {0, 1, z0}},
                fullUvZ ? new float[][] {{1, 0}, {1, 1}, {0, 1}, {0, 0}} : new float[][] {{0.4F, 0}, {0.4F, 1}, {0, 1}, {0, 0}},
                sprite));
        all.add(spriteQuad(Direction.SOUTH,
                new float[][] {{0, 1, z1}, {0, 0, z1}, {1, 0, z1}, {1, 1, z1}},
                fullUvZ ? new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}} : new float[][] {{0, 0}, {0, 1}, {0.5F, 1}, {0.5F, 0}},
                sprite));
        Direction[] cycle = {Direction.UP, Direction.DOWN, Direction.WEST, Direction.EAST};
        for (int i = 0; i < 16; i++) {
            Direction side = cycle[i % cycle.length];
            float[][] pos = switch (side) {
                case UP -> new float[][] {{0, 1, z0}, {1, 1, z0}, {1, 1, z1}, {0, 1, z1}};
                case DOWN -> new float[][] {{0, 0, z0}, {1, 0, z0}, {1, 0, z1}, {0, 0, z1}};
                case WEST -> new float[][] {{0, 0, z0}, {0, 1, z0}, {0, 1, z1}, {0, 0, z1}};
                default -> new float[][] {{1, 0, z0}, {1, 1, z0}, {1, 1, z1}, {1, 0, z1}};
            };
            all.add(spriteQuad(side, pos,
                    new float[][] {{0, 0}, {0.5F, 0}, {0.5F, 1}, {0, 1}}, sprite));
        }
        if (extraInteriorStrips) {
            for (float y = 0.1F; y <= 0.2F; y += 0.05F) {
                all.add(spriteQuad(Direction.EAST,
                        new float[][] {{0.7F, y, z0}, {0.7F, y + 0.03F, z0},
                                {0.7F, y + 0.03F, z1}, {0.7F, y, z1}},
                        new float[][] {{0, 0}, {0.5F, 0}, {0.5F, 1}, {0, 1}}, sprite));
            }
        }
        return modelOf(all, false);
    }

    private static BakedModel solidCubeModel() {
        List<BakedQuad> all = new ArrayList<>();
        all.add(faceQuad(Direction.DOWN, new float[][] {{0, 0, 0}, {0, 0, 1}, {1, 0, 1}, {1, 0, 0}}));
        all.add(faceQuad(Direction.UP, new float[][] {{0, 1, 0}, {1, 1, 0}, {1, 1, 1}, {0, 1, 1}}));
        all.add(faceQuad(Direction.NORTH, new float[][] {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}}));
        all.add(faceQuad(Direction.SOUTH, new float[][] {{0, 0, 1}, {0, 1, 1}, {1, 1, 1}, {1, 0, 1}}));
        all.add(faceQuad(Direction.WEST, new float[][] {{0, 0, 0}, {0, 1, 0}, {0, 1, 1}, {0, 0, 1}}));
        all.add(faceQuad(Direction.EAST, new float[][] {{1, 0, 0}, {1, 0, 1}, {1, 1, 1}, {1, 1, 0}}));
        return modelOf(all, true);
    }

    private static BakedModel modelOf(List<BakedQuad> all, boolean gui3d) {
        return new BakedModel() {
            @Override
            public List<BakedQuad> getQuads(BlockState state, Direction side, RandomSource random) {
                return side == null ? all : List.of();
            }

            @Override
            public boolean useAmbientOcclusion() {
                return false;
            }

            @Override
            public boolean isGui3d() {
                return gui3d;
            }

            @Override
            public boolean usesBlockLight() {
                return false;
            }

            @Override
            public boolean isCustomRenderer() {
                return false;
            }

            @Override
            public TextureAtlasSprite getParticleIcon() {
                return null;
            }

            @Override
            public ItemOverrides getOverrides() {
                return ItemOverrides.EMPTY;
            }
        };
    }

    private static BakedQuad spriteQuad(Direction direction, float[][] positions,
            float[][] uvFractions, TextureAtlasSprite sprite) {
        int[] vertices = vertices(positions);
        for (int v = 0; v < 4; v++) {
            vertices[v * 8 + 4] = Float.floatToRawIntBits(sprite.getU(uvFractions[v][0]));
            vertices[v * 8 + 5] = Float.floatToRawIntBits(sprite.getV(uvFractions[v][1]));
        }
        return new BakedQuad(vertices, -1, direction, sprite, true, true);
    }

    private static BakedQuad faceQuad(Direction direction, float[][] positions) {
        return new BakedQuad(vertices(positions), -1, direction, null, true, true);
    }

    private static int[] vertices(float[][] positions) {
        int[] out = new int[32];
        for (int v = 0; v < 4; v++) {
            out[v * 8] = Float.floatToRawIntBits(positions[v][0]);
            out[v * 8 + 1] = Float.floatToRawIntBits(positions[v][1]);
            out[v * 8 + 2] = Float.floatToRawIntBits(positions[v][2]);
            out[v * 8 + 3] = -1;
            out[v * 8 + 4] = Float.floatToRawIntBits(0.1F * v);
            out[v * 8 + 5] = Float.floatToRawIntBits(0.2F * v);
            out[v * 8 + 6] = 0x00F000F0;
        }
        return out;
    }

    private static <T> T withModel(BakedModel model, Function<ClientLevel, T> action) throws Exception {
        Field instanceField = Minecraft.class.getDeclaredField("instance");
        instanceField.setAccessible(true);
        Field itemRendererField = Minecraft.class.getDeclaredField("itemRenderer");
        itemRendererField.setAccessible(true);
        Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);

        Minecraft previous = (Minecraft) instanceField.get(null);
        try {
            StaticModelItemRenderer renderer = (StaticModelItemRenderer) unsafe.allocateInstance(
                    StaticModelItemRenderer.class);
            renderer.model = model;
            Minecraft minecraft = (Minecraft) unsafe.allocateInstance(Minecraft.class);
            itemRendererField.set(minecraft, renderer);
            instanceField.set(null, minecraft);
            ClientLevel level = (ClientLevel) unsafe.allocateInstance(ClientLevel.class);
            return action.apply(level);
        } finally {
            instanceField.set(null, previous);
        }
    }

    private static final class StaticModelItemRenderer extends ItemRenderer {
        private BakedModel model;

        private StaticModelItemRenderer() {
            super(null, null, null, null, null);
        }

        @Override
        public BakedModel getModel(ItemStack stack, Level level, net.minecraft.world.entity.LivingEntity entity, int seed) {
            return model;
        }

        @Override
        public void renderStatic(
                ItemStack stack, ItemDisplayContext context, int packedLight, int packedOverlay,
                PoseStack poseStack, MultiBufferSource buffers, Level level, int seed) {
            VertexConsumer consumer = buffers.getBuffer(RenderType.cutout());
            ItemTransform fixed = model.getTransforms().getTransform(context);
            PoseStack modelPose = new PoseStack();
            modelPose.translate(fixed.translation.x, fixed.translation.y, fixed.translation.z);
            modelPose.mulPose(new Quaternionf().rotationXYZ(
                    (float) Math.toRadians(fixed.rotation.x),
                    (float) Math.toRadians(fixed.rotation.y),
                    (float) Math.toRadians(fixed.rotation.z)));
            modelPose.scale(fixed.scale.x, fixed.scale.y, fixed.scale.z);
            modelPose.translate(-0.5F, -0.5F, -0.5F);
            Matrix4f modelMatrix = new Matrix4f(modelPose.last().pose());
            List<BakedQuad> quads = new ArrayList<>(model.getQuads(null, null, RandomSource.create(seed)));
            for (Direction side : Direction.values()) {
                quads.addAll(model.getQuads(null, side, RandomSource.create(seed)));
            }
            for (BakedQuad quad : quads) {
                int[] rebuilt = quad.getVertices().clone();
                Vector3f point = new Vector3f();
                for (int v = 0; v < 4; v++) {
                    modelMatrix.transformPosition(
                            Float.intBitsToFloat(rebuilt[v * 8]),
                            Float.intBitsToFloat(rebuilt[v * 8 + 1]),
                            Float.intBitsToFloat(rebuilt[v * 8 + 2]), point);
                    rebuilt[v * 8] = Float.floatToRawIntBits(point.x);
                    rebuilt[v * 8 + 1] = Float.floatToRawIntBits(point.y);
                    rebuilt[v * 8 + 2] = Float.floatToRawIntBits(point.z);
                }
                consumer.putBulkData(poseStack.last(),
                        new BakedQuad(rebuilt, quad.getTintIndex(), quad.getDirection(), quad.getSprite(),
                                quad.isShade(), quad.hasAmbientOcclusion()),
                        1.0F, 1.0F, 1.0F, 1.0F, packedLight, packedOverlay, false);
            }
        }
    }
}

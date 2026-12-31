package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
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

    @Test
    void measureGeneratesFiniteBoundedPickQuadsForMeasurableStaticItem() throws Exception {
        withMeasuredModel(measuredCubeModel(), level -> {
            ItemGeometry geometry = ItemModelEngine.measure(new ItemStack(Items.APPLE), level);

            assertNotNull(geometry);
            assertTrue(geometry.isValid());
            assertEquals(ItemGeometry.CURRENT_REVISION, geometry.revision());
            assertFalse(geometry.pickQuads().isEmpty());
            assertTrue(geometry.pickQuads().size() <= ItemGeometry.MAX_PICK_QUADS);
            for (ItemGeometry.PickQuad quad : geometry.pickQuads()) {
                for (Vec3 vertex : List.of(quad.a(), quad.b(), quad.c(), quad.d())) {
                    assertTrue(Double.isFinite(vertex.x) && Double.isFinite(vertex.y) && Double.isFinite(vertex.z));
                    assertTrue(Math.abs(vertex.x) <= ItemGeometry.MAX_HALF_EXTENT, "x bound " + vertex);
                    assertTrue(Math.abs(vertex.y) <= ItemGeometry.MAX_HALF_EXTENT, "y bound " + vertex);
                    assertTrue(Math.abs(vertex.z) <= ItemGeometry.MAX_HALF_EXTENT, "z bound " + vertex);
                }
            }
            return null;
        });
    }

    @Test
    void measureKeepsPickQuadsAtExactLimit() throws Exception {
        withMeasuredModel(measuredCubeModel(ItemGeometry.MAX_PICK_QUADS), level -> {
            ItemGeometry geometry = ItemModelEngine.measure(new ItemStack(Items.APPLE), level);

            assertNotNull(geometry);
            assertTrue(geometry.isValid());
            assertEquals(ItemGeometry.CURRENT_REVISION, geometry.revision());
            assertEquals(ItemGeometry.MAX_PICK_QUADS, geometry.pickQuads().size());
            return null;
        });
    }

    @Test
    void measureFallsBackToBoxOnlyAbovePickQuadLimit() throws Exception {
        ItemGeometry baseline = withMeasuredModel(measuredCubeModel(),
                level -> ItemModelEngine.measure(new ItemStack(Items.APPLE), level));
        assertNotNull(baseline);

        withMeasuredModel(measuredCubeModel(ItemGeometry.MAX_PICK_QUADS + 1), level -> {
            ItemGeometry geometry = ItemModelEngine.measure(new ItemStack(Items.APPLE), level);

            assertNotNull(geometry);
            assertTrue(geometry.isValid());
            assertEquals(ItemGeometry.CURRENT_REVISION, geometry.revision());
            assertTrue(geometry.pickQuads().isEmpty());
            assertEquals(baseline.halfExtents(), geometry.halfExtents());
            assertEquals(baseline.unit(), geometry.unit());
            return null;
        });
    }

    @Test
    void measureGeneratedSpriteExcludesTransparentCornerFromPickQuads() throws Exception {
        TextureAtlasSprite sprite = cornerCutoutSprite();
        withMeasuredModel(generatedSpriteModel(sprite, 24, true), level -> {
            ItemGeometry geometry = ItemModelEngine.measure(new ItemStack(Items.APPLE), level);

            assertNotNull(geometry);
            assertNotNull(ItemGeometry.sanitize(geometry));
            assertTrue(geometry.isValid());
            assertEquals(ItemGeometry.CURRENT_REVISION, geometry.revision());
            assertFalse(geometry.pickQuads().isEmpty());
            assertFalse(coversPoint(geometry.pickQuads(), -0.25, 0.25),
                    "transparent corner must not be pickable: " + geometry.pickQuads());
            assertTrue(coversPoint(geometry.pickQuads(), 0.25, -0.25),
                    "opaque body remains pickable");
            return null;
        });
    }

    @Test
    void measureGeneratedAxeLargeZFaceAboveRawQuadLimitStaysNonNull() throws Exception {
        TextureAtlasSprite sprite = cornerCutoutSprite();
        int sideQuads = ItemGeometry.MAX_PICK_QUADS + 12;
        withMeasuredModel(generatedSpriteModel(sprite, sideQuads, true), level -> {
            ItemStack stack = new ItemStack(Items.APPLE);
            ItemGeometry measured = ItemModelEngine.measure(stack, level);
            assertNotNull(measured);
            ItemPlacement probe = new ItemPlacement(
                    new PlacementPos(0, 0, 0), stack, PlacementTransform.IDENTITY, measured);
            assertTrue(ItemModelEngine.captureNormalizedQuadsUncached(probe, level).size()
                    > ItemGeometry.MAX_PICK_QUADS, "raw side strips exceed the static pick limit");

            assertNotNull(ItemGeometry.sanitize(measured));
            assertTrue(measured.isValid());
            assertEquals(ItemGeometry.CURRENT_REVISION, measured.revision());
            assertFalse(measured.pickQuads().isEmpty());
            assertTrue(measured.pickQuads().size() <= ItemGeometry.MAX_PICK_QUADS);
            assertFalse(coversPoint(measured.pickQuads(), -0.25, 0.25),
                    "alpha grid replaces the raw full-square Z faces");
            assertTrue(coversPoint(measured.pickQuads(), 0.25, -0.25));
            return null;
        });
    }

    @Test
    void measureGeneratedAlphaFailureKeepsStaticAndBoxOnlyFallbacks() throws Exception {
        TextureAtlasSprite sprite = cornerCutoutSprite();
        withMeasuredModel(generatedSpriteModel(sprite, 6, false), level -> {
            ItemGeometry geometry = ItemModelEngine.measure(new ItemStack(Items.APPLE), level);
            assertNotNull(geometry);
            assertEquals(ItemGeometry.CURRENT_REVISION, geometry.revision());
            assertEquals(8, geometry.pickQuads().size());
            return null;
        });

        withMeasuredModel(generatedSpriteModel(sprite, ItemGeometry.MAX_PICK_QUADS + 4, false), level -> {
            ItemGeometry geometry = ItemModelEngine.measure(new ItemStack(Items.APPLE), level);
            assertNotNull(geometry);
            assertEquals(ItemGeometry.CURRENT_REVISION, geometry.revision());
            assertTrue(geometry.pickQuads().isEmpty());
            return null;
        });
    }

    @Test
    void measureReturnsNullForCustomRendererAndNullLevel() throws Exception {
        withMeasuredModel(measuredCubeModel(6, true), level -> {
            assertNull(ItemModelEngine.measure(new ItemStack(Items.APPLE), level));
            assertNull(ItemModelEngine.measure(ItemStack.EMPTY, level));
            assertNull(ItemModelEngine.measure(new ItemStack(Items.APPLE), null));
            return null;
        });
    }

    private static <T> T withMeasuredModel(BakedModel model, Function<ClientLevel, T> action) throws Exception {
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

    private static BakedModel measuredCubeModel() {
        return measuredCubeModel(6, false);
    }

    private static BakedModel measuredCubeModel(int totalQuads) {
        return measuredCubeModel(totalQuads, false);
    }

    /**
     * Cube faces in [0.25, 0.75]^3 emitting {@code totalQuads} quads in total (five side faces plus
     * repeated UP faces), so bounds and unit stay fixed while the captured quad count varies.
     */
    private static BakedModel measuredCubeModel(int totalQuads, boolean customRenderer) {
        Map<Direction, List<BakedQuad>> bySide = new EnumMap<>(Direction.class);
        float low = 0.25F;
        float high = 0.75F;
        BakedQuad up = faceQuad(Direction.UP,
                new float[][] {{low, high, low}, {high, high, low}, {high, high, high}, {low, high, high}});
        bySide.put(Direction.DOWN, List.of(faceQuad(Direction.DOWN,
                new float[][] {{low, low, low}, {low, low, high}, {high, low, high}, {high, low, low}})));
        bySide.put(Direction.UP, Collections.nCopies(totalQuads - 5, up));
        bySide.put(Direction.NORTH, List.of(faceQuad(Direction.NORTH,
                new float[][] {{low, low, low}, {high, low, low}, {high, high, low}, {low, high, low}})));
        bySide.put(Direction.SOUTH, List.of(faceQuad(Direction.SOUTH,
                new float[][] {{low, low, high}, {low, high, high}, {high, high, high}, {high, low, high}})));
        bySide.put(Direction.WEST, List.of(faceQuad(Direction.WEST,
                new float[][] {{low, low, low}, {low, high, low}, {low, high, high}, {low, low, high}})));
        bySide.put(Direction.EAST, List.of(faceQuad(Direction.EAST,
                new float[][] {{high, low, low}, {high, low, high}, {high, high, high}, {high, high, low}})));
        return new BakedModel() {
            @Override
            public List<BakedQuad> getQuads(BlockState state, Direction side, RandomSource random) {
                return bySide.getOrDefault(side, List.of());
            }

            @Override
            public boolean useAmbientOcclusion() {
                return false;
            }

            @Override
            public boolean isGui3d() {
                return true;
            }

            @Override
            public boolean usesBlockLight() {
                return false;
            }

            @Override
            public boolean isCustomRenderer() {
                return customRenderer;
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

    private TextureAtlasSprite cornerCutoutSprite() {
        NativeImage image = new NativeImage(16, 16, true);
        images.add(image);
        SpriteContents contents = new SpriteContents(
                ResourceLocation.parse("placefree:test/generated_corner"), new FrameSize(16, 16), image,
                ResourceMetadata.EMPTY);
        spriteContents.add(contents);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int alpha = x < 8 && y < 8 ? 0 : 255;
                image.setPixelRGBA(x, y, (alpha << 24) | 0x00FFFFFF);
            }
        }
        return new TextureAtlasSprite(
                TextureAtlas.LOCATION_BLOCKS, contents, 256, 256, 32, 48) {
        };
    }

    /**
     * Generated-style flat item ({@code isGui3d == false}) with two full-span Z faces and thin side
     * strips. When {@code zHasSprite} is false the Z faces carry no sprite so alpha extraction fails.
     */
    private static BakedModel generatedSpriteModel(TextureAtlasSprite sprite, int sideQuads, boolean zHasSprite) {
        List<BakedQuad> all = new ArrayList<>();
        float z0 = 0.49F;
        float z1 = 0.53F;
        if (zHasSprite) {
            all.add(spriteQuad(Direction.NORTH,
                    new float[][] {{1, 1, z0}, {1, 0, z0}, {0, 0, z0}, {0, 1, z0}},
                    new float[][] {{1, 0}, {1, 1}, {0, 1}, {0, 0}}, sprite));
            all.add(spriteQuad(Direction.SOUTH,
                    new float[][] {{0, 1, z1}, {0, 0, z1}, {1, 0, z1}, {1, 1, z1}},
                    new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}}, sprite));
        } else {
            all.add(faceQuad(Direction.NORTH, new float[][] {{1, 1, z0}, {1, 0, z0}, {0, 0, z0}, {0, 1, z0}}));
            all.add(faceQuad(Direction.SOUTH, new float[][] {{0, 1, z1}, {0, 0, z1}, {1, 0, z1}, {1, 1, z1}}));
        }
        Direction[] cycle = {Direction.UP, Direction.DOWN, Direction.WEST, Direction.EAST};
        for (int i = 0; i < sideQuads; i++) {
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
        return simpleModel(all, false);
    }

    private static BakedModel simpleModel(List<BakedQuad> all, boolean gui3d) {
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
        int[] vertices = new int[32];
        for (int v = 0; v < 4; v++) {
            int base = v * 8;
            vertices[base] = Float.floatToRawIntBits(positions[v][0]);
            vertices[base + 1] = Float.floatToRawIntBits(positions[v][1]);
            vertices[base + 2] = Float.floatToRawIntBits(positions[v][2]);
            vertices[base + 3] = -1;
            vertices[base + 4] = Float.floatToRawIntBits(sprite.getU(uvFractions[v][0]));
            vertices[base + 5] = Float.floatToRawIntBits(sprite.getV(uvFractions[v][1]));
            vertices[base + 6] = 0x00F000F0;
        }
        return new BakedQuad(vertices, -1, direction, sprite, true, true);
    }

    private static boolean coversPoint(List<ItemGeometry.PickQuad> quads, double x, double y) {
        for (ItemGeometry.PickQuad q : quads) {
            double minX = Math.min(Math.min(q.a().x, q.b().x), Math.min(q.c().x, q.d().x));
            double maxX = Math.max(Math.max(q.a().x, q.b().x), Math.max(q.c().x, q.d().x));
            double minY = Math.min(Math.min(q.a().y, q.b().y), Math.min(q.c().y, q.d().y));
            double maxY = Math.max(Math.max(q.a().y, q.b().y), Math.max(q.c().y, q.d().y));
            if (x > minX + 1.0E-6 && x < maxX - 1.0E-6 && y > minY + 1.0E-6 && y < maxY - 1.0E-6) {
                return true;
            }
        }
        return false;
    }

    private static BakedQuad faceQuad(Direction direction, float[][] positions) {
        return new BakedQuad(vertices(positions, 0), -1, direction, null, true, true);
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

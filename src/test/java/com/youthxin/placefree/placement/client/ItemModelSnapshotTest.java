package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FastColor;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Verifies headless snapshot capture, replay and the component-aware bounded cache. */
class ItemModelSnapshotTest {
    private static final float DELTA = 1.0E-4F;
    private static final float[] BRIGHTNESS = {0.5F, 0.75F, 1.0F, 0.4F};
    private static final int[] LIGHTMAP = {0x00100020, 0x00200030, 0x00300040, 0x00400050};
    private static final int OVERLAY = 0x000A0005;
    private static final float RED = 0.8F;
    private static final float GREEN = 0.6F;
    private static final float BLUE = 0.4F;
    private static final float ALPHA = 0.5F;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @BeforeEach
    void clearCacheBefore() {
        ItemModelSnapshot.clearCache();
    }

    @AfterEach
    void clearCacheAfter() {
        ItemModelSnapshot.clearCache();
    }

    @Test
    void realBlockBufferAcceptsReplayedVertices() {
        ItemModelSnapshot snapshot = ItemModelSnapshot.capture(buffers ->
                emitQuad(buffers.getBuffer(RenderType.cutout()), 0.0F, -1));

        try (ByteBufferBuilder memory = new ByteBufferBuilder(1024)) {
            BufferBuilder builder = new BufferBuilder(
                    memory, VertexFormat.Mode.QUADS, Sheets.translucentCullBlockSheet().format());
            snapshot.render(new PoseStack(), 0, type -> builder);
            try (MeshData mesh = builder.buildOrThrow()) {
                assertEquals(4, mesh.drawState().vertexCount());
            }
        }
    }

    @Test
    void primitiveVerticesKeepColorUvLightAndNormal() {
        ItemModelSnapshot snapshot = ItemModelSnapshot.capture(buffers -> {
            VertexConsumer out = buffers.getBuffer(RenderType.cutout());
            out.addVertex(0.25F, 0.5F, 0.75F).setColor(10, 20, 30, 40)
                    .setUv(0.1F, 0.2F).setUv2(0x30, 0xA0).setNormal(1.0F, 0.0F, 0.0F);
            out.addVertex(1.25F, 0.5F, 0.75F).setColor(0x7F102030)
                    .setUv(0.3F, 0.4F).setLight(0x00B00050).setNormal(0.0F, 1.0F, 0.0F);
            out.addVertex(1.25F, 1.5F, 0.75F).setColor(0.5F, 0.25F, 1.0F, 0.75F)
                    .setUv(0.5F, 0.6F).setUv2(0x20, 0xD0).setNormal(0.0F, 0.0F, 1.0F);
            out.addVertex(0.25F, 1.5F, 0.75F)
                    .setUv(0.7F, 0.8F).setUv2(0x10, 0x10).setNormal(-1.0F, 0.0F, 0.0F);
        });

        assertFalse(snapshot.isEmpty());
        RecordingConsumer replayed = new RecordingConsumer();
        List<RenderType> requested = new ArrayList<>();
        snapshot.render(new PoseStack(), 0, type -> {
            requested.add(type);
            return replayed;
        });

        assertEquals(List.of(RenderType.cutout()), requested);
        assertEquals(4, replayed.vertices.size());
        int[] colors = {
            FastColor.ARGB32.color(40, 10, 20, 30),
            0x7F102030,
            FastColor.ARGB32.color(191, 127, 63, 255),
            -1
        };
        int[] lights = {0x00A00030, 0x00B00050, 0x00D00020, 0x00100010};
        float[][] positions = {{0.25F, 0.5F, 0.75F}, {1.25F, 0.5F, 0.75F}, {1.25F, 1.5F, 0.75F}, {0.25F, 1.5F, 0.75F}};
        float[][] uvs = {{0.1F, 0.2F}, {0.3F, 0.4F}, {0.5F, 0.6F}, {0.7F, 0.8F}};
        float[][] normals = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}, {-1, 0, 0}};
        for (int i = 0; i < 4; i++) {
            VertexData v = replayed.vertices.get(i);
            assertEquals(colors[i], v.color(), "color " + i);
            assertEquals(lights[i], v.light(), "light " + i);
            assertEquals(positions[i][0], v.x(), DELTA);
            assertEquals(positions[i][1], v.y(), DELTA);
            assertEquals(positions[i][2], v.z(), DELTA);
            assertEquals(uvs[i][0], v.u(), DELTA);
            assertEquals(uvs[i][1], v.v(), DELTA);
            assertEquals(normals[i][0], v.normalX(), DELTA);
            assertEquals(normals[i][1], v.normalY(), DELTA);
            assertEquals(normals[i][2], v.normalZ(), DELTA);
        }
    }

    @Test
    void defaultBulkDecompositionWithoutBakedColorMatchesVanillaFinalArgb() {
        BakedQuad quad = quad(new int[] {0x804080C0, 0xA0206090, 0xC01070B0, 0xE03050D0});
        List<VertexData> replayed = assertBulkMatchesVanilla(quad, false);

        VertexData first = replayed.get(0);
        int expectedFirstColor = FastColor.ARGB32.color(
                (int) (ALPHA * 255.0F),
                (int) (BRIGHTNESS[0] * RED * 255.0F),
                (int) (BRIGHTNESS[0] * GREEN * 255.0F),
                (int) (BRIGHTNESS[0] * BLUE * 255.0F));
        assertEquals(expectedFirstColor, first.color());
    }

    @Test
    void defaultBulkDecompositionWithBakedColorKeepsPerVertexTint() {
        BakedQuad quad = quad(new int[] {0x804080C0, 0xA0206090, 0xC01070B0, 0xE03050D0});
        List<VertexData> replayed = assertBulkMatchesVanilla(quad, true);
        assertNotEquals(replayed.get(0).color(), replayed.get(1).color());
        assertNotEquals(replayed.get(1).color(), replayed.get(2).color());
    }

    @Test
    void glintDiscardedAndTranslucentSeparatedFromCutout() {
        ItemModelSnapshot snapshot = ItemModelSnapshot.capture(buffers -> {
            List<RenderType> glintTypes = List.of(
                    RenderType.glint(), RenderType.glintTranslucent(),
                    RenderType.entityGlint(), RenderType.entityGlintDirect());
            for (int i = 0; i < glintTypes.size(); i++) {
                emitQuad(buffers.getBuffer(glintTypes.get(i)), 100.0F + 10.0F * i, 0xFF11AA55);
            }
            emitQuad(buffers.getBuffer(Sheets.translucentItemSheet()), 50.0F, 0x80112233);
            emitQuad(buffers.getBuffer(RenderType.solid()), 0.0F, 0xFF445566);
        });

        assertFalse(snapshot.isEmpty());
        List<RenderType> requested = new ArrayList<>();
        Map<RenderType, RecordingConsumer> byType = new HashMap<>();
        snapshot.render(new PoseStack(), 0, type -> {
            requested.add(type);
            RecordingConsumer consumer = new RecordingConsumer();
            byType.put(type, consumer);
            return consumer;
        });

        assertEquals(List.of(RenderType.cutout(), RenderType.translucent()), requested);
        RecordingConsumer cutout = byType.get(RenderType.cutout());
        RecordingConsumer translucent = byType.get(RenderType.translucent());
        assertEquals(4, cutout.vertices.size());
        assertEquals(4, translucent.vertices.size());
        for (int i = 0; i < 4; i++) {
            assertEquals(0xFF445566, cutout.vertices.get(i).color());
            assertTrue(cutout.vertices.get(i).x() >= 0.0F && cutout.vertices.get(i).x() <= 1.0F);
            assertEquals(0x80112233, translucent.vertices.get(i).color());
            assertTrue(translucent.vertices.get(i).x() >= 50.0F && translucent.vertices.get(i).x() <= 51.0F);
        }
    }

    @Test
    void snapshotCutoutUsesTheGhostAlphaPath() {
        assertTrue(PlacementRenderTypes.isGhostSheet(RenderType.cutout()));
    }

    @Test
    void glintOnlyOrEmptyCaptureReturnsEmptyAndRequestsNoBuffersOnRender() {
        ItemModelSnapshot glintOnly = ItemModelSnapshot.capture(buffers ->
                emitQuad(buffers.getBuffer(RenderType.glint()), 0.0F, 0xFFFFFFFF));
        assertTrue(glintOnly.isEmpty());
        assertSame(ItemModelSnapshot.EMPTY, glintOnly);
        assertSame(ItemModelSnapshot.EMPTY, ItemModelSnapshot.capture(buffers -> { }));

        AtomicInteger bufferRequests = new AtomicInteger();
        glintOnly.render(new PoseStack(), 0x00F000F0, type -> {
            bufferRequests.incrementAndGet();
            return new RecordingConsumer();
        });
        assertEquals(0, bufferRequests.get());
    }

    @Test
    void renderWithoutMinecraftAppliesPoseAndMergesLightPerChannel() {
        assertNull(Minecraft.getInstance());
        int lightA = 0x00C00040;
        int lightB = 0x005000E0;
        ItemModelSnapshot snapshot = ItemModelSnapshot.capture(buffers -> {
            VertexConsumer out = buffers.getBuffer(RenderType.cutout());
            out.addVertex(1.0F, 2.0F, 3.0F).setColor(0x80402010)
                    .setUv(0.25F, 0.75F).setLight(lightA).setNormal(0.0F, 0.0F, 1.0F);
            out.addVertex(-1.0F, 0.0F, 2.0F).setColor(0xFFFEDCBA)
                    .setUv(0.5F, 0.5F).setLight(lightB).setNormal(0.0F, 0.0F, 1.0F);
        });

        PoseStack pose = new PoseStack();
        pose.translate(10.0F, -4.0F, 5.0F);
        pose.scale(2.0F, 3.0F, 4.0F);
        RecordingConsumer replayed = new RecordingConsumer();
        List<RenderType> requested = new ArrayList<>();
        snapshot.render(pose, 0x00A00080, type -> {
            requested.add(type);
            return replayed;
        });

        assertEquals(List.of(RenderType.cutout()), requested);
        assertEquals(2, replayed.vertices.size());
        VertexData first = replayed.vertices.get(0);
        assertEquals(12.0F, first.x(), DELTA);
        assertEquals(2.0F, first.y(), DELTA);
        assertEquals(17.0F, first.z(), DELTA);
        assertEquals(0x80402010, first.color());
        assertEquals(0.25F, first.u(), DELTA);
        assertEquals(0.75F, first.v(), DELTA);
        assertEquals(0x00C00080, first.light());
        assertEquals(0.0F, first.normalX(), DELTA);
        assertEquals(0.0F, first.normalY(), DELTA);
        assertEquals(1.0F, first.normalZ(), DELTA);

        VertexData second = replayed.vertices.get(1);
        assertEquals(8.0F, second.x(), DELTA);
        assertEquals(-4.0F, second.y(), DELTA);
        assertEquals(13.0F, second.z(), DELTA);
        assertEquals(0xFFFEDCBA, second.color());
        assertEquals(0x00A000E0, second.light());
    }

    @Test
    void cacheKeyIgnoresCountAndSeparatesComponentsModelAndUnit() {
        BakedModel modelA = model();
        BakedModel modelB = model();
        ItemStack one = new ItemStack(Items.DIAMOND_SWORD, 1);
        one.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(7));
        ItemStack many = new ItemStack(Items.DIAMOND_SWORD, 64);
        many.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(7));

        ItemModelSnapshot.CacheKey key = ItemModelSnapshot.cacheKey(one, modelA, 0.8F);
        ItemModelSnapshot.CacheKey equalKey = ItemModelSnapshot.cacheKey(many, modelA, 0.8F);
        assertEquals(key, equalKey);
        assertEquals(key.hashCode(), equalKey.hashCode());
        assertEquals(64, many.getCount());

        ItemModelSnapshot snapshot = ItemModelSnapshot.capture(buffers ->
                emitQuad(buffers.getBuffer(RenderType.cutout()), 0.0F, -1));
        ItemModelSnapshot.cache(key, snapshot);
        assertSame(snapshot, ItemModelSnapshot.cached(equalKey));

        ItemStack otherModelData = one.copy();
        otherModelData.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(8));
        assertNotEquals(key, ItemModelSnapshot.cacheKey(otherModelData, modelA, 0.8F));

        ItemStack named = one.copy();
        named.set(DataComponents.CUSTOM_NAME, Component.literal("named"));
        assertNotEquals(key, ItemModelSnapshot.cacheKey(named, modelA, 0.8F));

        assertNotEquals(key, ItemModelSnapshot.cacheKey(one, modelB, 0.8F));
        assertNotEquals(key, ItemModelSnapshot.cacheKey(one, modelA, 0.5F));
    }

    @Test
    void cacheIsBoundedAndEvictsLeastRecentlyUsed() {
        int limit = ItemModelSnapshot.cacheLimit();
        BakedModel model = model();
        List<ItemModelSnapshot.CacheKey> keys = new ArrayList<>();
        for (int i = 0; i <= limit; i++) {
            ItemStack stack = new ItemStack(Items.APPLE);
            stack.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(i));
            keys.add(ItemModelSnapshot.cacheKey(stack, model, 1.0F));
        }
        ItemModelSnapshot value = ItemModelSnapshot.capture(buffers ->
                emitQuad(buffers.getBuffer(RenderType.cutout()), 0.0F, -1));

        for (int i = 0; i < limit; i++) {
            ItemModelSnapshot.cache(keys.get(i), value);
        }
        assertEquals(limit, ItemModelSnapshot.cacheSize());

        // Refresh the oldest key so strict LRU evicts key 1, where FIFO would evict key 0.
        assertSame(value, ItemModelSnapshot.cached(keys.get(0)));
        ItemModelSnapshot.cache(keys.get(limit), value);

        assertEquals(limit, ItemModelSnapshot.cacheSize());
        assertNull(ItemModelSnapshot.cached(keys.get(1)));
        assertSame(value, ItemModelSnapshot.cached(keys.get(0)));
        assertSame(value, ItemModelSnapshot.cached(keys.get(limit)));
    }

    @Test
    void clearCacheRemovesAllEntries() {
        BakedModel model = model();
        ItemStack stack = new ItemStack(Items.APPLE);
        ItemModelSnapshot.CacheKey key = ItemModelSnapshot.cacheKey(stack, model, 1.0F);
        ItemModelSnapshot value = ItemModelSnapshot.capture(buffers ->
                emitQuad(buffers.getBuffer(RenderType.cutout()), 0.0F, -1));
        ItemModelSnapshot.cache(key, value);
        assertSame(value, ItemModelSnapshot.cached(key));
        assertEquals(1, ItemModelSnapshot.cacheSize());

        ItemModelSnapshot.clearCache();

        assertEquals(0, ItemModelSnapshot.cacheSize());
        assertNull(ItemModelSnapshot.cached(key));
    }

    private static List<VertexData> assertBulkMatchesVanilla(BakedQuad quad, boolean readExistingColor) {
        PoseStack capturePose = new PoseStack();
        capturePose.translate(0.25F, -0.5F, 1.0F);
        capturePose.mulPose(Axis.YP.rotationDegrees(37.0F));

        RecordingConsumer vanilla = new RecordingConsumer();
        vanilla.putBulkData(capturePose.last(), quad, BRIGHTNESS, RED, GREEN, BLUE, ALPHA,
                LIGHTMAP, OVERLAY, readExistingColor);

        ItemModelSnapshot snapshot = ItemModelSnapshot.capture(buffers ->
                buffers.getBuffer(RenderType.cutout()).putBulkData(capturePose.last(), quad,
                        BRIGHTNESS, RED, GREEN, BLUE, ALPHA, LIGHTMAP, OVERLAY, readExistingColor));
        assertFalse(snapshot.isEmpty());

        RecordingConsumer replayed = new RecordingConsumer();
        snapshot.render(new PoseStack(), 0, type -> replayed);

        assertEquals(4, vanilla.vertices.size());
        assertEquals(4, replayed.vertices.size());
        for (int i = 0; i < 4; i++) {
            VertexData e = vanilla.vertices.get(i);
            VertexData a = replayed.vertices.get(i);
            assertEquals(e.color(), a.color(), "final ARGB vertex " + i);
            assertEquals(e.light(), a.light(), "light vertex " + i);
            assertEquals(e.u(), a.u(), DELTA);
            assertEquals(e.v(), a.v(), DELTA);
            assertEquals(e.x(), a.x(), DELTA);
            assertEquals(e.y(), a.y(), DELTA);
            assertEquals(e.z(), a.z(), DELTA);
            assertEquals(e.normalX(), a.normalX(), DELTA);
            assertEquals(e.normalY(), a.normalY(), DELTA);
            assertEquals(e.normalZ(), a.normalZ(), DELTA);
        }
        return replayed.vertices;
    }

    private static void emitQuad(VertexConsumer out, float xOffset, int color) {
        float[][] corners = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}};
        for (int i = 0; i < 4; i++) {
            out.addVertex(xOffset + corners[i][0], corners[i][1], corners[i][2])
                    .setColor(color).setUv(0.25F * i, 0.5F).setUv2(0x20, 0x40).setNormal(0.0F, 0.0F, 1.0F);
        }
    }

    private static BakedQuad quad(int[] colors) {
        int[] vertices = new int[32];
        float[][] positions = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}};
        float[][] uvs = {{0.125F, 0.25F}, {0.375F, 0.5F}, {0.625F, 0.75F}, {0.875F, 1.0F}};
        int[] bakedLight = {0x00100010, 0x00200020, 0x00300030, 0x00400040};
        for (int i = 0; i < 4; i++) {
            int base = i * 8;
            vertices[base] = Float.floatToRawIntBits(positions[i][0]);
            vertices[base + 1] = Float.floatToRawIntBits(positions[i][1]);
            vertices[base + 2] = Float.floatToRawIntBits(positions[i][2]);
            vertices[base + 3] = colors[i];
            vertices[base + 4] = Float.floatToRawIntBits(uvs[i][0]);
            vertices[base + 5] = Float.floatToRawIntBits(uvs[i][1]);
            vertices[base + 6] = bakedLight[i];
            vertices[base + 7] = 127 << 16;
        }
        return new BakedQuad(vertices, -1, Direction.NORTH, null, true);
    }

    private static BakedModel model() {
        return new BakedModel() {
            @Override
            public List<BakedQuad> getQuads(
                    @Nullable BlockState state, @Nullable Direction side, RandomSource random) {
                return List.of();
            }

            @Override
            public boolean useAmbientOcclusion() {
                return false;
            }

            @Override
            public boolean isGui3d() {
                return false;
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

    private record VertexData(
            float x,
            float y,
            float z,
            int color,
            float u,
            float v,
            int light,
            float normalX,
            float normalY,
            float normalZ) {}

    private static final class RecordingConsumer implements VertexConsumer {
        private final List<VertexData> vertices = new ArrayList<>();
        private float x;
        private float y;
        private float z;
        private int color = -1;
        private float u;
        private float v;
        private int light;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x;
            this.y = y;
            this.z = z;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            this.color = FastColor.ARGB32.color(alpha, red, green, blue);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.u = u;
            this.v = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            this.light = (v << 16) | u;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
            vertices.add(new VertexData(x, y, z, color, u, v, light, normalX, normalY, normalZ));
            return this;
        }
    }
}

package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector3f;

/** Immutable block-format vertices captured on the client thread and replayed on section workers. */
final class ItemModelSnapshot {
    static final int VERTEX_STRIDE = 10;
    static final ItemModelSnapshot EMPTY = new ItemModelSnapshot(new int[0], new int[0]);
    private static final int CACHE_LIMIT = 256;
    private static final Map<CacheKey, ItemModelSnapshot> CACHE = new LinkedHashMap<>(256, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, ItemModelSnapshot> eldest) {
            return size() > CACHE_LIMIT;
        }
    };

    private static final int X = 0;
    private static final int Y = 1;
    private static final int Z = 2;
    private static final int COLOR = 3;
    private static final int U = 4;
    private static final int V = 5;
    private static final int LIGHT = 6;
    private static final int NORMAL_X = 7;
    private static final int NORMAL_Y = 8;
    private static final int NORMAL_Z = 9;

    private final int[] cutout;
    private final int[] translucent;

    private ItemModelSnapshot(int[] cutout, int[] translucent) {
        this.cutout = cutout;
        this.translucent = translucent;
    }

    static ItemModelSnapshot capture(Consumer<MultiBufferSource> draw) {
        VertexRecorder cutout = new VertexRecorder();
        VertexRecorder translucent = new VertexRecorder();
        draw.accept(type -> {
            if (PlacementRenderTypes.isGlint(type)) {
                return DiscardVertexConsumer.INSTANCE;
            }
            return PlacementRenderTypes.isTranslucent(type) ? translucent : cutout;
        });
        int[] cutoutVertices = cutout.finish();
        int[] translucentVertices = translucent.finish();
        return cutoutVertices.length == 0 && translucentVertices.length == 0
                ? EMPTY : new ItemModelSnapshot(cutoutVertices, translucentVertices);
    }

    @Nullable
    static ItemModelSnapshot cached(CacheKey key) {
        synchronized (CACHE) {
            return CACHE.get(key);
        }
    }

    static void cache(CacheKey key, ItemModelSnapshot snapshot) {
        synchronized (CACHE) {
            CACHE.put(key, snapshot);
        }
    }

    static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }

    static int cacheSize() {
        synchronized (CACHE) {
            return CACHE.size();
        }
    }

    static int cacheLimit() {
        return CACHE_LIMIT;
    }

    boolean isEmpty() {
        return cutout.length == 0 && translucent.length == 0;
    }

    void render(PoseStack pose, int packedLight, Function<RenderType, VertexConsumer> buffers) {
        renderLayer(cutout, RenderType.cutout(), pose, packedLight, buffers);
        renderLayer(translucent, RenderType.translucent(), pose, packedLight, buffers);
    }

    private static void renderLayer(
            int[] vertices, RenderType type, PoseStack pose, int packedLight,
            Function<RenderType, VertexConsumer> buffers) {
        if (vertices.length == 0) {
            return;
        }
        VertexConsumer buffer = buffers.apply(type);
        PoseStack.Pose last = pose.last();
        Vector3f position = new Vector3f();
        Vector3f normal = new Vector3f();
        for (int base = 0; base < vertices.length; base += VERTEX_STRIDE) {
            last.pose().transformPosition(
                    Float.intBitsToFloat(vertices[base + X]),
                    Float.intBitsToFloat(vertices[base + Y]),
                    Float.intBitsToFloat(vertices[base + Z]), position);
            last.transformNormal(
                    Float.intBitsToFloat(vertices[base + NORMAL_X]),
                    Float.intBitsToFloat(vertices[base + NORMAL_Y]),
                    Float.intBitsToFloat(vertices[base + NORMAL_Z]), normal);
            buffer.addVertex(position.x, position.y, position.z)
                    .setColor(vertices[base + COLOR])
                    .setUv(Float.intBitsToFloat(vertices[base + U]), Float.intBitsToFloat(vertices[base + V]))
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(mergeLight(vertices[base + LIGHT], packedLight))
                    .setNormal(normal.x, normal.y, normal.z);
        }
    }

    private static int mergeLight(int captured, int current) {
        int block = Math.max(captured & 0xFFFF, current & 0xFFFF);
        int sky = Math.max(captured >>> 16 & 0xFFFF, current >>> 16 & 0xFFFF);
        return block | sky << 16;
    }

    static CacheKey cacheKey(ItemStack stack, BakedModel model, float unit) {
        ItemStack keyStack = stack.copyWithCount(1);
        return new CacheKey(keyStack, model, unit, ItemStack.hashItemAndComponents(keyStack));
    }

    static final class CacheKey {
        private final ItemStack stack;
        private final BakedModel model;
        private final float unit;
        private final int hash;

        private CacheKey(ItemStack stack, BakedModel model, float unit, int stackHash) {
            this.stack = stack;
            this.model = model;
            this.unit = unit;
            this.hash = 31 * (31 * stackHash + System.identityHashCode(model)) + Float.hashCode(unit);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof CacheKey key
                    && model == key.model
                    && Float.floatToIntBits(unit) == Float.floatToIntBits(key.unit)
                    && ItemStack.isSameItemSameComponents(stack, key.stack);
        }
    }

    /** Records the default bulk decomposition, including final tint, brightness, UV and normals. */
    private static final class VertexRecorder implements VertexConsumer {
        private int[] vertices = new int[VERTEX_STRIDE * 16];
        private int size;
        private int current = -1;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            if (size + VERTEX_STRIDE > vertices.length) {
                vertices = Arrays.copyOf(vertices, vertices.length * 2);
            }
            current = size;
            size += VERTEX_STRIDE;
            vertices[current + X] = Float.floatToRawIntBits(x);
            vertices[current + Y] = Float.floatToRawIntBits(y);
            vertices[current + Z] = Float.floatToRawIntBits(z);
            vertices[current + COLOR] = -1;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            vertices[current + COLOR] = alpha << 24 | red << 16 | green << 8 | blue;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            vertices[current + U] = Float.floatToRawIntBits(u);
            vertices[current + V] = Float.floatToRawIntBits(v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            vertices[current + LIGHT] = (u & 0xFFFF) | (v & 0xFFFF) << 16;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            vertices[current + NORMAL_X] = Float.floatToRawIntBits(x);
            vertices[current + NORMAL_Y] = Float.floatToRawIntBits(y);
            vertices[current + NORMAL_Z] = Float.floatToRawIntBits(z);
            return this;
        }

        int[] finish() {
            return Arrays.copyOf(vertices, size);
        }
    }
}

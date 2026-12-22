package com.youthxin.placefree.mixin.sodium;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.youthxin.placefree.compat.sodium.SodiumBulkQuadWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.FastColor;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import sun.misc.Unsafe;

class SodiumBulkQuadWriterTest {
    private static final float[] BRIGHTNESS = {0.25F, 0.5F, 0.75F, 1.0F};
    private static final int[] LIGHTMAP = {0x00100020, 0x00200030, 0x00300040, 0x00400050};
    private static final int OVERLAY = 0x000A0005;

    @Test
    void mixinCannotReferenceHelperFromOwnedMixinPackage() throws Exception {
        JsonObject config;
        try (InputStreamReader reader = new InputStreamReader(
                ChunkVertexConsumerMixin.class.getResourceAsStream("/placefree.sodium.mixins.json"),
                StandardCharsets.UTF_8)) {
            config = JsonParser.parseReader(reader).getAsJsonObject();
        }
        Class<?> configClass = Class.forName("org.spongepowered.asm.mixin.transformer.MixinConfig");
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object mixinConfig = ((Unsafe) theUnsafe.get(null)).allocateInstance(configClass);
        Field packageField = configClass.getDeclaredField("mixinPackage");
        packageField.setAccessible(true);
        packageField.set(mixinConfig, config.get("package").getAsString());
        Method packageMatch = configClass.getMethod("packageMatch", String.class);
        packageMatch.setAccessible(true);

        ClassNode mixin = new ClassNode();
        try (InputStream input = ChunkVertexConsumerMixin.class.getResourceAsStream(
                "ChunkVertexConsumerMixin.class")) {
            new ClassReader(input).accept(mixin, 0);
        }
        String mixinPackage = config.get("package").getAsString();
        List<String> forbiddenReferences = new ArrayList<>();
        for (MethodNode method : mixin.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call) {
                    String owner = call.owner.replace('/', '.');
                    if (owner.startsWith(mixinPackage + ".")
                            && (boolean) packageMatch.invoke(mixinConfig, owner)) {
                        forbiddenReferences.add(owner);
                    }
                }
            }
        }

        assertTrue(
                forbiddenReferences.isEmpty(),
                () -> "References trigger Mixin IllegalClassLoadError: " + forbiddenReferences);
    }

    @Test
    void writesNativeAoWithoutPremultiplyingQuadTintOrAlpha() {
        RecordingConsumer consumer = new RecordingConsumer();
        ChunkVertexEncoder.Vertex[] vertices = ChunkVertexEncoder.Vertex.uninitializedQuad();
        BakedQuad quad = quad(new int[] {0x80C08040, 0x80C08040, 0x80C08040, 0x80C08040});

        write(consumer, vertices, quad, 0.5F, 0.25F, 0.75F, 0.5F, true);

        int expectedColor = FastColor.ARGB32.color(64, 32, 32, 144);
        for (int i = 0; i < 4; i++) {
            assertEquals(BRIGHTNESS[i], vertices[i].ao);
            assertEquals(expectedColor, consumer.vertices.get(i).color());
        }
    }

    @Test
    void ignoresBakedColorWhenReadAlphaIsFalse() {
        RecordingConsumer consumer = new RecordingConsumer();
        ChunkVertexEncoder.Vertex[] vertices = ChunkVertexEncoder.Vertex.uninitializedQuad();
        BakedQuad quad = quad(new int[] {0x01020304, 0x804080C0, 0xFF112233, 0x7FABCDEF});

        write(consumer, vertices, quad, 0.5F, 0.25F, 0.75F, 0.5F, false);

        int expectedColor = FastColor.ARGB32.color(127, 127, 63, 191);
        for (int i = 0; i < 4; i++) {
            assertEquals(BRIGHTNESS[i], vertices[i].ao);
            assertEquals(expectedColor, consumer.vertices.get(i).color());
        }
    }

    @Test
    void matchesVanillaPoseNormalLightmapAndUv() {
        RecordingConsumer actual = new RecordingConsumer();
        RecordingConsumer vanilla = new RecordingConsumer();
        ChunkVertexEncoder.Vertex[] vertices = ChunkVertexEncoder.Vertex.uninitializedQuad();
        BakedQuad quad = quad(new int[] {0x804080C0, 0xA0206090, 0xC01070B0, 0xE03050D0});
        PoseStack poseStack = new PoseStack();
        poseStack.translate(1.25, -0.5, 2.0);
        poseStack.mulPose(Axis.YP.rotationDegrees(37.0F));
        poseStack.scale(1.5F, 0.75F, 1.25F);

        SodiumBulkQuadWriter.write(
                actual,
                vertices,
                poseStack.last(),
                quad,
                BRIGHTNESS,
                0.8F,
                0.6F,
                0.4F,
                0.75F,
                LIGHTMAP,
                OVERLAY,
                true);
        vanilla.putBulkData(
                poseStack.last(),
                quad,
                BRIGHTNESS,
                0.8F,
                0.6F,
                0.4F,
                0.75F,
                LIGHTMAP,
                OVERLAY,
                true);

        assertEquals(4, actual.vertices.size());
        assertEquals(4, vanilla.vertices.size());
        for (int i = 0; i < 4; i++) {
            assertVanillaParity(vanilla.vertices.get(i), actual.vertices.get(i));
        }
    }

    private static void write(
            RecordingConsumer consumer,
            ChunkVertexEncoder.Vertex[] vertices,
            BakedQuad quad,
            float red,
            float green,
            float blue,
            float alpha,
            boolean readAlpha) {
        SodiumBulkQuadWriter.write(
                consumer,
                vertices,
                new PoseStack().last(),
                quad,
                BRIGHTNESS,
                red,
                green,
                blue,
                alpha,
                LIGHTMAP,
                OVERLAY,
                readAlpha);
    }

    private static BakedQuad quad(int[] colors) {
        int[] vertices = new int[32];
        float[][] positions = {{0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0}};
        float[][] uvs = {{0.125F, 0.25F}, {0.375F, 0.5F}, {0.625F, 0.75F}, {0.875F, 1.0F}};
        byte[][] normals = {{0, 0, 127}, {0, 0, 127}, {0, 0, 127}, {0, 0, 127}};
        int[] bakedLight = {0x00100010, 0x00200020, 0x00300030, 0x00400040};

        for (int i = 0; i < 4; i++) {
            int base = i * 8;
            vertices[base] = Float.floatToIntBits(positions[i][0]);
            vertices[base + 1] = Float.floatToIntBits(positions[i][1]);
            vertices[base + 2] = Float.floatToIntBits(positions[i][2]);
            vertices[base + 3] = colors[i];
            vertices[base + 4] = Float.floatToIntBits(uvs[i][0]);
            vertices[base + 5] = Float.floatToIntBits(uvs[i][1]);
            vertices[base + 6] = bakedLight[i];
            vertices[base + 7] = (normals[i][0] & 0xFF)
                    | (normals[i][1] & 0xFF) << 8
                    | (normals[i][2] & 0xFF) << 16;
        }
        return new BakedQuad(vertices, 0, Direction.NORTH, null, true);
    }

    private static void assertVanillaParity(VertexData expected, VertexData actual) {
        assertAll(
                () -> assertEquals(expected.x(), actual.x()),
                () -> assertEquals(expected.y(), actual.y()),
                () -> assertEquals(expected.z(), actual.z()),
                () -> assertEquals(expected.u(), actual.u()),
                () -> assertEquals(expected.v(), actual.v()),
                () -> assertEquals(expected.overlay(), actual.overlay()),
                () -> assertEquals(expected.light(), actual.light()),
                () -> assertEquals(expected.normalX(), actual.normalX()),
                () -> assertEquals(expected.normalY(), actual.normalY()),
                () -> assertEquals(expected.normalZ(), actual.normalZ()));
    }

    private record VertexData(
            float x,
            float y,
            float z,
            int color,
            float u,
            float v,
            int overlay,
            int light,
            float normalX,
            float normalY,
            float normalZ) {}

    private static final class RecordingConsumer implements VertexConsumer {
        private final List<VertexData> vertices = new ArrayList<>(4);
        private float x;
        private float y;
        private float z;
        private int color;
        private float u;
        private float v;
        private int overlay;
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
            this.overlay = (v << 16) | u;
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            this.light = (v << 16) | u;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
            this.vertices.add(new VertexData(
                    this.x,
                    this.y,
                    this.z,
                    this.color,
                    this.u,
                    this.v,
                    this.overlay,
                    this.light,
                    normalX,
                    normalY,
                    normalZ));
            return this;
        }
    }
}

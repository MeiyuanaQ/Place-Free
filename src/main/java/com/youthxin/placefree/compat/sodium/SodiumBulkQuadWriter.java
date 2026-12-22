package com.youthxin.placefree.compat.sodium;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Vec3i;
import net.minecraft.util.FastColor;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

/** Writes vanilla bulk quads through Sodium's consumer without pre-multiplying AO into RGB. */
public final class SodiumBulkQuadWriter {
    private SodiumBulkQuadWriter() {}

    public static void write(
            VertexConsumer consumer,
            ChunkVertexEncoder.Vertex[] vertices,
            PoseStack.Pose pose,
            BakedQuad quad,
            float[] brightness,
            float red,
            float green,
            float blue,
            float alpha,
            int[] lightmap,
            int packedOverlay,
            boolean readAlpha) {
        int[] quadVertices = quad.getVertices();
        Vec3i direction = quad.getDirection().getNormal();
        Matrix4f positionTransform = pose.pose();
        Vector3f normal = pose.transformNormal(direction.getX(), direction.getY(), direction.getZ(), new Vector3f());
        int vertexCount = quadVertices.length / 8;
        int constantAlpha = (int) (alpha * 255.0F);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer data = stack.malloc(DefaultVertexFormat.BLOCK.getVertexSize());
            IntBuffer ints = data.asIntBuffer();

            for (int vertexIndex = 0; vertexIndex < vertexCount; vertexIndex++) {
                ints.clear();
                ints.put(quadVertices, vertexIndex * 8, 8);

                float x = data.getFloat(0);
                float y = data.getFloat(4);
                float z = data.getFloat(8);
                float vertexRed;
                float vertexGreen;
                float vertexBlue;
                if (readAlpha) {
                    vertexRed = (data.get(12) & 0xFF) * red;
                    vertexGreen = (data.get(13) & 0xFF) * green;
                    vertexBlue = (data.get(14) & 0xFF) * blue;
                } else {
                    vertexRed = red * 255.0F;
                    vertexGreen = green * 255.0F;
                    vertexBlue = blue * 255.0F;
                }

                int vertexAlpha = readAlpha
                        ? (int) ((alpha * (float) (data.get(15) & 0xFF) / 255.0F) * 255)
                        : constantAlpha;
                int color = FastColor.ARGB32.color(
                        vertexAlpha, (int) vertexRed, (int) vertexGreen, (int) vertexBlue);
                int light = consumer.applyBakedLighting(lightmap[vertexIndex], data);
                float u = data.getFloat(16);
                float v = data.getFloat(20);
                Vector3f position = positionTransform.transformPosition(x, y, z, new Vector3f());
                consumer.applyBakedNormals(normal, data, pose.normal());

                consumer.addVertex(position.x(), position.y(), position.z());
                vertices[vertexIndex].ao = brightness[vertexIndex];
                consumer.setColor(color);
                consumer.setUv(u, v);
                consumer.setOverlay(packedOverlay);
                consumer.setLight(light);
                consumer.setNormal(normal.x(), normal.y(), normal.z());
            }
        }
    }
}

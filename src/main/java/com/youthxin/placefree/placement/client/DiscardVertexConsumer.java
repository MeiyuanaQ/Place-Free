package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Swallows vertices for render passes a chunk bake cannot represent (glint). The item model
 * still walks its passes in order; nothing reaches a buffer.
 */
final class DiscardVertexConsumer implements VertexConsumer {
    static final DiscardVertexConsumer INSTANCE = new DiscardVertexConsumer();

    private DiscardVertexConsumer() {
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
    public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
        return this;
    }
}

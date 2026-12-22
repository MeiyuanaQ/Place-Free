package com.youthxin.placefree.mixin.sodium;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.compat.sodium.SodiumBulkQuadWriter;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Restores Sodium's native color/AO split for NeoForge section geometry. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkVertexConsumer", remap = false)
public abstract class ChunkVertexConsumerMixin implements VertexConsumer {
    @Shadow
    @Final
    private ChunkVertexEncoder.Vertex[] vertices;

    /** Adds the inherited vanilla default here so only Sodium's fallback consumer is replaced. */
    @Override
    public void putBulkData(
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
        SodiumBulkQuadWriter.write(
                this,
                this.vertices,
                pose,
                quad,
                brightness,
                red,
                green,
                blue,
                alpha,
                lightmap,
                packedOverlay,
                readAlpha);
    }
}

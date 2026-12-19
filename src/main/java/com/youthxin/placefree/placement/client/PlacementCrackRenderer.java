package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

/**
 * Breaking cracks for a placement being mined in survival (issue 22). A placement writes no grid
 * block, so its cell is air and vanilla's {@code destroyBlockProgress} pass finds no quads to
 * decal; this renders the same vanilla destroy-stage overlay onto the placement's own baked model,
 * using the exact pose the chunk baking uses (translate to the block corner, rotate/scale about the
 * center, shift the corner-based model by -0.5) so the cracks sit on the visible surface. The
 * {@link SheetedDecalTextureGenerator} projects the stage texture exactly like vanilla block cracks.
 */
public final class PlacementCrackRenderer {
    private PlacementCrackRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        BlockPlacement target = PlacementClientAttack.survivalTarget();
        int stage = PlacementClientAttack.crackStage();
        if (target == null || stage < 0) {
            return;
        }
        Camera camera = event.getCamera();
        Vec3 cameraPos = camera.getPosition();
        PlacementPos center = target.center();
        BlockPos pos = center.blockPos();
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        pose.translate(
                center.blockX() - cameraPos.x,
                center.blockY() - cameraPos.y,
                center.blockZ() - cameraPos.z);
        PlacementPose.applyTransform(pose, target);
        // Mirror the chunk baking: the vanilla model is corner-based, centered by this shift.
        pose.translate(-0.5, -0.5, -0.5);
        VertexConsumer consumer = new SheetedDecalTextureGenerator(
                minecraft.renderBuffers().crumblingBufferSource().getBuffer(ModelBakery.DESTROY_TYPES.get(stage)),
                pose.last(), 1.0F);
        minecraft.getBlockRenderer().renderBreakingTexture(target.state(), pos, minecraft.level, pose, consumer, ModelData.EMPTY);
        pose.popPose();
        minecraft.renderBuffers().crumblingBufferSource().endBatch();
    }
}

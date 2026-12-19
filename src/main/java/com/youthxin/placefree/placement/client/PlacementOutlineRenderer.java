package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * Vanilla-style pick outline for a targeted free placement. The shared client ray downgrades
 * the vanilla hit to MISS while a placement is targeted, so neither the vanilla block outline
 * nor DrawBlockHighlightEvent fires; this draws the same black 0.4-alpha lines around the
 * placement's exact OBB — the same quaternion and scale the pick ray strikes — camera-relative
 * and depth-tested like vanilla lines.
 */
public final class PlacementOutlineRenderer {
    private PlacementOutlineRenderer() {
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
        if (!minecraft.options.getCameraType().isFirstPerson() || minecraft.options.hideGui) {
            return;
        }
        PlacementTargeting.Target target = PlacementClientAttack.currentTarget();
        if (target == null) {
            return;
        }
        Camera camera = event.getCamera();
        Placement placement = target.placement();
        PlacementPos center = placement.center();
        Vec3 cameraPos = camera.getPosition();
        VertexConsumer buffer = minecraft.renderBuffers().bufferSource().getBuffer(RenderType.lines());
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        pose.translate(
                center.blockX() - cameraPos.x,
                center.blockY() - cameraPos.y,
                center.blockZ() - cameraPos.z);
        PlacementPose.applyTransform(pose, placement);
        // The real state-derived box in local coordinates; the pose applies rotation and scale.
        PlacementShape.LocalBox box = placement.localBox();
        Vec3 min = box.offset().subtract(box.halfExtents());
        Vec3 max = box.offset().add(box.halfExtents());
        LevelRenderer.renderLineBox(pose, buffer, min.x, min.y, min.z, max.x, max.y, max.z, 0.0F, 0.0F, 0.0F, 0.4F);
        pose.popPose();
        minecraft.renderBuffers().bufferSource().endBatch(RenderType.lines());
    }
}

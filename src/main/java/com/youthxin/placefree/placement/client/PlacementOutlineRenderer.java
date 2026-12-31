package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementTargeting;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * Vanilla-style pick outline for a targeted free placement. Item placements draw their cached
 * model-derived outline from {@link ItemModelOutlines} and fall back to {@code localBox} when the
 * model outline is empty; block placements draw every visual {@code getShape} sub-box (plus the
 * derived second part's sub-boxes) in the same anchor-centered local basis as {@code localBox.offset},
 * and fall back to {@code localBox} when there are none. Both use the placement's quaternion and
 * scale, camera-relative coordinates and vanilla-style black 0.4-alpha depth-tested lines.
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
        ClientLevel level = minecraft.level;
        if (level == null || minecraft.player == null) {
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
        try {
            pose.translate(
                    center.blockX() - cameraPos.x,
                    center.blockY() - cameraPos.y,
                    center.blockZ() - cameraPos.z);
            PlacementPose.applyTransform(pose, placement);
            renderPickGeometry(pose, buffer, placement, level);
        } finally {
            pose.popPose();
        }
        minecraft.renderBuffers().bufferSource().endBatch(RenderType.lines());
    }

    private static void renderPickGeometry(PoseStack pose, VertexConsumer buffer, Placement placement,
            ClientLevel level) {
        if (placement instanceof ItemPlacement item) {
            ItemOutlineGeometry outline = ItemModelOutlines.get(item, level);
            if (!outline.isEmpty()) {
                outline.render(pose, buffer);
                return;
            }
        } else if (placement instanceof BlockPlacement block) {
            List<AABB> boxes = blockOutlineBoxes(block.state());
            if (!boxes.isEmpty()) {
                for (AABB box : boxes) {
                    LevelRenderer.renderLineBox(pose, buffer,
                            box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
                            0.0F, 0.0F, 0.0F, 0.4F);
                }
                return;
            }
        }
        PlacementShape.LocalBox box = placement.localBox();
        Vec3 min = box.offset().subtract(box.halfExtents());
        Vec3 max = box.offset().add(box.halfExtents());
        LevelRenderer.renderLineBox(pose, buffer, min.x, min.y, min.z, max.x, max.y, max.z,
                0.0F, 0.0F, 0.0F, 0.4F);
    }

    /**
     * Local AABBs of the visual shape sub-boxes consumed by {@link PlacementShape#clip}, shifted by
     * {@code -0.5} from vanilla's corner-based cell coordinates into anchor-centered local
     * coordinates (the basis of {@code localBox.offset}), including a derived second part's boxes.
     */
    static List<AABB> blockOutlineBoxes(BlockState state) {
        return PlacementShape.blockPickBoxes(state);
    }
}

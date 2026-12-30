package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/** Per-frame drawing only for custom-rendered (BEWLR) item placements; block placements bake. */
public final class PlacementDynamicRenderer {
    private PlacementDynamicRenderer() {
    }

    /** A custom (BEWLR) model draws dynamically, including a measured model changed by a reload. */
    public static boolean isDynamicItem(ItemPlacement item, Minecraft minecraft) {
        return minecraft.getItemRenderer().getModel(
                        item.stack(), minecraft.level, minecraft.player,
                        PlacementRenderPreparation.ITEM_MODEL_SEED).isCustomRenderer();
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        ClientLevel level = mc.level;
        Vec3 cameraPos = event.getCamera().getPosition();
        int radius = mc.options.getEffectiveRenderDistance();
        int cameraChunkX = SectionPos.blockToSectionCoord(cameraPos.x);
        int cameraChunkZ = SectionPos.blockToSectionCoord(cameraPos.z);
        Placement dragSuppressed = PlacementSelection.view().suppressed();
        Frustum frustum = event.getFrustum();
        PoseStack pose = event.getPoseStack();
        MultiBufferSource.BufferSource source = mc.renderBuffers().bufferSource();
        boolean drew = false;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunk(cameraChunkX + dx, cameraChunkZ + dz, false);
                if (chunk == null) {
                    continue;
                }
                Optional<PlacementStorage> storage = PlacementStorage.existing(chunk);
                if (storage.isEmpty()) {
                    continue;
                }
                for (Placement placement : storage.get().placements()) {
                    if (!(placement instanceof ItemPlacement item) || !isDynamicItem(item, mc)) {
                        continue;
                    }
                    if (placement.equals(dragSuppressed)) {
                        continue;
                    }
                    if (frustum != null && !frustum.isVisible(PlacementShape.of(placement).bounds())) {
                        continue;
                    }
                    drawWorld(item, pose, cameraPos, source, level);
                    drew = true;
                }
            }
        }
        if (drew) {
            // BEWLR items may write any entity sheet: flush them at this translucent-stage boundary.
            source.endBatch();
        }
    }

    /** Applies the shared placement pose, then draws the item through vanilla's BEWLR path. */
    static void drawWorld(
            ItemPlacement placement, PoseStack pose, Vec3 cameraPos, MultiBufferSource buffers, ClientLevel level) {
        PlacementPos center = placement.center();
        pose.pushPose();
        pose.translate(
                center.blockX() - cameraPos.x,
                center.blockY() - cameraPos.y,
                center.blockZ() - cameraPos.z);
        int light = LevelRenderer.getLightColor(level, center.blockPos());
        if (placement.geometry() == null) {
            PlacementPose.applyTransform(pose, placement);
            Minecraft.getInstance().getItemRenderer().renderStatic(
                    placement.stack(), ItemDisplayContext.NONE, light, OverlayTexture.NO_OVERLAY,
                    pose, buffers, level, PlacementRenderPreparation.ITEM_MODEL_SEED);
        } else {
            ItemModelEngine.draw(
                    placement, pose, buffers, light, level, PlacementRenderPreparation.ITEM_MODEL_SEED);
        }
        pose.popPose();
    }
}

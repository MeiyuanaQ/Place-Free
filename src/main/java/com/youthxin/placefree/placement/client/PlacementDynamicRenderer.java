package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * Per-frame drawing of the placements the chunk bake cannot represent: bed block placements (no
 * baked block model) and custom-rendered (BEWLR) item placements. Runs at the same
 * {@code AFTER_TRANSLUCENT_BLOCKS} stage as the ghost preview, enumerates the loaded chunks around
 * the camera and draws each dynamic record through {@code ItemRenderer.renderStatic(NONE)} — the
 * same convention as the preview's legacy item branch. The ghost preview draws its candidate
 * through the same world core. The bed atlas is only ever written through the caller's bufferSource,
 * never into a chunk block atlas.
 */
public final class PlacementDynamicRenderer {
    private PlacementDynamicRenderer() {
    }

    /** A bed block placement draws dynamically: its block state has no baked model. */
    static boolean isDynamicBlock(BlockPlacement block) {
        return block.state().getBlock() instanceof BedBlock;
    }

    /** An unmeasured item whose model is a custom (BEWLR) renderer draws dynamically. */
    public static boolean isDynamicItem(ItemPlacement item, Minecraft minecraft) {
        return item.geometry() == null
                && minecraft.getItemRenderer().getModel(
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
                    boolean dynamic = placement instanceof BlockPlacement block
                            ? isDynamicBlock(block)
                            : placement instanceof ItemPlacement item && isDynamicItem(item, mc);
                    if (!dynamic) {
                        continue;
                    }
                    if (placement.equals(dragSuppressed)) {
                        continue;
                    }
                    if (frustum != null && !frustum.isVisible(PlacementShape.of(placement).bounds())) {
                        continue;
                    }
                    drawWorld(placement, pose, cameraPos, source, level);
                    drew = true;
                }
            }
        }
        if (drew) {
            // BEWLR items may write any entity sheet (bed, chest, shulker, banner, shield, skull,
            // …): a fixed list would leave those buffers until the end-of-frame flush, drawing
            // opaque sheets over rain/particles and losing translucent sorting. Full flush, same
            // as the ghost's dynamic path at this stage.
            source.endBatch();
        }
    }

    /**
     * World path: the pose is the stage pose (identity at the camera). Translates camera-relative
     * to the placement center, applies the placement transform, then draws through the shared
     * core. The caller owns the buffers and their flush.
     */
    static void drawWorld(
            Placement placement, PoseStack pose, Vec3 cameraPos, MultiBufferSource buffers, ClientLevel level) {
        PlacementPos center = placement.center();
        pose.pushPose();
        pose.translate(
                center.blockX() - cameraPos.x,
                center.blockY() - cameraPos.y,
                center.blockZ() - cameraPos.z);
        PlacementPose.applyTransform(pose, placement);
        drawDynamic(placement, pose, buffers, LevelRenderer.getLightColor(level, center.blockPos()), level);
        pose.popPose();
    }

    /**
     * The shared renderStatic core. A bed block draws its built-in item form, which faces SOUTH
     * (BedRenderer.render with a null level renders both pieces at Direction.SOUTH); the state's
     * FACING is applied as a Y turn. BedRenderer.renderPiece composes Rx(90)·Rz(180+toYRot) for a
     * placed part versus Rx(90)·Rz(180) for the SOUTH item form, so the item-to-facing turn is
     * Ry(-toYRot): the pillow (+Z in the item form) lands along FACING. renderStatic centers the
     * model by -0.5 itself, the same convention as the preview's legacy item branch.
     *
     * <p>The item form spans TWO cells: after renderStatic's -0.5 centering the head piece sits in
     * the anchor cell and the foot piece in the cell at -FACING, while the placement anchors the
     * FOOT cell (secondPart/LocalBox put the head at +FACING). The +1Z local shift after the Y turn
     * moves both pieces one cell along FACING, so the foot lands on the anchor and the drawn model
     * matches the collision box and the outline. Bed ITEM placements are unaffected (their default
     * NORTH union box already coincides with the unshifted item form), so only the block branch
     * shifts.
     */
    private static void drawDynamic(
            Placement placement, PoseStack pose, MultiBufferSource buffers, int light, @Nullable Level level) {
        ItemStack stack;
        if (placement instanceof BlockPlacement block) {
            BlockState state = block.state();
            stack = new ItemStack(state.getBlock());
            pose.mulPose(Axis.YP.rotationDegrees(-state.getValue(BedBlock.FACING).toYRot()));
            pose.translate(0.0F, 0.0F, 1.0F);
        } else {
            stack = ((ItemPlacement) placement).stack();
        }
        Minecraft.getInstance().getItemRenderer().renderStatic(
                stack, ItemDisplayContext.NONE, light, OverlayTexture.NO_OVERLAY, pose, buffers, level,
                PlacementRenderPreparation.ITEM_MODEL_SEED);
    }
}

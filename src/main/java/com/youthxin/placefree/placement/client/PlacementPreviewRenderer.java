package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.placefreeClient;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementOutlineTargeting;
import com.youthxin.placefree.placement.PlacementQuery;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import java.util.function.Function;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.RenderTypeHelper;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.client.model.pipeline.VertexConsumerWrapper;

/**
 * Dynamic placement drawing for two distinct cases: ordinary candidates and remembered outlines
 * keep their 0.6 alpha ghost appearance, while the selected record uses its models' normal render
 * types and materials at the continuous drag pose. The stage pose is identity: translate
 * camera-relative to the center, apply the placement transform, then shift the corner-based
 * vanilla model by half a block — the same convention as {@link PlacementOutlineRenderer}.
 */
public final class PlacementPreviewRenderer {
    private PlacementPreviewRenderer() {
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
        PreviewFrame frame = new PreviewFrame(mc);
        // The selection drag owns the preview frame: its record keeps the quantized identity
        // anchor while its vertices translate to the same continuous center as the gizmo.
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        Placement selectionPreview = selection.preview();
        if (selectionPreview != null) {
            drawSelection(event, mc, selectionPreview, selection, frame);
            return;
        }
        // Adventure/spectator never place, so no ghost either. The shared candidate gate reads
        // mayBuild, which the abilities packet never syncs; the client gates on the game mode.
        if (!PlacementService.canFreePlace(mc.gameMode.getPlayerMode())) {
            return;
        }
        if (!placefreeClient.session().isActive()) {
            return;
        }
        // Off-field Alt mode: remembered outlines in the 5x5x5 region around the aimed cell
        // (real placement origin, vanilla hit cell, else the player cell), each drawn through
        // the same ghost path before the candidate ghost.
        BlockPos regionCenter = PlacementOutlineTargeting.regionCenter(
                PlacementClientAttack.currentTarget(), mc.hitResult, mc.player.blockPosition());
        PlacementQuery.forEachRenderableOutline(mc.level, new AABB(regionCenter).inflate(2), outline -> {
            if (outline.remembered()
                    && PlacementOutlineTargeting.inRegion(regionCenter, outline.center())) {
                drawGhost(event, mc, outline.content(), frame);
            }
        });
        ItemStack held = mc.player.getMainHandItem();
        if (PlacementOutlineTargeting.restoreRequest(
                PlacementClientAttack.currentOutlineTarget(), held).isPresent()) {
            return;
        }
        PlacementForm form = PlacementClientConfig.formFor(held);
        ItemGeometry geometry = ItemModelEngine.measure(held, mc.level);
        Optional<Placement> preview = PlacementService.resolve(
                mc.level, mc.player, InteractionHand.MAIN_HAND, placefreeClient.session().depth(),
                PlacementAimOrientation.effectiveTransform(
                        mc, InteractionHand.MAIN_HAND, placefreeClient.session().transform()),
                form, geometry);
        if (preview.isEmpty()) {
            return;
        }
        drawGhost(event, mc, preview.get(), frame);
    }

    /** Ordinary candidates and remembered outlines keep the translucent ghost appearance. */
    private static void drawGhost(
            RenderLevelStageEvent event, Minecraft mc, Placement placement, PreviewFrame frame) {
        draw(event, mc, placement, frame, null, true, null);
    }

    /** The dragged record replaces its suppressed bake with normal, unmodified materials. */
    private static void drawSelection(
            RenderLevelStageEvent event, Minecraft mc, Placement placement,
            PlacementSelection.SelectionView selection, PreviewFrame frame) {
        draw(event, mc, placement, frame, selection.center(), false, selection.suppressed());
    }

    /**
     * Draws one resolved placement. A non-null visual center changes only vertex translation;
     * the record center remains the identity, culling and lighting anchor. Ghost draws redirect
     * every sheet through the 0.6 alpha wrapper; selection draws keep the models' own render types.
     */
    private static void draw(
            RenderLevelStageEvent event, Minecraft mc, Placement placement, PreviewFrame frame,
            @Nullable Vec3 visualCenter, boolean ghost, @Nullable Placement dragSuppressed) {
        PlacementPos center = placement.center();
        double renderX = visualCenter != null ? visualCenter.x : center.blockX();
        double renderY = visualCenter != null ? visualCenter.y : center.blockY();
        double renderZ = visualCenter != null ? visualCenter.z : center.blockZ();
        Vec3 cameraPos = event.getCamera().getPosition();
        PoseStack pose = event.getPoseStack();
        MultiBufferSource.BufferSource source = mc.renderBuffers().bufferSource();
        if (placement instanceof BlockPlacement block) {
            PlacementCoplanarCulling.Index index = frame.index(center.sectionPos(), dragSuppressed);
            BakedModel model = new PlacementSectionRenderer.CoplanarModel(
                    PlacementRenderPreparation.modelFor(block, mc.getBlockRenderer()), block, index,
                    frame.occluded(block), frame.occluderShape, null);
            BlockPos pos = center.blockPos();
            pose.pushPose();
            pose.translate(
                    renderX - cameraPos.x,
                    renderY - cameraPos.y,
                    renderZ - cameraPos.z);
            PlacementPose.applyTransform(pose, block);
            pose.translate(-0.5, -0.5, -0.5);
            long seed = block.state().getSeed(pos);
            RandomSource random = RandomSource.create(seed);
            if (ghost) {
                for (RenderType renderType : model.getRenderTypes(block.state(), random, ModelData.EMPTY)) {
                    VertexConsumer buffer = new GhostVertexConsumer(
                            source.getBuffer(RenderType.translucent()), 0.6F);
                    mc.getBlockRenderer().getModelRenderer().tesselateBlock(
                            mc.level, model, block.state(), pos, pose, buffer, false, random, seed,
                            OverlayTexture.NO_OVERLAY, ModelData.EMPTY, renderType);
                }
            } else {
                // Vanilla's moving-block path preserves each model render type, converting only
                // translucent chunk geometry to the entity-compatible moving-block equivalent.
                for (RenderType renderType : model.getRenderTypes(
                        block.state(), random, ModelData.EMPTY)) {
                    VertexConsumer buffer = source.getBuffer(
                            RenderTypeHelper.getMovingBlockRenderType(renderType));
                    mc.getBlockRenderer().getModelRenderer().tesselateBlock(
                            mc.level, model, block.state(), pos, pose, buffer, false, random, seed,
                            OverlayTexture.NO_OVERLAY, ModelData.EMPTY, renderType);
                }
            }
            pose.popPose();
        } else if (placement instanceof ItemPlacement item) {
            if (item.geometry() == null && PlacementDynamicRenderer.isDynamicItem(item, mc)) {
                pose.pushPose();
                pose.translate(
                        renderX - center.blockX(),
                        renderY - center.blockY(),
                        renderZ - center.blockZ());
                PlacementDynamicRenderer.drawWorld(
                        item, pose, cameraPos, ghost ? ghostAllSheets(source) : source, mc.level);
                pose.popPose();
                if (ghost) {
                    // BEWLR may write any entity sheet; a fixed flush list leaves it until a
                    // later stage, where opaque sheets overdraw rain and translucent sorting.
                    source.endBatch();
                }
            } else {
                // Vanilla item rendering draws every face of the generated model (including the
                // 1/16 extrusion sides) with the correct item tint; NONE keeps the raw model
                // orientation, matching the chunk bake. Only ghost draws redirect block sheets.
                MultiBufferSource buffers = type -> {
                    if (!ghost) {
                        return source.getBuffer(type);
                    }
                    if (type == Sheets.cutoutBlockSheet() || type == Sheets.translucentCullBlockSheet()
                            || type == Sheets.translucentItemSheet() || type == Sheets.solidBlockSheet()) {
                        return new GhostVertexConsumer(
                                source.getBuffer(Sheets.translucentCullBlockSheet()), 0.6F);
                    }
                    return source.getBuffer(type);
                };
                pose.pushPose();
                pose.translate(
                        renderX - cameraPos.x,
                        renderY - cameraPos.y,
                        renderZ - cameraPos.z);
                if (item.geometry() != null) {
                    // The measured snapshot draws the same model the server collides with; a custom
                    // (BEWLR) item measures but is never drawn. The engine applies rotation and
                    // stored unit * transform.scale(), so no PlacementPose here.
                    MultiBufferSource modelBuffers = type -> {
                        if (!ghost) {
                            return source.getBuffer(type);
                        }
                        if (PlacementRenderTypes.isGlint(type)) {
                            return DiscardVertexConsumer.INSTANCE;
                        }
                        if (PlacementRenderTypes.isGhostSheet(type) || type == RenderType.translucent()) {
                            return new GhostVertexConsumer(
                                    source.getBuffer(Sheets.translucentCullBlockSheet()), 0.6F);
                        }
                        return source.getBuffer(type);
                    };
                    ItemModelEngine.draw(
                            item, pose, modelBuffers,
                            LevelRenderer.getLightColor(mc.level, center.blockPos()),
                            mc.level, PlacementRenderPreparation.ITEM_MODEL_SEED);
                } else {
                    // Legacy 1/16 box: renderStatic already centers the model by -0.5; a second
                    // translate here would double-center and shift the preview off the anchor.
                    PlacementPose.applyTransform(pose, item);
                    mc.getItemRenderer().renderStatic(
                            item.stack(), ItemDisplayContext.NONE,
                            LevelRenderer.getLightColor(mc.level, center.blockPos()),
                            OverlayTexture.NO_OVERLAY, pose, buffers, mc.level,
                            PlacementRenderPreparation.ITEM_MODEL_SEED);
                }
                pose.popPose();
            }
            if (ghost) {
                source.endBatch(Sheets.translucentCullBlockSheet());
                source.endBatch(RenderType.glint());
                source.endBatch(RenderType.glintTranslucent());
                source.endBatch(RenderType.entityGlint());
                source.endBatch(RenderType.entityGlintDirect());
            }
        }
        if (!ghost) {
            // Opaque, translucent and glint sheets must all flush at this world-render stage.
            source.endBatch();
        } else {
            source.endBatch(RenderType.translucent());
        }
    }
    private static final class PreviewFrame {
        private final Minecraft mc;
        private final Function<BlockPos, VoxelShape> occluderShape;
        private final Map<FrameKey, PlacementCoplanarCulling.Index> indexes = new HashMap<>();
        private final Map<Placement, Set<Direction>> occlusion = new HashMap<>();

        PreviewFrame(Minecraft mc) {
            this.mc = mc;
            this.occluderShape = pos -> {
                BlockState occluder = mc.level.getBlockState(pos);
                return occluder.canOcclude()
                        ? occluder.getOcclusionShape(mc.level, pos) : Shapes.empty();
            };
        }

        PlacementCoplanarCulling.Index index(
                SectionPos section, @Nullable Placement dragSuppressed) {
            return indexes.computeIfAbsent(new FrameKey(section, dragSuppressed), this::buildIndex);
        }

        Set<Direction> occluded(Placement placement) {
            return occlusion.computeIfAbsent(placement, key -> Set.copyOf(
                    PlacementFaceCulling.buriedFaces(
                            key.center(), key.transform(), key.localBox(), occluderShape)));
        }

        private PlacementCoplanarCulling.Index buildIndex(FrameKey frameKey) {
            List<Placement> winners = ghostWinners(
                    PlacementRenderPreparation.haloPlacements(mc.level, frameKey.section()),
                    frameKey.dragSuppressed());
            List<Set<Direction>> winnerOcclusion = new ArrayList<>(winners.size());
            for (Placement winner : winners) {
                winnerOcclusion.add(occluded(winner));
            }
            PlacementPreviewEnvironmentCache.Key cacheKey =
                    new PlacementPreviewEnvironmentCache.Key(
                            frameKey.section(), winners, winnerOcclusion);
            PlacementCoplanarCulling.Index cached =
                    PlacementPreviewEnvironmentCache.cached(mc.level, cacheKey);
            if (cached != null) {
                return cached;
            }

            // The candidate never registers: it yields to every already-baked face in its halo.
            PlacementCoplanarCulling.Index index = new PlacementCoplanarCulling.Index();
            for (int i = 0; i < winners.size(); i++) {
                Placement winner = winners.get(i);
                Set<Direction> occluded = winnerOcclusion.get(i);
                if (winner instanceof BlockPlacement block) {
                    long seed = block.state().getSeed(block.center().blockPos());
                    PlacementCoplanarCulling.register(
                            index, block,
                            PlacementRenderPreparation.modelFor(block, mc.getBlockRenderer()),
                            occluded, RandomSource.create(seed), seed);
                } else if (winner instanceof ItemPlacement item) {
                    PlacementTransform transform = item.transform();
                    if (item.geometry() != null) {
                        for (BakedQuad quad : ItemModelEngine.captureNormalizedQuads(item, mc.level)) {
                            if (!PlacementFaceCulling.buriedIdentityFace(transform, occluded, quad)) {
                                PlacementCoplanarCulling.registerQuad(index, transform, item.center(), quad);
                            }
                        }
                    } else {
                        PlacementRenderPreparation.ItemVisuals visuals =
                                PlacementRenderPreparation.captureItem(item, mc.level);
                        if (visuals != null) {
                            for (BakedQuad quad : visuals.registerOrder()) {
                                if (!PlacementFaceCulling.buriedIdentityFace(transform, occluded, quad)) {
                                    PlacementCoplanarCulling.registerQuad(index, transform, item.center(), quad);
                                }
                            }
                        }
                    }
                }
            }
            PlacementPreviewEnvironmentCache.cache(mc.level, cacheKey, index);
            return index;
        }
    }

    private record FrameKey(SectionPos section, @Nullable Placement dragSuppressed) {
        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof FrameKey key
                    && section.equals(key.section) && dragSuppressed == key.dragSuppressed;
        }

        @Override
        public int hashCode() {
            return 31 * section.hashCode() + System.identityHashCode(dragSuppressed);
        }
    }


    static List<Placement> ghostWinners(
            List<Placement> placements, @Nullable Placement dragSuppressed) {
        if (dragSuppressed == null) {
            return placements;
        }
        // The dragged record's baked geometry is suppressed, so its stored faces must not cull
        // the direct ghost replacing it. Identity preserves genuinely separate records that share
        // a center and must still arbitrate against one another.
        return placements.stream().filter(placement -> placement != dragSuppressed).toList();
    }

    /**
     * Ghost wrapping for the dynamic draws: every sheet keeps its own RenderType and atlas at
     * 0.6 alpha (the bed atlas must never be redirected into the chunk block sheets); glint has
     * no ghost representation and is discarded.
     */
    private static MultiBufferSource ghostAllSheets(MultiBufferSource.BufferSource source) {
        return type -> PlacementRenderTypes.isGlint(type)
                ? DiscardVertexConsumer.INSTANCE
                : new GhostVertexConsumer(source.getBuffer(type), 0.6F);
    }

    /** Scales every vertex color's alpha so the whole ghost reads as a translucent preview. */
    private static final class GhostVertexConsumer extends VertexConsumerWrapper {
        private final float alpha;

        GhostVertexConsumer(VertexConsumer parent, float alpha) {
            super(parent);
            this.alpha = alpha;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return parent.setColor(r, g, b, scaleAlpha(a));
        }

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v,
                int overlay, int light, float normalX, float normalY, float normalZ) {
            int a = scaleAlpha(color >>> 24);
            parent.addVertex(x, y, z, a << 24 | (color & 0x00FFFFFF), u, v, overlay, light,
                    normalX, normalY, normalZ);
        }

        private int scaleAlpha(int a) {
            return Math.round(a * alpha);
        }
    }
}

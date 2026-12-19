package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.client.PlacementRenderPreparation.ItemPass;
import com.youthxin.placefree.placement.client.PlacementRenderPreparation.ItemVisuals;
import java.util.ArrayList;
import java.util.List;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.util.FastColor;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.data.ModelData;
import javax.annotation.Nullable;

/**
 * Bakes free placements into the chunk section that owns their center, using the vanilla batched
 * block path. The immutable snapshot (records + baked models + dispatcher) is resolved on the main
 * thread inside the event; the render lambda runs on a chunk-build worker and never touches the
 * chunk attachment, the level or {@link Minecraft}.
 */
public final class PlacementSectionRenderer {
    private PlacementSectionRenderer() {
    }

    @SubscribeEvent
    public static void onAddSectionGeometry(AddSectionGeometryEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!(event.getLevel() instanceof ClientLevel level) || minecraft.level != level) {
            return;
        }
        BlockPos sectionOrigin = event.getSectionOrigin();
        SectionPos section = SectionPos.of(sectionOrigin);
        BlockRenderDispatcher dispatcher = minecraft.getBlockRenderer();
        List<RenderablePlacement> combined = new ArrayList<>();
        boolean hasLocal = false;
        // The selection drag's record is drawn by its ghost preview at the predicted pose.
        Placement dragSuppressed = PlacementSelection.view().suppressed();
        for (Placement placement : PlacementRenderPreparation.haloPlacements(level, section)) {
            if (placement.equals(dragSuppressed)) {
                continue;
            }
            if (placement instanceof BlockPlacement block && PlacementDynamicRenderer.isDynamicBlock(block)) {
                // A bed has no baked block model; the dynamic renderer draws it per frame, so it
                // contributes no chunk geometry and no coplanar winners.
                continue;
            }
            boolean local = placement.center().sectionPos().equals(section);
            hasLocal |= local;
            if (placement instanceof BlockPlacement block) {
                combined.add(new RenderablePlacement(block, PlacementRenderPreparation.modelFor(block, dispatcher), null, local));
            } else if (placement instanceof ItemPlacement item) {
                if (item.geometry() != null) {
                    // The measured snapshot is drawn by the local model path on the build worker;
                    // no quad snapshot is needed. Only the center section draws it (see
                    // drawsMeasuredItem); halo entries join the winner order, which this path
                    // does not participate in (S2 may wrap its output).
                    combined.add(new RenderablePlacement(item, null, null, local));
                } else {
                    ItemVisuals visuals = PlacementRenderPreparation.captureItem(item, level);
                    if (visuals != null) {
                        combined.add(new RenderablePlacement(item, null, visuals, local));
                    }
                }
            }
        }
        if (!hasLocal) {
            return;
        }
        event.addRenderer(context -> render(dispatcher, combined, sectionOrigin, context, level));
    }

    private static void render(
            BlockRenderDispatcher dispatcher,
            List<RenderablePlacement> renderables,
            BlockPos sectionOrigin,
            AddSectionGeometryEvent.SectionRenderingContext context,
            ClientLevel level) {
        BlockAndTintGetter region = context.getRegion();
        Function<BlockPos, VoxelShape> occluderShape = pos -> {
            BlockState occluder = region.getBlockState(pos);
            return occluder.canOcclude() ? occluder.getOcclusionShape(region, pos) : Shapes.empty();
        };
        // Coplanar winners accumulate in total order across this section and its coplanar halo.
        PlacementCoplanarCulling.Index index = new PlacementCoplanarCulling.Index();
        for (RenderablePlacement renderable : renderables) {
            if (renderable.placement() instanceof BlockPlacement placement) {
                renderBlock(dispatcher, renderable, placement, region, sectionOrigin, context, index, occluderShape);
            } else if (renderable.placement() instanceof ItemPlacement placement) {
                renderItem(
                        dispatcher, renderable, placement, region, sectionOrigin, context, index,
                        occluderShape, level);
            }
        }
    }

    private static void renderBlock(
            BlockRenderDispatcher dispatcher,
            RenderablePlacement renderable,
            BlockPlacement placement,
            BlockAndTintGetter region,
            BlockPos sectionOrigin,
            AddSectionGeometryEvent.SectionRenderingContext context,
            PlacementCoplanarCulling.Index index,
            Function<BlockPos, VoxelShape> occluderShape) {
        PlacementPos center = placement.center();
        BlockState state = placement.state();
        BlockPos lightingPos = BlockPos.containing(center.blockX(), center.blockY(), center.blockZ());
        long seed = state.getSeed(lightingPos);
        RandomSource random = RandomSource.create(seed);
        PlacementTransform transform = placement.transform();
        PlacementShape.LocalBox box = PlacementShape.LocalBox.of(state);
        // Vanilla culls against the lightingPos cell neighbors, but the geometry follows the
        // state-derived sub-block box. Cull each face at its actual plane instead and feed
        // the decision through the model wrapper, with vanilla's own culling disabled.
        Set<Direction> occluded = PlacementFaceCulling.buriedFaces(center, transform, box, occluderShape);
        // Identity culling and per-plane lighting remaps follow the state-derived local box,
        // whose faces generally lie inside cells rather than on cell boundaries. The lighting
        // view keeps vanilla AO on corner/edge occluders and walks only the base samples of
        // the face being tessellated out of solids; the model wrapper reports each side as
        // vanilla requests it. Transformed faces are never cell-culled at the anchor (their
        // real planes miss the anchor cell's neighbors); coplanar arbitration decides contact
        // yielding and the depth buffer hides burial. Their light samples follow the rotated
        // face planes into world cells: corner/edge occluders keep vanilla AO, only the
        // tessellated face's base samples walk out of contact solids, and face shade uses
        // the world normal.
        PlacementLightingRegion lighting = new PlacementLightingRegion(region, center, transform, box);
        // Transformed faces cannot go through vanilla's per-quad AO: coplanar slivers break
        // its canonical corner-index assignment (issue 39 rework round 5). They are emitted
        // with the face's captured corner light resampled at each sliver vertex instead.
        if (renderable.local()) {
            // Remapped light answers must not hit cache entries left by vanilla blocks or other placements.
            ModelBlockRenderer.clearCache();
            // The context pose stack is at identity; apply the same transform as picking about
            // the center (quaternion, then scale), then shift the corner-based vanilla model
            // by half a block.
            context.getPoseStack().pushPose();
            try {
                context.getPoseStack().translate(
                        center.blockX() - sectionOrigin.getX(),
                        center.blockY() - sectionOrigin.getY(),
                        center.blockZ() - sectionOrigin.getZ());
                PlacementPose.applyTransform(context.getPoseStack(), placement);
                context.getPoseStack().translate(-0.5, -0.5, -0.5);
                for (RenderType renderType : renderable.model().getRenderTypes(state, random, ModelData.EMPTY)) {
                    VertexConsumer buffer = context.getOrCreateChunkBuffer(renderType);
                    if (transform.isIdentity()) {
                        // Coplanar arbitration (issues 33/34/40): the wrapper clips every loser
                        // quad around vanilla and earlier-placement winners on its own plane.
                        BakedModel model = new CoplanarModel(
                                renderable.model(), placement, index, occluded, occluderShape, lighting::enterFace);
                        dispatcher.getModelRenderer().tesselateBlock(
                                lighting, model, state, lightingPos, context.getPoseStack(), buffer,
                                false, random, seed, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, renderType);
                    } else {
                        renderTransformed(
                                dispatcher, lighting, renderable.model(), state, lightingPos, context, buffer,
                                random, seed, renderType, index, center, transform, occluded, occluderShape);
                    }
                }
            } finally {
                context.getPoseStack().popPose();
            }
        }
        PlacementCoplanarCulling.register(
                index, placement, renderable.model(), occluded, random, seed);
    }

    /**
     * Section draw ownership for measured items: only the section owning the placement's center
     * bakes its local model geometry. Halo entries exist for coplanar arbitration, which the measured
     * path does not join, so a non-center section must never draw them — pickup only marks the
     * center section dirty, and a halo bake would linger as collision-free ghost geometry
     * (ghost-placed-item-pickup). Pure seam so headless regression pins the contract.
     */
    static boolean drawsMeasuredItem(ItemPlacement placement, boolean local) {
        return placement.geometry() != null && local;
    }

    /**
     * Draws one item placement through vanilla's {@link ModelBlockRenderer}: the item quads keep
     * their generated 1/16 extrusion, coplanar losers are clipped, and vanilla computes per-vertex
     * AO brightness with one uniform face lightmap just like the block path. The recorder then
     * re-emits with the item's own tint because vanilla would otherwise use block colors for the
     * synthetic state.
     */
    private static void renderItem(
            BlockRenderDispatcher dispatcher,
            RenderablePlacement renderable,
            ItemPlacement placement,
            BlockAndTintGetter region,
            BlockPos sectionOrigin,
            AddSectionGeometryEvent.SectionRenderingContext context,
            PlacementCoplanarCulling.Index index,
            Function<BlockPos, VoxelShape> occluderShape,
            ClientLevel level) {
        if (drawsMeasuredItem(placement, renderable.local())) {
            renderMeasuredItem(placement, region, sectionOrigin, context, level);
            return;
        }
        ItemVisuals visuals = renderable.visuals();
        if (visuals == null) {
            return;
        }
        PlacementPos center = placement.center();
        PlacementTransform transform = placement.transform();
        Set<Direction> occluded =
                PlacementFaceCulling.buriedFaces(center, transform, placement.localBox(), occluderShape);
        if (renderable.local()) {
            context.getPoseStack().pushPose();
            try {
                context.getPoseStack().translate(
                        center.blockX() - sectionOrigin.getX(),
                        center.blockY() - sectionOrigin.getY(),
                        center.blockZ() - sectionOrigin.getZ());
                PlacementPose.applyTransform(context.getPoseStack(), placement);
                context.getPoseStack().translate(-0.5, -0.5, -0.5);
                PlacementLightingRegion lighting =
                        new PlacementLightingRegion(region, center, transform, placement.localBox());
                RandomSource random = RandomSource.create(PlacementRenderPreparation.ITEM_MODEL_SEED);
                for (ItemPass pass : visuals.passes()) {
                    VertexConsumer buffer = context.getOrCreateChunkBuffer(pass.renderType());
                    random.setSeed(PlacementRenderPreparation.ITEM_MODEL_SEED);
                    renderQuadsWithLighting(
                            dispatcher.getModelRenderer(),
                            lighting,
                            visuals.model(),
                            pass.sided(),
                            pass.general(),
                            ITEM_LIGHTING_STATE,
                            center.blockPos(),
                            context.getPoseStack(),
                            buffer,
                            random,
                            PlacementRenderPreparation.ITEM_MODEL_SEED,
                            pass.renderType(),
                            index,
                            center,
                            transform,
                            occluded,
                            occluderShape,
                            true,
                            visuals::tint,
                            1.0F);
                }
            } finally {
                context.getPoseStack().popPose();
            }
        }
        // Halo placements only contribute winners; local ones were drawn above.
        for (BakedQuad quad : visuals.registerOrder()) {
            if (!PlacementFaceCulling.buriedIdentityFace(transform, occluded, quad)) {
                PlacementCoplanarCulling.registerQuad(index, transform, center, quad);
            }
        }
    }


    /**
     * Bakes an item placement whose local box is a measured local model snapshot. The model is drawn
     * by {@link ItemModelEngine} at the same anchor, rotation and {@code unit * scale} the
     * geometry collides at. Unlike the legacy quad path this output does not participate in the
     * coplanar winner index: {@code ItemModelShape.draw} emits through the item renderer, so no
     * per-quad wrapper is available here (S2 may add one around its output). The legacy path keeps
     * its clipping and registration unchanged.
     */
    private static void renderMeasuredItem(
            ItemPlacement placement,
            BlockAndTintGetter region,
            BlockPos sectionOrigin,
            AddSectionGeometryEvent.SectionRenderingContext context,
            ClientLevel level) {
        PlacementPos center = placement.center();
        PlacementLightingRegion lighting = new PlacementLightingRegion(
                region, center, placement.transform(), placement.localBox());
        int light = LevelRenderer.getLightColor(lighting, center.blockPos());
        MultiBufferSource buffers = type -> measuredItemBuffer(context, type);
        context.getPoseStack().pushPose();
        try {
            context.getPoseStack().translate(
                    center.blockX() - sectionOrigin.getX(),
                    center.blockY() - sectionOrigin.getY(),
                    center.blockZ() - sectionOrigin.getZ());
            ItemModelEngine.draw(
                    placement, context.getPoseStack(), buffers, light, level, PlacementRenderPreparation.ITEM_MODEL_SEED);
        } finally {
            context.getPoseStack().popPose();
        }
    }

    /** Chunk meshes only accept chunk render types; glint has no chunk representation. */
    private static VertexConsumer measuredItemBuffer(
            AddSectionGeometryEvent.SectionRenderingContext context, RenderType type) {
        if (PlacementRenderTypes.isGlint(type)) {
            return DiscardVertexConsumer.INSTANCE;
        }
        if (PlacementRenderTypes.isTranslucent(type)) {
            return context.getOrCreateChunkBuffer(RenderType.translucent());
        }
        return context.getOrCreateChunkBuffer(RenderType.cutout());
    }

    /** Synthetic state only supplies tint/offset/emission hooks to vanilla tessellation. */
    static final BlockState ITEM_LIGHTING_STATE = Blocks.STONE.defaultBlockState();

    private record RenderablePlacement(
            Placement placement,
            @Nullable BakedModel model,
            @Nullable ItemVisuals visuals,
            boolean local) {
    }

    /**
     * Captures vanilla's own per-face corner brightness/lightmap by tessellating the unclipped
     * quads into a recorder, then emits each coplanar sliver with those values resampled at the
     * sliver vertex's UV (issue 39 rework round 5). Vanilla assigns the four corner values by
     * vertex index, which only matches the model's canonical corner order; clipped slivers need
     * the continuous field instead, or shared edges carry shade jumps.
     */
    private static void renderTransformed(
            BlockRenderDispatcher dispatcher, PlacementLightingRegion lighting, BakedModel source,
            BlockState state, BlockPos lightingPos, AddSectionGeometryEvent.SectionRenderingContext context,
            VertexConsumer buffer, RandomSource random, long seed, RenderType renderType,
            PlacementCoplanarCulling.Index index, PlacementPos center, PlacementTransform transform,
            Set<Direction> occluded, Function<BlockPos, VoxelShape> occluderShape) {
        Map<Direction, List<BakedQuad>> sided = new EnumMap<>(Direction.class);
        for (Direction side : Direction.values()) {
            random.setSeed(seed);
            sided.put(side, source.getQuads(state, side, random, ModelData.EMPTY, renderType));
        }
        random.setSeed(seed);
        List<BakedQuad> general = source.getQuads(state, null, random, ModelData.EMPTY, renderType);
        renderQuadsWithLighting(
                dispatcher.getModelRenderer(),
                lighting,
                source,
                sided,
                general,
                state,
                lightingPos,
                context.getPoseStack(),
                buffer,
                random,
                seed,
                renderType,
                index,
                center,
                transform,
                occluded,
                occluderShape,
                false,
                null,
                1.0F);
    }

    /**
     * Tessellates unclipped source quads through vanilla so it records per-vertex brightness and
     * the uniform face lightmap, then clips each side around coplanar winners and re-emits every
     * sliver by resampling the source field at its UV. Clipping after vanilla matters: vanilla
     * assigns corner brightness by vertex index, which is wrong for sliver vertices. Item passes
     * pass their own tint lookup and preview alpha; blocks keep the model's captured tint.
     */
    static void renderQuadsWithLighting(
            ModelBlockRenderer renderer,
            PlacementLightingRegion lighting,
            BakedModel baseModel,
            Map<Direction, List<BakedQuad>> sided,
            List<BakedQuad> general,
            BlockState state,
            BlockPos lightingPos,
            PoseStack poseStack,
            VertexConsumer buffer,
            RandomSource random,
            long seed,
            RenderType renderType,
            PlacementCoplanarCulling.Index index,
            PlacementPos center,
            PlacementTransform transform,
            Set<Direction> occluded,
            Function<BlockPos, VoxelShape> occluderShape,
            boolean forceAmbientOcclusion,
            @Nullable IntFunction<Integer> tintLookup,
            float alpha) {
        Map<BakedQuad, FaceLightField> fields = new IdentityHashMap<>();
        VertexConsumer recorder = new VertexConsumer() {
            @Override
            public void putBulkData(
                    PoseStack.Pose pose, BakedQuad quad, float[] brightness,
                    float red, float green, float blue, float alpha,
                    int[] lightmap, int packedOverlay, boolean readAlpha) {
                fields.put(quad, FaceLightField.of(quad, brightness, lightmap, red, green, blue));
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
        };
        BakedModel captureModel = new BakedModelWrapper<>(baseModel) {
            @Override
            public List<BakedQuad> getQuads(
                    BlockState queryState, Direction side, RandomSource queryRandom,
                    ModelData data, RenderType queryType) {
                lighting.enterFace(side);
                return side == null ? general : sided.get(side);
            }

            @Override
            public boolean useAmbientOcclusion() {
                return forceAmbientOcclusion || super.useAmbientOcclusion();
            }
        };
        ModelBlockRenderer.clearCache();
        renderer.tesselateBlock(
                lighting, captureModel, state, lightingPos, poseStack, recorder,
                false, random, seed, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, renderType);
        for (Direction side : Direction.values()) {
            emitSlivers(buffer, poseStack.last(),
                    PlacementCoplanarCulling.faceQuads(
                            index, center, transform, occluded, side, sided.get(side), occluderShape),
                    sided.get(side), fields, tintLookup, alpha);
        }
        emitSlivers(buffer, poseStack.last(),
                PlacementCoplanarCulling.faceQuads(
                        index, center, transform, occluded, null, general, occluderShape),
                general, fields, tintLookup, alpha);
    }

    private static void emitSlivers(
            VertexConsumer buffer, PoseStack.Pose pose, List<BakedQuad> slivers,
            List<BakedQuad> sources, Map<BakedQuad, FaceLightField> fields,
            @Nullable IntFunction<Integer> tintLookup, float alpha) {
        for (BakedQuad sliver : slivers) {
            FaceLightField field = fieldFor(sliver, sources, fields);
            int[] vertices = sliver.getVertices();
            float[] brightness = new float[4];
            int[] lightmap = new int[4];
            for (int i = 0; i < 4; i++) {
                float u = Float.intBitsToFloat(vertices[i * 8 + 4]);
                float v = Float.intBitsToFloat(vertices[i * 8 + 5]);
                brightness[i] = field.brightness(u, v);
                lightmap[i] = field.lightmap(u, v);
            }
            float red;
            float green;
            float blue;
            float outAlpha;
            if (tintLookup == null) {
                red = field.tintRed();
                green = field.tintGreen();
                blue = field.tintBlue();
                outAlpha = alpha;
            } else {
                int tint = tintLookup.apply(sliver.getTintIndex());
                red = FastColor.ARGB32.red(tint) / 255.0F;
                green = FastColor.ARGB32.green(tint) / 255.0F;
                blue = FastColor.ARGB32.blue(tint) / 255.0F;
                outAlpha = FastColor.ARGB32.alpha(tint) / 255.0F * alpha;
            }
            buffer.putBulkData(
                    pose, sliver, brightness, red, green, blue, outAlpha,
                    lightmap, OverlayTexture.NO_OVERLAY, true);
        }
    }

    private static FaceLightField fieldFor(
            BakedQuad sliver, List<BakedQuad> sources, Map<BakedQuad, FaceLightField> fields) {
        int[] vertices = sliver.getVertices();
        for (BakedQuad source : sources) {
            FaceLightField field = fields.get(source);
            if (field == null) {
                continue;
            }
            boolean inside = true;
            for (int i = 0; i < 4; i++) {
                if (!field.contains(
                        Float.intBitsToFloat(vertices[i * 8 + 4]),
                        Float.intBitsToFloat(vertices[i * 8 + 5]))) {
                    inside = false;
                    break;
                }
            }
            if (inside) {
                return field;
            }
        }
        for (BakedQuad source : sources) {
            FaceLightField field = fields.get(source);
            if (field != null) {
                return field;
            }
        }
        return FaceLightField.uniform(1.0F, 15 << 20);
    }

    /**
     * Feeds each face's quads through coplanar arbitration. Identity faces fully buried in vanilla
     * occlusion shapes are emptied first; the rest are clipped around the recorded winners on their
     * own plane so a coplanar loser never fights the winner over the same pixels.
     * The face sink reports each requested side to the lighting view: vanilla tessellates a
     * side's quads immediately after requesting them, so the view knows whose base samples
     * may walk out of contact solids. Null for consumers without a lighting view (ghost).
     */
    static final class CoplanarModel extends BakedModelWrapper<BakedModel> {
        private final BlockPlacement placement;
        private final PlacementCoplanarCulling.Index index;
        private final Set<Direction> occluded;
        private final Function<BlockPos, VoxelShape> occluderShape;
        private final Consumer<Direction> faceSink;

        CoplanarModel(
                BakedModel originalModel, BlockPlacement placement, PlacementCoplanarCulling.Index index,
                Set<Direction> occluded, Function<BlockPos, VoxelShape> occluderShape,
                @Nullable Consumer<Direction> faceSink) {
            super(originalModel);
            this.placement = placement;
            this.index = index;
            this.occluded = occluded;
            this.occluderShape = occluderShape;
            this.faceSink = faceSink;
        }

        @Override
        public List<BakedQuad> getQuads(
                @Nullable BlockState state, @Nullable Direction side, RandomSource random,
                ModelData extraData, @Nullable RenderType renderType) {
            if (this.faceSink != null) {
                this.faceSink.accept(side);
            }
            List<BakedQuad> quads = super.getQuads(state, side, random, extraData, renderType);
            return PlacementCoplanarCulling.faceQuads(
                    this.index, this.placement.center(), this.placement.transform(), this.occluded,
                    side, quads, this.occluderShape);
        }
    }
}

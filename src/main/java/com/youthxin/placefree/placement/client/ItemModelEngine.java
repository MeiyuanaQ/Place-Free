package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.pipeline.VertexConsumerWrapper;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Bridges placefree's single-geometry placement model to the local item measurement/draw
 * implementation. The rest of the mod sees plain {@link ItemGeometry} values.
 */
public final class ItemModelEngine {
    private ItemModelEngine() {
    }

    /** Drops baked-model measurements and derived geometry after a client resource reload. */
    public static void clearModelCache() {
        ItemModelShape.clearCache();
        ItemModelSnapshot.clearCache();
        ItemModelQuads.clearCache();
        ItemModelOutlines.clearCache();
        PlacementPreviewEnvironmentCache.clearCache();
    }

    /**
     * Measures the item's real model box, the model-to-world unit and its pick-quad grid in the
     * same centered local pose the draw path uses. The result is stored in the placement and later
     * drives picking, collision and chunk baking from that stored snapshot. Generated sprite models
     * ({@link ItemModelShape#hasGeneratedSpriteSides()}) first try alpha-mask silhouette pick quads
     * ({@link ItemAlphaGeometry#pickQuads()}), so transparent sprite corners stay unpickable and
     * side strips do not push the model over the raw quad limit. When alpha extraction fails or the
     * model is not a generated sprite, the captured model quads form the grid; if that raw grid
     * exceeds {@link ItemGeometry#MAX_PICK_QUADS}, the measured box is kept with an empty pick-quad
     * grid ({@link ItemGeometry#pickQuads()}), on which callers fall back to box picking. Every
     * non-null result carries {@link ItemGeometry#CURRENT_REVISION}. Custom renderers (BEWLR), a null
     * level or an empty stack return {@code null}.
     */
    @Nullable
    public static ItemGeometry measure(ItemStack stack, @Nullable ClientLevel level) {
        if (level == null || stack.isEmpty()) {
            return null;
        }
        ItemModelShape shape = ItemModelShape.of(stack, level);
        // A custom (BEWLR) item draws its own geometry, so the baked model quads measure
        // nothing real. Keep the legacy box for it: one box nobody can see beats a fabricated
        // one that collides (the legacy bake also skips custom renderers).
        if (!shape.castsShadow()) {
            return null;
        }
        float unit = shape.modelScale(1.0F);
        Vector3fc half = shape.half();
        Vec3 halfExtents = new Vec3(half.x() * unit, half.y() * unit, half.z() * unit);
        ItemGeometry boxOnly = new ItemGeometry(halfExtents, unit);
        ItemPlacement probe = new ItemPlacement(
                new PlacementPos(0, 0, 0), stack, PlacementTransform.IDENTITY, boxOnly);
        List<BakedQuad> captured = captureNormalizedQuadsUncached(probe, level);
        if (shape.hasGeneratedSpriteSides()) {
            ItemAlphaGeometry alpha = ItemAlphaGeometry.fromQuads(captured);
            if (alpha != null) {
                return ItemGeometry.sanitize(new ItemGeometry(
                        halfExtents, unit, alpha.pickQuads(), ItemGeometry.CURRENT_REVISION));
            }
        }
        if (captured.size() > ItemGeometry.MAX_PICK_QUADS) {
            return ItemGeometry.sanitize(boxOnly.withRevision(ItemGeometry.CURRENT_REVISION));
        }
        List<ItemGeometry.PickQuad> pickQuads = new ArrayList<>(captured.size());
        for (BakedQuad quad : captured) {
            int[] vertices = quad.getVertices();
            pickQuads.add(new ItemGeometry.PickQuad(
                    centeredVertex(vertices, 0), centeredVertex(vertices, 1),
                    centeredVertex(vertices, 2), centeredVertex(vertices, 3)));
        }
        return ItemGeometry.sanitize(new ItemGeometry(
                halfExtents, unit, pickQuads, ItemGeometry.CURRENT_REVISION));
    }

    private static Vec3 centeredVertex(int[] vertices, int vertex) {
        int base = vertex * IQuadTransformer.STRIDE;
        return new Vec3(
                Float.intBitsToFloat(vertices[base + IQuadTransformer.POSITION]) - 0.5F,
                Float.intBitsToFloat(vertices[base + IQuadTransformer.POSITION + 1]) - 0.5F,
                Float.intBitsToFloat(vertices[base + IQuadTransformer.POSITION + 2]) - 0.5F);
    }

    /**
     * Draws the item with its middle at the pose stack origin, which the caller has already
     * translated to the placement anchor. The pose applies the placement rotation and then
     * {@code stored unit * transform.scale()}, so the drawn model matches the collision box even
     * after a resource reload changed the current model's measurement.
     *
     * <p>Stable, non-foil item models replay {@link ItemModelSnapshot} on the client thread too;
     * other previews and snapshot capture use the full renderer path. Section workers always replay
     * snapshots instead of touching the client renderer.
     */
    public static void draw(
            ItemPlacement placement,
            PoseStack pose,
            MultiBufferSource buffers,
            int packedLight,
            ClientLevel level,
            int seed) {
        ItemGeometry geometry = placement.geometry();
        if (geometry == null) {
            return;
        }
        ItemStack stack = withoutFoil(placement.stack());
        ItemModelShape shape = ItemModelShape.of(stack, level);
        if (shape.cacheableItemModel() != null && !placement.stack().hasFoil()) {
            ItemModelSnapshot snapshot = captureNormalized(placement, level);
            if (snapshot != null) {
                pose.mulPose(placement.transform().toQuaternion());
                pose.pushPose();
                float scale = placement.transform().scale();
                pose.scale(scale, scale, scale);
                snapshot.render(pose, packedLight, buffers::getBuffer);
                pose.popPose();
                return;
            }
        }
        pose.mulPose(placement.transform().toQuaternion());
        drawNormalized(placement, pose, buffers, packedLight, level, seed,
                geometry.unit() * placement.transform().scale());
    }

    /**
     * Captures the normalized item draw on the client thread. Block colors stay uncached because
     * they depend on the placement's biome; resolved vanilla item models use a bounded content cache.
     * A custom renderer returns {@code null} so the dynamic renderer retains ownership.
     */
    @Nullable
    static ItemModelSnapshot captureNormalized(ItemPlacement placement, ClientLevel level) {
        ItemGeometry geometry = placement.geometry();
        if (geometry == null) {
            return null;
        }
        ItemStack stack = withoutFoil(placement.stack());
        ItemModelShape shape = ItemModelShape.of(stack, level);
        if (!shape.castsShadow()) {
            return null;
        }
        BakedModel cacheModel = shape.cacheableItemModel();
        ItemModelSnapshot.CacheKey key = cacheModel == null
                ? null : ItemModelSnapshot.cacheKey(stack, cacheModel, geometry.unit());
        if (key != null) {
            ItemModelSnapshot cached = ItemModelSnapshot.cached(key);
            if (cached != null) {
                return cached;
            }
        }
        ItemModelSnapshot snapshot = ItemModelSnapshot.capture(buffers -> drawNormalizedStack(
                placement, stack, new PoseStack(), buffers, 0, level,
                PlacementRenderPreparation.ITEM_MODEL_SEED, geometry.unit()));
        if (key != null) {
            ItemModelSnapshot.cache(key, snapshot);
        }
        return snapshot;
    }

    /**
     * Scene-node variant using the chunk bake's model seed without widening that constant's scope.
     */
    public static void drawNormalized(
            ItemPlacement placement,
            PoseStack pose,
            MultiBufferSource buffers,
            int packedLight,
            ClientLevel level,
            float scale) {
        drawNormalized(placement, pose, buffers, packedLight, level,
                PlacementRenderPreparation.ITEM_MODEL_SEED, scale);
    }

    /**
     * Draws the same normalized model as the chunk bake without applying the placement rotation or
     * player-controlled scale. The caller owns those transforms and supplies their coordinate-unit
     * conversion in {@code scale}: world blocks use {@code geometry.unit()}.
     */
    public static void drawNormalized(
            ItemPlacement placement,
            PoseStack pose,
            MultiBufferSource buffers,
            int packedLight,
            ClientLevel level,
            int seed,
            float scale) {
        drawNormalizedStack(placement, placement.stack(), pose, buffers, packedLight, level, seed, scale);
    }

    private static void drawNormalizedStack(
            ItemPlacement placement,
            ItemStack stack,
            PoseStack pose,
            MultiBufferSource buffers,
            int packedLight,
            ClientLevel level,
            int seed,
            float scale) {
        if (placement.geometry() == null) {
            return;
        }
        ItemModelShape shape = ItemModelShape.of(stack, level);
        MultiBufferSource source = buffers;
        if (level != null && stack.getItem() instanceof BlockItem blockItem) {
            // Same state derivation as ItemModelShape.of, so the tint matches the model it draws.
            BlockState state = blockItem.getBlock().defaultBlockState();
            if (state.hasProperty(BlockStateProperties.LIT)) {
                state = state.setValue(BlockStateProperties.LIT, true);
            }
            source = biomeTinted(buffers, state, level, placement.center().blockPos());
        }
        pose.pushPose();
        pose.scale(scale, scale, scale);
        shape.draw(stack, pose, source, packedLight, level, seed);
        pose.popPose();
    }

    /**
     * Whether the engine draws this item as a flat icon: the same {@link ItemModelShape} criterion the
     * draw path uses ({@code block == null} and a shortest axis under a fifth of the longest), so a
     * BlockItem that stands as its block (grass, a flower pot) is never face-aligned. Null level,
     * empty stack and custom renderers ({@code !castsShadow()}) are not flat.
     */
    public static boolean isFlat(ItemStack stack, @Nullable ClientLevel level) {
        if (level == null || stack.isEmpty()) {
            return false;
        }
        ItemModelShape shape = ItemModelShape.of(stack, level);
        return shape.castsShadow() && shape.isFlat();
    }

    /**
     * The normalized measurement model's local quads, for coplanar culling of the ghost and the
     * measured placement. Walks the normalized draw with {@code geometry.unit()} on a foil-free
     * copy of the stack ({@link #withoutFoil}) and no placement
     * rotation or player scale, recording each quad transformed by the capture pose and shifted
     * {@code +0.5} per axis: the draw centers the model on the origin, while
     * {@code PlacementCoplanarCulling.registerQuad} expects the corner-based {@code [0,1]} space of a
     * raw quad ({@code Face} world transform {@code center + R·((pos − 0.5)·scale)·16}). Null geometry
     * yields an empty list; the quads carry no placement transform, which {@code registerQuad} applies.
     */
    public static List<BakedQuad> captureNormalizedQuads(ItemPlacement placement, ClientLevel level) {
        return ItemModelQuads.get(placement, level);
    }

    static List<BakedQuad> captureNormalizedQuadsUncached(ItemPlacement placement, ClientLevel level) {
        ItemGeometry geometry = placement.geometry();
        if (geometry == null) {
            return List.of();
        }
        QuadRecorder recorder = new QuadRecorder();
        // Foil is suppressed on the stack, not at the buffer: ItemRenderer's foil path wraps the
        // consumer in VertexMultiConsumer.Double, which never overrides putBulkData, so the
        // default decomposition into primitive vertices reaches the recorder's no-op primitives
        // and captures nothing. The glint discard stays so a glint request can neither pollute
        // the capture nor crash VertexMultiConsumer.create with duplicate delegates.
        drawNormalizedStack(placement, withoutFoil(placement.stack()), new PoseStack(),
                type -> PlacementRenderTypes.isGlint(type) ? DiscardVertexConsumer.INSTANCE : recorder,
                0, level, PlacementRenderPreparation.ITEM_MODEL_SEED, geometry.unit());
        return recorder.quads;
    }

    /**
     * A copy of the stack that never has the enchantment glint. {@code ItemStack.hasFoil} returns
     * {@code ENCHANTMENT_GLINT_OVERRIDE} before consulting {@code Item.isFoil}, so forcing it to
     * false also covers component-driven glint (enchanted/written book, nether star, end crystal)
     * and overrides like the lodestone compass, while keeping the components that select the
     * model: quad geometry is unchanged. The original stack is never mutated.
     */
    static ItemStack withoutFoil(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, false);
        return copy;
    }

    /**
     * One captured quad in the corner-based local space {@code registerQuad} consumes: positions
     * transformed by the pose and shifted {@code +0.5} per axis, normals by the pose's normal matrix
     * (a zero baked normal falls back to the face direction, as the draw pipeline does), renormalized
     * and repacked. Tint index, direction, sprite, shade and ambient occlusion are kept.
     */
    static BakedQuad transformQuadForCapture(BakedQuad quad, PoseStack.Pose pose) {
        int[] src = quad.getVertices();
        int[] out = src.clone();
        Matrix4f position = pose.pose();
        Matrix3f normal = pose.normal();
        Direction direction = quad.getDirection();
        Vec3i face = direction != null ? direction.getNormal() : null;
        Vector3f p = new Vector3f();
        Vector3f n = new Vector3f();
        for (int v = 0; v < 4; v++) {
            int base = v * IQuadTransformer.STRIDE;
            position.transformPosition(
                    Float.intBitsToFloat(src[base + IQuadTransformer.POSITION]),
                    Float.intBitsToFloat(src[base + IQuadTransformer.POSITION + 1]),
                    Float.intBitsToFloat(src[base + IQuadTransformer.POSITION + 2]),
                    p);
            out[base + IQuadTransformer.POSITION] = Float.floatToRawIntBits(p.x + 0.5F);
            out[base + IQuadTransformer.POSITION + 1] = Float.floatToRawIntBits(p.y + 0.5F);
            out[base + IQuadTransformer.POSITION + 2] = Float.floatToRawIntBits(p.z + 0.5F);
            int packed = src[base + IQuadTransformer.NORMAL];
            float nx = (byte) (packed & 0xFF) / 127.0F;
            float ny = (byte) ((packed >> 8) & 0xFF) / 127.0F;
            float nz = (byte) ((packed >> 16) & 0xFF) / 127.0F;
            if (nx == 0.0F && ny == 0.0F && nz == 0.0F && face != null) {
                nx = face.getX();
                ny = face.getY();
                nz = face.getZ();
            }
            normal.transform(nx, ny, nz, n);
            float length = n.length();
            if (length > 1.0E-8F) {
                n.mul(1.0F / length);
            }
            out[base + IQuadTransformer.NORMAL] = (Math.round(n.x * 127.0F) & 0xFF)
                    | ((Math.round(n.y * 127.0F) & 0xFF) << 8)
                    | ((Math.round(n.z * 127.0F) & 0xFF) << 16);
        }
        return new BakedQuad(out, quad.getTintIndex(), direction, quad.getSprite(), quad.isShade(),
                quad.hasAmbientOcclusion());
    }

    /**
     * Per-quad biome tint for the block draw branch. {@code ItemModelShape.draw} queries one
     * uniform {@code BlockColors} color with {@code level=null,pos=null,tintIndex=0}; this consumer
     * replaces it per quad at the placement's world position. Only the two block sheets the block
     * branch requests are tinted; all buffer routing stays with the caller.
     */
    private static MultiBufferSource biomeTinted(
            MultiBufferSource buffers, BlockState state, ClientLevel level, BlockPos pos) {
        return type -> {
            if (type == Sheets.cutoutBlockSheet() || type == Sheets.translucentCullBlockSheet()) {
                return new BiomeTintConsumer(buffers.getBuffer(type), state, level, pos);
            }
            return buffers.getBuffer(type);
        };
    }

    /** Replaces the draw's uniform color with the per-quad biome color at the placement position. */
    private static final class BiomeTintConsumer extends VertexConsumerWrapper {
        private final BlockState state;
        private final ClientLevel level;
        private final BlockPos pos;

        BiomeTintConsumer(VertexConsumer parent, BlockState state, ClientLevel level, BlockPos pos) {
            super(parent);
            this.state = state;
            this.level = level;
            this.pos = pos;
        }

        private int tint(BakedQuad quad) {
            return quad.isTinted()
                    ? Minecraft.getInstance().getBlockColors().getColor(state, level, pos, quad.getTintIndex())
                    : -1;
        }

        @Override
        public void putBulkData(
                PoseStack.Pose pose, BakedQuad quad, float red, float green, float blue, float alpha,
                int packedLight, int packedOverlay) {
            int color = tint(quad);
            parent.putBulkData(pose, quad, red(color), green(color), blue(color), alpha, packedLight, packedOverlay);
        }

        @Override
        public void putBulkData(
                PoseStack.Pose pose, BakedQuad quad, float red, float green, float blue, float alpha,
                int packedLight, int packedOverlay, boolean readExistingColor) {
            int color = tint(quad);
            parent.putBulkData(pose, quad, red(color), green(color), blue(color), alpha, packedLight, packedOverlay,
                    readExistingColor);
        }

        @Override
        public void putBulkData(
                PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green, float blue,
                float alpha, int[] lightmap, int packedOverlay, boolean readAlpha) {
            int color = tint(quad);
            parent.putBulkData(pose, quad, brightness, red(color), green(color), blue(color), alpha, lightmap,
                    packedOverlay, readAlpha);
        }

        private static float red(int color) {
            return color == -1 ? 1.0F : (color >> 16 & 0xFF) / 255.0F;
        }

        private static float green(int color) {
            return color == -1 ? 1.0F : (color >> 8 & 0xFF) / 255.0F;
        }

        private static float blue(int color) {
            return color == -1 ? 1.0F : (color & 0xFF) / 255.0F;
        }
    }

    /**
     * Records every quad the normalized draw emits, transformed into the local capture space. Both
     * renderer paths funnel through {@code putBulkData} (the block renderer's rgb overload and the
     * item renderer's {@code readExistingColor} overload, plus the array overload they delegate to),
     * so all three are covered; the primitive vertex methods are never reached.
     */
    private static final class QuadRecorder implements VertexConsumer {
        final List<BakedQuad> quads = new ArrayList<>();

        @Override
        public void putBulkData(
                PoseStack.Pose pose, BakedQuad quad, float red, float green, float blue, float alpha,
                int packedLight, int packedOverlay) {
            quads.add(transformQuadForCapture(quad, pose));
        }

        @Override
        public void putBulkData(
                PoseStack.Pose pose, BakedQuad quad, float red, float green, float blue, float alpha,
                int packedLight, int packedOverlay, boolean readExistingColor) {
            quads.add(transformQuadForCapture(quad, pose));
        }

        @Override
        public void putBulkData(
                PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green, float blue,
                float alpha, int[] lightmap, int packedOverlay, boolean readAlpha) {
            quads.add(transformQuadForCapture(quad, pose));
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
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }
    }
}

package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemNameBlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Minimal local item measurement/draw, derived from diegesis's {@code PlacedShape}.
 *
 * <p>Upstream: <a href="https://github.com/Pocky-l/diegesis">https://github.com/Pocky-l/diegesis</a>,
 * class {@code com.pockyl.diegesis.impl.client.scene.PlacedShape}, tag {@code v1.0.0-beta.25+1.21.1},
 * commit {@code 318d00c0dde44b2795fb257a8e3aff6658a9a73e}. MIT License, Copyright (c) 2026 Pocky;
 * full text bundled at {@code src/main/resources/META-INF/licenses/diegesis.txt}.
 *
 * <p>What an item placed freely looks like and how big it really is: a block item with a flat icon
 * stands there as its block, everything else is drawn as the game draws it in an item frame (FIXED).
 * The box is measured on the model so an item stands on its lowest point whichever way it is turned.
 * This derivation keeps only the measurement and the FIXED block/item draw; the item branch writes
 * straight into the caller's buffer. Hit-box fitting, physics, light/flame and the modelled (NONE)
 * pose are not part of this local engine.
 */
final class ItemModelShape {
    /** Integers per vertex in a baked quad (position, colour, uv, light, normal). */
    private static final int VERTEX_STRIDE = 8;
    private static final float THINNEST = 0.012F;
    /** A block's longest side counts for less than a sword's: it fills all of its box. */
    private static final float SOLID_SIZE = 0.8F;
    private static final Map<BakedModel, ItemModelShape> CACHE = new ConcurrentHashMap<>();
    /** Whether a block model draws any pixel. */
    private static final Map<BakedModel, Boolean> SHOWS = new ConcurrentHashMap<>();

    private final BakedModel model;
    private final BlockState block;
    private final boolean translucent;
    private final Vector3f center;
    private final Vector3f half;
    private final float unit;
    private final boolean custom;

    private ItemModelShape(BakedModel model, BlockState block, Box3 box) {
        this.model = model;
        this.block = block;
        this.translucent = block != null && ItemBlockRenderTypes.getChunkRenderType(block) == RenderType.translucent();
        this.center = new Vector3f(box.min).add(box.max).mul(0.5F);
        this.half = new Vector3f(box.max).sub(box.min).mul(0.5F).max(new Vector3f(THINNEST));
        float longest = Math.max(half.x, Math.max(half.y, half.z));
        boolean solid = Math.min(half.x, Math.min(half.y, half.z)) > longest * 0.6F;
        this.unit = (solid ? SOLID_SIZE : 1.0F) * 0.5F / longest;
        this.custom = model.isCustomRenderer();
    }

    /** Models are new after a resource reload. */
    static void clearCache() {
        CACHE.clear();
        SHOWS.clear();
    }

    /** Every item as an item frame shows it; a flat-icon block item stands as its block. */
    static ItemModelShape of(ItemStack stack, ClientLevel level) {
        BakedModel icon = Minecraft.getInstance().getItemRenderer().getModel(stack, level, null, 0);
        BlockState state = stack.getItem() instanceof BlockItem item ? item.getBlock().defaultBlockState() : null;
        if (state != null && state.hasProperty(BlockStateProperties.LIT)) {
            state = state.setValue(BlockStateProperties.LIT, true);
        }
        if (standsAsBlock(stack, icon, state)) {
            BakedModel model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
            BlockState shown = state;
            return CACHE.computeIfAbsent(model, key -> new ItemModelShape(key, shown, blockBox(key, shown)));
        }
        return CACHE.computeIfAbsent(icon, key -> new ItemModelShape(key, null, itemBox(key, ItemDisplayContext.FIXED)));
    }

    /** Seeds, string and the like are items of a block that looks like nothing the player holds; doors are half a door. */
    private static boolean standsAsBlock(ItemStack stack, BakedModel icon, BlockState state) {
        return state != null && !icon.isGui3d() && !(stack.getItem() instanceof ItemNameBlockItem) && state.getRenderShape() == RenderShape.MODEL
                && !state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && shows(Minecraft.getInstance().getBlockRenderer().getBlockModel(state), state);
    }

    /**
     * Whether a block model draws anything: some mods give a block a fully transparent model and draw it with a block entity
     * renderer (Vinery's wine bottles), and such an item is shown by its icon.
     */
    private static boolean shows(BakedModel model, BlockState state) {
        return SHOWS.computeIfAbsent(model, key -> {
            RandomSource random = RandomSource.create(42L);
            Set<TextureAtlasSprite> seen = new HashSet<>();
            for (Direction side : new Direction[] {null, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST}) {
                for (BakedQuad quad : key.getQuads(state, side, random)) {
                    if (seen.add(quad.getSprite()) && drawn(quad.getSprite())) {
                        return true;
                    }
                }
            }
            return false;
        });
    }

    /** Whether a sprite has a pixel that is not fully transparent. */
    private static boolean drawn(TextureAtlasSprite sprite) {
        SpriteContents contents = sprite.contents();
        for (int y = 0; y < contents.height(); y++) {
            for (int x = 0; x < contents.width(); x++) {
                if (!contents.isTransparent(0, x, y)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Box3 blockBox(BakedModel model, BlockState state) {
        Box3 box = new Box3();
        quads(model, state, false, box::add);
        return box.orElse(0.0F, 1.0F);
    }

    /** The transform of {@code context} (the item frame's) from the model into the space {@link #draw} starts from. */
    private static Matrix4f transformOf(BakedModel model, ItemDisplayContext context) {
        ItemTransform fixed = model.getTransforms().getTransform(context);
        return new Matrix4f().translate(fixed.translation)
                .rotateXYZ((float) Math.toRadians(fixed.rotation.x()), (float) Math.toRadians(fixed.rotation.y()), (float) Math.toRadians(fixed.rotation.z()))
                .scale(fixed.scale).translate(-0.5F, -0.5F, -0.5F);
    }

    /** The model's box after the transform of {@code context} (the item frame's), in the space {@link #draw} starts from. */
    private static Box3 itemBox(BakedModel model, ItemDisplayContext context) {
        Matrix4f transform = transformOf(model, context);
        Box3 model3 = new Box3();
        // A flat item's two big quads span the whole icon; the strips along its pixels' edges say what is really there.
        quads(model, null, !model.isGui3d(), model3::add);
        Box3 local = model3.orElse(0.0F, 1.0F);
        Box3 box = new Box3();
        for (int corner = 0; corner < 8; corner++) {
            Vector3f point = new Vector3f((corner & 1) == 0 ? local.min.x : local.max.x, (corner & 2) == 0 ? local.min.y : local.max.y,
                    (corner & 4) == 0 ? local.min.z : local.max.z);
            box.add(transform.transformPosition(point));
        }
        return box;
    }

    private static void quads(BakedModel model, BlockState state, boolean edgesOnly, Consumer<Vector3f> points) {
        RandomSource random = RandomSource.create(42L);
        Box3 edges = new Box3();
        Box3 all = new Box3();
        for (Direction side : new Direction[] {null, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST}) {
            for (BakedQuad quad : model.getQuads(state, side, random)) {
                int[] vertices = quad.getVertices();
                boolean big = quad.getDirection().getAxis() == Direction.Axis.Z;
                for (int i = 0; i + 2 < vertices.length; i += VERTEX_STRIDE) {
                    Vector3f point = new Vector3f(Float.intBitsToFloat(vertices[i]), Float.intBitsToFloat(vertices[i + 1]), Float.intBitsToFloat(vertices[i + 2]));
                    all.add(point);
                    if (!big) {
                        edges.add(point);
                    }
                }
            }
        }
        Box3 used = edgesOnly && !edges.isEmpty() ? edges : all;
        if (!used.isEmpty()) {
            points.accept(used.min);
            points.accept(used.max);
        }
    }

    BakedModel model() {
        return model;
    }

    boolean hasGeneratedSpriteSides() {
        return block == null && !custom && !model.isGui3d();
    }

    /** Only resolved vanilla baked item models are stable enough for a cross-section snapshot cache. */
    @Nullable
    BakedModel cacheableItemModel() {
        return block == null && !custom && model.getClass() == SimpleBakedModel.class ? model : null;
    }

    /** Whether the item can be flattened into a shadow: what an entity renderer draws is on textures of its own. */
    boolean castsShadow() {
        return !custom;
    }

    /** The factor from the model to pixels for an item of {@code size} pixels. */
    float modelScale(float size) {
        return size * unit;
    }

    /** Whether the item is an icon a pixel thin (bread, a carrot), not a thing with a body (a block, a 3D model). */
    boolean isFlat() {
        float longest = Math.max(half.x, Math.max(half.y, half.z));
        return block == null && Math.min(half.x, Math.min(half.y, half.z)) < longest * 0.2F;
    }

    /** Half the item's box in the model. */
    Vector3fc half() {
        return half;
    }

    /** Draws the item with its middle at the pose stack's origin; the stack is in model units. */
    void draw(ItemStack stack, PoseStack poseStack, MultiBufferSource buffers, int packedLight, ClientLevel level, int seed) {
        Minecraft minecraft = Minecraft.getInstance();
        poseStack.pushPose();
        poseStack.translate(-center.x, -center.y, -center.z);
        if (block != null) {
            VertexConsumer consumer = buffers.getBuffer(translucent ? Sheets.translucentCullBlockSheet() : Sheets.cutoutBlockSheet());
            int color = minecraft.getBlockColors().getColor(block, null, null, 0);
            float red = color == -1 ? 1.0F : (color >> 16 & 0xFF) / 255.0F;
            float green = color == -1 ? 1.0F : (color >> 8 & 0xFF) / 255.0F;
            float blue = color == -1 ? 1.0F : (color & 0xFF) / 255.0F;
            minecraft.getBlockRenderer().getModelRenderer().renderModel(poseStack.last(), consumer, block, model, red, green, blue, packedLight,
                    OverlayTexture.NO_OVERLAY);
        } else {
            minecraft.getItemRenderer().renderStatic(stack, ItemDisplayContext.FIXED, packedLight, OverlayTexture.NO_OVERLAY, poseStack,
                    buffers, level, seed);
        }
        poseStack.popPose();
    }

    /** A growing box. */
    private static final class Box3 {
        final Vector3f min = new Vector3f(Float.MAX_VALUE);
        final Vector3f max = new Vector3f(-Float.MAX_VALUE);

        void add(Vector3fc point) {
            min.min(point);
            max.max(point);
        }

        boolean isEmpty() {
            return min.x > max.x;
        }

        Box3 orElse(float low, float high) {
            if (isEmpty()) {
                add(new Vector3f(low));
                add(new Vector3f(high));
            }
            return this;
        }
    }
}

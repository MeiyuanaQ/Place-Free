package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementBlockEntities;
import com.youthxin.placefree.placement.PlacementEntityVisuals;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.BookModel;
import net.minecraft.client.model.ShulkerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.renderer.blockentity.BedRenderer;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.client.renderer.blockentity.EnchantTableRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.Material;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.TrappedChestBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.data.ModelData;

/** Immutable, atlas-remapped local geometry for the supported vanilla block-entity model families. */
public final class PlacementEntityModels {
    private static final int MODEL_CACHE_LIMIT = 256;
    private static final int CONTENT_CACHE_LIMIT = 1024;
    private static final Map<BlockPlacement, ContentSnapshot> CONTENT_KEYS = new IdentityHashMap<>();
    private static final Map<CacheKey, BakedModel> MODELS = new LinkedHashMap<>(16, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, BakedModel> eldest) {
            return size() > MODEL_CACHE_LIMIT;
        }
    };
    private static long generation;

    private PlacementEntityModels() {
    }

    /** Combines the ordinary block model with the entity family's local passes, on the main thread. */
    static BakedModel modelFor(BlockPlacement placement, BlockState state, BakedModel base) {
        return modelFor(placement, state, base, PlacementEntityModels::blockSprite, () -> bannerPatterns(placement));
    }

    /** Headless seam: sprite lookup and banner patterns resolve lazily through the injected functions. */
    static BakedModel modelFor(
            BlockPlacement placement,
            BlockState state,
            BakedModel base,
            Function<Material, TextureAtlasSprite> sprites,
            Supplier<BannerPatternLayers> patterns) {
        if (!PlacementEntityVisuals.supports(state)) {
            return base;
        }
        CacheKey key = new CacheKey(state, contentFor(placement), generation);
        BakedModel cached = MODELS.get(key);
        if (cached != null) {
            return cached;
        }
        EntityVisual visual = capture(state, sprites, patterns);
        if (visual.passes().isEmpty()) {
            return base;
        }
        BakedModel combined = new BakedModelWrapper<>(base) {
            @Override
            public List<BakedQuad> getQuads(
                    @Nullable BlockState queryState,
                    @Nullable net.minecraft.core.Direction side,
                    RandomSource random,
                    ModelData data,
                    @Nullable RenderType renderType) {
                boolean includeBase = renderType == null
                        || super.getRenderTypes(queryState, random, data).contains(renderType);
                List<BakedQuad> baseQuads = includeBase
                        ? super.getQuads(queryState, side, random, data, renderType)
                        : List.of();
                List<BakedQuad> combinedQuads = null;
                for (EntityPass pass : visual.passes()) {
                    if (renderType == null || pass.renderType() == renderType) {
                        if (combinedQuads == null) {
                            combinedQuads = new ArrayList<>(baseQuads);
                        }
                        combinedQuads.addAll(pass.quads());
                    }
                }
                return combinedQuads == null ? baseQuads : List.copyOf(combinedQuads);
            }

            @Override
            public ChunkRenderTypeSet getRenderTypes(BlockState queryState, RandomSource random, ModelData data) {
                Set<RenderType> types = new LinkedHashSet<>(super.getRenderTypes(queryState, random, data).asList());
                for (EntityPass pass : visual.passes()) {
                    types.add(pass.renderType());
                }
                return ChunkRenderTypeSet.of(types);
            }
        };
        MODELS.put(key, combined);
        return combined;
    }

    /** Resource reload and world exit invalidate atlas sprites, restored content and cached models. */
    public static void clearCache() {
        generation++;
        CONTENT_KEYS.clear();
        MODELS.clear();
    }

    private static ContentSnapshot contentFor(BlockPlacement placement) {
        if (CONTENT_KEYS.size() >= CONTENT_CACHE_LIMIT) {
            CONTENT_KEYS.clear();
        }
        return CONTENT_KEYS.computeIfAbsent(
                placement, key -> new ContentSnapshot(key.blockEntityData()));
    }

    private static EntityVisual capture(
            BlockState state,
            Function<Material, TextureAtlasSprite> sprites,
            Supplier<BannerPatternLayers> patterns) {
        if (state.getBlock() instanceof BedBlock bed) {
            return bed(state, bed, sprites);
        }
        if (state.getBlock() instanceof AbstractBannerBlock banner) {
            return banner(state, banner, sprites, patterns);
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.EnchantingTableBlock) {
            return enchantingBook(sprites);
        }
        if (state.getBlock() instanceof ShulkerBoxBlock shulkerBox) {
            return shulker(state, shulkerBox, sprites);
        }
        Material material = chestMaterial(state);
        if (material == null) {
            return EntityVisual.EMPTY;
        }
        PoseStack pose = new PoseStack();
        pose.translate(0.5F, 0.5F, 0.5F);
        pose.mulPose(Axis.YP.rotationDegrees(
                -state.getValue(net.minecraft.world.level.block.ChestBlock.FACING).toYRot()));
        pose.translate(-0.5F, -0.5F, -0.5F);
        ModelPart root = ChestRenderer.createSingleBodyLayer().bakeRoot();
        return EntityVisual.single(RenderType.cutout(), capture(root, pose, material, -1, sprites));
    }

    private static EntityVisual shulker(
            BlockState state, ShulkerBoxBlock shulkerBox, Function<Material, TextureAtlasSprite> sprites) {
        DyeColor color = shulkerBox.getColor();
        Material material = color == null
                ? Sheets.DEFAULT_SHULKER_TEXTURE_LOCATION
                : Sheets.SHULKER_TEXTURE_LOCATION.get(color.getId());
        PoseStack pose = new PoseStack();
        pose.translate(0.5F, 0.5F, 0.5F);
        pose.scale(0.9995F, 0.9995F, 0.9995F);
        pose.mulPose(state.getValue(ShulkerBoxBlock.FACING).getRotation());
        pose.scale(1.0F, -1.0F, -1.0F);
        pose.translate(0.0F, -1.0F, 0.0F);
        ModelPart root = ShulkerModel.createBodyLayer().bakeRoot();
        List<BakedQuad> quads = new ArrayList<>(12);
        quads.addAll(capture(root.getChild("base"), pose, material, -1, sprites));
        quads.addAll(capture(root.getChild("lid"), pose, material, -1, sprites));
        return EntityVisual.single(RenderType.cutout(), quads);
    }

    private static EntityVisual bed(BlockState state, BedBlock bed, Function<Material, TextureAtlasSprite> sprites) {
        ModelPart root = state.getValue(BedBlock.PART) == net.minecraft.world.level.block.state.properties.BedPart.HEAD
                ? BedRenderer.createHeadLayer().bakeRoot()
                : BedRenderer.createFootLayer().bakeRoot();
        PoseStack pose = new PoseStack();
        pose.translate(0.0F, 0.5625F, 0.0F);
        pose.mulPose(Axis.XP.rotationDegrees(90.0F));
        pose.translate(0.5F, 0.5F, 0.5F);
        pose.mulPose(Axis.ZP.rotationDegrees(180.0F + state.getValue(BedBlock.FACING).toYRot()));
        pose.translate(-0.5F, -0.5F, -0.5F);
        Material material = Sheets.BED_TEXTURES[bed.getColor().getId()];
        return EntityVisual.single(RenderType.cutout(), capture(root, pose, material, -1, sprites));
    }

    private static EntityVisual banner(
            BlockState state,
            AbstractBannerBlock banner,
            Function<Material, TextureAtlasSprite> sprites,
            Supplier<BannerPatternLayers> patterns) {
        PoseStack pose = new PoseStack();
        boolean standing = state.getBlock() instanceof BannerBlock;
        if (standing && state.hasProperty(BannerBlock.ROTATION)) {
            pose.translate(0.5F, 0.5F, 0.5F);
            pose.mulPose(Axis.YP.rotationDegrees(
                    -net.minecraft.world.level.block.state.properties.RotationSegment.convertToDegrees(
                            state.getValue(BannerBlock.ROTATION))));
        } else if (state.getBlock() instanceof WallBannerBlock && state.hasProperty(WallBannerBlock.FACING)) {
            pose.translate(0.5F, -0.16666667F, 0.5F);
            pose.mulPose(Axis.YP.rotationDegrees(-state.getValue(WallBannerBlock.FACING).toYRot()));
            pose.translate(0.0F, -0.3125F, -0.4375F);
        } else {
            return EntityVisual.EMPTY;
        }
        pose.scale(0.6666667F, -0.6666667F, -0.6666667F);
        ModelPart root = BannerRenderer.createBodyLayer().bakeRoot();
        ModelPart flag = root.getChild(BannerRenderer.FLAG);
        flag.y = -32.0F;
        ModelPart pole = root.getChild("pole");
        pole.visible = standing;
        List<BakedQuad> cutout = new ArrayList<>();
        cutout.addAll(capture(pole, pose, ModelBakery.BANNER_BASE, -1, sprites));
        cutout.addAll(capture(root.getChild("bar"), pose, ModelBakery.BANNER_BASE, -1, sprites));
        cutout.addAll(capture(flag, pose, ModelBakery.BANNER_BASE, -1, sprites));
        cutout.addAll(capture(flag, pose, Sheets.BANNER_BASE, banner.getColor().getTextureDiffuseColor(), sprites));
        List<BakedQuad> translucent = new ArrayList<>();
        List<BannerPatternLayers.Layer> layers = patterns.get().layers();
        // BannerRenderer.renderPatterns applies the same 16-layer bound to untrusted item data.
        for (int i = 0; i < Math.min(layers.size(), 16); i++) {
            BannerPatternLayers.Layer layer = layers.get(i);
            translucent.addAll(capture(
                    flag, pose, Sheets.getBannerMaterial(layer.pattern()),
                    layer.color().getTextureDiffuseColor(), sprites));
        }
        return EntityVisual.of(cutout, translucent);
    }

    private static BannerPatternLayers bannerPatterns(BlockPlacement placement) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || placement.blockEntityData() == null) {
            return BannerPatternLayers.EMPTY;
        }
        BlockEntity restored = PlacementBlockEntities.restore(placement, minecraft.level, BlockPos.ZERO);
        return restored instanceof BannerBlockEntity banner
                ? banner.getPatterns()
                : BannerPatternLayers.EMPTY;
    }

    private static EntityVisual enchantingBook(Function<Material, TextureAtlasSprite> sprites) {
        ModelPart root = BookModel.createBodyLayer().bakeRoot();
        float open = 1.25F;
        float pageX = net.minecraft.util.Mth.sin(open);
        root.getChild("left_lid").yRot = (float) Math.PI + open;
        root.getChild("right_lid").yRot = -open;
        root.getChild("left_pages").yRot = open;
        root.getChild("right_pages").yRot = -open;
        root.getChild("flip_page1").yRot = open - open * 2.0F * 0.1F;
        root.getChild("flip_page2").yRot = open - open * 2.0F * 0.9F;
        for (String part : List.of("left_pages", "right_pages", "flip_page1", "flip_page2")) {
            root.getChild(part).x = pageX;
        }
        PoseStack pose = new PoseStack();
        pose.translate(0.5F, 0.85F, 0.5F);
        pose.mulPose(Axis.ZP.rotationDegrees(80.0F));
        return EntityVisual.single(
                RenderType.cutout(), capture(root, pose, EnchantTableRenderer.BOOK_LOCATION, -1, sprites));
    }

    private static List<BakedQuad> capture(
            ModelPart part, PoseStack pose, Material material, int color,
            Function<Material, TextureAtlasSprite> sprites) {
        return PlacementEntityGeometry.capture(part, pose, sprites.apply(material), color);
    }

    private static TextureAtlasSprite blockSprite(Material material) {
        return Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(material.texture());
    }

    @Nullable
    private static Material chestMaterial(BlockState state) {
        if (state.getBlock() instanceof EnderChestBlock) {
            return Sheets.ENDER_CHEST_LOCATION;
        }
        if (state.getBlock() instanceof TrappedChestBlock) {
            return Sheets.CHEST_TRAP_LOCATION;
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock
                && state.hasProperty(net.minecraft.world.level.block.ChestBlock.FACING)) {
            return Sheets.CHEST_LOCATION;
        }
        return null;
    }

    private record CacheKey(BlockState state, ContentSnapshot content, long generation) {
    }

    private record EntityPass(RenderType renderType, List<BakedQuad> quads) {
        private EntityPass {
            quads = List.copyOf(quads);
        }
    }

    private record EntityVisual(List<EntityPass> passes) {
        private static final EntityVisual EMPTY = new EntityVisual(List.of());

        private static EntityVisual single(RenderType type, List<BakedQuad> quads) {
            return quads.isEmpty() ? EMPTY : new EntityVisual(List.of(new EntityPass(type, quads)));
        }

        private static EntityVisual of(List<BakedQuad> cutout, List<BakedQuad> translucent) {
            List<EntityPass> passes = new ArrayList<>(2);
            if (!cutout.isEmpty()) {
                passes.add(new EntityPass(RenderType.cutout(), cutout));
            }
            if (!translucent.isEmpty()) {
                passes.add(new EntityPass(RenderType.translucent(), translucent));
            }
            return passes.isEmpty() ? EMPTY : new EntityVisual(List.copyOf(passes));
        }
    }

    /** Identity-memoized immutable key; the deep NBT copy and hash happen once per placement record. */
    private static final class ContentSnapshot {
        @Nullable
        private final CompoundTag data;
        private final int hash;

        private ContentSnapshot(@Nullable CompoundTag data) {
            this.data = data;
            this.hash = Objects.hashCode(data);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ContentSnapshot snapshot && Objects.equals(data, snapshot.data);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}

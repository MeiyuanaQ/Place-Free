package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.NativeImage;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.blockentity.EnchantTableRenderer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.Material;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Deterministic headless regression for the five static entity model families and the model
 * cache. Real {@link NativeImage}-backed atlas sprites stand in for the block atlas through the
 * package-private resolver seam, so no Minecraft instance, level or texture atlas is touched.
 * Every test clears the model cache and closes its native sprite contents.
 */
class PlacementEntityModelsTest {
    private static final float DELTA = 1.0E-5F;

    private final Map<Material, TextureAtlasSprite> sprites = new HashMap<>();
    private final List<SpriteContents> openContents = new ArrayList<>();
    private BannerPatternLayers patterns = BannerPatternLayers.EMPTY;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @BeforeEach
    void clearCacheBefore() {
        PlacementEntityModels.clearCache();
    }

    @AfterEach
    void releaseResources() {
        PlacementEntityModels.clearCache();
        // SpriteContents.close() frees its original NativeImage; the sprite keeps no other memory.
        for (SpriteContents contents : openContents) {
            contents.close();
        }
        openContents.clear();
        sprites.clear();
    }

    @Test
    void chestFamiliesUseTheirOwnSingleChestMaterial() {
        record Family(BlockState state, Material material) {
        }
        List<Family> families = List.of(
                new Family(Blocks.CHEST.defaultBlockState(), Sheets.CHEST_LOCATION),
                new Family(Blocks.TRAPPED_CHEST.defaultBlockState(), Sheets.CHEST_TRAP_LOCATION),
                new Family(Blocks.ENDER_CHEST.defaultBlockState(), Sheets.ENDER_CHEST_LOCATION));
        for (Family family : families) {
            BakedModel model = modelFor(placement(family.state()), family.state(), baseModel(List.of()));
            List<BakedQuad> quads = quads(model, family.state(), RenderType.cutout());
            // bottom + lid + lock, six faces each.
            assertEquals(18, quads.size());
            for (BakedQuad quad : quads) {
                assertSame(resolve(family.material()), quad.getSprite());
            }
        }
        // No double-chest left/right or holiday variant is ever consulted.
        assertEquals(
                Set.of(Sheets.CHEST_LOCATION, Sheets.CHEST_TRAP_LOCATION, Sheets.ENDER_CHEST_LOCATION),
                sprites.keySet());
    }

    @Test
    void singleChestIgnoresDoubleTypeAndKeepsLidClosed() {
        BlockState single = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH);
        BlockState left = single.setValue(ChestBlock.TYPE, ChestType.LEFT);
        List<BakedQuad> singleQuads =
                quads(modelFor(placement(single), single, baseModel(List.of())), single, RenderType.cutout());
        List<BakedQuad> leftQuads =
                quads(modelFor(placement(left), left, baseModel(List.of())), left, RenderType.cutout());
        assertEquals(singleQuads.size(), leftQuads.size());
        for (int i = 0; i < singleQuads.size(); i++) {
            assertArrayEquals(singleQuads.get(i).getVertices(), leftQuads.get(i).getVertices());
            assertSame(singleQuads.get(i).getSprite(), leftQuads.get(i).getSprite());
        }
        // Closed lid: the highest vertex is the vanilla 14/16 lid top, never an opened lid.
        assertEquals(0.875F, maxAxis(singleQuads, 1), DELTA);
    }

    @Test
    void chestFacingRotatesTheLock() {
        BlockState south = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH);
        BlockState north = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
        List<BakedQuad> southQuads =
                quads(modelFor(placement(south), south, baseModel(List.of())), south, RenderType.cutout());
        List<BakedQuad> northQuads =
                quads(modelFor(placement(north), north, baseModel(List.of())), north, RenderType.cutout());
        // The lock sits on the facing side: z=1 for south, z=0 for north.
        assertTrue(hasVertex(southQuads, 0.4375F, 0.6875F, 1.0F));
        assertTrue(hasVertex(northQuads, 0.5625F, 0.6875F, 0.0F));
        assertFalse(hasAxisVertex(northQuads, 2, 1.0F));
        // The Y rotation keeps the closed lid top at 14/16 for both facings.
        assertEquals(0.875F, maxAxis(southQuads, 1), DELTA);
        assertEquals(0.875F, maxAxis(northQuads, 1), DELTA);
    }

    @Test
    void shulkerFamiliesBakeClosedBaseAndLidWithVanillaMaterials() {
        record Family(BlockState state, Material material) {
        }
        List<Family> families = new ArrayList<>();
        families.add(new Family(Blocks.SHULKER_BOX.defaultBlockState(), Sheets.DEFAULT_SHULKER_TEXTURE_LOCATION));
        for (DyeColor dye : DyeColor.values()) {
            families.add(new Family(
                    ShulkerBoxBlock.getBlockByColor(dye).defaultBlockState(),
                    Sheets.SHULKER_TEXTURE_LOCATION.get(dye.getId())));
        }
        for (Family family : families) {
            BlockState state = family.state();
            BakedModel model = modelFor(placement(state), state, baseModel(List.of()));
            List<BakedQuad> quads = quads(model, state, RenderType.cutout());
            // Closed base + lid, six faces each; the separate shulker head is never baked.
            assertEquals(12, quads.size());
            assertNull(findQuadWithUv(quads, 12.0F / 64.0F, 52.0F / 64.0F));
            for (BakedQuad quad : quads) {
                assertSame(resolve(family.material()), quad.getSprite());
            }
            // Vanilla's 0.9995 scale about the block center keeps the closed box within one cell.
            for (int axis = 0; axis < 3; axis++) {
                assertTrue(hasAxisVertex(quads, axis, 0.00025F));
                assertTrue(hasAxisVertex(quads, axis, 0.99975F));
            }
        }
        assertEquals(17, sprites.keySet().size());

        BlockState up = Blocks.SHULKER_BOX.defaultBlockState();
        BlockState north = up.setValue(ShulkerBoxBlock.FACING, Direction.NORTH);
        List<BakedQuad> upQuads =
                quads(modelFor(placement(up), up, baseModel(List.of())), up, RenderType.cutout());
        List<BakedQuad> northQuads =
                quads(modelFor(placement(north), north, baseModel(List.of())), north, RenderType.cutout());
        // The base DOWN face (first UV 32/64,28/64) follows the vanilla facing rotation.
        BakedQuad upBaseDown = findQuadWithUv(upQuads, 32.0F / 64.0F, 28.0F / 64.0F);
        BakedQuad northBaseDown = findQuadWithUv(northQuads, 32.0F / 64.0F, 28.0F / 64.0F);
        assertNotNull(upBaseDown);
        assertNotNull(northBaseDown);
        assertEquals(Direction.UP, upBaseDown.getDirection());
        assertEquals(Direction.NORTH, northBaseDown.getDirection());
    }

    @Test
    void bedHeadAndFootBakeDistinctLayers() {
        BlockState foot = Blocks.WHITE_BED.defaultBlockState();
        BlockState head = foot.setValue(BedBlock.PART, BedPart.HEAD);
        List<BakedQuad> footQuads =
                quads(modelFor(placement(foot), foot, baseModel(List.of())), foot, RenderType.cutout());
        List<BakedQuad> headQuads =
                quads(modelFor(placement(head), head, baseModel(List.of())), head, RenderType.cutout());
        // main + two legs, six faces each.
        assertEquals(18, footQuads.size());
        assertEquals(18, headQuads.size());
        // The main cube's DOWN face names the layer: HEAD texOffs(0,0), FOOT texOffs(0,22).
        assertNotNull(findQuadWithUv(footQuads, 22.0F / 64.0F, 22.0F / 64.0F));
        assertNotNull(findQuadWithUv(headQuads, 22.0F / 64.0F, 0.0F));
        assertNull(findQuadWithUv(footQuads, 22.0F / 64.0F, 0.0F));
        assertNull(findQuadWithUv(headQuads, 22.0F / 64.0F, 22.0F / 64.0F));
        boolean anyDifferent = false;
        for (int i = 0; i < footQuads.size(); i++) {
            anyDifferent |= !java.util.Arrays.equals(
                    footQuads.get(i).getVertices(), headQuads.get(i).getVertices());
        }
        assertTrue(anyDifferent);
    }

    @Test
    void bedColorSelectsTheDyedSheet() {
        BlockState red = Blocks.RED_BED.defaultBlockState();
        List<BakedQuad> redQuads =
                quads(modelFor(placement(red), red, baseModel(List.of())), red, RenderType.cutout());
        TextureAtlasSprite redSprite = resolve(Sheets.BED_TEXTURES[DyeColor.RED.getId()]);
        for (BakedQuad quad : redQuads) {
            assertSame(redSprite, quad.getSprite());
        }
        BlockState white = Blocks.WHITE_BED.defaultBlockState();
        List<BakedQuad> whiteQuads =
                quads(modelFor(placement(white), white, baseModel(List.of())), white, RenderType.cutout());
        TextureAtlasSprite whiteSprite = resolve(Sheets.BED_TEXTURES[DyeColor.WHITE.getId()]);
        for (BakedQuad quad : whiteQuads) {
            assertSame(whiteSprite, quad.getSprite());
        }
        assertNotSame(redSprite, whiteSprite);
    }

    @Test
    void atlasOffsetSpriteRemapsModelUvs() {
        // A 16x16 sprite at (16,32) of a 256x256 atlas: getU maps u to 0.0625 + 0.0625*u,
        // getV maps v to 0.125 + 0.0625*v.
        Map<Material, TextureAtlasSprite> offsetSprites = new HashMap<>();
        Function<Material, TextureAtlasSprite> resolver =
                material -> offsetSprites.computeIfAbsent(material, m -> newSprite(m, 256, 16, 32));
        BlockState state = Blocks.WHITE_BED.defaultBlockState();
        BakedModel model = PlacementEntityModels.modelFor(
                placement(state), state, baseModel(List.of()), resolver, () -> BannerPatternLayers.EMPTY);
        List<BakedQuad> quads = quads(model, state, RenderType.cutout());
        float remappedU = 0.0625F + 0.0625F * (22.0F / 64.0F);
        float remappedV = 0.125F + 0.0625F * (22.0F / 64.0F);
        BakedQuad mainDown = findQuadWithUv(quads, remappedU, remappedV);
        assertNotNull(mainDown);
        assertEquals(Direction.NORTH, mainDown.getDirection());
    }

    @Test
    void bedFacingRotatesTheBakedPart() {
        BlockState north = Blocks.WHITE_BED.defaultBlockState();
        BlockState east = north.setValue(BedBlock.FACING, Direction.EAST);
        List<BakedQuad> northQuads =
                quads(modelFor(placement(north), north, baseModel(List.of())), north, RenderType.cutout());
        List<BakedQuad> eastQuads =
                quads(modelFor(placement(east), east, baseModel(List.of())), east, RenderType.cutout());
        // The FOOT main cube's DOWN normal (0,-1,0) lands on the facing axis after the bed pose.
        BakedQuad northMain = findQuadWithUv(northQuads, 22.0F / 64.0F, 22.0F / 64.0F);
        BakedQuad eastMain = findQuadWithUv(eastQuads, 22.0F / 64.0F, 22.0F / 64.0F);
        assertNotNull(northMain);
        assertNotNull(eastMain);
        assertEquals(Direction.NORTH, northMain.getDirection());
        assertEquals(Direction.EAST, eastMain.getDirection());
        boolean anyDifferent = false;
        for (int i = 0; i < northQuads.size(); i++) {
            anyDifferent |= !java.util.Arrays.equals(
                    northQuads.get(i).getVertices(), eastQuads.get(i).getVertices());
        }
        assertTrue(anyDifferent);
    }

    @Test
    void standingBannerBakesPoleBarBaseColorAndAllPatterns() {
        Holder<BannerPattern> stripe = pattern(BannerPatterns.STRIPE_BOTTOM);
        Holder<BannerPattern> creeper = pattern(BannerPatterns.CREEPER);
        patterns = new BannerPatternLayers.Builder()
                .add(stripe, DyeColor.RED)
                .add(creeper, DyeColor.BLACK)
                .build();
        BlockState state = Blocks.WHITE_BANNER.defaultBlockState();
        BakedModel model = modelFor(placement(state), state, baseModel(List.of()));
        List<BakedQuad> cutout = quads(model, state, RenderType.cutout());
        List<BakedQuad> translucent = quads(model, state, RenderType.translucent());
        // pole + bar + uncolored flag + base-color flag, six faces each; two pattern layers.
        assertEquals(24, cutout.size());
        assertEquals(12, translucent.size());
        int bakeryBase = 0;
        int baseColor = 0;
        for (BakedQuad quad : cutout) {
            if (quad.getSprite() == resolve(ModelBakery.BANNER_BASE)) {
                bakeryBase++;
                assertEquals(-1, color(quad));
            } else if (quad.getSprite() == resolve(Sheets.BANNER_BASE)) {
                baseColor++;
                assertEquals(DyeColor.WHITE.getTextureDiffuseColor(), color(quad));
            }
        }
        assertEquals(18, bakeryBase);
        assertEquals(6, baseColor);
        assertPatternLayer(translucent, Sheets.getBannerMaterial(stripe), DyeColor.RED);
        assertPatternLayer(translucent, Sheets.getBannerMaterial(creeper), DyeColor.BLACK);
        // The standing pole is baked: its DOWN face UV is texOffs(44,0) on the 2x42x2 cube.
        assertNotNull(findQuadWithUv(cutout, 48.0F / 64.0F, 0.0F));
        // Both declared passes merge into the model's render types and the null-type query.
        ChunkRenderTypeSet types = model.getRenderTypes(state, RandomSource.create(), ModelData.EMPTY);
        assertTrue(types.contains(RenderType.cutout()));
        assertTrue(types.contains(RenderType.translucent()));
        assertEquals(36, quads(model, state, null).size());
    }

    @Test
    void standingBannerCapsPatternLayersAtVanillaLimit() {
        Holder<BannerPattern> stripe = pattern(BannerPatterns.STRIPE_BOTTOM);
        Holder<BannerPattern> seventeenth = pattern(BannerPatterns.CREEPER);
        BannerPatternLayers.Builder layers = new BannerPatternLayers.Builder();
        for (int i = 0; i < 16; i++) {
            layers.add(stripe, DyeColor.RED);
        }
        layers.add(seventeenth, DyeColor.BLACK);
        patterns = layers.build();
        BlockState state = Blocks.WHITE_BANNER.defaultBlockState();
        BakedModel model = modelFor(placement(state), state, baseModel(List.of()));
        List<BakedQuad> translucent = quads(model, state, RenderType.translucent());
        // Vanilla renders at most 16 layers; the seventeenth must add neither quads nor sprites.
        assertEquals(16 * 6, translucent.size());
        Material stripeMaterial = Sheets.getBannerMaterial(stripe);
        for (BakedQuad quad : translucent) {
            assertSame(resolve(stripeMaterial), quad.getSprite());
            assertEquals(DyeColor.RED.getTextureDiffuseColor(), color(quad));
        }
    }

    @Test
    void wallBannerHidesPoleAndHangsByFacing() {
        BlockState north = Blocks.WHITE_WALL_BANNER.defaultBlockState()
                .setValue(WallBannerBlock.FACING, Direction.NORTH);
        BlockState south = Blocks.WHITE_WALL_BANNER.defaultBlockState()
                .setValue(WallBannerBlock.FACING, Direction.SOUTH);
        BakedModel northModel = modelFor(placement(north), north, baseModel(List.of()));
        List<BakedQuad> northQuads = quads(northModel, north, RenderType.cutout());
        // bar + uncolored flag + base-color flag; the pole stays invisible on a wall.
        assertEquals(18, northQuads.size());
        assertNull(findQuadWithUv(northQuads, 48.0F / 64.0F, 0.0F));
        assertTrue(hasAxisVertex(northQuads, 2, 43.0F / 48.0F));
        List<BakedQuad> southQuads =
                quads(modelFor(placement(south), south, baseModel(List.of())), south, RenderType.cutout());
        assertTrue(hasAxisVertex(southQuads, 2, 5.0F / 48.0F));
        assertFalse(hasAxisVertex(southQuads, 2, 43.0F / 48.0F));
        // Without patterns there is no translucent pass at all.
        ChunkRenderTypeSet types = northModel.getRenderTypes(north, RandomSource.create(), ModelData.EMPTY);
        assertTrue(types.contains(RenderType.cutout()));
        assertFalse(types.contains(RenderType.translucent()));
        assertTrue(quads(northModel, north, RenderType.translucent()).isEmpty());
    }

    @Test
    void bannerRotationTurnsTheFlag() {
        BlockState zero = Blocks.WHITE_BANNER.defaultBlockState();
        BlockState half = zero.setValue(BannerBlock.ROTATION, 8);
        List<BakedQuad> zeroQuads =
                quads(modelFor(placement(zero), zero, baseModel(List.of())), zero, RenderType.cutout());
        List<BakedQuad> halfQuads =
                quads(modelFor(placement(half), half, baseModel(List.of())), half, RenderType.cutout());
        // The flag cloth hangs at z 7/12..13/24 for rotation 0 and mirrors to 5/12..11/24 at 180 degrees.
        assertTrue(hasAxisVertex(zeroQuads, 2, 7.0F / 12.0F));
        assertFalse(hasAxisVertex(zeroQuads, 2, 5.0F / 12.0F));
        assertTrue(hasAxisVertex(halfQuads, 2, 5.0F / 12.0F));
        assertFalse(hasAxisVertex(halfQuads, 2, 7.0F / 12.0F));
    }

    @Test
    void enchantingTableAppendsBookToBaseQuads() {
        BakedQuad first = markerQuad(0.25F);
        BakedQuad second = markerQuad(0.75F);
        BakedModel base = baseModel(List.of(first, second), RenderType.solid());
        BlockState state = Blocks.ENCHANTING_TABLE.defaultBlockState();
        BakedModel model = modelFor(placement(state), state, base);
        List<BakedQuad> all = quads(model, state, null);
        // Seven book cubes keep the base MODEL quads verbatim in front of the 42 book quads.
        assertEquals(44, all.size());
        assertSame(first, all.get(0));
        assertSame(second, all.get(1));
        for (int i = 2; i < all.size(); i++) {
            assertSame(resolve(EnchantTableRenderer.BOOK_LOCATION), all.get(i).getSprite());
        }
        assertEquals(List.of(first, second), quads(model, state, RenderType.solid()));
        List<BakedQuad> book = quads(model, state, RenderType.cutout());
        assertEquals(42, book.size());
        for (BakedQuad quad : book) {
            assertSame(resolve(EnchantTableRenderer.BOOK_LOCATION), quad.getSprite());
        }
        assertTrue(quads(model, state, RenderType.translucent()).isEmpty());
        ChunkRenderTypeSet types = model.getRenderTypes(state, RandomSource.create(), ModelData.EMPTY);
        assertTrue(types.contains(RenderType.solid()));
        assertTrue(types.contains(RenderType.cutout()));
        assertFalse(types.contains(RenderType.translucent()));
    }

    @Test
    void unsupportedStateReturnsBaseUnchanged() {
        BakedModel base = baseModel(List.of(markerQuad(0.5F)), RenderType.solid());
        BlockState state = Blocks.STONE.defaultBlockState();
        // The production entry point short-circuits before any sprite or level access.
        assertSame(base, PlacementEntityModels.modelFor(placement(state), state, base));
    }

    @Test
    void cacheHitsOnStateAndContentEquality() {
        BlockState state = Blocks.CHEST.defaultBlockState();
        CompoundTag data = new CompoundTag();
        data.putString("CustomName", "loot");
        BlockPlacement first = placement(state, data);
        BakedModel base = baseModel(List.of());
        BakedModel model = modelFor(first, state, base);
        assertSame(model, modelFor(first, state, base));
        // Content equality, not record identity, keys the cache.
        assertSame(model, modelFor(placement(state, data.copy()), state, base));
        assertNotSame(model, modelFor(placement(state, null), state, base));
        BlockState turned = state.setValue(ChestBlock.FACING, Direction.EAST);
        assertNotSame(model, modelFor(placement(turned), turned, base));
    }

    @Test
    void clearCacheInvalidatesModels() {
        BlockState state = Blocks.CHEST.defaultBlockState();
        BlockPlacement placement = placement(state);
        BakedModel base = baseModel(List.of());
        BakedModel before = modelFor(placement, state, base);
        PlacementEntityModels.clearCache();
        BakedModel after = modelFor(placement, state, base);
        assertNotSame(before, after);
        assertSame(after, modelFor(placement, state, base));
    }

    @Test
    void cacheEvictsLeastRecentlyUsedBeyondLimit() {
        List<BlockState> states = new ArrayList<>();
        for (DyeColor color : DyeColor.values()) {
            Block banner = BuiltInRegistries.BLOCK.get(
                    ResourceLocation.withDefaultNamespace(color.getName() + "_banner"));
            for (int rotation = 0; rotation < 16; rotation++) {
                states.add(banner.defaultBlockState().setValue(BannerBlock.ROTATION, rotation));
            }
        }
        states.add(Blocks.WHITE_WALL_BANNER.defaultBlockState());
        assertEquals(257, states.size());
        BakedModel first = null;
        BakedModel last = null;
        for (int i = 0; i < states.size(); i++) {
            BlockState state = states.get(i);
            BakedModel model = modelFor(placement(state), state, baseModel(List.of()));
            if (i == 0) {
                first = model;
            }
            last = model;
        }
        // The 257th entry evicted the first; the most recent one still hits.
        BlockState evicted = states.get(0);
        assertNotSame(first, modelFor(placement(evicted), evicted, baseModel(List.of())));
        BlockState recent = states.get(states.size() - 1);
        assertSame(last, modelFor(placement(recent), recent, baseModel(List.of())));
    }

    @Test
    void patternSupplierStaysLazyOutsideBanners() {
        AtomicInteger calls = new AtomicInteger();
        Supplier<BannerPatternLayers> counting = () -> {
            calls.incrementAndGet();
            return BannerPatternLayers.EMPTY;
        };
        BakedModel base = baseModel(List.of());
        for (BlockState state : List.of(
                Blocks.CHEST.defaultBlockState(),
                Blocks.WHITE_BED.defaultBlockState(),
                Blocks.ENCHANTING_TABLE.defaultBlockState())) {
            PlacementEntityModels.modelFor(placement(state), state, base, this::resolve, counting);
        }
        assertEquals(0, calls.get());
        BlockState banner = Blocks.WHITE_BANNER.defaultBlockState();
        PlacementEntityModels.modelFor(placement(banner), banner, base, this::resolve, counting);
        assertEquals(1, calls.get());
        // A cache hit never re-resolves the patterns.
        PlacementEntityModels.modelFor(placement(banner), banner, base, this::resolve, counting);
        assertEquals(1, calls.get());
    }

    private BakedModel modelFor(BlockPlacement placement, BlockState state, BakedModel base) {
        return PlacementEntityModels.modelFor(placement, state, base, this::resolve, () -> patterns);
    }

    private TextureAtlasSprite resolve(Material material) {
        return sprites.computeIfAbsent(material, m -> newSprite(m, 16, 0, 0));
    }

    /** A real 16x16 sprite; SpriteContents owns the NativeImage and closes it. */
    private TextureAtlasSprite newSprite(Material material, int atlasSize, int x, int y) {
        NativeImage image = new NativeImage(16, 16, true);
        SpriteContents contents =
                new SpriteContents(material.texture(), new FrameSize(16, 16), image, ResourceMetadata.EMPTY);
        openContents.add(contents);
        return new TextureAtlasSprite(TextureAtlas.LOCATION_BLOCKS, contents, atlasSize, atlasSize, x, y) {
        };
    }

    private static Holder<BannerPattern> pattern(ResourceKey<BannerPattern> key) {
        return Holder.direct(new BannerPattern(key.location(), "block.minecraft.banner." + key.location().getPath()));
    }

    private void assertPatternLayer(List<BakedQuad> quads, Material material, DyeColor dye) {
        int count = 0;
        for (BakedQuad quad : quads) {
            if (quad.getSprite() == resolve(material)) {
                count++;
                assertEquals(dye.getTextureDiffuseColor(), color(quad));
            }
        }
        assertEquals(6, count);
    }

    private static BlockPlacement placement(BlockState state) {
        return placement(state, null);
    }

    private static BlockPlacement placement(BlockState state, @Nullable CompoundTag data) {
        return new BlockPlacement(new PlacementPos(0, 64, 0), state, PlacementTransform.IDENTITY, false, data);
    }

    private static BakedModel baseModel(List<BakedQuad> quads, RenderType... types) {
        ChunkRenderTypeSet renderTypes = ChunkRenderTypeSet.of(types);
        return new BakedModel() {
            @Override
            public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random) {
                return quads;
            }

            @Override
            public boolean useAmbientOcclusion() {
                return true;
            }

            @Override
            public boolean isGui3d() {
                return true;
            }

            @Override
            public boolean usesBlockLight() {
                return true;
            }

            @Override
            public boolean isCustomRenderer() {
                return false;
            }

            @Override
            public TextureAtlasSprite getParticleIcon() {
                return null;
            }

            @Override
            public ItemOverrides getOverrides() {
                return ItemOverrides.EMPTY;
            }

            @Override
            public ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource random, ModelData data) {
                return renderTypes;
            }
        };
    }

    private static BakedQuad markerQuad(float x) {
        int[] vertices = new int[IQuadTransformer.STRIDE * 4];
        for (int v = 0; v < 4; v++) {
            int base = v * IQuadTransformer.STRIDE + IQuadTransformer.POSITION;
            vertices[base] = Float.floatToRawIntBits(x);
            vertices[base + 1] = Float.floatToRawIntBits(0.0F);
            vertices[base + 2] = Float.floatToRawIntBits(v);
        }
        return new BakedQuad(vertices, -1, Direction.UP, null, true, true);
    }

    private static List<BakedQuad> quads(BakedModel model, BlockState state, @Nullable RenderType type) {
        return model.getQuads(state, null, RandomSource.create(), ModelData.EMPTY, type);
    }

    private static float position(BakedQuad quad, int vertex, int axis) {
        return Float.intBitsToFloat(
                quad.getVertices()[vertex * IQuadTransformer.STRIDE + IQuadTransformer.POSITION + axis]);
    }

    private static float uv(BakedQuad quad, int vertex, int axis) {
        return Float.intBitsToFloat(
                quad.getVertices()[vertex * IQuadTransformer.STRIDE + IQuadTransformer.UV0 + axis]);
    }

    private static int color(BakedQuad quad) {
        return quad.getVertices()[IQuadTransformer.COLOR];
    }

    private static float maxAxis(List<BakedQuad> quads, int axis) {
        float max = Float.NEGATIVE_INFINITY;
        for (BakedQuad quad : quads) {
            for (int v = 0; v < 4; v++) {
                max = Math.max(max, position(quad, v, axis));
            }
        }
        return max;
    }

    private static boolean hasVertex(List<BakedQuad> quads, float x, float y, float z) {
        for (BakedQuad quad : quads) {
            for (int v = 0; v < 4; v++) {
                if (Math.abs(position(quad, v, 0) - x) < DELTA
                        && Math.abs(position(quad, v, 1) - y) < DELTA
                        && Math.abs(position(quad, v, 2) - z) < DELTA) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasAxisVertex(List<BakedQuad> quads, int axis, float value) {
        for (BakedQuad quad : quads) {
            for (int v = 0; v < 4; v++) {
                if (Math.abs(position(quad, v, axis) - value) < DELTA) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Matches the first vertex UV, which names a cube face's source texOffs corner. */
    @Nullable
    private static BakedQuad findQuadWithUv(List<BakedQuad> quads, float u, float v) {
        for (BakedQuad quad : quads) {
            if (Math.abs(uv(quad, 0, 0) - u) < DELTA && Math.abs(uv(quad, 0, 1) - v) < DELTA) {
                return quad;
            }
        }
        return null;
    }
}

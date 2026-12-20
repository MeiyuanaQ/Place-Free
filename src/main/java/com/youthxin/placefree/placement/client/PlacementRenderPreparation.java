package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.data.ModelData;

/** Main-thread model and placement snapshots shared by section baking and direct rendering. */
public interface PlacementRenderPreparation {
    int ITEM_MODEL_SEED = 42;

    /**
     * The block model a placement draws: a two-part block (LOWER door) appends the derived second
     * part's quads, translated by the part offset, so the chunk bake and the ghost preview share
     * one combined model. Single-part blocks keep the dispatcher's model.
     */
    static BakedModel modelFor(BlockPlacement block, BlockRenderDispatcher dispatcher) {
        BakedModel base = PlacementEntityModels.modelFor(
                block, block.state(), dispatcher.getBlockModel(block.state()));
        PlacementShape.SecondPart second = PlacementShape.secondPart(block.state());
        if (second == null) {
            return base;
        }
        BakedModel secondModel = PlacementEntityModels.modelFor(
                block, second.state(), dispatcher.getBlockModel(second.state()));
        return new BakedModelWrapper<>(base) {
            @Override
            public List<BakedQuad> getQuads(
                    @Nullable BlockState state, @Nullable Direction side, RandomSource random,
                    ModelData data, @Nullable RenderType renderType) {
                List<BakedQuad> quads = new ArrayList<>(super.getQuads(state, side, random, data, renderType));
                for (BakedQuad quad : secondModel.getQuads(second.state(), side, random, data, renderType)) {
                    quads.add(translatedQuad(quad, second.offset()));
                }
                return quads;
            }
        };
    }

    /**
     * One quad moved by a part offset: only the vertex positions change. Tint index, direction,
     * sprite, shade, ambient occlusion and every other vertex component (color, uv, lightmap,
     * normal) are carried over verbatim; the source quad is never mutated.
     */
    static BakedQuad translatedQuad(BakedQuad quad, Vec3 offset) {
        int[] src = quad.getVertices();
        int[] out = src.clone();
        float dx = (float) offset.x;
        float dy = (float) offset.y;
        float dz = (float) offset.z;
        for (int v = 0; v < 4; v++) {
            int base = v * IQuadTransformer.STRIDE;
            out[base + IQuadTransformer.POSITION] =
                    Float.floatToRawIntBits(Float.intBitsToFloat(src[base + IQuadTransformer.POSITION]) + dx);
            out[base + IQuadTransformer.POSITION + 1] =
                    Float.floatToRawIntBits(Float.intBitsToFloat(src[base + IQuadTransformer.POSITION + 1]) + dy);
            out[base + IQuadTransformer.POSITION + 2] =
                    Float.floatToRawIntBits(Float.intBitsToFloat(src[base + IQuadTransformer.POSITION + 2]) + dz);
        }
        return new BakedQuad(out, quad.getTintIndex(), quad.getDirection(), quad.getSprite(),
                quad.isShade(), quad.hasAmbientOcclusion());
    }

    /**
     * Every placement whose center lies in the section's coplanar halo (two blocks for 2x items),
     * in the stable total order (chunk, then insertion index) the chunk bake and the ghost preview
     * both agree on. Coplanar arbitration must span section boundaries: a face baked here can fight
     * a face whose center sits in a neighbouring section, so halo neighbours join as winners only.
     */
    static List<Placement> haloPlacements(Level level, SectionPos section) {
        record Entry(Placement placement, int chunkX, int chunkZ, int index) {
        }
        List<Entry> entries = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int chunkX = section.x() + dx;
                int chunkZ = section.z() + dz;
                LevelChunk neighbour = level.getChunkSource().getChunk(chunkX, chunkZ, false);
                if (neighbour == null) {
                    continue;
                }
                Optional<PlacementStorage> neighbourStorage = PlacementStorage.existing(neighbour);
                if (neighbourStorage.isEmpty()) {
                    continue;
                }
                List<Placement> snapshot = neighbourStorage.get().placements();
                for (int i = 0; i < snapshot.size(); i++) {
                    Placement placement = snapshot.get(i);
                    if (PlacementCoplanarCulling.inSectionHalo(placement.center(), section)) {
                        entries.add(new Entry(placement, chunkX, chunkZ, i));
                    }
                }
            }
        }
        entries.sort(Comparator.comparingInt(Entry::chunkX)
                .thenComparingInt(Entry::chunkZ)
                .thenComparingInt(Entry::index));
        return entries.stream().map(Entry::placement).toList();
    }

    /**
     * Resolves the item model and all its quads on the main thread; the returned snapshot is
     * immutable and safe for the chunk-build worker. Raw model quads keep the generated item
     * model's 1/16 extrusion. Custom-rendered (BEWLR) items use the dynamic renderer.
     */
    @Nullable
    static ItemVisuals captureItem(ItemPlacement placement, Level level) {
        Minecraft minecraft = Minecraft.getInstance();
        BakedModel model = minecraft.getItemRenderer().getModel(
                placement.stack(), level, minecraft.player, ITEM_MODEL_SEED);
        return captureItem(placement, model, level);
    }

    /** Builds the immutable quad snapshot from an already-resolved model. */
    @Nullable
    static ItemVisuals captureItem(ItemPlacement placement, BakedModel model, @Nullable Level level) {
        Minecraft minecraft = Minecraft.getInstance();
        ItemStack stack = placement.stack();
        if (model.isCustomRenderer()) {
            return null;
        }
        // BlockItem tints follow the world position like ItemModelEngine.drawNormalized: the
        // same default-state derivation (LIT forced on) queried through BlockColors. Other items
        // and a null level keep the legacy ItemColors default.
        BlockState tintState = null;
        BlockPos tintPos = null;
        if (level != null && stack.getItem() instanceof BlockItem blockItem) {
            tintState = blockItem.getBlock().defaultBlockState();
            if (tintState.hasProperty(BlockStateProperties.LIT)) {
                tintState = tintState.setValue(BlockStateProperties.LIT, true);
            }
            tintPos = placement.center().blockPos();
        }
        List<ItemPass> passes = new ArrayList<>();
        List<BakedQuad> registerOrder = new ArrayList<>();
        Map<Integer, Integer> tints = new HashMap<>();
        for (BakedModel pass : model.getRenderPasses(stack, true)) {
            for (RenderType renderType : pass.getRenderTypes(stack, true)) {
                RandomSource random = RandomSource.create(ITEM_MODEL_SEED);
                Map<Direction, List<BakedQuad>> sided = new EnumMap<>(Direction.class);
                List<BakedQuad> all = new ArrayList<>();
                for (Direction side : Direction.values()) {
                    random.setSeed(ITEM_MODEL_SEED);
                    List<BakedQuad> sideQuads =
                            List.copyOf(pass.getQuads(null, side, random, ModelData.EMPTY, renderType));
                    sided.put(side, sideQuads);
                    all.addAll(sideQuads);
                }
                random.setSeed(ITEM_MODEL_SEED);
                List<BakedQuad> general =
                        List.copyOf(pass.getQuads(null, null, random, ModelData.EMPTY, renderType));
                all.addAll(general);
                if (all.isEmpty()) {
                    continue;
                }
                for (BakedQuad quad : all) {
                    if (quad.isTinted()) {
                        int color = tintState != null
                                ? minecraft.getBlockColors().getColor(
                                        tintState, level, tintPos, quad.getTintIndex())
                                : minecraft.getItemColors().getColor(stack, quad.getTintIndex());
                        tints.putIfAbsent(quad.getTintIndex(), color);
                    }
                }
                registerOrder.addAll(all);
                passes.add(new ItemPass(chunkItemRenderType(renderType), Map.copyOf(sided), general));
            }
        }
        if (passes.isEmpty()) {
            return null;
        }
        return new ItemVisuals(model, List.copyOf(passes), List.copyOf(registerOrder), Map.copyOf(tints));
    }

    /**
     * Item models are baked for the NEW_ENTITY vertex format; chunk buffers only accept chunk
     * render types. Translucent item sheets keep their alpha in the translucent layer; every
     * other item pass is cutout in the chunk mesh.
     */
    private static RenderType chunkItemRenderType(RenderType itemType) {
        if (itemType == RenderType.translucent()
                || itemType == Sheets.translucentItemSheet()
                || itemType == Sheets.translucentCullBlockSheet()) {
            return RenderType.translucent();
        }
        return RenderType.cutout();
    }

    record ItemPass(
            RenderType renderType, Map<Direction, List<BakedQuad>> sided, List<BakedQuad> general) {
    }

    record ItemVisuals(
            BakedModel model,
            List<ItemPass> passes,
            List<BakedQuad> registerOrder,
            Map<Integer, Integer> tints) {
        int tint(int tintIndex) {
            return this.tints.getOrDefault(tintIndex, -1);
        }
    }
}

package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.registries.BaseMappedRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Outline data slice: the remembered/temporary invariants and the single-item normalization,
 * the storage partition (real views never see outlines) and the shared wire form (the
 * rememberOutline marker on every placement, outlines with their persistence kind and no session
 * owner), the off-field default remember (the marker no longer gates existence), one outline per
 * center, the render occupancy filter, the individual clear claim and the unsaved marking of an
 * outline removal.
 */
class PlacementOutlineTest {
    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() throws Exception {
        NeoForgeTestBootstrap.bootstrap();
        // NeoForge marks the vanilla sync registries in ModifyRegistriesEvent on the mod bus
        // (NeoForgeRegistriesSetup.modifyRegistries); without mod loading that event never fires
        // and ByteBufCodecs refuses ID syncing. Mark the item registry the same way.
        Method setSync = BaseMappedRegistry.class.getDeclaredMethod("setSync", boolean.class);
        setSync.setAccessible(true);
        setSync.invoke(BuiltInRegistries.ITEM, true);
        // NeoForge fills the global block-state ID map in the registry bake (GameData.onBake),
        // which never runs without mod loading; mirror that population so Block.getId/stateById
        // round-trip block placements headlessly.
        if (Block.BLOCK_STATE_REGISTRY.size() == 0) {
            for (Block block : BuiltInRegistries.BLOCK) {
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    Block.BLOCK_STATE_REGISTRY.add(state);
                }
            }
        }
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
    }

    /** A headless chunk holder: storage only constructs lists and marks the chunk unsaved. */
    private static ChunkAccess chunk() {
        // Every LevelChunkSection's biome palette defaults to Biomes.PLAINS, so the registry must
        // hold a plains holder even though the storage never touches biomes.
        MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        biomes.register(Biomes.PLAINS, plainsBiome(), RegistrationInfo.BUILT_IN);
        return new ProtoChunk(
                new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
    }

    private static Biome plainsBiome() {
        return new Biome.BiomeBuilder()
                .hasPrecipitation(true)
                .temperature(0.8F)
                .downfall(0.4F)
                .specialEffects(new BiomeSpecialEffects.Builder()
                        .fogColor(12638463)
                        .waterColor(4159204)
                        .waterFogColor(329011)
                        .skyColor(7907327)
                        .build())
                .mobSpawnSettings(new MobSpawnSettings.Builder().build())
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();
    }

    private static BlockPlacement block(PlacementPos center) {
        return new BlockPlacement(center, Blocks.STONE.defaultBlockState());
    }

    @Test
    void itemOutlineNormalizesCountToOneKeepingComponents() {
        ItemStack stack = new ItemStack(Items.STONE, 3);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Kept"));
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.5F);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        ItemPlacement original =
                new ItemPlacement(new PlacementPos(8, 64, 8), stack, transform, geometry);

        PlacementOutline outline = new PlacementOutline(original, true);

        ItemPlacement content = (ItemPlacement) outline.content();
        assertEquals(1, content.count());
        assertTrue(ItemStack.isSameItemSameComponents(stack, content.stack()));
        assertEquals(Component.literal("Kept"), content.stack().get(DataComponents.CUSTOM_NAME));
        assertEquals(original.center(), content.center());
        assertEquals(original.transform(), content.transform());
        assertEquals(original.geometry(), content.geometry());
        assertEquals(content.center(), outline.center());
        assertEquals(content.transform(), outline.transform());
        assertEquals(content.localBox(), outline.localBox());
    }

    @Test
    void singleItemOutlineKeepsItsContentInstance() {
        ItemPlacement single = new ItemPlacement(new PlacementPos(8, 64, 8), new ItemStack(Items.STONE));

        assertSame(single, new PlacementOutline(single, true).content());
    }

    @Test
    void outlinesStayOutOfRealViews() {
        BlockPlacement real = block(new PlacementPos(8, 64, 8));
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(real);
        storage.addOutline(new PlacementOutline(block(new PlacementPos(16, 64, 8)), true));
        storage.addOutline(new PlacementOutline(
                new ItemPlacement(new PlacementPos(24, 64, 8), new ItemStack(Items.STONE)), false));

        assertEquals(List.of(real), storage.placements());
        assertEquals(List.of(real), storage.blockSnapshot());
        List<Placement> visited = new ArrayList<>();
        storage.forEach(visited::add);
        assertEquals(List.of(real), visited);
        assertEquals(2, storage.outlines().size());
    }

    @Test
    void removeOutlineMarksUnsavedOnlyOnDelete() {
        ChunkAccess chunk = chunk();
        PlacementOutline outline = new PlacementOutline(block(new PlacementPos(8, 64, 8)), false);
        PlacementStorage storage = new PlacementStorage(chunk, List.of(), List.of(outline));

        assertFalse(chunk.isUnsaved());
        assertFalse(storage.removeOutline(new PlacementOutline(block(new PlacementPos(16, 64, 8)), false)));
        assertFalse(chunk.isUnsaved());
        assertTrue(storage.removeOutline(outline));
        assertTrue(chunk.isUnsaved());
    }

    @Test
    void outlineCodecRoundtripsRemembered() {
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        PlacementOutline blockOutline = new PlacementOutline(
                new BlockPlacement(new PlacementPos(16, 32, -8), Blocks.STONE.defaultBlockState(), transform),
                true);
        RegistryFriendlyByteBuf buffer = buffer();
        PlacementCodec.writeOutline(buffer, blockOutline);
        assertEquals(blockOutline, PlacementCodec.readOutline(buffer));
        assertEquals(0, buffer.readableBytes());

        // The wire is the content plus the remembered flag — no owner boolean or UUID follows.
        buffer = buffer();
        PlacementCodec.writeOutline(buffer, blockOutline);
        assertEquals(blockOutline.content(), PlacementCodec.read(buffer));
        assertTrue(buffer.readBoolean());
        assertEquals(0, buffer.readableBytes());

        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        PlacementOutline itemOutline = new PlacementOutline(
                new ItemPlacement(
                        new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 3), transform, geometry),
                true);
        buffer = buffer();
        PlacementCodec.writeOutline(buffer, itemOutline);
        assertEquals(itemOutline, PlacementCodec.readOutline(buffer));
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void outlineCodecRoundtripsTemporary() {
        // Item content normalizes to one item in the temporary kind too: the restore count comes
        // from the current slot at restore time, never from the removed stack.
        PlacementOutline outline = new PlacementOutline(
                new ItemPlacement(new PlacementPos(8, 64, 8), new ItemStack(Items.STONE, 3)), false);

        RegistryFriendlyByteBuf buffer = buffer();
        PlacementCodec.writeOutline(buffer, outline);
        PlacementOutline decoded = PlacementCodec.readOutline(buffer);

        assertEquals(outline, decoded);
        assertFalse(decoded.remembered());
        assertEquals(1, ((ItemPlacement) decoded.content()).count());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void placementCodecCarriesRememberOutline() {
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        BlockPlacement markedBlock = new BlockPlacement(
                new PlacementPos(16, 32, -8), Blocks.STONE.defaultBlockState(), transform, true);
        RegistryFriendlyByteBuf buffer = buffer();
        PlacementCodec.write(buffer, markedBlock);
        assertEquals(markedBlock, PlacementCodec.read(buffer));
        assertEquals(0, buffer.readableBytes());

        ItemPlacement markedItem = new ItemPlacement(
                new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 2), transform, null, true);
        buffer = buffer();
        PlacementCodec.write(buffer, markedItem);
        assertEquals(markedItem, PlacementCodec.read(buffer));
        assertEquals(0, buffer.readableBytes());

        BlockPlacement unmarked = block(new PlacementPos(8, 64, 8));
        buffer = buffer();
        PlacementCodec.write(buffer, unmarked);
        Placement decoded = PlacementCodec.read(buffer);
        assertEquals(unmarked, decoded);
        assertFalse(decoded.rememberOutline());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void offFieldOutlineRememberedPlacementIsPersistent() {
        BlockPlacement remembered = new BlockPlacement(
                new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);

        PlacementOutline outline = PlacementService.offFieldOutline(remembered);

        assertTrue(outline.remembered());
        assertEquals(remembered, outline.content());
    }

    @Test
    void offFieldOutlineIgnoresTheMarkerAndAlwaysRemembers() {
        BlockPlacement unmarked = block(new PlacementPos(8, 64, 8));
        assertFalse(unmarked.rememberOutline());

        PlacementOutline outline = PlacementService.offFieldOutline(unmarked);

        assertTrue(outline.remembered(), "default remember: existence no longer has a switch");
        assertEquals(unmarked, outline.content());

        ItemPlacement unmarkedItem =
                new ItemPlacement(new PlacementPos(8, 64, 8), new ItemStack(Items.STONE, 3));
        PlacementOutline itemOutline = PlacementService.offFieldOutline(unmarkedItem);
        assertTrue(itemOutline.remembered());
        assertEquals(1, ((ItemPlacement) itemOutline.content()).count());
    }

    @Test
    void addOutlineKeepsOnlyTheLatestRecordPerCenter() {
        PlacementPos center = new PlacementPos(8, 64, 8);
        PlacementOutline elsewhere = new PlacementOutline(block(new PlacementPos(16, 64, 8)), true);
        PlacementOutline latest = new PlacementOutline(
                new BlockPlacement(center, Blocks.DIRT.defaultBlockState()), true);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.addOutline(new PlacementOutline(block(center), true));
        storage.addOutline(elsewhere);
        storage.addOutline(latest);

        assertEquals(List.of(elsewhere, latest), storage.outlines(),
                "the newest removal replaces the older record at the same anchor");
        assertEquals(latest, storage.outlineAt(center).orElseThrow());
    }

    @Test
    void outlineAtFindsOnlyTheExactAnchor() {
        PlacementPos center = new PlacementPos(8, 64, 8);
        PlacementOutline outline = new PlacementOutline(block(center), true);
        PlacementStorage storage = new PlacementStorage(chunk(), List.of(), List.of(outline));

        assertEquals(outline, storage.outlineAt(center).orElseThrow());
        assertTrue(storage.outlineAt(new PlacementPos(9, 64, 8)).isEmpty());
        assertTrue(storage.outlineAt(new PlacementPos(8, 65, 8)).isEmpty());
        assertTrue(storage.outlineAt(new PlacementPos(8, 64, 9)).isEmpty());
        assertTrue(new PlacementStorage(chunk()).outlineAt(center).isEmpty());
    }

    @Test
    void renderableOutlinesSkipCentersOccupiedByRealPlacements() {
        PlacementPos occupied = new PlacementPos(8, 64, 8);
        PlacementPos free = new PlacementPos(16, 64, 8);
        PlacementOutline hidden = new PlacementOutline(block(occupied), true);
        PlacementOutline shown = new PlacementOutline(block(free), true);
        PlacementOutline temporary = new PlacementOutline(block(new PlacementPos(24, 64, 8)), false);
        PlacementStorage storage =
                new PlacementStorage(chunk(), List.of(), List.of(hidden, shown, temporary));
        List<PlacementOutline> drawn = new ArrayList<>();

        storage.forEachRenderableOutline(drawn::add);
        assertEquals(List.of(hidden, shown, temporary), drawn, "an empty cell draws every outline kind");

        storage.add(block(occupied));
        drawn.clear();
        storage.forEachRenderableOutline(drawn::add);
        assertEquals(List.of(shown, temporary), drawn, "the co-located real placement hides its outline");

        storage.add(block(new PlacementPos(32, 64, 8)));
        drawn.clear();
        storage.forEachRenderableOutline(drawn::add);
        assertEquals(List.of(shown, temporary), drawn, "another cell's placement hides nothing");

        storage.add(block(free));
        drawn.clear();
        storage.forEachRenderableOutline(drawn::add);
        assertEquals(List.of(temporary), drawn);
    }

    @Test
    void clearRequestCodecRoundtripsTheCenter() {
        PlacementOutlineClearRequestPayload payload =
                new PlacementOutlineClearRequestPayload(new PlacementPos(-123456, 2048, 987654));

        RegistryFriendlyByteBuf buffer = buffer();
        PlacementOutlineClearRequestPayload.STREAM_CODEC.encode(buffer, payload);
        assertEquals(payload, PlacementOutlineClearRequestPayload.STREAM_CODEC.decode(buffer));
        assertEquals(0, buffer.readableBytes());
        assertEquals("placefree:clear_outline", PlacementOutlineClearRequestPayload.TYPE.id().toString());
    }
}

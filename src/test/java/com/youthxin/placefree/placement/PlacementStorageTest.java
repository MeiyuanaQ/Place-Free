package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.List;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Atomic record sync slice: replace swaps one exact stored record in place (the index and
 * insertion order survive, only success marks the chunk unsaved, item records match by value
 * rather than stack identity). Client upsert ({@code addOrReplace}) is idempotent only for an
 * equal full record; distinct records sharing one center coexist instead of overwriting.
 */
class PlacementStorageTest {
    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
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

    @Test
    void replaceKeepsIndexAndMarksUnsaved() {
        ChunkAccess chunk = chunk();
        BlockPlacement first = new BlockPlacement(new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState());
        BlockPlacement middle = new BlockPlacement(new PlacementPos(16, 64, 8), Blocks.STONE.defaultBlockState());
        BlockPlacement last = new BlockPlacement(new PlacementPos(24, 64, 8), Blocks.STONE.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk, List.of(first, middle, last), List.of());
        BlockPlacement replacement = middle.withState(Blocks.DIRT.defaultBlockState());

        assertFalse(chunk.isUnsaved());
        assertTrue(storage.replace(middle, replacement));

        assertEquals(List.of(first, replacement, last), storage.placements());
        assertTrue(chunk.isUnsaved());
    }

    @Test
    void replaceRequiresTheExactStoredRecord() {
        ChunkAccess chunk = chunk();
        BlockPlacement stored = new BlockPlacement(new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk, List.of(stored), List.of());
        // Same center but a different state or transform is not the stored record.
        BlockPlacement otherState = stored.withState(Blocks.DIRT.defaultBlockState());
        BlockPlacement rotated = new BlockPlacement(
                stored.center(),
                stored.state(),
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.0F));

        assertFalse(storage.replace(otherState, stored.withState(Blocks.OAK_PLANKS.defaultBlockState())));
        assertFalse(storage.replace(rotated, otherState));
        assertEquals(List.of(stored), storage.placements());
        assertFalse(chunk.isUnsaved());

        ChunkAccess emptyChunk = chunk();
        PlacementStorage empty = new PlacementStorage(emptyChunk);
        assertFalse(empty.replace(stored, otherState));
        assertEquals(List.of(), empty.placements());
        assertFalse(emptyChunk.isUnsaved());
    }

    @Test
    void replaceMatchesItemRecordsByValueNotStackIdentity() {
        ChunkAccess chunk = chunk();
        PlacementPos center = new PlacementPos(8, 64, 8);
        ItemPlacement stored = new ItemPlacement(center, new ItemStack(Items.STONE, 3));
        PlacementStorage storage = new PlacementStorage(chunk, List.of(stored), List.of());
        // A freshly constructed stack is a different instance; placement equality is by value,
        // and a differing count is still a different record.
        ItemPlacement decoded = new ItemPlacement(center, new ItemStack(Items.STONE, 3));
        ItemPlacement restocked = new ItemPlacement(center, new ItemStack(Items.STONE, 5));

        assertFalse(storage.replace(new ItemPlacement(center, new ItemStack(Items.STONE, 2)), restocked));
        assertFalse(chunk.isUnsaved());
        assertTrue(storage.replace(decoded, restocked));

        assertEquals(List.of(restocked), storage.placements());
        assertTrue(chunk.isUnsaved());
    }

    @Test
    void addOrReplaceEqualRecordIsIdempotentInPlace() {
        ChunkAccess chunk = chunk();
        PlacementPos center = new PlacementPos(8, 64, 8);
        BlockPlacement first = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        BlockPlacement other = new BlockPlacement(new PlacementPos(16, 64, 8), Blocks.STONE.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk, List.of(first, other), List.of());

        // A distinct instance equal by value (not by center) is a no-op on list content/order.
        BlockPlacement equalCopy = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        storage.addOrReplace(equalCopy);
        assertEquals(List.of(first, other), storage.placements());

        // Item records compare by value even when the ItemStack instance is fresh.
        ItemPlacement item = new ItemPlacement(center, new ItemStack(Items.STONE, 3));
        PlacementStorage itemStorage = new PlacementStorage(chunk, List.of(item, other), List.of());
        itemStorage.addOrReplace(new ItemPlacement(center, new ItemStack(Items.STONE, 3)));
        assertEquals(List.of(item, other), itemStorage.placements());
    }

    @Test
    void addOrReplaceEqualRecordLeavesSameCenterPeersUntouched() {
        ChunkAccess chunk = chunk();
        PlacementPos center = new PlacementPos(8, 64, 8);
        BlockPlacement block = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        ItemPlacement apples3 = new ItemPlacement(center, new ItemStack(Items.STONE, 3));
        ItemPlacement apples5 = new ItemPlacement(center, new ItemStack(Items.STONE, 5));
        PlacementStorage storage = new PlacementStorage(chunk, List.of(block, apples3, apples5), List.of());

        // Matching the middle/last equal record must not overwrite an earlier same-center peer.
        storage.addOrReplace(new ItemPlacement(center, new ItemStack(Items.STONE, 5)));
        assertEquals(List.of(block, apples3, apples5), storage.placements());
        storage.addOrReplace(new ItemPlacement(center, new ItemStack(Items.STONE, 3)));
        assertEquals(List.of(block, apples3, apples5), storage.placements());
        storage.addOrReplace(new BlockPlacement(center, Blocks.STONE.defaultBlockState()));
        assertEquals(List.of(block, apples3, apples5), storage.placements());
    }

    @Test
    void addOrReplaceCoexistsDifferentRecordsAtSameCenter() {
        ChunkAccess chunk = chunk();
        PlacementPos center = new PlacementPos(8, 64, 8);
        BlockPlacement stone = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        BlockPlacement elsewhere = new BlockPlacement(new PlacementPos(16, 64, 8), Blocks.STONE.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk, List.of(stone, elsewhere), List.of());

        // Same center, different record kind or content: appends instead of overwriting.
        ItemPlacement itemForm = new ItemPlacement(center, new ItemStack(Items.STONE));
        storage.addOrReplace(itemForm);
        BlockPlacement dirt = new BlockPlacement(center, Blocks.DIRT.defaultBlockState());
        storage.addOrReplace(dirt);
        ItemPlacement largerStack = new ItemPlacement(center, new ItemStack(Items.STONE, 4));
        storage.addOrReplace(largerStack);
        BlockPlacement newCenter = new BlockPlacement(
                new PlacementPos(24, 64, 8), Blocks.STONE.defaultBlockState());
        storage.addOrReplace(newCenter);

        assertEquals(
                List.of(stone, elsewhere, itemForm, dirt, largerStack, newCenter),
                storage.placements());
        assertTrue(chunk.isUnsaved());
    }
}

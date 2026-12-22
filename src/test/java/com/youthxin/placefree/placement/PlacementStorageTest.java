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
 * rather than stack identity), and the client upsert updates the record at an existing center
 * in place while a new center appends — repeated placed packets never stack duplicates.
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
    void addOrReplaceUpdatesTheExistingCenterInPlace() {
        ChunkAccess chunk = chunk();
        PlacementPos center = new PlacementPos(8, 64, 8);
        BlockPlacement first = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        BlockPlacement other = new BlockPlacement(new PlacementPos(16, 64, 8), Blocks.STONE.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk, List.of(first, other), List.of());
        BlockPlacement updated = first.withState(Blocks.DIRT.defaultBlockState());

        storage.addOrReplace(updated);
        assertEquals(List.of(updated, other), storage.placements());

        // The upsert key is the center alone: a different record kind at the same center still
        // updates in place instead of appending.
        ItemPlacement itemForm = new ItemPlacement(center, new ItemStack(Items.STONE));
        storage.addOrReplace(itemForm);
        assertEquals(List.of(itemForm, other), storage.placements());
        assertTrue(chunk.isUnsaved());
    }

    @Test
    void addOrReplaceAppendsOnlyNewCenters() {
        ChunkAccess chunk = chunk();
        BlockPlacement existing = new BlockPlacement(new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk, List.of(existing), List.of());
        BlockPlacement added = new BlockPlacement(new PlacementPos(16, 64, 8), Blocks.STONE.defaultBlockState());

        storage.addOrReplace(added);
        // A repeated packet for the same center replaces in place; it never stacks a duplicate.
        storage.addOrReplace(added.withState(Blocks.DIRT.defaultBlockState()));

        assertEquals(
                List.of(existing, added.withState(Blocks.DIRT.defaultBlockState())), storage.placements());
        assertTrue(chunk.isUnsaved());
    }
}

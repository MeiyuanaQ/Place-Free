package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementPlacedPayload;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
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

class ClientPlacementHandlerTest {
    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    private static ChunkAccess chunk() {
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
    void replacementSwapsOnlyOriginalAndLeavesSameCenterPeers() {
        PlacementPos center = new PlacementPos(8, 64, 8);
        BlockPlacement original = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        BlockPlacement peer = new BlockPlacement(center, Blocks.DIRT.defaultBlockState());
        BlockPlacement otherCenter = new BlockPlacement(
                new PlacementPos(24, 64, 8), Blocks.GRAVEL.defaultBlockState());
        BlockPlacement replacement = new BlockPlacement(center, Blocks.OAK_PLANKS.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(original);
        storage.add(peer);
        storage.add(otherCenter);

        assertTrue(ClientPlacementHandler.applyPlaced(
                storage, new PlacementPlacedPayload(replacement, original)));

        assertEquals(java.util.List.of(replacement, peer, otherCenter), storage.placements());
    }

    @Test
    void normalAdditionsCoexistAtSameCenterAndRepeatIdempotently() {
        PlacementPos center = new PlacementPos(8, 64, 8);
        BlockPlacement first = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        BlockPlacement second = new BlockPlacement(center, Blocks.DIRT.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk());

        assertTrue(ClientPlacementHandler.applyPlaced(storage, new PlacementPlacedPayload(first)));
        assertTrue(ClientPlacementHandler.applyPlaced(storage, new PlacementPlacedPayload(second)));
        assertTrue(ClientPlacementHandler.applyPlaced(storage, new PlacementPlacedPayload(first)));

        assertEquals(java.util.List.of(first, second), storage.placements());
    }

    @Test
    void repeatedReplacementSyncIsIdempotentAndMissingOriginalIsNoOp() {
        PlacementPos center = new PlacementPos(8, 64, 8);
        BlockPlacement original = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        BlockPlacement peer = new BlockPlacement(center, Blocks.DIRT.defaultBlockState());
        BlockPlacement replacement = new BlockPlacement(center, Blocks.OAK_PLANKS.defaultBlockState());
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(original);
        storage.add(peer);
        PlacementPlacedPayload payload = new PlacementPlacedPayload(replacement, original);

        assertTrue(ClientPlacementHandler.applyPlaced(storage, payload));
        assertFalse(ClientPlacementHandler.applyPlaced(storage, payload));

        assertEquals(java.util.List.of(replacement, peer), storage.placements());
    }
}

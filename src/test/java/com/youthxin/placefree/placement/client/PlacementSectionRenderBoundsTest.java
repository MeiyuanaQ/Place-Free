package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.SectionPos;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PlacementSectionRenderBoundsTest {
    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @AfterEach
    void clearCache() {
        PlacementSectionRenderBounds.view(null, 0L, new AABB(0, 0, 0, 1, 1, 1), null, true);
    }

    @Test
    void visibleBlockGeometrySurvivesCenterSectionCulling() {
        assertVisibleAfterExpand(0, crossingBlock(0));
    }

    @Test
    void sameBlockCaseRepeatsOneSectionHigher() {
        assertVisibleAfterExpand(16, crossingBlock(16));
    }

    @Test
    void visibleItemGeometrySurvivesCenterSectionCulling() {
        int baseY = 0;
        PlacementPos center = new PlacementPos(32, (baseY + 16) * 64 - 4, 32);
        ItemPlacement item = new ItemPlacement(
                center, new ItemStack(Items.APPLE), PlacementTransform.ITEM_DEFAULT);
        assertVisibleAfterExpand(baseY, item);
    }

    @Test
    void visibleBlockGeometrySurvivesNegativeSectionCulling() {
        assertVisibleAfterExpand(-16, crossingBlock(-16));
    }

    @Test
    void rotatedScaledItemContributesItsExactWorldBounds() {
        SectionPos section = SectionPos.of(0, 0, 0);
        AABB original = sectionBounds(section);
        ItemPlacement item = new ItemPlacement(
                new PlacementPos(0, 0, 0),
                new ItemStack(Items.APPLE),
                new PlacementTransform(new PlacementRotation(45.0F, 30.0F, 60.0F), 2.0F),
                new ItemGeometry(new Vec3(0.5, 0.25, 0.125), 1.0F / 16.0F));
        AABB expectedItem = PlacementShape.of(item).bounds();

        AABB expanded = view(original, section, storage(item));

        assertEquals(expectedItem.minX, expanded.minX);
        assertEquals(expectedItem.minY, expanded.minY);
        assertEquals(expectedItem.minZ, expanded.minZ);
        assertEquals(original.maxX, expanded.maxX);
        assertEquals(original.maxY, expanded.maxY);
        assertEquals(original.maxZ, expanded.maxZ);
    }

    @Test
    void containedPlacementReusesEachCallersOriginalBounds() {
        SectionPos section = SectionPos.of(0, 0, 0);
        Object level = new Object();
        BlockPlacement contained = new BlockPlacement(
                new PlacementPos(8 * 64, 8 * 64, 8 * 64), Blocks.STONE.defaultBlockState());
        PlacementStorage storage = storage(contained);
        AABB first = sectionBounds(section);
        AABB second = sectionBounds(section);

        assertSame(first, PlacementSectionRenderBounds.view(
                level, section.asLong(), first, storage, true));
        assertSame(second, PlacementSectionRenderBounds.view(
                level, section.asLong(), second, storage, true));
    }

    @Test
    void placementOwnedByAnotherSectionDoesNotExpandThisSection() {
        SectionPos section = SectionPos.of(0, 0, 0);
        AABB original = sectionBounds(section);
        Placement foreign = crossingBlock(16);
        assertSame(original, view(original, section, storage(foreign)));
    }

    @Test
    void cachedExpansionSurvivesMissingStorageUntilInvalidated() {
        Object level = new Object();
        SectionPos section = SectionPos.of(0, 0, 0);
        long key = section.asLong();
        AABB original = sectionBounds(section);
        AABB expanded = PlacementSectionRenderBounds.view(
                level, key, original, storage(crossingBlock(0)), true);

        assertNotSame(original, expanded);
        assertSame(expanded, PlacementSectionRenderBounds.view(
                level, key, sectionBounds(section), null, true));

        PlacementSectionRenderBounds.invalidate(level, key);
        AABB afterInvalidation = sectionBounds(section);
        assertSame(afterInvalidation, PlacementSectionRenderBounds.view(
                level, key, afterInvalidation, null, true));
    }

    @Test
    void layerInvalidationReturnsOldAndNewSectionsAndEvictsBoth() {
        Object level = new Object();
        PlacementStorage previous = storage(crossingBlock(0));
        PlacementStorage replacement = storage(crossingBlock(16));
        SectionPos oldSection = SectionPos.of(0, 0, 0);
        SectionPos newSection = SectionPos.of(0, 1, 0);
        AABB oldExpanded = PlacementSectionRenderBounds.view(
                level, oldSection.asLong(), sectionBounds(oldSection), previous, true);
        AABB newExpanded = PlacementSectionRenderBounds.view(
                level, newSection.asLong(), sectionBounds(newSection), replacement, true);

        Set<SectionPos> invalidated = PlacementSectionRenderBounds.invalidateLayer(
                level, previous, replacement);

        assertEquals(Set.of(oldSection, newSection), invalidated);
        AABB oldOriginal = sectionBounds(oldSection);
        AABB newOriginal = sectionBounds(newSection);
        assertNotSame(oldOriginal, oldExpanded);
        assertNotSame(newOriginal, newExpanded);
        assertSame(oldOriginal, PlacementSectionRenderBounds.view(
                level, oldSection.asLong(), oldOriginal, null, true));
        assertSame(newOriginal, PlacementSectionRenderBounds.view(
                level, newSection.asLong(), newOriginal, null, true));
    }

    @Test
    void mainThreadLevelSwitchClearsPreviousLevelAndStaleInvalidationIsIgnored() {
        Object previousLevel = new Object();
        Object currentLevel = new Object();
        SectionPos section = SectionPos.of(0, 0, 0);
        long key = section.asLong();
        PlacementStorage storage = storage(crossingBlock(0));
        PlacementSectionRenderBounds.view(
                previousLevel, key, sectionBounds(section), storage, true);
        AABB currentExpanded = PlacementSectionRenderBounds.view(
                currentLevel, key, sectionBounds(section), storage, true);

        PlacementSectionRenderBounds.invalidate(previousLevel, key);
        assertSame(currentExpanded, PlacementSectionRenderBounds.view(
                currentLevel, key, sectionBounds(section), null, true));

        AABB previousOriginal = sectionBounds(section);
        assertSame(previousOriginal, PlacementSectionRenderBounds.view(
                previousLevel, key, previousOriginal, null, true));
    }

    @Test
    void workerReadsCurrentLevelHitButNeverPublishesMiss() {
        Object level = new Object();
        SectionPos cachedSection = SectionPos.of(0, 0, 0);
        AABB cached = PlacementSectionRenderBounds.view(
                level, cachedSection.asLong(), sectionBounds(cachedSection),
                storage(crossingBlock(0)), true);

        AABB workerHit = CompletableFuture.supplyAsync(() -> PlacementSectionRenderBounds.view(
                level, cachedSection.asLong(), sectionBounds(cachedSection), null, false)).join();
        assertSame(cached, workerHit);

        SectionPos missedSection = SectionPos.of(0, 1, 0);
        AABB workerOriginal = sectionBounds(missedSection);
        AABB workerMiss = CompletableFuture.supplyAsync(() -> PlacementSectionRenderBounds.view(
                level, missedSection.asLong(), workerOriginal,
                storage(crossingBlock(16)), false)).join();
        assertNotSame(workerOriginal, workerMiss);

        AABB mainOriginal = sectionBounds(missedSection);
        assertSame(mainOriginal, PlacementSectionRenderBounds.view(
                level, missedSection.asLong(), mainOriginal, null, true));
    }

    @Test
    void workerDoesNotReadAnotherLevelsCachedBounds() {
        Object cachedLevel = new Object();
        Object workerLevel = new Object();
        SectionPos section = SectionPos.of(0, 0, 0);
        PlacementSectionRenderBounds.view(
                cachedLevel, section.asLong(), sectionBounds(section),
                storage(crossingBlock(0)), true);
        AABB workerOriginal = sectionBounds(section);

        AABB workerBounds = CompletableFuture.supplyAsync(() -> PlacementSectionRenderBounds.view(
                workerLevel, section.asLong(), workerOriginal, null, false)).join();

        assertSame(workerOriginal, workerBounds);
    }

    private static AABB view(AABB original, SectionPos section, PlacementStorage storage) {
        return PlacementSectionRenderBounds.view(
                new Object(), section.asLong(), original, storage, true);
    }

    private static BlockPlacement crossingBlock(int sectionBaseY) {
        return new BlockPlacement(
                new PlacementPos(32, (sectionBaseY + 15) * 64 + 48, 32),
                Blocks.STONE.defaultBlockState());
    }

    private static PlacementStorage storage(Placement... placements) {
        PlacementStorage storage = new PlacementStorage(chunk());
        for (Placement placement : placements) {
            storage.add(placement);
        }
        return storage;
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

    private static void assertVisibleAfterExpand(int sectionBaseY, Placement placement) {
        SectionPos section = placement.center().sectionPos();
        AABB original = sectionBounds(section);
        AABB model = PlacementShape.of(placement).bounds();
        Frustum frustum = new Frustum(
                new Matrix4f(),
                new Matrix4f().ortho(
                        -2.0F, 2.0F,
                        sectionBaseY + 16.125F, sectionBaseY + 40.0F,
                        -2.0F, 2.0F));
        frustum.prepare(0.0, 0.0, 0.0);

        assertTrue(frustum.isVisible(model), "the protruding model must intersect the view");
        assertFalse(frustum.isVisible(original), "the fixture must isolate the original culling defect");
        AABB expanded = view(original, section, storage(placement));
        assertTrue(frustum.isVisible(expanded), "the expanded section must retain visible geometry");
    }

    private static AABB sectionBounds(SectionPos section) {
        return new AABB(
                section.minBlockX(), section.minBlockY(), section.minBlockZ(),
                section.minBlockX() + 16, section.minBlockY() + 16, section.minBlockZ() + 16);
    }
}

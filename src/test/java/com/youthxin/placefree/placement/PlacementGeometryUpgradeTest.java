package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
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
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Headless trust boundary of the idempotent geometry upgrade: stored content fields win,
 * CAS identity is the full original record, only valid current-revision geometry upgrades,
 * reach and permission gates reject outside/forge claims, and stale CAS writes nothing.
 */
class PlacementGeometryUpgradeTest {
    private static final PlacementPos CENTER = new PlacementPos(192, 1028, -288);

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    private static ItemGeometry legacyGeometry() {
        return new ItemGeometry(new Vec3(0.3, 0.3, 0.1), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION - 1);
    }

    private static ItemGeometry currentGeometry() {
        return new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
    }

    private static ItemPlacement storedItem() {
        return new ItemPlacement(
                CENTER,
                new ItemStack(Items.APPLE, 3),
                new PlacementTransform(new PlacementRotation(10.0F, 20.0F, 30.0F), 1.25F),
                legacyGeometry(),
                true);
    }

    private static ChunkAccess chunk() {
        MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        biomes.register(Biomes.PLAINS, new Biome.BiomeBuilder()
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
                .build(), RegistrationInfo.BUILT_IN);
        return new ProtoChunk(
                new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes, null);
    }

    @Test
    void rebuildKeepsStoredFieldsAndOnlyReplacesGeometry() {
        ItemPlacement stored = storedItem();
        ItemGeometry replacementGeometry = currentGeometry();
        ItemPlacement upgraded = PlacementService.upgradedGeometryRecord(
                stored, new PlacementGeometryUpgradePayload(stored, replacementGeometry)).orElseThrow();

        assertEquals(stored.center(), upgraded.center());
        assertEquals(stored.count(), upgraded.count());
        assertTrue(ItemStack.isSameItemSameComponents(stored.stack(), upgraded.stack()));
        assertEquals(stored.transform(), upgraded.transform());
        assertEquals(stored.rememberOutline(), upgraded.rememberOutline());
        assertEquals(replacementGeometry, upgraded.geometry());
        assertEquals(ItemGeometry.CURRENT_REVISION, upgraded.geometry().revision());
    }

    @Test
    void forgedOriginalFieldsFailFullRecordIdentity() {
        ItemPlacement stored = storedItem();
        PlacementGeometryUpgradePayload base = new PlacementGeometryUpgradePayload(stored, currentGeometry());

        List<Placement> forgedOriginals = List.of(
                new ItemPlacement(CENTER, new ItemStack(Items.DIAMOND, 3), stored.transform(), stored.geometry(), true),
                new ItemPlacement(CENTER, new ItemStack(Items.APPLE, 1), stored.transform(), stored.geometry(), true),
                new ItemPlacement(stored.center(), stored.stack(), PlacementTransform.IDENTITY, stored.geometry(), true),
                new ItemPlacement(CENTER, stored.stack(), stored.transform(), stored.geometry(), false),
                new ItemPlacement(new PlacementPos(CENTER.x() + 1, CENTER.y(), CENTER.z()),
                        stored.stack(), stored.transform(), stored.geometry(), true),
                new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState()));

        for (Placement forged : forgedOriginals) {
            PlacementGeometryUpgradePayload forgedPayload =
                    new PlacementGeometryUpgradePayload(forged, base.geometry());
            assertTrue(PlacementService.upgradedGeometryRecord(stored, forgedPayload).isEmpty(),
                    "forged original must not pass CAS: " + forged);
        }
    }

    @Test
    void nonItemStoredRecordIsRejected() {
        BlockPlacement storedBlock = new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState());
        assertTrue(PlacementService.upgradedGeometryRecord(
                storedBlock, new PlacementGeometryUpgradePayload(storedBlock, currentGeometry())).isEmpty());
    }

    @Test
    void nullInvalidAndWrongRevisionGeometryAreRejected() {
        ItemPlacement stored = storedItem();
        List<ItemGeometry> rejected = Arrays.asList(
                null,
                new ItemGeometry(new Vec3(0.0, 0.25, 0.25), 1.0F).withRevision(ItemGeometry.CURRENT_REVISION),
                new ItemGeometry(new Vec3(Double.NaN, 0.25, 0.25), 1.0F).withRevision(ItemGeometry.CURRENT_REVISION),
                new ItemGeometry(new Vec3(0.25, 0.25, 0.25), 0.0F).withRevision(ItemGeometry.CURRENT_REVISION),
                currentGeometry().withRevision(ItemGeometry.CURRENT_REVISION - 1));

        for (ItemGeometry geometry : rejected) {
            assertTrue(PlacementService.upgradedGeometryRecord(
                    stored, new PlacementGeometryUpgradePayload(stored, geometry)).isEmpty(),
                    "geometry must be rejected: " + geometry);
        }
    }

    @Test
    void nullStoredGeometryUpgradesToCurrent() {
        ItemPlacement stored = new ItemPlacement(
                CENTER, new ItemStack(Items.APPLE, 3), PlacementTransform.IDENTITY, null, true);
        ItemGeometry replacement = currentGeometry();
        ItemPlacement upgraded = PlacementService.upgradedGeometryRecord(
                stored, new PlacementGeometryUpgradePayload(stored, replacement)).orElseThrow();

        assertEquals(replacement, upgraded.geometry());
        assertEquals(stored.center(), upgraded.center());
        assertEquals(stored.transform(), upgraded.transform());
        assertTrue(upgraded.rememberOutline());

        List<ItemPlacement> forgedFromNull = List.of(
                new ItemPlacement(CENTER, new ItemStack(Items.DIAMOND, 3), stored.transform(), null, true),
                new ItemPlacement(CENTER, new ItemStack(Items.APPLE, 1), stored.transform(), null, true),
                new ItemPlacement(stored.center(), stored.stack(), new PlacementTransform(
                        new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F), null, true),
                new ItemPlacement(stored.center(), stored.stack(), stored.transform(), null, false));
        for (ItemPlacement forged : forgedFromNull) {
            assertTrue(PlacementService.upgradedGeometryRecord(
                    stored, new PlacementGeometryUpgradePayload(forged, replacement)).isEmpty(),
                    "null stored geometry never relaxes full-record CAS forgery checks");
        }
    }

    @Test
    void monotonicGateRejectsRepeatedAndRacingABUpgradesEvenWithMatchingCurrentOriginal() {
        ItemPlacement legacy = storedItem();
        ItemGeometry geometryA = new ItemGeometry(new Vec3(0.22, 0.24, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        ItemGeometry geometryB = new ItemGeometry(new Vec3(0.31, 0.21, 0.07), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);

        PlacementGeometryUpgradePayload payloadA = new PlacementGeometryUpgradePayload(legacy, geometryA);
        ItemPlacement upgradedA = PlacementService.upgradedGeometryRecord(legacy, payloadA).orElseThrow();

        assertTrue(PlacementService.upgradedGeometryRecord(upgradedA, payloadA).isEmpty(),
                "an exact replay against the already-CURRENT record is rejected");

        ItemPlacement forgedCurrentOriginal = new ItemPlacement(
                upgradedA.center(), upgradedA.stack(), upgradedA.transform(), upgradedA.geometry(),
                upgradedA.rememberOutline());
        assertTrue(PlacementService.upgradedGeometryRecord(forgedCurrentOriginal,
                        new PlacementGeometryUpgradePayload(forgedCurrentOriginal, geometryB)).isEmpty(),
                "a CURRENT record cannot be rewritten by another CURRENT snapshot even with exact original");

        ChunkAccess chunk = chunk();
        PlacementStorage storage = new PlacementStorage(chunk, List.of(legacy), List.of());
        ItemPlacement upgradedBFromLegacy = PlacementService.upgradedGeometryRecord(
                legacy, new PlacementGeometryUpgradePayload(legacy, geometryB)).orElseThrow();
        assertTrue(storage.replace(legacy, upgradedA), "first upgrade A wins the legacy CAS");
        assertTrue(PlacementService.upgradedGeometryRecord(upgradedA,
                        new PlacementGeometryUpgradePayload(upgradedA, geometryB)).isEmpty(),
                "B's snapshot must be rejected once A made stored CURRENT");

        Optional<Placement> bCommit = PlacementCommit.upgradeGeometry(
                null, storage, legacy, upgradedBFromLegacy);
        assertTrue(bCommit.isEmpty(), "B's stale commit loses to A and writes nothing");
        assertEquals(List.of(upgradedA), storage.placements(),
                "stored geometry stays A and never A-B flip-flops");
    }

    @Test
    void upgradeGeometryPolicyMatchesPermissionAndReach() {
        assertTrue(PlacementService.canUpgradeGeometry(
                GameType.SURVIVAL, Vec3.atLowerCornerOf(CENTER.blockPos()), 4.5, CENTER));
        assertFalse(PlacementService.canUpgradeGeometry(
                GameType.ADVENTURE, Vec3.atLowerCornerOf(CENTER.blockPos()), 4.5, CENTER));
        assertFalse(PlacementService.canUpgradeGeometry(
                GameType.SPECTATOR, Vec3.atLowerCornerOf(CENTER.blockPos()), 4.5, CENTER));
        Vec3 eye = new Vec3(CENTER.blockX(), CENTER.blockY(), CENTER.blockZ());
        assertTrue(PlacementService.canUpgradeGeometry(GameType.CREATIVE, eye, 4.5, CENTER));
        assertFalse(PlacementService.canUpgradeGeometry(GameType.CREATIVE, eye.add(10.0, 0.0, 0.0), 4.5, CENTER));
    }

    @Test
    void repeatedAndStaleCasNeverWriteOrBroadcast() {
        ChunkAccess chunk = chunk();
        ItemPlacement stored = storedItem();
        PlacementGeometryUpgradePayload payload =
                new PlacementGeometryUpgradePayload(stored, currentGeometry());
        ItemPlacement replacement = PlacementService.upgradedGeometryRecord(stored, payload).orElseThrow();
        PlacementStorage storage = new PlacementStorage(chunk, List.of(stored), List.of());

        assertTrue(storage.replace(stored, replacement));
        assertTrue(chunk.isUnsaved());
        assertEquals(List.of(replacement), storage.placements());

        assertTrue(PlacementService.upgradedGeometryRecord(replacement, payload).isEmpty(),
                "a replayed payload no longer matches the upgraded record");
        assertFalse(storage.replace(stored, replacement), "repeated CAS fails");

        PlacementStorage staleStorage = new PlacementStorage(chunk, List.of(replacement), List.of());
        Optional<Placement> second = PlacementCommit.upgradeGeometry(
                null, staleStorage, stored, replacement);
        assertTrue(second.isEmpty(), "stale commit fails before touching level/broadcast");
        assertEquals(List.of(replacement), staleStorage.placements());
    }
}

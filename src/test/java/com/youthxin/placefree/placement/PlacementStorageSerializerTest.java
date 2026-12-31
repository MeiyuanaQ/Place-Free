package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.List;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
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
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Issues 08/12 transform tag codec: non-identity rotation/scale roundtrip through the chunk-NBT
 * tags; identity omits its tags so pre-08 saves stay byte-identical, and absent tags read as
 * identity (rotation 0, scale 1). Legacy mount tags are ignored: the stored center loads as a
 * plain static placement and the next save drops the mount data. Outline slice: the
 * rememberOutline marker roundtrips only when set, remembered outlines persist with the shared
 * content shape, and temporary outlines never reach disk. Position migration (spec 3.3):
 * unversioned legacy 1/16 centers read x4 for real records and remembered outlines alike,
 * version-2 entries read unchanged, and save/reload never migrates a center twice.
 */
class PlacementStorageSerializerTest {
    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /** A headless chunk holder: the serializer only constructs the storage and marks it unsaved. */
    private static ChunkAccess chunk() {
        // Every LevelChunkSection's biome palette defaults to Biomes.PLAINS, so the registry must
        // hold a plains holder even though the serializer never touches biomes.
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
    void nonIdentityTransformsRoundtripThroughTags() {
        PlacementTransform half = new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.5F);
        CompoundTag compound = new CompoundTag();
        PlacementStorageSerializer.writeTransform(compound, half);
        assertEquals(half, PlacementStorageSerializer.readTransform(compound));

        PlacementTransform threeQuarters =
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        compound = new CompoundTag();
        PlacementStorageSerializer.writeTransform(compound, threeQuarters);
        assertEquals(threeQuarters, PlacementStorageSerializer.readTransform(compound));
    }

    @Test
    void identityTransformWritesNoTags() {
        CompoundTag compound = new CompoundTag();

        PlacementStorageSerializer.writeTransform(compound, PlacementTransform.IDENTITY);

        assertFalse(compound.contains("rotationX", Tag.TAG_FLOAT));
        assertFalse(compound.contains("rotationY", Tag.TAG_FLOAT));
        assertFalse(compound.contains("rotationZ", Tag.TAG_FLOAT));
        assertFalse(compound.contains("scale", Tag.TAG_FLOAT));
    }

    @Test
    void emptyCompoundReadsAsIdentity() {
        assertEquals(PlacementTransform.IDENTITY, PlacementStorageSerializer.readTransform(new CompoundTag()));
    }

    @Test
    void scaleOnlyCompoundKeepsIdentityRotation() {
        CompoundTag compound = new CompoundTag();
        compound.putFloat("scale", 0.5F);

        PlacementTransform transform = PlacementStorageSerializer.readTransform(compound);

        assertEquals(PlacementRotation.IDENTITY, transform.rotation());
        assertEquals(0.5F, transform.scale());
    }

    @Test
    void rotationOnlyCompoundReadsScaleOne() {
        // Pre-08 compatibility: rotation tags without a scale tag default to scale 1.
        CompoundTag compound = new CompoundTag();
        compound.putFloat("rotationX", 15.0F);
        compound.putFloat("rotationY", 30.0F);
        compound.putFloat("rotationZ", 45.0F);

        PlacementTransform transform = PlacementStorageSerializer.readTransform(compound);

        assertEquals(new PlacementRotation(15.0F, 30.0F, 45.0F), transform.rotation());
        assertEquals(1.0F, transform.scale());
    }

    @Test
    void legacyMountSaveLoadsAsStaticPlacementAtTheStoredCenter() {
        // The old writer's item entry: center + stack + transform + geometry + a mount compound.
        // The stored center deliberately disagrees with the mount's support point: the read path
        // must keep the stored center, never re-derive anything from the mount tag.
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.5F);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        CompoundTag legacy = new CompoundTag();
        legacy.putInt("x", 40);
        legacy.putInt("y", 64);
        legacy.putInt("z", -24);
        legacy.put("item", new ItemStack(Items.STONE, 3).save(registries));
        PlacementStorageSerializer.writeTransform(legacy, transform);
        PlacementStorageSerializer.writeGeometry(legacy, geometry);
        CompoundTag mount = new CompoundTag();
        mount.putString("mode", "FIXED");
        mount.putFloat("px", 0.125F);
        mount.putFloat("py", -0.25F);
        mount.putFloat("pz", 0.0625F);
        mount.putInt("bx", -3);
        mount.putInt("by", 64);
        mount.putInt("bz", 7);
        mount.putFloat("lx", 0.25F);
        mount.putFloat("ly", 0.5F);
        mount.putFloat("lz", 0.75F);
        legacy.put("mount", mount);
        ListTag tags = new ListTag();
        tags.add(legacy);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        PlacementStorage storage = serializer.read(chunk(), tags, registries);

        ItemPlacement expected = new ItemPlacement(
                new PlacementPos(160, 256, -96), new ItemStack(Items.STONE, 3), transform, geometry);
        assertEquals(List.of(expected), storage.placements());

        // The next save naturally omits the mount data and keeps the stored center.
        ListTag rewritten = serializer.write(storage, registries);
        assertEquals(1, rewritten.size());
        CompoundTag entry = rewritten.getCompound(0);
        assertFalse(entry.contains("mount"));
        assertEquals(2, entry.getInt("posVersion"));
        assertEquals(160, entry.getInt("x"));
        assertEquals(256, entry.getInt("y"));
        assertEquals(-96, entry.getInt("z"));
        // Re-reading the rewritten version-2 entry must not migrate the center again.
        assertEquals(List.of(expected), serializer.read(chunk(), rewritten, registries).placements());
    }

    @Test
    void blockEntitySnapshotsRoundtripAndLegacyEntriesDefaultToAbsent() {
        CompoundTag snapshot = new CompoundTag();
        snapshot.putString("CustomName", "kept");
        CompoundTag nested = new CompoundTag();
        nested.putInt("Amount", 7);
        snapshot.put("Nested", nested);
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        BlockPlacement real = new BlockPlacement(
                new PlacementPos(41, 65, -25), Blocks.CHEST.defaultBlockState(), transform, true, snapshot);
        PlacementOutline remembered = new PlacementOutline(
                new BlockPlacement(new PlacementPos(-44, 260, 12), Blocks.CHEST.defaultBlockState(), transform, false, snapshot),
                true);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(real);
        storage.addOutline(remembered);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        ListTag tags = serializer.write(storage, registries);

        assertEquals(snapshot, tags.getCompound(0).getCompound("blockEntity"));
        assertEquals(snapshot, tags.getCompound(1).getCompound("blockEntity"));
        snapshot.putString("CustomName", "mutated after writing");
        assertEquals("kept", tags.getCompound(0).getCompound("blockEntity").getString("CustomName"));
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);
        assertEquals(List.of(real), loaded.placements());
        assertEquals(List.of(remembered), loaded.outlines());
        assertEquals(tags, serializer.write(loaded, registries));

        CompoundTag legacy = new CompoundTag();
        legacy.putInt("posVersion", 2);
        legacy.putInt("x", 8);
        legacy.putInt("y", 64);
        legacy.putInt("z", 8);
        legacy.put("state", NbtUtils.writeBlockState(Blocks.CHEST.defaultBlockState()));
        ListTag legacyTags = new ListTag();
        legacyTags.add(legacy);
        PlacementStorage legacyStorage = serializer.read(chunk(), legacyTags, registries);
        BlockPlacement legacyBlock = (BlockPlacement) legacyStorage.placements().getFirst();
        assertNull(legacyBlock.blockEntityData());
        assertFalse(serializer.write(legacyStorage, registries).getCompound(0).contains("blockEntity"));
    }

    @Test
    void rememberOutlineTrueRoundtripsThroughTags() {
        BlockPlacement block = new BlockPlacement(
                new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);
        ItemPlacement item = new ItemPlacement(
                new PlacementPos(-8, 70, 16), new ItemStack(Items.STONE, 3),
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.5F), null, true);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(block);
        storage.add(item);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        ListTag tags = serializer.write(storage, registries);

        assertTrue(tags.getCompound(0).getBoolean("rememberOutline"));
        assertTrue(tags.getCompound(1).getBoolean("rememberOutline"));
        assertEquals(2, tags.getCompound(0).getInt("posVersion"));
        assertEquals(2, tags.getCompound(1).getInt("posVersion"));
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);
        assertEquals(List.of(block, item), loaded.placements());
    }

    @Test
    void rememberOutlineFalseWritesNoKey() {
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(new BlockPlacement(new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState()));

        ListTag tags = new PlacementStorageSerializer().write(storage, registries);

        assertFalse(tags.getCompound(0).contains("rememberOutline"));
    }

    @Test
    void legacyEntryWithoutMarkerReadsFalse() {
        CompoundTag legacy = new CompoundTag();
        legacy.putInt("x", 8);
        legacy.putInt("y", 64);
        legacy.putInt("z", 8);
        legacy.put("state", NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
        ListTag tags = new ListTag();
        tags.add(legacy);

        PlacementStorageSerializer serializer = new PlacementStorageSerializer();
        PlacementStorage storage = serializer.read(chunk(), tags, registries);
        List<BlockPlacement> expected =
                List.of(new BlockPlacement(new PlacementPos(32, 256, 32), Blocks.STONE.defaultBlockState()));

        assertEquals(expected, storage.placements());

        // Saving writes version 2 at the migrated center; re-reading must not migrate again.
        ListTag rewritten = serializer.write(storage, registries);
        assertEquals(2, rewritten.getCompound(0).getInt("posVersion"));
        assertEquals(expected, serializer.read(chunk(), rewritten, registries).placements());
    }

    @Test
    void legacyRememberedOutlineMigratesCenterAndPreservesContent() {
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        CompoundTag legacy = new CompoundTag();
        legacy.putInt("x", 40);
        legacy.putInt("y", 64);
        legacy.putInt("z", -24);
        legacy.put("state", NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
        legacy.putBoolean("outline", true);
        legacy.putBoolean("remembered", true);
        PlacementStorageSerializer.writeTransform(legacy, transform);
        ListTag tags = new ListTag();
        tags.add(legacy);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();
        PlacementOutline expected = new PlacementOutline(
                new BlockPlacement(new PlacementPos(160, 256, -96), Blocks.STONE.defaultBlockState(), transform),
                true);

        PlacementStorage loaded = serializer.read(chunk(), tags, registries);

        assertEquals(List.of(), loaded.placements());
        assertEquals(List.of(expected), loaded.outlines());
        ListTag rewritten = serializer.write(loaded, registries);
        assertEquals(2, rewritten.getCompound(0).getInt("posVersion"));
        assertEquals(List.of(expected), serializer.read(chunk(), rewritten, registries).outlines());
    }

    @Test
    void legacyRememberedItemOutlineMigratesCenterAndPreservesContent() {
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.5F);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        CompoundTag legacy = new CompoundTag();
        legacy.putInt("x", -11);
        legacy.putInt("y", 65);
        legacy.putInt("z", 3);
        legacy.put("item", new ItemStack(Items.STONE).save(registries));
        legacy.putBoolean("outline", true);
        legacy.putBoolean("remembered", true);
        PlacementStorageSerializer.writeTransform(legacy, transform);
        PlacementStorageSerializer.writeGeometry(legacy, geometry);
        ListTag tags = new ListTag();
        tags.add(legacy);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();
        PlacementOutline expected = new PlacementOutline(
                new ItemPlacement(new PlacementPos(-44, 260, 12), new ItemStack(Items.STONE), transform, geometry),
                true);

        PlacementStorage loaded = serializer.read(chunk(), tags, registries);

        assertEquals(List.of(), loaded.placements());
        assertEquals(List.of(expected), loaded.outlines());
        ListTag rewritten = serializer.write(loaded, registries);
        assertEquals(2, rewritten.getCompound(0).getInt("posVersion"));
        assertEquals(List.of(expected), serializer.read(chunk(), rewritten, registries).outlines());
    }

    @Test
    void versionTwoEntriesReadWithoutRemigration() {
        // Coordinates deliberately off the legacy 1/16 grid: any stray x4 on a version-2
        // entry would change them, for real records and remembered outlines alike.
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        CompoundTag block = new CompoundTag();
        block.putInt("posVersion", 2);
        block.putInt("x", 41);
        block.putInt("y", 65);
        block.putInt("z", -25);
        block.put("state", NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
        PlacementStorageSerializer.writeTransform(block, transform);
        block.putBoolean("rememberOutline", true);
        CompoundTag item = new CompoundTag();
        item.putInt("posVersion", 2);
        item.putInt("x", -7);
        item.putInt("y", 63);
        item.putInt("z", 9);
        item.put("item", new ItemStack(Items.STONE, 3).save(registries));
        PlacementStorageSerializer.writeTransform(item, transform);
        PlacementStorageSerializer.writeGeometry(item, geometry);
        CompoundTag outline = new CompoundTag();
        outline.putInt("posVersion", 2);
        outline.putInt("x", 3);
        outline.putInt("y", -64);
        outline.putInt("z", 127);
        outline.put("state", NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
        outline.putBoolean("outline", true);
        outline.putBoolean("remembered", true);
        ListTag tags = new ListTag();
        tags.add(block);
        tags.add(item);
        tags.add(outline);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        PlacementStorage loaded = serializer.read(chunk(), tags, registries);

        assertEquals(
                List.of(
                        new BlockPlacement(
                                new PlacementPos(41, 65, -25), Blocks.STONE.defaultBlockState(), transform, true),
                        new ItemPlacement(
                                new PlacementPos(-7, 63, 9), new ItemStack(Items.STONE, 3), transform, geometry)),
                loaded.placements());
        assertEquals(
                List.of(new PlacementOutline(
                        new BlockPlacement(new PlacementPos(3, -64, 127), Blocks.STONE.defaultBlockState()), true)),
                loaded.outlines());

        // A save/reload cycle on version-2 entries keeps every center, transform and flag.
        ListTag rewritten = serializer.write(loaded, registries);
        PlacementStorage reloaded = serializer.read(chunk(), rewritten, registries);
        assertEquals(loaded.placements(), reloaded.placements());
        assertEquals(loaded.outlines(), reloaded.outlines());
    }

    @Test
    void rememberedBlockOutlineRoundtripsThroughTags() {
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        PlacementOutline outline = new PlacementOutline(
                new BlockPlacement(new PlacementPos(24, 64, -16), Blocks.STONE.defaultBlockState(), transform),
                true);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.addOutline(outline);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        ListTag tags = serializer.write(storage, registries);

        assertEquals(1, tags.size());
        CompoundTag entry = tags.getCompound(0);
        assertTrue(entry.getBoolean("outline"));
        assertTrue(entry.getBoolean("remembered"));
        assertEquals(2, entry.getInt("posVersion"));
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);
        assertEquals(List.of(), loaded.placements());
        assertEquals(List.of(outline), loaded.outlines());
    }

    @Test
    void rememberedItemOutlineRoundtripsWithTransformAndGeometry() {
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.5F);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        PlacementOutline outline = new PlacementOutline(
                new ItemPlacement(new PlacementPos(40, 64, -24), new ItemStack(Items.STONE), transform, geometry),
                true);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.addOutline(outline);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        ListTag tags = serializer.write(storage, registries);

        assertEquals(1, tags.size());
        assertTrue(tags.getCompound(0).getBoolean("outline"));
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);
        assertEquals(List.of(), loaded.placements());
        assertEquals(List.of(outline), loaded.outlines());
    }

    @Test
    void pickQuadGeometrySnapshotRoundtripsThroughNbt() {
        List<ItemGeometry.PickQuad> quads = List.of(
                new ItemGeometry.PickQuad(
                        new Vec3(-0.1875, -0.125, 0.0625), new Vec3(0.1875, -0.125, 0.0625),
                        new Vec3(0.1875, 0.15625, 0.0625), new Vec3(-0.1875, 0.15625, 0.0625)),
                new ItemGeometry.PickQuad(
                        new Vec3(-0.125, 0.0625, -0.09375), new Vec3(0.1875, 0.0625, -0.09375),
                        new Vec3(0.1875, 0.125, 0.09375), new Vec3(-0.125, 0.125, 0.09375)));
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.1875, 0.15625), 1.25F, quads);
        ItemPlacement item = new ItemPlacement(
                new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 3),
                PlacementTransform.IDENTITY, geometry);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(item);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        ListTag tags = serializer.write(storage, registries);
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);

        ItemPlacement loadedItem = (ItemPlacement) loaded.placements().getFirst();
        assertEquals(geometry, loadedItem.geometry());
        assertEquals(quads, loadedItem.geometry().pickQuads());
        assertEquals(tags, serializer.write(loaded, registries));

        CompoundTag direct = new CompoundTag();
        PlacementStorageSerializer.writeGeometry(direct, geometry);
        assertEquals(geometry, PlacementStorageSerializer.readGeometry(direct));
    }

    @Test
    void legacyGeometryNbtWithoutPickQuadsLoadsEmptyGrid() {
        CompoundTag legacy = new CompoundTag();
        legacy.putInt("posVersion", 2);
        legacy.putInt("x", 40);
        legacy.putInt("y", 64);
        legacy.putInt("z", -24);
        legacy.put("item", new ItemStack(Items.STONE, 3).save(registries));
        PlacementStorageSerializer.writeGeometry(
                legacy, new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F));
        ListTag tags = new ListTag();
        tags.add(legacy);

        PlacementStorage loaded = new PlacementStorageSerializer().read(chunk(), tags, registries);

        ItemGeometry geometry = ((ItemPlacement) loaded.placements().getFirst()).geometry();
        assertEquals(new Vec3(0.25, 0.25, 0.0625), geometry.halfExtents());
        assertEquals(1.0F, geometry.unit());
        assertTrue(geometry.pickQuads().isEmpty());
    }

    @Test
    void alphaRevisionGeometryRoundtripsNbtAndWritesRevisionKey() {
        ItemGeometry geometry = new ItemGeometry(
                new Vec3(0.25, 0.1875, 0.15625), 1.25F,
                List.of(new ItemGeometry.PickQuad(
                        new Vec3(-0.1875, -0.125, 0.0625), new Vec3(0.1875, -0.125, 0.0625),
                        new Vec3(0.1875, 0.15625, 0.0625), new Vec3(-0.1875, 0.15625, 0.0625))),
                ItemGeometry.CURRENT_REVISION);
        CompoundTag direct = new CompoundTag();
        PlacementStorageSerializer.writeGeometry(direct, geometry);
        CompoundTag geometryTag = direct.getCompound("geometry");
        assertTrue(geometryTag.contains("revision", Tag.TAG_INT));
        assertEquals(ItemGeometry.ALPHA_REVISION, geometryTag.getInt("revision"));
        assertEquals(geometry, PlacementStorageSerializer.readGeometry(direct));

        ItemPlacement item = new ItemPlacement(
                new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 3),
                PlacementTransform.IDENTITY, geometry);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(item);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        ListTag tags = serializer.write(storage, registries);
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);

        assertEquals(List.of(item), loaded.placements());
        assertEquals(tags, serializer.write(loaded, registries));
    }

    @Test
    void boundaryGeometryRoundtripsNbtAndLargerValuesAreRejected() {
        double limit = ItemGeometry.MAX_HALF_EXTENT;
        ItemGeometry boundary = new ItemGeometry(
                new Vec3(limit, limit, 0.5), 1.0F,
                List.of(new ItemGeometry.PickQuad(
                        new Vec3(-limit, -limit, 0.0), new Vec3(limit, -limit, 0.0),
                        new Vec3(limit, limit, 0.0), new Vec3(-limit, limit, 0.0))),
                ItemGeometry.ALPHA_REVISION);

        CompoundTag direct = new CompoundTag();
        PlacementStorageSerializer.writeGeometry(direct, boundary);
        assertEquals(boundary, PlacementStorageSerializer.readGeometry(direct));

        ItemPlacement item = new ItemPlacement(
                new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 3),
                PlacementTransform.IDENTITY, boundary);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(item);
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();
        ListTag tags = serializer.write(storage, registries);
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);
        assertEquals(List.of(item), loaded.placements());

        float above = Math.nextUp((float) limit);
        CompoundTag extentsTag = direct.copy();
        extentsTag.getCompound("geometry").putFloat("x", above);
        assertNull(PlacementStorageSerializer.readGeometry(extentsTag));

        CompoundTag vertexTag = direct.copy();
        vertexTag.getCompound("geometry").getList("pickQuads", Tag.TAG_COMPOUND)
                .getCompound(0).putFloat("ax", above);
        assertNull(PlacementStorageSerializer.readGeometry(vertexTag));
    }

    @Test
    void legacyGeometryNbtWithoutRevisionReadsZeroAndRewritesWithoutRevisionKey() {
        CompoundTag entry = new CompoundTag();
        entry.putInt("posVersion", 2);
        entry.putInt("x", 40);
        entry.putInt("y", 64);
        entry.putInt("z", -24);
        entry.put("item", new ItemStack(Items.STONE, 3).save(registries));
        CompoundTag geometryTag = new CompoundTag();
        geometryTag.putFloat("x", 0.25F);
        geometryTag.putFloat("y", 0.25F);
        geometryTag.putFloat("z", 0.0625F);
        geometryTag.putFloat("unit", 1.0F);
        entry.put("geometry", geometryTag);
        ListTag tags = new ListTag();
        tags.add(entry);

        PlacementStorageSerializer serializer = new PlacementStorageSerializer();
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);
        ItemGeometry geometry = ((ItemPlacement) loaded.placements().getFirst()).geometry();
        assertEquals(ItemGeometry.LEGACY_REVISION, geometry.revision());

        CompoundTag rewrittenGeometry = serializer.write(loaded, registries)
                .getCompound(0).getCompound("geometry");
        assertEquals(geometryTag, rewrittenGeometry);
        assertFalse(rewrittenGeometry.contains("revision"));

        geometryTag.putInt("revision", ItemGeometry.ALPHA_REVISION);
        ItemGeometry alpha = PlacementStorageSerializer.readGeometry(entry);
        assertEquals(ItemGeometry.ALPHA_REVISION, alpha.revision());

        geometryTag.putInt("revision", 2);
        assertNull(PlacementStorageSerializer.readGeometry(entry));
    }

    @Test
    void missingModBlockRecordsAreDroppedOnRead() {
        CompoundTag missing = new CompoundTag();
        missing.putInt("x", 8);
        missing.putInt("y", 64);
        missing.putInt("z", 8);
        CompoundTag missingState = new CompoundTag();
        missingState.putString("Name", "removed_mod:missing_block");
        missing.put("state", missingState);
        CompoundTag stone = new CompoundTag();
        stone.putInt("x", 16);
        stone.putInt("y", 64);
        stone.putInt("z", 8);
        stone.put("state", NbtUtils.writeBlockState(Blocks.STONE.defaultBlockState()));
        CompoundTag missingOutline = missing.copy();
        missingOutline.putBoolean("outline", true);
        missingOutline.putBoolean("remembered", true);
        ListTag tags = new ListTag();
        tags.add(missing);
        tags.add(stone);
        tags.add(missingOutline);

        PlacementStorage storage = new PlacementStorageSerializer().read(chunk(), tags, registries);

        assertEquals(
                List.of(new BlockPlacement(new PlacementPos(64, 256, 32), Blocks.STONE.defaultBlockState())),
                storage.placements());
        assertEquals(List.of(), storage.outlines());
    }

    @Test
    void airOnlyLayerWritesNothing() {
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(new BlockPlacement(new PlacementPos(8, 64, 8), Blocks.AIR.defaultBlockState()));
        storage.addOutline(new PlacementOutline(
                new BlockPlacement(new PlacementPos(16, 64, 8), Blocks.AIR.defaultBlockState()),
                true));

        assertNull(new PlacementStorageSerializer().write(storage, registries));
    }

    @Test
    void temporaryOnlyLayerWritesNothing() {
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.addOutline(new PlacementOutline(
                new BlockPlacement(new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState()),
                false));

        assertNull(new PlacementStorageSerializer().write(storage, registries));
    }

    @Test
    void mixedLayerWritesOnlyRealAndRememberedEntries() {
        BlockPlacement real = new BlockPlacement(new PlacementPos(8, 64, 8), Blocks.STONE.defaultBlockState());
        PlacementOutline remembered = new PlacementOutline(
                new ItemPlacement(new PlacementPos(16, 64, 8), new ItemStack(Items.STONE)), true);
        PlacementStorage storage = new PlacementStorage(chunk());
        storage.add(real);
        storage.addOutline(remembered);
        storage.addOutline(new PlacementOutline(
                new BlockPlacement(new PlacementPos(24, 64, 8), Blocks.STONE.defaultBlockState()),
                false));
        PlacementStorageSerializer serializer = new PlacementStorageSerializer();

        ListTag tags = serializer.write(storage, registries);

        assertEquals(2, tags.size());
        assertFalse(tags.getCompound(0).contains("outline"));
        assertTrue(tags.getCompound(1).getBoolean("outline"));
        PlacementStorage loaded = serializer.read(chunk(), tags, registries);
        assertEquals(List.of(real), loaded.placements());
        assertEquals(List.of(remembered), loaded.outlines());
    }
}

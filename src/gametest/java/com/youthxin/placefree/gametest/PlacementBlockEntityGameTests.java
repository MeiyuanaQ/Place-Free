package com.youthxin.placefree.gametest;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementBlockEntities;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementOutline;
import com.youthxin.placefree.placement.PlacementPlacedPayload;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.AttachmentHolder;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Slice two block-entity-snapshot acceptance: drives the real server Level and registries through
 * the public placement service, chunk NBT (ChunkSerializer), the S2C placed-payload wire codec and
 * the vanilla survival break/loot chain. Patterned banners and filled chests/shulkers must place
 * through {@link PlacementService#place} (entity-block visuals are admitted by this slice), keep
 * their content across pose/state rebuilds, save/reload and client sync, restore into level-bound
 * synthetic entities whose type and position come from the record rather than snapshot metadata,
 * and drop their content exactly once. Every expected value is hand-computed from vanilla rules
 * (banner ROTATION segment, chest FACING, hardness delays, loot tables), never from production
 * geometry. ItemEntities spawned by loot are discarded so no drop leaks into sibling tests.
 *
 * <p>Arena note: the template is [1,2,1] with its stone at relative SUPPORT=(0,1,0); the only free
 * interior cell is C = SUPPORT.above(). Records anchor at C's center; the breaker's eye sits inside
 * C looking straight down, a distance-0 placement hit that wins the coplanar tie against the
 * support top, exactly as the sibling break suites do.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementBlockEntityGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final String PLACEMENTS_KEY = "placefree:block_placements";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void banner_patterns_survive_place_transform_storage_and_wire(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        player.setYRot(0.0F);
        BannerPatternLayers patterns = bannerPatterns(level);
        ItemStack source = new ItemStack(Items.BLACK_BANNER, 2);
        source.set(DataComponents.BANNER_PATTERNS, patterns);
        player.setItemInHand(InteractionHand.MAIN_HAND, source);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos expected = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();
        // yRot 0 -> BlockPlaceContext rotation 0 -> segment convertToSegment(0 + 180) = 8.
        BlockState expectedState = Blocks.BLACK_BANNER.defaultBlockState().setValue(BannerBlock.ROTATION, 8);

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the patterned banner placement was rejected");
        BlockPlacement banner = (BlockPlacement) placed.get();
        helper.assertTrue(banner.center().equals(expected), "expected center " + expected + ", got " + banner.center());
        helper.assertTrue(banner.state().equals(expectedState), "expected " + expectedState + ", got " + banner.state());
        helper.assertTrue(
                player.getItemInHand(InteractionHand.MAIN_HAND).getCount() == 1,
                "the banner placement must consume exactly one source");
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement");
        CompoundTag snapshot = banner.blockEntityData();
        helper.assertTrue(snapshot != null, "the patterned banner must capture a snapshot");
        helper.assertTrue(snapshot.contains("patterns"), "the banner snapshot lost its patterns tag: " + snapshot);
        assertBannerPatterns(helper, banner, patterns, "the placed record");

        // Pose and state rebuilds retain the content without sharing a mutable tag.
        PlacementPos movedCenter = new PlacementPos(expected.x() + UNITS_PER_BLOCK, expected.y(), expected.z());
        PlacementTransform pose = new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 0.75F);
        BlockPlacement moved = banner.withPose(movedCenter, pose);
        helper.assertTrue(moved.center().equals(movedCenter) && moved.transform().equals(pose), "withPose lost the pose");
        assertBannerPatterns(helper, moved, patterns, "withPose");
        BlockPlacement turned = banner.withState(expectedState.setValue(BannerBlock.ROTATION, 3));
        assertBannerPatterns(helper, turned, patterns, "withState");

        // Chunk NBT save/reload: the entry carries the snapshot and the record reads back equal.
        CompoundTag tag = ChunkSerializer.write(level, chunk);
        List<CompoundTag> entries = entriesFor(placementsList(helper, tag), expected);
        helper.assertTrue(entries.size() == 1, "expected one banner NBT entry, got " + entries.size());
        helper.assertTrue(
                entries.get(0).contains("blockEntity", Tag.TAG_COMPOUND)
                        && entries.get(0).getCompound("blockEntity").contains("patterns"),
                "the banner NBT entry lost its blockEntity patterns: " + entries.get(0));
        ProtoChunk restored = readChunk(level, chunk.getPos(), tag);
        helper.assertTrue(
                recordsAt(PlacementStorage.existing(restored).map(s -> s.blockSnapshot()).orElse(List.of()), expected)
                        .equals(List.of(banner)),
                "the banner record must survive the chunk reload unchanged");

        // S2C wire: the decoded record restores the same patterns on the client side.
        BlockPlacement decoded = wireRoundtrip(helper, banner);
        assertBannerPatterns(helper, decoded, patterns, "the wire decode");

        // The exposed snapshot is a defensive copy: mutating it never reaches the stored record.
        snapshot.putString("placefree_test_mutation", "evil");
        helper.assertTrue(
                !banner.blockEntityData().contains("placefree_test_mutation")
                        && recordsAt(PlacementStorage.of(chunk).blockSnapshot(), expected).equals(List.of(banner)),
                "mutating the exposed snapshot changed the stored banner content");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void chest_contents_survive_place_transform_storage_wire_and_malicious_restore(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        player.setYRot(0.0F);
        ItemContainerContents contents = containerContents(
                27, new int[] {0, 13, 26},
                new ItemStack[] {
                    new ItemStack(Items.DIAMOND, 3), new ItemStack(Items.EMERALD, 2), new ItemStack(Items.GOLD_INGOT, 5)
                });
        ItemStack source = new ItemStack(Items.CHEST, 2);
        source.set(DataComponents.CONTAINER, contents);
        player.setItemInHand(InteractionHand.MAIN_HAND, source);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos expected = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();
        // yRot 0 faces SOUTH; the chest faces the opposite direction, no neighbor chest in the
        // arena -> SINGLE, and the dry cell -> WATERLOGGED false.
        BlockState expectedState = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH)
                .setValue(ChestBlock.TYPE, ChestType.SINGLE);

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the filled chest placement was rejected");
        BlockPlacement chest = (BlockPlacement) placed.get();
        helper.assertTrue(chest.center().equals(expected), "expected center " + expected + ", got " + chest.center());
        helper.assertTrue(chest.state().equals(expectedState), "expected " + expectedState + ", got " + chest.state());
        helper.assertTrue(
                player.getItemInHand(InteractionHand.MAIN_HAND).getCount() == 1,
                "the chest placement must consume exactly one source");
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement");
        CompoundTag snapshot = chest.blockEntityData();
        helper.assertTrue(snapshot != null, "the filled chest must capture a snapshot");
        helper.assertTrue(
                snapshot.contains("Items", Tag.TAG_LIST), "the chest snapshot lost its Items tag: " + snapshot);

        // The synthetic restore is level-bound with a working registryAccess, and its type and
        // position come from the record, never from snapshot metadata.
        BlockPos derivedPos = expected.blockPos();
        BlockEntity restored = PlacementBlockEntities.restore(chest, level, derivedPos);
        helper.assertTrue(restored instanceof ChestBlockEntity, "expected a ChestBlockEntity, got " + restored);
        helper.assertTrue(restored.getLevel() == level, "the restored chest is not bound to the server level");
        helper.assertTrue(restored.getBlockPos().equals(derivedPos), "the restored chest moved off the derived pos");
        helper.assertTrue(restored.getType() == BlockEntityType.CHEST, "the restored type is not CHEST");
        assertContents(helper, (Container) restored, contents, "the placed record");
        CompoundTag resaved = restored.saveWithoutMetadata(level.registryAccess());
        BlockEntity again = PlacementBlockEntities.restore(
                new BlockPlacement(expected, chest.state(), chest.transform(), true, resaved), level, derivedPos);
        assertContents(helper, (Container) again, contents, "the registryAccess re-save");

        // Forged id/pos metadata must not decide the restored type or coordinates.
        CompoundTag malicious = chest.blockEntityData();
        malicious.putString("id", "minecraft:command_block");
        malicious.putInt("x", 1_000_000);
        malicious.putInt("y", -500);
        malicious.putInt("z", 999_999);
        BlockPlacement forged = new BlockPlacement(expected, chest.state(), chest.transform(), true, malicious);
        BlockEntity forgedRestore = PlacementBlockEntities.restore(forged, level, derivedPos);
        helper.assertTrue(
                forgedRestore instanceof ChestBlockEntity && forgedRestore.getType() == BlockEntityType.CHEST,
                "the forged snapshot id changed the restored type: " + forgedRestore);
        helper.assertTrue(
                forgedRestore.getBlockPos().equals(derivedPos),
                "the forged snapshot pos moved the restore to " + forgedRestore.getBlockPos());
        assertContents(helper, (Container) forgedRestore, contents, "the malicious-metadata restore");

        // Pose rebuild, chunk reload and wire decode all keep the contents.
        PlacementPos movedCenter = new PlacementPos(expected.x(), expected.y() + UNITS_PER_BLOCK, expected.z());
        PlacementTransform pose = new PlacementTransform(new PlacementRotation(15.0F, 0.0F, -30.0F), 0.5F);
        BlockPlacement moved = chest.withPose(movedCenter, pose);
        helper.assertTrue(moved.center().equals(movedCenter) && moved.transform().equals(pose), "withPose lost the pose");
        assertContents(helper, containerOf(PlacementBlockEntities.restore(moved, level, movedCenter.blockPos())),
                contents, "withPose");

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        List<CompoundTag> entries = entriesFor(placementsList(helper, tag), expected);
        helper.assertTrue(entries.size() == 1, "expected one chest NBT entry, got " + entries.size());
        helper.assertTrue(
                entries.get(0).contains("blockEntity", Tag.TAG_COMPOUND)
                        && entries.get(0).getCompound("blockEntity").contains("Items", Tag.TAG_LIST),
                "the chest NBT entry lost its blockEntity Items: " + entries.get(0));
        ProtoChunk reloaded = readChunk(level, chunk.getPos(), tag);
        helper.assertTrue(
                recordsAt(PlacementStorage.existing(reloaded).map(s -> s.blockSnapshot()).orElse(List.of()), expected)
                        .equals(List.of(chest)),
                "the chest record must survive the chunk reload unchanged");
        BlockPlacement decoded = wireRoundtrip(helper, chest);
        assertContents(helper, containerOf(PlacementBlockEntities.restore(decoded, level, derivedPos)),
                contents, "the wire decode");

        snapshot.putString("placefree_test_mutation", "evil");
        helper.assertTrue(
                !chest.blockEntityData().contains("placefree_test_mutation")
                        && recordsAt(PlacementStorage.of(chunk).blockSnapshot(), expected).equals(List.of(chest)),
                "mutating the exposed snapshot changed the stored chest content");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 300)
    public static void survival_break_loot_returns_banner_patterns_and_container_contents_once(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementStorage storage = PlacementStorage.of(chunk);
        AABB dropArea = new AABB(supportAbs.above()).inflate(3.0);
        discardDrops(level, dropArea);

        Player placer = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        placer.setYRot(0.0F);
        BannerPatternLayers patterns = bannerPatterns(level);
        ItemStack bannerSource = new ItemStack(Items.BLACK_BANNER, 2);
        bannerSource.set(DataComponents.BANNER_PATTERNS, patterns);
        placer.setItemInHand(InteractionHand.MAIN_HAND, bannerSource);
        Optional<Placement> bannerPlaced = PlacementService.place(
                level, placer, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(bannerPlaced.isPresent(), "the patterned banner placement was rejected");
        BlockPlacement banner = (BlockPlacement) bannerPlaced.get();

        ItemContainerContents chestContents = containerContents(
                27, new int[] {0, 13, 26},
                new ItemStack[] {
                    new ItemStack(Items.DIAMOND, 3), new ItemStack(Items.EMERALD, 2), new ItemStack(Items.GOLD_INGOT, 5)
                });
        ItemStack chestSource = new ItemStack(Items.CHEST, 2);
        chestSource.set(DataComponents.CONTAINER, chestContents);
        placer.setItemInHand(InteractionHand.MAIN_HAND, chestSource);
        Optional<Placement> chestPlaced = PlacementService.place(
                level, placer, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(chestPlaced.isPresent(), "the filled chest placement was rejected");
        BlockPlacement chest = (BlockPlacement) chestPlaced.get();

        ItemContainerContents shulkerContents = containerContents(
                27, new int[] {2, 17},
                new ItemStack[] {new ItemStack(Items.IRON_INGOT, 7), new ItemStack(Items.REDSTONE, 16)});
        ItemStack shulkerSource = new ItemStack(Items.SHULKER_BOX, 2);
        shulkerSource.set(DataComponents.CONTAINER, shulkerContents);
        placer.setItemInHand(InteractionHand.MAIN_HAND, shulkerSource);
        Optional<Placement> shulkerPlaced = PlacementService.place(
                level, placer, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(shulkerPlaced.isPresent(), "the filled shulker box placement was rejected");
        BlockPlacement shulker = (BlockPlacement) shulkerPlaced.get();
        helper.assertTrue(
                recordsAt(storage.blockSnapshot(), center).equals(List.of(banner, chest, shulker)),
                "expected the three coexisting records in placement order");

        // Bare-hand grounded survival breaker: banner hardness 1.0 -> progress 1/30 per tick,
        // chest 2.5 -> 1/75, shulker 2.0 -> 1/60; 60 elapsed ticks pass the 0.7 threshold for all
        // three (none requires a correct tool, so the bare hand still harvests).
        Player breaker = survivalBreaker(helper, supportAbs, ItemStack.EMPTY);
        helper.assertTrue(
                PlacementService.startBreaking(level, breaker).isEmpty(),
                "the banner break must start a tracked survival session");
        helper.runAfterDelay(60, () -> {
            Optional<Placement> brokenBanner = PlacementService.stopBreaking(level, breaker);
            helper.assertTrue(
                    brokenBanner.isPresent() && brokenBanner.get().equals(banner),
                    "the survival banner break did not commit the pointed record");
            List<ItemEntity> bannerDrops = level.getEntitiesOfClass(ItemEntity.class, dropArea);
            helper.assertTrue(bannerDrops.size() == 1, "expected exactly one banner drop, got " + bannerDrops.size());
            ItemStack droppedBanner = bannerDrops.get(0).getItem();
            helper.assertTrue(
                    droppedBanner.is(Items.BLACK_BANNER) && droppedBanner.getCount() == 1,
                    "expected one black banner drop, got " + droppedBanner);
            helper.assertTrue(
                    patterns.equals(droppedBanner.get(DataComponents.BANNER_PATTERNS)),
                    "the banner loot lost its patterns: " + droppedBanner.get(DataComponents.BANNER_PATTERNS));
            discardDrops(level, dropArea);
            Optional<PlacementOutline> bannerOutline = storage.outlineAt(center);
            helper.assertTrue(
                    bannerOutline.isPresent() && bannerOutline.get().remembered()
                            && bannerOutline.get().content().equals(banner),
                    "the banner break must leave its remembered outline");

            helper.assertTrue(
                    PlacementService.startBreaking(level, breaker).isEmpty(),
                    "the chest break must start a tracked survival session");
            helper.runAfterDelay(60, () -> {
                Optional<Placement> brokenChest = PlacementService.stopBreaking(level, breaker);
                helper.assertTrue(
                        brokenChest.isPresent() && brokenChest.get().equals(chest),
                        "the survival chest break did not commit the pointed record");
                List<ItemEntity> chestDrops = level.getEntitiesOfClass(ItemEntity.class, dropArea);
                // Vanilla chest loot does not copy the filled CONTAINER; the dropped chest keeps
                // its item prototype's default EMPTY component, and contents release separately.
                helper.assertTrue(chestDrops.size() == 4, "expected four chest-wave drops, got " + chestDrops.size());
                helper.assertTrue(
                        countItem(chestDrops, Items.CHEST) == 1,
                        "the chest item must drop exactly once, got " + countItem(chestDrops, Items.CHEST));
                helper.assertTrue(
                        countItem(chestDrops, Items.DIAMOND) == 3 && countItem(chestDrops, Items.EMERALD) == 2
                                && countItem(chestDrops, Items.GOLD_INGOT) == 5,
                        "the chest contents must drop exactly once each: " + describeDrops(chestDrops));
                for (ItemEntity entity : chestDrops) {
                    if (entity.getItem().is(Items.CHEST)) {
                        helper.assertTrue(
                                ItemContainerContents.EMPTY.equals(entity.getItem().get(DataComponents.CONTAINER)),
                                "the chest item must retain only the default empty CONTAINER component");
                    }
                }
                discardDrops(level, dropArea);

                helper.assertTrue(
                        PlacementService.startBreaking(level, breaker).isEmpty(),
                        "the shulker break must start a tracked survival session");
                helper.runAfterDelay(60, () -> {
                    Optional<Placement> brokenShulker = PlacementService.stopBreaking(level, breaker);
                    helper.assertTrue(
                            brokenShulker.isPresent() && brokenShulker.get().equals(shulker),
                            "the survival shulker break did not commit the pointed record");
                    List<ItemEntity> shulkerDrops = level.getEntitiesOfClass(ItemEntity.class, dropArea);
                    // The shulker loot table copies CONTAINER onto the dropped box; the contents
                    // must not scatter a second time.
                    helper.assertTrue(
                            shulkerDrops.size() == 1,
                            "the shulker contents scattered beside the box: " + describeDrops(shulkerDrops));
                    ItemStack droppedShulker = shulkerDrops.get(0).getItem();
                    helper.assertTrue(
                            droppedShulker.is(Items.SHULKER_BOX) && droppedShulker.getCount() == 1,
                            "expected one shulker box drop, got " + droppedShulker);
                    helper.assertTrue(
                            shulkerContents.equals(droppedShulker.get(DataComponents.CONTAINER)),
                            "the shulker loot lost its CONTAINER contents: "
                                    + droppedShulker.get(DataComponents.CONTAINER));
                    discardDrops(level, dropArea);
                    helper.assertTrue(
                            recordsAt(storage.blockSnapshot(), center).isEmpty(),
                            "all three broken records must be removed from storage");
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                    helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
                    helper.succeed();
                });
            });
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void restore_recaptures_new_source_and_drops_old_snapshot(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementStorage storage = PlacementStorage.of(chunk);
        AABB dropArea = new AABB(supportAbs.above()).inflate(3.0);
        discardDrops(level, dropArea);

        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        player.setYRot(0.0F);
        ItemContainerContents oldContents = containerContents(
                27, new int[] {0, 13},
                new ItemStack[] {new ItemStack(Items.DIAMOND, 3), new ItemStack(Items.EMERALD, 2)});
        ItemStack oldSource = new ItemStack(Items.CHEST, 2);
        oldSource.set(DataComponents.CONTAINER, oldContents);
        player.setItemInHand(InteractionHand.MAIN_HAND, oldSource);
        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(placed.isPresent(), "the old-contents chest placement was rejected");
        BlockPlacement oldRecord = (BlockPlacement) placed.get();

        Player breaker = survivalBreaker(helper, supportAbs, ItemStack.EMPTY);
        helper.assertTrue(
                PlacementService.startBreaking(level, breaker).isEmpty(),
                "the chest break must start a tracked survival session");
        helper.runAfterDelay(60, () -> {
            Optional<Placement> broken = PlacementService.stopBreaking(level, breaker);
            helper.assertTrue(
                    broken.isPresent() && broken.get().equals(oldRecord),
                    "the survival chest break did not commit the old record");
            List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, dropArea);
            helper.assertTrue(
                    drops.size() == 3 && countItem(drops, Items.CHEST) == 1
                            && countItem(drops, Items.DIAMOND) == 3 && countItem(drops, Items.EMERALD) == 2,
                    "the old contents must drop exactly once before restore: " + describeDrops(drops));
            discardDrops(level, dropArea);

            Optional<PlacementOutline> outlineOpt = storage.outlineAt(center);
            helper.assertTrue(outlineOpt.isPresent() && outlineOpt.get().remembered(), "the break left no remembered outline");
            PlacementOutline outline = outlineOpt.get();
            CompoundTag oldSnapshot = ((BlockPlacement) outline.content()).blockEntityData();
            helper.assertTrue(oldSnapshot != null, "the outline lost the old snapshot");

            // The new source carries different contents: the server overload must recapture it,
            // the pure overload must not inherit the old snapshot.
            ItemContainerContents newContents = containerContents(
                    27, new int[] {1, 9},
                    new ItemStack[] {new ItemStack(Items.GOLD_INGOT, 6), new ItemStack(Items.IRON_INGOT, 4)});
            ItemStack newSource = new ItemStack(Items.CHEST, 2);
            newSource.set(DataComponents.CONTAINER, newContents);
            Optional<Placement> restored = PlacementService.restoredRecord(level, player, outline, newSource);
            helper.assertTrue(restored.isPresent(), "the matching new chest source was rejected");
            BlockPlacement restoredBlock = (BlockPlacement) restored.get();
            helper.assertTrue(
                    restoredBlock.center().equals(center) && restoredBlock.transform().equals(outline.transform())
                            && restoredBlock.rememberOutline() == outline.remembered(),
                    "the restored record must keep the outline's pose and marker");
            helper.assertTrue(restoredBlock.blockEntityData() != null, "the new contents were not recaptured");
            BlockEntity restoredBe = PlacementBlockEntities.restore(restoredBlock, level, center.blockPos());
            assertContents(helper, (Container) restoredBe, newContents, "the recaptured restore");
            helper.assertTrue(
                    readContents((Container) restoredBe).nonEmptyStream()
                            .noneMatch(stack -> stack.is(Items.DIAMOND) || stack.is(Items.EMERALD)),
                    "the restored chest reused the old snapshot contents");

            Optional<Placement> pure = PlacementService.restoredRecord(outline, newSource);
            helper.assertTrue(
                    pure.isPresent() && ((BlockPlacement) pure.get()).blockEntityData() == null,
                    "the pure restore match must not inherit the old snapshot");
            Optional<Placement> plain = PlacementService.restoredRecord(level, player, outline, new ItemStack(Items.CHEST));
            helper.assertTrue(plain.isPresent(), "a plain chest must still match the outline's block");
            // Vanilla chests always save their Items tag, so the recapture is an empty container
            // snapshot rather than null — and it must hold the new (empty) source, not the old.
            BlockEntity plainBe =
                    PlacementBlockEntities.restore((BlockPlacement) plain.get(), level, center.blockPos());
            assertContents(helper, (Container) plainBe, ItemContainerContents.EMPTY, "the plain-chest recapture");
            helper.assertTrue(
                    PlacementService.restoredRecord(level, player, outline, new ItemStack(Items.FURNACE)).isEmpty()
                            && PlacementService.restoredRecord(outline, new ItemStack(Items.FURNACE)).isEmpty(),
                    "a mismatched source must be rejected by both overloads");
            helper.assertTrue(
                    ((BlockPlacement) outline.content()).blockEntityData().equals(oldSnapshot)
                            && recordsAt(storage.blockSnapshot(), center).isEmpty(),
                    "restore must not mutate the outline or write a record");
            helper.assertBlockPresent(Blocks.STONE, SUPPORT);
            helper.succeed();
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void no_snapshot_model_record_keeps_legacy_binary_and_behavior(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        player.setYRot(0.0F);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE, 2));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos expected = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(placed.isPresent(), "the stone placement was rejected");
        BlockPlacement stone = (BlockPlacement) placed.get();
        helper.assertTrue(stone.blockEntityData() == null, "a MODEL stone must not attach an empty snapshot");

        // Binary regression: the NBT entry keeps the pre-snapshot shape (no blockEntity key).
        CompoundTag tag = ChunkSerializer.write(level, chunk);
        List<CompoundTag> entries = entriesFor(placementsList(helper, tag), expected);
        helper.assertTrue(entries.size() == 1, "expected one stone NBT entry, got " + entries.size());
        helper.assertTrue(!entries.get(0).contains("blockEntity"), "the stone NBT entry grew a blockEntity key");
        ProtoChunk reloaded = readChunk(level, chunk.getPos(), tag);
        helper.assertTrue(
                recordsAt(PlacementStorage.existing(reloaded).map(s -> s.blockSnapshot()).orElse(List.of()), expected)
                        .equals(List.of(stone)),
                "the no-snapshot stone must survive the chunk reload unchanged");
        BlockPlacement decoded = wireRoundtrip(helper, stone);
        helper.assertTrue(decoded.blockEntityData() == null, "the wire decode attached a snapshot to the stone");
        helper.assertTrue(
                PlacementBlockEntities.restore(stone, level, expected.blockPos()) == null,
                "a null snapshot must keep the legacy no-entity restore");

        // Behavior regression: the vanilla loot chain still drops exactly one cobblestone.
        // Diamond pickaxe on stone: 8 / 1.5 / 30 per tick; 5 elapsed ticks pass the 0.7 threshold.
        AABB dropArea = new AABB(supportAbs.above()).inflate(3.0);
        discardDrops(level, dropArea);
        Player breaker = survivalBreaker(helper, supportAbs, new ItemStack(Items.DIAMOND_PICKAXE));
        helper.assertTrue(
                PlacementService.startBreaking(level, breaker).isEmpty(),
                "the stone break must start a tracked survival session");
        helper.runAfterDelay(5, () -> {
            Optional<Placement> broken = PlacementService.stopBreaking(level, breaker);
            helper.assertTrue(
                    broken.isPresent() && broken.get().equals(stone),
                    "the survival stone break did not commit the pointed record");
            List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, dropArea);
            helper.assertTrue(
                    drops.size() == 1 && countItem(drops, Items.COBBLESTONE) == 1,
                    "the no-snapshot stone must drop exactly one cobblestone: " + describeDrops(drops));
            discardDrops(level, dropArea);
            helper.assertBlockPresent(Blocks.STONE, SUPPORT);
            helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
            helper.succeed();
        });
    }

    private static BannerPatternLayers bannerPatterns(ServerLevel level) {
        Registry<BannerPattern> registry = level.registryAccess().registryOrThrow(Registries.BANNER_PATTERN);
        return new BannerPatternLayers.Builder()
                .add(registry.getHolderOrThrow(BannerPatterns.STRIPE_CENTER), DyeColor.WHITE)
                .add(registry.getHolderOrThrow(BannerPatterns.CIRCLE_MIDDLE), DyeColor.RED)
                .add(registry.getHolderOrThrow(BannerPatterns.TRIANGLE_BOTTOM), DyeColor.YELLOW)
                .build();
    }

    private static void assertBannerPatterns(
            GameTestHelper helper, BlockPlacement record, BannerPatternLayers expected, String label) {
        BlockEntity be = PlacementBlockEntities.restore(record, helper.getLevel(), record.center().blockPos());
        helper.assertTrue(be instanceof BannerBlockEntity, label + " did not restore a BannerBlockEntity: " + be);
        helper.assertTrue(be.getLevel() == helper.getLevel(), label + " restored a banner without the server level");
        helper.assertTrue(
                expected.equals(((BannerBlockEntity) be).getPatterns()),
                label + " lost the banner patterns: " + ((BannerBlockEntity) be).getPatterns());
    }

    private static ItemContainerContents containerContents(int size, int[] slots, ItemStack[] stacks) {
        NonNullList<ItemStack> items = NonNullList.withSize(size, ItemStack.EMPTY);
        for (int i = 0; i < slots.length; i++) {
            items.set(slots[i], stacks[i]);
        }
        return ItemContainerContents.fromItems(items);
    }

    private static ItemContainerContents readContents(Container container) {
        NonNullList<ItemStack> items = NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
        for (int slot = 0; slot < items.size(); slot++) {
            items.set(slot, container.getItem(slot));
        }
        return ItemContainerContents.fromItems(items);
    }

    private static Container containerOf(BlockEntity be) {
        if (!(be instanceof Container container)) {
            throw new AssertionError("expected a container block entity, got " + be);
        }
        return container;
    }

    private static void assertContents(
            GameTestHelper helper, Container container, ItemContainerContents expected, String label) {
        helper.assertTrue(
                expected.equals(readContents(container)),
                label + " lost the container contents: " + readContents(container));
    }

    private static Player survivalBreaker(GameTestHelper helper, BlockPos supportAbs, ItemStack tool) {
        Player breaker = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        breaker.setItemInHand(InteractionHand.MAIN_HAND, tool);
        // Eye inside C looking straight down: a distance-0 placement hit wins the coplanar tie
        // against the support top; the barrier lid sits one block above the eye.
        breaker.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - breaker.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        breaker.setYHeadRot(breaker.getYRot());
        // Vanilla divides dig speed by five while airborne; the fixture simulates a grounded player.
        breaker.setOnGround(true);
        return breaker;
    }

    private static int countItem(List<ItemEntity> drops, Item item) {
        int count = 0;
        for (ItemEntity entity : drops) {
            if (entity.getItem().is(item)) {
                count += entity.getItem().getCount();
            }
        }
        return count;
    }

    private static String describeDrops(List<ItemEntity> drops) {
        List<String> described = new ArrayList<>();
        for (ItemEntity entity : drops) {
            described.add(entity.getItem().toString());
        }
        return described.toString();
    }

    private static void discardDrops(ServerLevel level, AABB area) {
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, area)) {
            entity.discard();
        }
    }

    private static BlockPlacement wireRoundtrip(GameTestHelper helper, BlockPlacement record) {
        PlacementPlacedPayload payload = new PlacementPlacedPayload(record);
        RegistryFriendlyByteBuf buffer =
                new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        PlacementPlacedPayload.STREAM_CODEC.encode(buffer, payload);
        PlacementPlacedPayload decoded = PlacementPlacedPayload.STREAM_CODEC.decode(buffer);
        helper.assertValueEqual(decoded, payload, "the placed payload after a wire roundtrip of " + record.state());
        return (BlockPlacement) decoded.placement();
    }

    // Hand-computed center of C = SUPPORT.above(): world box [sx,sy+1,sz]->[sx+1,sy+2,sz+1],
    // center (sx+0.5, sy+1.5, sz+0.5) -> 1/64 units (32, 96, 32) relative to the support corner.
    private static PlacementPos cellCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
    }

    private static BlockHitResult topFaceHit(BlockPos supportAbs, double xFraction, double zFraction) {
        return new BlockHitResult(
                new Vec3(
                        supportAbs.getX() + xFraction,
                        supportAbs.getY() + 1.0,
                        supportAbs.getZ() + zFraction),
                Direction.UP,
                supportAbs,
                false);
    }

    private static LevelChunk loadedChunk(GameTestHelper helper, PlacementPos center) {
        ChunkPos chunkPos = new ChunkPos(
                Math.floorDiv(center.x(), UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(center.z(), UNITS_PER_CHUNK_SECTION));
        return helper.getLevel().getChunk(chunkPos.x, chunkPos.z);
    }

    private static ListTag placementsList(GameTestHelper helper, CompoundTag tag) {
        helper.assertTrue(
                tag.contains(AttachmentHolder.ATTACHMENTS_NBT_KEY, Tag.TAG_COMPOUND),
                "chunk NBT has no " + AttachmentHolder.ATTACHMENTS_NBT_KEY + " compound");
        CompoundTag attachments = tag.getCompound(AttachmentHolder.ATTACHMENTS_NBT_KEY);
        helper.assertTrue(
                attachments.contains(PLACEMENTS_KEY, Tag.TAG_LIST),
                "chunk attachments have no " + PLACEMENTS_KEY + " list");
        return attachments.getList(PLACEMENTS_KEY, Tag.TAG_COMPOUND);
    }

    private static List<CompoundTag> entriesFor(ListTag list, PlacementPos center) {
        List<CompoundTag> matches = new ArrayList<>();
        for (Tag entry : list) {
            CompoundTag compound = (CompoundTag) entry;
            if (compound.getInt("x") == center.x()
                    && compound.getInt("y") == center.y()
                    && compound.getInt("z") == center.z()) {
                matches.add(compound);
            }
        }
        return matches;
    }

    private static ProtoChunk readChunk(ServerLevel level, ChunkPos pos, CompoundTag tag) {
        return ChunkSerializer.read(
                level,
                level.getPoiManager(),
                new RegionStorageInfo(
                        level.getServer().getWorldData().getLevelName(), level.dimension(), "chunk"),
                pos,
                tag);
    }

    // Exact filter to this test's centers: the batch shares chunk columns with other suites'
    // floating fixtures, so a chunk-wide record count would race their placements.
    private static List<BlockPlacement> recordsAt(List<BlockPlacement> stored, PlacementPos... centers) {
        Set<PlacementPos> wanted = Set.of(centers);
        List<BlockPlacement> filtered = new ArrayList<>();
        for (BlockPlacement placement : stored) {
            if (wanted.contains(placement.center())) {
                filtered.add(placement);
            }
        }
        return filtered;
    }
}

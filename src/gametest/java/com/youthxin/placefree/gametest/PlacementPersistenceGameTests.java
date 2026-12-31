package com.youthxin.placefree.gametest;

import com.mojang.authlib.GameProfile;
import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementGeometryUpgradePayload;
import com.youthxin.placefree.placement.PlacementOutline;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.AttachmentHolder;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.SyncAttachmentsPayload;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

/**
 * Issue 05 placement persistence: drives the real chunk NBT codec (ChunkSerializer) through
 * write, repeated reads and ProtoChunk-to-LevelChunk promotion, observing only the public
 * storage snapshot. Breaking persists a remembered outline at the removed center; the real
 * record never resurrects, and clearing the outlines empties the attachment.
 *
 * <p>The batch layout puts several test structures into one 16x16 chunk column, so the shared
 * chunk's storage also holds other tests' records: assertions filter to this test's own centers
 * and compare exact lists (order and multiplicity included), never a loose contains. The
 * empty-layer test runs in an isolated chunk column far from the batch, where whole-list
 * equality is valid.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementPersistenceGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final String PLACEMENTS_KEY = "placefree:block_placements";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;
    private static final int ISOLATION_OFFSET = 4096;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);
    private static final double HIT_X_FRACTION = 0.31;
    private static final double HIT_Z_FRACTION = 0.19;

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void placement_roundtrips_through_chunk_nbt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setYRot(0.0F);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Hand-computed 1/64 offsets for the centered (0.5, 0.5) top-face hit:
        // round(0.5 * 64) = 32, round(1.5 * 64) = 96.
        PlacementPos furnaceCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos stoneCenter = handComputedCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, furnaceCenter);
        BlockState furnaceState =
                Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.FACING, Direction.NORTH);
        BlockPlacement stone = new BlockPlacement(stoneCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);

        chunk.setUnsaved(false);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.FURNACE));
        Optional<Placement> placedFurnace = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(placedFurnace.isPresent(), "creative furnace placement was rejected");
        BlockPlacement furnace = (BlockPlacement) placedFurnace.orElseThrow();
        List<BlockPlacement> expected = List.of(furnace, stone);
        helper.assertTrue(chunk.isUnsaved(), "placement must mark the chunk unsaved");

        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        Optional<Placement> placedStone = PlacementService.place(
                level,
                player,
                InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION),
                0.0,
                PlacementTransform.IDENTITY,
                PlacementForm.BLOCK);
        helper.assertTrue(placedStone.isPresent(), "creative stone placement was rejected");

        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE, 5));
        Optional<Placement> placedApple = PlacementService.place(
                level,
                player,
                InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, 0.71, 0.73),
                0.0,
                new PlacementTransform(PlacementRotation.IDENTITY, 2.0F),
                PlacementForm.ITEM);
        helper.assertTrue(placedApple.isPresent(), "creative apple placement was rejected");
        PlacementPos appleCenter = placedApple.get().center();
        helper.assertTrue(
                player.getMainHandItem().isEmpty(),
                "item placement must consume the actual stack count");
        List<BlockPlacement> stored = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                recordsAt(stored, furnaceCenter, stoneCenter).equals(expected),
                "expected exactly the two placements in insertion order, got " + stored);

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> furnaceEntries = entriesFor(list, furnaceCenter);
        helper.assertTrue(
                furnaceEntries.size() == 1,
                "expected exactly one furnace NBT entry, got " + furnaceEntries.size());
        assertStateName(helper, furnaceEntries.get(0), "minecraft:furnace");
        CompoundTag furnaceStateTag = furnaceEntries.get(0).getCompound("state");
        helper.assertTrue(
                furnaceStateTag.getCompound("Properties").getString("facing").equals("north"),
                "expected the furnace NBT state to face north, got " + furnaceStateTag);
        List<CompoundTag> stoneEntries = entriesFor(list, stoneCenter);
        helper.assertTrue(
                stoneEntries.size() == 1,
                "expected exactly one stone NBT entry, got " + stoneEntries.size());
        assertStateName(helper, stoneEntries.get(0), "minecraft:stone");

        List<CompoundTag> appleEntries = entriesFor(list, appleCenter);
        helper.assertTrue(
                appleEntries.size() == 1,
                "expected exactly one apple NBT entry, got " + appleEntries.size());
        CompoundTag appleItemTag = appleEntries.get(0).getCompound("item");
        helper.assertTrue(
                appleItemTag.getString("id").equals("minecraft:apple") && appleItemTag.getInt("count") == 5,
                "expected the apple NBT entry to carry item id and count 5, got " + appleItemTag);

        ChunkPos chunkPos = chunk.getPos();
        ProtoChunk restored = readChunk(level, chunkPos, tag);
        ItemPlacement restoredApple = null;
        for (Placement placement : PlacementStorage.existing(restored).orElseThrow().placements()) {
            if (placement instanceof ItemPlacement item && item.center().equals(appleCenter)) {
                restoredApple = item;
            }
        }
        helper.assertTrue(
                restoredApple != null
                        && restoredApple.count() == 5
                        && restoredApple.stack().is(Items.APPLE)
                        && restoredApple.transform().scale() == 2.0F,
                "chunk NBT must restore the item stack count and scale, got " + restoredApple);
        assertRestoredEquals(helper, restored, expected, "the first read", furnaceCenter, stoneCenter);
        ProtoChunk reread = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, reread, expected, "the repeated read", furnaceCenter, stoneCenter);
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertRestoredEquals(
                helper, promoted, expected, "the ProtoChunk-to-LevelChunk promotion", furnaceCenter, stoneCenter);

        // No anchor block or host cell: the placement cell stays air and the support stone
        // is untouched, both in the restored chunk and in the live level.
        helper.assertTrue(
                restored.getBlockState(supportAbs.above()).isAir(),
                "the placement cell must stay air in the restored chunk, got "
                        + restored.getBlockState(supportAbs.above()));
        helper.assertTrue(
                restored.getBlockState(supportAbs).is(Blocks.STONE),
                "the template support stone must survive the roundtrip, got "
                        + restored.getBlockState(supportAbs));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void removed_placement_does_not_resurrect(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // The furnace target shares the support stone's cell; the stone bystander sits two
        // blocks above it, in the same chunk and out of the first aim ray.
        PlacementPos targetCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos bystanderCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                (supportAbs.getY() + 2) * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, targetCenter);
        BlockPlacement target = new BlockPlacement(targetCenter, Blocks.FURNACE.defaultBlockState());
        BlockPlacement bystander = new BlockPlacement(bystanderCenter, Blocks.STONE.defaultBlockState());
        PlacementStorage.of(chunk).add(target);
        PlacementStorage.of(chunk).add(bystander);

        // Look straight down the center column from above the shared cell: the vanilla pick
        // lands on the support stone's top face at exactly the placement's top face (a
        // distance tie the placement must win).
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult vanillaHit = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanillaHit instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(supportAbs),
                "expected the vanilla pick to hit the support stone, got " + vanillaHit);

        chunk.setUnsaved(false);
        Optional<Placement> broken = PlacementService.startBreaking(level, player);
        helper.assertTrue(
                broken.isPresent() && broken.get().equals(target),
                "creative break did not commit the pointed furnace placement");
        helper.assertTrue(chunk.isUnsaved(), "removal must mark the chunk unsaved");
        List<BlockPlacement> afterBreak = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                recordsAt(afterBreak, targetCenter, bystanderCenter).equals(List.of(bystander)),
                "expected exactly the stone bystander to survive, got " + afterBreak);

        ChunkPos chunkPos = chunk.getPos();
        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        // Spec §4 default remember: the break removes the real record but persists a
        // remembered outline at the same center; only that outline entry may appear there.
        List<CompoundTag> targetEntries = entriesFor(list, targetCenter);
        helper.assertTrue(
                targetEntries.size() == 1,
                "expected exactly one remembered outline entry at the broken center, got "
                        + targetEntries.size());
        assertOutlineEntry(helper, targetEntries.get(0), "minecraft:furnace");
        List<CompoundTag> survivorEntries = entriesFor(list, bystanderCenter);
        helper.assertTrue(
                survivorEntries.size() == 1,
                "expected exactly one surviving bystander NBT entry, got " + survivorEntries.size());
        assertRealEntry(helper, survivorEntries.get(0), "minecraft:stone");
        ProtoChunk firstRead = readChunk(level, chunkPos, tag);
        assertRestoredEquals(
                helper, firstRead, List.of(bystander), "the first read",
                targetCenter, bystanderCenter);
        assertRestoredOutline(helper, firstRead, targetCenter, "the first read");
        assertRestoredEquals(
                helper, readChunk(level, chunkPos, tag), List.of(bystander), "the repeated read",
                targetCenter, bystanderCenter);

        // Break the bystander from inside its own cell: the eye sits in the collision-free
        // placement, a distance-0 hit (the arena's barrier lid shares the cell but never wins).
        chunk.setUnsaved(false);
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 2.5 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        player.setYHeadRot(player.getYRot());
        Optional<Placement> brokenBystander = PlacementService.startBreaking(level, player);
        helper.assertTrue(
                brokenBystander.isPresent() && brokenBystander.get().equals(bystander),
                "creative break did not commit the stone bystander");
        helper.assertTrue(chunk.isUnsaved(), "the last removal must mark the chunk unsaved");

        CompoundTag outlined = ChunkSerializer.write(level, chunk);
        ListTag outlinedList = placementsList(helper, outlined);
        List<CompoundTag> targetOutlines = entriesFor(outlinedList, targetCenter);
        List<CompoundTag> bystanderOutlines = entriesFor(outlinedList, bystanderCenter);
        helper.assertTrue(
                targetOutlines.size() == 1 && bystanderOutlines.size() == 1,
                "each broken center must keep exactly one outline entry, got "
                        + targetOutlines.size() + " and " + bystanderOutlines.size());
        assertOutlineEntry(helper, targetOutlines.get(0), "minecraft:furnace");
        assertOutlineEntry(helper, bystanderOutlines.get(0), "minecraft:stone");
        ProtoChunk outlinedChunk = readChunk(level, chunkPos, outlined);
        assertRestoredEquals(
                helper, outlinedChunk, List.of(), "the outlined read", targetCenter, bystanderCenter);

        // Clearing both remembered outlines removes every entry at the broken centers. The
        // batch chunk is shared with other tests' records, so whole-layer emptiness belongs to
        // the isolated empty-layer test; here assertions stay filtered to this test's centers.
        PlacementStorage storage = PlacementStorage.of(chunk);
        PlacementOutline targetOutline = storage.outlineAt(targetCenter).orElse(null);
        PlacementOutline bystanderOutline = storage.outlineAt(bystanderCenter).orElse(null);
        helper.assertTrue(
                targetOutline != null && bystanderOutline != null,
                "both remembered outlines must survive the breaks");
        chunk.setUnsaved(false);
        helper.assertTrue(
                storage.removeOutline(targetOutline), "the target outline must be clearable");
        helper.assertTrue(
                storage.removeOutline(bystanderOutline), "the bystander outline must be clearable");
        helper.assertTrue(chunk.isUnsaved(), "clearing outlines must mark the chunk unsaved");
        CompoundTag emptied = ChunkSerializer.write(level, chunk);
        ListTag emptedList = placementsListOrNull(emptied);
        helper.assertTrue(
                emptedList == null
                        || (entriesFor(emptedList, targetCenter).isEmpty()
                                && entriesFor(emptedList, bystanderCenter).isEmpty()),
                "no entry may remain at either broken center after clearing the outlines");
        ProtoChunk emptiedChunk = readChunk(level, chunkPos, emptied);
        assertRestoredEquals(
                helper, emptiedChunk, List.of(), "the emptied read", targetCenter, bystanderCenter);
        Optional<PlacementStorage> emptiedStorage = PlacementStorage.existing(emptiedChunk);
        helper.assertTrue(
                emptiedStorage.flatMap(layer -> layer.outlineAt(targetCenter)).isEmpty()
                        && emptiedStorage.flatMap(layer -> layer.outlineAt(bystanderCenter)).isEmpty(),
                "the emptied read must not restore an outline at either broken center");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void empty_layer_writes_no_attachment(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        // An isolated chunk column far from the batch: no other test can place into it, so
        // whole-list equality and the absent attachment key are valid assertions here.
        BlockPos supportAbs = helper.absolutePos(SUPPORT).offset(ISOLATION_OFFSET, 0, ISOLATION_OFFSET);
        level.getChunk(supportAbs);
        level.setBlock(supportAbs, Blocks.STONE.defaultBlockState(), 3);
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, center);

        // Seed the furnace directly (the removal test's shared-cell pattern). Spec §4 default
        // remember: the break leaves a remembered outline whatever the record's marker says,
        // so the layer only empties after that outline is cleared too.
        BlockPlacement furnace = new BlockPlacement(center, Blocks.FURNACE.defaultBlockState());
        PlacementStorage.of(chunk).add(furnace);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().equals(List.of(furnace)),
                "the isolated chunk must hold exactly the one placement, got "
                        + PlacementStorage.of(chunk).blockSnapshot());

        // Same shared-cell aim as the removal test: the vanilla pick ties the placement's top
        // face and the placement must win.
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        player.setYHeadRot(player.getYRot());
        HitResult vanillaHit = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanillaHit instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(supportAbs),
                "expected the vanilla pick to hit the isolated support stone, got " + vanillaHit);

        chunk.setUnsaved(false);
        Optional<Placement> broken = PlacementService.startBreaking(level, player);
        helper.assertTrue(
                broken.isPresent() && broken.get().equals(furnace),
                "creative break did not commit the isolated furnace placement");
        helper.assertTrue(chunk.isUnsaved(), "removal must mark the chunk unsaved");

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> entries = entriesFor(list, center);
        helper.assertTrue(
                entries.size() == 1,
                "the break must persist exactly one remembered outline entry, got " + entries.size());
        assertOutlineEntry(helper, entries.get(0), "minecraft:furnace");
        ProtoChunk outlinedChunk = readChunk(level, chunk.getPos(), tag);
        assertRestoredEquals(helper, outlinedChunk, List.of(), "the outlined read", center);
        assertRestoredOutline(helper, outlinedChunk, center, "the outlined read");

        // Clear the remembered outline: only the fully empty layer omits the attachment key.
        PlacementStorage storage = PlacementStorage.of(chunk);
        PlacementOutline outline = storage.outlineAt(center).orElse(null);
        helper.assertTrue(outline != null, "the break must leave a remembered outline");
        chunk.setUnsaved(false);
        helper.assertTrue(storage.removeOutline(outline), "the outline must be clearable");
        helper.assertTrue(chunk.isUnsaved(), "clearing the outline must mark the chunk unsaved");
        CompoundTag emptied = ChunkSerializer.write(level, chunk);
        helper.assertTrue(
                !emptied.getCompound(AttachmentHolder.ATTACHMENTS_NBT_KEY).contains(PLACEMENTS_KEY),
                "an empty placement layer must not write the attachment key");
        helper.assertTrue(
                PlacementStorage.existing(readChunk(level, chunk.getPos(), emptied)).isEmpty(),
                "the emptied chunk NBT must not restore a placement attachment");
        helper.assertTrue(
                level.getBlockState(supportAbs).is(Blocks.STONE),
                "the isolated support stone must survive, got " + level.getBlockState(supportAbs));
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void depth_offset_center_roundtrips_through_chunk_nbt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setYRot(0.0F);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Hand-computed 1/64 center for the shared (0.31, 1.0, 0.19) UP hit with depth 0.125 =
        // 8/64: x round(0.31*64) = 20, z round(0.19*64) = 12, y round((1.5 + 0.125)*64) = 104 (the
        // flush 96 + 8). Only the structure's absolute origin is added at runtime; the
        // quantization itself is never recomputed from the production algorithm.
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 104,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
        LevelChunk chunk = loadedChunk(helper, center);
        BlockPlacement expected = new BlockPlacement(center, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);

        chunk.setUnsaved(false);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        Optional<Placement> placed = PlacementService.place(
                level,
                player,
                InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION),
                0.125,
                PlacementTransform.IDENTITY,
                PlacementForm.BLOCK);
        helper.assertTrue(placed.isPresent(), "the depth-offset stone placement was rejected");
        helper.assertTrue(chunk.isUnsaved(), "placement must mark the chunk unsaved");
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(List.of(expected)),
                "expected exactly the depth-offset record, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center));

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> entries = entriesFor(list, center);
        helper.assertTrue(
                entries.size() == 1,
                "expected exactly one depth-offset NBT entry, got " + entries.size());
        assertStateName(helper, entries.get(0), "minecraft:stone");

        ChunkPos chunkPos = chunk.getPos();
        ProtoChunk restored = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, restored, List.of(expected), "the first read", center);
        assertRestoredEquals(
                helper, readChunk(level, chunkPos, tag), List.of(expected), "the repeated read", center);
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertRestoredEquals(
                helper, promoted, List.of(expected), "the ProtoChunk-to-LevelChunk promotion", center);

        // The offset center sits 104/64 = 1.625 above the support corner, inside the cell above it:
        // no anchor block or host cell is written, so that cell stays air and the support stone
        // survives, both in the restored chunk and in the live level.
        helper.assertTrue(
                restored.getBlockState(supportAbs.above()).isAir(),
                "the placement cell must stay air in the restored chunk, got "
                        + restored.getBlockState(supportAbs.above()));
        helper.assertTrue(
                restored.getBlockState(supportAbs).is(Blocks.STONE),
                "the template support stone must survive the roundtrip, got "
                        + restored.getBlockState(supportAbs));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void rotated_placement_roundtrips_through_chunk_nbt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setYRot(0.0F);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Hand-computed 1/64 center for the centered (0.5, 1.0, 0.5) UP-face hit (issue 11). The
        // rotated (15, 30, 45) box's support along UP is 0.5 * (|X.y| + |Y.y| + |Z.y|) for
        // R = Rz(45) * Ry(30) * Rx(15), with c45 = 0.70710678:
        //   X.y = cos30 * c45 = 0.61237244,
        //   Y.y = c45 * (cos15 + sin15 * sin30) = 0.77451905,
        //   Z.y = c45 * (cos15 * sin30 - sin15) = 0.15849365,
        // so support = 0.77269257 and y round((1.0 + 0.77269257) * 64) = round(113.452) = 113.
        // The identity record at depth 17/64 = 0.265625 lands on the same lattice cell:
        // y round((1.5 + 0.265625) * 64) = 113. Both share center units (32, 113, 32); x/z stay
        // 32. Only the structure's absolute origin is added at runtime; the quantization is never
        // recomputed from the production algorithm.
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 113,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementTransform rotatedTransform =
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 1.0F);
        BlockPlacement rotated =
                new BlockPlacement(center, Blocks.STONE.defaultBlockState(), rotatedTransform, true);
        BlockPlacement identity = new BlockPlacement(center, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);
        List<BlockPlacement> expected = List.of(rotated, identity);

        chunk.setUnsaved(false);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        Optional<Placement> placedRotated = PlacementService.place(
                level,
                player,
                InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, 0.5, 0.5),
                0.0,
                rotatedTransform,
                PlacementForm.BLOCK);
        helper.assertTrue(placedRotated.isPresent(), "the rotated stone placement was rejected");
        helper.assertTrue(
                placedRotated.get().equals(rotated),
                "expected the rotated record " + rotated + ", got " + placedRotated.get());
        Optional<Placement> placedIdentity = PlacementService.place(
                level,
                player,
                InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, 0.5, 0.5),
                0.265625,
                PlacementTransform.IDENTITY,
                PlacementForm.BLOCK);
        helper.assertTrue(
                placedIdentity.isPresent(), "the identity depth-offset stone placement was rejected");
        helper.assertTrue(
                placedIdentity.get().equals(identity),
                "expected the identity record " + identity + ", got " + placedIdentity.get());
        helper.assertTrue(chunk.isUnsaved(), "placement must mark the chunk unsaved");
        // Storage allows duplicate centers: both records share (32, 113, 32) and must survive in
        // insertion order with multiplicity, never collapsed to one.
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(expected),
                "expected exactly the rotated and identity records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center));

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> entries = entriesFor(list, center);
        helper.assertTrue(
                entries.size() == 2,
                "expected exactly two same-center NBT entries, got " + entries.size());
        // Insertion order: the rotated entry carries the snapped angles; the identity entry omits
        // them entirely so pre-08 saves stay byte-identical.
        CompoundTag rotatedEntry = entries.get(0);
        assertStateName(helper, rotatedEntry, "minecraft:stone");
        helper.assertTrue(
                rotatedEntry.getFloat("rotationX") == 15.0F
                        && rotatedEntry.getFloat("rotationY") == 30.0F
                        && rotatedEntry.getFloat("rotationZ") == 45.0F,
                "expected the rotated NBT entry to carry rotationX/Y/Z = 15/30/45, got " + rotatedEntry);
        CompoundTag identityEntry = entries.get(1);
        assertStateName(helper, identityEntry, "minecraft:stone");
        helper.assertTrue(
                !identityEntry.contains("rotationX")
                        && !identityEntry.contains("rotationY")
                        && !identityEntry.contains("rotationZ"),
                "the identity NBT entry must omit every rotation key, got " + identityEntry);

        ChunkPos chunkPos = chunk.getPos();
        ProtoChunk restored = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, restored, expected, "the first read", center);
        assertRestoredEquals(
                helper, readChunk(level, chunkPos, tag), expected, "the repeated read", center);
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertRestoredEquals(
                helper, promoted, expected, "the ProtoChunk-to-LevelChunk promotion", center);

        // No anchor block or host cell: the shared placement cell stays air and the support stone
        // is untouched, both in the restored chunk and in the live level.
        helper.assertTrue(
                restored.getBlockState(supportAbs.above()).isAir(),
                "the placement cell must stay air in the restored chunk, got "
                        + restored.getBlockState(supportAbs.above()));
        helper.assertTrue(
                restored.getBlockState(supportAbs).is(Blocks.STONE),
                "the template support stone must survive the roundtrip, got "
                        + restored.getBlockState(supportAbs));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void item_geometry_roundtrips_through_chunk_nbt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setYRot(0.0F);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Float-exact half extents (1/4 x 1/8 x 1/16) so NBT's float storage round-trips the
        // snapshot exactly and ItemPlacement.equals can compare the restored record unchanged.
        ItemGeometry measuredGeometry = new ItemGeometry(new Vec3(0.25, 0.125, 0.0625), 1.0F);

        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE));
        Optional<Placement> placedMeasured = PlacementService.place(
                level,
                player,
                InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, 0.71, 0.73),
                0.0,
                PlacementTransform.IDENTITY,
                PlacementForm.ITEM,
                measuredGeometry);
        helper.assertTrue(placedMeasured.isPresent(), "the measured apple placement was rejected");
        helper.assertTrue(
                placedMeasured.get() instanceof ItemPlacement measuredItem
                        && measuredGeometry.equals(measuredItem.geometry()),
                "expected the measured apple to store its geometry snapshot, got " + placedMeasured.get());

        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE));
        Optional<Placement> placedLegacy = PlacementService.place(
                level,
                player,
                InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, 0.31, 0.19),
                0.0,
                PlacementTransform.IDENTITY,
                PlacementForm.ITEM);
        helper.assertTrue(placedLegacy.isPresent(), "the legacy apple placement was rejected");
        helper.assertTrue(
                placedLegacy.get() instanceof ItemPlacement legacyItem && legacyItem.geometry() == null,
                "expected the legacy apple to keep the legacy box, got " + placedLegacy.get());

        ItemPlacement measured = (ItemPlacement) placedMeasured.get();
        ItemPlacement legacy = (ItemPlacement) placedLegacy.get();
        LevelChunk chunk = loadedChunk(helper, measured.center());

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> measuredEntries = entriesFor(list, measured.center());
        List<CompoundTag> legacyEntries = entriesFor(list, legacy.center());
        helper.assertTrue(
                measuredEntries.size() == 1,
                "expected exactly one measured apple NBT entry, got " + measuredEntries.size());
        helper.assertTrue(
                legacyEntries.size() == 1,
                "expected exactly one legacy apple NBT entry, got " + legacyEntries.size());
        CompoundTag measuredEntry = measuredEntries.get(0);
        helper.assertTrue(
                measuredEntry.contains("geometry", Tag.TAG_COMPOUND),
                "the measured apple NBT entry must carry a geometry compound, got " + measuredEntry);
        CompoundTag geometryTag = measuredEntry.getCompound("geometry");
        helper.assertTrue(
                geometryTag.getFloat("x") == 0.25F
                        && geometryTag.getFloat("y") == 0.125F
                        && geometryTag.getFloat("z") == 0.0625F
                        && geometryTag.getFloat("unit") == 1.0F,
                "expected geometry floats 0.25/0.125/0.0625/1.0, got " + geometryTag);
        helper.assertTrue(
                !legacyEntries.get(0).contains("geometry"),
                "the legacy apple NBT entry must omit geometry, got " + legacyEntries.get(0));

        ChunkPos chunkPos = chunk.getPos();
        ProtoChunk restored = readChunk(level, chunkPos, tag);
        assertItemRestored(helper, restored, measured, "the measured apple's first read");
        assertItemRestored(helper, restored, legacy, "the legacy apple's first read");
        ProtoChunk reread = readChunk(level, chunkPos, tag);
        assertItemRestored(helper, reread, measured, "the measured apple's repeated read");
        assertItemRestored(helper, reread, legacy, "the legacy apple's repeated read");
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertItemRestored(helper, promoted, measured, "the measured apple's chunk promotion");
        assertItemRestored(helper, promoted, legacy, "the legacy apple's chunk promotion");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void geometry_upgrade_persists_without_repeating(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // A center offset no other test in the shared chunk uses; all assertions filter to it.
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 48,
                supportAbs.getY() * UNITS_PER_BLOCK + 160,
                supportAbs.getZ() * UNITS_PER_BLOCK + 48);
        LevelChunk chunk = loadedChunk(helper, center);
        ServerPlayer player = loginUpgradePlayer(helper, supportAbs);

        ItemGeometry legacyGeometry = new ItemGeometry(new Vec3(0.125, 0.25, 0.0625), 1.0F);
        PlacementTransform transform =
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 2.0F);
        ItemPlacement original = new ItemPlacement(
                center, new ItemStack(Items.APPLE, 5), transform, legacyGeometry, true);
        PlacementStorage.of(chunk).add(original);

        // Fixed binary-exact test geometry: never calls the client ItemModelEngine, and NBT
        // float storage round-trips the snapshot without double rounding drift.
        ItemGeometry.PickQuad quad = new ItemGeometry.PickQuad(
                new Vec3(-0.25, -0.125, 0.0), new Vec3(0.25, -0.125, 0.0),
                new Vec3(0.25, 0.125, 0.0), new Vec3(-0.25, 0.125, 0.0));
        ItemGeometry upgradedGeometry = new ItemGeometry(
                new Vec3(0.25, 0.125, 0.0625), 1.0F, List.of(quad), ItemGeometry.CURRENT_REVISION);
        ItemPlacement expected = new ItemPlacement(
                original.center(), original.stack(), original.transform(),
                upgradedGeometry, original.rememberOutline());
        PlacementGeometryUpgradePayload payload =
                new PlacementGeometryUpgradePayload(original, upgradedGeometry);

        CompoundTag legacyTag = ChunkSerializer.write(level, chunk);
        List<CompoundTag> legacyEntries = entriesFor(placementsList(helper, legacyTag), center);
        helper.assertTrue(
                legacyEntries.size() == 1
                        && legacyEntries.get(0).contains("geometry", Tag.TAG_COMPOUND)
                        && legacyEntries.get(0).getCompound("geometry").getInt("revision")
                                == ItemGeometry.LEGACY_REVISION
                        && !legacyEntries.get(0).getCompound("geometry").contains("revision"),
                "legacy apple NBT must start at revision 0 without a revision key, got " + legacyEntries);

        Optional<Placement> upgraded = PlacementService.upgradeGeometry(level, player, payload);
        helper.assertTrue(
                upgraded.isPresent() && upgraded.get().equals(expected),
                "in-reach legacy geometry upgrade was rejected or rebuilt wrong: " + upgraded);
        ItemPlacement storedUpgraded = itemAt(chunk, center).orElseThrow();
        assertItemRestored(helper, chunk, expected, "the live upgraded chunk");
        assertItemFields(helper, storedUpgraded, original, upgradedGeometry, "live upgrade");

        ChunkPos chunkPos = chunk.getPos();
        CompoundTag tag = ChunkSerializer.write(level, chunk);
        List<CompoundTag> entries = entriesFor(placementsList(helper, tag), center);
        helper.assertTrue(
                entries.size() == 1 && itemRecordsAt(chunk, center).equals(List.of(expected)),
                "expected exactly one upgraded item record at the test center, got entries="
                        + entries.size() + " items=" + itemRecordsAt(chunk, center));
        CompoundTag geometryTag = entries.get(0).getCompound("geometry");
        helper.assertTrue(
                entries.get(0).contains("geometry", Tag.TAG_COMPOUND)
                        && geometryTag.getFloat("x") == 0.25F
                        && geometryTag.getFloat("y") == 0.125F
                        && geometryTag.getFloat("z") == 0.0625F
                        && geometryTag.getFloat("unit") == 1.0F
                        && geometryTag.contains("revision", Tag.TAG_INT)
                        && geometryTag.getInt("revision") == ItemGeometry.CURRENT_REVISION
                        && geometryTag.getList("pickQuads", Tag.TAG_COMPOUND).size() == 1,
                "upgraded NBT must persist current geometry and revision 1, got " + entries.get(0));

        ProtoChunk restored = readChunk(level, chunkPos, tag);
        assertItemRestored(helper, restored, expected, "the upgraded first read");
        assertItemFields(
                helper, itemAt(restored, center).orElseThrow(), original, upgradedGeometry,
                "the upgraded first read");
        helper.assertTrue(
                itemRecordsAt(restored, center).equals(List.of(expected)),
                "the first read must restore exactly one upgraded item at this center");
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertItemRestored(helper, promoted, expected, "the upgraded promotion");

        // After the reload reads above, replaying the legacy original (or naming the current
        // record as its own original) must fail and leave the exact stored instance untouched.
        helper.assertTrue(
                PlacementService.upgradeGeometry(level, player, payload).isEmpty(),
                "replaying the same legacy original after upgrade must be rejected");
        helper.assertTrue(
                PlacementService.upgradeGeometry(
                                level, player,
                                new PlacementGeometryUpgradePayload(storedUpgraded, upgradedGeometry))
                        .isEmpty(),
                "a current-revision original must not re-upgrade current geometry");
        helper.assertTrue(
                itemAt(chunk, center).orElseThrow() == storedUpgraded
                        && itemRecordsAt(chunk, center).equals(List.of(expected)),
                "rejected upgrades must not replace or rewrite the stored record");

        CompoundTag secondTag = ChunkSerializer.write(level, chunk);
        helper.assertTrue(
                entriesFor(placementsList(helper, secondTag), center).equals(entries),
                "rejected repeat upgrade must leave the serialized NBT entries unchanged");
        ProtoChunk secondRead = readChunk(level, chunkPos, secondTag);
        assertItemRestored(helper, secondRead, expected, "the post-replay second read");
        assertItemFields(
                helper, itemAt(secondRead, center).orElseThrow(), original, upgradedGeometry,
                "the post-replay second read");
        helper.assertTrue(
                itemRecordsAt(secondRead, center).equals(List.of(expected)),
                "the second read must still restore exactly one upgraded item at this center");
        assertItemRestored(
                helper, readChunk(level, chunkPos, tag), expected, "the repeated read of the first tag");

        for (ItemPlacement item : itemRecordsAt(chunk, center)) {
            PlacementStorage.of(chunk).remove(item);
        }
        level.getServer().getPlayerList().remove(player);
        helper.succeed();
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

    // Hand-computed 1/64 offsets for the shared (0.31, 0.19) top-face hit:
    // round(0.31 * 64) = 20, round(1.5 * 64) = 96, round(0.19 * 64) = 12.
    // Only the structure's absolute origin is added at runtime; the quantization
    // itself is never recomputed from the production algorithm.
    private static PlacementPos handComputedCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
    }

    private static LevelChunk loadedChunk(GameTestHelper helper, PlacementPos center) {
        ChunkPos chunkPos = new ChunkPos(
                Math.floorDiv(center.x(), UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(center.z(), UNITS_PER_CHUNK_SECTION));
        return helper.getLevel().getChunk(chunkPos.x, chunkPos.z);
    }

    // Exact filter to this test's centers: duplicates and corrupted same-center records fail
    // the list comparison instead of hiding behind a contains check.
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

    private static ListTag placementsListOrNull(CompoundTag tag) {
        CompoundTag attachments = tag.getCompound(AttachmentHolder.ATTACHMENTS_NBT_KEY);
        if (!attachments.contains(PLACEMENTS_KEY, Tag.TAG_LIST)) {
            return null;
        }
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

    private static Optional<ItemPlacement> itemAt(ChunkAccess chunk, PlacementPos center) {
        return PlacementStorage.existing(chunk)
                .flatMap(storage -> storage.placements().stream()
                        .filter(ItemPlacement.class::isInstance)
                        .map(ItemPlacement.class::cast)
                        .filter(item -> item.center().equals(center))
                        .findFirst());
    }

    private static List<ItemPlacement> itemRecordsAt(ChunkAccess chunk, PlacementPos... centers) {
        Set<PlacementPos> wanted = Set.of(centers);
        List<ItemPlacement> filtered = new ArrayList<>();
        for (Placement placement : PlacementStorage.existing(chunk)
                .map(PlacementStorage::placements)
                .orElse(List.of())) {
            if (placement instanceof ItemPlacement item && wanted.contains(item.center())) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    private static void assertItemFields(
            GameTestHelper helper,
            ItemPlacement actual,
            ItemPlacement original,
            ItemGeometry expectedGeometry,
            String label) {
        helper.assertTrue(
                actual.center().equals(original.center())
                        && ItemStack.isSameItemSameComponents(actual.stack(), original.stack())
                        && actual.count() == original.count()
                        && actual.transform().equals(original.transform())
                        && actual.rememberOutline() == original.rememberOutline()
                        && expectedGeometry.equals(actual.geometry())
                        && actual.geometry() != null
                        && actual.geometry().revision() == ItemGeometry.CURRENT_REVISION,
                label + " must change only geometry and keep center/stack/transform/count/"
                        + "rememberOutline, got " + actual);
    }

    private static ServerPlayer loginUpgradePlayer(GameTestHelper helper, BlockPos supportAbs) {
        ServerLevel level = helper.getLevel();
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        GameProfile profile = new GameProfile(UUID.randomUUID(), "geometry-upgrade-test");
        ServerPlayer player =
                new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        // Declare play channels before placeNewPlayer so custom payloads sent during login and
        // upgrade pass the network check even when no packet content is recorded here.
        new EmbeddedChannel(connection);
        ChannelAttributes.getOrCreateCommonChannels(connection, ConnectionProtocol.PLAY)
                .addAll(List.of(SyncAttachmentsPayload.TYPE.id()));
        level.getServer()
                .getPlayerList()
                .placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
        player.setGameMode(GameType.CREATIVE);
        // Feet on the support stone's top face keep the eye well within reach of center.
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.0,
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        player.setYHeadRot(player.getYRot());
        player.setNoGravity(true);
        return player;
    }

    private static void assertItemRestored(
            GameTestHelper helper, ChunkAccess chunk, ItemPlacement expected, String label) {
        ItemPlacement restored = itemAt(chunk, expected.center()).orElse(null);
        helper.assertTrue(
                expected.equals(restored),
                label + " must restore exactly " + expected + ", got " + restored);
    }

    private static void assertOutlineEntry(GameTestHelper helper, CompoundTag entry, String stateName) {
        helper.assertTrue(
                entry.getBoolean("outline") && entry.getBoolean("remembered"),
                "expected a remembered outline entry, got " + entry);
        assertStateName(helper, entry, stateName);
    }

    private static void assertRealEntry(GameTestHelper helper, CompoundTag entry, String stateName) {
        helper.assertTrue(
                !entry.contains("outline"),
                "expected a real placement entry without the outline marker, got " + entry);
        assertStateName(helper, entry, stateName);
    }

    private static void assertRestoredOutline(
            GameTestHelper helper, ChunkAccess chunk, PlacementPos center, String label) {
        PlacementOutline outline = PlacementStorage.existing(chunk)
                .flatMap(storage -> storage.outlineAt(center))
                .orElse(null);
        helper.assertTrue(
                outline != null && outline.remembered(),
                label + " must restore the remembered outline at " + center + ", got " + outline);
    }

    private static void assertStateName(GameTestHelper helper, CompoundTag entry, String stateName) {
        helper.assertTrue(
                entry.getCompound("state").getString("Name").equals(stateName),
                "expected NBT state " + stateName + ", got " + entry.getCompound("state"));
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

    private static void assertRestoredEquals(
            GameTestHelper helper,
            ChunkAccess chunk,
            List<BlockPlacement> expected,
            String label,
            PlacementPos... centers) {
        List<BlockPlacement> restored = PlacementStorage.existing(chunk)
                .map(storage -> recordsAt(storage.blockSnapshot(), centers))
                .orElse(List.of());
        helper.assertTrue(
                restored.equals(expected),
                label + " must restore exactly " + expected + ", got " + restored);
    }
}

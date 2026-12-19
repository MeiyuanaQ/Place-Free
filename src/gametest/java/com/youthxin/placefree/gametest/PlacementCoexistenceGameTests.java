package com.youthxin.placefree.gametest;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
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

/**
 * Issue 07 coexistence and irregular surfaces: several free placements plus a vanilla block share
 * one cell, breaking one co-located record leaves the others and the vanilla block untouched, and
 * slab/stair/fence tops are picked through their real shapes (vanilla's pick uses the outline
 * shape, which for a fence is shorter than its collision shape). Observes only the public
 * storage snapshot and the vanilla grid; never recomputes quantization from the production code.
 *
 * <p>Arena note: the template is [1,2,1] with its stone at relative SUPPORT=(0,1,0). The vanilla
 * framework encases every skyAccess=false structure (StructureUtils.encaseStructure) in barrier
 * walls and a barrier LID at the top of the structure bounds, relative (0,3,0) = supportY+2. The
 * cell above SUPPORT.above() is therefore the lid, not air, and a downward aim must stay below
 * supportY+2 to reach the support instead of the lid.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementCoexistenceGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final String PLACEMENTS_KEY = "placefree:block_placements";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);

    // Shared fractional top-face hits on the SUPPORT stone, as in the sibling suites.
    private static final double HIT_X_FRACTION = 0.31;
    private static final double HIT_Z_FRACTION = 0.19;
    private static final double SECOND_HIT_X_FRACTION = 0.8;
    private static final double SECOND_HIT_Z_FRACTION = 0.7;

    // Downward aim eye height for the irregular-surface tests: above every pick top (slab +0.5,
    // stair +1.0, fence outline +1.0) but below the arena barrier lid at supportY+2, so the
    // vanilla pick reaches the support's real shape instead of the lid.
    private static final double SHAPE_EYE_OFFSET = 1.9;

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void multiple_placements_and_vanilla_block_coexist_in_one_cell(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // A vanilla stone occupies cell C = SUPPORT.above(); both placements anchor in that same C.
        helper.setBlock(SUPPORT.above(), Blocks.STONE);
        BlockState aboveCellBefore = helper.getBlockState(SUPPORT.above().above());

        PlacementPos center1 = firstCenter(supportAbs);
        PlacementPos center2 = secondCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center1);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed1 = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        Optional<Placement> placed2 = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, SECOND_HIT_X_FRACTION, SECOND_HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed1.isPresent(), "the first coexisting placement was rejected");
        helper.assertTrue(placed2.isPresent(), "the second coexisting placement was rejected");
        helper.assertTrue(
                placed1.get().center().equals(center1),
                "expected first center " + center1 + ", got " + placed1.get().center());
        helper.assertTrue(
                placed2.get().center().equals(center2),
                "expected second center " + center2 + ", got " + placed2.get().center());
        List<BlockPlacement> after = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                after.size() == before + 2,
                "expected exactly two new placements, got " + (after.size() - before));
        helper.assertTrue(
                recordsAt(after, center1, center2).equals(List.of(placed1.get(), placed2.get())),
                "expected both coexisting records in insertion order, got " + after);
        // The vanilla stone in C and the support stone are untouched; placement writes no grid block.
        helper.assertBlockPresent(Blocks.STONE, SUPPORT.above());
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        // The cell above C is the arena barrier lid; assert it is unchanged (no grid writes there).
        helper.assertTrue(
                helper.getBlockState(SUPPORT.above().above()).equals(aboveCellBefore),
                "placement must not write the grid above C, expected " + aboveCellBefore
                        + ", got " + helper.getBlockState(SUPPORT.above().above()));
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void breaking_one_coexisting_placement_keeps_the_other_and_the_vanilla_block(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        helper.setBlock(SUPPORT.above(), Blocks.STONE);
        // Same two co-located records as the coexistence test; the first is the break target.
        PlacementPos center1 = firstCenter(supportAbs);
        PlacementPos center2 = secondCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center1);
        Optional<Placement> placed1 = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        Optional<Placement> placed2 = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, SECOND_HIT_X_FRACTION, SECOND_HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(placed1.isPresent() && placed2.isPresent(), "coexistence setup was rejected");
        BlockPlacement target = (BlockPlacement) placed1.get();
        BlockPlacement survivor = (BlockPlacement) placed2.get();
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        // Aim straight down at the FIRST placement's center x/z (20/64, 12/64) from inside cell C,
        // above the support and below the barrier lid. The eye sits inside the first placement's
        // box (a distance-0 containment hit); the second box misses this ray by 1/64 on z, so
        // the aimed record wins.
        player.moveTo(
                supportAbs.getX() + 20.0 / UNITS_PER_BLOCK,
                supportAbs.getY() + 1.4 - player.getEyeHeight(),
                supportAbs.getZ() + 12.0 / UNITS_PER_BLOCK,
                180.0F,
                90.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());

        Optional<Placement> broken = PlacementService.startBreaking(level, player);

        helper.assertTrue(
                broken.isPresent() && broken.get().equals(target),
                "creative break did not commit the aimed first placement, got " + broken);
        List<BlockPlacement> after = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                after.size() == before - 1,
                "expected exactly one removal, got " + (before - after.size()));
        helper.assertTrue(!after.contains(target), "the broken placement is still stored");
        helper.assertTrue(after.contains(survivor), "the second coexisting placement was removed");
        // The co-located vanilla stone in C and the support stone survive the break untouched.
        helper.assertBlockPresent(Blocks.STONE, SUPPORT.above());
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void slab_top_hit_uses_real_collision_shape(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Bottom oak slab: collision top at supportY+0.5, not the full-cube supportY+1.0.
        helper.setBlock(SUPPORT, Blocks.OAK_SLAB.defaultBlockState());
        pickShapeTop(helper, player, supportAbs, 0.5, 0.5, 0.5);

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the slab-top placement was rejected");
        // Hand-computed center for the slab top hit (sx+0.5, sy+0.5, sz+0.5), Direction.UP:
        // round(0.5*64)=32, round((0.5+0.5)*64)=64, round(0.5*64)=32.
        PlacementPos expected = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 64,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected slab center " + expected + ", got " + placed.get().center());
        helper.assertBlockPresent(Blocks.OAK_SLAB, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void stair_top_hit_uses_real_collision_shape(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Stone stairs default FACING NORTH: the full-height back half is z in [0,0.5], top at
        // supportY+1.0. Aim z+0.25 to land on that back half rather than the lower front step.
        helper.setBlock(SUPPORT, Blocks.STONE_STAIRS.defaultBlockState());
        pickShapeTop(helper, player, supportAbs, 0.5, 0.25, 1.0);

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the stair-top placement was rejected");
        // Hand-computed center for the stair top hit (sx+0.5, sy+1.0, sz+0.25), Direction.UP:
        // round(0.5*64)=32, round((1.0+0.5)*64)=96, round(0.25*64)=16.
        PlacementPos expected = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 16);
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected stair center " + expected + ", got " + placed.get().center());
        helper.assertBlockPresent(Blocks.STONE_STAIRS, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void fence_top_hit_uses_real_shape(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Oak fence post: x/z in [0.375,0.625]. Entity.pick clips ClipContext.Block.OUTLINE, and
        // FenceBlock's outline shape (shapeByIndex) post height is 16/16=1.0, while its collision
        // shape (collisionShapeByIndex) is 24/16=1.5. The vanilla pick therefore strikes the fence
        // at supportY+1.0, and the ray-entry placement derives from that outline top.
        helper.setBlock(SUPPORT, Blocks.OAK_FENCE.defaultBlockState());
        pickShapeTop(helper, player, supportAbs, 0.5, 0.5, 1.0);

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the fence-top placement was rejected");
        // Hand-computed center for the fence outline top hit (sx+0.5, sy+1.0, sz+0.5), Direction.UP:
        // round(0.5*64)=32, round((1.0+0.5)*64)=96, round(0.5*64)=32.
        PlacementPos expected = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected fence center " + expected + ", got " + placed.get().center());
        helper.assertBlockPresent(Blocks.OAK_FENCE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void coexisting_records_roundtrip_through_chunk_nbt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setYRot(0.0F);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // A vanilla stone shares cell C with the two distinct-center placement records.
        helper.setBlock(SUPPORT.above(), Blocks.STONE);
        PlacementPos center1 = firstCenter(supportAbs);
        PlacementPos center2 = secondCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center1);
        // Service placements carry rememberOutline=true, so the expected records must too.
        BlockPlacement record1 = new BlockPlacement(center1, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);
        BlockPlacement record2 = new BlockPlacement(center2, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);
        List<BlockPlacement> expected = List.of(record1, record2);

        chunk.setUnsaved(false);
        Optional<Placement> placed1 = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        Optional<Placement> placed2 = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, SECOND_HIT_X_FRACTION, SECOND_HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(placed1.isPresent() && placed2.isPresent(), "coexistence setup was rejected");
        helper.assertTrue(chunk.isUnsaved(), "placement must mark the chunk unsaved");
        List<BlockPlacement> stored = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                recordsAt(stored, center1, center2).equals(expected),
                "expected exactly the two coexisting records in insertion order, got " + stored);

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> entries1 = entriesFor(list, center1);
        helper.assertTrue(entries1.size() == 1, "expected one NBT entry for center1, got " + entries1.size());
        assertStateName(helper, entries1.get(0), "minecraft:stone");
        List<CompoundTag> entries2 = entriesFor(list, center2);
        helper.assertTrue(entries2.size() == 1, "expected one NBT entry for center2, got " + entries2.size());
        assertStateName(helper, entries2.get(0), "minecraft:stone");

        ChunkPos chunkPos = chunk.getPos();
        ProtoChunk restored = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, restored, expected, "the first read", center1, center2);
        ProtoChunk reread = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, reread, expected, "the repeated read", center1, center2);
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertRestoredEquals(
                helper, promoted, expected, "the ProtoChunk-to-LevelChunk promotion", center1, center2);

        // Both records AND the co-located vanilla stone survive the roundtrip unchanged.
        helper.assertTrue(
                restored.getBlockState(supportAbs.above()).is(Blocks.STONE),
                "the co-located vanilla stone must survive in C, got "
                        + restored.getBlockState(supportAbs.above()));
        helper.assertTrue(
                restored.getBlockState(supportAbs).is(Blocks.STONE),
                "the support stone must survive the roundtrip, got "
                        + restored.getBlockState(supportAbs));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT.above());
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    // Aim straight down at the shape's top center from below the arena lid and assert the vanilla
    // pick intersected the real shape (the vanilla pick's outline): an UP BlockHitResult on SUPPORT at its top.
    private static void pickShapeTop(
            GameTestHelper helper,
            Player player,
            BlockPos supportAbs,
            double aimX,
            double aimZ,
            double topOffset) {
        player.moveTo(
                supportAbs.getX() + aimX,
                supportAbs.getY() + SHAPE_EYE_OFFSET - player.getEyeHeight(),
                supportAbs.getZ() + aimZ,
                180.0F,
                90.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult pick = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(pick instanceof BlockHitResult, "expected a block hit on the shape, got " + pick);
        BlockHitResult blockHit = (BlockHitResult) pick;
        helper.assertTrue(
                blockHit.getBlockPos().equals(supportAbs),
                "expected the pick to land on SUPPORT, got " + blockHit.getBlockPos());
        helper.assertTrue(
                blockHit.getDirection() == Direction.UP,
                "expected an UP face hit, got " + blockHit.getDirection());
        helper.assertTrue(
                Math.abs(blockHit.getLocation().y - (supportAbs.getY() + topOffset)) < 1.0E-4,
                "expected the real collision top at supportY+" + topOffset
                        + ", got y=" + blockHit.getLocation().y);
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

    // Hand-computed 1/64 centers for the shared top-face hits; only the structure's absolute
    // origin is added at runtime, never the production quantization:
    // (0.31, 0.19): round(0.31*64)=20, round(1.5*64)=96, round(0.19*64)=12.
    // (0.8, 0.7): round(0.8*64)=51, round(1.5*64)=96, round(0.7*64)=45.
    private static PlacementPos firstCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
    }

    private static PlacementPos secondCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 51,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 45);
    }

    private static LevelChunk loadedChunk(GameTestHelper helper, PlacementPos center) {
        ChunkPos chunkPos = new ChunkPos(
                Math.floorDiv(center.x(), UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(center.z(), UNITS_PER_CHUNK_SECTION));
        return helper.getLevel().getChunk(chunkPos.x, chunkPos.z);
    }

    // Exact filter to this test's centers: duplicates and corrupted same-center records fail the
    // list comparison instead of hiding behind a contains check.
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

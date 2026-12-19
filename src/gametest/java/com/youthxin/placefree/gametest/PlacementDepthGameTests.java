package com.youthxin.placefree.gametest;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Issue 10 position depth: drives the placement service with a signed depth scalar and observes
 * only the public storage snapshot. Depth pushes (+) or pulls (-) the center along the struck
 * face's server-computed normal before the 1/64 quantization (ADR-0003), so sub-lattice depths
 * snap, an oblique face moves along its exact diagonal normal, and a forged scalar is clamped to
 * +/-64 blocks or sanitized to zero when non-finite.
 *
 * <p>Expectations are hand-computed literals with their derivation in comments; the production
 * geometry is only ever the thing under test, never the source of an expected value.
 *
 * <p>The batch layout shares chunk columns, so storage assertions filter to this test's own
 * centers and compare exact lists (order and multiplicity included), never a loose contains.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementDepthGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);
    private static final double HIT_X_FRACTION = 0.31;
    private static final double HIT_Z_FRACTION = 0.19;

    // Hand-computed 45° yaw constants: sqrt(2)/2 = 0.70710678 (the identity unit cube's support
    // along the rotated face normal), and the strike offset 0.5 - sqrt(2)/4 = 0.14644661.
    private static final double DIAG_HALF = 0.70710678;
    private static final double FACE_STRIKE_OFFSET = 0.14644661;

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void axis_aligned_step_depth_moves_center_along_normal(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION);
        // Hand-computed 1/64 centers for the shared (0.31, 1.0, 0.19) UP hit. The flush center is
        // hit + UP*(0.5 + depth): x round(0.31*64) = 20 and z round(0.19*64) = 12 never move (the
        // normal is vertical), y round((1.5 + depth)*64) = 96 + round(64*depth).
        // depth +0.125 = +8/64 -> y unit 96 + 8 = 104; depth -0.0625 = -4/64 -> 96 - 4 = 92.
        PlacementPos pushCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 104,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
        PlacementPos pullCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 92,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
        LevelChunk chunk = loadedChunk(helper, pushCenter);

        Optional<Placement> pushed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.125,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(pushed.isPresent(), "the +0.125 step depth placement was rejected");
        helper.assertTrue(
                pushed.get().center().equals(pushCenter),
                "expected the pushed center " + pushCenter + ", got " + pushed.get().center());

        Optional<Placement> pulled = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, -0.0625,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(pulled.isPresent(), "the -0.0625 step depth placement was rejected");
        helper.assertTrue(
                pulled.get().center().equals(pullCenter),
                "expected the pulled center " + pullCenter + ", got " + pulled.get().center());

        List<BlockPlacement> expected = List.of(
                new BlockPlacement(pushCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true),
                new BlockPlacement(pullCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true));
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), pushCenter, pullCenter).equals(expected),
                "expected exactly the pushed and pulled records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), pushCenter, pullCenter));
        // Depth only moves the placement record: the vanilla support and the host cell stay put.
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void sub_lattice_fine_depth_snaps_to_sixty_fourth(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION);
        // Same shared hit as the step test: x unit 20, z unit 12, y unit round(96 + 64*depth).
        // depth 0.0375 -> round(96 + 2.4) = round(98.4) = 98 and depth 0.025 -> round(96 + 1.6)
        // = round(97.6) = 98: both fine depths snap to the same unit two steps above flush.
        // depth 0.015625 = 1/64 -> 96 + 1 = 97 exactly, one unit above the flush 96.
        PlacementPos fineCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 98,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
        PlacementPos notchCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 97,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
        LevelChunk chunk = loadedChunk(helper, fineCenter);

        Optional<Placement> fine = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0375,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(fine.isPresent(), "the 0.0375 fine depth placement was rejected");
        helper.assertTrue(
                fine.get().center().equals(fineCenter),
                "expected the fine center " + fineCenter + ", got " + fine.get().center());

        Optional<Placement> snapBackFine = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.025,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(snapBackFine.isPresent(), "the 0.025 fine depth placement was rejected");
        helper.assertTrue(
                snapBackFine.get().center().equals(fineCenter),
                "0.025 must snap to the same fine center " + fineCenter + ", got " + snapBackFine.get().center());

        Optional<Placement> sixtyFourth = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.015625,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(sixtyFourth.isPresent(), "the 0.015625 fine depth placement was rejected");
        helper.assertTrue(
                sixtyFourth.get().center().equals(notchCenter),
                "0.015625 must land one unit above flush at " + notchCenter + ", got " + sixtyFourth.get().center());

        BlockPlacement fineRecord = new BlockPlacement(fineCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);
        List<BlockPlacement> expected = List.of(
                fineRecord,
                fineRecord,
                new BlockPlacement(notchCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true));
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), fineCenter, notchCenter).equals(expected),
                "expected the two fine records plus the 1/64 notch record in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), fineCenter, notchCenter));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void depth_follows_the_new_face_after_reaiming(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // One retained depth scalar, two different hit faces: the offset must follow the CURRENT
        // face normal, never a stored direction. Top face first (the shared fractional hit):
        // center units (20, 104, 12) as in the step test. Then re-aim at the DOWN face:
        // hit (sx+0.5, sy, sz+0.5), flush center y = sy-0.5, depth 0.125 -> y = sy-0.625 ->
        // unit -40; x/z stay centered (32, 32). Both host cells share the support's chunk column.
        BlockHitResult top = topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION);
        PlacementPos topCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 104,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
        BlockHitResult down = new BlockHitResult(
                new Vec3(supportAbs.getX() + 0.5, supportAbs.getY(), supportAbs.getZ() + 0.5),
                Direction.DOWN,
                supportAbs,
                false);
        PlacementPos downCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK - 40,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, topCenter);

        Optional<Placement> onTop = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, top, 0.125,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(onTop.isPresent(), "the top-face depth placement was rejected");
        helper.assertTrue(
                onTop.get().center().equals(topCenter),
                "expected the top-face center " + topCenter + ", got " + onTop.get().center());

        Optional<Placement> below = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, down, 0.125,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(below.isPresent(), "the re-aimed DOWN-face depth placement was rejected");
        helper.assertTrue(
                below.get().center().equals(downCenter),
                "expected the DOWN-face center " + downCenter + ", got " + below.get().center());

        List<BlockPlacement> expected = List.of(
                new BlockPlacement(topCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true),
                new BlockPlacement(downCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true));
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), topCenter, downCenter).equals(expected),
                "expected exactly the two re-aim records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), topCenter, downCenter));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void oblique_face_depth_pushes_along_exact_normal(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // The same rotated-target fixture as the collision suite: a 45° yaw unit stone in the free
        // cell C = SUPPORT.above(), written straight into the placement layer.
        BlockPlacement rotated =
                addPlacement(helper, cellCenter(supportAbs), new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F);

        // Eye in the free cell corner (sx+0.05, sy+1.5, sz+0.05), outside the diamond
        // (|dx|+|dz| = 0.9 > 0.70710678), aiming horizontally along (sqrt(2)/2,0,sqrt(2)/2):
        // yaw -45° gives that view vector.
        player.moveTo(sx + 0.05, sy + 1.5 - player.getEyeHeight(), sz + 0.05, -45.0F, 0.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult vanilla = player.pick(player.blockInteractionRange(), 1.0F, false);
        Optional<PlacementTargeting.Target> target =
                PlacementTargeting.pick(helper.getLevel(), player, vanilla);
        helper.assertTrue(target.isPresent(), "the exact-OBB pick missed the 45° placement face");
        PlacementTargeting.Target struck = target.get();
        helper.assertTrue(
                struck.placement().equals(rotated), "expected the rotated placement, got " + struck.placement());
        // The ray meets the face plane dx+dz = -0.70710678 at dx=dz=-0.35355339: strike
        // (sx+0.14644661, sy+1.5, sz+0.14644661), outward normal (-sqrt(2)/2,0,-sqrt(2)/2).
        helper.assertTrue(
                Math.abs(struck.location().x - (sx + FACE_STRIKE_OFFSET)) < 1.0E-4
                        && Math.abs(struck.location().y - (sy + 1.5)) < 1.0E-4
                        && Math.abs(struck.location().z - (sz + FACE_STRIKE_OFFSET)) < 1.0E-4,
                "expected the rotated face strike at (sx+0.14644661, sy+1.5, sz+0.14644661), got " + struck.location());
        helper.assertTrue(
                Math.abs(struck.normal().x + DIAG_HALF) < 1.0E-4
                        && Math.abs(struck.normal().y) < 1.0E-4
                        && Math.abs(struck.normal().z + DIAG_HALF) < 1.0E-4,
                "expected the outward rotated face normal (-0.70710678,0,-0.70710678), got " + struck.normal());

        // Hand-computed centers along the exact diagonal normal. The identity unit cube's support
        // along n is 0.5*(|nx|+|ny|+|nz|) = 0.70710678, so the center offset from the support
        // corner is 0.14644661 - 0.70710678*(0.70710678 + depth) = -0.35355339 - 0.70710678*depth
        // on x and z; y stays sy+1.5 (the normal is horizontal) -> y unit 96.
        // depth 0.25: -0.53033009 * 64 = -33.94113 -> round = -34.
        // depth 0.5:  -0.70710678 * 64 = -45.25483 -> round = -45.
        // depth 0:    -0.35355339 * 64 = -22.62742 -> round = -23 (the flush center).
        PlacementPos quarterCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK - 34,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK - 34);
        PlacementPos halfCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK - 45,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK - 45);
        PlacementPos flushCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK - 23,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK - 23);
        LevelChunk chunk = loadedChunk(helper, quarterCenter);

        // The ray-re-pick service path applies depth along the exact OBB normal the pick proved.
        // The pushed records sit behind the eye (their boxes end at sx-0.03 and sx-0.20), so each
        // following pick still strikes the rotated face. The flush record's box reaches sx+0.141
        // and CONTAINS the eye, so the depth-0 control must be placed last.
        Optional<Placement> quarter = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, 0.25,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(quarter.isPresent(), "the oblique 0.25 depth placement was rejected");
        helper.assertTrue(
                quarter.get().center().equals(quarterCenter),
                "expected the oblique pushed center " + quarterCenter + ", got " + quarter.get().center());

        Optional<Placement> half = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, 0.5,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(half.isPresent(), "the oblique 0.5 depth placement was rejected");
        helper.assertTrue(
                half.get().center().equals(halfCenter),
                "expected the oblique pushed center " + halfCenter + ", got " + half.get().center());

        Optional<Placement> flush = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(flush.isPresent(), "the oblique depth-0 control placement was rejected");
        helper.assertTrue(
                flush.get().center().equals(flushCenter),
                "expected the oblique flush center " + flushCenter + ", got " + flush.get().center());

        List<BlockPlacement> expected = List.of(
                new BlockPlacement(quarterCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true),
                new BlockPlacement(halfCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true),
                new BlockPlacement(flushCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true));
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), quarterCenter, halfCenter, flushCenter)
                        .equals(expected),
                "expected exactly the three oblique records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), quarterCenter, halfCenter, flushCenter));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void forged_depth_is_clamped_and_sanitized(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        // Hand-computed 1/64 centers for the centered (0.5, 0.5) UP hit: x round(0.5*64) = 32,
        // z = 32, y round((1.5 + depth)*64) = 96 + round(64*depth). The trust boundary clamps a
        // finite depth to +/-64 blocks: 64*64 = 4096 units, so +1.0E9 -> 96 + 4096 = 4192 and
        // -1.0E9 -> 96 - 4096 = -4000. A non-finite depth is sanitized to 0.0 -> the flush 96.
        PlacementPos clampedUp = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 4192,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos clampedDown = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK - 4000,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos flushCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, clampedUp);

        Optional<Placement> up = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 1.0E9,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(up.isPresent(), "a forged +1.0E9 depth must still place, clamped to +64");
        helper.assertTrue(
                up.get().center().equals(clampedUp),
                "expected the +64 clamped center " + clampedUp + ", got " + up.get().center());

        Optional<Placement> down = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, -1.0E9,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(down.isPresent(), "a forged -1.0E9 depth must still place, clamped to -64");
        helper.assertTrue(
                down.get().center().equals(clampedDown),
                "expected the -64 clamped center " + clampedDown + ", got " + down.get().center());

        Optional<Placement> nan = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, Double.NaN,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(nan.isPresent(), "a NaN depth must be sanitized to zero, not rejected");
        helper.assertTrue(
                nan.get().center().equals(flushCenter),
                "expected NaN to sanitize to the flush center " + flushCenter + ", got " + nan.get().center());

        Optional<Placement> infinite = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, Double.POSITIVE_INFINITY,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(infinite.isPresent(), "an infinite depth must be sanitized to zero, not rejected");
        helper.assertTrue(
                infinite.get().center().equals(flushCenter),
                "expected +Infinity to sanitize to the flush center " + flushCenter
                        + ", got " + infinite.get().center());

        BlockPlacement flushRecord = new BlockPlacement(flushCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);
        List<BlockPlacement> expected = List.of(
                new BlockPlacement(clampedUp, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true),
                new BlockPlacement(clampedDown, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true),
                flushRecord,
                flushRecord);
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), clampedUp, clampedDown, flushCenter)
                        .equals(expected),
                "expected exactly the clamped and sanitized records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), clampedUp, clampedDown, flushCenter));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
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

    // Hand-computed center of C = SUPPORT.above(): world box [sx,sy+1,sz]->[sx+1,sy+2,sz+1],
    // center (sx+0.5, sy+1.5, sz+0.5) -> 1/64 units (32, 96, 32) relative to the support corner.
    private static PlacementPos cellCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
    }

    // Writes the placement layer directly (the service place path carries rotation since issue 11
    // and keeps scale at 1 until issue 12); never touches the vanilla grid.
    private static BlockPlacement addPlacement(
            GameTestHelper helper, PlacementPos center, PlacementRotation rotation, float scale) {
        BlockPlacement placement =
                new BlockPlacement(center, Blocks.STONE.defaultBlockState(), new PlacementTransform(rotation, scale));
        PlacementStorage.of(helper.getLevel().getChunk(center.chunkPos().x, center.chunkPos().z)).add(placement);
        return placement;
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
}

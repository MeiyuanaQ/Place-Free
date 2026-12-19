package com.youthxin.placefree.gametest;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.PlacementRequestPayload;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Issue 11 three-axis rotation: drives the placement service's hit path with client-supplied
 * Euler angles and observes only the returned record and the public storage snapshot. A tilted
 * box supports itself along the struck face normal with its ROTATED axes, combined angles
 * compose {@code R = Rz(z) * Ry(y) * Rx(x)}, depth still pushes along the world face normal
 * after the rotated support and before the 1/64 quantization (ADR-0003), and a forged angle is
 * sanitized to the 1-degree grid before anything is stored. The service write (never a direct
 * storage write) is what collision and the exact-OBB pick consume, and the C2S place payload
 * codec roundtrips depth plus rotation.
 *
 * <p>Expectations are hand-computed literals with their derivation in comments; the production
 * geometry is only ever the thing under test, never the source of an expected value.
 *
 * <p>The batch layout shares chunk columns, so storage assertions filter to this test's own
 * centers and compare exact lists (order and multiplicity included), never a loose contains.
 * The combined-rotation pick opens the arena lid with {@code helper.setBlock}, as the collision
 * suite does for its above-arena probes; no test ever writes the free cell itself.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementRotationGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);

    // Hand-computed 45° constants: c = cos45 = sqrt(2)/2 = 0.70710678, and the yaw-face strike
    // offset 0.5 - sqrt(2)/4 = 0.14644661 (the depth suite's oblique-hit literals).
    private static final double DIAG_HALF = 0.70710678;
    private static final double FACE_STRIKE_OFFSET = 0.14644661;
    // Combined (45,45,0) bounds: extentX = extentZ = 0.5*(c+0.5+0.5) = 0.85355339 and
    // extentY = 0.5*(c+c) = c, around the quantized center y 109/64 = 1.703125.
    private static final double COMBINED_EXTENT_XZ = 0.85355339;
    // The +Y face plane (normal axisY = (0.5,c,0.5), through center + 0.5*axisY) under the eye
    // at (0.7, 3.2, 0.7): y = 1.703125 + (0.5 - 0.5*0.2 - 0.5*0.2)/c = 1.703125 + 0.3/c = 2.12738907.
    private static final double COMBINED_FACE_STRIKE_Y = 2.12738907;

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void per_axis_rotation_tilts_support_and_keeps_transform(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = centeredTopFaceHit(supportAbs);
        // Support along UP is 0.5*(|axisX.y| + |axisY.y| + |axisZ.y|) for the ROTATED axes.
        // X45 tilts Y and Z 45° from vertical: 0.5*(cos45 + cos45) = 0.70710678, so the center
        // y = 1 + 0.70710678 = 1.70710678 -> *64 = 109.2548 -> round = 109. Z45 tilts X and Y the
        // same way -> 109. Y45 keeps Y vertical: support 0.5 -> y = 1.5 -> 96 (the flush center).
        // The centered aim keeps x/z at round(0.5*64) = 32.
        PlacementPos tiltCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 109,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos flushCenter = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, tiltCenter);
        PlacementRotation x45 = new PlacementRotation(45.0F, 0.0F, 0.0F);
        PlacementRotation y45 = new PlacementRotation(0.0F, 45.0F, 0.0F);
        PlacementRotation z45 = new PlacementRotation(0.0F, 0.0F, 45.0F);

        Optional<Placement> tiltedX = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(x45, 1.0F), PlacementForm.BLOCK);
        helper.assertTrue(tiltedX.isPresent(), "the X45 placement was rejected");
        helper.assertTrue(
                tiltedX.get().center().equals(tiltCenter),
                "expected the X45 center " + tiltCenter + ", got " + tiltedX.get().center());
        helper.assertTrue(
                tiltedX.get().transform().equals(new PlacementTransform(x45, 1.0F)),
                "expected the X45 transform at scale 1, got " + tiltedX.get().transform());

        Optional<Placement> tiltedY = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(y45, 1.0F), PlacementForm.BLOCK);
        helper.assertTrue(tiltedY.isPresent(), "the Y45 placement was rejected");
        helper.assertTrue(
                tiltedY.get().center().equals(flushCenter),
                "expected the Y45 flush center " + flushCenter + ", got " + tiltedY.get().center());
        helper.assertTrue(
                tiltedY.get().transform().equals(new PlacementTransform(y45, 1.0F)),
                "expected the Y45 transform at scale 1, got " + tiltedY.get().transform());

        Optional<Placement> tiltedZ = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(z45, 1.0F), PlacementForm.BLOCK);
        helper.assertTrue(tiltedZ.isPresent(), "the Z45 placement was rejected");
        helper.assertTrue(
                tiltedZ.get().center().equals(tiltCenter),
                "expected the Z45 center " + tiltCenter + ", got " + tiltedZ.get().center());
        helper.assertTrue(
                tiltedZ.get().transform().equals(new PlacementTransform(z45, 1.0F)),
                "expected the Z45 transform at scale 1, got " + tiltedZ.get().transform());

        // X45 and Z45 share the tilted center: two records there, distinguished only by their
        // transform, plus the single Y45 flush record — multiplicity included.
        List<BlockPlacement> expected = List.of(
                new BlockPlacement(tiltCenter, Blocks.STONE.defaultBlockState(), new PlacementTransform(x45, 1.0F), true),
                new BlockPlacement(flushCenter, Blocks.STONE.defaultBlockState(), new PlacementTransform(y45, 1.0F), true),
                new BlockPlacement(tiltCenter, Blocks.STONE.defaultBlockState(), new PlacementTransform(z45, 1.0F), true));
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), tiltCenter, flushCenter).equals(expected),
                "expected exactly the X45, Y45 and Z45 records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), tiltCenter, flushCenter));
        // Rotation only moves the placement record: the vanilla support and the host cell stay put.
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void combined_rotation_composes_rz_ry_rx(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        BlockHitResult hit = centeredTopFaceHit(supportAbs);
        // R = Rz(0)*Ry(45)*Rx(45) maps the unit axes to X->(c,0,-c), Y->(0.5,c,0.5),
        // Z->(0.5,-c,0.5) with c = 0.70710678. Support along UP = 0.5*(0 + c + c) = 0.70710678
        // -> center y 1.70710678 -> *64 = 109.2548 -> 109; the centered aim keeps x/z at 32.
        PlacementRotation combined = new PlacementRotation(45.0F, 45.0F, 0.0F);
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 109,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(combined, 1.0F), PlacementForm.BLOCK);
        helper.assertTrue(placed.isPresent(), "the combined (45,45,0) placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(center),
                "expected the combined center " + center + ", got " + placed.get().center());
        helper.assertTrue(
                placed.get().transform().equals(new PlacementTransform(combined, 1.0F)),
                "expected the combined transform at scale 1, got " + placed.get().transform());

        // Exact bounds around the QUANTIZED center (sx+0.5, sy+109/64, sz+0.5) =
        // (sx+0.5, sy+1.703125, sz+0.5): extentX = extentZ = 0.5*(c+0.5+0.5) = 0.85355339 and
        // extentY = 0.5*(c+c) = 0.70710678. The reversed composition Rx(45)*Ry(45) would give
        // extents (0.70710678, 0.85355339, 0.85355339): the Y/Z extents pin the Rz*Ry*Rx order.
        AABB bounds = PlacementShape.of(placed.get()).bounds();
        helper.assertTrue(
                Math.abs(bounds.minX - (sx + 0.5 - COMBINED_EXTENT_XZ)) < 1.0E-6
                        && Math.abs(bounds.maxX - (sx + 0.5 + COMBINED_EXTENT_XZ)) < 1.0E-6
                        && Math.abs(bounds.minY - (sy + 1.703125 - DIAG_HALF)) < 1.0E-6
                        && Math.abs(bounds.maxY - (sy + 1.703125 + DIAG_HALF)) < 1.0E-6
                        && Math.abs(bounds.minZ - (sz + 0.5 - COMBINED_EXTENT_XZ)) < 1.0E-6
                        && Math.abs(bounds.maxZ - (sz + 0.5 + COMBINED_EXTENT_XZ)) < 1.0E-6,
                "expected the combined OBB bounds center +/- (0.85355339, 0.70710678, 0.85355339), got " + bounds);

        // Open the arena lid so the eye above the arena can look straight down into the free cell.
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        // Eye (sx+0.7, sy+3.2, sz+0.7), pitch 90 looks straight down; moveTo takes the feet.
        player.moveTo(sx + 0.7, sy + 3.2 - player.getEyeHeight(), sz + 0.7, 0.0F, 90.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult vanilla = player.pick(player.blockInteractionRange(), 1.0F, false);
        Optional<PlacementTargeting.Target> target =
                PlacementTargeting.pick(helper.getLevel(), player, vanilla);
        helper.assertTrue(target.isPresent(), "the straight-down pick missed the combined placement's +Y face");
        PlacementTargeting.Target struck = target.get();
        helper.assertTrue(
                struck.placement().equals(placed.get()),
                "expected the combined placement, got " + struck.placement());
        // The +Y face plane has normal axisY = (0.5,c,0.5) through center + 0.5*axisY. At the
        // ray's dx = dz = 0.2: 0.5*0.2 + c*(y - 1.703125) + 0.5*0.2 = 0.5 -> y = 1.703125 + 0.3/c
        // = 2.12738907 (the plane point at the center's x/z is 1.703125 + 0.5*c = 2.05667839,
        // plus 0.05/c for the 0.05 x/z offset). The vertical strike keeps the ray's x/z.
        helper.assertTrue(
                Math.abs(struck.location().x - (sx + 0.7)) < 1.0E-4
                        && Math.abs(struck.location().y - (sy + COMBINED_FACE_STRIKE_Y)) < 1.0E-4
                        && Math.abs(struck.location().z - (sz + 0.7)) < 1.0E-4,
                "expected the +Y face strike at (sx+0.7, sy+2.12738907, sz+0.7), got " + struck.location());
        helper.assertTrue(
                Math.abs(struck.normal().x - 0.5) < 1.0E-4
                        && Math.abs(struck.normal().y - DIAG_HALF) < 1.0E-4
                        && Math.abs(struck.normal().z - 0.5) < 1.0E-4,
                "expected the outward +Y face normal (0.5,0.70710678,0.5), got " + struck.normal());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void rotation_and_depth_compose_along_face_normal(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = centeredTopFaceHit(supportAbs);
        // X45 support along UP = 0.5*(cos45 + cos45) = 0.70710678; depth then moves along the
        // WORLD face normal (UP) before quantization: y = 1 + 0.70710678 + depth.
        // depth +0.125: 1.83210678 -> *64 = 117.2548 -> round = 117.
        // depth -0.0625: 1.64460678 -> *64 = 105.2548 -> round = 105.
        // x/z stay at the centered aim's 32: this pins support-then-depth-then-quantize.
        PlacementPos pushCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 117,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos pullCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 105,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, pushCenter);
        PlacementRotation x45 = new PlacementRotation(45.0F, 0.0F, 0.0F);

        Optional<Placement> pushed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.125,
                new PlacementTransform(x45, 1.0F), PlacementForm.BLOCK);
        helper.assertTrue(pushed.isPresent(), "the X45 +0.125 depth placement was rejected");
        helper.assertTrue(
                pushed.get().center().equals(pushCenter),
                "expected the pushed center " + pushCenter + ", got " + pushed.get().center());

        Optional<Placement> pulled = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, -0.0625,
                new PlacementTransform(x45, 1.0F), PlacementForm.BLOCK);
        helper.assertTrue(pulled.isPresent(), "the X45 -0.0625 depth placement was rejected");
        helper.assertTrue(
                pulled.get().center().equals(pullCenter),
                "expected the pulled center " + pullCenter + ", got " + pulled.get().center());

        List<BlockPlacement> expected = List.of(
                new BlockPlacement(pushCenter, Blocks.STONE.defaultBlockState(), new PlacementTransform(x45, 1.0F), true),
                new BlockPlacement(pullCenter, Blocks.STONE.defaultBlockState(), new PlacementTransform(x45, 1.0F), true));
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), pushCenter, pullCenter).equals(expected),
                "expected exactly the pushed and pulled X45 records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), pushCenter, pullCenter));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void forged_rotation_snaps_to_grid(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = centeredTopFaceHit(supportAbs);
        // Forgeries rotate about X. Sanitize: non-finite -> 0; finite -> normalize to [0,360)
        // then round to the 1-degree grid: NaN -> 0; +Infinity -> 0; 7 -> 7; 10 -> 10;
        // -15 -> 345; 1e9 -> 1e9 mod 360 = 280. The centers prove the SANITIZED angle drives
        // geometry: Rx(t) support along UP = 0.5*(|cos t| + |sin t|): 7 -> 0.55720775 ->
        // y = 1.55720775 -> *64 = 99.661 -> 100; 10 and 280(=-80) -> 0.57922797 ->
        // y = 1.57922797 -> *64 = 101.071 -> 101; 345(=-15) -> 0.5*(0.96592583+0.25881905)
        // = 0.61237244 -> y = 1.61237244 -> *64 = 103.192 -> 103. The sanitized-to-zero
        // records stay flush at 96.
        PlacementPos flushCenter = cellCenter(supportAbs);
        PlacementPos sevenCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 100,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos tenCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 101,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos minusFifteenCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 103,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, flushCenter);

        Optional<Placement> nan = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(new PlacementRotation(Float.NaN, 0.0F, 0.0F), 1.0F),
                PlacementForm.BLOCK);
        helper.assertTrue(nan.isPresent(), "a NaN angle must be sanitized to zero, not rejected");
        helper.assertTrue(
                nan.get().center().equals(flushCenter),
                "expected NaN to sanitize to the flush center " + flushCenter + ", got " + nan.get().center());

        Optional<Placement> infinite = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(new PlacementRotation(Float.POSITIVE_INFINITY, 0.0F, 0.0F), 1.0F),
                PlacementForm.BLOCK);
        helper.assertTrue(infinite.isPresent(), "an infinite angle must be sanitized to zero, not rejected");
        helper.assertTrue(
                infinite.get().center().equals(flushCenter),
                "expected +Infinity to sanitize to the flush center " + flushCenter + ", got " + infinite.get().center());

        Optional<Placement> seven = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(new PlacementRotation(7.0F, 0.0F, 0.0F), 1.0F),
                PlacementForm.BLOCK);
        helper.assertTrue(seven.isPresent(), "the 7° rotation placement was rejected");
        helper.assertTrue(
                seven.get().center().equals(sevenCenter),
                "expected 7° to stay 7° at the y100 center " + sevenCenter + ", got " + seven.get().center());

        Optional<Placement> ten = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(new PlacementRotation(10.0F, 0.0F, 0.0F), 1.0F),
                PlacementForm.BLOCK);
        helper.assertTrue(ten.isPresent(), "the 10° rotation placement was rejected");
        helper.assertTrue(
                ten.get().center().equals(tenCenter),
                "expected 10° to stay 10° at the y101 center " + tenCenter + ", got " + ten.get().center());

        Optional<Placement> minusFifteen = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(new PlacementRotation(-15.0F, 0.0F, 0.0F), 1.0F),
                PlacementForm.BLOCK);
        helper.assertTrue(minusFifteen.isPresent(), "the -15° rotation placement was rejected");
        helper.assertTrue(
                minusFifteen.get().center().equals(minusFifteenCenter),
                "expected -15° to normalize to 345° at the y103 center " + minusFifteenCenter
                        + ", got " + minusFifteen.get().center());

        Optional<Placement> billion = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                new PlacementTransform(new PlacementRotation(1.0E9F, 0.0F, 0.0F), 1.0F),
                PlacementForm.BLOCK);
        helper.assertTrue(billion.isPresent(), "the 1e9° rotation placement was rejected");
        helper.assertTrue(
                billion.get().center().equals(tenCenter),
                "expected 1e9° to normalize to 280° at the y101 center " + tenCenter
                        + ", got " + billion.get().center());

        // Six records in insertion order: two sanitized-to-identity at the flush center
        // (NaN, +Infinity), then 7° at y100, 10° and 280° sharing y101, and 345° at y103 —
        // multiplicity included, and no off-grid angle survives into storage.
        BlockPlacement identityRecord = new BlockPlacement(flushCenter, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true);
        List<BlockPlacement> expected = List.of(
                identityRecord,
                identityRecord,
                new BlockPlacement(sevenCenter, Blocks.STONE.defaultBlockState(),
                        new PlacementTransform(new PlacementRotation(7.0F, 0.0F, 0.0F), 1.0F), true),
                new BlockPlacement(tenCenter, Blocks.STONE.defaultBlockState(),
                        new PlacementTransform(new PlacementRotation(10.0F, 0.0F, 0.0F), 1.0F), true),
                new BlockPlacement(minusFifteenCenter, Blocks.STONE.defaultBlockState(),
                        new PlacementTransform(new PlacementRotation(345.0F, 0.0F, 0.0F), 1.0F), true),
                new BlockPlacement(tenCenter, Blocks.STONE.defaultBlockState(),
                        new PlacementTransform(new PlacementRotation(280.0F, 0.0F, 0.0F), 1.0F), true));
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), flushCenter, sevenCenter, tenCenter, minusFifteenCenter)
                        .equals(expected),
                "expected exactly the six sanitized records in insertion order, got "
                        + recordsAt(PlacementStorage.of(chunk).blockSnapshot(), flushCenter, sevenCenter, tenCenter, minusFifteenCenter));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void service_placed_rotation_drives_collision_and_pick(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Y45 keeps axisY vertical: support along UP 0.5 -> the flush center (32,96,32), exactly
        // the collision suite's cell center, so its hand-computed 45° yaw probes apply unchanged.
        PlacementRotation y45 = new PlacementRotation(0.0F, 45.0F, 0.0F);
        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, centeredTopFaceHit(supportAbs), 0.0,
                new PlacementTransform(y45, 1.0F), PlacementForm.BLOCK);
        helper.assertTrue(placed.isPresent(), "the service Y45 placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(cellCenter(supportAbs)),
                "expected the flush center " + cellCenter(supportAbs) + ", got " + placed.get().center());

        // The exact OBB is the diamond |dx|+|dz| <= sqrt(2)/2 around (sx+0.5, sz+0.5); its AABB
        // bounds reach 0.70710678 past the center. The center box collides.
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.45, sy + 1.45, sz + 0.45, sx + 0.55, sy + 1.55, sz + 0.55)),
                "the service-placed 45° placement must collide at its center");
        // 0.49 along the face normal n=(sqrt(2)/2,0,sqrt(2)/2) is inside the exact face (support
        // 0.5). Its voxel cell (13,13) center (0.84375,0.84375) has |dx|+|dz| = 0.6875 < 0.70710678,
        // so the cell is filled and the probe collides.
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.82648232, sy + 1.45, sz + 0.82648232, sx + 0.86648232, sy + 1.55, sz + 0.86648232)),
                "the voxel shape must cover a point 0.49 along the rotated face normal (exact face at 0.5)");
        // 0.56 along n is 0.06 outside the exact face (< 1/16). Its voxel cell (14,14) center
        // (0.90625,0.90625) has |dx|+|dz| = 0.8125 > 0.70710678, so the cell is empty. The voxel
        // boundary therefore sits between 0.49 and 0.56: within 1/16 of the exact face at 0.5.
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.89097980, sy + 1.45, sz + 0.89097980, sx + 0.90097980, sy + 1.55, sz + 0.90097980)),
                "the voxel shape must not reach 0.56 along the rotated face normal (0.06 past the exact face)");
        // The cell corner (0.0625,0.0625) lies inside the AABB bounds but outside the diamond
        // (|dx|+|dz| = 0.875 > 0.70710678): the bounding-box corner the OBB misses stays empty,
        // so the collision is not a bounding-box fill.
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.01, sy + 1.45, sz + 0.01, sx + 0.11, sy + 1.55, sz + 0.11)),
                "the service-placed 45° placement must not fill the bounding-box corner its OBB misses");

        // Same ray as the depth suite's oblique-hit test: eye in the free cell corner
        // (sx+0.05, sy+1.5, sz+0.05), outside the diamond (|dx|+|dz| = 0.9 > 0.70710678), aiming
        // horizontally along (sqrt(2)/2,0,sqrt(2)/2): yaw -45° gives that view vector.
        player.moveTo(sx + 0.05, sy + 1.5 - player.getEyeHeight(), sz + 0.05, -45.0F, 0.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult vanilla = player.pick(player.blockInteractionRange(), 1.0F, false);
        Optional<PlacementTargeting.Target> target = PlacementTargeting.pick(level, player, vanilla);
        helper.assertTrue(target.isPresent(), "the exact-OBB pick missed the service-placed 45° face");
        PlacementTargeting.Target struck = target.get();
        helper.assertTrue(
                struck.placement().equals(placed.get()),
                "expected the service-placed rotation, got " + struck.placement());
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
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void place_payload_codec_roundtrips_depth_and_rotation(GameTestHelper helper) {
        // Wire order: depth (double), rotation x/y/z (floats), scale (float), the form enum
        // (issue 14), then the optional measured geometry presence flag and its floats. Values
        // are exact in binary, so the decoded record must equal the original field for field.
        PlacementRequestPayload payload = new PlacementRequestPayload(
                0.125, new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 1.0F),
                PlacementForm.ITEM, new ItemGeometry(new net.minecraft.world.phys.Vec3(0.25, 0.25, 0.0625), 1.0F));
        RegistryFriendlyByteBuf buffer =
                new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        PlacementRequestPayload.STREAM_CODEC.encode(buffer, payload);
        PlacementRequestPayload decoded = PlacementRequestPayload.STREAM_CODEC.decode(buffer);
        helper.assertValueEqual(decoded, payload, "the place payload after a wire roundtrip");
        helper.succeed();
    }

    // The shared centered UP-face hit: strike (sx+0.5, sy+1.0, sz+0.5) on the support's top face.
    private static BlockHitResult centeredTopFaceHit(BlockPos supportAbs) {
        return new BlockHitResult(
                new Vec3(
                        supportAbs.getX() + 0.5,
                        supportAbs.getY() + 1.0,
                        supportAbs.getZ() + 0.5),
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

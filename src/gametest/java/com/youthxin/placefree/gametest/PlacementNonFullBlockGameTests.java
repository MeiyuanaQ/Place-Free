package com.youthxin.placefree.gametest;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementPlacedPayload;
import com.youthxin.placefree.placement.PlacementCollisions;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTargeting;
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
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.chunk.ChunkAccess;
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
 * Issue 38 non-full-block expansion: lantern (ground/hanging), stairs (bounding OBB of the L
 * shape, ADR-0003 coarse phase), fence (1.5-high collision crossing the anchor cell), button and
 * lever all place through the real service with state-driven local boxes. Empty-collision blocks
 * keep their visual box for targeting and outlines while vanilla physics and COLLIDER rays skip
 * them; buttons and levers follow the same rule rather than retaining a collision exception.
 * Drives only the public placement service, storage snapshot, vanilla physics, chunk NBT and the
 * S2C wire; every expected number is hand-computed from the vanilla collision shapes, never from
 * the production geometry.
 *
 * <p>Arena note: the template is [1,2,1] with its stone at relative SUPPORT=(0,1,0); the only
 * free interior cell is C = SUPPORT.above() and the vanilla framework encases the structure with
 * a barrier LID at relative (0,3,0) = supportY+2. Tests open or replace that lid with
 * {@code helper.setBlock} (arena setup, as the sibling suites do); the fence's 1.5-high box and
 * the standing entity reach into the opened lid cell, which is exactly the beyond-anchor-cell
 * territory under test.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementNonFullBlockGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final String PLACEMENTS_KEY = "placefree:block_placements";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void ground_lantern_on_support_top_places_state_driven_box(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.LANTERN));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Synthetic UP hit: BlockPlaceContext puts the clicked face's opposite (DOWN) first in
        // the looking order, so LanternBlock.getStateForPlacement resolves hanging=false, and
        // canSurvive sees the sturdy stone top below C. Ground lantern collision bounds are
        // (5,0,5)-(11,9,11)/16: half extents (0.1875,0.28125,0.1875), offset (0,-0.21875,0).
        // placeAgainst lifts the anchor by support(0.28125) - offsetProjection(-0.21875) = 0.5.
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementPos expected = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the ground lantern placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(Blocks.LANTERN.defaultBlockState()),
                "expected the ground lantern state, got " + ((BlockPlacement) placed.get()).state());
        // Hand-computed box: boxCenter y = sy+1.5-0.21875 = sy+1.28125, half extent 0.28125 ->
        // y [sy+1, sy+1.5625]; x/z center 0.5 ± 0.1875.
        assertBounds(helper, PlacementShape.of(placed.get()).bounds(),
                sx + 0.3125, sy + 1.0, sz + 0.3125, sx + 0.6875, sy + 1.5625, sz + 0.6875);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void hanging_lantern_against_stone_lid_places_top_flush_box(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.LANTERN));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // A stone lid gives the hanging lantern a sturdy DOWN face above C. The DOWN hit puts
        // UP first in the looking order -> hanging=true. Hanging collision bounds are
        // (5,1,5)-(11,10,11)/16: half extents (0.1875,0.28125,0.1875), offset (0,-0.15625,0).
        // placeAgainst along DOWN: support 0.28125 - offsetProjection(+0.15625) = 0.125 below
        // the strike -> anchor y = sy+2-0.125 = sy+1.875 (units y = sy*64+120).
        helper.setBlock(SUPPORT.above().above(), Blocks.STONE);
        BlockHitResult hit = new BlockHitResult(
                new Vec3(sx + 0.5, sy + 2.0, sz + 0.5), Direction.DOWN, supportAbs.above().above(), false);
        PlacementPos expected = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 120,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the hanging lantern placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(
                        Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true)),
                "expected the hanging lantern state, got " + ((BlockPlacement) placed.get()).state());
        // boxCenter y = sy+1.875-0.15625 = sy+1.71875 -> y [sy+1.4375, sy+2.0]: the top face
        // lands exactly on the lid underside, the box hangs below the strike.
        assertBounds(helper, PlacementShape.of(placed.get()).bounds(),
                sx + 0.3125, sy + 1.4375, sz + 0.3125, sx + 0.6875, sy + 2.0, sz + 0.6875);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void oak_stairs_place_the_bounding_obb_of_their_l_shape(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_STAIRS));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // UP hit -> Half.BOTTOM; the mock player's yRot 0 faces SOUTH, so FACING=SOUTH; no
        // neighboring stairs in the arena -> StairsShape.STRAIGHT. ADR-0003 coarse phase: the
        // L shape's collision bounding box is the full cell, so the local box is the unit cube
        // and both the exact OBB and the voxelized collision fill C exactly.
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementPos expected = cellCenter(supportAbs);
        BlockState expectedState = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.SOUTH)
                .setValue(StairBlock.HALF, Half.BOTTOM)
                .setValue(StairBlock.SHAPE, StairsShape.STRAIGHT);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the stairs placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(expectedState),
                "expected " + expectedState + ", got " + ((BlockPlacement) placed.get()).state());
        assertBounds(helper, PlacementShape.of(placed.get()).bounds(),
                sx, sy + 1.0, sz, sx + 1.0, sy + 2.0, sz + 1.0);
        assertBounds(helper, PlacementShape.of(placed.get()).collisionShape().bounds(),
                sx, sy + 1.0, sz, sx + 1.0, sy + 2.0, sz + 1.0);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void oak_fence_places_a_one_and_half_high_box(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_FENCE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // The standalone fence collision (no neighbors in the arena) is the 24px post
        // (6,0,6)-(10,24,10)/16: half extents (0.125,0.75,0.125), offset (0,+0.25,0).
        // placeAgainst lifts the anchor by support(0.75) - offsetProjection(0.25) = 0.5, so the
        // box bottom sits on the support top and the top reaches sy+2.5 — a full half block
        // beyond the anchor cell C.
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementPos expected = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the fence placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(Blocks.OAK_FENCE.defaultBlockState()),
                "expected the standalone fence state, got " + ((BlockPlacement) placed.get()).state());
        assertBounds(helper, PlacementShape.of(placed.get()).bounds(),
                sx + 0.375, sy + 1.0, sz + 0.375, sx + 0.625, sy + 2.5, sz + 0.625);
        assertBounds(helper, PlacementShape.of(placed.get()).collisionShape().bounds(),
                sx + 0.375, sy + 1.0, sz + 0.375, sx + 0.625, sy + 2.5, sz + 0.625);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement");
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void floor_button_places_a_two_pixel_high_box(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_BUTTON));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // UP hit -> DOWN first in the looking order -> AttachFace.FLOOR; FACING follows the
        // mock player's horizontal direction (yRot 0 -> SOUTH, axis Z) -> FLOOR_AABB_Z
        // (5,0,6)-(11,2,10)/16: half extents (0.1875,0.0625,0.125), offset (0,-0.4375,0).
        // Anchor lift = 0.0625 + 0.4375 = 0.5; the 2px box sits on the support top. Vanilla
        // buttons are noCollission: this is the visual shape LocalBox.of falls back to (issue 38
        // switch-class exception); physical collision queries now skip the placement.
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementPos expected = cellCenter(supportAbs);
        BlockState expectedState = Blocks.OAK_BUTTON.defaultBlockState()
                .setValue(FaceAttachedHorizontalDirectionalBlock.FACE, AttachFace.FLOOR)
                .setValue(HorizontalDirectionalBlock.FACING, Direction.SOUTH);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the floor button placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(expectedState),
                "expected " + expectedState + ", got " + ((BlockPlacement) placed.get()).state());
        assertBounds(helper, PlacementShape.of(placed.get()).bounds(),
                sx + 0.3125, sy + 1.0, sz + 0.375, sx + 0.6875, sy + 1.125, sz + 0.625);
        assertBounds(helper, PlacementShape.of(placed.get()).collisionShape().bounds(),
                sx + 0.3125, sy + 1.0, sz + 0.375, sx + 0.6875, sy + 1.125, sz + 0.625);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void floor_lever_places_a_state_driven_box(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.LEVER));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Same face resolution as the button: FLOOR + FACING SOUTH (axis Z) -> UP_AABB_Z
        // (5,0,4)-(11,6,12)/16: half extents (0.1875,0.1875,0.25), offset (0,-0.3125,0).
        // Anchor lift = 0.1875 + 0.3125 = 0.5; the 6px box sits on the support top. Vanilla
        // levers are noCollission: this is the visual shape LocalBox.of falls back to (issue 38
        // switch-class exception); physical collision queries now skip the placement.
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementPos expected = cellCenter(supportAbs);
        BlockState expectedState = Blocks.LEVER.defaultBlockState()
                .setValue(FaceAttachedHorizontalDirectionalBlock.FACE, AttachFace.FLOOR)
                .setValue(HorizontalDirectionalBlock.FACING, Direction.SOUTH);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the floor lever placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(expectedState),
                "expected " + expectedState + ", got " + ((BlockPlacement) placed.get()).state());
        assertBounds(helper, PlacementShape.of(placed.get()).bounds(),
                sx + 0.3125, sy + 1.0, sz + 0.25, sx + 0.6875, sy + 1.375, sz + 0.75);
        assertBounds(helper, PlacementShape.of(placed.get()).collisionShape().bounds(),
                sx + 0.3125, sy + 1.0, sz + 0.25, sx + 0.6875, sy + 1.375, sz + 0.75);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void wall_button_and_lever_place_state_driven_boxes(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Stone in the shell cell south of C gives a sturdy NORTH face. A NORTH-face hit puts
        // SOUTH first in the looking order -> AttachFace.WALL with FACING=NORTH (the button
        // item's default face). Wall boxes hang on the face: button NORTH_AABB
        // (5,6,14)-(11,10,16)/16 -> half (0.1875,0.125,0.0625), offset (0,0,+0.4375); lever
        // NORTH_AABB (5,4,10)-(11,12,16)/16 -> half (0.1875,0.25,0.1875), offset (0,0,+0.3125).
        // placeAgainst along NORTH lifts the anchor by support - offsetProjection = 0.5 into
        // C's center; each box's +Z face lands flush on the stone at sz+1. Both are noCollission
        // in vanilla, so the boxes come from the visual-shape fallback (issue 38).
        BlockPos wall = SUPPORT.above().south();
        helper.setBlock(wall, Blocks.STONE);
        BlockHitResult hit = new BlockHitResult(
                new Vec3(sx + 0.5, sy + 1.5, sz + 1.0), Direction.NORTH, helper.absolutePos(wall), false);
        PlacementPos expected = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_BUTTON));
        Optional<Placement> button = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(button.isPresent(), "the wall button placement was rejected");
        helper.assertTrue(
                button.get().center().equals(expected),
                "expected center " + expected + ", got " + button.get().center());
        helper.assertTrue(
                ((BlockPlacement) button.get()).state().equals(Blocks.OAK_BUTTON.defaultBlockState()
                        .setValue(FaceAttachedHorizontalDirectionalBlock.FACE, AttachFace.WALL)
                        .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH)),
                "expected the wall button state, got " + ((BlockPlacement) button.get()).state());
        assertBounds(helper, PlacementShape.of(button.get()).bounds(),
                sx + 0.3125, sy + 1.375, sz + 0.875, sx + 0.6875, sy + 1.625, sz + 1.0);

        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.LEVER));
        Optional<Placement> lever = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(lever.isPresent(), "the wall lever placement was rejected");
        helper.assertTrue(
                lever.get().center().equals(expected),
                "expected center " + expected + ", got " + lever.get().center());
        helper.assertTrue(
                ((BlockPlacement) lever.get()).state().equals(Blocks.LEVER.defaultBlockState()
                        .setValue(FaceAttachedHorizontalDirectionalBlock.FACE, AttachFace.WALL)
                        .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH)),
                "expected the wall lever state, got " + ((BlockPlacement) lever.get()).state());
        assertBounds(helper, PlacementShape.of(lever.get()).bounds(),
                sx + 0.3125, sy + 1.25, sz + 0.625, sx + 0.6875, sy + 1.75, sz + 1.0);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 2,
                "expected exactly two new placements");
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void fence_supports_standing_entity_at_one_and_half_height(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Open the lid so an entity can rest above the fence top at sy+2.5.
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        BlockPlacement fence = new BlockPlacement(cellCenter(supportAbs), Blocks.OAK_FENCE.defaultBlockState());
        PlacementStorage.of(loadedChunk(helper, fence.center())).add(fence);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());

        // A box bottom at sy+2.6 swept down 1 clamps at the fence top sy+2.5: 2.6 - 2.5 = 0.1.
        // The support stone top (sy+1) is farther, so the 1.5-high fence is the collider reached.
        AABB aboveTop = new AABB(sx + 0.4, sy + 2.6, sz + 0.4, sx + 0.6, sy + 3.2, sz + 0.6);
        Vec3 response = Entity.collideBoundingBox(null, new Vec3(0.0, -1.0, 0.0), aboveTop, level, List.of());
        helper.assertTrue(
                Math.abs(response.x) < 1.0E-9 && Math.abs(response.z) < 1.0E-9 && Math.abs(response.y + 0.1) < 1.0E-9,
                "expected the fence top to clamp the fall to (0,-0.1,0), got " + response);
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.4, sy + 2.55, sz + 0.4, sx + 0.6, sy + 2.65, sz + 0.6)),
                "0.05 above the fence top (sy+2.5) must be empty");
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.4, sy + 1.1, sz + 0.4, sx + 0.6, sy + 1.4, sz + 0.6)),
                "the fence interior must collide");

        // Real gravity: an armor stand dropped 1.0 above the top rests exactly on sy+2.5,
        // matching vanilla fence standing height.
        ArmorStand stand = helper.spawn(
                EntityType.ARMOR_STAND, helper.relativeVec(new Vec3(sx + 0.5, sy + 3.5, sz + 0.5)));
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(stand.onGround(), "the armor stand never landed on the fence");
            helper.assertTrue(
                    Math.abs(stand.getY() - (sy + 2.5)) < 1.0E-6
                            && Math.abs(stand.getX() - (sx + 0.5)) < 1.0E-6
                            && Math.abs(stand.getZ() - (sz + 0.5)) < 1.0E-6,
                    "expected the armor stand resting at (" + (sx + 0.5) + ", " + (sy + 2.5) + ", "
                            + (sz + 0.5) + "), got " + stand.position());
            helper.succeed();
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void fence_collision_and_suffocation_reach_beyond_the_anchor_cell(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        BlockPlacement fence = new BlockPlacement(cellCenter(supportAbs), Blocks.OAK_FENCE.defaultBlockState());
        PlacementStorage.of(loadedChunk(helper, fence.center())).add(fence);
        BlockPos anchor = fence.center().blockPos();

        // A query box entirely inside the cell ABOVE the anchor cell (y [sy+2.1, sy+2.4]) never
        // touches the anchor cell, yet the fence's 1.5-high voxels reach into it: the region
        // query must still find the fence and the collision iterator must yield it.
        AABB aboveBox = new AABB(sx + 0.4, sy + 2.1, sz + 0.4, sx + 0.6, sy + 2.4, sz + 0.6);
        helper.assertTrue(!level.noCollision(aboveBox), "the cell above the fence anchor must collide");
        List<PlacementCollisions.PlacementCollision> hits =
                PlacementCollisions.shapes(level, aboveBox, false, null);
        helper.assertTrue(hits.size() == 1, "expected exactly the fence shape, got " + hits.size());
        // Anchor-cell semantics match vanilla: consumers receive the fence's own cell, while the
        // world-space shape carries the beyond-cell reach.
        helper.assertTrue(hits.get(0).pos().equals(anchor), "expected the anchor pos " + anchor);
        helper.assertTrue(
                Math.abs(hits.get(0).shape().bounds().maxY - (sy + 2.5)) < 1.0E-6,
                "expected the yielded shape to reach sy+2.5");

        // Suffocation: a player whose box overlaps the fence's upper half must NOT register as
        // suffocating — vanilla fences are not full-block colliders (isSuffocating false), and
        // the beyond-cell voxels must not turn standing beside/into the fence top into push-out.
        Player observer = GameTestPlayers.mock(helper, GameType.CREATIVE);
        observer.moveTo(sx + 0.5, sy + 2.2, sz + 0.5, 0.0F, 0.0F);
        helper.assertTrue(
                !fence.state().isSuffocating(level, anchor),
                "the fence state must not be suffocating at its anchor");
        helper.assertTrue(
                PlacementCollisions.shapes(level, observer.getBoundingBox(), true, observer).isEmpty(),
                "overlapping the fence's upper half registered as suffocation");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void empty_collision_blocks_place_visual_only_records(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        helper.setBlock(SUPPORT, Blocks.DIRT);
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, cellCenter(supportAbs)));
        int before = storage.blockSnapshot().size();

        for (Block block : new Block[] {
            Blocks.REDSTONE_WIRE, Blocks.OAK_SAPLING, Blocks.TORCH, Blocks.OAK_BUTTON, Blocks.LEVER
        }) {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 2));
            Optional<Placement> placed = PlacementService.place(
                    helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                    PlacementTransform.IDENTITY, PlacementForm.BLOCK);

            helper.assertTrue(placed.isPresent(), "empty-collision " + block + " must place");
            BlockPlacement record = (BlockPlacement) placed.get();
            helper.assertTrue(record.state().is(block), "wrong resolved state for " + block);
            helper.assertTrue(
                    !record.localBox().halfExtents().equals(Vec3.ZERO),
                    block + " must retain a non-empty visual box");
            assertVisualOnly(helper, player, record);
            helper.assertTrue(
                    player.getItemInHand(InteractionHand.MAIN_HAND).getCount() == 1,
                    block + " must consume exactly one source item");
            helper.assertTrue(
                    storage.blockSnapshot().size() == before + 1,
                    block + " must write exactly one placement record");
            helper.assertTrue(storage.remove(record), "failed to reset the record for " + block);
        }

        helper.assertTrue(storage.blockSnapshot().size() == before, "record reset changed storage size");
        helper.assertBlockPresent(Blocks.DIRT, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void invalid_original_support_rejects_without_consumption(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SAPLING, 2));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, cellCenter(supportAbs)));
        int before = storage.blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isEmpty(), "a sapling must not survive on stone");
        helper.assertTrue(storage.blockSnapshot().size() == before, "rejected support wrote a record");
        helper.assertTrue(
                player.getItemInHand(InteractionHand.MAIN_HAND).getCount() == 2,
                "rejected support consumed the source");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void standing_and_wall_items_use_their_original_wall_states(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockPos wall = SUPPORT.above().south();
        helper.setBlock(wall, Blocks.STONE);
        BlockHitResult hit = new BlockHitResult(
                new Vec3(supportAbs.getX() + 0.5, supportAbs.getY() + 1.5, supportAbs.getZ() + 1.0),
                Direction.NORTH, helper.absolutePos(wall), false);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, cellCenter(supportAbs)));
        int before = storage.blockSnapshot().size();

        for (Block block : new Block[] {Blocks.TORCH, Blocks.VINE}) {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 2));
            Optional<Placement> placed = PlacementService.place(
                    helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                    PlacementTransform.IDENTITY, PlacementForm.BLOCK);

            helper.assertTrue(placed.isPresent(), block + " must resolve against the wall");
            BlockPlacement record = (BlockPlacement) placed.get();
            helper.assertTrue(
                    record.state().is(block == Blocks.TORCH ? Blocks.WALL_TORCH : Blocks.VINE),
                    block + " did not use its original wall state: " + record.state());
            assertVisualOnly(helper, player, record);
            helper.assertTrue(storage.remove(record), "failed to reset wall record for " + block);
        }

        helper.assertTrue(storage.blockSnapshot().size() == before, "wall records changed storage size");
        helper.assertBlockPresent(Blocks.STONE, wall);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void coral_plants_and_fans_resolve_in_water_without_world_writes(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        helper.setBlock(SUPPORT, Blocks.DIRT);
        helper.setBlock(SUPPORT.above(), Blocks.WATER);
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, cellCenter(supportAbs)));
        int before = storage.blockSnapshot().size();

        for (Block block : new Block[] {Blocks.FIRE_CORAL, Blocks.FIRE_CORAL_FAN}) {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block, 2));
            Optional<Placement> placed = PlacementService.place(
                    helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                    PlacementTransform.IDENTITY, PlacementForm.BLOCK);

            helper.assertTrue(placed.isPresent(), block + " must resolve in its vanilla water context");
            BlockPlacement record = (BlockPlacement) placed.get();
            helper.assertTrue(record.state().is(block), "wrong coral state for " + block);
            helper.assertTrue(
                    record.state().getValue(BlockStateProperties.WATERLOGGED),
                    block + " must retain its waterlogged state");
            assertVisualOnly(helper, player, record);
            helper.assertTrue(storage.remove(record), "failed to reset coral record for " + block);
        }

        helper.assertTrue(storage.blockSnapshot().size() == before, "coral records changed storage size");
        helper.assertBlockPresent(Blocks.DIRT, SUPPORT);
        helper.assertBlockPresent(Blocks.WATER, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void double_high_plant_derives_upper_and_keeps_vanilla_upper_rejection(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        helper.setBlock(SUPPORT, Blocks.DIRT);
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, cellCenter(supportAbs)));
        int before = storage.blockSnapshot().size();
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.TALL_GRASS, 2));

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "tall grass must place with a replaceable upper cell");
        BlockPlacement record = (BlockPlacement) placed.get();
        PlacementShape.SecondPart second = PlacementShape.secondPart(record.state());
        helper.assertTrue(second != null, "tall grass did not derive an upper part");
        helper.assertTrue(
                second.state().getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER,
                "derived tall plant part is not UPPER");
        assertVisualOnly(helper, player, record);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above().above());
        helper.assertTrue(storage.remove(record), "failed to reset tall grass record");

        helper.setBlock(SUPPORT.above().above(), Blocks.STONE);
        Optional<Placement> rejected = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(rejected.isEmpty(), "a solid upper cell must reject the original tall plant");
        helper.assertTrue(storage.blockSnapshot().size() == before, "upper rejection wrote a record");
        helper.assertTrue(
                player.getItemInHand(InteractionHand.MAIN_HAND).getCount() == 1,
                "upper rejection must not consume the remaining source");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void non_full_block_records_roundtrip_through_chunk_nbt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // All six representative placements coexist in one cell (Q17): fence, ground lantern,
        // stairs, floor button and floor lever anchor at C's center (units y+96) on the support
        // top; the hanging lantern anchors 1/8 below the stone lid (units y+120). Every state
        // property (hanging, face/facing, half/shape, fence connections) must survive chunk NBT.
        helper.setBlock(SUPPORT.above().above(), Blocks.STONE);
        PlacementPos center = cellCenter(supportAbs);
        PlacementPos lanternCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 120,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, center);
        chunk.setUnsaved(false);
        BlockHitResult topHit = topFaceHit(supportAbs, 0.5, 0.5);
        List<BlockPlacement> expected = new ArrayList<>();
        for (Block item : new Block[] {
                Blocks.OAK_FENCE, Blocks.LANTERN, Blocks.OAK_STAIRS, Blocks.OAK_BUTTON, Blocks.LEVER}) {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
            Optional<Placement> placed = PlacementService.place(
                    level, player, InteractionHand.MAIN_HAND, topHit, 0.0,
                    PlacementTransform.IDENTITY, PlacementForm.BLOCK);
            helper.assertTrue(placed.isPresent(), item + " placement was rejected");
            expected.add((BlockPlacement) placed.get());
        }
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.LANTERN));
        Optional<Placement> hanging = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(sx + 0.5, sy + 2.0, sz + 0.5), Direction.DOWN, supportAbs.above().above(), false),
                0.0, PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(hanging.isPresent(), "the hanging lantern placement was rejected");
        expected.add((BlockPlacement) hanging.get());
        helper.assertTrue(chunk.isUnsaved(), "placement must mark the chunk unsaved");
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center, lanternCenter).equals(expected),
                "expected all six records before the roundtrip");

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> entries = new ArrayList<>(entriesFor(list, center));
        entries.addAll(entriesFor(list, lanternCenter));
        helper.assertTrue(entries.size() == 6, "expected six NBT entries at the two centers, got " + entries.size());
        List<String> names = new ArrayList<>();
        for (CompoundTag entry : entries) {
            CompoundTag stateTag = entry.getCompound("state");
            String name = stateTag.getString("Name");
            names.add(name);
            if (name.equals("minecraft:lantern")) {
                boolean atHangingCenter = entry.getInt("y") == lanternCenter.y();
                helper.assertTrue(
                        stateTag.getCompound("Properties").getString("hanging")
                                .equals(atHangingCenter ? "true" : "false"),
                        "expected NBT hanging=" + atHangingCenter + " to survive, got " + stateTag);
            }
        }
        helper.assertTrue(
                names.containsAll(List.of("minecraft:oak_fence", "minecraft:lantern", "minecraft:oak_stairs",
                        "minecraft:oak_button", "minecraft:lever")),
                "expected all representative NBT states, got " + names);

        ChunkPos chunkPos = chunk.getPos();
        ProtoChunk restored = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, restored, expected, "the first read", center, lanternCenter);
        ProtoChunk reread = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, reread, expected, "the repeated read", center, lanternCenter);
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertRestoredEquals(helper, promoted, expected, "the ProtoChunk-to-LevelChunk promotion", center, lanternCenter);
        helper.assertTrue(
                restored.getBlockState(supportAbs).is(Blocks.STONE),
                "the support stone must survive the roundtrip, got " + restored.getBlockState(supportAbs));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void non_full_block_state_ids_roundtrip_through_placed_payload_codec(GameTestHelper helper) {
        // All six representative non-full-block states: the vanilla state id must survive the
        // S2C wire codec and map back to the exact state, so the client derives the same box.
        BlockState[] states = {
            Blocks.LANTERN.defaultBlockState(),
            Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true),
            Blocks.OAK_BUTTON.defaultBlockState()
                    .setValue(FaceAttachedHorizontalDirectionalBlock.FACE, AttachFace.WALL)
                    .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH),
            Blocks.OAK_STAIRS.defaultBlockState()
                    .setValue(StairBlock.FACING, Direction.SOUTH)
                    .setValue(StairBlock.HALF, Half.TOP)
                    .setValue(StairBlock.SHAPE, StairsShape.STRAIGHT),
            Blocks.OAK_FENCE.defaultBlockState(),
            Blocks.LEVER.defaultBlockState()
                    .setValue(FaceAttachedHorizontalDirectionalBlock.FACE, AttachFace.FLOOR)
                    .setValue(HorizontalDirectionalBlock.FACING, Direction.SOUTH),
        };
        PlacementPos center = cellCenter(helper.absolutePos(SUPPORT));
        for (BlockState state : states) {
            PlacementPlacedPayload payload = new PlacementPlacedPayload(new BlockPlacement(center, state));
            RegistryFriendlyByteBuf buffer =
                    new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
            PlacementPlacedPayload.STREAM_CODEC.encode(buffer, payload);
            PlacementPlacedPayload decoded = PlacementPlacedPayload.STREAM_CODEC.decode(buffer);
            helper.assertValueEqual(decoded, payload, "the placed payload after a wire roundtrip of " + state);
            helper.assertTrue(
                    ((BlockPlacement) decoded.placement()).state().equals(state),
                    "expected the decoded state id to map back to " + state + ", got "
                            + ((BlockPlacement) decoded.placement()).state());
        }
        helper.succeed();
    }

    private static void assertVisualOnly(GameTestHelper helper, Player player, Placement placement) {
        PlacementShape shape = PlacementShape.of(placement);
        AABB bounds = shape.bounds();
        Vec3 center = bounds.getCenter();
        helper.assertTrue(
                PlacementCollisions.shapes(helper.getLevel(), bounds, false, null).isEmpty(),
                "empty-collision placement contributed a physical shape");
        helper.assertTrue(helper.getLevel().noCollision(bounds), "vanilla physics collided with the visual-only box");

        ClipContext clip = new ClipContext(
                center.add(0.0, 2.0, 0.0), center.subtract(0.0, 2.0, 0.0),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player);
        helper.assertTrue(
                PlacementCollisions.clip(helper.getLevel(), clip, null) == null,
                "COLLIDER ray struck an empty-collision placement");

        Vec3 originalPosition = player.position();
        float originalYRot = player.getYRot();
        float originalXRot = player.getXRot();
        player.moveTo(center.x, center.y + 0.5, center.z, 0.0F, 90.0F);
        BlockHitResult miss = BlockHitResult.miss(player.getEyePosition(), Direction.UP, BlockPos.ZERO);
        Optional<PlacementTargeting.Target> picked = PlacementTargeting.pick(helper.getLevel(), player, miss);
        player.moveTo(originalPosition.x, originalPosition.y, originalPosition.z, originalYRot, originalXRot);
        helper.assertTrue(
                picked.isPresent() && picked.get().placement().equals(placement),
                "visual-only placement must remain targetable through its exact OBB");
    }

    private static void assertBounds(
            GameTestHelper helper, AABB bounds,
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        helper.assertTrue(
                Math.abs(bounds.minX - minX) < 1.0E-6 && Math.abs(bounds.minY - minY) < 1.0E-6
                        && Math.abs(bounds.minZ - minZ) < 1.0E-6 && Math.abs(bounds.maxX - maxX) < 1.0E-6
                        && Math.abs(bounds.maxY - maxY) < 1.0E-6 && Math.abs(bounds.maxZ - maxZ) < 1.0E-6,
                "expected box [" + minX + "," + minY + "," + minZ + "]->[" + maxX + "," + maxY + "," + maxZ
                        + "], got " + bounds);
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

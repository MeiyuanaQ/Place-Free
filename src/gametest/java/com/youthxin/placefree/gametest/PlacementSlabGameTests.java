package com.youthxin.placefree.gametest;

import com.mojang.authlib.GameProfile;
import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.PlacementBrokenPayload;
import com.youthxin.placefree.placement.PlacementPlacedPayload;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementOutline;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.AttachmentHolder;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.payload.SyncAttachmentsPayload;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

/**
 * Issue 37 half-brick end-to-end placement: a slab's geometry comes from its state-driven
 * LocalBox (bottom slab half extents (0.5,0.25,0.5) offset (0,-0.25,0); top slab the mirrored
 * offset), not a hardcoded unit cube. Drives the real placement service with mock creative and
 * survival players and observes only the public storage snapshot, the vanilla grid, entity
 * physics, chunk NBT and the S2C wire. Expectations are hand-computed literals; the production
 * geometry is only ever the thing under test, never the source of an expected value.
 *
 * <p>Arena note: the template is [1,2,1] with its stone at relative SUPPORT=(0,1,0); the only
 * free interior cell is C = SUPPORT.above() and the vanilla framework encases the structure with
 * a barrier LID at relative (0,3,0) = supportY+2. Tests open or replace that lid with
 * {@code helper.setBlock} (arena setup, as the sibling suites do) so an upward pick strikes a real
 * DOWN face or an entity can rest above the placement top; no test ever writes C except the
 * coexistence fixture, which deliberately shares it with a vanilla stone.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementSlabGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final String PLACEMENTS_KEY = "placefree:block_placements";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void bottom_slab_on_support_top_places_half_height_box(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SLAB));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sy = supportAbs.getY();
        // Synthetic UP hit on the support top at (0.31, 0.19). Vanilla SlabBlock.getStateForPlacement
        // maps a clicked UP face to SlabType.BOTTOM. The bottom slab's state-driven local box is
        // half extents (0.5,0.25,0.5), offset (0,-0.25,0), so placeAgainst lifts the anchor by
        // support(0.25) - offsetProjection(-0.25) = 0.5: anchor y = sy+1.5.
        BlockHitResult hit = topFaceHit(supportAbs, 0.31, 0.19);
        PlacementPos expected = fractionalBottomCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the bottom slab placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(Blocks.OAK_SLAB.defaultBlockState()),
                "expected the bottom oak slab state, got " + ((BlockPlacement) placed.get()).state());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().getValue(SlabBlock.TYPE) == SlabType.BOTTOM,
                "expected SlabType.BOTTOM, got " + ((BlockPlacement) placed.get()).state().getValue(SlabBlock.TYPE));
        // Hand-computed box: anchor (sx+0.3125, sy+1.5, sz+0.1875), offset (0,-0.25,0) ->
        // boxCenter y sy+1.25, half extent 0.25 -> y [sy+1, sy+1.5] (half height, not a full cube).
        AABB bounds = PlacementShape.of(placed.get()).bounds();
        helper.assertTrue(
                Math.abs(bounds.minY - (sy + 1.0)) < 1.0E-6 && Math.abs(bounds.maxY - (sy + 1.5)) < 1.0E-6,
                "expected the half-height box y [sy+1, sy+1.5], got " + bounds);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement");
        // Measured snapshot: the item-form slab uses the same half-height extents but centered
        // on the anchor (offset 0); placeAgainst lifts the anchor by the 0.25 half extent, so the
        // world box is the same bottom half-height box y [sy+1, sy+1.5]. Hand-computed literals.
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SLAB));
        ItemGeometry slabGeometry = new ItemGeometry(new Vec3(0.5, 0.25, 0.5), 0.8F);
        Optional<Placement> itemForm = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.ITEM, slabGeometry);
        helper.assertTrue(itemForm.isPresent(), "the item-form slab placement was rejected");
        helper.assertTrue(
                itemForm.get() instanceof ItemPlacement,
                "expected an item placement for the item-form slab, got " + itemForm.get());
        PlacementShape.LocalBox itemBox = ((ItemPlacement) itemForm.get()).localBox();
        helper.assertTrue(
                Math.abs(itemBox.halfExtents().x - 0.5) < 1.0E-6
                        && Math.abs(itemBox.halfExtents().y - 0.25) < 1.0E-6
                        && Math.abs(itemBox.halfExtents().z - 0.5) < 1.0E-6
                        && Math.abs(itemBox.offset().x) < 1.0E-6
                        && Math.abs(itemBox.offset().y) < 1.0E-6
                        && Math.abs(itemBox.offset().z) < 1.0E-6,
                "expected centered half extents (0.5,0.25,0.5) offset (0,0,0), got " + itemBox);
        AABB itemBounds = PlacementShape.of(itemForm.get()).bounds();
        helper.assertTrue(
                Math.abs(itemBounds.minY - (sy + 1.0)) < 1.0E-6
                        && Math.abs(itemBounds.maxY - (sy + 1.5)) < 1.0E-6,
                "expected the measured item-form half-height box y [sy+1, sy+1.5], got " + itemBounds);

        // Legacy path: no snapshot keeps the state-derived offset box. The measured placement
        // consumed the single held slab, so refill the hand first. The explicit-hit overload
        // skips the re-pick, so the geometry item cannot shadow the support surface.
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SLAB));
        Optional<Placement> legacyForm = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.ITEM);
        helper.assertTrue(legacyForm.isPresent(), "the legacy item-form slab placement was rejected");
        PlacementShape.LocalBox legacyBox = ((ItemPlacement) legacyForm.get()).localBox();
        helper.assertTrue(
                Math.abs(legacyBox.halfExtents().x - 0.5) < 1.0E-6
                        && Math.abs(legacyBox.halfExtents().y - 0.25) < 1.0E-6
                        && Math.abs(legacyBox.halfExtents().z - 0.5) < 1.0E-6
                        && Math.abs(legacyBox.offset().x) < 1.0E-6
                        && Math.abs(legacyBox.offset().y + 0.25) < 1.0E-6
                        && Math.abs(legacyBox.offset().z) < 1.0E-6,
                "expected legacy half extents (0.5,0.25,0.5) offset (0,-0.25,0), got " + legacyBox);
        AABB legacyBounds = PlacementShape.of(legacyForm.get()).bounds();
        helper.assertTrue(
                Math.abs(legacyBounds.minY - (sy + 1.0)) < 1.0E-6
                        && Math.abs(legacyBounds.maxY - (sy + 1.5)) < 1.0E-6,
                "expected the legacy item-form half-height box y [sy+1, sy+1.5], got " + legacyBounds);
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void top_slab_against_lid_underside_places_mirrored_box(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SLAB));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Replace the barrier lid with stone so the upward pick strikes a real DOWN face. The eye
        // sits in C at sy+1.9 looking straight up; the vanilla pick hits the lid underside at sy+2.0.
        // Vanilla SlabBlock.getStateForPlacement maps a clicked DOWN face to SlabType.TOP. The top
        // slab local box is half extents (0.5,0.25,0.5), offset (0,+0.25,0); placeAgainst along the
        // DOWN normal lowers the anchor by support(0.25) - offsetProjection(-0.25) = 0.5:
        // anchor y = sy+2 - 0.5 = sy+1.5 -> units (32,96,32).
        helper.setBlock(SUPPORT.above().above(), Blocks.STONE);
        player.moveTo(sx + 0.5, sy + 1.9 - player.getEyeHeight(), sz + 0.5, 180.0F, -90.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult vanilla = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanilla instanceof BlockHitResult blockHit
                        && blockHit.getBlockPos().equals(supportAbs.above().above())
                        && blockHit.getDirection() == Direction.DOWN,
                "expected the upward pick to strike the lid underside DOWN, got " + vanilla);
        PlacementPos expected = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expected);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the top slab placement was rejected");
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().getValue(SlabBlock.TYPE) == SlabType.TOP,
                "expected SlabType.TOP, got " + ((BlockPlacement) placed.get()).state());
        // Hand-computed mirrored box: anchor (sx+0.5, sy+1.5, sz+0.5), offset (0,+0.25,0) ->
        // boxCenter y sy+1.75, half extent 0.25 -> y [sy+1.5, sy+2].
        AABB bounds = PlacementShape.of(placed.get()).bounds();
        helper.assertTrue(
                Math.abs(bounds.minY - (sy + 1.5)) < 1.0E-6 && Math.abs(bounds.maxY - (sy + 2.0)) < 1.0E-6,
                "expected the mirrored half-height box y [sy+1.5, sy+2], got " + bounds);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void full_block_places_flush_on_bottom_slab_top(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Bottom slab centered in C: its collision top is sy+1.5, not the cell top sy+2.
        BlockPlacement slab = new BlockPlacement(cellCenter(supportAbs), Blocks.OAK_SLAB.defaultBlockState());
        PlacementStorage.of(loadedChunk(helper, slab.center())).add(slab);
        // Eye at sy+1.9 looking down: the vanilla pick reaches the support top sy+1.0 (farther),
        // but the placement pick strikes the slab top sy+1.5 (nearer). Holding STONE places a full
        // cube flush on that top: anchor y = sy+1.5 + 0.5 = sy+2.0 -> units sy*64+128.
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        player.moveTo(sx + 0.5, sy + 1.9 - player.getEyeHeight(), sz + 0.5, 180.0F, 90.0F);
        player.setYHeadRot(player.getYRot());
        HitResult vanilla = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanilla instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(supportAbs),
                "expected the vanilla pick to reach the support top, got " + vanilla);

        Optional<Placement> placed = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "the flush full-block placement was rejected");
        PlacementPos expected = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 128,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected flush center " + expected + ", got " + placed.get().center());
        helper.assertTrue(
                ((BlockPlacement) placed.get()).state().equals(Blocks.STONE.defaultBlockState()),
                "expected a stone placement, got " + ((BlockPlacement) placed.get()).state());
        // The new cube's bottom face lands exactly on the slab top sy+1.5 (flush, no gap/overlap).
        AABB bounds = PlacementShape.of(placed.get()).bounds();
        helper.assertTrue(
                Math.abs(bounds.minY - (sy + 1.5)) < 1.0E-6,
                "expected the full block flush on the slab top sy+1.5, got minY=" + bounds.minY);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void bottom_slab_supports_standing_entity_at_half_height(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Open the lid so an entity can rest above the slab top at sy+1.5.
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        BlockPlacement slab = new BlockPlacement(cellCenter(supportAbs), Blocks.OAK_SLAB.defaultBlockState());
        PlacementStorage.of(loadedChunk(helper, slab.center())).add(slab);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());

        // A box bottom at sy+1.6 swept down 1 clamps at the slab top sy+1.5: 1.6 - 1.5 = 0.1. The
        // support stone top (sy+1) is farther, so the half-height slab is the only collider reached.
        AABB aboveTop = new AABB(sx + 0.25, sy + 1.6, sz + 0.25, sx + 0.75, sy + 2.2, sz + 0.75);
        Vec3 response = Entity.collideBoundingBox(null, new Vec3(0.0, -1.0, 0.0), aboveTop, level, List.of());
        helper.assertTrue(
                Math.abs(response.x) < 1.0E-9 && Math.abs(response.z) < 1.0E-9 && Math.abs(response.y + 0.1) < 1.0E-9,
                "expected the slab top to clamp the fall to (0,-0.1,0), got " + response);
        // Strictly above the half-height top is empty; inside the slab is solid.
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.25, sy + 1.55, sz + 0.25, sx + 0.75, sy + 1.65, sz + 0.75)),
                "0.05 above the slab top (sy+1.5) must be empty");
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.25, sy + 1.1, sz + 0.25, sx + 0.75, sy + 1.4, sz + 0.75)),
                "the slab interior must collide");

        // Real gravity: an armor stand dropped 1.0 above the top rests exactly on sy+1.5.
        ArmorStand stand = helper.spawn(
                EntityType.ARMOR_STAND, helper.relativeVec(new Vec3(sx + 0.5, sy + 2.5, sz + 0.5)));
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(stand.onGround(), "the armor stand never landed on the slab");
            helper.assertTrue(
                    Math.abs(stand.getY() - (sy + 1.5)) < 1.0E-6
                            && Math.abs(stand.getX() - (sx + 0.5)) < 1.0E-6
                            && Math.abs(stand.getZ() - (sz + 0.5)) < 1.0E-6,
                    "expected the armor stand resting at (" + (sx + 0.5) + ", " + (sy + 1.5) + ", "
                            + (sz + 0.5) + "), got " + stand.position());
            helper.succeed();
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void arrow_is_blocked_by_bottom_slab_collision_shape(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Open the lid so the arrow can fall onto the slab top at sy+1.5.
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        BlockPlacement slab = new BlockPlacement(cellCenter(supportAbs), Blocks.OAK_SLAB.defaultBlockState());
        PlacementStorage.of(loadedChunk(helper, slab.center())).add(slab);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());

        // A real arrow dropped from sy+3.2 straight down at 0.5/tick. AbstractArrow.tick clips
        // ClipContext.Block.COLLIDER, which must strike the slab voxel top at sy+1.5; cell C is air
        // in the vanilla grid, so without the placement the arrow would fall through to the support
        // stone top at sy+1 and rest near sy+1.05 instead.
        Arrow arrow = helper.spawn(
                EntityType.ARROW, helper.relativeVec(new Vec3(sx + 0.5, sy + 3.2, sz + 0.5)));
        arrow.setDeltaMovement(new Vec3(0.0, -0.5, 0.0));
        helper.runAfterDelay(10, () -> {
            // 1.21.1 exposes no public inGround accessor; AbstractArrow.isPickable() is
            // `super.isPickable() && !inGround`, so a stuck arrow is not pickable.
            helper.assertTrue(!arrow.isPickable(), "the arrow never stuck in the slab (still in flight)");
            // onHitBlock backs the arrow 0.05 off the strike along its motion, then adds the
            // remaining delta (hit - pos): the resting y is exactly strike + 0.05 = sy+1.55.
            helper.assertTrue(
                    Math.abs(arrow.getY() - (sy + 1.55)) < 1.0E-6,
                    "expected the arrow blocked at the slab top sy+1.5 (resting y " + (sy + 1.55)
                            + "), got y=" + arrow.getY());
            helper.assertTrue(
                    Math.abs(arrow.getX() - (sx + 0.5)) < 1.0E-9 && Math.abs(arrow.getZ() - (sz + 0.5)) < 1.0E-9,
                    "the arrow drifted sideways off the slab, got " + arrow.position());
            helper.succeed();
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void downward_pick_strikes_bottom_slab_top_not_cell_top(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        BlockPlacement slab = new BlockPlacement(cellCenter(supportAbs), Blocks.OAK_SLAB.defaultBlockState());
        PlacementStorage.of(loadedChunk(helper, slab.center())).add(slab);
        // Eye at sy+1.9 above the slab center looking down: the exact-OBB pick strikes the real
        // slab top sy+1.5 with outward normal UP, not the cell top sy+2. distance² = (1.9-1.5)² = 0.16.
        player.moveTo(sx + 0.5, sy + 1.9 - player.getEyeHeight(), sz + 0.5, 180.0F, 90.0F);
        player.setYHeadRot(player.getYRot());
        HitResult vanilla = player.pick(player.blockInteractionRange(), 1.0F, false);

        Optional<PlacementTargeting.Target> target = PlacementTargeting.pick(level, player, vanilla);

        helper.assertTrue(target.isPresent(), "the exact-OBB pick missed the bottom slab");
        PlacementTargeting.Target struck = target.get();
        helper.assertTrue(struck.placement().equals(slab), "expected the slab placement, got " + struck.placement());
        helper.assertTrue(
                Math.abs(struck.location().y - (sy + 1.5)) < 1.0E-6
                        && Math.abs(struck.location().x - (sx + 0.5)) < 1.0E-6
                        && Math.abs(struck.location().z - (sz + 0.5)) < 1.0E-6,
                "expected the strike on the slab top sy+1.5, got " + struck.location());
        helper.assertTrue(
                Math.abs(struck.normal().y - 1.0) < 1.0E-6
                        && Math.abs(struck.normal().x) < 1.0E-6 && Math.abs(struck.normal().z) < 1.0E-6,
                "expected the outward UP normal, got " + struck.normal());
        helper.assertTrue(
                Math.abs(struck.distanceSquared() - 0.16) < 1.0E-6,
                "expected strike distance² 0.16, got " + struck.distanceSquared());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void slab_pair_and_vanilla_block_coexist_and_break_selectively(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SLAB));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // A vanilla stone occupies C; both slabs anchor at the same cell center (32,96,32). The lid
        // becomes stone so the DOWN hit resolves a TOP slab. Bottom box y [sy+1,sy+1.5], top box
        // y [sy+1.5,sy+2]: they touch but never overlap, and storage keeps two distinct records.
        helper.setBlock(SUPPORT.above(), Blocks.STONE);
        helper.setBlock(SUPPORT.above().above(), Blocks.STONE);
        PlacementPos center = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> bottom = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        Optional<Placement> top = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(sx + 0.5, sy + 2.0, sz + 0.5), Direction.DOWN, supportAbs.above().above(), false),
                0.0, PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(bottom.isPresent() && top.isPresent(), "the slab pair placement was rejected");
        helper.assertTrue(
                bottom.get().center().equals(center) && top.get().center().equals(center),
                "both slabs must share the anchor " + center);
        helper.assertTrue(
                ((BlockPlacement) bottom.get()).state().getValue(SlabBlock.TYPE) == SlabType.BOTTOM
                        && ((BlockPlacement) top.get()).state().getValue(SlabBlock.TYPE) == SlabType.TOP,
                "expected a bottom and a top slab");
        List<BlockPlacement> after = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                after.size() == before + 2,
                "expected two distinct records (no merge), got " + (after.size() - before));
        helper.assertTrue(
                recordsAt(after, center).equals(List.of((BlockPlacement) bottom.get(), (BlockPlacement) top.get())),
                "expected both slab records in insertion order, got " + after);
        helper.assertBlockPresent(Blocks.STONE, SUPPORT.above());
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);

        // Creative break from eye sy+1.4 inside the bottom slab looking down: containment is a
        // distance-0 hit on the bottom slab; the top slab box is above the ray, so only the bottom
        // slab is removed, leaving its remembered outline behind. The top slab and the co-located
        // vanilla stone survive.
        player.moveTo(sx + 0.5, sy + 1.4 - player.getEyeHeight(), sz + 0.5, 180.0F, 90.0F);
        player.setYHeadRot(player.getYRot());
        Optional<Placement> broken = PlacementService.startBreaking(level, player);
        helper.assertTrue(
                broken.isPresent() && broken.get().equals(bottom.get()),
                "expected the bottom slab to break, got " + broken);
        List<BlockPlacement> afterBreak = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                afterBreak.size() == before + 1,
                "expected exactly one removal, got " + (before + 2 - afterBreak.size()));
        helper.assertTrue(!afterBreak.contains(bottom.get()), "the bottom slab is still stored");
        helper.assertTrue(afterBreak.contains(top.get()), "the top slab was removed");
        // The service-placed bottom slab is remembered: its off-field break leaves a persistent
        // no-owner outline in the outline partition (the real-placement snapshot never shows it).
        List<PlacementOutline> outlines = new ArrayList<>();
        for (PlacementOutline outline : PlacementStorage.of(chunk).outlines()) {
            if (outline.center().equals(center)) {
                outlines.add(outline);
            }
        }
        helper.assertTrue(
                outlines.equals(List.of(new PlacementOutline(bottom.get(), true))),
                "expected one remembered no-owner outline for the broken bottom slab, got " + outlines);
        helper.assertBlockPresent(Blocks.STONE, SUPPORT.above());
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 250)
    public static void survival_slab_break_follows_vanilla_loot_rules(GameTestHelper helper) {
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Five floating slab targets in separate columns high above every arena so no other test's
        // structure or barrier can enter their aim rays. Wave 1 (tick 6): A=0 bottom+diamond pick
        // -> 1 slab; C=2 double+diamond pick -> 2 slabs; D=3 silk-touch pick -> 1 slab (not
        // cobblestone); E=4 fortune-III pick -> 1 slab (no fortune bonus). Wave 2 (tick 150):
        // B=1 bottom+bare hand -> break commits, 0 drops (correct-tool gate).
        //
        // Slab hardness 2.0; diamond pickaxe dig speed 8.0, correct tool -> progress/tick =
        // 8/2/30 = 0.13333. Vanilla threshold progress*(elapsed+1) >= 0.7 breaks at elapsed 5
        // (0.13333*6 = 0.8); tick 6 gives margin (0.13333*7 = 0.9333). Bare hand: no correct tool
        // -> progress = 1/2/100 = 0.005, needs elapsed+1 >= 140 -> elapsed 139; tick 150 clears it
        // (0.005*151 = 0.755 >= 0.7).
        int baseY = supportAbs.getY() + 10;
        BlockState bottom = Blocks.COBBLESTONE_SLAB.defaultBlockState();
        BlockState doubleSlab = bottom.setValue(SlabBlock.TYPE, SlabType.DOUBLE);
        BlockState[] states = {bottom, bottom, doubleSlab, bottom, bottom};
        HolderLookup.RegistryLookup<Enchantment> enchantments =
                helper.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        ItemStack silkTouchPickaxe = new ItemStack(Items.DIAMOND_PICKAXE);
        silkTouchPickaxe.enchant(enchantments.getOrThrow(Enchantments.SILK_TOUCH), 1);
        ItemStack fortunePickaxe = new ItemStack(Items.DIAMOND_PICKAXE);
        fortunePickaxe.enchant(enchantments.getOrThrow(Enchantments.FORTUNE), 3);
        ItemStack[] tools = {
            new ItemStack(Items.DIAMOND_PICKAXE), ItemStack.EMPTY, new ItemStack(Items.DIAMOND_PICKAXE),
            silkTouchPickaxe, fortunePickaxe
        };
        BlockPlacement[] targets = new BlockPlacement[5];
        Player[] players = new Player[5];
        AABB[] dropAreas = new AABB[5];
        for (int i = 0; i < 5; i++) {
            int x = supportAbs.getX() + 3 + i * 3;
            PlacementPos center = new PlacementPos(
                    x * UNITS_PER_BLOCK + 32,
                    baseY * UNITS_PER_BLOCK + 32,
                    supportAbs.getZ() * UNITS_PER_BLOCK + 32);
            targets[i] = new BlockPlacement(center, states[i]);
            PlacementStorage.of(loadedChunk(helper, center)).add(targets[i]);
            dropAreas[i] = AABB.ofSize(
                    new Vec3(x + 0.5, baseY + 0.5, supportAbs.getZ() + 0.5), 3.0, 14.0, 3.0);
            for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, dropAreas[i])) {
                entity.discard();
            }
            players[i] = GameTestPlayers.mock(helper, GameType.SURVIVAL);
            players[i].moveTo(
                    x + 0.5, baseY + 1.4 - players[i].getEyeHeight(), supportAbs.getZ() + 0.5, 180.0F, 90.0F);
            players[i].setYHeadRot(players[i].getYRot());
            // Vanilla divides dig speed by five while airborne; the fixture simulates a grounded player.
            players[i].setOnGround(true);
            players[i].setItemInHand(InteractionHand.MAIN_HAND, tools[i]);
        }
        for (int i = 0; i < 5; i++) {
            helper.assertTrue(
                    PlacementService.startBreaking(helper.getLevel(), players[i]).isEmpty(),
                    "survival START must not insta-break slab target " + i);
        }
        helper.runAfterDelay(6, () -> {
            int[] wave1 = {0, 2, 3, 4};
            for (int i : wave1) {
                Optional<Placement> broken = PlacementService.stopBreaking(helper.getLevel(), players[i]);
                helper.assertTrue(
                        broken.isPresent() && broken.get().equals(targets[i]),
                        "pickaxe target " + i + " must break after the vanilla hardness delay");
                helper.assertTrue(
                        !PlacementStorage.of(loadedChunk(helper, targets[i].center())).blockSnapshot().contains(targets[i]),
                        "target " + i + " must be removed from storage");
            }
            helper.assertTrue(
                    itemCount(helper, dropAreas[0], Blocks.COBBLESTONE_SLAB.asItem()) == 1,
                    "a bottom cobblestone slab must drop exactly one slab item");
            helper.assertTrue(
                    itemCount(helper, dropAreas[2], Blocks.COBBLESTONE_SLAB.asItem()) == 2,
                    "a double slab must drop exactly two slab items");
            helper.assertTrue(
                    itemCount(helper, dropAreas[3], Blocks.COBBLESTONE_SLAB.asItem()) == 1
                            && itemCount(helper, dropAreas[3], Blocks.COBBLESTONE.asItem()) == 0,
                    "silk touch must drop one slab, not cobblestone");
            helper.assertTrue(
                    itemCount(helper, dropAreas[4], Blocks.COBBLESTONE_SLAB.asItem()) == 1,
                    "fortune III must still drop exactly one slab (no fortune bonus on slab loot)");
        });
        helper.runAfterDelay(150, () -> {
            Optional<Placement> broken = PlacementService.stopBreaking(helper.getLevel(), players[1]);
            helper.assertTrue(
                    broken.isPresent() && broken.get().equals(targets[1]),
                    "the bare-hand slab break must commit after the long no-tool delay");
            helper.assertTrue(
                    !PlacementStorage.of(loadedChunk(helper, targets[1].center())).blockSnapshot().contains(targets[1]),
                    "the bare-hand target must be removed from storage");
            helper.assertTrue(
                    itemCount(helper, dropAreas[1], Blocks.COBBLESTONE_SLAB.asItem()) == 0
                            && itemCount(helper, dropAreas[1], Blocks.COBBLESTONE.asItem()) == 0,
                    "a bare-hand slab break must not drop anything (correct-tool gate)");
            helper.succeed();
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void slab_records_roundtrip_through_chunk_nbt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SLAB));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Bottom slab on the support top, top slab against the (stone) lid underside: both anchor
        // at (32,96,32). Their distinct SlabType properties must survive chunk NBT write/read.
        helper.setBlock(SUPPORT.above().above(), Blocks.STONE);
        PlacementPos center = cellCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        chunk.setUnsaved(false);
        Optional<Placement> bottom = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        Optional<Placement> top = PlacementService.place(
                level, player, InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(sx + 0.5, sy + 2.0, sz + 0.5), Direction.DOWN, supportAbs.above().above(), false),
                0.0, PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(bottom.isPresent() && top.isPresent(), "the slab pair setup was rejected");
        helper.assertTrue(chunk.isUnsaved(), "placement must mark the chunk unsaved");
        List<BlockPlacement> expected = List.of((BlockPlacement) bottom.get(), (BlockPlacement) top.get());
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(expected),
                "expected both slab records before the roundtrip");

        CompoundTag tag = ChunkSerializer.write(level, chunk);
        ListTag list = placementsList(helper, tag);
        List<CompoundTag> entries = entriesFor(list, center);
        helper.assertTrue(entries.size() == 2, "expected two NBT entries at the shared center, got " + entries.size());
        // Both entries name oak_slab; their type properties are exactly bottom and top.
        List<String> types = new ArrayList<>();
        for (CompoundTag entry : entries) {
            assertStateName(helper, entry, "minecraft:oak_slab");
            types.add(entry.getCompound("state").getCompound("Properties").getString("type"));
        }
        helper.assertTrue(
                types.contains("bottom") && types.contains("top"),
                "expected NBT SlabType bottom and top to survive, got " + types);

        ChunkPos chunkPos = chunk.getPos();
        ProtoChunk restored = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, restored, expected, "the first read", center);
        ProtoChunk reread = readChunk(level, chunkPos, tag);
        assertRestoredEquals(helper, reread, expected, "the repeated read", center);
        LevelChunk promoted = new LevelChunk(level, restored, null);
        assertRestoredEquals(helper, promoted, expected, "the ProtoChunk-to-LevelChunk promotion", center);
        helper.assertTrue(
                restored.getBlockState(supportAbs).is(Blocks.STONE),
                "the support stone must survive the roundtrip, got " + restored.getBlockState(supportAbs));
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void slab_state_id_roundtrips_through_placed_payload_codec(GameTestHelper helper) {
        // A top slab's vanilla state id must survive the S2C wire codec and map back to the exact
        // state (including SlabType.TOP), so the client renders the mirrored half-height box.
        BlockState topState = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
        int stateId = Block.getId(topState);
        PlacementPos center = cellCenter(helper.absolutePos(SUPPORT));
        PlacementPlacedPayload payload = new PlacementPlacedPayload(new BlockPlacement(center, Block.stateById(stateId)));
        RegistryFriendlyByteBuf buffer =
                new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        PlacementPlacedPayload.STREAM_CODEC.encode(buffer, payload);
        PlacementPlacedPayload decoded = PlacementPlacedPayload.STREAM_CODEC.decode(buffer);
        helper.assertValueEqual(decoded, payload, "the slab placed payload after a wire roundtrip");
        helper.assertTrue(
                ((BlockPlacement) decoded.placement()).state().equals(topState),
                "expected the decoded state id to map back to the top slab state, got "
                        + ((BlockPlacement) decoded.placement()).state());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void slab_placement_broadcasts_state_id_to_tracking_client(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = cellCenter(supportAbs);
        CapturingConnection conn = new CapturingConnection();
        ServerPlayer player = loginSlabPlayer(helper, conn, supportAbs);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SLAB));
        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    Optional<Placement> placed = PlacementService.place(
                            level, player, InteractionHand.MAIN_HAND, topFaceHit(supportAbs, 0.5, 0.5), 0.0,
                            PlacementTransform.IDENTITY, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the online slab placement was rejected");
                    int stateId = Block.getId(((BlockPlacement) placed.get()).state());
                    // The tracking client receives the real S2C broadcast carrying the slab state id;
                    // a service placement's record carries rememberOutline=true.
                    helper.assertTrue(
                            placedFor(conn, center).contains(new PlacementPlacedPayload(new BlockPlacement(center, Block.stateById(stateId), PlacementTransform.IDENTITY, true))),
                            "expected a slab place broadcast for " + center + ", got " + placedFor(conn, center));
                    helper.assertTrue(
                            Block.stateById(stateId).getValue(SlabBlock.TYPE) == SlabType.BOTTOM,
                            "the broadcast state id must resolve to the bottom slab state");
                })
                .thenSucceed();
    }

    // Hand-computed center of C = SUPPORT.above(): world box [sx,sy+1,sz]->[sx+1,sy+2,sz+1],
    // center (sx+0.5, sy+1.5, sz+0.5) -> 1/64 units (32, 96, 32) relative to the support corner.
    private static PlacementPos cellCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
    }

    // Hand-computed 1/64 center for the (0.31, 0.19) top-face hit: round(0.31*64)=20,
    // round(1.5*64)=96, round(0.19*64)=12. Only the structure's absolute origin is added at
    // runtime; the quantization itself is never recomputed from the production algorithm.
    private static PlacementPos fractionalBottomCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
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

    private static int itemCount(GameTestHelper helper, AABB area, net.minecraft.world.item.Item item) {
        int count = 0;
        for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
            if (entity.getItem().is(item)) {
                count += entity.getItem().getCount();
            }
        }
        return count;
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

    // The single real-login path (as PlacementSyncGameTests): construct, aim, freeze gravity,
    // negotiate the mod's play channels, placeNewPlayer. The EmbeddedChannel login skips NeoForge's
    // configuration-phase negotiation, so declare the channels a connected client would have.
    private static ServerPlayer loginSlabPlayer(
            GameTestHelper helper, CapturingConnection connection, BlockPos supportAbs) {
        ServerLevel level = helper.getLevel();
        GameProfile profile = new GameProfile(UUID.randomUUID(), "slab-sync-test");
        ServerPlayer player =
                new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        player.setYHeadRot(player.getYRot());
        // Real players are ticked; noGravity keeps the aim fixed across the test's ticks.
        player.setNoGravity(true);
        new EmbeddedChannel(connection);
        ChannelAttributes.getOrCreateCommonChannels(connection, ConnectionProtocol.PLAY)
                .addAll(List.of(
                        PlacementPlacedPayload.TYPE.id(),
                        PlacementBrokenPayload.TYPE.id(),
                        SyncAttachmentsPayload.TYPE.id()));
        level.getServer()
                .getPlayerList()
                .placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
        player.setGameMode(GameType.CREATIVE);
        return player;
    }

    private static <T extends CustomPacketPayload> List<T> payloadsOf(CapturingConnection conn, Class<T> type) {
        List<T> matches = new ArrayList<>();
        for (CustomPacketPayload payload : conn.payloads) {
            if (type.isInstance(payload)) {
                matches.add(type.cast(payload));
            }
        }
        return matches;
    }

    // The batch shares chunk columns, so a connection also carries other tests' broadcasts;
    // filter to this test's own centers, not the whole payload type.
    private static List<PlacementPlacedPayload> placedFor(CapturingConnection conn, PlacementPos... centers) {
        Set<PlacementPos> wanted = Set.of(centers);
        List<PlacementPlacedPayload> matches = new ArrayList<>();
        for (PlacementPlacedPayload payload : payloadsOf(conn, PlacementPlacedPayload.class)) {
            if (wanted.contains(payload.center())) {
                matches.add(payload);
            }
        }
        return matches;
    }

    /**
     * A real {@link Connection} that records every custom payload the server sends to this client,
     * so assertions observe the actual S2C stream rather than a re-derived expectation.
     */
    private static final class CapturingConnection extends Connection {
        private final List<CustomPacketPayload> payloads = new ArrayList<>();

        private CapturingConnection() {
            super(PacketFlow.SERVERBOUND);
        }

        @Override
        public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {
            if (packet instanceof ClientboundCustomPayloadPacket custom) {
                this.payloads.add(custom.payload());
            }
            super.send(packet, listener, flush);
        }
    }
}

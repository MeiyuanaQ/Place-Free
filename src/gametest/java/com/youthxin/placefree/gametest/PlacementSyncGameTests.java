package com.youthxin.placefree.gametest;

import com.mojang.authlib.GameProfile;
import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.PlacementBrokenPayload;
import com.youthxin.placefree.placement.PlacementPlacedPayload;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementAttachments;
import com.youthxin.placefree.placement.PlacementCodec;
import com.youthxin.placefree.placement.PlacementOutline;
import com.youthxin.placefree.placement.PlacementOutlineTargeting;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.PlacementRetrieveRequestPayload;
import com.youthxin.placefree.placement.PlacementGeometryUpgradePayload;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.payload.SyncAttachmentsPayload;
import net.neoforged.neoforge.network.registration.ChannelAttributes;

/**
 * Issue 06 dedicated-server sync and server-authoritative validation. Unlike the single mock
 * player tests, these log in real {@link ServerPlayer}s through the vanilla
 * {@code PlayerList.placeNewPlayer}/{@code remove} path with a capturing {@link Connection}, so
 * the assertions observe the actual S2C payloads each online client receives: incremental
 * place broadcasts, the remembered break's full-layer chunk snapshot, the join/reconnect
 * chunk snapshot, and the absence of any broadcast when a request is rejected. The C2S
 * payloads carry nothing forgeable, so driving the same service entry points the network
 * handlers call is equivalent to driving the wire path.
 *
 * <p>The batch layout shares chunk columns, so snapshot and storage assertions filter to this
 * test's own centers and compare exact lists, never a loose contains.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementSyncGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);
    // Eye offset above the support for the standing aim straight down the center column.
    private static final double EYE_OFFSET = 1.4;
    // High enough that the downward pick exceeds the 4.5 block reach and returns MISS.
    private static final double OUT_OF_REACH_EYE_OFFSET = 8.4;

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void online_players_receive_same_placement_and_break(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        loginBystander(helper, bConn, supportAbs);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.0,
                            PlacementTransform.IDENTITY, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the online placement was rejected");
                    helper.assertTrue(
                            placed.get().center().equals(center),
                            "expected center " + center + ", got " + placed.get().center());
                    int stateId = Block.getId(((BlockPlacement) placed.get()).state());
                    // Both the requester and the other online client receive the identical record.
                    assertPlacedBroadcast(helper, aConn, center, stateId);
                    assertPlacedBroadcast(helper, bConn, center, stateId);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center)
                                    .equals(List.of(placed.get())),
                            "the placement must be stored exactly once");
                })
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    int aSnapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    Optional<Placement> broken = PlacementService.startBreaking(level, a);
                    helper.assertTrue(
                            broken.isPresent() && broken.get().center().equals(center),
                            "the online creative break did not commit the pointed placement");
                    assertBrokenBroadcast(helper, level, aConn, chunk, broken.get(), aSnapshotsBefore);
                    assertBrokenBroadcast(helper, level, bConn, chunk, broken.get(), bSnapshotsBefore);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).isEmpty(),
                            "the broken placement must be removed from storage");
                    helper.assertTrue(
                            PlacementStorage.of(chunk).outlines()
                                    .contains(new PlacementOutline(broken.get(), true)),
                            "the remembered break must leave a persistent no-owner outline");
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void placing_broadcasts_vanilla_place_sound(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        loginBystander(helper, bConn, supportAbs);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    helper.assertTrue(
                            PlacementService.place(level, a, InteractionHand.MAIN_HAND, 0.0,
                                    PlacementTransform.IDENTITY, PlacementForm.BLOCK)
                                    .map(p -> p.center().equals(center)).orElse(false),
                            "the online placement did not land above the support");
                    // The free-placement client never runs BlockItem#place, so the server
                    // broadcast must reach the placer too, not only the bystander.
                    assertPlaceSound(helper, aConn, center);
                    assertPlaceSound(helper, bConn, center);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void joining_player_receives_full_chunk_snapshot(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos upper = aboveCenter(supportAbs);
        PlacementPos lower = supportCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, upper);

        CapturingConnection aConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer[] bHolder = new ServerPlayer[1];

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    // First placement lands in the cell above the support; the second aims from
                    // inside it and exits downward into the support's own cell.
                    assertAimHitsSupport(helper, a, supportAbs);
                    helper.assertTrue(
                            PlacementService.place(level, a, InteractionHand.MAIN_HAND, 0.0,
                                    PlacementTransform.IDENTITY, PlacementForm.BLOCK)
                                    .map(p -> p.center().equals(upper)).orElse(false),
                            "the first online placement did not land above the support");
                    helper.assertTrue(
                            PlacementService.place(level, a, InteractionHand.MAIN_HAND, 0.0,
                                    PlacementTransform.IDENTITY, PlacementForm.BLOCK)
                                    .map(p -> p.center().equals(lower)).orElse(false),
                            "the second online placement did not land in the support cell");
                })
                .thenExecute(() -> {
                    // B joins only after both placements exist: the join snapshot must carry both.
                    bHolder[0] = loginBystander(helper, bConn, supportAbs);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        !snapshotsFor(level, bConn, chunk.getPos()).isEmpty(),
                        "the joining client received no chunk snapshot"))
                .thenExecute(() -> {
                    List<BlockPlacement> expected = List.of(
                            new BlockPlacement(upper, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true),
                            new BlockPlacement(lower, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true));
                    helper.assertTrue(
                            latestSnapshotRecords(level, bConn, chunk.getPos(), upper, lower).equals(expected),
                            "the join snapshot must carry exactly the two placements, got "
                                    + latestSnapshotRecords(level, bConn, chunk.getPos(), upper, lower));
                    // A remembered break after the join reaches the same client as a full-layer snapshot.
                    assertAimHitsSupport(helper, a, supportAbs);
                    int snapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    Optional<Placement> broken = PlacementService.startBreaking(level, a);
                    helper.assertTrue(
                            broken.isPresent() && broken.get().center().equals(upper),
                            "the post-join break did not commit the upper placement");
                    assertBrokenBroadcast(helper, level, bConn, chunk, broken.get(), snapshotsBefore);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), upper, lower)
                                    .equals(List.of(new BlockPlacement(lower, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true))),
                            "only the lower placement must survive the break");
                    helper.assertTrue(
                            PlacementStorage.of(chunk).outlines()
                                    .contains(new PlacementOutline(broken.get(), true)),
                            "the remembered break must leave a persistent no-owner outline");
                    helper.assertTrue(bHolder[0].isAlive(), "the joining player must stay online");
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 300)
    public static void reconnecting_player_restores_current_scene(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos upper = aboveCenter(supportAbs);
        PlacementPos lower = supportCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, upper);
        GameProfile bProfile = profile();

        CapturingConnection aConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        CapturingConnection bConn = new CapturingConnection();
        loginBystander(helper, bConn, supportAbs, bProfile);
        CapturingConnection reConn = new CapturingConnection();
        ServerPlayer[] reHolder = new ServerPlayer[1];

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    helper.assertTrue(
                            PlacementService.place(level, a, InteractionHand.MAIN_HAND, 0.0,
                                    PlacementTransform.IDENTITY, PlacementForm.BLOCK)
                                    .map(p -> p.center().equals(upper)).orElse(false),
                            "the pre-disconnect placement did not land above the support");
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        !placedFor(bConn, upper).isEmpty(),
                        "the online bystander never received the pre-disconnect placement"))
                .thenExecute(() -> {
                    // Real logout: saves player data and fires the logged-out hook.
                    level.getServer().getPlayerList().remove(playerByProfile(helper, bProfile));

                    // Scene changes while B is offline: add the lower record, remove the upper.
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    assertAimHitsSupport(helper, a, supportAbs);
                    helper.assertTrue(
                            PlacementService.place(level, a, InteractionHand.MAIN_HAND, 0.0,
                                    PlacementTransform.IDENTITY, PlacementForm.BLOCK)
                                    .map(p -> p.center().equals(lower)).orElse(false),
                            "the offline-window placement did not land in the support cell");
                    Optional<Placement> broken = PlacementService.startBreaking(level, a);
                    helper.assertTrue(
                            broken.isPresent() && broken.get().center().equals(upper),
                            "the offline-window break did not commit the upper placement");

                    // The disconnected connection must receive nothing further for this scene:
                    // neither increments nor the remembered break's full-layer snapshot.
                    helper.assertTrue(
                            placedFor(bConn, lower).isEmpty() && brokenFor(bConn, upper).isEmpty()
                                    && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshotsBefore,
                            "a disconnected client must not receive the offline-window broadcasts");
                    helper.assertTrue(
                            !placedFor(aConn, lower).isEmpty(),
                            "the remaining online client must still receive the offline-window placement");
                })
                .thenExecute(() -> {
                    // Reconnect with the same profile: vanilla load restores the saved player and
                    // the chunk snapshot must reflect the current layer, not the stale one.
                    reHolder[0] = loginBystander(helper, reConn, supportAbs, bProfile);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        !snapshotsFor(level, reConn, chunk.getPos()).isEmpty(),
                        "the reconnecting client received no chunk snapshot"))
                .thenExecute(() -> {
                    List<BlockPlacement> expected =
                            List.of(new BlockPlacement(lower, Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true));
                    helper.assertTrue(
                            latestSnapshotRecords(level, reConn, chunk.getPos(), upper, lower).equals(expected),
                            "the reconnect snapshot must restore exactly the current layer, got "
                                    + latestSnapshotRecords(level, reConn, chunk.getPos(), upper, lower));
                    helper.assertTrue(
                            placedFor(reConn, upper, lower).isEmpty() && brokenFor(reConn, upper, lower).isEmpty(),
                            "a reconnect must be served by the snapshot, not replayed increments");
                    helper.assertTrue(reHolder[0].isAlive(), "the reconnected player must be online");
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void forged_placement_requests_leave_no_ghosts(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        loginBystander(helper, bConn, supportAbs);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    // Vanilla survival rule: a sapling cannot survive on the stone support.
                    // Entity-backed blocks such as chests are admitted by the snapshot slice.
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.OAK_SAPLING));
                    assertRejectedPlacement(helper, level, a, aConn, bConn, chunk, center);

                    // Ray/reach mismatch: from out of reach the server re-pick returns MISS.
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
                    moveEye(a, supportAbs, OUT_OF_REACH_EYE_OFFSET);
                    helper.assertTrue(
                            a.pick(a.blockInteractionRange(), 1.0F, false).getType() == HitResult.Type.MISS,
                            "the out-of-reach aim must miss every block");
                    assertRejectedPlacement(helper, level, a, aConn, bConn, chunk, center);
                    moveEye(a, supportAbs, EYE_OFFSET);

                    // Form mismatch (issue 14): a BLOCK-form request while holding a non-BlockItem
                    // fails the server trust boundary; it is never silently re-routed to an item
                    // placement.
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE));
                    assertAimHitsSupport(helper, a, supportAbs);
                    assertRejectedPlacement(helper, level, a, aConn, bConn, chunk, center);

                    // Adventure never places through the free-placement path; survival now places.
                    a.setGameMode(GameType.ADVENTURE);
                    assertAimHitsSupport(helper, a, supportAbs);
                    assertRejectedPlacement(helper, level, a, aConn, bConn, chunk, center);

                    helper.assertTrue(
                            placedFor(aConn, center).isEmpty()
                                    && placedFor(bConn, center).isEmpty(),
                            "rejected requests must leave no ghost placement on any client");
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void forged_break_sessions_never_commit_or_broadcast(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = supportCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        BlockPlacement target = new BlockPlacement(center, Blocks.FURNACE.defaultBlockState());
        PlacementStorage.of(chunk).add(target);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        loginBystander(helper, bConn, supportAbs);
        a.setGameMode(GameType.SURVIVAL);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    // STOP with no prior START: nothing to commit.
                    assertAimHitsSupport(helper, a, supportAbs);
                    helper.assertTrue(
                            PlacementService.stopBreaking(level, a).isEmpty(),
                            "a STOP without START must not break anything");

                    // Early STOP: the hardness delay has not elapsed.
                    helper.assertTrue(
                            PlacementService.startBreaking(level, a).isEmpty(),
                            "a survival furnace START must open a session, not commit instantly");
                    helper.assertTrue(
                            PlacementService.stopBreaking(level, a).isEmpty(),
                            "an early STOP must not break the furnace");

                    // START then turn out of reach: the re-picked target no longer matches.
                    helper.assertTrue(
                            PlacementService.startBreaking(level, a).isEmpty(),
                            "the second START must open a session");
                    moveEye(a, supportAbs, OUT_OF_REACH_EYE_OFFSET);
                    helper.assertTrue(
                            PlacementService.stopBreaking(level, a).isEmpty(),
                            "a turned-away STOP must not break the stale target");
                    moveEye(a, supportAbs, EYE_OFFSET);

                    // START then swap the tool: the session tool no longer matches.
                    assertAimHitsSupport(helper, a, supportAbs);
                    helper.assertTrue(
                            PlacementService.startBreaking(level, a).isEmpty(),
                            "the third START must open a session");
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STICK));
                    helper.assertTrue(
                            PlacementService.stopBreaking(level, a).isEmpty(),
                            "a tool-swapped STOP must not break the target");

                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(List.of(target)),
                            "every forged break session must leave the target stored");
                    helper.assertTrue(
                            brokenFor(aConn, center).isEmpty()
                                    && brokenFor(bConn, center).isEmpty(),
                            "rejected break sessions must leave no ghost removal on any client");
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void depth_adjusted_placement_is_server_computed_and_broadcast(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Hand-computed 1/64 center for the straight-down centered aim with depth 0.125 = 8/64:
        // the server re-picks the UP hit (sx+0.5, sy+1.0, sz+0.5) and adds UP*(0.5 + depth), so
        // x round(0.5*64) = 32, z = 32, y round(1.625*64) = 104 = the flush 96 + 8. Only the
        // structure's absolute origin is added at runtime; the quantization itself is never
        // recomputed from the production algorithm.
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 104,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, center);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        loginBystander(helper, bConn, supportAbs);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.125,
                            PlacementTransform.IDENTITY, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the online depth placement was rejected");
                    helper.assertTrue(
                            placed.get().center().equals(center),
                            "expected the depth-offset center " + center + ", got " + placed.get().center());
                    int stateId = Block.getId(((BlockPlacement) placed.get()).state());
                    // The depth scalar is applied server-side along the server's own re-picked
                    // normal: the requester and the bystander receive that identical record.
                    assertPlacedBroadcast(helper, aConn, center, stateId);
                    assertPlacedBroadcast(helper, bConn, center, stateId);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center)
                                    .equals(List.of(placed.get())),
                            "the depth-offset placement must be stored exactly once");
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void rotated_placement_broadcasts_and_snapshot_carry_transform(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Hand-computed center for the straight-down centered aim (issue 11): R(15,30,45) maps
        // the local axes to y components 0.61237244 / 0.77451905 / 0.15849365, so the UP support
        // is 0.5 * their sum = 0.77269257 and y round((1.0 + 0.77269257) * 64) = round(113.452)
        // = 113; x/z stay 32.
        // All three components are nonzero so the S2C codecs must carry every axis, not just yaw.
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 113,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementTransform transform =
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 1.0F);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        loginBystander(helper, bConn, supportAbs);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        CapturingConnection cConn = new CapturingConnection();
        ServerPlayer[] cHolder = new ServerPlayer[1];
        BlockPlacement[] placedHolder = new BlockPlacement[1];

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.0, transform, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the online rotated placement was rejected");
                    helper.assertTrue(
                            placed.get().center().equals(center),
                            "expected the tilted center " + center + ", got " + placed.get().center());
                    placedHolder[0] = (BlockPlacement) placed.get();
                    int stateId = Block.getId(((BlockPlacement) placed.get()).state());
                    // The requester and the bystander receive the identical transform-carrying record.
                    assertPlacedBroadcast(helper, aConn, center, stateId, transform);
                    assertPlacedBroadcast(helper, bConn, center, stateId, transform);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center)
                                    .equals(List.of(placed.get())),
                            "the rotated placement must be stored exactly once");
                })
                .thenExecute(() -> {
                    // C joins only after the rotated placement exists: the join snapshot must carry it.
                    cHolder[0] = loginBystander(helper, cConn, supportAbs);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        !snapshotsFor(level, cConn, chunk.getPos()).isEmpty(),
                        "the joining client received no chunk snapshot"))
                .thenExecute(() -> {
                    helper.assertTrue(
                            latestSnapshotRecords(level, cConn, chunk.getPos(), center)
                                    .equals(List.of(placedHolder[0])),
                            "the join snapshot must carry exactly the rotated record, got "
                                    + latestSnapshotRecords(level, cConn, chunk.getPos(), center));
                    helper.assertTrue(cHolder[0].isAlive(), "the joining player must stay online");
                })
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    int aSnapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    Optional<Placement> broken = PlacementService.startBreaking(level, a);
                    helper.assertTrue(
                            broken.isPresent() && broken.get().center().equals(center),
                            "the online creative break did not commit the pointed rotated placement");
                    // The remembered break replaces the incremental broken packet with a full-layer
                    // snapshot: the authoritative resend must erase the rotated record on every client.
                    assertBrokenBroadcast(helper, level, aConn, chunk, broken.get(), aSnapshotsBefore);
                    assertBrokenBroadcast(helper, level, bConn, chunk, broken.get(), bSnapshotsBefore);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).isEmpty(),
                            "the broken placement must be removed from storage");
                    helper.assertTrue(
                            PlacementStorage.of(chunk).outlines()
                                    .contains(new PlacementOutline(broken.get(), true)),
                            "the remembered break must leave a persistent no-owner outline");
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void item_placement_count_and_transform_survive_broadcast_and_snapshot(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // A face-aligned base (UP = -90/180) plus a two-axis wheel adjustment, already
        // normalized to [0,360): -75 -> 285 and 495 -> 135. The sum stays on the 1-degree grid,
        // so the server snap must preserve it exactly (issue 13).
        PlacementTransform transform =
                new PlacementTransform(new PlacementRotation(285.0F, 135.0F, 0.0F), 1.0F);
        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        loginBystander(helper, bConn, supportAbs);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE, 5));
        CapturingConnection cConn = new CapturingConnection();
        ServerPlayer[] cHolder = new ServerPlayer[1];
        Placement[] placedHolder = new Placement[1];

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    assertAimHitsSupport(helper, a, supportAbs);
                    ItemGeometry appleGeometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.0, transform, PlacementForm.ITEM,
                            appleGeometry);
                    helper.assertTrue(placed.isPresent(), "the online apple placement was rejected");
                    helper.assertTrue(
                            placed.get() instanceof ItemPlacement item && item.count() == 5,
                            "the placed record must be an item placement carrying count 5, got " + placed.get());
                    ItemPlacement placedItem = (ItemPlacement) placed.get();
                    helper.assertTrue(
                            appleGeometry.equals(placedItem.geometry()),
                            "the measured geometry snapshot must survive the server path, got "
                                    + placedItem.geometry());
                    helper.assertTrue(
                            placedItem.localBox().equals(appleGeometry.box()),
                            "the apple must collide with the measured model box, got " + placedItem.localBox());
                    // The center is placeAgainst's answer for that box against the server's own
                    // re-picked support surface.
                    BlockHitResult serverHit =
                            (BlockHitResult) a.pick(a.blockInteractionRange(), 1.0F, false);
                    PlacementShape.Hit surface = new PlacementShape.Hit(
                            serverHit.getLocation(),
                            Vec3.atLowerCornerOf(serverHit.getDirection().getNormal()));
                    PlacementPos expectedCenter =
                            PlacementShape.placeAgainst(surface, transform, appleGeometry.box(), 0.0);
                    helper.assertTrue(
                            placedItem.center().equals(expectedCenter),
                            "expected the center " + expectedCenter + " from the measured box, got "
                                    + placedItem.center());
                    helper.assertTrue(
                            placed.get().transform().equals(transform),
                            "face base plus wheel adjustment must survive the server snap unchanged, got "
                                    + placed.get().transform());

                    // Legacy path: no snapshot keeps the 1/16 thin item box. Placed after the
                    // measured apple so the measured candidate saw only the support surface.
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE, 5));
                    Optional<Placement> legacy = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.125, transform, PlacementForm.ITEM);
                    helper.assertTrue(legacy.isPresent(), "the legacy-box apple placement was rejected");
                    helper.assertTrue(
                            legacy.get() instanceof ItemPlacement legacyItem
                                    && legacyItem.geometry() == null
                                    && legacyItem.localBox().equals(ItemPlacement.ITEM_BOX),
                            "a snapshot-less apple must keep the thin item box, got " + legacy.get());
                    placedHolder[0] = placed.get();
                    LevelChunk chunk = loadedChunk(helper, placed.get().center());
                    // Requester and bystander receive the identical count-carrying item record.
                    helper.assertTrue(
                            payloadsOf(aConn, PlacementPlacedPayload.class)
                                    .contains(new PlacementPlacedPayload(placed.get())),
                            "the requester must receive the item record with its count");
                    helper.assertTrue(
                            payloadsOf(bConn, PlacementPlacedPayload.class)
                                    .contains(new PlacementPlacedPayload(placed.get())),
                            "the bystander must receive the item record with its count");
                    List<Placement> stored = new ArrayList<>();
                    for (Placement placement : PlacementStorage.of(chunk).placements()) {
                        if (placement.center().equals(placed.get().center())) {
                            stored.add(placement);
                        }
                    }
                    helper.assertTrue(
                            stored.equals(List.of(placed.get())),
                            "the item record must be stored exactly once with its count, got " + stored);
                    // Issue 14: a BlockItem toggled to item form rides the same item path — the
                    // whole held stack becomes the placement count. Depth 0.25 keeps its center
                    // distinct from the apple's so the per-center assertions stay exact.
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE, 37));
                    Optional<Placement> stoneItem = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.25,
                            new PlacementTransform(PlacementRotation.IDENTITY, 2.0F), PlacementForm.ITEM);
                    helper.assertTrue(stoneItem.isPresent(), "the item-form stone placement was rejected");
                    helper.assertTrue(
                            stoneItem.get() instanceof ItemPlacement stone && stone.count() == 37,
                            "item-form BlockItem must carry the actual slot count 37, got " + stoneItem.get());
                    helper.assertTrue(
                            stoneItem.get().transform().scale() == 2.0F,
                            "item-form BlockItem must keep the item scale range (2.0x), not the block clamp, got "
                                    + stoneItem.get().transform().scale());
                    // Issue 45: item-form stone derives the default-state unit cube, and the 2.0x
                    // item scale reaches a 2-block-tall world box (no block-form clamp).
                    PlacementShape.LocalBox stoneBox = ((ItemPlacement) stoneItem.get()).localBox();
                    helper.assertTrue(
                            stoneBox.equals(PlacementShape.LocalBox.UNIT_CUBE),
                            "item-form stone must use the default-state unit cube, got " + stoneBox);
                    AABB stoneBounds = PlacementShape.of(stoneItem.get()).bounds();
                    helper.assertTrue(
                            Math.abs(stoneBounds.getYsize() - 2.0) < 1.0E-6,
                            "the 2.0x item-form stone box must be 2 blocks tall, got " + stoneBounds);
                    helper.assertTrue(
                            !stoneItem.get().center().equals(placed.get().center()),
                            "the depth offset must keep the stone center distinct from the apple's");
                })
                .thenExecute(() -> {
                    cHolder[0] = loginBystander(helper, cConn, supportAbs);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        !snapshotsFor(level, cConn, loadedChunk(helper, placedHolder[0].center()).getPos()).isEmpty(),
                        "the joining client received no chunk snapshot"))
                .thenExecute(() -> {
                    ChunkPos pos = loadedChunk(helper, placedHolder[0].center()).getPos();
                    List<ChunkSnapshot> snapshots = snapshotsFor(level, cConn, pos);
                    List<Placement> joined = new ArrayList<>();
                    for (Placement placement : snapshots.get(snapshots.size() - 1).placements()) {
                        if (placement.center().equals(placedHolder[0].center())) {
                            joined.add(placement);
                        }
                    }
                    helper.assertTrue(
                            joined.equals(List.of(placedHolder[0])),
                            "the join snapshot must carry the item count and transform, got " + joined);
                    helper.assertTrue(cHolder[0].isAlive(), "the joining player must stay online");
                })
                .thenExecute(() -> {
                    // Releasing Alt and attacking before the next client tick can send this break
                    // before the settled pose. An incremental identity delete then misses the
                    // client's optimistic mirror; the authoritative layer snapshot must erase it.
                    ChunkPos pos = loadedChunk(helper, placedHolder[0].center()).getPos();
                    int snapshotsBefore = snapshotsFor(level, aConn, pos).size();
                    Optional<Placement> broken = PlacementService.startBreaking(level, a);
                    helper.assertTrue(
                            broken.isPresent() && broken.get() instanceof ItemPlacement,
                            "the item retrieval must commit before checking its client sync");
                    List<ChunkSnapshot> snapshots = snapshotsFor(level, aConn, pos);
                    helper.assertTrue(
                            snapshots.size() == snapshotsBefore + 1,
                            "item retrieval must broadcast a fresh authoritative chunk snapshot");
                    helper.assertTrue(
                            snapshots.get(snapshots.size() - 1).placements()
                                    .equals(PlacementStorage.of(loadedChunk(helper, placedHolder[0].center())).placements()),
                            "the post-retrieval snapshot must exactly match the surviving server layer");
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void geometry_upgrade_replaces_legacy_once(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementStorage storage = PlacementStorage.of(chunk);

        ItemGeometry legacyGeometry = new ItemGeometry(new Vec3(0.3, 0.3, 0.1), 1.0F / 16.0F);
        ItemGeometry currentA = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        ItemGeometry currentB = new ItemGeometry(new Vec3(0.2, 0.3, 0.05), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        PlacementTransform transform =
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 1.25F);
        ItemStack stack = new ItemStack(Items.APPLE, 3);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("legacy-upgrade-apple"));
        ItemPlacement legacy = new ItemPlacement(center, stack, transform, legacyGeometry, true);
        storage.add(legacy);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        ServerPlayer b = loginBystander(helper, bConn, supportAbs);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(
                                PlacementTargeting.withinReach(a.getEyePosition(), a.blockInteractionRange(), center)
                                        && a.mayBuild(),
                                "the real player must be in reach with build permission for the legacy record");
                        helper.assertTrue(
                                placedFor(aConn, center).isEmpty() && placedFor(bConn, center).isEmpty(),
                                "directly storing the legacy record must not emit a place payload");

                        PlacementGeometryUpgradePayload request =
                                new PlacementGeometryUpgradePayload(legacy, currentA);
                        Optional<Placement> upgraded = PlacementService.upgradeGeometry(level, a, request);
                        ItemPlacement expected = new ItemPlacement(
                                center, legacy.stack(), transform, currentA, legacy.rememberOutline());
                        helper.assertTrue(
                                upgraded.isPresent() && upgraded.get().equals(expected),
                                "the first upgrade must commit only the new geometry, got " + upgraded);
                        ItemPlacement upgradedItem = (ItemPlacement) upgraded.get();
                        helper.assertTrue(
                                upgradedItem.geometry().equals(currentA)
                                        && upgradedItem.geometry().revision() == ItemGeometry.CURRENT_REVISION
                                        && upgradedItem.center().equals(legacy.center())
                                        && upgradedItem.transform().equals(transform)
                                        && upgradedItem.rememberOutline() == legacy.rememberOutline()
                                        && upgradedItem.count() == legacy.count()
                                        && ItemStack.isSameItemSameComponents(upgradedItem.stack(), legacy.stack()),
                                "only geometry may change on the upgraded record, got " + upgradedItem);
                        List<Placement> storedAtCenter = storage.placements().stream()
                                .filter(placement -> placement.center().equals(center))
                                .toList();
                        helper.assertTrue(
                                storedAtCenter.equals(List.of(expected)),
                                "server storage must hold exactly the upgraded record once, got " + storedAtCenter);

                        PlacementPlacedPayload expectedBroadcast = new PlacementPlacedPayload(expected, legacy);
                        List<PlacementPlacedPayload> aPlaced = placedFor(aConn, center);
                        List<PlacementPlacedPayload> bPlaced = placedFor(bConn, center);
                        helper.assertTrue(
                                aPlaced.equals(List.of(expectedBroadcast))
                                        && bPlaced.equals(List.of(expectedBroadcast)),
                                "both tracking clients must receive exactly one replacement broadcast with previous, got a="
                                        + aPlaced + ", b=" + bPlaced);

                        Optional<Placement> replay = PlacementService.upgradeGeometry(level, a, request);
                        Optional<Placement> currentToCurrent = PlacementService.upgradeGeometry(
                                level, a, new PlacementGeometryUpgradePayload(upgradedItem, currentB));
                        Optional<Placement> staleOriginalOtherGeometry = PlacementService.upgradeGeometry(
                                level, a, new PlacementGeometryUpgradePayload(legacy, currentB));
                        helper.assertTrue(
                                replay.isEmpty() && currentToCurrent.isEmpty()
                                        && staleOriginalOtherGeometry.isEmpty(),
                                "replayed original and current-to-current upgrades must all be rejected, got "
                                        + replay + ", " + currentToCurrent + ", " + staleOriginalOtherGeometry);
                        List<Placement> storedAfterRejections = storage.placements().stream()
                                .filter(placement -> placement.center().equals(center))
                                .toList();
                        helper.assertTrue(
                                storedAfterRejections.equals(List.of(expected))
                                        && placedFor(aConn, center).equals(List.of(expectedBroadcast))
                                        && placedFor(bConn, center).equals(List.of(expectedBroadcast)),
                                "rejected upgrades must leave storage and both clients' broadcasts unchanged");
                        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                    } finally {
                        cleanupCenterLayer(storage, center);
                        level.getServer().getPlayerList().remove(a);
                        level.getServer().getPlayerList().remove(b);
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void pointed_item_retrieval_is_atomic(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        ItemPlacement apples = new ItemPlacement(
                center, new ItemStack(Items.APPLE, 5), PlacementTransform.IDENTITY, geometry, false);
        PlacementStorage.of(loadedChunk(helper, center)).add(apples);
        CapturingConnection conn = new CapturingConnection();
        ServerPlayer player = login(helper, conn, profile(), supportAbs, EYE_OFFSET);
        // The off-field entry is survival-tier: the client gates on the synced game mode while
        // the server re-picks the player's own ray (the proven eye-in-cell containment aim).
        player.setGameMode(GameType.SURVIVAL);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    Optional<Placement> first = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(
                            first.isPresent() && first.get().equals(apples),
                            "the first retrieval must return the original count-5 record, got " + first);
                    helper.assertTrue(
                            player.getInventory().countItem(Items.APPLE) == 1,
                            "exactly one apple must enter the inventory, got "
                                    + player.getInventory().countItem(Items.APPLE));
                    // Record equality pins count, stack identity, center, transform, geometry
                    // and the remembered marker in one assertion.
                    ItemPlacement remainder = storedItemAt(helper, center);
                    helper.assertTrue(
                            remainder != null && remainder.equals(new ItemPlacement(
                                    center, new ItemStack(Items.APPLE, 4),
                                    PlacementTransform.IDENTITY, geometry, false)),
                            "the remainder must keep count 4 with center/transform/geometry/remember intact, got "
                                    + remainder);

                    // Drain to the last item: every step is one atomic decrement.
                    for (int expected = 3; expected >= 1; expected--) {
                        Optional<Placement> step = PlacementService.retrieveOne(
                                level, player, new PlacementRetrieveRequestPayload(center));
                        helper.assertTrue(step.isPresent(), "the decrement to count " + expected + " was rejected");
                        ItemPlacement left = storedItemAt(helper, center);
                        helper.assertTrue(
                                left != null && left.count() == expected,
                                "expected stored count " + expected + ", got " + left);
                    }
                    Optional<Placement> last = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(
                            last.isPresent() && last.get() instanceof ItemPlacement lastItem && lastItem.count() == 1,
                            "the final count-1 retrieval must commit, got " + last);
                    helper.assertTrue(storedItemAt(helper, center) == null, "the last item must remove the record");
                    // Spec §4 default remember: the off-field retrieval leaves a persistent
                    // no-owner outline of the removed record, not an empty outline partition.
                    helper.assertTrue(
                            PlacementStorage.of(loadedChunk(helper, center)).outlines()
                                    .contains(new PlacementOutline(last.get(), true)),
                            "the off-field retrieval must leave a remembered no-owner outline");
                    helper.assertTrue(
                            player.getInventory().countItem(Items.APPLE) == 5,
                            "the whole stack must land in the inventory, got "
                                    + player.getInventory().countItem(Items.APPLE));

                    // A full inventory refuses atomically: storage and every slot stay as they were.
                    PlacementStorage.of(loadedChunk(helper, center)).add(apples);
                    for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                        player.getInventory().setItem(slot, new ItemStack(Blocks.STONE.asItem(), 64));
                    }
                    Optional<Placement> refused = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(refused.isEmpty(), "a full inventory must refuse the retrieval");
                    helper.assertTrue(
                            PlacementStorage.of(loadedChunk(helper, center)).placements().contains(apples),
                            "the refused retrieval must keep the stored record");
                    for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                        ItemStack inSlot = player.getInventory().getItem(slot);
                        helper.assertTrue(
                                inSlot.is(Blocks.STONE.asItem()) && inSlot.getCount() == 64,
                                "the refused retrieval must leave slot " + slot + " untouched, got " + inSlot);
                    }

                    // A damaged tool keeps its damage through the count-1 whole-stack commit.
                    PlacementStorage.of(loadedChunk(helper, center)).remove(apples);
                    player.getInventory().clearContent();
                    ItemStack damagedPick = new ItemStack(Items.DIAMOND_PICKAXE);
                    damagedPick.setDamageValue(damagedPick.getMaxDamage() / 2);
                    ItemPlacement pick = new ItemPlacement(center, damagedPick);
                    PlacementStorage.of(loadedChunk(helper, center)).add(pick);
                    Optional<Placement> picked = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(
                            picked.isPresent() && picked.get().equals(pick),
                            "the damaged tool retrieval must commit, got " + picked);
                    ItemStack returnedPick = player.getInventory().getItem(0);
                    helper.assertTrue(
                            returnedPick.is(Items.DIAMOND_PICKAXE)
                                    && returnedPick.getDamageValue() == damagedPick.getDamageValue(),
                            "the retrieved tool must keep its damage, got " + returnedPick);

                    // A named stack keeps its name on both the inserted item and the remainder.
                    player.getInventory().clearContent();
                    ItemStack namedStack = new ItemStack(Items.APPLE, 5);
                    namedStack.set(DataComponents.CUSTOM_NAME, Component.literal("retrieval-apple"));
                    ItemPlacement named = new ItemPlacement(
                            center, namedStack, PlacementTransform.IDENTITY, geometry, false);
                    PlacementStorage.of(loadedChunk(helper, center)).add(named);
                    Optional<Placement> namedFirst = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(
                            namedFirst.isPresent() && namedFirst.get().equals(named),
                            "the named retrieval must commit, got " + namedFirst);
                    ItemStack namedInBag = player.getInventory().getItem(0);
                    helper.assertTrue(
                            namedInBag.is(Items.APPLE) && namedInBag.getCount() == 1
                                    && Component.literal("retrieval-apple")
                                            .equals(namedInBag.get(DataComponents.CUSTOM_NAME)),
                            "the inserted apple must keep its custom name, got " + namedInBag);
                    ItemPlacement namedLeft = storedItemAt(helper, center);
                    helper.assertTrue(
                            namedLeft != null && namedLeft.count() == 4
                                    && Component.literal("retrieval-apple")
                                            .equals(namedLeft.stack().get(DataComponents.CUSTOM_NAME)),
                            "the remainder must keep its custom name, got " + namedLeft);

                    // The claim names a center the player's ray does not strike: refused, both intact.
                    PlacementPos eastCenter = aboveCenter(supportAbs.east());
                    ItemPlacement eastApples = new ItemPlacement(eastCenter, new ItemStack(Items.APPLE, 2));
                    PlacementStorage.of(loadedChunk(helper, eastCenter)).add(eastApples);
                    Optional<Placement> mismatch = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(eastCenter));
                    helper.assertTrue(mismatch.isEmpty(), "a center off the ray-struck record must be refused");
                    ItemPlacement eastLeft = storedItemAt(helper, eastCenter);
                    helper.assertTrue(
                            eastLeft != null && eastLeft.count() == 2,
                            "the refused claim must leave the declared-center record intact, got " + eastLeft);
                    helper.assertTrue(
                            namedLeft.equals(storedItemAt(helper, center)),
                            "the refused claim must leave the ray-struck record intact");
                    helper.assertTrue(
                            player.getInventory().countItem(Items.APPLE) == 1,
                            "the refused claim must not touch the inventory");

                    // A block placement at the aimed center is not an item retrieval target.
                    PlacementStorage.of(loadedChunk(helper, center)).remove(namedLeft);
                    BlockPlacement block = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
                    PlacementStorage.of(loadedChunk(helper, center)).add(block);
                    Optional<Placement> blockRefused = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(blockRefused.isEmpty(), "a block placement center must refuse item retrieval");
                    helper.assertTrue(
                            PlacementStorage.of(loadedChunk(helper, center)).placements().contains(block),
                            "the refused block-center claim must leave the block record intact");
                    helper.assertTrue(
                            player.getInventory().countItem(Items.APPLE) == 1,
                            "the refused block-center claim must not touch the inventory");
                })
                .thenExecute(() -> helper.getLevel().getServer().getPlayerList().remove(player))
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void pointed_item_retrieval_supports_sneak_restock_and_half(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F);
        ItemPlacement apples = new ItemPlacement(
                center, new ItemStack(Items.APPLE, 5), PlacementTransform.IDENTITY, geometry, false);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, center));
        storage.add(apples);
        ServerPlayer player = login(helper, new CapturingConnection(), profile(), supportAbs, EYE_OFFSET);
        player.setGameMode(GameType.SURVIVAL);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    player.setShiftKeyDown(true);
                    player.getInventory().clearContent();
                    player.getInventory().setItem(0, new ItemStack(Items.APPLE, 60));
                    Optional<Placement> restocked = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(restocked.isPresent(), "same-stack sneaking use must restock the placement");
                    helper.assertTrue(
                            player.getInventory().getItem(0).getCount() == 1,
                            "restocking a count-5 placement from 60 held apples must leave one, got "
                                    + player.getInventory().getItem(0));
                    ItemPlacement filled = storedItemAt(helper, center);
                    helper.assertTrue(
                            filled != null && filled.equals(new ItemPlacement(
                                    center, new ItemStack(Items.APPLE, 64),
                                    PlacementTransform.IDENTITY, geometry, false)),
                            "restocking must fill the placement to 64 without changing its geometry, got " + filled);

                    // A full stack cannot accept more, so sneaking use falls back to taking half.
                    player.getInventory().clearContent();
                    player.getInventory().setItem(0, new ItemStack(Items.APPLE, 64));
                    Optional<Placement> fullHalf = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(fullHalf.isPresent(), "a full placement must still yield half");
                    helper.assertTrue(
                            storedItemAt(helper, center).count() == 32
                                    && player.getInventory().countItem(Items.APPLE) == 96,
                            "full-placement sneaking use must move 32 apples into the inventory");

                    storage.remove(storedItemAt(helper, center));
                    storage.add(apples);
                    player.getInventory().clearContent();
                    player.getInventory().setItem(0, new ItemStack(Items.STONE, 1));
                    Optional<Placement> differentHalf = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(differentHalf.isPresent(), "a different held item must still yield half");
                    helper.assertTrue(
                            storedItemAt(helper, center).count() == 3
                                    && player.getInventory().countItem(Items.APPLE) == 2
                                    && player.getInventory().getItem(0).is(Items.STONE),
                            "count-5 sneaking use with a different held item must take two and leave three");

                    // Component identity is part of sameness: named held apples do not restock plain apples.
                    storage.remove(storedItemAt(helper, center));
                    storage.add(apples);
                    player.getInventory().clearContent();
                    ItemStack namedHeld = new ItemStack(Items.APPLE, 10);
                    namedHeld.set(DataComponents.CUSTOM_NAME, Component.literal("different-apple"));
                    player.getInventory().setItem(0, namedHeld);
                    Optional<Placement> componentHalf = PlacementService.retrieveOne(
                            level, player, new PlacementRetrieveRequestPayload(center));
                    helper.assertTrue(componentHalf.isPresent(), "component-mismatched sneaking use must yield half");
                    helper.assertTrue(
                            storedItemAt(helper, center).count() == 3
                                    && player.getInventory().getItem(0).getCount() == 10
                                    && player.getInventory().countItem(Items.APPLE) == 12,
                            "component mismatch must take half without shrinking the named held stack");
                })
                .thenExecute(() -> helper.getLevel().getServer().getPlayerList().remove(player))
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void retrieve_one_operates_on_ray_picked_same_center_record(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, center));
        // A is inserted first so a first-at-center lookup returns it, while B's taller box sits
        // higher along the downward ray so the server re-pick strikes B. The eye must sit below
        // the arena barrier lid at supportY+2 (bottom face supportY+2.0) and above B's top face
        // (center y = supportY+1.5, plus 0.25 = supportY+1.75).
        ItemGeometry aGeometry = new ItemGeometry(new Vec3(0.25, 0.125, 0.25), 1.0F);
        ItemGeometry bGeometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.25), 1.0F);
        ItemPlacement a = new ItemPlacement(
                center, new ItemStack(Items.APPLE, 5), PlacementTransform.IDENTITY, aGeometry, false);
        ItemPlacement b = new ItemPlacement(
                center, new ItemStack(Items.BREAD, 3), PlacementTransform.IDENTITY, bGeometry, false);
        storage.add(a);
        storage.add(b);
        ServerPlayer player = login(helper, new CapturingConnection(), profile(), supportAbs, EYE_OFFSET);
        player.setGameMode(GameType.SURVIVAL);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        aim(player, supportAbs.getX() + 0.5, supportAbs.getY() + 1.9, supportAbs.getZ() + 0.5, 180.0F, 90.0F);
                        PlacementTargeting.Target rayPick = PlacementTargeting.pick(
                                level, player, player.pick(player.blockInteractionRange(), 1.0F, false))
                                .orElse(null);
                        helper.assertTrue(
                                rayPick != null && rayPick.placement().equals(b),
                                "the ray must strike B above the same-center A, got " + rayPick);

                        Optional<Placement> retrieved = PlacementService.retrieveOne(
                                level, player, new PlacementRetrieveRequestPayload(center));
                        helper.assertTrue(
                                retrieved.isPresent() && retrieved.get().equals(b),
                                "retrieval must return the ray-picked record B, got " + retrieved);
                        ItemPlacement bRemainder = new ItemPlacement(
                                center, new ItemStack(Items.BREAD, 2),
                                PlacementTransform.IDENTITY, bGeometry, false);
                        helper.assertTrue(
                                storage.placements().contains(a) && storage.placements().contains(bRemainder)
                                        && storage.placements().stream()
                                                .filter(p -> p.center().equals(center)).count() == 2,
                                "only B may decrement to 2 while A stays count 5, got " + storage.placements());
                        helper.assertTrue(
                                player.getInventory().countItem(Items.BREAD) == 1
                                        && player.getInventory().countItem(Items.APPLE) == 0,
                                "only one bread and no apples may enter the inventory");
                    } finally {
                        cleanupCenterLayer(storage, center);
                        helper.getLevel().getServer().getPlayerList().remove(player);
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void targeted_stop_mismatch_clears_break_session(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = supportCenter(supportAbs);
        PlacementStorage storage = PlacementStorage.of(loadedChunk(helper, center));
        BlockPlacement target = new BlockPlacement(center, Blocks.FURNACE.defaultBlockState());
        storage.add(target);

        CapturingConnection aConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        a.setGameMode(GameType.SURVIVAL);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        Runnable cleanup = () -> {
            PlacementService.abortBreaking(a);
            cleanupCenterLayer(storage, center);
            helper.getLevel().getServer().getPlayerList().remove(a);
        };

        GameTestSequence sequence = helper.startSequence().thenIdle(2);
        sequence = thenExecuteWithCleanup(sequence, () -> {
            assertAimHitsSupport(helper, a, supportAbs);
            a.setOnGround(true);
            helper.assertTrue(
                    PlacementService.startBreaking(level, a, target).isEmpty(),
                    "START must open a tracked survival session");
        }, cleanup);
        // Positive control: after the mining delay a matching STOP breaks, proving the
        // follow-up STOPs below would also break if their session had survived.
        sequence = thenExecuteWithCleanup(sequence.thenIdle(30), () -> {
            a.setOnGround(true);
            helper.assertTrue(
                    PlacementService.stopBreaking(level, a, target).isPresent(),
                    "a matching STOP after the mining delay must break the target");
            storage.add(target);
        }, cleanup);
        // Target mismatch: the claim differs from the session target while the ray still hits it.
        sequence = thenExecuteWithCleanup(sequence, () -> {
            assertAimHitsSupport(helper, a, supportAbs);
            a.setOnGround(true);
            helper.assertTrue(
                    PlacementService.startBreaking(level, a, target).isEmpty(),
                    "the second START must open a session");
        }, cleanup);
        sequence = thenExecuteWithCleanup(sequence.thenIdle(30), () -> {
            a.setOnGround(true);
            BlockPlacement wrongClaim = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
            helper.assertTrue(
                    PlacementService.stopBreaking(level, a, wrongClaim).isEmpty(),
                    "a wrong-target STOP must not break");
            helper.assertTrue(
                    PlacementService.stopBreaking(level, a).isEmpty(),
                    "a target-mismatched STOP must clear the session so a later STOP cannot break");
            helper.assertTrue(
                    storage.placements().contains(target),
                    "the target must remain stored after the target-mismatch session");
        }, cleanup);
        // Ray mismatch: the claim matches the session target, but the server ray misses it.
        sequence = thenExecuteWithCleanup(sequence, () -> {
            assertAimHitsSupport(helper, a, supportAbs);
            a.setOnGround(true);
            helper.assertTrue(
                    PlacementService.startBreaking(level, a, target).isEmpty(),
                    "the third START must open a session");
        }, cleanup);
        sequence = thenExecuteWithCleanup(sequence.thenIdle(30), () -> {
            moveEye(a, supportAbs, OUT_OF_REACH_EYE_OFFSET);
            helper.assertTrue(
                    PlacementService.stopBreaking(level, a, target).isEmpty(),
                    "an out-of-reach STOP must not break");
        }, cleanup);
        sequence.thenExecute(() -> {
            try {
                moveEye(a, supportAbs, EYE_OFFSET);
                assertAimHitsSupport(helper, a, supportAbs);
                a.setOnGround(true);
                helper.assertTrue(
                        PlacementService.stopBreaking(level, a, target).isEmpty(),
                        "a ray-mismatched STOP must clear the session so a re-aimed STOP cannot break");
                helper.assertTrue(
                        storage.placements().contains(target),
                        "the target must remain stored after the ray-mismatch session");
            } finally {
                cleanup.run();
            }
        }).thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_openable_blocks_preserve_transform_sync_and_actor_sound(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementTransform transform = new PlacementTransform(new PlacementRotation(13.0F, 29.0F, 7.0F), 0.5F);
        BlockState closed = Blocks.OAK_DOOR.defaultBlockState()
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.OPEN, false);
        BlockPlacement target = new BlockPlacement(center, closed, transform, true);
        PlacementStorage.of(chunk).add(target);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        ServerPlayer b = loginBystander(helper, bConn, supportAbs);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    // The door panel is thin and offset from its anchor; aim at its actual OBB.
                    helper.setBlock(SUPPORT.above().south(), Blocks.AIR);
                    aimAt(a, PlacementShape.of(target).bounds().getCenter());
                    int aSnapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    BlockPlacement opened = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(opened.state().getValue(DoorBlock.OPEN), "the stored door must be OPEN");
                    helper.assertTrue(
                            opened.center().equals(center) && opened.transform().equals(transform)
                                    && opened.rememberOutline(),
                            "interaction must preserve center, transform and the outline marker");
                    helper.assertTrue(
                            PlacementShape.secondPart(opened.state()).state().getValue(DoorBlock.OPEN)
                                    && PlacementShape.secondPart(opened.state()).state()
                                            .getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER,
                            "the derived upper half must follow the lower door state");
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(List.of(opened)),
                            "the door must be replaced exactly once in persistent storage");
                    assertOnePlacedRecord(helper, aConn, center, opened, 1);
                    assertOnePlacedRecord(helper, bConn, center, opened, 1);
                    helper.assertTrue(
                            snapshotsFor(level, aConn, chunk.getPos()).size() == aSnapshotsBefore
                                    && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshotsBefore,
                            "a native state replacement must not resend the chunk attachment");
                    List<ClientboundSoundPacket> bystanderSounds = soundsAt(bConn, center);
                    helper.assertTrue(
                            bystanderSounds.size() == 1
                                    && bystanderSounds.get(0).getSound().value() == SoundEvents.WOODEN_DOOR_OPEN
                                    && soundsAt(aConn, center).isEmpty(),
                            "server replay must exclude the predicting actor and reach the bystander");
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenExecute(() -> {
                    BlockPlacement opened = recordsAt(
                            PlacementStorage.of(chunk).blockSnapshot(), center).get(0);
                    aimAt(a, PlacementShape.of(opened).bounds().getCenter());
                    int snapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    BlockPlacement closedAgain = nativeMerge(helper, level, a, chunk, center);
                    boolean lowerOpen = closedAgain.state().getValue(DoorBlock.OPEN);
                    boolean upperOpen = PlacementShape.secondPart(closedAgain.state()).state()
                            .getValue(DoorBlock.OPEN);
                    helper.assertTrue(
                            !lowerOpen && !upperOpen,
                            "both derived halves must close together (lowerOpen=" + lowerOpen
                                    + ", upperOpen=" + upperOpen + ")");
                    helper.assertTrue(
                            closedAgain.center().equals(center) && closedAgain.transform().equals(transform),
                            "closing must retain the exact origin and transform");
                    assertOnePlacedRecord(helper, aConn, center, closedAgain, 2);
                    assertOnePlacedRecord(helper, bConn, center, closedAgain, 2);
                    helper.assertTrue(
                            snapshotsFor(level, aConn, chunk.getPos()).size() == snapshotsBefore,
                            "closing must send one record, not another chunk snapshot");
                    List<ClientboundSoundPacket> bystanderSounds = soundsAt(bConn, center);
                    helper.assertTrue(
                            bystanderSounds.size() == 2
                                    && bystanderSounds.get(1).getSound().value() == SoundEvents.WOODEN_DOOR_CLOSE
                                    && soundsAt(aConn, center).isEmpty(),
                            "server replay must exclude the predicting actor for the close sound too");
                })
                .thenExecute(() -> {
                    level.getServer().getPlayerList().remove(a);
                    level.getServer().getPlayerList().remove(b);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_fence_gate_facing_and_iron_permissions(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, center);
        BlockState closedGate = Blocks.OAK_FENCE_GATE.defaultBlockState()
                .setValue(FenceGateBlock.OPEN, false)
                .setValue(FenceGateBlock.FACING, Direction.SOUTH);
        BlockPlacement gate = new BlockPlacement(center, closedGate);
        PlacementStorage storage = PlacementStorage.of(chunk);
        storage.add(gate);
        CapturingConnection conn = new CapturingConnection();
        ServerPlayer player = login(helper, conn, profile(), supportAbs, EYE_OFFSET);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.setBlock(SUPPORT.above().south(), Blocks.AIR);
                    // The iron door's two-block bounds are centered on the upper barrier plane.
                    helper.setBlock(SUPPORT.above().above().south(), Blocks.AIR);
                    aimAt(player, PlacementShape.of(gate).bounds().getCenter());
                    player.setGameMode(GameType.ADVENTURE);
                    helper.assertTrue(
                            nativeUse(helper, level, player, center) == InteractionResult.FAIL
                                    && recordsAt(storage.blockSnapshot(), center).equals(List.of(gate)),
                            "the server must reject interaction when the authoritative mode forbids building");
                    player.setGameMode(GameType.CREATIVE);

                    BlockPlacement opened = nativeMerge(helper, level, player, chunk, center);
                    helper.assertTrue(
                            opened.state().getValue(FenceGateBlock.OPEN)
                                    && opened.state().getValue(FenceGateBlock.FACING) == Direction.NORTH,
                            "vanilla must apply the player's opening direction, not just flip OPEN");
                    helper.assertTrue(
                            level.getBlockState(center.blockPos()).isAir(),
                            "the captured gate write must not materialize a grid block");

                    storage.remove(opened);
                    BlockPlacement ironDoor = new BlockPlacement(center, Blocks.IRON_DOOR.defaultBlockState());
                    storage.add(ironDoor);
                    aimAt(player, PlacementShape.of(ironDoor).bounds().getCenter());
                    int soundsBefore = soundsAt(conn, center).size();
                    int snapshotsBefore = snapshotsFor(level, conn, chunk.getPos()).size();
                    int placedBefore = placedFor(conn, center).size();
                    helper.assertTrue(
                            !nativeUse(helper, level, player, center).consumesAction()
                                    && recordsAt(storage.blockSnapshot(), center).equals(List.of(ironDoor)),
                            "an iron door must retain vanilla's cannot-open-by-hand rejection");
                    helper.assertTrue(
                            soundsAt(conn, center).size() == soundsBefore
                                    && snapshotsFor(level, conn, chunk.getPos()).size() == snapshotsBefore
                                    && placedFor(conn, center).size() == placedBefore,
                            "a rejected iron interaction must emit no sound, snapshot or record packet");

                    storage.remove(ironDoor);
                    BlockPlacement ironTrapdoor = new BlockPlacement(center, Blocks.IRON_TRAPDOOR.defaultBlockState());
                    storage.add(ironTrapdoor);
                    aimAt(player, PlacementShape.of(ironTrapdoor).bounds().getCenter());
                    helper.assertTrue(
                            !nativeUse(helper, level, player, center).consumesAction()
                                    && recordsAt(storage.blockSnapshot(), center).equals(List.of(ironTrapdoor)),
                            "an iron trapdoor must also remain unchanged");
                    helper.assertTrue(
                            soundsAt(conn, center).size() == soundsBefore
                                    && snapshotsFor(level, conn, chunk.getPos()).size() == snapshotsBefore
                                    && placedFor(conn, center).size() == placedBefore,
                            "the rejected iron trapdoor must have no client side effects");
                })
                .thenExecute(() -> level.getServer().getPlayerList().remove(player))
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_trapdoor_isolates_ticks_and_coexisting_grid_block(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        BlockPos origin = center.blockPos();
        LevelChunk chunk = loadedChunk(helper, center);
        level.setBlockAndUpdate(origin, Blocks.STONE.defaultBlockState());
        BlockState closed = Blocks.OAK_TRAPDOOR.defaultBlockState()
                .setValue(TrapDoorBlock.OPEN, false)
                .setValue(TrapDoorBlock.WATERLOGGED, true);
        BlockPlacement trapdoor = new BlockPlacement(center, closed);
        PlacementStorage storage = PlacementStorage.of(chunk);
        storage.add(trapdoor);
        CapturingConnection conn = new CapturingConnection();
        ServerPlayer player = login(helper, conn, profile(), supportAbs, 1.1);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.setBlock(SUPPORT.above().south(), Blocks.AIR);
                    aimAt(player, PlacementShape.of(trapdoor).bounds().getCenter());
                    int placedBefore = placedFor(conn, center).size();
                    InteractionResult result = nativeUse(helper, level, player, center);
                    helper.assertTrue(result == InteractionResult.FAIL, "a scheduled fluid tick must fail the native use");
                    helper.assertTrue(
                            recordsAt(storage.blockSnapshot(), center).equals(List.of(trapdoor)),
                            "the rejected waterlogged trapdoor must retain its exact closed record");
                    helper.assertTrue(
                            level.getBlockState(origin).is(Blocks.STONE)
                                    && !level.getFluidTicks().hasScheduledTick(origin, Fluids.WATER),
                            "capture must preserve the coexisting grid block and suppress the fluid tick");
                    helper.assertTrue(
                            placedFor(conn, center).size() == placedBefore,
                            "a rolled-back interaction must not emit a placement record");

                    BlockPlacement stone = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
                    storage.remove(trapdoor);
                    storage.add(stone);
                    helper.assertTrue(
                            !nativeUse(helper, level, player, center).consumesAction()
                                    && recordsAt(storage.blockSnapshot(), center).equals(List.of(stone))
                                    && level.getBlockState(origin).is(Blocks.STONE),
                            "a non-interactive placement and the coexisting grid block must both stay unchanged");
                })
                .thenExecute(() -> level.getServer().getPlayerList().remove(player))
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_flower_pot_replaces_state_and_returns_flower(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        BlockPos origin = center.blockPos();
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementStorage storage = PlacementStorage.of(chunk);
        BlockPlacement emptyPot = new BlockPlacement(center, Blocks.FLOWER_POT.defaultBlockState());
        storage.add(emptyPot);
        BlockState coexisting = Blocks.WHITE_CARPET.defaultBlockState();
        level.setBlockAndUpdate(origin, coexisting);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        a.setGameMode(GameType.SURVIVAL);
        ServerPlayer b = loginBystander(helper, bConn, supportAbs);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.setBlock(SUPPORT.above().south(), Blocks.AIR);
                    aimAt(a, PlacementShape.of(emptyPot).bounds().getCenter());
                    int aSnapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();

                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.POPPY, 2));
                    BlockPlacement potted = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(
                            potted.state().is(Blocks.POTTED_POPPY)
                                    && a.getMainHandItem().getCount() == 1,
                            "survival insertion must select the vanilla potted block and consume one flower");
                    assertOnePlacedRecord(helper, aConn, center, potted, 1);
                    assertOnePlacedRecord(helper, bConn, center, potted, 1);

                    a.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    BlockPlacement emptied = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(
                            emptied.state().is(Blocks.FLOWER_POT)
                                    && a.getMainHandItem().is(Items.POPPY)
                                    && a.getMainHandItem().getCount() == 1,
                            "empty-hand use must restore the empty pot and return its flower");
                    assertOnePlacedRecord(helper, aConn, center, emptied, 2);
                    assertOnePlacedRecord(helper, bConn, center, emptied, 2);

                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STONE, 3));
                    helper.assertTrue(
                            nativeUse(helper, level, a, center) == InteractionResult.CONSUME
                                    && recordsAt(storage.blockSnapshot(), center).equals(List.of(emptied))
                                    && a.getMainHandItem().getCount() == 3,
                            "an invalid plant must consume the click while retaining the empty pot and held item");
                    assertOnePlacedRecord(helper, aConn, center, emptied, 2);
                    assertOnePlacedRecord(helper, bConn, center, emptied, 2);

                    a.setGameMode(GameType.CREATIVE);
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.POPPY, 2));
                    BlockPlacement creativePotted = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(
                            creativePotted.state().is(Blocks.POTTED_POPPY)
                                    && a.getMainHandItem().getCount() == 2,
                            "creative insertion must use the same cross-block replacement without consuming");
                    assertOnePlacedRecord(helper, aConn, center, creativePotted, 3);
                    assertOnePlacedRecord(helper, bConn, center, creativePotted, 3);

                    a.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    BlockPlacement creativeEmptied = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(
                            creativeEmptied.state().is(Blocks.FLOWER_POT),
                            "creative empty-hand use must return to the empty pot");
                    assertOnePlacedRecord(helper, aConn, center, creativeEmptied, 4);
                    assertOnePlacedRecord(helper, bConn, center, creativeEmptied, 4);
                    helper.assertTrue(
                            snapshotsFor(level, aConn, chunk.getPos()).size() == aSnapshotsBefore
                                    && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshotsBefore,
                            "each flower-pot transition must sync one record, never a chunk snapshot");
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting),
                            "flower-pot interactions must preserve the coexisting grid block");
                })
                .thenExecute(() -> {
                    level.getServer().getPlayerList().remove(a);
                    level.getServer().getPlayerList().remove(b);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_candle_empty_hand_extinguishes_without_dirtying_pass(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = aboveCenter(supportAbs);
        BlockPos origin = center.blockPos();
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementStorage storage = PlacementStorage.of(chunk);
        BlockPlacement lit = new BlockPlacement(
                center, Blocks.CANDLE.defaultBlockState().setValue(CandleBlock.LIT, true));
        storage.add(lit);
        BlockState coexisting = Blocks.WHITE_CARPET.defaultBlockState();
        level.setBlockAndUpdate(origin, coexisting);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, EYE_OFFSET);
        ServerPlayer b = loginBystander(helper, bConn, supportAbs);

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.setBlock(SUPPORT.above().south(), Blocks.AIR);
                    aimAt(a, PlacementShape.of(lit).bounds().getCenter());
                    int aSnapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    int aSoundsBefore = soundsAt(aConn, center).size();
                    int bSoundsBefore = soundsAt(bConn, center).size();

                    BlockPlacement extinguished = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(
                            !extinguished.state().getValue(CandleBlock.LIT)
                                    && a.getMainHandItem().isEmpty(),
                            "empty-hand use must extinguish the candle without changing the held stack");
                    assertOnePlacedRecord(helper, aConn, center, extinguished, 1);
                    assertOnePlacedRecord(helper, bConn, center, extinguished, 1);
                    List<ClientboundSoundPacket> aSounds = soundsAt(aConn, center);
                    List<ClientboundSoundPacket> bSounds = soundsAt(bConn, center);
                    helper.assertTrue(
                            aSounds.size() == aSoundsBefore + 1
                                    && bSounds.size() == bSoundsBefore + 1
                                    && aSounds.get(aSounds.size() - 1).getSound().value()
                                            == SoundEvents.CANDLE_EXTINGUISH
                                    && bSounds.get(bSounds.size() - 1).getSound().value()
                                            == SoundEvents.CANDLE_EXTINGUISH,
                            "the vanilla extinguish sound must reach both nearby clients exactly once");

                    helper.assertTrue(
                            !nativeUse(helper, level, a, center).consumesAction()
                                    && recordsAt(storage.blockSnapshot(), center).equals(List.of(extinguished)),
                            "using an unlit candle with an empty hand must remain a clean PASS");
                    assertOnePlacedRecord(helper, aConn, center, extinguished, 1);
                    assertOnePlacedRecord(helper, bConn, center, extinguished, 1);
                    helper.assertTrue(
                            soundsAt(aConn, center).size() == aSoundsBefore + 1
                                    && soundsAt(bConn, center).size() == bSoundsBefore + 1
                                    && snapshotsFor(level, aConn, chunk.getPos()).size() == aSnapshotsBefore
                                    && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshotsBefore,
                            "the PASS fallback must emit no extra sound, record or snapshot");
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting),
                            "candle use must preserve the coexisting grid block");
                })
                .thenExecute(() -> {
                    level.getServer().getPlayerList().remove(a);
                    level.getServer().getPlayerList().remove(b);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_candle_merge_stacks_to_four_and_cap_consumes_nothing(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // The candle anchors above the arena barrier lid: that cell sits above every batch
        // bystander's bounding box (eyes at supportY+1.4), so vanilla's entity-obstruction check
        // inside BlockItem.place can never flake on the shared random chunk layout, and the
        // merge ray at lid height crosses only air.
        BlockPos lid = supportAbs.above().above();
        PlacementPos center = aboveCenter(lid);
        BlockPos origin = center.blockPos();
        LevelChunk chunk = loadedChunk(helper, center);
        // A real, low-profile grid block coexists in the origin cell; its 1/16 outline stays
        // below the horizontal merge ray so the placement itself is still the picked target.
        BlockState coexisting = Blocks.WHITE_CARPET.defaultBlockState();

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, 4.4);
        a.setGameMode(GameType.SURVIVAL);
        ServerPlayer b = loginBystander(helper, bConn, supportAbs);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.CANDLE, 10));

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    HitResult aim = a.pick(a.blockInteractionRange(), 1.0F, false);
                    helper.assertTrue(
                            aim instanceof BlockHitResult lidHit && lidHit.getBlockPos().equals(lid),
                            "expected the downward aim to hit the arena lid, got " + aim);
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.0,
                            PlacementTransform.IDENTITY, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the candle free placement was rejected");
                    helper.assertTrue(
                            placed.get().center().equals(center),
                            "expected the candle above the lid at " + center + ", got " + placed.get().center());
                    helper.assertTrue(
                            ((BlockPlacement) placed.get()).state().getValue(CandleBlock.CANDLES) == 1,
                            "the free-placed candle must start at one");
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == 9,
                            "the survival free placement must consume exactly one candle");
                    int stateId = Block.getId(((BlockPlacement) placed.get()).state());
                    assertPlacedBroadcast(helper, aConn, center, stateId);
                    assertPlacedBroadcast(helper, bConn, center, stateId);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(List.of(placed.get())),
                            "the free-placed candle must be stored exactly once at its center");
                    helper.assertTrue(
                            level.getBlockState(origin).isAir() && level.getBlockState(origin.south()).isAir(),
                            "the free placement must not materialize a grid block at or beside the origin");
                    // The real grid block shares the origin cell with the stored candle: the native
                    // merge must read and write only the virtual state and leave this block untouched.
                    level.setBlockAndUpdate(origin, coexisting);
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting),
                            "the coexisting grid block must be installed at the origin cell");
                })
                .thenExecute(() -> {
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting),
                            "the coexisting grid block must still occupy the origin before the first merge");
                    BlockPlacement one = recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).get(0);
                    // aimAt stands two blocks south at the box center height; the actor's box never
                    // overlaps the candle shape, and the ray stays inside it as the candles grow.
                    aimAt(a, PlacementShape.of(one).bounds().getCenter());
                    for (int candles = 2; candles <= 4; candles++) {
                        int soundsBefore = soundsAt(aConn, center).size();
                        int bSoundsBefore = soundsAt(bConn, center).size();
                        int snapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                        int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                        BlockPlacement merged = nativeMerge(helper, level, a, chunk, center);
                        helper.assertTrue(
                                merged.state().getValue(CandleBlock.CANDLES) == candles,
                                "the same-item right click must stack the candle to " + candles
                                        + ", got " + merged.state().getValue(CandleBlock.CANDLES));
                        helper.assertTrue(
                                merged.center().equals(center)
                                        && merged.transform().equals(PlacementTransform.IDENTITY)
                                        && merged.rememberOutline(),
                                "the merge must preserve center, transform and the outline marker");
                        helper.assertTrue(
                                a.getMainHandItem().getCount() == 10 - candles,
                                "the survival merge to " + candles + " must consume exactly one candle");
                        assertOnePlacedRecord(helper, aConn, center, merged, candles);
                        assertOnePlacedRecord(helper, bConn, center, merged, candles);
                        helper.assertTrue(
                                snapshotsFor(level, aConn, chunk.getPos()).size() == snapshotsBefore
                                        && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshotsBefore,
                                "each merge must send one record without resending a chunk snapshot");
                        List<ClientboundSoundPacket> bystanderSounds = soundsAt(bConn, center);
                        helper.assertTrue(
                                soundsAt(aConn, center).size() == soundsBefore
                                        && bystanderSounds.size() == bSoundsBefore + 1
                                        && bystanderSounds.get(bystanderSounds.size() - 1).getSound().value()
                                                == SoundEvents.CANDLE_PLACE,
                                "each merge must exclude the predicting actor and replay once to the bystander");
                    }
                    helper.assertTrue(
                            placedFor(aConn, center).size() == 4 && placedFor(bConn, center).size() == 4,
                            "each candle merge must sync exactly one incremental place payload");

                    // At four candles vanilla canBeReplaced refuses the merge; the native session
                    // must reject without consuming, writing storage or materializing a grid block.
                    BlockPlacement four = recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).get(0);
                    int soundsBefore = soundsAt(aConn, center).size();
                    int bSoundsBefore = soundsAt(bConn, center).size();
                    int snapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    PlacementTargeting.Target target = repickPlacement(helper, level, a, center);
                    InteractionResult capped = PlacementService.nativeUseItemOn(
                            a.gameMode, a, level, a.getMainHandItem(), InteractionHand.MAIN_HAND,
                            target.surfaceHit());
                    helper.assertTrue(
                            capped == InteractionResult.FAIL,
                            "the four-candle cap must preserve vanilla's non-consuming FAIL, got " + capped);
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == 6,
                            "the capped right click must not consume the held candle");
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(List.of(four)),
                            "the capped placement must stay at four candles");
                    helper.assertTrue(
                            soundsAt(aConn, center).size() == soundsBefore
                                    && soundsAt(bConn, center).size() == bSoundsBefore
                                    && snapshotsFor(level, aConn, chunk.getPos()).size() == snapshotsBefore
                                    && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshotsBefore,
                            "the rejected cap must emit neither sound nor a snapshot to any client");
                    helper.assertTrue(
                            placedFor(aConn, center).size() == 4 && placedFor(bConn, center).size() == 4,
                            "the rejected cap must not emit an incremental place payload");
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting)
                                    && level.getBlockState(origin.south()).isAir(),
                            "the merges and the refused cap must leave the coexisting grid block untouched");
                    helper.assertBlockPresent(Blocks.BARRIER, SUPPORT.above().above());
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenExecute(() -> {
                    level.getServer().getPlayerList().remove(a);
                    level.getServer().getPlayerList().remove(b);
                })
                .thenSucceed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_rotated_slab_merge_uses_local_hit_face(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Same lid-height isolation as the candle test: no batch entity can obstruct the merge.
        BlockPos lid = supportAbs.above().above();
        PlacementPos center = aboveCenter(lid);
        BlockPos origin = center.blockPos();
        LevelChunk chunk = loadedChunk(helper, center);
        // A real, low-profile grid block coexists in the origin cell; its 1/16 outline stays
        // below the horizontal merge ray so the placement itself is still the picked target.
        BlockState coexisting = Blocks.WHITE_CARPET.defaultBlockState();
        // Rx(90) maps local UP to world SOUTH, so the lid-top slab's world south face is its local
        // top face. A bottom slab only merges through a local UP (or upper-half horizontal) click:
        // feeding the world SOUTH face to BlockItem.place would refuse the merge, so the
        // double-slab commit below proves the pipeline handed localHit to the vanilla algorithm.
        PlacementTransform transform =
                new PlacementTransform(new PlacementRotation(90.0F, 0.0F, 0.0F), 1.0F);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, 4.4);
        a.setGameMode(GameType.SURVIVAL);
        ServerPlayer b = loginBystander(helper, bConn, supportAbs);
        a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.OAK_SLAB, 4));

        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    HitResult aim = a.pick(a.blockInteractionRange(), 1.0F, false);
                    helper.assertTrue(
                            aim instanceof BlockHitResult lidHit && lidHit.getBlockPos().equals(lid),
                            "expected the downward aim to hit the arena lid, got " + aim);
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.0, transform, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the rotated slab free placement was rejected");
                    helper.assertTrue(
                            placed.get().center().equals(center),
                            "expected the rotated slab above the lid at " + center + ", got " + placed.get().center());
                    helper.assertTrue(
                            ((BlockPlacement) placed.get()).state().getValue(SlabBlock.TYPE) == SlabType.BOTTOM,
                            "the lid-top slab must place as a bottom slab");
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == 3,
                            "the survival free placement must consume exactly one slab");
                    int stateId = Block.getId(((BlockPlacement) placed.get()).state());
                    assertPlacedBroadcast(helper, aConn, center, stateId, transform);
                    assertPlacedBroadcast(helper, bConn, center, stateId, transform);
                    helper.assertTrue(
                            recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).equals(List.of(placed.get())),
                            "the rotated slab must be stored exactly once at its center");
                    helper.assertTrue(
                            level.getBlockState(origin).isAir() && level.getBlockState(origin.south()).isAir(),
                            "the free placement must not materialize a grid block at or beside the origin");
                    // The real grid block shares the origin cell with the stored slab: the native
                    // merge must read and write only the virtual state and leave this block untouched.
                    level.setBlockAndUpdate(origin, coexisting);
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting),
                            "the coexisting grid block must be installed at the origin cell");
                })
                .thenExecute(() -> {
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting),
                            "the coexisting grid block must still occupy the origin before the merge");
                    // Stand two and a half blocks south at the box center height: the ray crosses
                    // only air above the arena, and the actor clears the lid edge that aimAt's
                    // exact two-block offset would clip.
                    aim(a, supportAbs.getX() + 0.5, lid.getY() + 1.5, supportAbs.getZ() + 2.5, 180.0F, 0.0F);
                    PlacementTargeting.Target target = repickPlacement(helper, level, a, center);
                    helper.assertTrue(
                            target.surfaceHit().getDirection() == Direction.SOUTH,
                            "the world strike must stay on the SOUTH face, got " + target.surfaceHit().getDirection());
                    BlockHitResult local = target.localHit();
                    helper.assertTrue(
                            local.getDirection() == Direction.UP && local.getBlockPos().equals(origin),
                            "the inverse-transformed hit must read the local UP face at the origin, got " + local);
                    Vec3 localPosition = local.getLocation();
                    helper.assertTrue(
                            Math.abs(localPosition.x - (origin.getX() + 0.5)) < 1.0E-6
                                    && Math.abs(localPosition.y - (origin.getY() + 0.5)) < 1.0E-6
                                    && Math.abs(localPosition.z - (origin.getZ() + 0.5)) < 1.0E-6,
                            "the local hit must write the in-cell position back at the origin cell, got "
                                    + localPosition);
                    int soundsBefore = soundsAt(aConn, center).size();
                    int bSoundsBefore = soundsAt(bConn, center).size();
                    int snapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
                    int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
                    BlockPlacement merged = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(
                            merged.state().getValue(SlabBlock.TYPE) == SlabType.DOUBLE,
                            "the same-item right click must merge the slab into a double slab");
                    helper.assertTrue(
                            merged.center().equals(center) && merged.transform().equals(transform)
                                    && merged.rememberOutline(),
                            "the merge must preserve center, transform and the outline marker");
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == 2,
                            "the survival slab merge must consume exactly one slab");
                    assertOnePlacedRecord(helper, aConn, center, merged, 2);
                    assertOnePlacedRecord(helper, bConn, center, merged, 2);
                    helper.assertTrue(
                            snapshotsFor(level, aConn, chunk.getPos()).size() == snapshotsBefore
                                    && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshotsBefore,
                            "the merge must send one record without resending a chunk snapshot");
                    List<ClientboundSoundPacket> bystanderSounds = soundsAt(bConn, center);
                    helper.assertTrue(
                            soundsAt(aConn, center).size() == soundsBefore
                                    && bystanderSounds.size() == bSoundsBefore + 1
                                    && bystanderSounds.get(bystanderSounds.size() - 1).getSound().value()
                                            == SoundEvents.WOOD_PLACE,
                            "the merge must exclude the predicting actor and replay once to the bystander");
                    helper.assertTrue(
                            level.getBlockState(origin).equals(coexisting)
                                    && level.getBlockState(origin.south()).isAir(),
                            "the merge must leave the coexisting grid block untouched and materialize nothing");
                    helper.assertBlockPresent(Blocks.BARRIER, SUPPORT.above().above());
                    helper.assertBlockPresent(Blocks.STONE, SUPPORT);
                })
                .thenExecute(() -> {
                    level.getServer().getPlayerList().remove(a);
                    level.getServer().getPlayerList().remove(b);
                })
                .thenSucceed();
    }

    /**
     * The outline-restore resource-conservation loop after native evolution (state-duplication
     * defect): a double oak slab, four candles, four waterlogged sea pickles and a potted
     * flowerpot each break with their real evolved vanilla loot, then a matched single-item
     * restore must rebuild only the source item's fresh placement state — never the remembered
     * DOUBLE/count/waterlogged state — consuming exactly one item, keeping the pose, removing
     * the outline and syncing a full-layer snapshot. The repeated break drops only the restored
     * single unit, closing the no-net-gain loop. The potted pot is a different Block than the
     * empty pot item, so its restore must reject without consuming or touching the outline.
     */
    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void native_evolved_outline_restore_conserves_resources(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Same lid-height isolation as the merge tests: the placement cell sits above every
        // batch bystander's box and the horizontal break/restore rays cross only air.
        BlockPos lid = supportAbs.above().above();
        PlacementPos center = aboveCenter(lid);
        LevelChunk chunk = loadedChunk(helper, center);
        PlacementStorage storage = PlacementStorage.of(chunk);
        AABB dropArea = new AABB(center.blockPos());
        clearDrops(level, dropArea);

        CapturingConnection aConn = new CapturingConnection();
        CapturingConnection bConn = new CapturingConnection();
        ServerPlayer a = login(helper, aConn, profile(), supportAbs, 4.4);
        a.setGameMode(GameType.SURVIVAL);
        ServerPlayer b = loginBystander(helper, bConn, supportAbs);
        RestoreArena arena = new RestoreArena(helper, level, a, aConn, bConn, chunk, center);

        GameTestSequence sequence = helper.startSequence().thenIdle(2);
        // Double oak slab: Rx(90) maps the horizontal world strike to local UP, so vanilla
        // accepts one free placement plus one native merge as a bottom slab becoming DOUBLE.
        PlacementTransform slabPose =
                new PlacementTransform(new PlacementRotation(90.0F, 0.0F, 0.0F), 1.0F);
        sequence = appendRestoreLoop(
                arena,
                sequence,
                () -> {
                    moveEye(a, supportAbs, 4.4);
                    HitResult aim = a.pick(a.blockInteractionRange(), 1.0F, false);
                    helper.assertTrue(
                            aim instanceof BlockHitResult lidHit && lidHit.getBlockPos().equals(lid),
                            "expected the downward aim to hit the arena lid, got " + aim);
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.OAK_SLAB, 4));
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.0, slabPose, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the slab free placement was rejected");
                    helper.assertTrue(
                            placed.get().center().equals(center)
                                    && ((BlockPlacement) placed.get()).state().getValue(SlabBlock.TYPE) == SlabType.BOTTOM,
                            "the lid-top slab must place as a bottom slab at " + center + ", got " + placed.get());
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == 3,
                            "the survival slab free placement must consume exactly one slab");
                    aimAt(a, PlacementShape.of(placed.get()).bounds().getCenter());
                    BlockPlacement evolved = nativeMerge(helper, level, a, chunk, center);
                    helper.assertTrue(
                            evolved.state().getValue(SlabBlock.TYPE) == SlabType.DOUBLE
                                    && evolved.center().equals(center)
                                    && evolved.transform().equals(slabPose)
                                    && evolved.rememberOutline(),
                            "the native merge must evolve the slab to DOUBLE in place, got " + evolved);
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == 2,
                            "the survival slab merge must consume exactly one slab");
                    return evolved;
                },
                new ItemStack(Items.DIAMOND_AXE),
                false,
                new ItemStack(Items.OAK_SLAB, 2),
                2,
                Blocks.OAK_SLAB.defaultBlockState());
        // Four candles: one free placement plus three native merges evolve the count to four.
        sequence = appendRestoreLoop(
                arena,
                sequence,
                () -> {
                    moveEye(a, supportAbs, 4.4);
                    HitResult aim = a.pick(a.blockInteractionRange(), 1.0F, false);
                    helper.assertTrue(
                            aim instanceof BlockHitResult lidHit && lidHit.getBlockPos().equals(lid),
                            "expected the downward aim to hit the arena lid, got " + aim);
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.CANDLE, 10));
                    Optional<Placement> placed = PlacementService.place(
                            level, a, InteractionHand.MAIN_HAND, 0.0,
                            PlacementTransform.IDENTITY, PlacementForm.BLOCK);
                    helper.assertTrue(placed.isPresent(), "the candle free placement was rejected");
                    helper.assertTrue(
                            placed.get().center().equals(center)
                                    && ((BlockPlacement) placed.get()).state().getValue(CandleBlock.CANDLES) == 1,
                            "the free-placed candle must start at one at " + center + ", got " + placed.get());
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == 9,
                            "the survival candle free placement must consume exactly one candle");
                    aimAt(a, PlacementShape.of(placed.get()).bounds().getCenter());
                    BlockPlacement evolved = (BlockPlacement) placed.get();
                    for (int candles = 2; candles <= 4; candles++) {
                        evolved = nativeMerge(helper, level, a, chunk, center);
                        helper.assertTrue(
                                evolved.state().getValue(CandleBlock.CANDLES) == candles,
                                "the native merge must stack the candle to " + candles
                                        + ", got " + evolved.state().getValue(CandleBlock.CANDLES));
                        helper.assertTrue(
                                a.getMainHandItem().getCount() == 10 - candles,
                                "the survival merge to " + candles + " must consume exactly one candle");
                        aimAt(a, PlacementShape.of(evolved).bounds().getCenter());
                    }
                    helper.assertTrue(
                            evolved.center().equals(center)
                                    && evolved.transform().equals(PlacementTransform.IDENTITY)
                                    && evolved.rememberOutline(),
                            "the candle merges must preserve center, transform and the outline marker");
                    return evolved;
                },
                ItemStack.EMPTY,
                false,
                new ItemStack(Items.CANDLE, 6),
                4,
                Blocks.CANDLE.defaultBlockState());
        // Four waterlogged sea pickles: waterlogging cannot arise from a free placement above
        // air, so seed the waterlogged single pickle the way the trapdoor fixture seeds its
        // waterlogged state, then let native merges evolve the count. The rotated pose makes
        // the restore's transform preservation a non-trivial assertion.
        PlacementTransform picklePose =
                new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F);
        sequence = appendRestoreLoop(
                arena,
                sequence,
                () -> {
                    BlockPlacement seed = new BlockPlacement(
                            center,
                            Blocks.SEA_PICKLE.defaultBlockState()
                                    .setValue(SeaPickleBlock.PICKLES, 1)
                                    .setValue(SeaPickleBlock.WATERLOGGED, true),
                            picklePose,
                            true);
                    storage.add(seed);
                    a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SEA_PICKLE, 5));
                    aimAt(a, PlacementShape.of(seed).bounds().getCenter());
                    BlockPlacement evolved = seed;
                    for (int pickles = 2; pickles <= 4; pickles++) {
                        evolved = nativeMerge(helper, level, a, chunk, center);
                        helper.assertTrue(
                                evolved.state().getValue(SeaPickleBlock.PICKLES) == pickles
                                        && evolved.state().getValue(SeaPickleBlock.WATERLOGGED),
                                "the native merge must stack to " + pickles
                                        + " waterlogged pickles, got " + evolved.state());
                        helper.assertTrue(
                                a.getMainHandItem().getCount() == 5 - (pickles - 1),
                                "the survival merge to " + pickles + " must consume exactly one sea pickle");
                        aimAt(a, PlacementShape.of(evolved).bounds().getCenter());
                    }
                    helper.assertTrue(
                            evolved.center().equals(center)
                                    && evolved.transform().equals(picklePose)
                                    && evolved.rememberOutline(),
                            "the pickle merges must preserve center, the rotated pose and the outline marker");
                    helper.assertTrue(
                            level.getBlockState(center.blockPos()).isAir(),
                            "the pickle merges must not materialize a grid block");
                    return evolved;
                },
                ItemStack.EMPTY,
                true,
                new ItemStack(Items.SEA_PICKLE, 2),
                4,
                Blocks.SEA_PICKLE.defaultBlockState().setValue(SeaPickleBlock.WATERLOGGED, false));
        // Potted flowerpot: pot and potted pot are different Blocks, so no held item can legally
        // rebuild the potted outline — the restore must reject without consuming anything.
        sequence.thenExecute(() -> {
            BlockPlacement emptyPot = new BlockPlacement(
                    center, Blocks.FLOWER_POT.defaultBlockState(), PlacementTransform.IDENTITY, true);
            storage.add(emptyPot);
            a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.POPPY, 2));
            aimAt(a, PlacementShape.of(emptyPot).bounds().getCenter());
            BlockPlacement potted = nativeMerge(helper, level, a, chunk, center);
            helper.assertTrue(
                    potted.state().is(Blocks.POTTED_POPPY) && a.getMainHandItem().getCount() == 1,
                    "the native insertion must pot the poppy and consume exactly one flower");
            // Flower pots have zero hardness: survival START commits instantly and drops both parts.
            a.setOnGround(true);
            int aSnapshotsBefore = snapshotsFor(level, aConn, chunk.getPos()).size();
            int bSnapshotsBefore = snapshotsFor(level, bConn, chunk.getPos()).size();
            Optional<Placement> broken = PlacementService.startBreaking(level, a);
            helper.assertTrue(
                    broken.isPresent() && broken.get().equals(potted),
                    "the zero-hardness potted pot must break instantly in survival, got " + broken);
            assertBrokenBroadcast(helper, level, aConn, chunk, potted, aSnapshotsBefore);
            assertBrokenBroadcast(helper, level, bConn, chunk, potted, bSnapshotsBefore);
            helper.assertTrue(
                    recordsAt(storage.blockSnapshot(), center).isEmpty()
                            && outlinesAt(storage, center).equals(List.of(new PlacementOutline(potted, true))),
                    "the potted break must leave the identical remembered potted outline");
            helper.assertTrue(
                    itemCount(level, dropArea, Items.FLOWER_POT) == 1
                            && itemCount(level, dropArea, Items.POPPY) == 1
                            && dropCount(level, dropArea) == 2,
                    "the potted pot break must drop exactly its pot and its flower");
            clearDrops(level, dropArea);

            a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.FLOWER_POT, 3));
            aimAt(a, PlacementShape.of(potted).bounds().getCenter());
            assertOutlineAim(helper, level, a, center, potted);
            int aSnapshots = snapshotsFor(level, aConn, chunk.getPos()).size();
            int bSnapshots = snapshotsFor(level, bConn, chunk.getPos()).size();
            int aSounds = soundsAt(aConn, center).size();
            int bSounds = soundsAt(bConn, center).size();
            int aPlaced = placedFor(aConn, center).size();
            int bPlaced = placedFor(bConn, center).size();
            helper.assertTrue(
                    PlacementService.restore(level, a, center).isEmpty(),
                    "an empty flowerpot item is a different Block and must not rebuild the potted outline");
            helper.assertTrue(
                    a.getMainHandItem().getCount() == 3,
                    "the rejected potted restore must not consume the held flowerpot");
            helper.assertTrue(
                    outlinesAt(storage, center).equals(List.of(new PlacementOutline(potted, true)))
                            && recordsAt(storage.blockSnapshot(), center).isEmpty(),
                    "the rejected restore must retain the identical remembered outline and place nothing");
            helper.assertTrue(
                    snapshotsFor(level, aConn, chunk.getPos()).size() == aSnapshots
                            && snapshotsFor(level, bConn, chunk.getPos()).size() == bSnapshots
                            && soundsAt(aConn, center).size() == aSounds
                            && soundsAt(bConn, center).size() == bSounds
                            && placedFor(aConn, center).size() == aPlaced
                            && placedFor(bConn, center).size() == bPlaced,
                    "the rejected restore must emit no snapshot, sound or record to any client");

            a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.POPPY, 1));
            helper.assertTrue(
                    PlacementService.restore(level, a, center).isEmpty()
                            && a.getMainHandItem().getCount() == 1
                            && outlinesAt(storage, center).equals(List.of(new PlacementOutline(potted, true))),
                    "a flower alone must also be rejected without consuming or touching the outline");
        })
                .thenExecute(() -> {
                    level.getServer().getPlayerList().remove(a);
                    level.getServer().getPlayerList().remove(b);
                })
                .thenSucceed();
    }

    /** The shared lid arena the restore-conservation families run in, one after another. */
    private record RestoreArena(
            GameTestHelper helper,
            ServerLevel level,
            ServerPlayer actor,
            CapturingConnection actorConn,
            CapturingConnection bystanderConn,
            LevelChunk chunk,
            PlacementPos center) {
        BlockPos origin() {
            return center.blockPos();
        }

        PlacementStorage storage() {
            return PlacementStorage.of(chunk);
        }

        AABB dropArea() {
            return new AABB(origin());
        }
    }

    /**
     * Appends one family's conserved loop after its native evolution: the family's real survival
     * break route (instant or tracked) dropping the evolved vanilla loot count, the matched
     * single-item restore (source-derived fresh placement state, pose kept, exactly one consumed,
     * outline removed, full-layer snapshot and place sound to every tracking client, no
     * incremental payload), then a repeated break dropping only the restored single unit. Leaves
     * the arena clean for the next family.
     */
    private static GameTestSequence appendRestoreLoop(
            RestoreArena arena,
            GameTestSequence sequence,
            Supplier<BlockPlacement> evolve,
            ItemStack breakTool,
            boolean instantBreak,
            ItemStack restoreSource,
            int expectedEvolvedDrops,
            BlockState expectedRestoredState) {
        GameTestHelper helper = arena.helper();
        ServerLevel level = arena.level();
        ServerPlayer a = arena.actor();
        PlacementPos center = arena.center();
        BlockPos origin = arena.origin();
        LevelChunk chunk = arena.chunk();
        BlockPlacement[] evolvedHolder = new BlockPlacement[1];
        BlockPlacement[] restoredHolder = new BlockPlacement[1];
        int[] evolvedInstantSnapshots = new int[2];
        int[] restoredInstantSnapshots = new int[2];
        Item dropItem = expectedRestoredState.getBlock().asItem();
        return sequence
                .thenExecute(() -> {
                    BlockPlacement evolved = evolve.get();
                    evolvedHolder[0] = evolved;
                    a.setItemInHand(InteractionHand.MAIN_HAND, breakTool.copy());
                    aimAt(a, PlacementShape.of(evolved).bounds().getCenter());
                    // Real players tick airborne; vanilla divides dig speed by five unless
                    // grounded, so simulate the grounded fixture at both break reads.
                    a.setOnGround(true);
                    if (instantBreak) {
                        evolvedInstantSnapshots[0] = snapshotsFor(level, arena.actorConn(), chunk.getPos()).size();
                        evolvedInstantSnapshots[1] = snapshotsFor(level, arena.bystanderConn(), chunk.getPos()).size();
                    }
                    Optional<Placement> started = PlacementService.startBreaking(level, a);
                    helper.assertTrue(
                            instantBreak
                                    ? started.filter(evolved::equals).isPresent()
                                    : started.isEmpty(),
                            "the evolved " + dropItem + " break must follow its "
                                    + (instantBreak ? "instant" : "tracked") + " survival route, got " + started);
                })
                .thenIdle(instantBreak ? 1 : 20)
                .thenExecute(() -> {
                    BlockPlacement evolved = evolvedHolder[0];
                    a.setOnGround(true);
                    int aSnapshotsBefore = instantBreak
                            ? evolvedInstantSnapshots[0]
                            : snapshotsFor(level, arena.actorConn(), chunk.getPos()).size();
                    int bSnapshotsBefore = instantBreak
                            ? evolvedInstantSnapshots[1]
                            : snapshotsFor(level, arena.bystanderConn(), chunk.getPos()).size();
                    Optional<Placement> broken = instantBreak
                            ? Optional.of(evolved)
                            : PlacementService.stopBreaking(level, a);
                    helper.assertTrue(
                            broken.isPresent() && broken.get().equals(evolved),
                            "the survival break must commit the evolved record at " + center + ", got " + broken);
                    assertBrokenBroadcast(helper, level, arena.actorConn(), chunk, evolved, aSnapshotsBefore);
                    assertBrokenBroadcast(helper, level, arena.bystanderConn(), chunk, evolved, bSnapshotsBefore);
                    helper.assertTrue(
                            recordsAt(arena.storage().blockSnapshot(), center).isEmpty(),
                            "the evolved break must remove the record");
                    helper.assertTrue(
                            outlinesAt(arena.storage(), center).equals(List.of(new PlacementOutline(evolved, true))),
                            "the evolved break must leave the identical remembered outline");
                    helper.assertTrue(
                            itemCount(level, arena.dropArea(), dropItem) == expectedEvolvedDrops
                                    && dropCount(level, arena.dropArea()) == expectedEvolvedDrops,
                            "the evolved break must drop exactly " + expectedEvolvedDrops + " " + dropItem
                                    + " and nothing else, got " + dropCount(level, arena.dropArea()));
                    clearDrops(level, arena.dropArea());

                    a.setItemInHand(InteractionHand.MAIN_HAND, restoreSource.copy());
                    aimAt(a, PlacementShape.of(evolved).bounds().getCenter());
                    int aSnapshots = snapshotsFor(level, arena.actorConn(), chunk.getPos()).size();
                    int bSnapshots = snapshotsFor(level, arena.bystanderConn(), chunk.getPos()).size();
                    int aSounds = soundsAt(arena.actorConn(), center).size();
                    int bSounds = soundsAt(arena.bystanderConn(), center).size();
                    int aPlaced = placedFor(arena.actorConn(), center).size();
                    int bPlaced = placedFor(arena.bystanderConn(), center).size();
                    Optional<Placement> restored = PlacementService.restore(level, a, center);
                    helper.assertTrue(
                            restored.isPresent(),
                            "the matched " + restoreSource.getItem() + " source must restore the outline at " + center);
                    BlockPlacement record = (BlockPlacement) restored.get();
                    restoredHolder[0] = record;
                    helper.assertTrue(
                            record.state().equals(expectedRestoredState),
                            "one held item must rebuild its own fresh placement state, never the remembered evolved state, got "
                                    + record.state());
                    helper.assertTrue(
                            record.center().equals(center)
                                    && record.transform().equals(evolved.transform())
                                    && record.rememberOutline(),
                            "the restore must preserve center, transform and the remembered marker");
                    helper.assertTrue(
                            a.getMainHandItem().getCount() == restoreSource.getCount() - 1,
                            "the restore must consume exactly one source item");
                    helper.assertTrue(
                            recordsAt(arena.storage().blockSnapshot(), center).equals(List.of(record))
                                    && outlinesAt(arena.storage(), center).isEmpty(),
                            "the restore must atomically swap the outline for the restored record");
                    helper.assertTrue(
                            snapshotsFor(level, arena.actorConn(), chunk.getPos()).size() == aSnapshots + 1
                                    && snapshotsFor(level, arena.bystanderConn(), chunk.getPos()).size() == bSnapshots + 1,
                            "the restore must resend one full-layer snapshot to every tracking client");
                    helper.assertTrue(
                            latestSnapshotRecords(level, arena.actorConn(), chunk.getPos(), center).equals(List.of(record))
                                    && latestSnapshotRecords(level, arena.bystanderConn(), chunk.getPos(), center)
                                            .equals(List.of(record)),
                            "the restore snapshot must carry the authoritative restored record");
                    helper.assertTrue(
                            placedFor(arena.actorConn(), center).size() == aPlaced
                                    && placedFor(arena.bystanderConn(), center).size() == bPlaced,
                            "the restore must sync a snapshot, not an incremental place payload");
                    List<ClientboundSoundPacket> aSoundsAfter = soundsAt(arena.actorConn(), center);
                    List<ClientboundSoundPacket> bSoundsAfter = soundsAt(arena.bystanderConn(), center);
                    helper.assertTrue(
                            aSoundsAfter.size() == aSounds + 1 && bSoundsAfter.size() == bSounds + 1
                                    && aSoundsAfter.get(aSoundsAfter.size() - 1).getSound().value()
                                            == record.state().getSoundType(level, origin, a).getPlaceSound()
                                    && bSoundsAfter.get(bSoundsAfter.size() - 1).getSound().value()
                                            == record.state().getSoundType(level, origin, a).getPlaceSound(),
                            "the restore must replay the restored block's place sound to every client exactly once");
                    helper.assertTrue(
                            level.getBlockState(origin).isAir(),
                            "the restore must not materialize a grid block at the origin");

                    a.setItemInHand(InteractionHand.MAIN_HAND, breakTool.copy());
                    aimAt(a, PlacementShape.of(record).bounds().getCenter());
                    a.setOnGround(true);
                    if (instantBreak) {
                        restoredInstantSnapshots[0] = snapshotsFor(level, arena.actorConn(), chunk.getPos()).size();
                        restoredInstantSnapshots[1] = snapshotsFor(level, arena.bystanderConn(), chunk.getPos()).size();
                    }
                    Optional<Placement> started = PlacementService.startBreaking(level, a);
                    helper.assertTrue(
                            instantBreak
                                    ? started.filter(record::equals).isPresent()
                                    : started.isEmpty(),
                            "the restored single-unit break must follow its "
                                    + (instantBreak ? "instant" : "tracked") + " survival route, got " + started);
                })
                .thenIdle(instantBreak ? 1 : 20)
                .thenExecute(() -> {
                    BlockPlacement record = restoredHolder[0];
                    a.setOnGround(true);
                    int aSnapshotsBefore = instantBreak
                            ? restoredInstantSnapshots[0]
                            : snapshotsFor(level, arena.actorConn(), chunk.getPos()).size();
                    int bSnapshotsBefore = instantBreak
                            ? restoredInstantSnapshots[1]
                            : snapshotsFor(level, arena.bystanderConn(), chunk.getPos()).size();
                    Optional<Placement> broken = instantBreak
                            ? Optional.of(record)
                            : PlacementService.stopBreaking(level, a);
                    helper.assertTrue(
                            broken.isPresent() && broken.get().equals(record),
                            "the repeated break must commit the restored record, got " + broken);
                    assertBrokenBroadcast(helper, level, arena.actorConn(), chunk, record, aSnapshotsBefore);
                    assertBrokenBroadcast(helper, level, arena.bystanderConn(), chunk, record, bSnapshotsBefore);
                    helper.assertTrue(
                            recordsAt(arena.storage().blockSnapshot(), center).isEmpty(),
                            "the repeated break must remove the restored record");
                    helper.assertTrue(
                            itemCount(level, arena.dropArea(), dropItem) == 1
                                    && dropCount(level, arena.dropArea()) == 1,
                            "the repeated break must drop only the restored single unit, closing the no-net-gain loop");
                    helper.assertTrue(
                            outlinesAt(arena.storage(), center).equals(List.of(new PlacementOutline(record, true))),
                            "the restored record must inherit the remembered outline marker on its next break");
                    // Clean the shared arena for the next family.
                    for (PlacementOutline outline : outlinesAt(arena.storage(), center)) {
                        arena.storage().removeOutline(outline);
                    }
                    clearDrops(level, arena.dropArea());
                });
    }

    /** Authenticates the restore aim so a rejection proves the source match, not a missed ray. */
    private static void assertOutlineAim(
            GameTestHelper helper,
            ServerLevel level,
            ServerPlayer player,
            PlacementPos center,
            Placement expectedContent) {
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        PlacementTargeting.Target realTarget = PlacementTargeting.pick(level, player, hit).orElse(null);
        BlockPos regionCenter = PlacementOutlineTargeting.regionCenter(realTarget, hit, player.blockPosition());
        Optional<PlacementOutlineTargeting.Target> picked =
                PlacementOutlineTargeting.pick(level, player, hit, realTarget, regionCenter);
        helper.assertTrue(
                picked.isPresent()
                        && picked.get().outline().center().equals(center)
                        && picked.get().outline().content().equals(expectedContent),
                "the restore aim must strike the remembered outline at " + center + ", got " + picked);
    }

    // Exact filter to this test's center: the batch shares chunk columns, so other tests'
    // outlines must never enter the comparison.
    private static List<PlacementOutline> outlinesAt(PlacementStorage storage, PlacementPos center) {
        List<PlacementOutline> matches = new ArrayList<>();
        for (PlacementOutline outline : storage.outlines()) {
            if (outline.center().equals(center)) {
                matches.add(outline);
            }
        }
        return matches;
    }

    /** The real dropped item count for one item type inside the drop area. */
    private static int itemCount(ServerLevel level, AABB area, Item item) {
        int count = 0;
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, area)) {
            if (entity.getItem().is(item)) {
                count += entity.getItem().getCount();
            }
        }
        return count;
    }

    /** Every dropped item in the area, so extra resource types cannot hide behind a typed count. */
    private static int dropCount(ServerLevel level, AABB area) {
        int count = 0;
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, area)) {
            count += entity.getItem().getCount();
        }
        return count;
    }

    private static void clearDrops(ServerLevel level, AABB area) {
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, area)) {
            entity.discard();
        }
    }

    /** Re-picks the placement from the player's own ray: the authentication the native entry repeats. */
    private static PlacementTargeting.Target repickPlacement(
            GameTestHelper helper, ServerLevel level, ServerPlayer player, PlacementPos center) {
        HitResult ray = player.pick(player.blockInteractionRange(), 1.0F, false);
        PlacementTargeting.Target target = PlacementTargeting.pick(level, player, ray).orElse(null);
        String diagnostics = "";
        if (target == null) {
            Placement stored = PlacementStorage.of(loadedChunk(helper, center)).placements().stream()
                    .filter(placement -> placement.center().equals(center))
                    .findFirst()
                    .orElse(null);
            Vec3 eye = player.getEyePosition();
            Vec3 pickEye = player.getEyePosition(1.0F);
            Vec3 view = player.getViewVector(1.0F);
            Vec3 to = eye.add(view.scale(player.blockInteractionRange()));
            AABB segment = new AABB(eye, to);
            diagnostics = "[DEBUG-repick] ray=" + ray + ", eye=" + eye + ", pickEye=" + pickEye
                    + ", view=" + view + ", range=" + player.blockInteractionRange()
                    + ", segment=" + segment + ", stored=" + stored;
            if (stored != null) {
                PlacementShape shape = PlacementShape.of(stored);
                diagnostics += ", bounds=" + shape.bounds() + ", intersects=" + shape.intersects(segment)
                        + ", clip=" + shape.clip(eye, to);
            }
        }
        helper.assertTrue(
                target != null && target.placement().center().equals(center),
                "the server re-pick must find the placement at " + center + ", got " + target + diagnostics);
        return target;
    }

    private static InteractionResult nativeUse(
            GameTestHelper helper, ServerLevel level, ServerPlayer player, PlacementPos center) {
        PlacementTargeting.Target target = repickPlacement(helper, level, player, center);
        return PlacementService.nativeUseItemOn(
                player.gameMode, player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND,
                target.surfaceHit());
    }

    /** Drives the native server use pipeline and returns the single committed record at the center. */
    private static BlockPlacement nativeMerge(
            GameTestHelper helper, ServerLevel level, ServerPlayer player, LevelChunk chunk, PlacementPos center) {
        InteractionResult result = nativeUse(helper, level, player, center);
        helper.assertTrue(result.consumesAction(), "the native use at " + center + " must succeed, got " + result);
        List<BlockPlacement> stored = recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center);
        helper.assertTrue(stored.size() == 1, "the native use must keep exactly one record at " + center + ", got " + stored);
        return stored.get(0);
    }

    private static void assertOnePlacedRecord(
            GameTestHelper helper,
            CapturingConnection conn,
            PlacementPos center,
            BlockPlacement expected,
            int expectedCount) {
        List<PlacementPlacedPayload> placed = placedFor(conn, center);
        helper.assertTrue(
                placed.size() == expectedCount,
                "expected " + expectedCount + " incremental records at " + center + ", got " + placed);
        helper.assertTrue(
                placed.get(expectedCount - 1).placement().equals(expected),
                "the latest incremental record must be the authoritative native state, got "
                        + placed.get(expectedCount - 1).placement());
    }

    private static void assertRejectedPlacement(
            GameTestHelper helper,
            ServerLevel level,
            ServerPlayer a,
            CapturingConnection aConn,
            CapturingConnection bConn,
            LevelChunk chunk,
            PlacementPos center) {
        helper.assertTrue(
                PlacementService.place(level, a, InteractionHand.MAIN_HAND, 0.0,
                        PlacementTransform.IDENTITY, PlacementForm.BLOCK).isEmpty(),
                "a forged placement request must be rejected");
        helper.assertTrue(
                recordsAt(PlacementStorage.of(chunk).blockSnapshot(), center).isEmpty(),
                "a rejected placement must not write storage");
        helper.assertTrue(
                placedFor(aConn, center).isEmpty()
                        && placedFor(bConn, center).isEmpty(),
                "a rejected placement must not broadcast to any client");
        helper.assertTrue(
                soundsAt(aConn, center).isEmpty() && soundsAt(bConn, center).isEmpty(),
                "a rejected placement must not play a place sound on any client");
    }

    private static void assertPlacedBroadcast(
            GameTestHelper helper, CapturingConnection conn, PlacementPos center, int stateId) {
        assertPlacedBroadcast(helper, conn, center, stateId, PlacementTransform.IDENTITY);
    }

    private static void assertPlacedBroadcast(
            GameTestHelper helper,
            CapturingConnection conn,
            PlacementPos center,
            int stateId,
            PlacementTransform transform) {
        List<PlacementPlacedPayload> placed = payloadsOf(conn, PlacementPlacedPayload.class);
        // Service placements carry rememberOutline=true, so the expected record must too.
        helper.assertTrue(
                placed.contains(new PlacementPlacedPayload(new BlockPlacement(center, Block.stateById(stateId), transform, true))),
                "expected a place broadcast for " + center + ", got " + placed);
    }

    // Sound broadcast is distance-based, not chunk-based, and the batch shares chunk columns:
    // filter to this test's own center so neighboring tests' place sounds never match.
    private static List<ClientboundSoundPacket> soundsAt(CapturingConnection conn, PlacementPos center) {
        List<ClientboundSoundPacket> matches = new ArrayList<>();
        for (ClientboundSoundPacket sound : conn.sounds) {
            if (sound.getX() == packetCoord(center.blockX())
                    && sound.getY() == packetCoord(center.blockY())
                    && sound.getZ() == packetCoord(center.blockZ())) {
                matches.add(sound);
            }
        }
        return matches;
    }

    // Vanilla's sound-packet getters divide the 1/8 fixed point in float (i2f/fdiv), so beyond
    // 2^23 blocks the .5 cell-center fraction rounds away. Compare in the packet's own
    // quantization instead of exact doubles, or the filter flakes on far-away test layouts.
    private static double packetCoord(double blocks) {
        return (double) ((int) (blocks * 8.0) / 8.0F);
    }

    private static void assertPlaceSound(
            GameTestHelper helper, CapturingConnection conn, PlacementPos center) {
        List<ClientboundSoundPacket> sounds = soundsAt(conn, center);
        helper.assertTrue(
                sounds.size() == 1,
                "expected exactly one place sound at " + center + ", got " + sounds.size());
        ClientboundSoundPacket sound = sounds.get(0);
        helper.assertTrue(
                sound.getSound().value() == SoundEvents.STONE_PLACE,
                "expected the vanilla stone place sound, got " + sound.getSound().value());
        helper.assertTrue(
                sound.getSource() == SoundSource.BLOCKS,
                "expected the BLOCKS source, got " + sound.getSource());
        // Vanilla BlockItem#place: (soundType volume + 1) / 2 and pitch * 0.8; stone is 1.0/1.0.
        helper.assertTrue(
                sound.getVolume() == 1.0F && sound.getPitch() == 0.8F,
                "expected vanilla place volume 1.0 and pitch 0.8, got "
                        + sound.getVolume() + "/" + sound.getPitch());
    }

    // A remembered off-field break leaves a persistent no-owner outline and replaces the
    // incremental PlacementBrokenPayload with a full-layer chunk snapshot, so the break
    // broadcast is a fresh authoritative resend of the surviving layer.
    private static void assertBrokenBroadcast(
            GameTestHelper helper,
            ServerLevel level,
            CapturingConnection conn,
            LevelChunk chunk,
            Placement broken,
            int snapshotsBefore) {
        helper.assertTrue(
                brokenFor(conn, broken.center()).isEmpty(),
                "a remembered break must not send an incremental broken payload for " + broken.center());
        List<ChunkSnapshot> snapshots = snapshotsFor(level, conn, chunk.getPos());
        helper.assertTrue(
                snapshots.size() == snapshotsBefore + 1,
                "a remembered break must broadcast a fresh authoritative chunk snapshot");
        helper.assertTrue(
                snapshots.get(snapshots.size() - 1).placements()
                        .equals(PlacementStorage.of(chunk).placements()),
                "the post-break snapshot must exactly match the surviving server layer");
    }

    private static void assertAimHitsSupport(GameTestHelper helper, ServerPlayer player, BlockPos supportAbs) {
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                hit instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(supportAbs),
                "expected the aim to hit the support stone, got " + hit);
    }

    private static void aimAt(ServerPlayer player, Vec3 target) {
        Vec3 eye = target.add(0.0, 0.0, 2.0);
        Vec3 delta = target.subtract(eye);
        float yaw = (float) (Math.atan2(-delta.x, delta.z) * 180.0 / Math.PI);
        float pitch = (float) (Math.atan2(-delta.y, Math.sqrt(delta.x * delta.x + delta.z * delta.z))
                * 180.0 / Math.PI);
        aim(player, eye.x, eye.y, eye.z, yaw, pitch);
    }

    private static void moveEye(ServerPlayer player, BlockPos supportAbs, double eyeOffset) {
        aim(player, supportAbs.getX() + 0.5, supportAbs.getY() + eyeOffset, supportAbs.getZ() + 0.5, 180.0F, 90.0F);
    }

    private static void aim(ServerPlayer player, double x, double eyeY, double z, float yaw, float pitch) {
        player.moveTo(x, eyeY - player.getEyeHeight(), z, yaw, pitch);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
    }

    private static GameProfile profile() {
        return new GameProfile(UUID.randomUUID(), "sync-test");
    }

    private static ServerPlayer login(
            GameTestHelper helper,
            CapturingConnection connection,
            GameProfile profile,
            BlockPos supportAbs,
            double eyeOffset) {
        return loginAt(
                helper,
                connection,
                profile,
                supportAbs.getX() + 0.5,
                supportAbs.getY() + eyeOffset,
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
    }

    private static ServerPlayer loginBystander(
            GameTestHelper helper, CapturingConnection connection, BlockPos supportAbs) {
        return loginBystander(helper, connection, supportAbs, profile());
    }

    private static ServerPlayer loginBystander(
            GameTestHelper helper, CapturingConnection connection, BlockPos supportAbs, GameProfile profile) {
        // Park the bystander at the chunk center so it tracks the same chunk column as the actor.
        ChunkPos chunkPos = new ChunkPos(supportAbs);
        return loginAt(
                helper,
                connection,
                profile,
                chunkPos.getMiddleBlockX() + 0.5,
                supportAbs.getY() + EYE_OFFSET,
                chunkPos.getMiddleBlockZ() + 0.5,
                0.0F,
                0.0F);
    }

    // The single real-login path: construct, aim, freeze gravity, negotiate channels, placeNewPlayer.
    private static ServerPlayer loginAt(
            GameTestHelper helper,
            CapturingConnection connection,
            GameProfile profile,
            double x,
            double eyeY,
            double z,
            float yaw,
            float pitch) {
        ServerLevel level = helper.getLevel();
        ServerPlayer player =
                new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        aim(player, x, eyeY, z, yaw, pitch);
        // Real players are ticked; noGravity keeps the aim fixed across the test's ticks.
        player.setNoGravity(true);
        activate(connection);
        level.getServer()
                .getPlayerList()
                .placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
        player.setGameMode(GameType.CREATIVE);
        return player;
    }

    // The EmbeddedChannel login skips NeoForge's configuration-phase channel negotiation, so
    // declare the mod's play channels and NeoForge's attachment sync channel the way a connected
    // client would; otherwise NetworkRegistry.checkPacket rejects every custom payload these
    // assertions observe.
    private static void activate(CapturingConnection connection) {
        new EmbeddedChannel(connection);
        ChannelAttributes.getOrCreateCommonChannels(connection, ConnectionProtocol.PLAY)
                .addAll(List.of(
                        PlacementPlacedPayload.TYPE.id(),
                        PlacementBrokenPayload.TYPE.id(),
                        SyncAttachmentsPayload.TYPE.id()));
    }

    private static ServerPlayer playerByProfile(GameTestHelper helper, GameProfile profile) {
        for (ServerPlayer player : helper.getLevel().getServer().getPlayerList().getPlayers()) {
            if (player.getUUID().equals(profile.getId())) {
                return player;
            }
        }
        throw new IllegalStateException("no online player for profile " + profile.getId());
    }

    private static PlacementPos aboveCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                (supportAbs.getY() + 1) * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
    }

    private static PlacementPos supportCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
    }

    private static LevelChunk loadedChunk(GameTestHelper helper, PlacementPos center) {
        ChunkPos chunkPos = new ChunkPos(
                Math.floorDiv(center.x(), UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(center.z(), UNITS_PER_CHUNK_SECTION));
        return helper.getLevel().getChunk(chunkPos.x, chunkPos.z);
    }

    /** Removes every placement and outline this test left at its own exact anchor center. */
    private static void cleanupCenterLayer(PlacementStorage storage, PlacementPos center) {
        for (Placement placed : storage.placements()) {
            if (placed.center().equals(center)) {
                storage.remove(placed);
            }
        }
        for (PlacementOutline outline : storage.outlines()) {
            if (outline.center().equals(center)) {
                storage.removeOutline(outline);
            }
        }
    }

    private static GameTestSequence thenExecuteWithCleanup(
            GameTestSequence sequence, Runnable body, Runnable cleanup) {
        return sequence.thenExecute(() -> {
            try {
                body.run();
            } catch (RuntimeException | Error failure) {
                cleanup.run();
                throw failure;
            }
        });
    }

    /** The first stored item record at the exact center, or null. */
    private static ItemPlacement storedItemAt(GameTestHelper helper, PlacementPos center) {
        for (Placement placement : PlacementStorage.of(loadedChunk(helper, center)).placements()) {
            if (placement instanceof ItemPlacement item && placement.center().equals(center)) {
                return item;
            }
        }
        return null;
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
    // ghost assertions must filter to this test's own centers, not the whole payload type.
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

    private static List<PlacementBrokenPayload> brokenFor(CapturingConnection conn, PlacementPos... centers) {
        Set<PlacementPos> wanted = Set.of(centers);
        List<PlacementBrokenPayload> matches = new ArrayList<>();
        for (PlacementBrokenPayload payload : payloadsOf(conn, PlacementBrokenPayload.class)) {
            if (wanted.contains(payload.center())) {
                matches.add(payload);
            }
        }
        return matches;
    }

    /** One decoded full-layer attachment snapshot, in the frozen count+PlacementCodec form. */
    private record ChunkSnapshot(List<Placement> placements) {
    }

    // NeoForge sends the initial chunk attachment sync inside a ClientboundBundlePacket and
    // update syncs as standalone SyncAttachmentsPayload. Filter to this test's chunk column and
    // the placement attachment type, then decode behind NeoForge's leading has-attachment
    // boolean. BLOCK_PLACEMENTS is the mod's only synced chunk attachment, so exactly one layer
    // follows the boolean.
    private static List<ChunkSnapshot> snapshotsFor(ServerLevel level, CapturingConnection conn, ChunkPos pos) {
        List<ChunkSnapshot> matches = new ArrayList<>();
        for (SyncAttachmentsPayload payload : payloadsOf(conn, SyncAttachmentsPayload.class)) {
            if (!(payload.target() instanceof SyncAttachmentsPayload.ChunkTarget target)
                    || target.pos().x != pos.x
                    || target.pos().z != pos.z
                    || !payload.types().contains(PlacementAttachments.BLOCK_PLACEMENTS.get())) {
                continue;
            }
            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(
                    Unpooled.wrappedBuffer(payload.syncPayload()),
                    level.registryAccess(),
                    ConnectionType.NEOFORGE);
            try {
                if (!buf.readBoolean()) {
                    throw new IllegalStateException(
                            "placement snapshots must stay present so the client refreshes an empty layer");
                }
                int size = buf.readVarInt();
                List<Placement> placements = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    placements.add(PlacementCodec.read(buf));
                }
                matches.add(new ChunkSnapshot(List.copyOf(placements)));
            } finally {
                buf.release();
            }
        }
        return matches;
    }

    private static List<BlockPlacement> latestSnapshotRecords(
            ServerLevel level, CapturingConnection conn, ChunkPos pos, PlacementPos... centers) {
        List<ChunkSnapshot> snapshots = snapshotsFor(level, conn, pos);
        if (snapshots.isEmpty()) {
            return List.of();
        }
        List<BlockPlacement> blocks = new ArrayList<>();
        for (Placement placement : snapshots.get(snapshots.size() - 1).placements()) {
            if (placement instanceof BlockPlacement block) {
                blocks.add(block);
            }
        }
        return recordsAt(blocks, centers);
    }

    /**
     * A real {@link Connection} that records every custom payload and sound packet the server
     * sends to this client, so assertions observe the actual S2C stream rather than a
     * re-derived expectation.
     */
    private static final class CapturingConnection extends Connection {
        private final List<CustomPacketPayload> payloads = new ArrayList<>();
        private final List<ClientboundSoundPacket> sounds = new ArrayList<>();

        private CapturingConnection() {
            super(PacketFlow.SERVERBOUND);
        }

        @Override
        public void send(Packet<?> packet, PacketSendListener listener, boolean flush) {
            record(packet);
            super.send(packet, listener, flush);
        }

        // The initial attachment sync rides a bundle; unwrap it so the inner payloads are
        // observed exactly like standalone ones.
        private void record(Packet<?> packet) {
            if (packet instanceof ClientboundBundlePacket bundle) {
                for (Packet<?> sub : bundle.subPackets()) {
                    record(sub);
                }
            } else if (packet instanceof ClientboundCustomPayloadPacket custom) {
                this.payloads.add(custom.payload());
            } else if (packet instanceof ClientboundSoundPacket sound) {
                this.sounds.add(sound);
            }
        }
    }
}

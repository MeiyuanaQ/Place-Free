package com.youthxin.placefree.clienttest;

import com.youthxin.placefree.placefreeClient;
import com.youthxin.placefree.placement.PlacementPlacedPayload;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.client.PlacementClientAttack;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Real singleplayer scenario for the client smoke: the integrated server prepares a fixed stone
 * support and aim, the client gates are driven with Alt off and on and with a real break request,
 * and only the actual C2S/S2C payload path may create or remove the record. The world is modified
 * at runtime only. In client mode a reload round then re-places the broken record, disables the
 * spawn-chunk radius, teleports the player out of view until the chunk unloads on BOTH sides
 * (proving a real disk roundtrip), teleports back and verifies the chunk snapshot restored the
 * record. A re-entry round then exits to the title screen (the integrated server saves the
 * world), re-opens the same save and verifies the record again. A face round then aims externally
 * at the reloaded furnace's south face and Alt-places a second furnace against it, verifying the
 * adjacent center on both sides, before the existing break verification runs against the reloaded
 * placement from a re-aim that the adjacent record cannot shadow.
 *
 * <p>In visual mode the scenario stops right after the placement synchronized; the paced visual
 * sequence then performs the break itself so the human round sees the furnace before and after.
 */
public final class BasicBlockPlacementClientScenario {
    public record Result(boolean passed, String failureReason) {}

    private static final BlockPos SUPPORT = new BlockPos(0, 200, 0);
    private static final double PLAYER_X = 0.5;
    private static final double PLAYER_Y = 201.0;
    private static final double PLAYER_Z = 3.5;
    // Oblique front-right view of the furnace front and the support-face junction, standing on
    // the stone platform built below; used only by the visual handoff after the sync completed.
    private static final double VISUAL_VIEW_X = 2.5;
    private static final double VISUAL_VIEW_Y = 201.0;
    private static final double VISUAL_VIEW_Z = 3.5;
    private static final Vec3 VISUAL_TARGET = new Vec3(
            SUPPORT.getX() + 0.5, SUPPORT.getY() + 1.5, SUPPORT.getZ() + 1.0);
    private static final int SETUP_TIMEOUT_TICKS = 200;
    private static final int CLIENT_SYNC_TIMEOUT_TICKS = 100;
    private static final int PROBE_TIMEOUT_TICKS = 100;
    private static final int NON_ALT_OBSERVE_TICKS = 10;
    private static final int ALT_TIMEOUT_TICKS = 200;
    private static final int BREAK_TIMEOUT_TICKS = 200;
    private static final int PROBE_INTERVAL_TICKS = 5;
    private static final int PERSIST_TIMEOUT_TICKS = 200;
    private static final int UNLOAD_TIMEOUT_TICKS = 200;
    private static final int UNLOAD_DWELL_TICKS = 40;
    private static final int RELOAD_TIMEOUT_TICKS = 200;
    private static final int REENTRY_TIMEOUT_TICKS = 400;
    private static final int RELOAD_FACE_TIMEOUT_TICKS = 200;
    private static final int RELOAD_AIM_TIMEOUT_TICKS = 100;
    // External aim at the reloaded furnace's SOUTH face center from the original standing pose.
    private static final Vec3 RELOAD_FACE_TARGET = new Vec3(
            SUPPORT.getX() + 0.5, SUPPORT.getY() + 1.5, SUPPORT.getZ() + 1.0);
    // Break re-aim: directly above the original furnace column, looking straight down.
    private static final double RELOAD_BREAK_X = SUPPORT.getX() + 0.5;
    private static final double RELOAD_BREAK_Y = SUPPORT.getY() + 3.0;
    private static final double RELOAD_BREAK_Z = SUPPORT.getZ() + 0.5;

    private enum Phase {
        SETUP,
        CLIENT_SYNC,
        BASELINE,
        NON_ALT,
        NON_ALT_OBSERVE,
        ALT_SEND,
        ALT_WAIT,
        NON_ALT_RIGHT,
        NON_ALT_RIGHT_OBSERVE,
        BREAK_SEND,
        BREAK_WAIT,
        PERSIST_PLACE,
        PERSIST_WAIT,
        PERSIST_AWAY,
        PERSIST_UNLOAD_WAIT,
        PERSIST_BACK,
        PERSIST_RELOAD_WAIT,
        REENTRY_EXIT,
        REENTRY_WAIT,
        RELOAD_FACE_AIM,
        RELOAD_FACE_SEND,
        RELOAD_FACE_WAIT,
        RELOAD_BREAK_AIM,
        COLLISION_WALK
    }

    private final boolean visualMode;
    private Phase phase = Phase.SETUP;
    private int ticksInPhase;
    private int baselineServer;
    private int baselineClient;
    private List<BlockPlacement> baselineRecords = List.of();
    private BlockPlacement placedRecord;
    private boolean setupDone;
    private boolean probeInFlight;
    private boolean serverHasRecord;
    private boolean serverBreakRemoved;
    private boolean persistDone;
    private boolean serverReloadRecord;
    private int unloadDwellTicks = -1;
    private boolean reentryStarted;
    private boolean serverChunkCheckInFlight;
    private boolean serverChunkUnloaded;
    private BlockPlacement reloadFaceRecord;
    private boolean serverHasReloadFace;
    private boolean collisionSetupDone;
    private int collisionWalkTicks;
    // Off-grid walk target: center (2.75, 201.5, 2.5), box x [2.25, 3.25] across cells 2 and 3.
    // The -x face at 2.25 is off the integer grid, so its voxels reach into the player's own
    // cell at flush contact — the geometry that used to trigger the suffocation push-away.
    private final BlockPlacement straddleRecord = new BlockPlacement(
            new PlacementPos(
                    (SUPPORT.getX() + 2) * PlacementPos.UNITS_PER_BLOCK + 12,
                    (SUPPORT.getY() + 1) * PlacementPos.UNITS_PER_BLOCK + 8,
                    (SUPPORT.getZ() + 2) * PlacementPos.UNITS_PER_BLOCK + 8),
            Blocks.STONE.defaultBlockState());
    private Result result;

    public BasicBlockPlacementClientScenario(boolean visualMode) {
        this.visualMode = visualMode;
    }

    public Result tick(Minecraft minecraft) {
        if (this.result != null) {
            return this.result;
        }
        this.ticksInPhase++;
        switch (this.phase) {
            case SETUP -> this.tickSetup(minecraft);
            case CLIENT_SYNC -> this.tickClientSync(minecraft);
            case BASELINE -> this.tickBaseline(minecraft);
            case NON_ALT -> this.tickNonAlt(minecraft);
            case NON_ALT_OBSERVE -> this.tickNonAltObserve(minecraft);
            case ALT_SEND -> this.tickAltSend(minecraft);
            case ALT_WAIT -> this.tickAltWait(minecraft);
            case NON_ALT_RIGHT -> this.tickNonAltRight(minecraft);
            case NON_ALT_RIGHT_OBSERVE -> this.tickNonAltRightObserve(minecraft);
            case BREAK_SEND -> this.tickBreakSend(minecraft);
            case BREAK_WAIT -> this.tickBreakWait(minecraft);
            case PERSIST_PLACE -> this.tickPersistPlace(minecraft);
            case PERSIST_WAIT -> this.tickPersistWait(minecraft);
            case PERSIST_AWAY -> this.tickPersistAway(minecraft);
            case PERSIST_UNLOAD_WAIT -> this.tickPersistUnloadWait(minecraft);
            case PERSIST_BACK -> this.tickPersistBack(minecraft);
            case PERSIST_RELOAD_WAIT -> this.tickPersistReloadWait(minecraft);
            case REENTRY_EXIT -> this.tickReentryExit(minecraft);
            case REENTRY_WAIT -> this.tickReentryWait(minecraft);
            case RELOAD_FACE_AIM -> this.tickReloadFaceAim(minecraft);
            case RELOAD_FACE_SEND -> this.tickReloadFaceSend(minecraft);
            case RELOAD_FACE_WAIT -> this.tickReloadFaceWait(minecraft);
            case RELOAD_BREAK_AIM -> this.tickReloadBreakAim(minecraft);
            case COLLISION_WALK -> this.tickCollisionWalk(minecraft);
        }
        return this.result;
    }

    private void tickSetup(Minecraft minecraft) {
        if (!this.setupDone) {
            if (this.ticksInPhase == 1) {
                this.submitSetup(minecraft);
            }
            if (this.ticksInPhase > SETUP_TIMEOUT_TICKS) {
                this.finish(false, "server_recorded: timed out preparing the server-side placement scene");
            }
        }
    }

    private void submitSetup(Minecraft minecraft) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "server_recorded: integrated server is unavailable");
            return;
        }
        CompletableFuture<Void> setup = server.submit(() -> {
            ServerLevel level = server.overworld();
            level.getChunkAt(SUPPORT);
            // The default spawn-chunk radius keeps the support chunk (0,0) server-loaded
            // forever; disable it so the reload round proves a real disk roundtrip.
            level.getGameRules().getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, server);
            level.setBlock(SUPPORT, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(SUPPORT.above(), Blocks.AIR.defaultBlockState(), 3);
            for (int x = 0; x <= 3; x++) {
                for (int z = 1; z <= 3; z++) {
                    level.setBlock(
                            new BlockPos(SUPPORT.getX() + x, SUPPORT.getY(), z),
                            Blocks.STONE.defaultBlockState(),
                            3);
                    level.setBlock(
                            new BlockPos(SUPPORT.getX() + x, SUPPORT.getY() + 1, z),
                            Blocks.AIR.defaultBlockState(),
                            3);
                }
            }
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            if (players.isEmpty()) {
                throw new IllegalStateException("no server player is connected");
            }
            ServerPlayer player = players.get(0);
            player.setGameMode(GameType.CREATIVE);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.FURNACE));
            double eyeY = PLAYER_Y + player.getEyeHeight();
            float pitch = (float) -Math.toDegrees(
                    Math.atan2(SUPPORT.getY() + 1.0 - eyeY, PLAYER_Z - (SUPPORT.getZ() + 0.5)));
            player.teleportTo(level, PLAYER_X, PLAYER_Y, PLAYER_Z, 180.0F, pitch);
            return null;
        });
        setup.whenComplete((ignored, error) -> minecraft.execute(() -> {
            if (this.result != null) {
                return;
            }
            if (error != null) {
                this.finish(false, "server_recorded: server setup failed: " + error);
                return;
            }
            this.setupDone = true;
            this.setPhase(Phase.CLIENT_SYNC);
        }));
    }

    private void tickClientSync(Minecraft minecraft) {
        if (this.clientSceneReady(minecraft)) {
            this.setPhase(Phase.BASELINE);
            return;
        }
        if (this.ticksInPhase > CLIENT_SYNC_TIMEOUT_TICKS) {
            this.finish(false, "client_synchronized: timed out waiting for the placement scene on the client");
        }
    }

    private boolean clientSceneReady(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            return false;
        }
        if (!minecraft.player.isCreative()) {
            return false;
        }
        if (minecraft.player.getItemInHand(InteractionHand.MAIN_HAND).getItem()
                != Blocks.FURNACE.asItem()) {
            return false;
        }
        if (Math.abs(minecraft.player.getX() - PLAYER_X) > 0.25
                || Math.abs(minecraft.player.getY() - PLAYER_Y) > 0.25
                || Math.abs(minecraft.player.getZ() - PLAYER_Z) > 0.25) {
            return false;
        }
        return minecraft.hitResult instanceof BlockHitResult hit
                && hit.getBlockPos().equals(SUPPORT)
                && hit.getDirection() == Direction.UP;
    }

    private void tickNonAlt(Minecraft minecraft) {
        if (placefreeClient.tryStartPlacement(minecraft, InteractionHand.MAIN_HAND, false)) {
            this.finish(false, "non_alt_preserved: a request was sent without Alt");
            return;
        }
        this.setPhase(Phase.NON_ALT_OBSERVE);
    }

    private void tickBaseline(Minecraft minecraft) {
        this.probeIfDue(minecraft, true);
        if (this.ticksInPhase > PROBE_TIMEOUT_TICKS) {
            this.finish(false, "server_recorded: timed out reading the placement baseline");
        }
    }

    private void tickNonAltObserve(Minecraft minecraft) {
        if (this.ticksInPhase <= NON_ALT_OBSERVE_TICKS) {
            return;
        }
        this.probeIfDue(minecraft, false);
        if (this.ticksInPhase > NON_ALT_OBSERVE_TICKS + PROBE_TIMEOUT_TICKS) {
            this.finish(false, "non_alt_preserved: timed out verifying that the non-Alt path stored nothing");
        }
    }

    private void tickAltSend(Minecraft minecraft) {
        if (!placefreeClient.tryStartPlacement(minecraft, InteractionHand.MAIN_HAND, true)) {
            this.finish(false, "server_recorded: the Alt placement request was not sent");
            return;
        }
        this.setPhase(Phase.ALT_WAIT);
    }

    private void tickAltWait(Minecraft minecraft) {
        this.probeIfDue(minecraft, true);
        if (this.ticksInPhase > ALT_TIMEOUT_TICKS) {
            String assertion = this.serverHasRecord ? "client_synchronized" : "server_recorded";
            this.finish(false, assertion + ": timed out waiting for the placement to synchronize");
        }
    }

    private void tickNonAltRight(Minecraft minecraft) {
        if (placefreeClient.tryStartPlacement(minecraft, InteractionHand.MAIN_HAND, false)) {
            this.finish(false, "non_alt_right_preserved: a placement request was sent without Alt after placement");
            return;
        }
        this.setPhase(Phase.NON_ALT_RIGHT_OBSERVE);
    }

    private void tickNonAltRightObserve(Minecraft minecraft) {
        if (this.ticksInPhase <= NON_ALT_OBSERVE_TICKS) {
            return;
        }
        this.probeIfDue(minecraft, false);
        if (this.ticksInPhase > NON_ALT_OBSERVE_TICKS + PROBE_TIMEOUT_TICKS) {
            this.finish(false, "non_alt_right_preserved: timed out verifying that the non-Alt right click stored nothing");
        }
    }

    private void tickBreakSend(Minecraft minecraft) {
        if (!PlacementClientAttack.tryStartBreaking(minecraft)) {
            this.finish(false, "break_removed: the break request was not sent");
            return;
        }
        this.setPhase(Phase.BREAK_WAIT);
    }

    private void tickBreakWait(Minecraft minecraft) {
        this.probeIfDue(minecraft, true);
        if (this.ticksInPhase > BREAK_TIMEOUT_TICKS) {
            String assertion = this.serverBreakRemoved ? "client_break_synchronized" : "break_removed";
            this.finish(false, assertion + ": timed out waiting for the break to synchronize");
        }
    }

    private void tickPersistPlace(Minecraft minecraft) {
        if (!placefreeClient.tryStartPlacement(minecraft, InteractionHand.MAIN_HAND, true)) {
            this.finish(false, "reload_record_persisted: the post-break placement request was not sent");
            return;
        }
        this.setPhase(Phase.PERSIST_WAIT);
    }

    private void tickPersistWait(Minecraft minecraft) {
        this.probeIfDue(minecraft, true);
        if (this.ticksInPhase > PERSIST_TIMEOUT_TICKS) {
            this.finish(false, "reload_record_persisted: timed out waiting for the re-placed record to synchronize");
        }
    }

    private void tickPersistAway(Minecraft minecraft) {
        if (this.ticksInPhase == 1) {
            this.submitPersistTeleport(minecraft, PLAYER_X + 512.0, Phase.PERSIST_UNLOAD_WAIT);
        }
        if (this.ticksInPhase > PERSIST_TIMEOUT_TICKS) {
            this.finish(false, "reload_record_persisted: timed out teleporting the player away from the chunk");
        }
    }

    private void tickPersistUnloadWait(Minecraft minecraft) {
        if (this.unloadDwellTicks < 0) {
            if (this.ticksInPhase == 1 || this.ticksInPhase % PROBE_INTERVAL_TICKS == 0) {
                this.requestServerChunkCheck(minecraft);
            }
            if (!this.clientChunkUnloaded(minecraft) || !this.serverChunkUnloaded) {
                if (this.ticksInPhase > UNLOAD_TIMEOUT_TICKS) {
                    this.finish(false, "reload_record_persisted: timed out waiting for the chunk to unload on both sides");
                }
                return;
            }
            this.unloadDwellTicks = 0;
        }
        this.unloadDwellTicks++;
        if (this.unloadDwellTicks >= UNLOAD_DWELL_TICKS) {
            this.setPhase(Phase.PERSIST_BACK);
        }
    }

    private void tickPersistBack(Minecraft minecraft) {
        if (this.ticksInPhase == 1) {
            this.submitPersistTeleport(minecraft, PLAYER_X, Phase.PERSIST_RELOAD_WAIT);
        }
        if (this.ticksInPhase > PERSIST_TIMEOUT_TICKS) {
            this.finish(false, "reload_record_persisted: timed out teleporting the player back to the chunk");
        }
    }

    private void tickPersistReloadWait(Minecraft minecraft) {
        this.probeIfDue(minecraft, true);
        if (this.ticksInPhase > RELOAD_TIMEOUT_TICKS) {
            String assertion = this.serverReloadRecord ? "reload_snapshot_synchronized" : "reload_record_persisted";
            this.finish(false, assertion + ": timed out waiting for the placement snapshot after the chunk reload");
        }
    }

    private void tickReentryExit(Minecraft minecraft) {
        if (this.reentryStarted) {
            // disconnect() runs nested client ticks; never start the exit twice.
            return;
        }
        this.reentryStarted = true;
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "reload_record_persisted: integrated server is unavailable before world re-entry");
            return;
        }
        String worldName = server.getWorldData().getLevelName();
        // Vanilla quit order (PauseScreen): the level disconnect sends the quit packet that
        // halts the integrated server; Minecraft.disconnect() then blocks until the world is
        // saved and the server fully shut down, releasing the session lock.
        minecraft.level.disconnect();
        minecraft.disconnect();
        minecraft.createWorldOpenFlows().openWorld(worldName, () ->
                this.finish(false, "reload_record_persisted: re-entering the saved world failed"));
        this.setPhase(Phase.REENTRY_WAIT);
    }

    private void tickReentryWait(Minecraft minecraft) {
        if (!this.clientSceneReady(minecraft)) {
            if (this.ticksInPhase > REENTRY_TIMEOUT_TICKS) {
                this.finish(false,
                        "reload_snapshot_synchronized: timed out waiting for the client scene after world re-entry");
            }
            return;
        }
        this.probeIfDue(minecraft, true);
        if (this.ticksInPhase > REENTRY_TIMEOUT_TICKS) {
            String assertion = this.serverReloadRecord ? "reload_snapshot_synchronized" : "reload_record_persisted";
            this.finish(false, assertion + ": timed out waiting for the placement snapshot after world re-entry");
        }
    }

    private void tickReloadFaceAim(Minecraft minecraft) {
        if (this.ticksInPhase == 1) {
            this.submitReloadFaceAim(minecraft);
        }
        if (this.ticksInPhase > RELOAD_AIM_TIMEOUT_TICKS) {
            this.finish(false, "reload_face_server_adjacent: timed out aiming at the reloaded placement face");
        }
    }

    private void submitReloadFaceAim(Minecraft minecraft) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "reload_face_server_adjacent: integrated server is unavailable");
            return;
        }
        CompletableFuture<Void> aim = server.submit(() -> {
            ServerLevel level = server.overworld();
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            if (players.isEmpty()) {
                throw new IllegalStateException("no server player is connected");
            }
            ServerPlayer player = players.get(0);
            double eyeY = PLAYER_Y + player.getEyeHeight();
            float pitch = (float) -Math.toDegrees(
                    Math.atan2(RELOAD_FACE_TARGET.y - eyeY, PLAYER_Z - RELOAD_FACE_TARGET.z));
            player.teleportTo(level, PLAYER_X, PLAYER_Y, PLAYER_Z, 180.0F, pitch);
            return null;
        });
        aim.whenComplete((ignored, error) -> minecraft.execute(() -> {
            if (this.result != null) {
                return;
            }
            if (error != null) {
                this.finish(false, "reload_face_server_adjacent: server face aim failed: " + error);
                return;
            }
            this.setPhase(Phase.RELOAD_FACE_SEND);
        }));
    }

    private void tickReloadFaceSend(Minecraft minecraft) {
        if (!placefreeClient.tryStartPlacement(minecraft, InteractionHand.MAIN_HAND, true)) {
            this.finish(false, "reload_face_server_adjacent: the face placement request was not sent");
            return;
        }
        this.setPhase(Phase.RELOAD_FACE_WAIT);
    }

    private void tickReloadFaceWait(Minecraft minecraft) {
        this.probeIfDue(minecraft, true);
        if (this.ticksInPhase > RELOAD_FACE_TIMEOUT_TICKS) {
            String assertion = this.serverHasReloadFace ? "reload_face_client_adjacent" : "reload_face_server_adjacent";
            this.finish(false, assertion + ": timed out waiting for the face placement to synchronize");
        }
    }

    private void evaluateReloadFace(Minecraft minecraft, ServerProbe probe) {
        List<BlockPlacement> client = this.clientSnapshot(minecraft);
        if (client == null) {
            return;
        }
        int serverDelta = probe.placements().size() - (this.baselineServer + 1);
        int clientDelta = client.size() - (this.baselineClient + 1);
        if (serverDelta > 1) {
            this.finish(false, "reload_face_server_adjacent: the server stored more than one new placement");
            return;
        }
        if (clientDelta > 1) {
            this.finish(false, "reload_face_client_adjacent: the client received more than one new placement");
            return;
        }
        if (serverDelta == 0) {
            return;
        }
        this.serverHasReloadFace = true;
        if (!probe.support().is(Blocks.STONE)) {
            this.finish(false, "reload_face_server_adjacent: the stone support changed during the face placement");
            return;
        }
        if (!probe.originalGrid().isAir()) {
            this.finish(false, "reload_face_server_adjacent: the vanilla grid cell changed during the face placement");
            return;
        }
        if (!probe.placements().contains(this.placedRecord)) {
            this.finish(false, "reload_face_server_adjacent: the reloaded placement record disappeared");
            return;
        }
        BlockPlacement serverRecord = probe.placements().get(probe.placements().size() - 1);
        // The face aim looks due north at the furnace's SOUTH face, so the adjacent center sits one
        // block along +Z (the SOUTH face normal) from the reloaded record.
        PlacementPos base = this.placedRecord.center();
        PlacementPos expectedCenter =
                new PlacementPos(base.x(), base.y(), base.z() + PlacementPos.UNITS_PER_BLOCK);
        if (!serverRecord.center().equals(expectedCenter)) {
            this.finish(false, "reload_face_server_adjacent: the new center " + serverRecord.center()
                    + " is not one block along the SOUTH face normal from " + base);
            return;
        }
        if (!serverRecord.state().is(Blocks.FURNACE)) {
            this.finish(false, "reload_face_server_adjacent: the face placement is not a furnace");
            return;
        }
        if (clientDelta == 1) {
            BlockPlacement clientRecord = client.get(client.size() - 1);
            if (!clientRecord.center().equals(serverRecord.center())) {
                this.finish(false, "reload_face_client_adjacent: client center " + clientRecord.center()
                        + " differs from server center " + serverRecord.center());
                return;
            }
            if (!clientRecord.state().equals(serverRecord.state())) {
                this.finish(false, "reload_face_client_adjacent: client state differs from the server state");
                return;
            }
            if (!client.contains(this.placedRecord)) {
                this.finish(false, "reload_face_client_adjacent: the reloaded placement record is missing on the client");
                return;
            }
            this.reloadFaceRecord = serverRecord;
            this.setPhase(Phase.RELOAD_BREAK_AIM);
        }
    }

    private void tickReloadBreakAim(Minecraft minecraft) {
        if (this.ticksInPhase == 1) {
            this.submitReloadBreakAim(minecraft);
        }
        if (this.clientReloadBreakAimReady(minecraft)) {
            this.setPhase(Phase.BREAK_SEND);
            return;
        }
        if (this.ticksInPhase > RELOAD_AIM_TIMEOUT_TICKS) {
            this.finish(false, "break_removed: timed out re-aiming above the reloaded placement");
        }
    }

    private void submitReloadBreakAim(Minecraft minecraft) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "break_removed: integrated server is unavailable before the break re-aim");
            return;
        }
        CompletableFuture<Void> aim = server.submit(() -> {
            ServerLevel level = server.overworld();
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            if (players.isEmpty()) {
                throw new IllegalStateException("no server player is connected");
            }
            // Straight down the original furnace column from above: the adjacent face record sits
            // one block south, out of this ray, so it cannot shadow the break aim.
            players.get(0).teleportTo(level, RELOAD_BREAK_X, RELOAD_BREAK_Y, RELOAD_BREAK_Z, 180.0F, 90.0F);
            return null;
        });
        aim.whenComplete((ignored, error) -> minecraft.execute(() -> {
            if (this.result != null) {
                return;
            }
            if (error != null) {
                this.finish(false, "break_removed: server break re-aim failed: " + error);
            }
        }));
    }

    private boolean clientReloadBreakAimReady(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            return false;
        }
        if (Math.abs(minecraft.player.getX() - RELOAD_BREAK_X) > 0.25
                || Math.abs(minecraft.player.getY() - RELOAD_BREAK_Y) > 0.25
                || Math.abs(minecraft.player.getZ() - RELOAD_BREAK_Z) > 0.25) {
            return false;
        }
        return minecraft.hitResult instanceof BlockHitResult hit
                && hit.getBlockPos().equals(SUPPORT)
                && hit.getDirection() == Direction.UP;
    }

    private void submitPersistTeleport(Minecraft minecraft, double targetX, Phase next) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "reload_record_persisted: integrated server is unavailable");
            return;
        }
        CompletableFuture<Void> teleport = server.submit(() -> {
            ServerLevel level = server.overworld();
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            if (players.isEmpty()) {
                throw new IllegalStateException("no server player is connected");
            }
            ServerPlayer player = players.get(0);
            double eyeY = PLAYER_Y + player.getEyeHeight();
            float pitch = (float) -Math.toDegrees(
                    Math.atan2(SUPPORT.getY() + 1.0 - eyeY, PLAYER_Z - (SUPPORT.getZ() + 0.5)));
            player.teleportTo(level, targetX, PLAYER_Y, PLAYER_Z, 180.0F, pitch);
            return null;
        });
        teleport.whenComplete((ignored, error) -> minecraft.execute(() -> {
            if (this.result != null) {
                return;
            }
            if (error != null) {
                this.finish(false, "reload_record_persisted: server teleport failed: " + error);
                return;
            }
            this.setPhase(next);
        }));
    }

    private boolean clientChunkUnloaded(Minecraft minecraft) {
        ClientLevel level = minecraft.level;
        if (level == null) {
            return false;
        }
        int chunkX = SectionPos.blockToSectionCoord(SUPPORT.getX());
        int chunkZ = SectionPos.blockToSectionCoord(SUPPORT.getZ());
        return level.getChunkSource().getChunk(chunkX, chunkZ, false) == null;
    }

    private void requestServerChunkCheck(Minecraft minecraft) {
        if (this.serverChunkCheckInFlight) {
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "reload_record_persisted: integrated server is unavailable");
            return;
        }
        this.serverChunkCheckInFlight = true;
        int chunkX = SectionPos.blockToSectionCoord(SUPPORT.getX());
        int chunkZ = SectionPos.blockToSectionCoord(SUPPORT.getZ());
        server.submit(() -> server.overworld().getChunkSource().getChunk(chunkX, chunkZ, false) == null)
                .whenComplete((unloaded, error) -> minecraft.execute(() -> {
                    this.serverChunkCheckInFlight = false;
                    if (this.result != null) {
                        return;
                    }
                    if (error != null) {
                        this.finish(false, "reload_record_persisted: server chunk unload check failed: " + error);
                        return;
                    }
                    this.serverChunkUnloaded = Boolean.TRUE.equals(unloaded);
                }));
    }

    private void probeIfDue(Minecraft minecraft, boolean includeFirstTick) {
        if ((includeFirstTick && this.ticksInPhase == 1)
                || this.ticksInPhase % PROBE_INTERVAL_TICKS == 0) {
            this.requestProbe(minecraft);
        }
    }

    private void requestProbe(Minecraft minecraft) {
        if (this.probeInFlight) {
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "server_recorded: integrated server is unavailable");
            return;
        }
        this.probeInFlight = true;
        server.submit(() -> this.readServer(server.overworld())).whenComplete((probe, error) ->
                minecraft.execute(() -> {
                    this.probeInFlight = false;
                    if (this.result != null) {
                        return;
                    }
                    if (error != null) {
                        this.finish(false, "server_recorded: server storage probe failed: " + error);
                        return;
                    }
                    this.handleProbe(minecraft, probe);
                }));
    }

    private ServerProbe readServer(ServerLevel level) {
        int chunkX = SectionPos.blockToSectionCoord(SUPPORT.getX());
        int chunkZ = SectionPos.blockToSectionCoord(SUPPORT.getZ());
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int furnaceDrops = 0;
        for (ItemEntity entity : level.getEntitiesOfClass(
                ItemEntity.class, new AABB(SUPPORT.above()).inflate(3.0))) {
            if (entity.getItem().is(Blocks.FURNACE.asItem())) {
                furnaceDrops += entity.getItem().getCount();
            }
        }
        return new ServerProbe(
                PlacementStorage.of(chunk).blockSnapshot(),
                level.getBlockState(SUPPORT.above()),
                level.getBlockState(SUPPORT),
                furnaceDrops);
    }

    private void handleProbe(Minecraft minecraft, ServerProbe probe) {
        switch (this.phase) {
            case BASELINE -> {
                List<BlockPlacement> client = this.clientSnapshot(minecraft);
                if (client == null) {
                    return;
                }
                this.baselineServer = probe.placements().size();
                this.baselineClient = client.size();
                this.baselineRecords = probe.placements();
                this.setPhase(Phase.NON_ALT);
            }
            case NON_ALT_OBSERVE -> {
                List<BlockPlacement> client = this.clientSnapshot(minecraft);
                if (client == null) {
                    return;
                }
                if (probe.placements().size() != this.baselineServer
                        || client.size() != this.baselineClient) {
                    this.finish(false, "non_alt_preserved: the non-Alt path stored a placement record");
                } else {
                    this.setPhase(Phase.ALT_SEND);
                }
            }
            case ALT_WAIT -> this.evaluateAlt(minecraft, probe);
            case NON_ALT_RIGHT_OBSERVE -> this.evaluateNonAltRight(minecraft, probe);
            case BREAK_WAIT -> this.evaluateBreak(minecraft, probe);
            case PERSIST_WAIT -> this.evaluatePersistWait(minecraft, probe);
            case PERSIST_RELOAD_WAIT -> this.evaluateReload(minecraft, probe);
            case REENTRY_WAIT -> this.evaluateReload(minecraft, probe);
            case RELOAD_FACE_WAIT -> this.evaluateReloadFace(minecraft, probe);
            default -> {
                // A late probe from an earlier phase is irrelevant.
            }
        }
    }

    private void evaluateAlt(Minecraft minecraft, ServerProbe probe) {
        List<BlockPlacement> client = this.clientSnapshot(minecraft);
        if (client == null) {
            return;
        }
        int serverDelta = probe.placements().size() - this.baselineServer;
        int clientDelta = client.size() - this.baselineClient;
        if (serverDelta > 1) {
            this.finish(false, "server_recorded: the server stored more than one new placement");
            return;
        }
        if (clientDelta > 1) {
            this.finish(false, "client_synchronized: the client received more than one new placement");
            return;
        }
        if (serverDelta == 0) {
            return;
        }
        this.serverHasRecord = true;
        BlockPlacement serverRecord = probe.placements().get(probe.placements().size() - 1);
        if (!probe.originalGrid().isAir()) {
            this.finish(false, "original_grid_unchanged: the vanilla placement cell is no longer air");
            return;
        }
        if (!probe.support().is(Blocks.STONE)) {
            this.finish(false, "original_grid_unchanged: the stone support changed");
            return;
        }
        BlockState expectedState = Blocks.FURNACE.defaultBlockState()
                .setValue(FurnaceBlock.FACING, Direction.SOUTH);
        if (!serverRecord.state().equals(expectedState)) {
            this.finish(false, "default_orientation: furnace state was " + serverRecord.state()
                    + ", expected " + expectedState);
            return;
        }
        if (clientDelta == 1) {
            BlockPlacement clientRecord = client.get(client.size() - 1);
            if (!clientRecord.center().equals(serverRecord.center())) {
                this.finish(false, "client_synchronized: client center " + clientRecord.center()
                        + " differs from server center " + serverRecord.center());
                return;
            }
            if (!clientRecord.state().equals(serverRecord.state())) {
                this.finish(false, "client_synchronized: client state differs from the server state");
                return;
            }
            this.placedRecord = serverRecord;
            if (this.visualMode) {
                // The visual sequence performs the break itself after the initial dwell.
                this.finish(true, null);
            } else {
                this.setPhase(Phase.NON_ALT_RIGHT);
            }
        }
    }

    private void evaluateNonAltRight(Minecraft minecraft, ServerProbe probe) {
        List<BlockPlacement> client = this.clientSnapshot(minecraft);
        if (client == null) {
            return;
        }
        if (!probe.placements().contains(this.placedRecord)
                || probe.placements().size() != this.baselineServer + 1) {
            this.finish(false, "non_alt_right_preserved: the non-Alt right click changed the server records");
            return;
        }
        if (!client.contains(this.placedRecord) || client.size() != this.baselineClient + 1) {
            this.finish(false, "non_alt_right_preserved: the non-Alt right click changed the client records");
            return;
        }
        if (probe.furnaceDrops() != 0) {
            this.finish(false, "non_alt_right_preserved: the non-Alt right click spawned a furnace drop");
            return;
        }
        this.setPhase(Phase.BREAK_SEND);
    }

    private void evaluateBreak(Minecraft minecraft, ServerProbe probe) {
        List<BlockPlacement> client = this.clientSnapshot(minecraft);
        if (client == null) {
            return;
        }
        this.serverBreakRemoved = !probe.placements().contains(this.placedRecord);
        if (!this.serverBreakRemoved || client.contains(this.placedRecord)) {
            return;
        }
        int extra = this.reloadFaceRecord != null ? 1 : 0;
        if (probe.placements().size() != this.baselineServer + extra) {
            this.finish(false, "break_removed: the break removed more than the pointed placement");
            return;
        }
        if (client.size() != this.baselineClient + extra) {
            this.finish(false, "client_break_synchronized: the client removed more than the pointed placement");
            return;
        }
        if (extra == 1 && !probe.placements().contains(this.reloadFaceRecord)) {
            this.finish(false, "break_removed: the adjacent face placement disappeared during the break");
            return;
        }
        if (extra == 1 && !client.contains(this.reloadFaceRecord)) {
            this.finish(false, "client_break_synchronized: the adjacent face placement is missing on the client");
            return;
        }
        if (!probe.placements().containsAll(this.baselineRecords)) {
            this.finish(false, "break_removed: a baseline placement record disappeared");
            return;
        }
        if (!probe.support().is(Blocks.STONE)) {
            this.finish(false, "support_unchanged: the stone support changed during the break");
            return;
        }
        if (!probe.originalGrid().isAir()) {
            this.finish(false, "original_grid_unchanged: the vanilla grid cell changed during the break");
            return;
        }
        if (probe.furnaceDrops() != 0) {
            this.finish(false, "creative_break_no_drop: expected no furnace drop in creative mode, got "
                    + probe.furnaceDrops());
            return;
        }
        if (this.persistDone) {
            this.setPhase(Phase.COLLISION_WALK);
        } else {
            this.setPhase(Phase.PERSIST_PLACE);
        }
    }

    private void evaluatePersistWait(Minecraft minecraft, ServerProbe probe) {
        List<BlockPlacement> client = this.clientSnapshot(minecraft);
        if (client == null) {
            return;
        }
        if (probe.placements().contains(this.placedRecord)
                && probe.placements().size() == this.baselineServer + 1
                && client.contains(this.placedRecord)
                && client.size() == this.baselineClient + 1) {
            this.setPhase(Phase.PERSIST_AWAY);
        }
    }

    private void evaluateReload(Minecraft minecraft, ServerProbe probe) {
        if (!probe.support().is(Blocks.STONE)) {
            this.finish(false, "reload_record_persisted: the stone support changed during the chunk reload");
            return;
        }
        if (probe.placements().contains(this.placedRecord)
                && probe.placements().size() == this.baselineServer + 1) {
            this.serverReloadRecord = true;
        }
        if (!this.serverReloadRecord) {
            return;
        }
        List<BlockPlacement> client = this.clientSnapshot(minecraft);
        if (client == null) {
            return;
        }
        if (client.contains(this.placedRecord) && client.size() == this.baselineClient + 1) {
            this.persistDone = true;
            if (this.phase == Phase.PERSIST_RELOAD_WAIT) {
                this.serverReloadRecord = false;
                this.setPhase(Phase.REENTRY_EXIT);
            } else {
                this.setPhase(Phase.RELOAD_FACE_AIM);
            }
        }
    }

    private List<BlockPlacement> clientSnapshot(Minecraft minecraft) {
        ClientLevel level = minecraft.level;
        if (level == null) {
            return null;
        }
        int chunkX = SectionPos.blockToSectionCoord(SUPPORT.getX());
        int chunkZ = SectionPos.blockToSectionCoord(SUPPORT.getZ());
        LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, false);
        if (chunk == null) {
            return null;
        }
        return PlacementStorage.of(chunk).blockSnapshot();
    }

    private void tickCollisionWalk(Minecraft minecraft) {
        if (this.ticksInPhase == 1) {
            this.submitCollisionWalkSetup(minecraft);
        }
        if (!this.collisionSetupDone) {
            if (this.ticksInPhase > PROBE_TIMEOUT_TICKS) {
                this.finish(false, "flush_walk_stays_solid: the server walk setup timed out");
            }
            return;
        }
        List<BlockPlacement> client = this.clientSnapshot(minecraft);
        if (client == null || !client.contains(this.straddleRecord)) {
            if (this.ticksInPhase > PROBE_TIMEOUT_TICKS) {
                this.finish(false, "flush_walk_stays_solid: the straddling placement never reached the client");
            }
            return;
        }
        if (this.collisionWalkTicks == 0) {
            // Start one block behind the face, on the placement's center z, at the standing height.
            minecraft.player.moveTo(
                    SUPPORT.getX() + 1.0, PLAYER_Y, this.straddleRecord.center().blockZ(), -90.0F, 0.0F);
            minecraft.player.setDeltaMovement(Vec3.ZERO);
            minecraft.options.keyUp.setDown(true);
        }
        this.collisionWalkTicks++;
        if (this.collisionWalkTicks >= 30) {
            minecraft.options.keyUp.setDown(false);
            double x = minecraft.player.getX();
            // Solid vanilla feel: the player clamps flush at the face (center minus the unit box's
            // 0.5 half extent) minus the 0.3 player half width, and stays there. A smaller x means
            // the suffocation push-away drifted the player back off the face (~0.05 within 30
            // ticks before the fix); a larger x means the advance was never blocked.
            double flushX = this.straddleRecord.center().blockX() - 0.5 - 0.3;
            if (x < flushX - 0.005 || x > flushX + 0.005) {
                this.finish(false, "flush_walk_stays_solid: expected the player held flush at x=" + flushX
                        + " against the placement face after 30 walk ticks, got x=" + x);
            } else {
                this.finish(true, null);
            }
        }
    }

    private void submitCollisionWalkSetup(Minecraft minecraft) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.finish(false, "flush_walk_stays_solid: integrated server is unavailable");
            return;
        }
        CompletableFuture<Void> setup = server.submit(() -> {
            ServerLevel level = server.overworld();
            PlacementPos center = this.straddleRecord.center();
            LevelChunk chunk = level.getChunkSource().getChunk(center.chunkPos().x, center.chunkPos().z, false);
            if (chunk == null) {
                throw new IllegalStateException("the walk chunk is not loaded");
            }
            PlacementStorage.of(chunk).add(this.straddleRecord);
            PacketDistributor.sendToPlayersTrackingChunk(level, center.chunkPos(),
                    new PlacementPlacedPayload(this.straddleRecord));
            return null;
        });
        setup.whenComplete((ignored, error) -> minecraft.execute(() -> {
            if (this.result != null) {
                return;
            }
            if (error != null) {
                this.finish(false, "flush_walk_stays_solid: server walk setup failed: " + error);
                return;
            }
            this.collisionSetupDone = true;
        }));
    }

    private void setPhase(Phase next) {
        this.phase = next;
        this.ticksInPhase = 0;
    }

    private void finish(boolean passed, String failureReason) {
        if (this.result == null) {
            this.result = new Result(passed, failureReason);
        }
    }

    private record ServerProbe(
            List<BlockPlacement> placements, BlockState originalGrid, BlockState support, int furnaceDrops) {}

    /**
     * Visual-mode presentation only: after the placement synchronized, aim the client view from
     * an oblique front position at the furnace front and the support-face junction. Neither the
     * record nor the world is touched; the paced dwell/turn/hold sequence starts from this view.
     */
    public static void aimVisualCamera(Minecraft minecraft) {
        if (minecraft.player == null) {
            return;
        }
        double eyeY = VISUAL_VIEW_Y + minecraft.player.getEyeHeight();
        double dx = VISUAL_TARGET.x - VISUAL_VIEW_X;
        double dy = VISUAL_TARGET.y - eyeY;
        double dz = VISUAL_TARGET.z - VISUAL_VIEW_Z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        minecraft.player.moveTo(VISUAL_VIEW_X, VISUAL_VIEW_Y, VISUAL_VIEW_Z, yaw, pitch);
        minecraft.player.setYHeadRot(yaw);
    }

    /** Visual hold gate: true while any furnace placement record still exists on the client. */
    public static boolean clientFurnacePresent(Minecraft minecraft) {
        ClientLevel level = minecraft.level;
        if (level == null) {
            return false;
        }
        int chunkX = SectionPos.blockToSectionCoord(SUPPORT.getX());
        int chunkZ = SectionPos.blockToSectionCoord(SUPPORT.getZ());
        LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, false);
        if (chunk == null) {
            return false;
        }
        for (BlockPlacement placement : PlacementStorage.of(chunk).blockSnapshot()) {
            if (placement.state().is(Blocks.FURNACE)) {
                return true;
            }
        }
        return false;
    }
}

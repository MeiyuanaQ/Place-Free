package com.youthxin.placefree.clienttest;

import com.mojang.logging.LogUtils;
import com.youthxin.placefree.placement.client.PlacementClientAttack;
import java.io.File;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * Real-client smoke: quick-plays the prepared save, records the world id and seed the client
 * actually loaded, then stops the client. Readiness is polled from the client tick because neither
 * the mod constructor nor the login event guarantees a joined level or a dismissed loading screen.
 *
 * <p>In visual mode the same readiness gate starts a paced sequence on client ticks: one dwell
 * showing the placed furnace, a real break request, the same dwell showing the break result, a
 * 90-degree right turn, the same dwell, a second 90-degree right turn, the same dwell, then a
 * completion marker that reports the final static hold. The placement scenario runs first in both
 * modes; a visual-mode scenario failure is carried into that final marker instead of aborting the
 * human round, and the window stays open until the user closes it.
 */
@Mod(value = PlacefreeClientSmoke.MODID, dist = Dist.CLIENT)
public final class PlacefreeClientSmoke {
    public static final String MODID = "placefree_clienttest";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String CLIENT_TEST_ID = "singleplayer_block_placement_synchronized";
    private static final String VISUAL_TEST_ID = "real_client_visual_sequence_completed";
    private static final String VISUAL_PHASE = "visual_hold";
    private static final List<String> VISUAL_ACTIONS =
            List.of("break_placement", "turn_right_1", "turn_right_2");
    // Entity.turn scales its first argument by 0.15, so 600 raw units turn 90 degrees.
    private static final double RIGHT_TURN_UNITS = 600.0;

    private String runId;
    private File resultFile;
    private String expectedWorld;
    private long expectedSeed;
    private String clientMode;
    private int dwellTicks;
    private int visualPhase = -1;
    private int remainingTicks;
    private LoadedWorld visualWorld;
    private volatile boolean loggedIn;
    private boolean finished;
    private ScenarioLifecycle<BasicBlockPlacementClientScenario> scenarioLifecycle;
    private String scenarioFailure;

    public PlacefreeClientSmoke() {
        String mode = System.getProperty("placefree.aiTest.clientMode");
        if (!"client".equals(mode) && !"visual".equals(mode)) {
            return;
        }
        this.clientMode = mode;
        this.runId = System.getProperty("placefree.aiTest.runId");
        this.resultFile = new File(System.getProperty("placefree.aiTest.resultFile"));
        this.expectedWorld = System.getProperty("placefree.aiTest.clientWorldId");
        this.expectedSeed = Long.parseLong(System.getProperty("placefree.aiTest.clientSeed"));
        if ("visual".equals(mode)) {
            this.dwellTicks = Math.max(
                    1, Integer.parseInt(System.getProperty("placefree.aiTest.visualDwellTicks")));
        }
        this.scenarioLifecycle = new ScenarioLifecycle<>(
                "visual".equals(mode) ? ScenarioLifecycle.Mode.VISUAL : ScenarioLifecycle.Mode.CLIENT,
                () -> new BasicBlockPlacementClientScenario("visual".equals(mode)),
                scenario -> {
                    try {
                        BasicBlockPlacementClientScenario.Result result =
                                scenario.tick(Minecraft.getInstance());
                        return result == null
                                ? null
                                : new ScenarioLifecycle.Outcome(result.passed(), result.failureReason());
                    } catch (RuntimeException e) {
                        return new ScenarioLifecycle.Outcome(
                                false, "client_synchronized: scenario failed: " + e);
                    }
                });
        NeoForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        this.loggedIn = true;
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        // Under WSLg the game window is usually not the focused window. GameRenderer.render
        // pauses the integrated server after 500ms of inactivity while pauseOnLostFocus is on,
        // and a paused server runs tickPaused() instead of its task queue, so server.submit
        // never executes and the scene stalls. Disable it on every tick, before any gate, so
        // loading and the final visual hold also keep the world running.
        minecraft.options.pauseOnLostFocus = false;
        if (!this.loggedIn || this.finished) {
            return;
        }
        if (minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
        }
        if (minecraft.level == null
                || minecraft.player == null
                || minecraft.screen != null
                || minecraft.getSingleplayerServer() == null) {
            return;
        }
        switch (this.scenarioLifecycle.tick()) {
            case RUNNING -> {
                return;
            }
            case CLIENT_ABORT -> this.handleFailure(
                    minecraft, this.testId(), this.scenarioLifecycle.outcome().failureReason());
            case CLIENT_COMPLETE -> {
                this.finished = true;
                this.completeClientSmoke(minecraft);
            }
            case VISUAL_CONTINUE -> {
                ScenarioLifecycle.Outcome outcome = this.scenarioLifecycle.outcome();
                if (!outcome.passed()) {
                    // Visual mode keeps the human round: carry the failure into the final
                    // marker instead of aborting the paced sequence before it starts.
                    this.scenarioFailure = outcome.failureReason();
                }
                this.tickVisual(minecraft);
            }
        }
    }

    private String testId() {
        return "visual".equals(this.clientMode) ? VISUAL_TEST_ID : CLIENT_TEST_ID;
    }

    private void handleFailure(Minecraft minecraft, String testId, String failureReason) {
        this.finished = true;
        try {
            LoadedWorld world = this.worldIdentity(minecraft.getSingleplayerServer());
            Map<String, Object> marker =
                    this.marker(world, testId, "behavior_failed", failureReason);
            AiTestJson.write(this.resultFile.toPath(), marker);
            LOGGER.info(
                    "AI_TEST_CLIENT_WORLD_LOADED run_id={} world={} seed={} status=behavior_failed",
                    this.runId, world.id(), world.seed());
        } catch (RuntimeException e) {
            LOGGER.error("Failed to record AI client smoke failure to {}", this.resultFile, e);
        } finally {
            minecraft.stop();
        }
    }

    private void completeClientSmoke(Minecraft minecraft) {
        try {
            LoadedWorld world = this.worldIdentity(minecraft.getSingleplayerServer());
            boolean passed = this.expectedWorld.equals(world.id()) && this.expectedSeed == world.seed();
            Map<String, Object> marker = this.marker(
                    world, CLIENT_TEST_ID, passed ? "passed" : "behavior_failed",
                    buildFailureReason(world, passed));
            // AiTestJson wraps IO failures in UncheckedIOException, so RuntimeException covers them.
            AiTestJson.write(this.resultFile.toPath(), marker);
            LOGGER.info("AI_TEST_CLIENT_WORLD_LOADED run_id={} world={} seed={} status={}",
                    this.runId, world.id(), world.seed(), passed ? "passed" : "behavior_failed");
        } catch (RuntimeException e) {
            LOGGER.error("Failed to record AI client smoke result to {}", this.resultFile, e);
        } finally {
            minecraft.stop();
        }
    }

    private void tickVisual(Minecraft minecraft) {
        if (this.visualPhase < 0) {
            this.startVisualSequence(minecraft);
            return;
        }
        if (--this.remainingTicks > 0) {
            return;
        }
        if (this.visualPhase < VISUAL_ACTIONS.size()) {
            String action = VISUAL_ACTIONS.get(this.visualPhase);
            if ("break_placement".equals(action)) {
                if (!PlacementClientAttack.tryStartBreaking(minecraft)) {
                    this.scenarioFailure =
                            "client_break_synchronized: the visual break request was not sent";
                }
            } else {
                minecraft.player.turn(RIGHT_TURN_UNITS, 0.0);
            }
            this.visualPhase++;
            this.remainingTicks = this.dwellTicks;
            return;
        }
        this.finished = true;
        this.holdVisualScene(minecraft);
    }

    private void startVisualSequence(Minecraft minecraft) {
        LoadedWorld world = this.worldIdentity(minecraft.getSingleplayerServer());
        if (!this.expectedWorld.equals(world.id()) || this.expectedSeed != world.seed()) {
            this.finished = true;
            try {
                Map<String, Object> marker = this.marker(
                        world, VISUAL_TEST_ID, "behavior_failed", buildFailureReason(world, false));
                AiTestJson.write(this.resultFile.toPath(), marker);
                LOGGER.info(
                        "AI_TEST_CLIENT_WORLD_LOADED run_id={} world={} seed={} status=behavior_failed",
                        this.runId, world.id(), world.seed());
            } catch (RuntimeException e) {
                LOGGER.error("Failed to record AI visual smoke result to {}", this.resultFile, e);
            } finally {
                minecraft.stop();
            }
            return;
        }
        // The placement synchronized (or its failure was recorded); present the furnace front
        // and the support-face junction from an oblique front view before the paced sequence.
        BasicBlockPlacementClientScenario.aimVisualCamera(minecraft);
        this.visualWorld = world;
        this.visualPhase = 0;
        this.remainingTicks = this.dwellTicks;
    }

    private void holdVisualScene(Minecraft minecraft) {
        if (this.scenarioFailure == null
                && BasicBlockPlacementClientScenario.clientFurnacePresent(minecraft)) {
            this.scenarioFailure =
                    "client_break_synchronized: the furnace placement is still present on the client";
        }
        boolean passed = this.scenarioFailure == null;
        String status = passed ? "passed" : "behavior_failed";
        try {
            Map<String, Object> marker = this.marker(
                    this.visualWorld, VISUAL_TEST_ID, status, this.scenarioFailure);
            marker.put("phase", VISUAL_PHASE);
            marker.put("dwell_ticks", this.dwellTicks);
            marker.put("actions", VISUAL_ACTIONS);
            AiTestJson.write(this.resultFile.toPath(), marker);
            LOGGER.info(
                    "AI_TEST_CLIENT_WORLD_LOADED run_id={} world={} seed={} status={}",
                    this.runId, this.visualWorld.id(), this.visualWorld.seed(), status);
            LOGGER.info(
                    "AI_TEST_VISUAL_HOLD_READY run_id={} dwell_ticks={} actions={}",
                    this.runId, this.dwellTicks, String.join(",", VISUAL_ACTIONS));
            // Intentionally no stop(): the final scene stays until the user closes the window.
        } catch (RuntimeException e) {
            LOGGER.error("Failed to record AI visual smoke result to {}", this.resultFile, e);
            minecraft.stop();
        }
    }

    private LoadedWorld worldIdentity(IntegratedServer server) {
        Path levelData = server.getWorldPath(LevelResource.LEVEL_DATA_FILE);
        return new LoadedWorld(
                levelData.getParent().getFileName().toString(),
                server.getWorldData().worldGenOptions().seed());
    }

    private Map<String, Object> marker(
            LoadedWorld world, String testId, String status, String failureReason) {
        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put("run_id", this.runId);
        marker.put("complete", true);
        marker.put("world_id", world.id());
        marker.put("seed", world.seed());
        marker.put("tests", Map.of(testId, status));
        marker.put("failure_reason", failureReason);
        return marker;
    }

    private String buildFailureReason(LoadedWorld world, boolean passed) {
        if (passed) {
            return null;
        }
        String worldFailure = this.expectedWorld.equals(world.id())
                ? null
                : "world does not match: expected " + this.expectedWorld + ", actual " + world.id();
        String seedFailure = this.expectedSeed == world.seed()
                ? null
                : "seed does not match: expected " + this.expectedSeed + ", actual " + world.seed();
        if (worldFailure != null && seedFailure != null) {
            return worldFailure + "; " + seedFailure;
        }
        return worldFailure != null ? worldFailure : seedFailure;
    }

    private record LoadedWorld(String id, long seed) {}
}

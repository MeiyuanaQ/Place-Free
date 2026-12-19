package com.youthxin.placefree.clienttest;

import com.mojang.logging.LogUtils;
import java.io.File;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import org.slf4j.Logger;

/**
 * Headless world bootstrap for the client smoke. It runs a dedicated server over the client's
 * saves directory, records the initialized world id and seed, then stops the server so the
 * later client run can quick-play that exact save.
 */
@Mod(PlacefreeClientTestHarness.MODID)
public final class PlacefreeClientTestHarness {
    public static final String MODID = "placefree_clienttest";
    private static final Logger LOGGER = LogUtils.getLogger();

    private String runId;
    private File resultFile;

    public PlacefreeClientTestHarness() {
        if (!"world-init".equals(System.getProperty("placefree.aiTest.clientMode"))) {
            return;
        }
        this.runId = System.getProperty("placefree.aiTest.runId");
        this.resultFile = new File(System.getProperty("placefree.aiTest.resultFile"));
        NeoForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        try {
            Path levelData = server.getWorldPath(LevelResource.LEVEL_DATA_FILE);
            String worldId = levelData.getParent().getFileName().toString();
            long seed = server.getWorldData().worldGenOptions().seed();
            Map<String, Object> marker = new LinkedHashMap<>();
            marker.put("run_id", this.runId);
            marker.put("complete", true);
            marker.put("world_id", worldId);
            marker.put("seed", seed);
            // AiTestJson wraps IO failures in UncheckedIOException, so RuntimeException covers them.
            AiTestJson.write(this.resultFile.toPath(), marker);
            LOGGER.info("AI_TEST_WORLD_INITIALIZED run_id={} world={} seed={}", this.runId, worldId, seed);
        } catch (RuntimeException e) {
            // The controller treats a missing marker as failure; never take the server thread down with it.
            LOGGER.error("Failed to write AI world-init marker to {}", this.resultFile, e);
        } finally {
            // halt(false) ends the server loop; runServer's own teardown then calls stopServer().
            // stopServer() alone does not clear the running flag and would leave the loop ticking.
            server.halt(false);
        }
    }
}

package com.youthxin.placefree.gametest;

import com.mojang.logging.LogUtils;
import java.io.File;
import javax.xml.parsers.ParserConfigurationException;
import net.minecraft.gametest.framework.GlobalTestReporter;
import net.neoforged.fml.common.Mod;
import org.slf4j.Logger;

/**
 * Test-only mod: routes the vanilla GameTest reporter into the run directory handed over by
 * scripts/ai_test.py. Server exit stays owned by GameTestServer, except for the
 * {@code exit-conflict} fault injection, which quits inside RunCompletionTestReporter after
 * both result artifacts are written.
 */
@Mod(PlacefreeGameTestHarness.MODID)
public final class PlacefreeGameTestHarness {
    public static final String MODID = "placefree_gametest";
    private static final Logger LOGGER = LogUtils.getLogger();

    public PlacefreeGameTestHarness() {
        String runId = System.getProperty("placefree.aiTest.runId");
        File resultFile = new File(System.getProperty("placefree.aiTest.resultFile"));
        String injection = System.getProperty("placefree.aiTest.inject", "");
        if (injection.equals("abnormal-exit")) {
            throw new RuntimeException("Injected abnormal GameTest exit");
        }
        if (injection.equals("timeout")) {
            // Deliberately never writes gametest.xml or completion.json; the controller
            // must classify the hang as an infrastructure timeout and clean up this tree.
            LOGGER.info("Injected GameTest timeout; sleeping until controller cleanup");
            try {
                Thread.sleep(Long.MAX_VALUE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Injected GameTest timeout was interrupted", e);
            }
        }
        try {
            GlobalTestReporter.replaceWith(new RunCompletionTestReporter(runId, resultFile, injection));
        } catch (ParserConfigurationException e) {
            throw new RuntimeException(
                    "Failed to initialize GameTest XML reporter for run " + runId + " at " + resultFile.getAbsolutePath(), e);
        }
        LOGGER.info("placefree AI test harness: runId={} resultFile={} inject={}", runId, resultFile.getAbsolutePath(), injection);
    }
}

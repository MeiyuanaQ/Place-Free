package com.youthxin.placefree.gametest;

import com.google.gson.GsonBuilder;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.parsers.ParserConfigurationException;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.JUnitLikeTestReporter;
import net.minecraft.gametest.framework.TestReporter;

/**
 * Test-only reporter: delegates the JUnit-like XML to {@link JUnitLikeTestReporter}, then writes
 * a completion.json marker next to it once the XML is fully written. scripts/ai_test.py requires
 * both artifacts plus a clean process exit before reporting an overall pass.
 *
 * <p>Only the {@code exit-conflict} fault injection actively quits the JVM here, after both
 * artifacts are complete, producing a real full-pass report with a non-zero process exit.
 */
public final class RunCompletionTestReporter implements TestReporter {
    private final String runId;
    private final File resultFile;
    private final String injection;
    private final JUnitLikeTestReporter delegate;
    private final Map<String, String> results = new LinkedHashMap<>();

    public RunCompletionTestReporter(String runId, File resultFile, String injection) throws ParserConfigurationException {
        this.runId = runId;
        this.resultFile = resultFile;
        this.injection = injection;
        this.delegate = new JUnitLikeTestReporter(resultFile);
    }

    @Override
    public void onTestFailed(GameTestInfo testInfo) {
        this.delegate.onTestFailed(testInfo);
        this.results.put(testInfo.getTestName(), testInfo.isRequired() ? "behavior_failed" : "not_executed");
    }

    @Override
    public void onTestSuccess(GameTestInfo testInfo) {
        this.delegate.onTestSuccess(testInfo);
        this.results.put(testInfo.getTestName(), "passed");
    }

    @Override
    public void finish() {
        this.delegate.finish();
        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put("run_id", this.runId);
        marker.put("complete", true);
        marker.put("tests", this.results);
        Path markerPath = this.resultFile.toPath().getParent().resolve("completion.json");
        try {
            String json = new GsonBuilder().setPrettyPrinting().create().toJson(marker) + "\n";
            Files.writeString(markerPath, json, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write GameTest completion marker " + markerPath, e);
        }
        if (this.injection.equals("exit-conflict")) {
            System.exit(23);
        }
    }
}

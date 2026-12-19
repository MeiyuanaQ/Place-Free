package com.youthxin.placefree.clienttest;

import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Single writer for harness markers, so every run mode emits the same JSON shape and indentation.
 */
final class AiTestJson {
    private AiTestJson() {
    }

    static void write(Path path, Map<String, Object> values) {
        String json = new GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(values) + "\n";
        try {
            Files.writeString(path, json, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write AI test marker " + path, e);
        }
    }
}

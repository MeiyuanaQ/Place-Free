package com.youthxin.placefree.clienttest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AiTestJsonTest {
    @TempDir
    Path tempDir;

    @Test
    void passedClientMarkerRetainsNullFailureReasonAndRequiredFields() throws IOException {
        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put("run_id", "client-世界");
        marker.put("complete", true);
        marker.put("world_id", "smoke-world");
        marker.put("seed", "0");
        marker.put("status", "passed");
        marker.put("tests", 0);
        marker.put("failure_reason", null);

        JsonObject document = writeAndRead(marker);

        assertEquals(
                Set.of("run_id", "complete", "world_id", "seed", "status", "tests", "failure_reason"),
                document.keySet());
        assertEquals("client-世界", document.get("run_id").getAsString());
        assertTrue(document.get("failure_reason").isJsonNull());
    }

    @Test
    void worldInitMarkerRetainsRequiredFields() throws IOException {
        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put("run_id", "world-init");
        marker.put("complete", true);
        marker.put("world_id", "smoke-world");
        marker.put("seed", "0");

        JsonObject document = writeAndRead(marker);

        assertEquals(Set.of("run_id", "complete", "world_id", "seed"), document.keySet());
        assertTrue(document.get("complete").getAsBoolean());
    }

    private JsonObject writeAndRead(Map<String, Object> marker) throws IOException {
        Path path = tempDir.resolve("nested/completion.json");
        Files.createDirectories(path.getParent());
        AiTestJson.write(path, marker);
        String json = Files.readString(path, StandardCharsets.UTF_8);
        assertTrue(json.endsWith("\n"));
        return JsonParser.parseString(json).getAsJsonObject();
    }
}

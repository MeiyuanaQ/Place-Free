package com.youthxin.fishinglinefix;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.Unique;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MixinPackageTest {
    @Test
    void keepsModEntryPointOutsideMixinPackage() {
        String mixinPackage = mixinConfig().get("package").getAsString();
        String entryPoint = Fishinglinefix.class.getName();

        assertFalse(entryPoint.equals(mixinPackage) || entryPoint.startsWith(mixinPackage + "."),
                () -> "Mod entry point " + entryPoint + " must be outside Mixin package " + mixinPackage);
    }

    @Test
    void resolvesEveryConfiguredMixinClass() {
        JsonObject config = mixinConfig();
        String mixinPackage = config.get("package").getAsString();
        ClassLoader classLoader = Fishinglinefix.class.getClassLoader();

        for (String group : List.of("mixins", "client", "server")) {
            if (!config.has(group)) {
                continue;
            }
            for (JsonElement mixin : config.getAsJsonArray(group)) {
                String className = mixinPackage + "." + mixin.getAsString();
                assertDoesNotThrow(() -> Class.forName(className, false, classLoader), className);
            }
        }
    }

    @Test
    void keepsUniqueStaticMethodsPrivate() throws ClassNotFoundException {
        JsonObject config = mixinConfig();
        String mixinPackage = config.get("package").getAsString();
        ClassLoader classLoader = Fishinglinefix.class.getClassLoader();

        for (String group : List.of("mixins", "client", "server")) {
            if (!config.has(group)) {
                continue;
            }
            for (JsonElement mixin : config.getAsJsonArray(group)) {
                String className = mixinPackage + "." + mixin.getAsString();
                Class<?> mixinClass = Class.forName(className, false, classLoader);
                for (Method method : mixinClass.getDeclaredMethods()) {
                    if (method.isAnnotationPresent(Unique.class) && Modifier.isStatic(method.getModifiers())) {
                        assertTrue(Modifier.isPrivate(method.getModifiers()),
                                () -> "Mixin APPLY rejects non-private static method " + className + "." + method.getName());
                    }
                }
            }
        }
    }

    private static JsonObject mixinConfig() {
        InputStream resource = Fishinglinefix.class.getClassLoader().getResourceAsStream("fishinglinefix.mixins.json");
        assertNotNull(resource, "fishinglinefix.mixins.json must be on the runtime classpath");
        try (InputStream input = resource;
                InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}

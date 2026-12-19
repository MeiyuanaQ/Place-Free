package com.youthxin.placefree.testsupport;

import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;

/**
 * The single plain-JVM bootstrap for NeoForge unit tests. NeoForge's FeatureFlagLoader needs a
 * LoadingModList before any Item.Properties or BlockBehaviour static init, so an empty one stands
 * in for the mod loader; Bootstrap then registers and freezes the vanilla registries so
 * Items/Blocks resolve headlessly. Call from {@code @BeforeAll}; wire tests additionally mark the
 * item registry synced afterwards. scripts/check_text.py rejects direct Bootstrap.bootStrap()
 * calls anywhere else in the test tree, so a new test cannot skip this initialization.
 */
public final class NeoForgeTestBootstrap {
    private NeoForgeTestBootstrap() {}

    /** Stands up the vanilla registries for headless tests; every test class may call it. */
    public static void bootstrap() {
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }
}

package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlacementPreviewEnvironmentCacheTest {
    private static final SectionPos SECTION = SectionPos.of(1, 2, 3);

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @BeforeEach
    void clearCacheBefore() {
        PlacementPreviewEnvironmentCache.clearCache();
    }

    @AfterEach
    void clearCacheAfter() {
        PlacementPreviewEnvironmentCache.clearCache();
    }

    @Test
    void equalPlacementsAndOcclusionShareAnIndex() {
        Object level = new Object();
        List<Placement> placements = new ArrayList<>();
        placements.add(placement(0));
        List<Set<Direction>> occlusion = new ArrayList<>();
        occlusion.add(EnumSet.of(Direction.UP));
        PlacementPreviewEnvironmentCache.Key key =
                new PlacementPreviewEnvironmentCache.Key(SECTION, placements, occlusion);
        PlacementCoplanarCulling.Index index = new PlacementCoplanarCulling.Index();
        PlacementPreviewEnvironmentCache.cache(level, key, index);

        placements.clear();
        occlusion.clear();
        occlusion.add(EnumSet.of(Direction.DOWN));
        PlacementPreviewEnvironmentCache.Key equalKey =
                new PlacementPreviewEnvironmentCache.Key(
                        SECTION, List.of(placement(0)), List.of(Set.of(Direction.UP)));
        assertSame(index, PlacementPreviewEnvironmentCache.cached(level, equalKey));
        assertNull(PlacementPreviewEnvironmentCache.cached(level,
                new PlacementPreviewEnvironmentCache.Key(
                        SectionPos.of(4, 2, 3), List.of(placement(0)), List.of(Set.of(Direction.UP)))));
    }

    @Test
    void placementOrOcclusionChangesMissTheCache() {
        Object level = new Object();
        PlacementPreviewEnvironmentCache.Key original = key(placement(0), Direction.UP);
        PlacementCoplanarCulling.Index index = new PlacementCoplanarCulling.Index();
        PlacementPreviewEnvironmentCache.cache(level, original, index);

        assertSame(index, PlacementPreviewEnvironmentCache.cached(level, original));
        assertNull(PlacementPreviewEnvironmentCache.cached(level, key(placement(64), Direction.UP)));
        assertNull(PlacementPreviewEnvironmentCache.cached(level, key(placement(0), Direction.DOWN)));
    }

    @Test
    void changingLevelsClearsEntries() {
        Object firstLevel = new Object();
        Object secondLevel = new Object();
        PlacementPreviewEnvironmentCache.Key key = key(placement(0), Direction.UP);
        PlacementCoplanarCulling.Index index = new PlacementCoplanarCulling.Index();
        PlacementPreviewEnvironmentCache.cache(firstLevel, key, index);

        assertNull(PlacementPreviewEnvironmentCache.cached(secondLevel, key));
        assertEquals(0, PlacementPreviewEnvironmentCache.cacheSize());
        assertNull(PlacementPreviewEnvironmentCache.cached(firstLevel, key));
    }

    @Test
    void cacheIsBoundedAndEvictsLeastRecentlyUsed() {
        Object level = new Object();
        int limit = PlacementPreviewEnvironmentCache.cacheLimit();
        List<PlacementPreviewEnvironmentCache.Key> keys = new ArrayList<>();
        for (int i = 0; i <= limit; i++) {
            keys.add(new PlacementPreviewEnvironmentCache.Key(
                    SectionPos.of(i, 0, 0), List.of(), List.of()));
        }
        for (int i = 0; i < limit; i++) {
            PlacementPreviewEnvironmentCache.cache(
                    level, keys.get(i), new PlacementCoplanarCulling.Index());
        }
        PlacementCoplanarCulling.Index first = PlacementPreviewEnvironmentCache.cached(level, keys.get(0));
        PlacementCoplanarCulling.Index latest = new PlacementCoplanarCulling.Index();
        PlacementPreviewEnvironmentCache.cache(level, keys.get(limit), latest);

        assertEquals(limit, PlacementPreviewEnvironmentCache.cacheSize());
        assertNull(PlacementPreviewEnvironmentCache.cached(level, keys.get(1)));
        assertSame(first, PlacementPreviewEnvironmentCache.cached(level, keys.get(0)));
        assertSame(latest, PlacementPreviewEnvironmentCache.cached(level, keys.get(limit)));
    }

    private static PlacementPreviewEnvironmentCache.Key key(Placement placement, Direction occluded) {
        return new PlacementPreviewEnvironmentCache.Key(
                SECTION, List.of(placement), List.of(Set.of(occluded)));
    }

    private static ItemPlacement placement(int x) {
        return new ItemPlacement(new PlacementPos(x, 0, 0), new ItemStack(Items.DIAMOND_SWORD));
    }
}

package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.Placement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;

/** Client-thread cache of immutable environment winners used by direct block previews. */
final class PlacementPreviewEnvironmentCache {
    private static final int CACHE_LIMIT = 64;
    private static final Map<Key, PlacementCoplanarCulling.Index> CACHE =
            new LinkedHashMap<>(64, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<Key, PlacementCoplanarCulling.Index> eldest) {
                    return size() > CACHE_LIMIT;
                }
            };
    private static @Nullable Object trackedLevel;

    private PlacementPreviewEnvironmentCache() {
    }

    @Nullable
    static PlacementCoplanarCulling.Index cached(Object level, Key key) {
        synchronized (CACHE) {
            track(level);
            return CACHE.get(key);
        }
    }

    static void cache(Object level, Key key, PlacementCoplanarCulling.Index index) {
        synchronized (CACHE) {
            track(level);
            CACHE.put(key, index);
        }
    }

    static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
            trackedLevel = null;
        }
    }

    static int cacheSize() {
        synchronized (CACHE) {
            return CACHE.size();
        }
    }

    static int cacheLimit() {
        return CACHE_LIMIT;
    }

    private static void track(Object level) {
        if (trackedLevel != level) {
            CACHE.clear();
            trackedLevel = level;
        }
    }

    record Key(
            SectionPos section,
            List<Placement> placements,
            List<Set<Direction>> occluded) {
        Key {
            placements = List.copyOf(placements);
            occluded = occluded.stream().map(Set::copyOf).toList();
        }
    }
}

package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.AABB;

/** Shared render bounds and cache invalidation for placement-owning chunk sections. */
public final class PlacementSectionRenderBounds {
    private static final Map<Long, AABB> EXPANDED_BOUNDS = new ConcurrentHashMap<>();

    @Nullable
    private static volatile Object currentLevel;

    private PlacementSectionRenderBounds() {
    }

    /**
     * Returns the caller's box when no placement extends it. The main thread owns cache writes and
     * clears the cache when the level identity changes. Workers may read a hit for their current
     * level, but a miss is computed directly and is never published.
     */
    public static AABB view(
            @Nullable Object level,
            long sectionKey,
            AABB sectionBounds,
            @Nullable PlacementStorage storage,
            boolean mainThread) {
        if (mainThread && currentLevel != level) {
            EXPANDED_BOUNDS.clear();
            currentLevel = level;
        }
        if (level == null) {
            return sectionBounds;
        }
        if (!mainThread && currentLevel != level) {
            return expand(sectionBounds, SectionPos.of(sectionKey), storage);
        }
        AABB cached = EXPANDED_BOUNDS.get(sectionKey);
        if (cached != null) {
            return cached;
        }
        AABB expanded = expand(sectionBounds, SectionPos.of(sectionKey), storage);
        if (mainThread && expanded != sectionBounds) {
            EXPANDED_BOUNDS.put(sectionKey, expanded);
        }
        return expanded;
    }

    /** Invalidates one section only when the caller still belongs to the cached level. */
    public static void invalidate(@Nullable Object level, long sectionKey) {
        if (level != null && currentLevel == level) {
            EXPANDED_BOUNDS.remove(sectionKey);
        }
    }

    /**
     * Invalidates every section owned by either layer and returns that union for renderer dirtying.
     * The union is returned even when the level identity no longer owns the shared cache.
     */
    public static Set<SectionPos> invalidateLayer(
            @Nullable Object level,
            @Nullable PlacementStorage previous,
            PlacementStorage replacement) {
        Set<SectionPos> sections = new HashSet<>();
        if (previous != null) {
            previous.forEach(placement -> sections.add(placement.center().sectionPos()));
        }
        replacement.forEach(placement -> sections.add(placement.center().sectionPos()));
        if (level != null && currentLevel == level) {
            for (SectionPos section : sections) {
                EXPANDED_BOUNDS.remove(section.asLong());
            }
        }
        return sections;
    }

    private static AABB expand(
            AABB sectionBounds, SectionPos section, @Nullable PlacementStorage storage) {
        if (storage == null) {
            return sectionBounds;
        }
        double minX = sectionBounds.minX;
        double minY = sectionBounds.minY;
        double minZ = sectionBounds.minZ;
        double maxX = sectionBounds.maxX;
        double maxY = sectionBounds.maxY;
        double maxZ = sectionBounds.maxZ;
        boolean expanded = false;
        for (Placement placement : storage.placements()) {
            if (!placement.center().sectionPos().equals(section)) {
                continue;
            }
            AABB bounds = PlacementShape.of(placement).bounds();
            if (bounds.minX < minX) {
                minX = bounds.minX;
                expanded = true;
            }
            if (bounds.minY < minY) {
                minY = bounds.minY;
                expanded = true;
            }
            if (bounds.minZ < minZ) {
                minZ = bounds.minZ;
                expanded = true;
            }
            if (bounds.maxX > maxX) {
                maxX = bounds.maxX;
                expanded = true;
            }
            if (bounds.maxY > maxY) {
                maxY = bounds.maxY;
                expanded = true;
            }
            if (bounds.maxZ > maxZ) {
                maxZ = bounds.maxZ;
                expanded = true;
            }
        }
        return expanded ? new AABB(minX, minY, minZ, maxX, maxY, maxZ) : sectionBounds;
    }
}

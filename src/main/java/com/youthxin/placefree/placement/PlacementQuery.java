package com.youthxin.placefree.placement;

import java.util.function.Consumer;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;

/**
 * Region lookup over the placement layers of already-loaded chunks. The region is widened by the
 * largest placement's bounding radius, so a placement whose center sits in a neighbouring chunk
 * still reaches into it. Shared by the placement ray and the vanilla collision/clip hooks
 * ({@link #forEach}, real placements only) and by the off-field outline pick
 * ({@link #forEachOutline}); both walk the same chunks through {@link #forEachStorage}.
 */
public final class PlacementQuery {
    private PlacementQuery() {
    }

    public static void forEach(Level level, AABB region, Consumer<Placement> action) {
        forEachStorage(level, region, storage -> storage.forEach(action));
    }

    /** The outline partition of the same region. */
    public static void forEachOutline(Level level, AABB region, Consumer<PlacementOutline> action) {
        forEachStorage(level, region, storage -> storage.outlines().forEach(action));
    }

    /**
     * The outlines that draw in the region: a real placement at the same center hides its outline
     * (spec §4). Picking keeps the unfiltered {@link #forEachOutline} view.
     */
    public static void forEachRenderableOutline(Level level, AABB region, Consumer<PlacementOutline> action) {
        forEachStorage(level, region, storage -> storage.forEachRenderableOutline(action));
    }

    /** The shared chunk walk over the region's loaded chunks with a placement layer. */
    private static void forEachStorage(Level level, AABB region, Consumer<PlacementStorage> action) {
        AABB search = region.inflate(PlacementShape.MAX_BOUND_RADIUS);
        int minChunkX = SectionPos.blockToSectionCoord(Mth.floor(search.minX));
        int maxChunkX = SectionPos.blockToSectionCoord(Mth.floor(search.maxX));
        int minChunkZ = SectionPos.blockToSectionCoord(Mth.floor(search.minZ));
        int maxChunkZ = SectionPos.blockToSectionCoord(Mth.floor(search.maxZ));
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                if (!level.hasChunk(chunkX, chunkZ)) {
                    continue;
                }
                LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, false);
                if (chunk == null) {
                    continue;
                }
                PlacementStorage.existing(chunk).ifPresent(action);
            }
        }
    }
}

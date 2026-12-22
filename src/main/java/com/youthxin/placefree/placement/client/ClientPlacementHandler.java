package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementBrokenPayload;
import com.youthxin.placefree.placement.PlacementPlacedPayload;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransformRejectedPayload;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Client-side S2C sink. Runs on the client thread; every applied payload marks the affected
 * sections dirty so the renderer rebuilds them. A full-layer attachment snapshot replaces the
 * whole placement layer, restoring free-placed blocks and items after a chunk reload.
 */
public final class ClientPlacementHandler {
    private ClientPlacementHandler() {
    }

    public static void receive(PlacementTransformRejectedPayload payload) {
        PlacementSelection.onTransformRejected(payload.original());
    }

    public static void receive(PlacementPlacedPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        Placement placement = payload.placement();
        PlacementPos center = placement.center();
        LevelChunk chunk = loadedChunk(minecraft, center);
        if (chunk == null) {
            return;
        }
        // Single-record sync: an existing record at this center updates in place; only a new
        // center appends, so repeated interactions never stack duplicates.
        PlacementStorage.of(chunk).addOrReplace(placement);
        markDirty(minecraft, center);
    }

    public static void receive(PlacementBrokenPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        PlacementPos center = payload.placement().center();
        LevelChunk chunk = loadedChunk(minecraft, center);
        if (chunk == null) {
            return;
        }
        if (PlacementStorage.existing(chunk)
                .map(storage -> storage.remove(payload.placement()))
                .orElse(false)) {
            markDirty(minecraft, center);
        }
    }

    /**
     * Full-layer attachment snapshot ({@code PlacementSyncHandler.read}): dirty the union of the
     * previous and new layers' sections — a section that lost its last placement must rebuild
     * too (ADR-0001).
     */
    public static void receiveSnapshot(@Nullable PlacementStorage previous, PlacementStorage replacement) {
        Minecraft minecraft = Minecraft.getInstance();
        Set<SectionPos> dirtySections = PlacementSectionRenderBounds.invalidateLayer(
                minecraft.level, previous, replacement);
        for (SectionPos section : dirtySections) {
            minecraft.levelRenderer.setSectionDirty(section.x(), section.y(), section.z());
        }
    }

    private static LevelChunk loadedChunk(Minecraft minecraft, PlacementPos center) {
        return loadedChunk(minecraft, center.chunkPos());
    }

    private static LevelChunk loadedChunk(Minecraft minecraft, ChunkPos chunkPos) {
        ClientLevel level = minecraft.level;
        if (level == null) {
            return null;
        }
        return level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
    }

    static void markDirty(Minecraft minecraft, PlacementPos center) {
        SectionPos section = center.sectionPos();
        PlacementSectionRenderBounds.invalidate(minecraft.level, section.asLong());
        minecraft.levelRenderer.setSectionDirty(section.x(), section.y(), section.z());
    }
}

package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.PlacementStorage;
import java.util.Optional;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.tree.RemovableMultiForest;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;

/** Admission decisions for placement geometry owned by an otherwise empty Sodium section. */
public final class SodiumSectionAdmission {
    private SodiumSectionAdmission() {
    }

    /** Keeps Sodium's native air test unless this section owns placement geometry. */
    public static boolean shouldBuild(boolean hasOnlyAir, boolean hasPlacements) {
        return !hasOnlyAir || hasPlacements;
    }

    /** Looks up only loaded chunks and existing attachments; outlines do not trigger chunk baking. */
    public static boolean hasPlacements(Level level, int sectionX, int sectionY, int sectionZ) {
        LevelChunk chunk = level.getChunkSource().getChunk(sectionX, sectionZ, false);
        if (chunk == null) {
            return false;
        }
        Optional<PlacementStorage> storage = PlacementStorage.existing(chunk);
        return storage.isPresent()
                && storage.get().hasPlacementsInSection(sectionX, sectionY, sectionZ);
    }

    /** Restores task discovery; Sodium still owns pending-update priority and build submission. */
    public static void admitForRebuild(
            RemovableMultiForest renderableSectionTree, RenderSection section, boolean hasPlacements) {
        if (hasPlacements) {
            renderableSectionTree.add(section);
        }
    }
}

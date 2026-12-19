package com.youthxin.placefree.placement.client;

import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.render.viewport.frustum.Frustum;
import net.minecraft.world.phys.AABB;

/** Exact-AABB fallback used only after Sodium's native section test rejects a section. */
public final class SodiumSectionVisibility {
    private SodiumSectionVisibility() {
    }

    /**
     * Tests a genuinely expanded section box without changing Sodium's original rejection of an
     * unexpanded section. {@code PlacementSectionBounds.expand} reuses {@code sectionBounds} when
     * no owned placement extends it, which makes identity the no-fallback discriminator.
     */
    public static boolean isExpandedBoxVisible(
            Frustum frustum, CameraTransform transform, AABB sectionBounds, AABB expandedBounds) {
        if (sectionBounds == expandedBounds) {
            return false;
        }
        return frustum.testAab(
                relative(expandedBounds.minX, transform.intX, transform.fracX),
                relative(expandedBounds.minY, transform.intY, transform.fracY),
                relative(expandedBounds.minZ, transform.intZ, transform.fracZ),
                relative(expandedBounds.maxX, transform.intX, transform.fracX),
                relative(expandedBounds.maxY, transform.intY, transform.fracY),
                relative(expandedBounds.maxZ, transform.intZ, transform.fracZ));
    }

    private static float relative(double coordinate, int cameraInteger, float cameraFraction) {
        return (float) (coordinate - cameraInteger) - cameraFraction;
    }
}

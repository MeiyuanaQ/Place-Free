package com.youthxin.placefree.placement;

import net.minecraft.network.RegistryFriendlyByteBuf;
import org.joml.Quaternionf;

/**
 * A placement's transform: orientation plus uniform scale. One value type for the geometry
 * module, the chunk codec and every S2C payload, so "untransformed" has a single definition and
 * the wire form is written once.
 */
public record PlacementTransform(PlacementRotation rotation, float scale) {
    public static final PlacementTransform IDENTITY = new PlacementTransform(PlacementRotation.IDENTITY, 1.0F);
    /** Fresh item presses start at half linear scale, i.e. (1/2)^3 = 1/8 of the block volume. */
    public static final PlacementTransform ITEM_DEFAULT = new PlacementTransform(PlacementRotation.IDENTITY, 0.5F);

    /** Normal wheel and release-grid scale step. */
    public static final float SCALE_STEP = 0.25F;
    /** Sneak wheel and release-grid scale step. */
    public static final float FINE_SCALE_STEP = 0.05F;
    /** Finest common authoritative grid, shared by both scale gestures. */
    private static final float STORAGE_SCALE_STEP = 0.05F;
    /** Spec Q5 block-placement range. */
    public static final float BLOCK_MIN_SCALE = 0.5F;
    public static final float BLOCK_MAX_SCALE = 1.0F;
    /** Spec Q5 item-placement range (issue 13). */
    public static final float ITEM_MIN_SCALE = 0.5F;
    public static final float ITEM_MAX_SCALE = 2.0F;

    public boolean isIdentity() {
        return this.rotation.isIdentity() && this.scale == 1.0F;
    }

    public Quaternionf toQuaternion() {
        return this.rotation.toQuaternion();
    }

    /** Wire form shared by all three S2C codecs: rotation x/y/z (float), then scale (float). */
    public void write(RegistryFriendlyByteBuf buffer) {
        this.rotation.write(buffer);
        buffer.writeFloat(this.scale);
    }

    public static PlacementTransform read(RegistryFriendlyByteBuf buffer) {
        return new PlacementTransform(PlacementRotation.read(buffer), buffer.readFloat());
    }

    /**
     * Trust-boundary sanitize: non-finite input becomes 1; finite input uses the finest common
     * storage grid, then clamps to the placement's range. Gesture-specific snapping belongs to
     * {@link #snapScale(float, float, float, float)}.
     */
    public static float sanitizeScale(float scale, float minScale, float maxScale) {
        if (!Float.isFinite(scale)) {
            return 1.0F;
        }
        return snapScale(scale, STORAGE_SCALE_STEP, minScale, maxScale);
    }

    /** Snaps a finite scale to an explicit gesture grid, then clamps it to the form's range. */
    public static float snapScale(float scale, float step, float minScale, float maxScale) {
        // 0.05F is slightly above 1/20; using its binary value would round exact half steps
        // such as 0.625 / 0.05 = 12.5 down. Keep the public float constant, calculate on 0.05D.
        double gridStep = step == FINE_SCALE_STEP ? 0.05D : step;
        long steps = Math.round(scale / gridStep);
        float snapped = (float) (steps * gridStep);
        return Math.max(minScale, Math.min(maxScale, snapped));
    }

    /** Block placements: 0.5x-1x (issue 12). */
    public static float sanitizeBlockScale(float scale) {
        return sanitizeScale(scale, BLOCK_MIN_SCALE, BLOCK_MAX_SCALE);
    }

    /** Item placements: 0.5x-2x (issue 13). */
    public static float sanitizeItemScale(float scale) {
        return sanitizeScale(scale, ITEM_MIN_SCALE, ITEM_MAX_SCALE);
    }
}

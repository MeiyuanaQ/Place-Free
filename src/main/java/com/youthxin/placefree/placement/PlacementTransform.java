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

    /** Spec Q5: one wheel notch steps the scale by 0.25 (issue 32: step-only, no fine mode). */
    public static final float SCALE_STEP = 0.25F;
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
     * Trust-boundary sanitize shared by the client session adjustment and the server placement
     * service: non-finite input becomes 1; finite input snaps to the nearest {@link #SCALE_STEP}
     * then clamps to the placement's spec Q5 range, so a forged request can never smuggle an
     * off-grid or out-of-range scale into storage.
     */
    public static float sanitizeScale(float scale, float minScale, float maxScale) {
        if (!Float.isFinite(scale)) {
            return 1.0F;
        }
        long steps = Math.round(scale / (double) SCALE_STEP);
        float snapped = steps * SCALE_STEP;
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

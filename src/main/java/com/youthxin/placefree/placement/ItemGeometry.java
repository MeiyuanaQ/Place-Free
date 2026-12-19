package com.youthxin.placefree.placement;

import javax.annotation.Nullable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

/**
 * The measured item model geometry (spec Q24): per-axis half extents in world units around the
 * placement anchor and the model-to-world unit factor. The local item model engine measures the
 * model and draws it with the same numbers, so picking, collision and chunk baking share one
 * geometry source instead of a hand-drawn box.
 *
 * <p>The unit factor is kept so the stored snapshot can draw the item exactly like it collides:
 * {@code ItemGeometry.box()} is the local box, and {@code unit * transform.scale()} is the pose
 * scale the model was measured at. A resource reload may measure a different unit; the stored
 * snapshot wins so the collision box never drifts from the drawn model within one save.
 */
public record ItemGeometry(Vec3 halfExtents, float unit) {
    /** The largest half extent a measured item model can produce (the longest side is capped at 0.5). */
    public static final double MAX_HALF_EXTENT = 0.5 + 1.0E-4;
    /** The largest unit factor accepted from the wire or the save. */
    public static final float MAX_UNIT = 4.0F;

    /** The centered local box this geometry collides and picks with. */
    public PlacementShape.LocalBox box() {
        return new PlacementShape.LocalBox(this.halfExtents, Vec3.ZERO);
    }

    /** Whether every axis is a finite, positive half extent within the measured bound and unit is usable. */
    public boolean isValid() {
        return isAxis(this.halfExtents.x)
                && isAxis(this.halfExtents.y)
                && isAxis(this.halfExtents.z)
                && Float.isFinite(this.unit)
                && this.unit > 0.0F
                && this.unit <= MAX_UNIT;
    }

    private static boolean isAxis(double value) {
        return Double.isFinite(value) && value > 0.0 && value <= MAX_HALF_EXTENT;
    }

    /** Trust-boundary sanitize: an invalid snapshot becomes "no snapshot" (the legacy box applies). */
    @Nullable
    public static ItemGeometry sanitize(@Nullable ItemGeometry geometry) {
        return geometry != null && geometry.isValid() ? geometry : null;
    }

    /** Wire form shared by the request payload and the chunk-placement codec. */
    public void write(RegistryFriendlyByteBuf buffer) {
        buffer.writeFloat((float) this.halfExtents.x);
        buffer.writeFloat((float) this.halfExtents.y);
        buffer.writeFloat((float) this.halfExtents.z);
        buffer.writeFloat(this.unit);
    }

    public static ItemGeometry read(RegistryFriendlyByteBuf buffer) {
        return new ItemGeometry(
                new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat()), buffer.readFloat());
    }
}

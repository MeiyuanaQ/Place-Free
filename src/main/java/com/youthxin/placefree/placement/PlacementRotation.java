package com.youthxin.placefree.placement;

import net.minecraft.network.RegistryFriendlyByteBuf;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;

/**
 * Placement orientation in degrees about the world axes, applied X first, then Y, then Z
 * (world-axis composition {@code R = Rz(z) * Ry(y) * Rx(x)}). {@link #IDENTITY} is the
 * grid-aligned orientation every placement had before transforms existed.
 *
 * <p>The quaternion is the single source of truth for both the geometry module and the
 * renderers, so the outline, the pick ray and the baked model can never disagree.
 */
public record PlacementRotation(float x, float y, float z) {
    public static final PlacementRotation IDENTITY = new PlacementRotation(0.0F, 0.0F, 0.0F);

    /** Normal wheel and release-grid rotation: 48 steps per turn. */
    public static final float NORMAL_STEP_DEGREES = 7.5F;
    /** Fine wheel and release-grid rotation. */
    public static final float STEP_DEGREES = 1.0F;
    /** Finest common authoritative grid: contains both 1-degree and 7.5-degree gestures. */
    public static final float STORAGE_STEP_DEGREES = 0.5F;

    public boolean isIdentity() {
        return this.x == 0.0F && this.y == 0.0F && this.z == 0.0F;
    }

    public Quaternionf toQuaternion() {
        return new Quaternionf()
                .rotationZ((float) Math.toRadians(this.z))
                .rotateY((float) Math.toRadians(this.y))
                .rotateX((float) Math.toRadians(this.x));
    }

    /**
     * The inverse of {@link #toQuaternion()} for physics settled poses (S2 session-physics):
     * decomposes {@code R = Rz(z) * Ry(y) * Rx(x)} back into the degree triple, normalized to
     * [0, 360) without snapping to the placement grid. At the gimbal lock {@code y = ±90} the
     * X and Z axes align, so only {@code x - z} (y = +90) or {@code x + z} (y = -90) is
     * recoverable; the decomposition keeps {@code z = 0} and folds the lost freedom into x.
     * {@code asin}'s principal branch keeps y in [-90, 90]; an input orientation whose y lies
     * outside that range comes back as the equivalent triple {@code (x+180, 180-y, z+180)}.
     * A degenerate or non-finite quaternion decomposes to {@link #IDENTITY}.
     */
    public static PlacementRotation fromQuaternion(Quaternionfc quaternion) {
        float qx = quaternion.x();
        float qy = quaternion.y();
        float qz = quaternion.z();
        float qw = quaternion.w();
        float norm = qx * qx + qy * qy + qz * qz + qw * qw;
        if (!Float.isFinite(norm) || norm < 1.0E-8F) {
            return IDENTITY;
        }
        // Rotation matrix entries of R = Rz*Ry*Rx, scaled for a possibly unnormalized quaternion.
        float s = 2.0F / norm;
        float r00 = 1.0F - s * (qy * qy + qz * qz);
        float r10 = s * (qx * qy + qz * qw);
        float r20 = s * (qx * qz - qy * qw);
        float r01 = s * (qx * qy - qz * qw);
        float r02 = s * (qx * qz + qy * qw);
        float r21 = s * (qy * qz + qx * qw);
        float r22 = 1.0F - s * (qx * qx + qy * qy);
        // Row 2 is [-sin(y), cos(y)*sin(x), cos(y)*cos(x)].
        float sinY = Math.max(-1.0F, Math.min(1.0F, -r20));
        float yDegrees = (float) Math.toDegrees(Math.asin(sinY));
        float xDegrees;
        float zDegrees;
        if (Math.abs(sinY) < 0.99999F) {
            xDegrees = (float) Math.toDegrees(Math.atan2(r21, r22));
            zDegrees = (float) Math.toDegrees(Math.atan2(r10, r00));
        } else if (sinY > 0.0F) {
            // y = +90: row 0 is [0, sin(x - z), cos(x - z)].
            xDegrees = (float) Math.toDegrees(Math.atan2(r01, r02));
            zDegrees = 0.0F;
        } else {
            // y = -90: row 0 is [0, -sin(x + z), -cos(x + z)].
            xDegrees = (float) Math.toDegrees(Math.atan2(-r01, -r02));
            zDegrees = 0.0F;
        }
        return new PlacementRotation(xDegrees, yDegrees, zDegrees).normalized();
    }

    /**
     * Every finite angle wrapped to [0, 360) without grid snapping; a non-finite angle becomes 0.
     * The settled-pose trust boundary normalizes physics output this way (the half-degree placement
     * snap belongs to {@code PlacementService.sanitizeRotation} alone). Canonical input is
     * returned as-is; -0 canonicalizes to +0 so record equality with {@link #IDENTITY} holds.
     */
    public PlacementRotation normalized() {
        if (isCanonical(this.x) && isCanonical(this.y) && isCanonical(this.z)) {
            return this;
        }
        return new PlacementRotation(wrap(this.x), wrap(this.y), wrap(this.z));
    }

    private static boolean isCanonical(float degrees) {
        return Float.compare(degrees, 0.0F) >= 0 && degrees < 360.0F;
    }

    private static float wrap(float degrees) {
        if (!Float.isFinite(degrees)) {
            return 0.0F;
        }
        float wrapped = degrees % 360.0F;
        if (wrapped < 0.0F) {
            wrapped += 360.0F;
        }
        // A tiny negative angle can round up to exactly 360 in float arithmetic.
        return wrapped >= 360.0F || wrapped == 0.0F ? 0.0F : wrapped;
    }

    /** Wire form of the degree triple, shared by the C2S request and every S2C transform. */
    public void write(RegistryFriendlyByteBuf buffer) {
        buffer.writeFloat(this.x);
        buffer.writeFloat(this.y);
        buffer.writeFloat(this.z);
    }

    public static PlacementRotation read(RegistryFriendlyByteBuf buffer) {
        return new PlacementRotation(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
    }
}

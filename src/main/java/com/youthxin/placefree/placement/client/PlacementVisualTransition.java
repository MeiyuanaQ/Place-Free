package com.youthxin.placefree.placement.client;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/** A retargetable 50 ms visual transition; committed poses remain outside this type. */
final class PlacementVisualTransition {
    static final long DURATION_MILLIS = 50L;

    private Pose from;
    private Pose target;
    private long startedAt;
    private boolean transitioning;

    PlacementVisualTransition() {
        clear();
    }

    void clear() {
        reset(new Pose(Vec3.ZERO, new Quaternionf(), 1.0F));
    }

    /** Snaps the visual state without leaving a transition behind. */
    void reset(Pose current) {
        this.from = copy(current);
        this.target = copy(current);
        this.startedAt = 0L;
        this.transitioning = false;
    }

    /** Redirects from the pose visible at {@code now}; an identical target changes nothing. */
    void retarget(Pose newTarget, long now) {
        if (samePose(this.target, newTarget)) {
            return;
        }
        Pose current = sample(now);
        this.target = copy(newTarget);
        if (samePose(current, newTarget)) {
            this.from = copy(newTarget);
            this.transitioning = false;
            return;
        }
        this.from = current;
        this.startedAt = now;
        this.transitioning = true;
    }

    /** Samples absolute elapsed time, so frame subdivision cannot change the result. */
    Pose sample(long now) {
        if (!this.transitioning) {
            return copy(this.target);
        }
        double progress = Math.max(0.0, Math.min(1.0,
                (now - this.startedAt) / (double) DURATION_MILLIS));
        if (progress == 0.0) {
            return copy(this.from);
        }
        if (progress == 1.0) {
            return copy(this.target);
        }
        float amount = (float) progress;
        Vec3 center = new Vec3(
                this.from.center().x + (this.target.center().x - this.from.center().x) * amount,
                this.from.center().y + (this.target.center().y - this.from.center().y) * amount,
                this.from.center().z + (this.target.center().z - this.from.center().z) * amount);
        // JOML slerp mutates its receiver; sampling must never rewrite either stored endpoint.
        Quaternionf rotation = new Quaternionf(this.from.rotation());
        Quaternionf right = this.target.rotation();
        if (rotation.dot(right) < 0.0F) {
            right = new Quaternionf(right);
            right.set(-right.x, -right.y, -right.z, -right.w);
        }
        rotation.slerp(right, amount).normalize();
        float scale = this.from.scale() + (this.target.scale() - this.from.scale()) * amount;
        return new Pose(center, rotation, scale);
    }

    /** Whether no visual transition remains at {@code now}. */
    boolean complete(long now) {
        return !this.transitioning || now - this.startedAt >= DURATION_MILLIS;
    }

    private static Pose copy(Pose pose) {
        return new Pose(pose.center(), pose.rotation(), pose.scale());
    }

    private static boolean samePose(Pose left, Pose right) {
        return left.center().equals(right.center())
                && Float.compare(left.scale(), right.scale()) == 0
                && Math.abs(left.rotation().dot(right.rotation())) >= 1.0F - 1.0E-6F;
    }

    /** One immutable-by-usage visual sample; constructors defensively copy the mutable quaternion. */
    record Pose(Vec3 center, Quaternionf rotation, float scale) {
        Pose {
            rotation = new Quaternionf(rotation).normalize();
        }
    }
}

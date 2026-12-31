package com.youthxin.placefree.placement;

import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Shared placement ray for server and client, striking each placement's pick surface through
 * {@link PlacementShape#clip}. Only already-loaded chunks are inspected; a placement wins ties
 * against the vanilla hit so a co-located support block never shadows it.
 */
public final class PlacementTargeting {
    public record Target(Placement placement, Vec3 location, Vec3 normal, double distanceSquared) {
        public BlockPos blockPos() {
            return this.placement.center().blockPos();
        }

        /**
         * Synthetic vanilla-style surface hit at the pick strike: the stored world-space
         * point and outward unit normal (the exit face when the eye sits inside the box), with
         * the face snapped to the nearest axis for the vanilla direction.
         */
        public BlockHitResult surfaceHit() {
            return new BlockHitResult(this.location, Direction.getNearest(this.normal), this.blockPos(), false);
        }

        /**
         * Origin-cell local hit for the vanilla block algorithms (Slice 1 contract): the world
         * strike mapped back through the placement's inverse transform, its in-cell position
         * written at the anchor cell's coordinates and the face snapped to the nearest local
         * axis. Rotation and scale make this differ from {@link #surfaceHit()}, which stays
         * world-space for the network packet and world permission checks.
         */
        public BlockHitResult localHit() {
            PlacementShape shape = PlacementShape.of(this.placement);
            Vec3 local = shape.toBlockLocal(this.location);
            BlockPos pos = this.blockPos();
            return new BlockHitResult(
                    new Vec3(pos.getX() + local.x, pos.getY() + local.y, pos.getZ() + local.z),
                    Direction.getNearest(shape.toLocalNormal(this.normal)),
                    pos,
                    false);
        }
    }

    private PlacementTargeting() {
    }

    /** Exact eye-to-center reach, using vanilla's strict squared-distance comparison. */
    public static boolean withinReach(Vec3 eye, double range, Vec3 center) {
        return eye.distanceToSqr(center) < range * range;
    }

    /** Fixed-point overload that avoids allocating a world-space center vector. */
    public static boolean withinReach(Vec3 eye, double range, PlacementPos center) {
        double dx = center.blockX() - eye.x;
        double dy = center.blockY() - eye.y;
        double dz = center.blockZ() - eye.z;
        return dx * dx + dy * dy + dz * dz < range * range;
    }

    public static Optional<Target> pick(Level level, Player player, HitResult originalHit) {
        Vec3 from = player.getEyePosition();
        Vec3 to = from.add(player.getViewVector(1.0F).scale(player.blockInteractionRange()));
        return pick(level, from, to, originalHit);
    }

    /** Explicit ray segment overload; exact-distance ties resolve independently of visit order. */
    public static Optional<Target> pick(Level level, Vec3 from, Vec3 to, HitResult originalHit) {
        double originalDistance = originalHit.getType() == HitResult.Type.MISS
                ? Double.MAX_VALUE
                : originalHit.getLocation().distanceToSqr(from);
        AABB segmentBox = new AABB(from, to);
        Target[] best = new Target[1];
        PlacementQuery.forEach(level, segmentBox, placement -> {
            Target next = preferCandidate(placement, from, to, segmentBox, originalDistance, best[0]);
            if (next != null) {
                best[0] = next;
            }
        });
        return Optional.ofNullable(best[0]);
    }

    @Nullable
    static Target preferCandidate(
            Placement placement,
            Vec3 from,
            Vec3 to,
            AABB segmentBox,
            double originalDistance,
            @Nullable Target currentBest) {
        PlacementShape shape = PlacementShape.of(placement);
        if (!shape.intersectsPick(segmentBox)) {
            return null;
        }
        Optional<PlacementShape.Hit> clip = shape.clip(from, to);
        if (clip.isEmpty()) {
            return null;
        }
        PlacementShape.Hit hit = clip.get();
        // The eye can sit inside a placement (it was placed around the player, or a scaled
        // box grew over them); clip then returns the exit face and containment is a 0-distance hit.
        double distance = shape.contains(from) ? 0.0 : hit.location().distanceToSqr(from);
        if (distance <= originalDistance + 1.0E-7
                && isPreferred(placement, distance, currentBest)) {
            return new Target(placement, hit.location(), hit.normal(), distance);
        }
        return null;
    }

    static boolean isPreferred(Placement candidate, double distanceSquared, @Nullable Target currentBest) {
        if (currentBest == null || distanceSquared < currentBest.distanceSquared()) {
            return true;
        }
        if (distanceSquared > currentBest.distanceSquared()) {
            return false;
        }
        PlacementPos a = candidate.center();
        PlacementPos b = currentBest.placement().center();
        if (a.x() != b.x()) {
            return a.x() < b.x();
        }
        if (a.y() != b.y()) {
            return a.y() < b.y();
        }
        if (a.z() != b.z()) {
            return a.z() < b.z();
        }
        return candidate.toString().compareTo(currentBest.placement().toString()) < 0;
    }
}

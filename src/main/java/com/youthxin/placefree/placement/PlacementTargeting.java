package com.youthxin.placefree.placement;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Shared placement ray for server and client, striking the exact OBB of every placement. Only
 * already-loaded chunks are inspected; a placement wins ties against the vanilla hit so a
 * co-located support block never shadows it.
 */
public final class PlacementTargeting {
    public record Target(Placement placement, Vec3 location, Vec3 normal, double distanceSquared) {
        public BlockPos blockPos() {
            return this.placement.center().blockPos();
        }

        /**
         * Synthetic vanilla-style surface hit at the exact OBB strike: the stored world-space
         * point and outward unit normal (the exit face when the eye sits inside the box), with
         * the face snapped to the nearest axis for the vanilla direction.
         */
        public BlockHitResult surfaceHit() {
            return new BlockHitResult(this.location, Direction.getNearest(this.normal), this.blockPos(), false);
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
        double originalDistance = originalHit.getType() == HitResult.Type.MISS
                ? Double.MAX_VALUE
                : originalHit.getLocation().distanceToSqr(from);
        AABB segmentBox = new AABB(from, to);
        Target[] best = new Target[1];
        PlacementQuery.forEach(level, segmentBox, placement -> {
            PlacementShape shape = PlacementShape.of(placement);
            if (!shape.intersects(segmentBox)) {
                return;
            }
            Optional<PlacementShape.Hit> clip = shape.clip(from, to);
            if (clip.isEmpty()) {
                return;
            }
            PlacementShape.Hit hit = clip.get();
            // The eye can sit inside a placement (it was placed around the player, or a scaled
            // box grew over them); clip then returns the exit face and containment is a 0-distance hit.
            double distance = shape.contains(from) ? 0.0 : hit.location().distanceToSqr(from);
            if (distance <= originalDistance + 1.0E-7
                    && (best[0] == null || distance < best[0].distanceSquared())) {
                best[0] = new Target(placement, hit.location(), hit.normal(), distance);
            }
        });
        return Optional.ofNullable(best[0]);
    }
}

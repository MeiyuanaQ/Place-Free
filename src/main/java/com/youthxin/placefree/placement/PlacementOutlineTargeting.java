package com.youthxin.placefree.placement;

import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Off-field outline ray and aim region, shared by the client gesture and the server's restore
 * re-validation. The geometry mirrors {@link PlacementTargeting#pick} exactly — same pick clip,
 * same eye-inside 0-distance rule — over the outline partition instead, restricted to remembered
 * outlines inside the 5x5x5 aim region. A real placement or vanilla hit closer than the outline
 * occludes it; ties go to the outline, so a co-located support never shadows it.
 */
public final class PlacementOutlineTargeting {
    public record Target(PlacementOutline outline, Vec3 location, Vec3 normal, double distanceSquared) {
    }

    private PlacementOutlineTargeting() {
    }

    /**
     * The aim region's center cell: a targeted real placement's origin cell wins, then a vanilla
     * BLOCK hit's cell, then the player's own cell as the miss fallback.
     */
    public static BlockPos regionCenter(
            @Nullable PlacementTargeting.Target target, @Nullable HitResult hit, BlockPos playerPos) {
        if (target != null) {
            return target.blockPos();
        }
        if (hit instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK) {
            return blockHit.getBlockPos();
        }
        return playerPos;
    }

    /** Chebyshev distance at most 2 cells on every axis: the 125 cells around and including the region center. */
    public static boolean inRegion(BlockPos regionCenter, PlacementPos outlineCenter) {
        BlockPos cell = outlineCenter.blockPos();
        return Math.abs(cell.getX() - regionCenter.getX()) <= 2
                && Math.abs(cell.getY() - regionCenter.getY()) <= 2
                && Math.abs(cell.getZ() - regionCenter.getZ()) <= 2;
    }

    public static Optional<Target> pick(
            Level level,
            Player player,
            HitResult originalHit,
            @Nullable PlacementTargeting.Target realTarget,
            BlockPos regionCenter) {
        Vec3 from = player.getEyePosition();
        Vec3 to = from.add(player.getViewVector(1.0F).scale(player.blockInteractionRange()));
        double occlusion = originalHit.getType() == HitResult.Type.MISS
                ? Double.MAX_VALUE
                : originalHit.getLocation().distanceToSqr(from);
        if (realTarget != null) {
            occlusion = Math.min(occlusion, realTarget.distanceSquared());
        }
        double limit = occlusion;
        AABB segmentBox = new AABB(from, to);
        Target[] best = new Target[1];
        PlacementQuery.forEachOutline(level, segmentBox, outline -> {
            if (!outline.remembered() || !inRegion(regionCenter, outline.center())) {
                return;
            }
            PlacementShape shape = PlacementShape.of(outline.content());
            if (!shape.intersectsPick(segmentBox)) {
                return;
            }
            Optional<PlacementShape.Hit> clip = shape.clip(from, to);
            if (clip.isEmpty()) {
                return;
            }
            PlacementShape.Hit hit = clip.get();
            double distance = shape.contains(from) ? 0.0 : hit.location().distanceToSqr(from);
            if (distance <= limit + 1.0E-7
                    && (best[0] == null || distance < best[0].distanceSquared())) {
                best[0] = new Target(outline, hit.location(), hit.normal(), distance);
            }
        });
        return Optional.ofNullable(best[0]);
    }

    /**
     * Client-side restore gate: a non-empty matching source maps the struck outline to its
     * restore claim; anything else falls through to the ordinary placement rules. The server
     * still re-validates the whole claim.
     */
    public static Optional<PlacementRestoreRequestPayload> restoreRequest(@Nullable Target target, ItemStack source) {
        if (target == null || source.isEmpty()) {
            return Optional.empty();
        }
        return PlacementService.restoredRecord(target.outline(), source)
                .map(record -> new PlacementRestoreRequestPayload(target.outline().center()));
    }
}

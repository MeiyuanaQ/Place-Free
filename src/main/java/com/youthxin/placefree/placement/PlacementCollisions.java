package com.youthxin.placefree.placement;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Bridges the voxelized placement geometry into vanilla physics (ADR-0003): the shapes the
 * {@code BlockCollisions} iterator yields ahead of the block grid, and the COLLIDER raycast
 * strike that blocks projectiles. Shapes are WORLD-space, so every {@link VoxelShape#clip}
 * here passes {@link BlockPos#ZERO} as the position offset.
 */
public final class PlacementCollisions {
    private PlacementCollisions() {
    }

    /** One placement's collision contribution: its anchor cell plus the world-space voxel shape. */
    public record PlacementCollision(BlockPos pos, VoxelShape shape) {
    }

    /**
     * Placements whose voxelized OBB intersects {@code box}. When {@code onlySuffocating} is set,
     * only blocks that suffocate at their anchor are kept, and — with an entity present — the
     * voxels must also overlap the entity's real bounding box, not just the query column.
     * Vanilla's push-out probe ({@code LocalPlayer.suffocatesAt}) scans whole cells, and vanilla
     * shapes never cross a cell boundary; an off-grid placement does reach into the player's own
     * cell while flush contact is still outside its solid. Sharing a cell is not being inside the
     * block: only true overlap may register as suffocation and push the player away.
     */
    public static List<PlacementCollision> shapes(
            Level level, AABB box, boolean onlySuffocating, @Nullable Entity entity) {
        List<PlacementCollision> shapes = new ArrayList<>();
        // A sampled voxel cell reaches half a cell past the exact OBB, so the broadphase widens
        // by that protrusion: a box touching only protruding cells still gets its shape.
        AABB voxelBox = box.inflate(PlacementShape.VOXEL_PROTRUSION);
        VoxelShape queryShape = Shapes.create(box);
        VoxelShape entityShape = onlySuffocating && entity != null ? Shapes.create(entity.getBoundingBox()) : null;
        PlacementQuery.forEach(level, box, placement -> {
            if (placement instanceof BlockPlacement block && !PlacementShape.hasCollision(block.state())) {
                return;
            }
            PlacementShape shape = PlacementShape.of(placement);
            if (!shape.intersects(voxelBox)) {
                return;
            }
            BlockPos pos = placement.center().blockPos();
            if (onlySuffocating
                    && (!(placement instanceof BlockPlacement block)
                            || !block.state().isSuffocating(level, pos))) {
                return;
            }
            VoxelShape voxels = shape.collisionShape();
            // Vanilla's iterator yields only shapes that really intersect the query box, and
            // noCollision() trusts that, so the broadphase alone is not enough.
            if (!Shapes.joinIsNotEmpty(voxels, queryShape, BooleanOp.AND)) {
                return;
            }
            if (entityShape != null && !Shapes.joinIsNotEmpty(voxels, entityShape, BooleanOp.AND)) {
                return;
            }
            shapes.add(new PlacementCollision(pos, voxels));
        });
        return shapes.isEmpty() ? List.of() : shapes;
    }

    /**
     * The nearest placement voxel strike along the clip ray, when it is strictly nearer than the
     * vanilla result ({@code null} vanilla means no block was hit). The returned hit is rebuilt
     * with the cell the ray actually stopped in, so projectiles interact with that position.
     */
    @Nullable
    public static BlockHitResult clip(Level level, ClipContext context, @Nullable BlockHitResult vanilla) {
        Vec3 from = context.getFrom();
        Vec3 to = context.getTo();
        double[] bestDistance = {vanilla == null ? Double.MAX_VALUE : from.distanceToSqr(vanilla.getLocation())};
        BlockHitResult[] best = {null};
        AABB segmentBox = new AABB(from, to).inflate(PlacementShape.VOXEL_PROTRUSION);
        PlacementQuery.forEach(level, segmentBox, placement -> {
            if (placement instanceof BlockPlacement block && !PlacementShape.hasCollision(block.state())) {
                return;
            }
            PlacementShape shape = PlacementShape.of(placement);
            if (!shape.intersects(segmentBox)) {
                return;
            }
            BlockHitResult hit = shape.collisionShape().clip(from, to, BlockPos.ZERO);
            if (hit == null) {
                return;
            }
            double distance = from.distanceToSqr(hit.getLocation());
            if (distance < bestDistance[0]) {
                bestDistance[0] = distance;
                best[0] = hit;
            }
        });
        if (best[0] == null) {
            return null;
        }
        return new BlockHitResult(best[0].getLocation(), best[0].getDirection(),
                BlockPos.containing(best[0].getLocation()), best[0].isInside());
    }
}

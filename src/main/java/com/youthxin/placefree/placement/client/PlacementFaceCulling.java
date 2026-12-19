package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Face culling for free placements. A placement face lies on its state-derived box's face
 * plane, which is generally NOT a cell boundary, so culling must test the cells the face
 * rectangle actually touches instead of the anchor cell's neighbors. A face is hidden only
 * when a thin probe box just outward of its plane is contained in the occlusion shape of
 * every cell the face rectangle crosses: this covers full cubes, coplanar slab tops and any
 * harder surface, while a partially covered face always renders.
 */
public final class PlacementFaceCulling {
    private PlacementFaceCulling() {
    }

    /**
     * @param box the placement's state-derived local box, unscaled (identity transform only)
     * @param occluderShape occlusion shape of the cell's block, or empty for blocks that
     *                      cannot occlude (glass, leaves); queried on the chunk-build worker
     */
    public static boolean isFaceOccluded(
            PlacementPos center, Direction face, PlacementShape.LocalBox box,
            Function<BlockPos, VoxelShape> occluderShape) {
        Direction.Axis axis = face.getAxis();
        int step = face.getAxisDirection().getStep();
        int plane = axis.choose(center.x(), center.y(), center.z()) + box.facePlaneOffset(axis, step);
        // Outward cell layer: on a boundary the next cell out; inside a cell, that cell itself.
        int layer = outwardLayer(plane, step);
        // Cell ranges covering the face: the face axis contributes only the outward layer,
        // each tangent axis the cells its box extent crosses (Direction.Axis ordinals: X, Y, Z).
        int[] min = new int[3];
        int[] max = new int[3];
        int[] tangentMin = new int[3];
        int[] tangentMax = new int[3];
        for (Direction.Axis a : Direction.Axis.values()) {
            int i = a.ordinal();
            if (a == axis) {
                min[i] = layer;
                max[i] = layer;
            } else {
                int c = a.choose(center.x(), center.y(), center.z());
                tangentMin[i] = c + box.facePlaneOffset(a, -1);
                tangentMax[i] = c + box.facePlaneOffset(a, 1);
                min[i] = Math.floorDiv(tangentMin[i], PlacementPos.UNITS_PER_BLOCK);
                max[i] = Math.floorDiv(tangentMax[i] - 1, PlacementPos.UNITS_PER_BLOCK);
            }
        }
        // The probe spans one unit (1/16 block) outward of the plane, in cell-local coordinates.
        int planeMin = step > 0 ? plane : plane - 1;
        for (int x = min[0]; x <= max[0]; x++) {
            for (int y = min[1]; y <= max[1]; y++) {
                for (int z = min[2]; z <= max[2]; z++) {
                    double[] lo = new double[3];
                    double[] hi = new double[3];
                    for (Direction.Axis a : Direction.Axis.values()) {
                        int i = a.ordinal();
                        int origin = a.choose(x, y, z) * PlacementPos.UNITS_PER_BLOCK;
                        if (a == axis) {
                            lo[i] = (planeMin - origin) / (double) PlacementPos.UNITS_PER_BLOCK;
                            hi[i] = (planeMin + 1 - origin) / (double) PlacementPos.UNITS_PER_BLOCK;
                        } else {
                            lo[i] = Math.max(tangentMin[i] - origin, 0) / (double) PlacementPos.UNITS_PER_BLOCK;
                            hi[i] = Math.min(tangentMax[i] - origin, PlacementPos.UNITS_PER_BLOCK)
                                    / (double) PlacementPos.UNITS_PER_BLOCK;
                        }
                    }
                    VoxelShape probe = Shapes.box(lo[0], lo[1], lo[2], hi[0], hi[1], hi[2]);
                    if (Shapes.joinIsNotEmpty(probe, occluderShape.apply(new BlockPos(x, y, z)), BooleanOp.ONLY_FIRST)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Whether one identity-transform quad belongs to a face already buried by vanilla occlusion. */
    static boolean buriedIdentityFace(
            PlacementTransform transform, Set<Direction> occluded, BakedQuad quad) {
        return transform.isIdentity()
                && quad.getDirection() != null
                && occluded.contains(quad.getDirection());
    }

    /**
     * The identity faces whose outward probe finds them fully buried in vanilla occlusion; empty
     * for transformed placements, whose real planes miss the anchor cell's neighbors. Shared by
     * the chunk bake and the ghost preview so both pre-cull the same faces.
     */
    public static Set<Direction> buriedFaces(
            PlacementPos center, PlacementTransform transform, PlacementShape.LocalBox box,
            Function<BlockPos, VoxelShape> occluderShape) {
        Set<Direction> occluded = EnumSet.noneOf(Direction.class);
        if (transform.isIdentity()) {
            for (Direction face : Direction.values()) {
                if (isFaceOccluded(center, face, box, occluderShape)) {
                    occluded.add(face);
                }
            }
        }
        return occluded;
    }

    /**
     * Cell layer just outward of the face plane (already in 1/16 units): on a cell boundary
     * the next cell out, inside a cell the cell itself. Shared with the lighting remap so
     * culling and light sampling agree on where each face actually sits.
     */
    static int outwardLayer(int plane, int step) {
        return Math.floorDiv(plane - (step > 0 ? 0 : 1), PlacementPos.UNITS_PER_BLOCK);
    }
}

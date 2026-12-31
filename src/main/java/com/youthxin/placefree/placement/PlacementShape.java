package com.youthxin.placefree.placement;

import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.ArrayVoxelShape;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

/**
 * The geometry of one placement (ADR-0003): a coarse oriented box in world space, the finer
 * pick surface, and the 1/16 voxelization the vanilla collision iteration consumes. All transform
 * math lives here.
 *
 * <p>The box is a {@link LocalBox}: per-axis half extents plus a local center offset around
 * the placement's anchor center. The transform scales both, then rotates them; physics and
 * face-against placement consume that oriented box. {@link LocalBox#of(BlockState)} derives the box
 * from the placement state's collision shape (issue 37), falling back to the visual shape whenever
 * that collision shape is empty; {@link #hasCollision(BlockState)} separately determines whether
 * the placement participates in physical collision queries. The unit cube
 * ({@link LocalBox#UNIT_CUBE}) is the full-block case.
 *
 * <ul>
 *   <li>{@link #clip} strikes a {@link BlockPlacement}'s visual {@code getShape} sub-boxes or an
 *       {@link ItemPlacement}'s measured pick quads (falling back to the box for an empty grid).
 *       {@link #placeAgainst} and {@link #intersects} stay on the coarse oriented box; ray picking
 *       prefilters with {@link #intersectsPick}, which bounds the block visual sub-boxes or the item
 *       pick quads when present and falls back to the coarse box otherwise.
 *   <li>{@link #collisionShape} is the <b>voxelized OBB</b>: the same box sampled on the world
 *       1/16 lattice, so physics stays compatible with vanilla's axis-aligned collision code.
 *       The two differ by at most 1/16 of a block.
 * </ul>
 *
 * <p>The anchor center is quantized to 1/64 while the collision voxels stay 1/16 wide, so the
 * voxel pattern around the anchor depends only on the transform and the local box: templates
 * are cached per (transform, local box) and merely translated to the placement's 1/64 anchor.
 */
public final class PlacementShape {
    /** Spec Q5 upper bound (item placements); sizes the region queries must search. */
    public static final float MAX_SCALE = 2.0F;
    /** Collision sampling density, independent of the 1/64 position lattice (spec §3.2). */
    private static final int VOXELS_PER_BLOCK = 16;
    /**
     * A sampled voxel cell reaches half a cell past its center, so the collision contribution can
     * protrude this far beyond the exact OBB on every axis. Region queries widen by it.
     */
    public static final double VOXEL_PROTRUSION = 0.5 / VOXELS_PER_BLOCK;
    /** Bounding radius of the largest placement's collision contribution, protrusion included. */
    public static final double MAX_BOUND_RADIUS = 0.5 * MAX_SCALE * Math.sqrt(3.0) + VOXEL_PROTRUSION;

    private static final double EPSILON = 1.0E-7;
    /** Local-unit margin on the pick-quad bounding box so the pick prefilter stays conservative. */
    private static final double PICK_BOUNDS_MARGIN = 1.0E-5;
    private static final int MAX_CACHED_TEMPLATES = 64;
    private static final Map<TemplateKey, VoxelShape> VOXEL_TEMPLATES = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<TemplateKey, VoxelShape> eldest) {
                    return this.size() > MAX_CACHED_TEMPLATES;
                }
            });

    /** A ray strike on a placement face: the surface point and its outward unit world normal. */
    public record Hit(Vec3 location, Vec3 normal) {
    }

    /** Second part derived from a two-part block: the part state plus its whole-block offset from the anchor cell. */
    public record SecondPart(BlockState state, Vec3 offset) {
    }

    /**
     * The derived second part of a two-part block state, or null for every single-part state.
     * Every LOWER {@code DOUBLE_BLOCK_HALF} derives its UPPER half one block up, preserving all
     * other properties; a FOOT bed derives its HEAD one block along FACING. UPPER and HEAD
     * themselves derive nothing: the anchor is always the lower/foot cell.
     */
    @Nullable
    public static SecondPart secondPart(BlockState state) {
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER) {
            return new SecondPart(
                    state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER),
                    new Vec3(0.0, 1.0, 0.0));
        }
        if (state.getBlock() instanceof BedBlock && state.getValue(BedBlock.PART) == BedPart.FOOT) {
            return new SecondPart(
                    state.setValue(BedBlock.PART, BedPart.HEAD),
                    Vec3.atLowerCornerOf(state.getValue(BedBlock.FACING).getNormal()));
        }
        return null;
    }

    /** Whether the primary state or its derived second part contributes vanilla collision. */
    static boolean hasCollision(BlockState state) {
        if (!state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()) {
            return true;
        }
        SecondPart second = secondPart(state);
        return second != null
                && !second.state().getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
    }

    /**
     * The placement's box in local (unrotated, unscaled) coordinates around the anchor center:
     * per-axis half extents plus the local center offset. The transform scales both, then
     * rotates; the world box center is {@code anchor + R·(scale·offset)}.
     */
    public record LocalBox(Vec3 halfExtents, Vec3 offset) {
        /** The full-block box: half extent 0.5 on every axis, centered on the anchor. */
        public static final LocalBox UNIT_CUBE = new LocalBox(new Vec3(0.5, 0.5, 0.5), Vec3.ZERO);

        /**
         * The state-driven local box (issue 37, ADR-0003 coarse phase): the bounding box of the
         * block state's own collision shape, re-centered on the anchor cell center. The shape is
         * queried state-only ({@link EmptyBlockGetter}), so neighbor-dependent shapes (fence
         * connections) keep their standalone form. A full block yields the unit cube; a bottom
         * slab half extents (0.5, 0.25, 0.5) with offset (0, -0.25, 0), a top slab the mirrored
         * offset.
         *
         * <p>When vanilla collision is empty, the visual shape supplies the box for targeting,
         * outlines and rendering. This never creates physical collision:
         * {@link PlacementCollisions} checks {@link #hasCollision(BlockState)} before voxelizing.
         *
         * <p>Two-part blocks (LOWER double-half, FOOT bed) union the derived second part's shape,
         * translated by its whole-block offset, into the same bounding box; the anchor stays
         * the lower/foot cell center. Single-part states keep the exact path above.
         */
        public static LocalBox of(BlockState state) {
            AABB bounds = boundsOf(state);
            SecondPart second = secondPart(state);
            if (second != null) {
                bounds = bounds.minmax(boundsOf(second.state()).move(second.offset()));
            }
            return new LocalBox(
                    new Vec3(bounds.getXsize() / 2.0, bounds.getYsize() / 2.0, bounds.getZsize() / 2.0),
                    bounds.getCenter().subtract(0.5, 0.5, 0.5));
        }

        /** The state's collision bounds, falling back to the visual bounds when collision is empty. */
        private static AABB boundsOf(BlockState state) {
            VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (shape.isEmpty()) {
                shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            }
            if (shape.isEmpty()) {
                // Missing-mod blocks read as air. Keep any such record from crashing geometry
                // consumers, without inventing an invisible solid box around its anchor.
                return new AABB(0.5, 0.5, 0.5, 0.5, 0.5, 0.5);
            }
            return shape.bounds();
        }

        /**
         * Displacement of this box's face plane from the anchor center along the axis, in 1/64
         * units: step +1 gives the max plane, -1 the min plane. Culling and light sampling
         * share it so both agree on the box's real extents.
         */
        public int facePlaneOffset(Direction.Axis axis, int step) {
            double offset = axis.choose(this.offset.x, this.offset.y, this.offset.z);
            double halfExtent = axis.choose(this.halfExtents.x, this.halfExtents.y, this.halfExtents.z);
            return (int) Math.round((offset + step * halfExtent) * PlacementPos.UNITS_PER_BLOCK);
        }
    }

    /** Voxel templates depend on the transform and the local box, never on the position. */
    private record TemplateKey(PlacementTransform transform, LocalBox box) {
    }

    /** The placement's anchor (cell) center; the oriented box center is {@link #boxCenter()}. */
    private final Vec3 center;
    private final Vec3 axisX;
    private final Vec3 axisY;
    private final Vec3 axisZ;
    private final Vec3 halfExtents;
    private final Vec3 offset;
    private final PlacementTransform transform;
    private final LocalBox localBox;
    /** Non-null when picking clips this state's visual sub-boxes instead of the coarse box. */
    @Nullable private final BlockState pickState;
    private final List<ItemGeometry.PickQuad> pickQuads;
    /** Scaled local half extents of the pick geometry's local AABB; null when it has no bounds. */
    @Nullable private final Vec3 pickHalfExtents;
    /** Scaled local offset of the pick geometry's AABB center from the anchor. */
    @Nullable private final Vec3 pickOffset;

    private PlacementShape(
            Vec3 center,
            Vec3[] axes,
            Vec3 halfExtents,
            Vec3 offset,
            PlacementTransform transform,
            LocalBox localBox,
            @Nullable BlockState pickState,
            List<ItemGeometry.PickQuad> pickQuads) {
        this.center = center;
        this.axisX = axes[0];
        this.axisY = axes[1];
        this.axisZ = axes[2];
        this.halfExtents = halfExtents;
        this.offset = offset;
        this.transform = transform;
        this.localBox = localBox;
        this.pickState = pickState;
        this.pickQuads = pickQuads;
        double scale = transform.scale();
        if (pickState != null) {
            List<AABB> boxes = blockPickBoxes(pickState);
            if (boxes.isEmpty()) {
                this.pickHalfExtents = null;
                this.pickOffset = null;
            } else {
                AABB bounds = boxes.get(0);
                for (int i = 1; i < boxes.size(); i++) {
                    bounds = bounds.minmax(boxes.get(i));
                }
                this.pickHalfExtents = new Vec3(
                        bounds.getXsize() * 0.5 * scale + PICK_BOUNDS_MARGIN,
                        bounds.getYsize() * 0.5 * scale + PICK_BOUNDS_MARGIN,
                        bounds.getZsize() * 0.5 * scale + PICK_BOUNDS_MARGIN);
                Vec3 boxCenter = bounds.getCenter();
                this.pickOffset = new Vec3(
                        boxCenter.x * scale, boxCenter.y * scale, boxCenter.z * scale);
            }
        } else if (pickQuads.isEmpty()) {
            this.pickHalfExtents = null;
            this.pickOffset = null;
        } else {
            double minX = Double.POSITIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY;
            double minZ = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double maxY = Double.NEGATIVE_INFINITY;
            double maxZ = Double.NEGATIVE_INFINITY;
            for (ItemGeometry.PickQuad quad : pickQuads) {
                for (Vec3 v : new Vec3[] {quad.a(), quad.b(), quad.c(), quad.d()}) {
                    minX = Math.min(minX, v.x);
                    minY = Math.min(minY, v.y);
                    minZ = Math.min(minZ, v.z);
                    maxX = Math.max(maxX, v.x);
                    maxY = Math.max(maxY, v.y);
                    maxZ = Math.max(maxZ, v.z);
                }
            }
            this.pickHalfExtents = new Vec3(
                    (maxX - minX) * 0.5 * scale + PICK_BOUNDS_MARGIN,
                    (maxY - minY) * 0.5 * scale + PICK_BOUNDS_MARGIN,
                    (maxZ - minZ) * 0.5 * scale + PICK_BOUNDS_MARGIN);
            this.pickOffset = new Vec3(
                    (minX + maxX) * 0.5 * scale,
                    (minY + maxY) * 0.5 * scale,
                    (minZ + maxZ) * 0.5 * scale);
        }
    }

    public static PlacementShape of(Placement placement) {
        if (placement instanceof BlockPlacement block) {
            return of(block.center(), block.transform(), block.localBox(), block.state(), List.of());
        }
        if (placement instanceof ItemPlacement item && item.geometry() != null
                && !item.geometry().pickQuads().isEmpty()) {
            return of(item.center(), item.transform(), item.localBox(), null, item.geometry().pickQuads());
        }
        return of(placement.center(), placement.transform(), placement.localBox());
    }

    public static PlacementShape of(PlacementPos center, PlacementTransform transform, LocalBox box) {
        return of(center, transform, box, null, List.of());
    }

    private static PlacementShape of(
            PlacementPos center,
            PlacementTransform transform,
            LocalBox box,
            @Nullable BlockState pickState,
            List<ItemGeometry.PickQuad> pickQuads) {
        double scale = transform.scale();
        return new PlacementShape(
                new Vec3(center.blockX(), center.blockY(), center.blockZ()),
                axes(transform.rotation()),
                box.halfExtents().scale(scale),
                box.offset().scale(scale),
                transform,
                box,
                pickState,
                pickQuads);
    }

    /** Exact world-space bounding box of the oriented box. */
    public AABB bounds() {
        Vec3 extent = this.extent();
        Vec3 boxCenter = this.boxCenter();
        return new AABB(boxCenter.subtract(extent), boxCenter.add(extent));
    }

    /**
     * Conservative prefilter for the placement's pick surface: bounds the block's visual sub-boxes
     * (including its derived second part) or the item pick quads' local AABB (transformed to world)
     * when non-empty, and falls back to the coarse box for an empty item grid. Sub-boxes or quads
     * outside the coarse physics box are still reached; physics stays on {@link #intersects}.
     */
    public boolean intersectsPick(AABB box) {
        if (this.pickHalfExtents == null || this.pickOffset == null) {
            return intersects(box);
        }
        return intersectsOriented(box, this.pickHalfExtents, this.pickOffset);
    }

    public boolean contains(Vec3 point) {
        Vec3 local = this.toLocal(point.subtract(this.center));
        return Math.abs(local.x - this.offset.x) <= this.halfExtents.x + EPSILON
                && Math.abs(local.y - this.offset.y) <= this.halfExtents.y + EPSILON
                && Math.abs(local.z - this.offset.z) <= this.halfExtents.z + EPSILON;
    }

    /**
     * First surface strike along the segment on the placement's pick geometry, or empty when it
     * misses. A ray that starts inside returns the exit face and its outward normal instead of an
     * entry face, so placing against it puts the new block outside.
     */
    public Optional<Hit> clip(Vec3 from, Vec3 to) {
        Vec3 delta = to.subtract(from);
        double inverseScale = 1.0 / this.transform.scale();
        Vec3 origin = this.toLocal(from.subtract(this.center)).scale(inverseScale);
        Vec3 direction = this.toLocal(delta).scale(inverseScale);
        if (!this.pickQuads.isEmpty()) {
            Optional<LocalHit> hit = clipQuads(this.pickQuads, origin, direction, this.contains(from));
            return hit.map(local -> new Hit(
                    from.add(delta.scale(local.t())), this.fromLocal(local.normal()).normalize()));
        }
        List<AABB> boxes = this.pickState != null
                ? blockPickBoxes(this.pickState)
                : List.of(new AABB(
                        this.localBox.offset().x - this.localBox.halfExtents().x,
                        this.localBox.offset().y - this.localBox.halfExtents().y,
                        this.localBox.offset().z - this.localBox.halfExtents().z,
                        this.localBox.offset().x + this.localBox.halfExtents().x,
                        this.localBox.offset().y + this.localBox.halfExtents().y,
                        this.localBox.offset().z + this.localBox.halfExtents().z));
        Optional<LocalHit> hit = clipBoxes(boxes, origin, direction);
        return hit.map(local -> new Hit(
                from.add(delta.scale(local.t())), this.fromLocal(local.normal()).normalize()));
    }

    /**
     * Local AABBs of a block state's visual {@code getShape} sub-boxes plus its derived second
     * part's sub-boxes, shifted from vanilla's corner-based cell coordinates by {@code -0.5} into
     * anchor-centered local coordinates. Shared by {@link #clip}, {@link #intersectsPick} bounds
     * and the pick outline renderer.
     */
    public static List<AABB> blockPickBoxes(BlockState state) {
        List<AABB> boxes = new ArrayList<>();
        addShifted(boxes, state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs(), -0.5, -0.5, -0.5);
        SecondPart second = secondPart(state);
        if (second != null) {
            Vec3 offset = second.offset();
            addShifted(boxes, second.state().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs(),
                    offset.x - 0.5, offset.y - 0.5, offset.z - 0.5);
        }
        return boxes;
    }

    private static void addShifted(List<AABB> target, List<AABB> source, double dx, double dy, double dz) {
        for (AABB box : source) {
            target.add(new AABB(box.minX + dx, box.minY + dy, box.minZ + dz,
                    box.maxX + dx, box.maxY + dy, box.maxZ + dz));
        }
    }

    private record LocalHit(double t, Vec3 normal) {
    }

    private record BoxSpan(double start, double end, @Nullable Vec3 startNormal, @Nullable Vec3 endNormal) {
    }

    /** Ray interval against the union of local boxes: entry from outside, exit face from inside. */
    private static Optional<LocalHit> clipBoxes(List<AABB> boxes, Vec3 origin, Vec3 direction) {
        List<BoxSpan> spans = new ArrayList<>();
        for (AABB box : boxes) {
            double[] o = {origin.x, origin.y, origin.z};
            double[] d = {direction.x, direction.y, direction.z};
            double[] lo = {box.minX, box.minY, box.minZ};
            double[] hi = {box.maxX, box.maxY, box.maxZ};
            double entry = 0.0;
            double exit = 1.0;
            int entryAxis = -1;
            double entrySign = 0.0;
            int exitAxis = -1;
            double exitSign = 0.0;
            boolean missed = false;
            for (int axis = 0; axis < 3; axis++) {
                if (Math.abs(d[axis]) < EPSILON) {
                    if (o[axis] < lo[axis] || o[axis] > hi[axis]) {
                        missed = true;
                        break;
                    }
                    continue;
                }
                double inverse = 1.0 / d[axis];
                double near = (lo[axis] - o[axis]) * inverse;
                double far = (hi[axis] - o[axis]) * inverse;
                double nearSign = -1.0;
                double farSign = 1.0;
                if (near > far) {
                    double swap = near;
                    near = far;
                    far = swap;
                    nearSign = 1.0;
                    farSign = -1.0;
                }
                if (near > entry) {
                    entry = near;
                    entryAxis = axis;
                    entrySign = nearSign;
                }
                if (far < exit) {
                    exit = far;
                    exitAxis = axis;
                    exitSign = farSign;
                }
                if (entry > exit) {
                    missed = true;
                    break;
                }
            }
            if (missed) {
                continue;
            }
            Vec3 startNormal = entryAxis >= 0 ? unitAxis(entryAxis, entrySign) : null;
            Vec3 endNormal = exitAxis >= 0 ? unitAxis(exitAxis, exitSign) : null;
            spans.add(new BoxSpan(entry, exit, startNormal, endNormal));
        }
        if (spans.isEmpty()) {
            return Optional.empty();
        }
        spans.sort(Comparator.comparingDouble(BoxSpan::start));
        BoxSpan first = spans.get(0);
        boolean fromInside = first.start <= 0.0;
        double mergedStart = first.start;
        double mergedEnd = first.end;
        Vec3 startNormal = first.startNormal;
        Vec3 endNormal = first.endNormal;
        for (int i = 1; i < spans.size(); i++) {
            BoxSpan next = spans.get(i);
            if (next.start <= mergedEnd + EPSILON) {
                if (next.end > mergedEnd) {
                    mergedEnd = next.end;
                    endNormal = next.endNormal;
                }
                continue;
            }
            if (!fromInside) {
                break;
            }
            if (mergedEnd < 1.0 && endNormal != null) {
                return Optional.of(new LocalHit(mergedEnd, endNormal));
            }
            return Optional.empty();
        }
        if (fromInside) {
            return mergedEnd < 1.0 && endNormal != null
                    ? Optional.of(new LocalHit(mergedEnd, endNormal))
                    : Optional.empty();
        }
        return startNormal != null && mergedStart <= 1.0
                ? Optional.of(new LocalHit(mergedStart, startNormal))
                : Optional.empty();
    }

    private static Vec3 unitAxis(int axis, double sign) {
        return switch (axis) {
            case 0 -> new Vec3(sign, 0.0, 0.0);
            case 1 -> new Vec3(0.0, sign, 0.0);
            default -> new Vec3(0.0, 0.0, sign);
        };
    }

    private static Optional<LocalHit> clipQuads(
            List<ItemGeometry.PickQuad> quads, Vec3 origin, Vec3 direction, boolean fromInside) {
        LocalHit best = null;
        for (ItemGeometry.PickQuad quad : quads) {
            best = nearer(best, clipTriangle(origin, direction, quad.a(), quad.b(), quad.c(), fromInside));
            best = nearer(best, clipTriangle(origin, direction, quad.a(), quad.c(), quad.d(), fromInside));
        }
        return Optional.ofNullable(best);
    }

    @Nullable
    private static LocalHit nearer(@Nullable LocalHit best, @Nullable LocalHit candidate) {
        if (candidate == null || (best != null && candidate.t() >= best.t())) {
            return best;
        }
        return candidate;
    }

    @Nullable
    private static LocalHit clipTriangle(
            Vec3 origin, Vec3 direction, Vec3 a, Vec3 b, Vec3 c, boolean fromInside) {
        Vec3 edge1 = b.subtract(a);
        Vec3 edge2 = c.subtract(a);
        Vec3 p = direction.cross(edge2);
        double det = edge1.dot(p);
        if (Math.abs(det) < 1.0E-12) {
            return null;
        }
        double inverseDet = 1.0 / det;
        Vec3 toOrigin = origin.subtract(a);
        double u = toOrigin.dot(p) * inverseDet;
        if (u < -EPSILON || u > 1.0 + EPSILON) {
            return null;
        }
        Vec3 q = toOrigin.cross(edge1);
        double v = direction.dot(q) * inverseDet;
        if (v < -EPSILON || u + v > 1.0 + EPSILON) {
            return null;
        }
        double t = edge2.dot(q) * inverseDet;
        if (t < -EPSILON || t > 1.0 + EPSILON) {
            return null;
        }
        Vec3 normal = edge1.cross(edge2);
        if (normal.lengthSqr() < EPSILON * EPSILON) {
            return null;
        }
        normal = normal.normalize();
        boolean forward = normal.dot(direction) >= 0.0;
        if (fromInside != forward) {
            normal = normal.scale(-1.0);
        }
        normal = new Vec3(canonicalZero(normal.x), canonicalZero(normal.y), canonicalZero(normal.z));
        return new LocalHit(Math.max(0.0, Math.min(1.0, t)), normal);
    }

    /**
     * Exact overlap test against an axis-aligned region (the placement ray's segment box, an
     * entity's collision box). Separating-axis theorem over the 3 world axes, the 3 box axes and
     * their 9 cross products, so a rotated placement is never rejected by its bounding box alone.
     */
    public boolean intersects(AABB box) {
        return intersectsOriented(box, this.halfExtents, this.offset);
    }

    private boolean intersectsOriented(AABB box, Vec3 halfExtents, Vec3 offset) {
        Vec3 otherCenter = box.getCenter();
        Vec3 otherRadius = new Vec3(box.getXsize() / 2.0, box.getYsize() / 2.0, box.getZsize() / 2.0);
        Vec3 boxCenter = this.center
                .add(this.axisX.scale(offset.x))
                .add(this.axisY.scale(offset.y))
                .add(this.axisZ.scale(offset.z));
        Vec3 delta = otherCenter.subtract(boxCenter);
        Vec3 extent = new Vec3(
                halfExtents.x * Math.abs(this.axisX.x)
                        + halfExtents.y * Math.abs(this.axisY.x)
                        + halfExtents.z * Math.abs(this.axisZ.x),
                halfExtents.x * Math.abs(this.axisX.y)
                        + halfExtents.y * Math.abs(this.axisY.y)
                        + halfExtents.z * Math.abs(this.axisZ.z),
                halfExtents.x * Math.abs(this.axisX.z)
                        + halfExtents.y * Math.abs(this.axisY.z)
                        + halfExtents.z * Math.abs(this.axisZ.z));
        if (Math.abs(delta.x) > extent.x + otherRadius.x + EPSILON
                || Math.abs(delta.y) > extent.y + otherRadius.y + EPSILON
                || Math.abs(delta.z) > extent.z + otherRadius.z + EPSILON) {
            return false;
        }
        Vec3[] axes = {this.axisX, this.axisY, this.axisZ};
        for (Vec3 axis : axes) {
            if (separated(axis, delta, otherRadius, halfExtents)) {
                return false;
            }
        }
        Vec3[] worldAxes = {new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, 0.0, 1.0)};
        for (Vec3 axis : axes) {
            for (Vec3 worldAxis : worldAxes) {
                Vec3 cross = axis.cross(worldAxis);
                if (cross.lengthSqr() > EPSILON && separated(cross, delta, otherRadius, halfExtents)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The placement's physics shape in world coordinates: the OBB sampled at the centers of
     * 1/16 voxel cells around the anchor, then translated to the 1/64 anchor center. An
     * unrotated box lands exactly on that lattice and stays exact; a rotated one is
     * approximated by at most 1/16 of a block, never by its bounding box.
     */
    public VoxelShape collisionShape() {
        VoxelShape template = VOXEL_TEMPLATES.computeIfAbsent(
                new TemplateKey(this.transform, this.localBox), PlacementShape::voxelize);
        return template.move(this.center.x, this.center.y, this.center.z);
    }

    /**
     * Anchor center of a placement placed against a struck face, quantized to 1/64.
     *
     * <p>ADR-0003's one formula for every face, offset-aware (issue 36):
     * {@code anchor = hit + n̂·(h_new(n̂) + depth − (R·o_new)·n̂)}, where {@code h_new} is the
     * support of the scaled local box along the normal and {@code R·o_new} its rotated local
     * center offset. The strike point already sits on the target's face plane, so the new
     * box's near face lands exactly on it: {@code (boxCenter − hit)·n̂ = h_new(n̂)}. Only the
     * offset's normal projection is subtracted, so the tangential aim of the anchor is
     * preserved. For the unit cube (zero offset, half extents 0.5) this collapses to
     * {@code hit + n̂·(0.5·scale + depth)}; for an axis-aligned unit box and an axis-aligned
     * face that is exactly {@code hit + n̂·0.5}.
     *
     * <p>{@code depth} (issue 10) pushes (+) or pulls (−) the center along the face normal
     * before quantization; the tangential aim is untouched, so in-plane position only ever
     * changes by re-aiming. Any sub-1/64 depth snaps to the lattice like every other center.
     */
    public static PlacementPos placeAgainst(Hit hit, PlacementTransform transform, LocalBox box, double depth) {
        Vec3 normal = hit.normal();
        Vec3[] axes = axes(transform.rotation());
        double scale = transform.scale();
        double support = support(normal, axes, box.halfExtents().scale(scale));
        Vec3 offset = box.offset().scale(scale);
        double offsetAlongNormal = offset.x * normal.dot(axes[0])
                + offset.y * normal.dot(axes[1])
                + offset.z * normal.dot(axes[2]);
        Vec3 center = hit.location().add(normal.scale(support + depth - offsetAlongNormal));
        return new PlacementPos(quantize(center.x), quantize(center.y), quantize(center.z));
    }

    private static int quantize(double blockCoordinate) {
        return (int) Math.round(blockCoordinate * PlacementPos.UNITS_PER_BLOCK);
    }

    /** Half-extent of the box along a unit world direction. */
    private static double support(Vec3 direction, Vec3[] axes, Vec3 halfExtents) {
        return halfExtents.x * Math.abs(direction.dot(axes[0]))
                + halfExtents.y * Math.abs(direction.dot(axes[1]))
                + halfExtents.z * Math.abs(direction.dot(axes[2]));
    }

    private static Vec3[] axes(PlacementRotation rotation) {
        Quaternionf quaternion = rotation.toQuaternion();
        return new Vec3[] {
            rotate(quaternion, new Vec3(1.0, 0.0, 0.0)),
            rotate(quaternion, new Vec3(0.0, 1.0, 0.0)),
            rotate(quaternion, new Vec3(0.0, 0.0, 1.0))
        };
    }

    /** World center of the oriented box: the anchor plus the rotated, scaled local offset. */
    private Vec3 boxCenter() {
        return this.center
                .add(this.axisX.scale(this.offset.x))
                .add(this.axisY.scale(this.offset.y))
                .add(this.axisZ.scale(this.offset.z));
    }

    private Vec3 extent() {
        return new Vec3(
                this.halfExtents.x * Math.abs(this.axisX.x)
                        + this.halfExtents.y * Math.abs(this.axisY.x)
                        + this.halfExtents.z * Math.abs(this.axisZ.x),
                this.halfExtents.x * Math.abs(this.axisX.y)
                        + this.halfExtents.y * Math.abs(this.axisY.y)
                        + this.halfExtents.z * Math.abs(this.axisZ.y),
                this.halfExtents.x * Math.abs(this.axisX.z)
                        + this.halfExtents.y * Math.abs(this.axisY.z)
                        + this.halfExtents.z * Math.abs(this.axisZ.z));
    }

    private boolean separated(Vec3 axis, Vec3 delta, Vec3 otherRadius, Vec3 halfExtents) {
        double own = support(axis, new Vec3[] {this.axisX, this.axisY, this.axisZ}, halfExtents);
        double other = Math.abs(axis.x) * otherRadius.x
                + Math.abs(axis.y) * otherRadius.y
                + Math.abs(axis.z) * otherRadius.z;
        return Math.abs(axis.dot(delta)) > own + other + EPSILON;
    }

    /**
     * World point in origin-cell local coordinates (Slice 1 contract):
     * {@code 0.5 + R^T(worldPoint - anchor)/scale}. The anchor is the virtual block's cell
     * center, so the unit box maps to [0,1] on every axis and the vanilla block algorithms
     * read the clicked face height and in-cell aim from the result.
     */
    public Vec3 toBlockLocal(Vec3 worldPoint) {
        Vec3 local = this.toLocal(worldPoint.subtract(this.center));
        double scale = this.transform.scale();
        return new Vec3(0.5 + local.x / scale, 0.5 + local.y / scale, 0.5 + local.z / scale);
    }

    /**
     * World normal in placement-local coordinates (Slice 1 contract): {@code R^T(worldNormal)}.
     * A normal carries direction only, so the inverse rotation applies without the inverse scale.
     */
    public Vec3 toLocalNormal(Vec3 worldNormal) {
        return this.toLocal(worldNormal);
    }

    /** Origin-cell local point in world space: {@code anchor + R·(scale·(local - 0.5))}. */
    public Vec3 toBlockWorld(Vec3 localPoint) {
        Vec3 local = localPoint.subtract(0.5, 0.5, 0.5).scale(this.transform.scale());
        return this.center.add(this.fromLocal(local));
    }

    /** Rotates a local direction or velocity without applying the placement's size scale. */
    public Vec3 toWorldDirection(Vec3 localDirection) {
        return this.fromLocal(localDirection);
    }

    private Vec3 fromLocal(Vec3 local) {
        return this.axisX.scale(local.x).add(this.axisY.scale(local.y)).add(this.axisZ.scale(local.z));
    }

    private Vec3 toLocal(Vec3 world) {
        return new Vec3(world.dot(this.axisX), world.dot(this.axisY), world.dot(this.axisZ));
    }

    /** Quaternion rotation in double precision; the float quaternion only carries the angles. */
    private static Vec3 rotate(Quaternionf quaternion, Vec3 vector) {
        double qx = quaternion.x();
        double qy = quaternion.y();
        double qz = quaternion.z();
        double qw = quaternion.w();
        double tx = 2.0 * (qy * vector.z - qz * vector.y);
        double ty = 2.0 * (qz * vector.x - qx * vector.z);
        double tz = 2.0 * (qx * vector.y - qy * vector.x);
        return new Vec3(
                vector.x + qw * tx + qy * tz - qz * ty,
                vector.y + qw * ty + qz * tx - qx * tz,
                vector.z + qw * tz + qx * ty - qy * tx);
    }

    private static VoxelShape voxelize(TemplateKey key) {
        PlacementShape local = of(new PlacementPos(0, 0, 0), key.transform(), key.box());
        Vec3 extent = local.extent();
        Vec3 boxCenter = local.boxCenter();
        double[] lo = {boxCenter.x - extent.x, boxCenter.y - extent.y, boxCenter.z - extent.z};
        double[] hi = {boxCenter.x + extent.x, boxCenter.y + extent.y, boxCenter.z + extent.z};
        int[] min = new int[3];
        int[] max = new int[3];
        for (int axis = 0; axis < 3; axis++) {
            min[axis] = (int) Math.ceil(lo[axis] * VOXELS_PER_BLOCK - 0.5);
            max[axis] = (int) Math.floor(hi[axis] * VOXELS_PER_BLOCK - 0.5);
            if (max[axis] < min[axis]) {
                return Shapes.empty();
            }
        }
        if (key.transform().rotation().isIdentity()) {
            // Every cell of the range is inside an axis-aligned box: one exact box, no sampling.
            return Shapes.create(
                    min[0] / (double) VOXELS_PER_BLOCK,
                    min[1] / (double) VOXELS_PER_BLOCK,
                    min[2] / (double) VOXELS_PER_BLOCK,
                    (max[0] + 1) / (double) VOXELS_PER_BLOCK,
                    (max[1] + 1) / (double) VOXELS_PER_BLOCK,
                    (max[2] + 1) / (double) VOXELS_PER_BLOCK);
        }
        int sizeX = max[0] - min[0] + 1;
        int sizeY = max[1] - min[1] + 1;
        int sizeZ = max[2] - min[2] + 1;
        BitSetDiscreteVoxelShape cells = new BitSetDiscreteVoxelShape(sizeX, sizeY, sizeZ);
        for (int x = min[0]; x <= max[0]; x++) {
            for (int y = min[1]; y <= max[1]; y++) {
                for (int z = min[2]; z <= max[2]; z++) {
                    Vec3 cellCenter = new Vec3(
                            (x + 0.5) / VOXELS_PER_BLOCK,
                            (y + 0.5) / VOXELS_PER_BLOCK,
                            (z + 0.5) / VOXELS_PER_BLOCK);
                    if (local.contains(cellCenter)) {
                        cells.fill(x - min[0], y - min[1], z - min[2]);
                    }
                }
            }
        }
        if (cells.isEmpty()) {
            return Shapes.empty();
        }
        return new VoxelizedShape(cells, coordinates(min[0], sizeX), coordinates(min[1], sizeY), coordinates(min[2], sizeZ));
    }

    private static double canonicalZero(double value) {
        return value == 0.0 ? 0.0 : value;
    }

    private static double[] coordinates(int min, int size) {
        double[] coords = new double[size + 1];
        for (int i = 0; i <= size; i++) {
            coords[i] = (min + i) / (double) VOXELS_PER_BLOCK;
        }
        return coords;
    }

    /** {@link ArrayVoxelShape}'s array constructor is protected; the coords are 1/16 steps around the template origin. */
    private static final class VoxelizedShape extends ArrayVoxelShape {
        private VoxelizedShape(DiscreteVoxelShape cells, double[] xs, double[] ys, double[] zs) {
            super(cells, xs, ys, zs);
        }
    }
}

package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Lighting view of the chunk region that follows a placement's real sub-block geometry.
 * Vanilla tessellation samples light and AO occlusion in the anchor cell's neighborhood;
 * for an offset placement those samples can land inside opaque blocks (light 0, black faces).
 * Queries within one cell of the anchor are remapped per axis to the cells the placement's
 * face planes actually reach; grid-aligned full blocks remap to identity. Corner and edge
 * samples keep their remapped cells even when solid, so vanilla AO darkens contact edges
 * (ground under a side face's bottom corners, walls beside a face) exactly as on a vanilla
 * block (issue 39). Only the base samples of the face currently being tessellated walk out
 * of an opaque cell toward the anchor's open air: the outward-center sample and the anchor
 * sample feed the whole face's base light, and a contact or coexisting solid there would
 * paint the entire drawn face at light 0. If the anchor itself holds a coexisting opaque
 * block, the walk falls back to the anchor's first open neighbor. The face context arrives
 * through {@link #enterFace}: vanilla requests each side's quads immediately before
 * tessellating them, so the model wrapper reports the side at that moment. General-pass
 * quads have no single face context and walk only the anchor. Answers depend on the query
 * position and the current face; vanilla's position-keyed light cache is disabled for the
 * whole placement tessellation, so faces never share stale answers.
 *
 * <p>Transformed placements use the same per-plane rule in world space: each vanilla neighborhood
 * offset becomes a local point just outside the box's face planes, scaled and rotated exactly like
 * the geometry, and resolved to its containing world cell. Corner and edge samples keep solid cells
 * as vanilla AO occluders, so rotated and scaled placements show the same contact gradient as
 * grid-aligned ones (issue 39 rework). Light queries read one uniform face lightmap cell (the
 * entered face's walked base sample): the nearest-filtered lightmap posterizes any per-corner UV
 * gradient into contour bands, and rotated sample spread makes those gradients steeper than
 * vanilla's (issue 39 rework rounds 3-4). Face shade uses the rotated world normal.
 */
final class PlacementLightingRegion implements BlockAndTintGetter {
    /**
     * Float quaternion residue can push a mathematically exact cell-boundary coordinate just
     * below the boundary; nudge samples into the containing cell instead of the neighbor.
     */
    private static final double CELL_EPSILON = 1.0E-6;

    private final BlockAndTintGetter delegate;
    private final PlacementPos center;
    private final PlacementTransform transform;
    private final Quaternionf rotation;
    private final PlacementShape.LocalBox box;
    private final BlockPos anchor;
    private Direction face;

    PlacementLightingRegion(
            BlockAndTintGetter delegate, PlacementPos center, PlacementTransform transform,
            PlacementShape.LocalBox box) {
        this.delegate = delegate;
        this.center = center;
        this.transform = transform;
        this.rotation = transform.toQuaternion();
        this.box = box;
        this.anchor = center.blockPos();
    }

    /** Reports the side vanilla is about to tessellate; null selects the general pass. */
    void enterFace(@Nullable Direction face) {
        this.face = face;
    }

    /**
     * Remaps a sample position inside the anchor's 3x3x3 neighborhood to the cells the
     * box's face planes reach: offset +1 maps to the layer outward of the axis's max face
     * plane, offset -1 to the layer outward of its min face plane; anything farther out
     * passes through unchanged.
     */
    static BlockPos remap(PlacementPos center, PlacementShape.LocalBox box, BlockPos query) {
        int units = PlacementPos.UNITS_PER_BLOCK;
        int ax = Math.floorDiv(center.x(), units);
        int ay = Math.floorDiv(center.y(), units);
        int az = Math.floorDiv(center.z(), units);
        int dx = query.getX() - ax;
        int dy = query.getY() - ay;
        int dz = query.getZ() - az;
        if (!inNeighborhood(dx, dy, dz)) {
            return query;
        }
        return new BlockPos(
                remapAxis(center.x(), box, Direction.Axis.X, ax, dx),
                remapAxis(center.y(), box, Direction.Axis.Y, ay, dy),
                remapAxis(center.z(), box, Direction.Axis.Z, az, dz));
    }

    private static boolean inNeighborhood(int dx, int dy, int dz) {
        return dx >= -1 && dx <= 1 && dy >= -1 && dy <= 1 && dz >= -1 && dz <= 1;
    }

    private static int remapAxis(
            int centerComponent, PlacementShape.LocalBox box, Direction.Axis axis, int anchor, int offset) {
        return offset == 0 ? anchor
                : PlacementFaceCulling.outwardLayer(
                        centerComponent + box.facePlaneOffset(axis, offset), offset);
    }

    /**
     * Sample position for an identity placement: remap to the box's face-plane layers; walk
     * out to the anchor's open air only for the base samples of the face being tessellated
     * (the outward center and the anchor itself), keeping every other solid as a vanilla AO
     * occluder. A null face is the general pass: only the anchor base sample walks.
     */
    static BlockPos identitySample(
            PlacementPos center, PlacementShape.LocalBox box, BlockPos query,
            Predicate<BlockPos> solid, @Nullable Direction face) {
        BlockPos anchor = center.blockPos();
        int dx = query.getX() - anchor.getX();
        int dy = query.getY() - anchor.getY();
        int dz = query.getZ() - anchor.getZ();
        if (!inNeighborhood(dx, dy, dz)) {
            return query;
        }
        BlockPos remapped = remap(center, box, query);
        return isBaseSample(query, anchor, face) ? avoidSolid(remapped, anchor, solid) : remapped;
    }

    /**
     * The base samples of the face being tessellated: the anchor itself and the outward center
     * of that face. Only these feed the whole face's base light and walk out of solids; every
     * other neighborhood sample stays a vanilla AO occluder. A null face is the general pass.
     */
    private static boolean isBaseSample(BlockPos query, BlockPos anchor, @Nullable Direction face) {
        return query.equals(anchor) || (face != null && query.equals(anchor.relative(face)));
    }

    /**
     * Light inside an opaque block is always 0 and would shadow the whole visible face.
     * Walk back toward the anchor cell one axis at a time (X, Y, Z) until the sample leaves
     * the solid. If the anchor itself is solid (a coexisting block), sample its first open
     * direct neighbor in vanilla direction order; a fully enclosed placement stays dark.
     */
    static BlockPos avoidSolid(BlockPos sample, BlockPos anchor, Predicate<BlockPos> solid) {
        if (!solid.test(sample)) {
            return sample;
        }
        int[] c = {sample.getX(), sample.getY(), sample.getZ()};
        int[] a = {anchor.getX(), anchor.getY(), anchor.getZ()};
        for (int i = 0; i < 3; i++) {
            if (c[i] != a[i]) {
                c[i] += Integer.signum(a[i] - c[i]);
                BlockPos stepped = new BlockPos(c[0], c[1], c[2]);
                if (!solid.test(stepped)) {
                    return stepped;
                }
            }
        }
        BlockPos walked = new BlockPos(c[0], c[1], c[2]);
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = anchor.relative(direction);
            if (!solid.test(neighbor)) {
                return neighbor;
            }
        }
        return walked;
    }

    /**
     * Sample position for a transformed placement's AO/state queries: the vanilla neighborhood
     * offset selects the box's face plane on each axis, scaled into world size and nudged 1/32
     * block outward, then rotated exactly like the geometry and resolved to its containing world
     * cell. Corner and edge samples keep their world cell even when solid, so vanilla AO darkens
     * contact edges exactly as on grid-aligned placements; only the base samples of the face being
     * tessellated walk out of a solid toward the anchor's open air ({@link #avoidSolid}), preserving
     * the contact and coexisting-block fixes. Farther queries pass through unchanged. The caller
     * hoists the rotation: one quaternion serves every sample of a placement bake.
     */
    static BlockPos transformedSample(
            PlacementPos center, Quaternionf rotation, float scale, PlacementShape.LocalBox box,
            BlockPos query, Predicate<BlockPos> solid, @Nullable Direction face) {
        BlockPos cell = transformedCell(center, rotation, scale, box, query);
        if (cell == null) {
            return query;
        }
        BlockPos anchor = center.blockPos();
        return isBaseSample(query, anchor, face) ? avoidSolid(cell, anchor, solid) : cell;
    }

    /**
     * Light-query variant of {@link #transformedSample}: the whole face reads ONE lightmap cell —
     * the entered face's base sample, walked out of contact solids. The lightmap texture is
     * nearest-filtered, so any per-corner lightmap UV gradient posterizes into sharp contour bands;
     * rotated sample points spread over world cells with a wider light spread than vanilla's
     * axis-hugging corners, making the bands visible (issue 39 rework rounds 3-4). A uniform face
     * lightmap leaves the contact gradient to the AO shade multiplier, which interpolates smoothly
     * exactly like vanilla's. Queries outside the neighborhood, or without a face context, keep
     * the per-sample walk.
     */
    static BlockPos transformedLightSample(
            PlacementPos center, Quaternionf rotation, float scale, PlacementShape.LocalBox box,
            BlockPos query, Predicate<BlockPos> solid, @Nullable Direction face) {
        BlockPos anchor = center.blockPos();
        int dx = query.getX() - anchor.getX();
        int dy = query.getY() - anchor.getY();
        int dz = query.getZ() - anchor.getZ();
        if (!inNeighborhood(dx, dy, dz)) {
            return query;
        }
        if (face == null) {
            BlockPos cell = transformedCell(center, rotation, scale, box, query);
            return avoidSolid(cell, anchor, solid);
        }
        BlockPos base = transformedCell(center, rotation, scale, box, anchor.relative(face));
        return avoidSolid(base, anchor, solid);
    }

    /** The rotated world cell of a neighborhood query, or null outside the 3x3x3 neighborhood. */
    @Nullable
    private static BlockPos transformedCell(
            PlacementPos center, Quaternionf rotation, float scale, PlacementShape.LocalBox box,
            BlockPos query) {
        BlockPos anchor = center.blockPos();
        int dx = query.getX() - anchor.getX();
        int dy = query.getY() - anchor.getY();
        int dz = query.getZ() - anchor.getZ();
        if (!inNeighborhood(dx, dy, dz)) {
            return null;
        }
        Vector3f local = new Vector3f(
                (float) samplePlaneOffset(box, Direction.Axis.X, dx, scale),
                (float) samplePlaneOffset(box, Direction.Axis.Y, dy, scale),
                (float) samplePlaneOffset(box, Direction.Axis.Z, dz, scale));
        Vector3f world = rotation.transform(local);
        return BlockPos.containing(
                center.blockX() + world.x + CELL_EPSILON,
                center.blockY() + world.y + CELL_EPSILON,
                center.blockZ() + world.z + CELL_EPSILON);
    }

    /**
     * Sample displacement from the center along one axis, in world blocks: offset 0 stays on
     * the center plane; offset +/-1 sits 1/32 block outside the scaled face plane. The nudge is
     * a constant world-space epsilon, not scaled, so an identity rotation resolves to the same
     * outward layer as the identity remap at any scale.
     */
    private static double samplePlaneOffset(
            PlacementShape.LocalBox box, Direction.Axis axis, int offset, double scale) {
        if (offset == 0) {
            return 0.0;
        }
        return box.facePlaneOffset(axis, offset) * scale / PlacementPos.UNITS_PER_BLOCK
                + offset * (1.0 / 32.0);
    }

    /** The face normal in world space, for shade queries on rotated faces. */
    static float[] rotatedNormal(PlacementTransform transform, Direction face) {
        Vector3f normal = transform.toQuaternion().transform(
                new Vector3f(face.getStepX(), face.getStepY(), face.getStepZ()));
        return new float[] {normal.x, normal.y, normal.z};
    }

    private BlockPos samplePos(BlockPos query) {
        if (!this.transform.isIdentity()) {
            return transformedSample(
                    this.center, this.rotation, this.transform.scale(), this.box, query, this::isSolid, this.face);
        }
        return identitySample(this.center, this.box, query, this::isSolid, this.face);
    }

    private BlockPos lightSamplePos(BlockPos query) {
        if (!this.transform.isIdentity()) {
            return transformedLightSample(
                    this.center, this.rotation, this.transform.scale(), this.box, query, this::isSolid, this.face);
        }
        return identitySample(this.center, this.box, query, this::isSolid, this.face);
    }

    private boolean isSolid(BlockPos pos) {
        return this.delegate.getBlockState(pos).isSolidRender(this.delegate, pos);
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return this.delegate.getBlockState(samplePos(pos));
    }

    @Override
    public int getBrightness(LightLayer lightType, BlockPos pos) {
        return this.delegate.getBrightness(lightType, lightSamplePos(pos));
    }

    @Override
    public int getRawBrightness(BlockPos pos, int amount) {
        return this.delegate.getRawBrightness(lightSamplePos(pos), amount);
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return this.delegate.getBlockEntity(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return this.delegate.getFluidState(pos);
    }

    @Override
    public float getShade(Direction direction, boolean shade) {
        if (this.transform.isIdentity()) {
            return this.delegate.getShade(direction, shade);
        }
        float[] normal = rotatedNormal(this.transform, direction);
        return this.delegate.getShade(normal[0], normal[1], normal[2], shade);
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return this.delegate.getLightEngine();
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver colorResolver) {
        return this.delegate.getBlockTint(pos, colorResolver);
    }

    @Override
    public int getHeight() {
        return this.delegate.getHeight();
    }

    @Override
    public int getMinBuildHeight() {
        return this.delegate.getMinBuildHeight();
    }
}

package com.youthxin.placefree.placement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

/**
 * The measured item model geometry (spec Q24): per-axis half extents in world units around the
 * placement anchor, the model-to-world unit factor and the model's pick-quad grid in centered
 * local block units. The local item model engine measures the model and draws it with the same
 * numbers, so picking, collision and chunk baking share one stored snapshot instead of
 * re-measuring the client model on every pick.
 *
 * <p>The unit factor is kept so the stored snapshot can draw the item exactly like it collides:
 * {@code ItemGeometry.box()} is the local collision box, and {@code unit * transform.scale()} is
 * the pose scale the model was measured at. A resource reload may measure a different unit or
 * quad set; the stored snapshot wins so collision and picking never drift from the drawn model
 * within one save. Two-argument construction and legacy snapshots keep an empty quad grid, on
 * which callers fall back to the box.
 *
 * <p>Invariants enforced by {@link #isValid()} (and thus {@link #sanitize} and {@link #read}):
 * {@code halfExtents} are positive finite per-axis values at most {@link #MAX_HALF_EXTENT} and
 * bound only the coarse collision/physics box; {@code pickQuads} holds at most {@link #MAX_PICK_QUADS}
 * non-null quads whose four vertices are finite and per-axis bounded by {@code |v| <= MAX_HALF_EXTENT}
 * around the anchor. Pick quad vertices are deliberately NOT required to lie inside
 * {@code halfExtents}: the model engine measures the box from bounds while quads come from the
 * scaled draw capture, so float rounding or model heuristics can put a vertex outside
 * {@code halfExtents}. Such snapshots stay valid and pick prefiltering bounds the quads themselves
 * via {@link PlacementShape#intersectsPick}.
 */
public record ItemGeometry(Vec3 halfExtents, float unit, List<PickQuad> pickQuads, int revision) {
    /** The largest half extent a measured item model can produce (the longest side is capped at 0.5). */
    public static final double MAX_HALF_EXTENT = Math.nextDown(0.5001F);
    /** The largest unit factor accepted from the wire or the save. */
    public static final float MAX_UNIT = 4.0F;
    /** The largest pick-quad grid size stored on a snapshot, bounding raycast and NBT cost. */
    public static final int MAX_PICK_QUADS = 128;
    /** Pre-alpha snapshot: pick quads are unfiltered model quads and callers may re-measure. */
    public static final int LEGACY_REVISION = 0;
    /** Alpha-mask snapshot: pick quads were generated with the alpha mask. */
    public static final int ALPHA_REVISION = 1;
    /** The revision produced by the current measurement engine. */
    public static final int CURRENT_REVISION = ALPHA_REVISION;

    /** Four corners of one pickable model quad in centered local block units. */
    public record PickQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d) {
    }

    /** A measured box without a pick-quad grid (legacy snapshot). */
    public ItemGeometry(Vec3 halfExtents, float unit) {
        this(halfExtents, unit, List.of());
    }

    /** A legacy-revision snapshot with an explicit pick-quad grid. */
    public ItemGeometry(Vec3 halfExtents, float unit, List<PickQuad> pickQuads) {
        this(halfExtents, unit, pickQuads, LEGACY_REVISION);
    }

    public ItemGeometry {
        pickQuads = pickQuads == null
                ? null
                : Collections.unmodifiableList(new ArrayList<>(pickQuads));
    }

    /** A copy of this snapshot stamped with the given geometry revision. */
    public ItemGeometry withRevision(int revision) {
        return new ItemGeometry(this.halfExtents, this.unit, this.pickQuads, revision);
    }

    /** The centered local box this geometry collides with. */
    public PlacementShape.LocalBox box() {
        return new PlacementShape.LocalBox(this.halfExtents, Vec3.ZERO);
    }

    /** Whether the box, unit, revision and every pick quad are finite, positive and within their bounds. */
    public boolean isValid() {
        return this.halfExtents != null
                && isAxis(this.halfExtents.x)
                && isAxis(this.halfExtents.y)
                && isAxis(this.halfExtents.z)
                && Float.isFinite(this.unit)
                && this.unit > 0.0F
                && this.unit <= MAX_UNIT
                && (this.revision == LEGACY_REVISION || this.revision == ALPHA_REVISION)
                && isValidPickGrid(this.pickQuads);
    }

    private static boolean isAxis(double value) {
        return Double.isFinite(value) && value > 0.0 && value <= MAX_HALF_EXTENT;
    }

    private static boolean isValidPickGrid(@Nullable List<PickQuad> quads) {
        if (quads == null || quads.size() > MAX_PICK_QUADS) {
            return false;
        }
        for (PickQuad quad : quads) {
            if (quad == null || !isVertex(quad.a()) || !isVertex(quad.b())
                    || !isVertex(quad.c()) || !isVertex(quad.d())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isVertex(@Nullable Vec3 vertex) {
        return vertex != null
                && Double.isFinite(vertex.x) && Double.isFinite(vertex.y) && Double.isFinite(vertex.z)
                && Math.abs(vertex.x) <= MAX_HALF_EXTENT
                && Math.abs(vertex.y) <= MAX_HALF_EXTENT
                && Math.abs(vertex.z) <= MAX_HALF_EXTENT;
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
        buffer.writeVarInt(this.revision);
        List<PickQuad> quads = this.pickQuads == null ? List.of() : this.pickQuads;
        buffer.writeVarInt(quads.size());
        for (PickQuad quad : quads) {
            writeVec(buffer, quad.a());
            writeVec(buffer, quad.b());
            writeVec(buffer, quad.c());
            writeVec(buffer, quad.d());
        }
    }

    @Nullable
    public static ItemGeometry read(RegistryFriendlyByteBuf buffer) {
        Vec3 halfExtents = new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
        float unit = buffer.readFloat();
        int revision = buffer.readVarInt();
        if (revision != LEGACY_REVISION && revision != ALPHA_REVISION) {
            throw new IllegalArgumentException("Invalid item geometry revision on the wire: " + revision);
        }
        int count = buffer.readVarInt();
        if (count < 0 || count > MAX_PICK_QUADS) {
            throw new IllegalArgumentException("Invalid pick quad count on the wire: " + count);
        }
        List<PickQuad> quads = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            quads.add(new PickQuad(readVec(buffer), readVec(buffer), readVec(buffer), readVec(buffer)));
        }
        return sanitize(new ItemGeometry(halfExtents, unit, quads, revision));
    }

    private static void writeVec(RegistryFriendlyByteBuf buffer, Vec3 v) {
        buffer.writeFloat((float) v.x);
        buffer.writeFloat((float) v.y);
        buffer.writeFloat((float) v.z);
    }

    private static Vec3 readVec(RegistryFriendlyByteBuf buffer) {
        return new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
    }
}

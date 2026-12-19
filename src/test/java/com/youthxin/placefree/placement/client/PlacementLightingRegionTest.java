package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class PlacementLightingRegionTest {
    private static final PlacementShape.LocalBox UNIT_CUBE = PlacementShape.LocalBox.UNIT_CUBE;
    private static final PlacementShape.LocalBox BOTTOM_SLAB_BOX =
            new PlacementShape.LocalBox(new Vec3(0.5, 0.25, 0.5), new Vec3(0.0, -0.25, 0.0));
    private static final PlacementShape.LocalBox TOP_SLAB_BOX =
            new PlacementShape.LocalBox(new Vec3(0.5, 0.25, 0.5), new Vec3(0.0, 0.25, 0.0));
    /** Fence-like tall box (issue 38): top plane one full cell above the anchor center. */
    private static final PlacementShape.LocalBox TALL_BOX =
            new PlacementShape.LocalBox(new Vec3(0.125, 0.75, 0.125), new Vec3(0.0, 0.25, 0.0));
    /** Lantern-like small box (issue 38): top plane 1/16 above the anchor center. */
    private static final PlacementShape.LocalBox SMALL_BOX =
            new PlacementShape.LocalBox(new Vec3(0.1875, 0.28125, 0.1875), new Vec3(0.0, -0.21875, 0.0));
    /** Floor-button box (issue 38): 2px high, top plane 6/16 below the anchor center. */
    private static final PlacementShape.LocalBox BUTTON_BOX =
            new PlacementShape.LocalBox(new Vec3(0.1875, 0.0625, 0.125), new Vec3(0.0, -0.4375, 0.0));

    @Test
    void gridAlignedSamplingIsIdentity() {
        PlacementPos aligned = new PlacementPos(32, 32, 32);
        for (BlockPos query : new BlockPos[] {
                new BlockPos(0, 0, 0), new BlockPos(1, 0, 0), new BlockPos(-1, 0, 0),
                new BlockPos(0, 1, 0), new BlockPos(0, 0, -1), new BlockPos(1, 1, 1)}) {
            assertEquals(query, PlacementLightingRegion.remap(aligned, UNIT_CUBE, query));
        }
    }

    @Test
    void westOffsetShiftsPositiveXSamplesIntoTheAnchorCell() {
        // East face plane at 13/16 inside the anchor cell: light east of the anchor must
        // come from the anchor cell's air, not from inside a block in the next cell.
        PlacementPos offset = new PlacementPos(20, 32, 32);
        assertEquals(new BlockPos(0, 0, 0), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(1, 0, 0)));
        assertEquals(new BlockPos(0, 1, -1), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(1, 1, -1)));
        assertEquals(new BlockPos(-1, 0, 0), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(-1, 0, 0)));
        assertEquals(new BlockPos(0, 0, 0), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(0, 0, 0)));
    }

    @Test
    void eastOffsetShiftsNegativeXSamplesIntoTheAnchorCell() {
        PlacementPos offset = new PlacementPos(44, 32, 32);
        assertEquals(new BlockPos(0, 0, 0), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(-1, 0, 0)));
        assertEquals(new BlockPos(1, 0, 0), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(1, 0, 0)));
    }

    @Test
    void queriesOutsideTheNeighborhoodPassThrough() {
        PlacementPos offset = new PlacementPos(20, 32, 32);
        assertEquals(new BlockPos(2, 0, 0), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(2, 0, 0)));
        assertEquals(new BlockPos(1, 2, 0), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(1, 2, 0)));
    }

    @Test
    void remapResolvesAtNegativeCoordinates() {
        PlacementPos aligned = new PlacementPos(-32, -32, -32);
        assertEquals(new BlockPos(0, -1, -1), PlacementLightingRegion.remap(aligned, UNIT_CUBE, new BlockPos(0, -1, -1)));
        assertEquals(new BlockPos(-2, -1, -1), PlacementLightingRegion.remap(aligned, UNIT_CUBE, new BlockPos(-2, -1, -1)));
        // Anchor (-1,-1,-1), center 3/16 west of its center.
        PlacementPos offset = new PlacementPos(-44, -32, -32);
        assertEquals(new BlockPos(-1, -1, -1), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(0, -1, -1)));
        assertEquals(new BlockPos(-2, -1, -1), PlacementLightingRegion.remap(offset, UNIT_CUBE, new BlockPos(-2, -1, -1)));
    }

    @Test
    void solidSamplesWalkBackTowardTheAnchor() {
        BlockPos anchor = new BlockPos(0, 0, 0);
        // Non-solid samples pass through.
        assertEquals(new BlockPos(0, 0, 1),
                PlacementLightingRegion.avoidSolid(new BlockPos(0, 0, 1), anchor, pos -> false));
        // Buried sample: step back along Z into the anchor's air.
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.avoidSolid(new BlockPos(0, 0, 1), anchor, pos -> pos.equals(new BlockPos(0, 0, 1))));
        // Walk order X, Y, Z: intermediate cells may still be solid.
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.avoidSolid(new BlockPos(1, 1, 1), anchor, pos -> !pos.equals(anchor)));
        // Fully enclosed: ends at the anchor even if solid.
        assertEquals(anchor, PlacementLightingRegion.avoidSolid(new BlockPos(1, 1, 1), anchor, pos -> true));
    }

    @Test
    void solidAvoidanceResolvesAtNegativeCoordinates() {
        BlockPos anchor = new BlockPos(-288, 66, 49);
        BlockPos buried = new BlockPos(-288, 66, 50);
        assertEquals(new BlockPos(-288, 66, 49),
                PlacementLightingRegion.avoidSolid(buried, anchor, pos -> pos.equals(buried)));
    }

    @Test
    void contactFaceCenterWalksOutToTheAnchorAir() {
        // Bottom slab flush against a west wall: the west face stays drawn where the wall does
        // not cover it; its base light sample (the outward face center) must not read the wall's
        // light 0, or the whole exposed survivor shades black (issue 37, b60c763).
        PlacementPos center = new PlacementPos(32, 32, 32);
        Predicate<BlockPos> wall = pos -> pos.getX() == -1 && pos.getY() == 0;
        assertEquals(new BlockPos(0, 0, 0), PlacementLightingRegion.identitySample(
                center, BOTTOM_SLAB_BOX, new BlockPos(-1, 0, 0), wall, Direction.WEST));
    }

    @Test
    void contactCornerSamplesKeepTheirSolidForTheAoGradient() {
        // Issue 39: only the face's own base samples walk out. Corner/edge occluders stay
        // solid so vanilla AO darkens the contact edge and brightens away from it, exactly as
        // on a vanilla block; walking them out (b60c763) flattened the whole face.
        PlacementPos center = new PlacementPos(32, 32, 32);
        Predicate<BlockPos> wall = pos -> pos.getX() == -1 && pos.getY() == 0;
        assertEquals(new BlockPos(-1, 0, -1), PlacementLightingRegion.identitySample(
                center, BOTTOM_SLAB_BOX, new BlockPos(-1, 0, -1), wall, Direction.WEST));
    }

    @Test
    void groundContactCornersStaySolidWhileUpperSamplesStayAir() {
        // Issue 39: a full block standing on ground. The north face's bottom corner samples
        // the ground cell and must keep it (vanilla AO darkens the contact edge); the upper
        // corner stays air. Neither is a base sample, so nothing walks and the gradient
        // survives.
        PlacementPos center = new PlacementPos(32, 96, 32); // anchor (0,1,0)
        Predicate<BlockPos> ground = pos -> pos.getY() == 0;
        BlockPos bottomCorner = new BlockPos(0, 0, -1);
        assertEquals(bottomCorner, PlacementLightingRegion.identitySample(
                center, UNIT_CUBE, bottomCorner, ground, Direction.NORTH));
        assertEquals(new BlockPos(0, 2, -1), PlacementLightingRegion.identitySample(
                center, UNIT_CUBE, new BlockPos(0, 2, -1), ground, Direction.NORTH));
    }

    @Test
    void faceBaseWalkDoesNotStealAnAdjacentFacesCornerAo() {
        // Issue 39 review finding: a bottom slab offset half a cell north, west face partially
        // exposed against a full wall block at (-1,0,0). The wall cell is the west face's base
        // sample AND the top face's west corner sample (vanilla lists slab tops in the general
        // pass). The walk is keyed to the face being tessellated, so the top face keeps its
        // vanilla wall-edge AO while the west face's base reads open air.
        PlacementPos center = new PlacementPos(32, 32, 0); // anchor (0,0,0), box z in [-8,8]
        Predicate<BlockPos> wall = pos -> pos.equals(new BlockPos(-1, 0, 0));
        BlockPos wallCell = new BlockPos(-1, 0, 0);
        assertEquals(new BlockPos(0, 0, 0), PlacementLightingRegion.identitySample(
                center, BOTTOM_SLAB_BOX, wallCell, wall, Direction.WEST));
        assertEquals(wallCell, PlacementLightingRegion.identitySample(
                center, BOTTOM_SLAB_BOX, wallCell, wall, Direction.UP));
        assertEquals(wallCell, PlacementLightingRegion.identitySample(
                center, BOTTOM_SLAB_BOX, wallCell, wall, null));
    }

    @Test
    void offsetFaceCenterInACoexistingSolidFallsBackToOpenAir() {
        // Coexisting-block regression at the identity seam: center 3/16 west of the anchor
        // center puts the east face plane inside the anchor cell; a coexisting block there
        // makes the remapped base sample the solid anchor, which falls back to the anchor's
        // first open direct neighbor (vanilla DOWN-first order).
        PlacementPos center = new PlacementPos(20, 32, 32);
        BlockPos anchor = new BlockPos(0, 0, 0);
        Predicate<BlockPos> solid = pos -> pos.equals(anchor);
        assertEquals(new BlockPos(0, -1, 0), PlacementLightingRegion.identitySample(
                center, UNIT_CUBE, new BlockPos(1, 0, 0), solid, Direction.EAST));
    }

    @Test
    void generalPassWalksOnlyTheCoexistingAnchor() {
        // General-pass quads carry no single face context: only the anchor base sample (the
        // bit-0-false blockpos) walks out of a coexisting solid; every other solid stays as a
        // vanilla AO occluder.
        PlacementPos center = new PlacementPos(32, 32, 32);
        BlockPos anchor = new BlockPos(0, 0, 0);
        assertEquals(new BlockPos(0, -1, 0), PlacementLightingRegion.identitySample(
                center, UNIT_CUBE, anchor, pos -> pos.equals(anchor), null));
        Predicate<BlockPos> wall = pos -> pos.equals(new BlockPos(-1, 0, 0));
        assertEquals(new BlockPos(-1, 0, 0), PlacementLightingRegion.identitySample(
                center, UNIT_CUBE, new BlockPos(-1, 0, 0), wall, null));
    }

    @Test
    void solidAnchorFallsBackToItsFirstOpenNeighbor() {
        BlockPos anchor = new BlockPos(0, 0, 0);
        // Coexisting block in the anchor cell: the remapped sample is the anchor itself.
        assertEquals(new BlockPos(0, -1, 0),
                PlacementLightingRegion.avoidSolid(anchor, anchor, pos -> pos.equals(anchor)));
        // The scan skips solid neighbors: DOWN solid, UP open.
        assertEquals(new BlockPos(0, 1, 0),
                PlacementLightingRegion.avoidSolid(anchor, anchor,
                        pos -> pos.equals(anchor) || pos.equals(new BlockPos(0, -1, 0))));
        // A walk that ends at a solid anchor uses the same fallback.
        assertEquals(new BlockPos(0, -1, 0),
                PlacementLightingRegion.avoidSolid(new BlockPos(1, 0, 0), anchor,
                        pos -> pos.equals(anchor) || pos.equals(new BlockPos(1, 0, 0))));
        // Fully enclosed: no open neighbor, stays dark at the anchor.
        assertEquals(anchor, PlacementLightingRegion.avoidSolid(anchor, anchor, pos -> true));
    }

    @Test
    void rotatedGroundContactCornersStaySolidWhileUpperSamplesStayAir() {
        // Issue 39 rework: a yaw-45 full block standing on ground. The north face's bottom
        // corner sample must resolve to the ground cell below the rotated corner and keep it
        // (vanilla AO darkens the contact edge); the upper corner stays air. Flattening every
        // sample to the anchor (the issue-35 rotatedSample) erased the gradient.
        PlacementPos center = new PlacementPos(32, 96, 32); // anchor (0,1,0)
        PlacementTransform yaw45 = new PlacementTransform(new PlacementRotation(0, 45, 0), 1.0F);
        Predicate<BlockPos> ground = pos -> pos.getY() == 0;
        assertEquals(new BlockPos(0, 0, 0), transformedSample(
                center, yaw45, UNIT_CUBE, new BlockPos(0, 0, -1), ground, Direction.NORTH));
        assertEquals(new BlockPos(0, 2, 0), transformedSample(
                center, yaw45, UNIT_CUBE, new BlockPos(0, 2, -1), ground, Direction.NORTH));
    }

    @Test
    void rotatedContactFaceBaseWalksOutToTheAnchorAir() {
        // Issue 35 preserved: a yaw-45 underside resting on a support samples the solid support
        // as its base; only that base sample walks out to the anchor's air, never light 0.
        PlacementPos center = new PlacementPos(32, 96, 32);
        BlockPos anchor = center.blockPos();
        PlacementTransform yaw45 = new PlacementTransform(new PlacementRotation(0, 45, 0), 1.0F);
        Predicate<BlockPos> solid = pos -> pos.equals(anchor.below());
        assertEquals(anchor, transformedSample(
                center, yaw45, UNIT_CUBE, anchor.below(), solid, Direction.DOWN));
    }

    @Test
    void rotatedSolidAnchorFallsBackToItsFirstOpenNeighbor() {
        // Overlap case: the anchor cell itself holds a coexisting opaque block; the general-pass
        // anchor base sample must come from the first open direct neighbor, never inside solid.
        PlacementPos center = new PlacementPos(32, 32, 32);
        BlockPos anchor = center.blockPos();
        PlacementTransform yaw45 = new PlacementTransform(new PlacementRotation(0, 45, 0), 1.0F);
        Predicate<BlockPos> solid = pos -> pos.equals(anchor) || pos.equals(anchor.below());
        assertEquals(anchor.above(), transformedSample(
                center, yaw45, UNIT_CUBE, anchor, solid, null));
    }

    @Test
    void rotatedQueriesOutsideTheNeighborhoodPassThrough() {
        PlacementPos center = new PlacementPos(32, 96, 32);
        PlacementTransform yaw45 = new PlacementTransform(new PlacementRotation(0, 45, 0), 1.0F);
        BlockPos far = center.blockPos().offset(2, 2, 2);
        assertEquals(far, transformedSample(
                center, yaw45, UNIT_CUBE, far, pos -> true, null));
    }

    @Test
    void rotatedWallContactCornerKeepsSolidWhileBaseWalksOut() {
        // Yaw-90 turns the model north face to world west, flush against a wall column at x=-1.
        // The face's base sample lands in the wall and walks out to the anchor air (no black
        // face, issue 37); the west corner sample keeps its wall cell for the AO gradient.
        PlacementPos center = new PlacementPos(32, 32, 32);
        BlockPos anchor = center.blockPos();
        PlacementTransform yaw90 = new PlacementTransform(new PlacementRotation(0, 90, 0), 1.0F);
        Predicate<BlockPos> wall = pos -> pos.getX() == -1;
        assertEquals(anchor, transformedSample(
                center, yaw90, UNIT_CUBE, anchor.north(), wall, Direction.NORTH));
        assertEquals(new BlockPos(-1, 0, 1), transformedSample(
                center, yaw90, UNIT_CUBE, new BlockPos(-1, 0, -1), wall, Direction.NORTH));
    }

    @Test
    void rotatedScaledPlacementSamplesFollowTheScaledPlanes() {
        // Scale 2 resting on ground: the bottom plane reaches a full block below the center.
        // The underside base walks out of the ground to the first open cell; a bottom corner
        // keeps its ground cell for AO.
        PlacementPos center = new PlacementPos(32, 64, 32); // world (0.5,1.0,0.5), anchor (0,1,0)
        BlockPos anchor = center.blockPos();
        PlacementTransform big = new PlacementTransform(PlacementRotation.IDENTITY, 2.0F);
        Predicate<BlockPos> ground = pos -> pos.getY() == -1;
        assertEquals(new BlockPos(0, 0, 0), transformedSample(
                center, big, UNIT_CUBE, anchor.below(), ground, Direction.DOWN));
        assertEquals(new BlockPos(1, -1, 0), transformedSample(
                center, big, UNIT_CUBE, new BlockPos(1, 0, 0), ground, Direction.DOWN));
    }

    @Test
    void rotatedGridBoundarySampleResolvesToTheContainingCell() {
        // Center exactly on a cell boundary (x=0) with a yaw-90 rotation: the rotated sample
        // point's x component is mathematically zero, and float quaternion residue must not
        // flip it into the neighboring cell (spurious AO from a wall that is not there).
        PlacementPos center = new PlacementPos(0, 32, 32); // world (0,0.5,0.5), anchor (0,0,0)
        PlacementTransform yaw90 = new PlacementTransform(new PlacementRotation(0, 90, 0), 1.0F);
        assertEquals(new BlockPos(0, 0, -1), transformedSample(
                center, yaw90, UNIT_CUBE, new BlockPos(1, 0, 0), pos -> false, Direction.EAST));
    }

    @Test
    void identityRotationTransformedSamplesMatchTheIdentityRemap() {
        // The transformed path generalizes the identity remap: with an identity rotation the
        // two must agree cell-for-cell over the whole neighborhood, for every face context,
        // box and solid layout (pins the constant outward nudge against outwardLayer).
        PlacementShape.LocalBox offsetBox = new PlacementShape.LocalBox(
                new Vec3(0.5, 0.5, 0.5), new Vec3(-0.375, 0.1875, -0.25));
        Predicate<BlockPos> ground = pos -> pos.getY() == 0;
        Predicate<BlockPos> coexisting = pos -> pos.equals(new BlockPos(0, 1, 0));
        for (PlacementPos center : new PlacementPos[] {
                new PlacementPos(32, 96, 32), new PlacementPos(32, 32, 32), new PlacementPos(60, 80, 12)}) {
            for (PlacementShape.LocalBox box : new PlacementShape.LocalBox[] {
                    UNIT_CUBE, BOTTOM_SLAB_BOX, offsetBox}) {
                for (Direction face : new Direction[] {null, Direction.NORTH, Direction.DOWN, Direction.UP}) {
                    BlockPos anchor = center.blockPos();
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dy = -1; dy <= 1; dy++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                BlockPos query = anchor.offset(dx, dy, dz);
                                for (int s = 0; s < 2; s++) {
                                    Predicate<BlockPos> solid = s == 0 ? ground : coexisting;
                                    assertEquals(
                                            PlacementLightingRegion.identitySample(center, box, query, solid, face),
                                            transformedSample(center, PlacementTransform.IDENTITY, box, query, solid, face),
                                            () -> "query " + query + " face " + face + " center " + center);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void rotatedShadeNormalFollowsTheWorldOrientation() {
        PlacementTransform yaw = new PlacementTransform(new PlacementRotation(0, 90, 0), 1.0F);
        float[] east = PlacementLightingRegion.rotatedNormal(yaw, Direction.EAST);
        assertEquals(0.0F, east[0], 1e-5F);
        assertEquals(0.0F, east[1], 1e-5F);
        assertEquals(-1.0F, east[2], 1e-5F);
        PlacementTransform pitch = new PlacementTransform(new PlacementRotation(45, 0, 0), 1.0F);
        float[] down = PlacementLightingRegion.rotatedNormal(pitch, Direction.DOWN);
        assertEquals(0.0F, down[0], 1e-5F);
        assertEquals(-Math.sqrt(0.5), down[1], 1e-5);
        assertEquals(-Math.sqrt(0.5), down[2], 1e-5);
        float[] up = PlacementLightingRegion.rotatedNormal(PlacementTransform.IDENTITY, Direction.UP);
        assertEquals(1.0F, up[1], 1e-5F);
    }

    @Test
    void bottomSlabRemapPullsUpperSamplesIntoTheAnchorCell() {
        PlacementPos center = new PlacementPos(32, 32, 32);
        // Top plane at y=8: the cell above remaps into the anchor; below and east are unchanged.
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.remap(center, BOTTOM_SLAB_BOX, new BlockPos(0, 1, 0)));
        assertEquals(new BlockPos(0, -1, 0),
                PlacementLightingRegion.remap(center, BOTTOM_SLAB_BOX, new BlockPos(0, -1, 0)));
        assertEquals(new BlockPos(1, 0, 0),
                PlacementLightingRegion.remap(center, BOTTOM_SLAB_BOX, new BlockPos(1, 0, 0)));
    }

    @Test
    void topSlabRemapPullsLowerSamplesIntoTheAnchorCell() {
        PlacementPos center = new PlacementPos(32, 32, 32);
        // Bottom plane at y=8: the cell below remaps into the anchor; above is unchanged.
        assertEquals(new BlockPos(0, 1, 0),
                PlacementLightingRegion.remap(center, TOP_SLAB_BOX, new BlockPos(0, 1, 0)));
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.remap(center, TOP_SLAB_BOX, new BlockPos(0, -1, 0)));
    }

    @Test
    void rotatedCornerLightReadsTheWalkedBaseCellWhileAoKeepsContactSolid() {
        // Issue 39 rework rounds 3-4: yaw-45 block on ground. The AO path keeps the ground cell at
        // the bottom corner (smooth vanilla contact gradient); the light path reads the face's
        // walked base cell so the nearest-filtered lightmap stays uniform and cannot posterize.
        PlacementPos center = new PlacementPos(32, 96, 32); // anchor (0,1,0)
        PlacementTransform yaw45 = new PlacementTransform(new PlacementRotation(0, 45, 0), 1.0F);
        Predicate<BlockPos> ground = pos -> pos.getY() == 0;
        BlockPos bottomCorner = new BlockPos(0, 0, -1);
        assertEquals(new BlockPos(0, 0, 0), transformedSample(
                center, yaw45, UNIT_CUBE, bottomCorner, ground, Direction.NORTH));
        assertEquals(center.blockPos(), PlacementLightingRegion.transformedLightSample(
                center, yaw45.toQuaternion(), yaw45.scale(), UNIT_CUBE, bottomCorner, ground, Direction.NORTH));
    }

    @Test
    void rotatedFaceLightmapIsUniformAcrossTheNeighborhood() {
        // Every in-neighborhood light query of a face resolves to the same walked base cell, even
        // when the per-sample cells differ and carry different light: a per-corner UV gradient is
        // exactly what the nearest-filtered lightmap turns into contour bands.
        PlacementPos center = new PlacementPos(32, 32, 32);
        PlacementTransform yaw45 = new PlacementTransform(new PlacementRotation(0, 45, 0), 1.0F);
        Predicate<BlockPos> none = pos -> false;
        BlockPos base = PlacementLightingRegion.transformedLightSample(
                center, yaw45.toQuaternion(), yaw45.scale(), UNIT_CUBE,
                center.blockPos().relative(Direction.NORTH), none, Direction.NORTH);
        for (BlockPos query : new BlockPos[] {
                new BlockPos(-1, -1, -1), new BlockPos(1, 1, -1), new BlockPos(0, 0, -1),
                new BlockPos(-1, 0, -1), new BlockPos(0, 1, -1)}) {
            assertEquals(base, PlacementLightingRegion.transformedLightSample(
                    center, yaw45.toQuaternion(), yaw45.scale(), UNIT_CUBE, query, none, Direction.NORTH));
        }
        // Without a face context the per-sample walk still applies; far queries pass through.
        PlacementTransform yaw90 = new PlacementTransform(new PlacementRotation(0, 90, 0), 1.0F);
        Predicate<BlockPos> wall = pos -> pos.getX() == -1;
        assertEquals(new BlockPos(0, 0, 1), PlacementLightingRegion.transformedLightSample(
                center, yaw90.toQuaternion(), yaw90.scale(), UNIT_CUBE, new BlockPos(-1, 0, -1), wall, null));
        BlockPos far = center.blockPos().offset(2, 0, 0);
        assertEquals(far, PlacementLightingRegion.transformedLightSample(
                center, yaw90.toQuaternion(), yaw90.scale(), UNIT_CUBE, far, pos -> true, Direction.NORTH));
    }

    @Test
    void tallBoxRemapKeepsUpperSamplesInTheCellAbove() {
        PlacementPos center = new PlacementPos(32, 32, 32);
        // Top plane at y=24 resolves to the cell above the anchor: upper samples stay there,
        // while the narrow x planes (10 and 6) pull side samples into the anchor cell.
        assertEquals(new BlockPos(0, 1, 0),
                PlacementLightingRegion.remap(center, TALL_BOX, new BlockPos(0, 1, 0)));
        assertEquals(new BlockPos(0, -1, 0),
                PlacementLightingRegion.remap(center, TALL_BOX, new BlockPos(0, -1, 0)));
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.remap(center, TALL_BOX, new BlockPos(1, 0, 0)));
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.remap(center, TALL_BOX, new BlockPos(-1, 0, 0)));
    }

    @Test
    void tallBoxUpFaceBaseWalksOutOfTheSolidAboveWhileAoKeepsIt() {
        PlacementPos center = new PlacementPos(32, 32, 32);
        Predicate<BlockPos> lid = pos -> pos.equals(new BlockPos(0, 1, 0));
        // The up face's base sample remaps into the solid lid cell and walks back to the
        // anchor's air; a corner sample keeps the lid as its vanilla AO occluder.
        assertEquals(new BlockPos(0, 0, 0), PlacementLightingRegion.identitySample(
                center, TALL_BOX, new BlockPos(0, 1, 0), lid, Direction.UP));
        assertEquals(new BlockPos(0, 1, 0), PlacementLightingRegion.identitySample(
                center, TALL_BOX, new BlockPos(1, 1, 0), lid, Direction.UP));
    }

    @Test
    void smallBoxRemapPullsUpperSamplesIntoTheAnchorCell() {
        PlacementPos center = new PlacementPos(32, 32, 32);
        // Top plane at y=9 stays inside the anchor cell; the bottom plane at y=0 is the cell
        // boundary, so lower samples keep the cell below.
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.remap(center, SMALL_BOX, new BlockPos(0, 1, 0)));
        assertEquals(new BlockPos(0, -1, 0),
                PlacementLightingRegion.remap(center, SMALL_BOX, new BlockPos(0, -1, 0)));
    }

    @Test
    void buttonBoxRemapPullsUpperSamplesIntoTheAnchorCell() {
        PlacementPos center = new PlacementPos(32, 32, 32);
        // Top plane at y=2 stays inside the anchor cell; the bottom plane at y=0 is the cell
        // boundary, so lower samples keep the cell below.
        assertEquals(new BlockPos(0, 0, 0),
                PlacementLightingRegion.remap(center, BUTTON_BOX, new BlockPos(0, 1, 0)));
        assertEquals(new BlockPos(0, -1, 0),
                PlacementLightingRegion.remap(center, BUTTON_BOX, new BlockPos(0, -1, 0)));
        // The up face's base sample remaps into the anchor cell; a solid coexisting vanilla
        // block there escapes to the anchor's first open direct neighbor in vanilla direction
        // order (DOWN first), the established ticket-40 solid-anchor semantics.
        assertEquals(new BlockPos(0, -1, 0), PlacementLightingRegion.identitySample(
                center, BUTTON_BOX, new BlockPos(0, 1, 0),
                pos -> pos.equals(new BlockPos(0, 0, 0)), Direction.UP));
    }

    private static BlockPos transformedSample(PlacementPos center, PlacementTransform transform,
            PlacementShape.LocalBox box, BlockPos query, Predicate<BlockPos> solid, @Nullable Direction face) {
        return PlacementLightingRegion.transformedSample(
                center, transform.toQuaternion(), transform.scale(), box, query, solid, face);
    }
}

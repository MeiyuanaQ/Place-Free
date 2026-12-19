package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

/**
 * S2 session-physics settled poses: {@link PlacementRotation#fromQuaternion} is the inverse of
 * {@link PlacementRotation#toQuaternion()} for the world-axis composition R = Rz(z)*Ry(y)*Rx(x),
 * and {@link PlacementRotation#normalized()} wraps physics output to [0, 360) without the
 * 15-degree placement snap. Expectations are hand-computed from the matrix rows
 * [-sin(y), cos(y)*sin(x), cos(y)*cos(x)] (row 2) and the gimbal-lock rows
 * [0, sin(x-z), cos(x-z)] (y=+90) / [0, -sin(x+z), -cos(x+z)] (y=-90), never recomputed
 * from the production decomposition.
 */
class PlacementRotationTest {
    /** Float radians in toQuaternion plus float atan2/asin: a thousandth of a degree is ample. */
    private static final float ANGLE_EPSILON = 1.0E-3F;

    private static void assertAngles(float x, float y, float z, PlacementRotation actual) {
        assertEquals(x, actual.x(), ANGLE_EPSILON);
        assertEquals(y, actual.y(), ANGLE_EPSILON);
        assertEquals(z, actual.z(), ANGLE_EPSILON);
    }

    @Test
    void identityQuaternionDecomposesToIdentity() {
        assertEquals(PlacementRotation.IDENTITY, PlacementRotation.fromQuaternion(new Quaternionf()));
    }

    @Test
    void pureAxisQuarterTurnsDecomposeToTheirOwnAngle() {
        assertAngles(90.0F, 0.0F, 0.0F,
                PlacementRotation.fromQuaternion(new PlacementRotation(90.0F, 0.0F, 0.0F).toQuaternion()));
        assertAngles(0.0F, 90.0F, 0.0F,
                PlacementRotation.fromQuaternion(new PlacementRotation(0.0F, 90.0F, 0.0F).toQuaternion()));
        assertAngles(0.0F, 0.0F, 90.0F,
                PlacementRotation.fromQuaternion(new PlacementRotation(0.0F, 0.0F, 90.0F).toQuaternion()));
    }

    @Test
    void composedRotationRoundTripsThroughTheQuaternion() {
        PlacementRotation original = new PlacementRotation(30.0F, 45.0F, 60.0F);
        assertAngles(30.0F, 45.0F, 60.0F, PlacementRotation.fromQuaternion(original.toQuaternion()));
    }

    @Test
    void decomposedAnglesAreNormalizedWithoutGridSnapping() {
        // -90 -> 270, 400 -> 40, -15 -> 345: no 15-degree snap is applied, only the wrap.
        PlacementRotation original = new PlacementRotation(-90.0F, 400.0F, -15.0F);
        assertAngles(270.0F, 40.0F, 345.0F, PlacementRotation.fromQuaternion(original.toQuaternion()));
        // An off-grid physics angle survives the decomposition untouched.
        PlacementRotation offGrid = new PlacementRotation(12.5F, 0.0F, 0.0F);
        assertAngles(12.5F, 0.0F, 0.0F, PlacementRotation.fromQuaternion(offGrid.toQuaternion()));
    }

    @Test
    void gimbalLockAtPositiveNinetyKeepsXMinusZAndZeroZ() {
        // y=+90: only x-z=30-20=10 is recoverable; the decomposition keeps z=0, x=10.
        PlacementRotation original = new PlacementRotation(30.0F, 90.0F, 20.0F);
        assertAngles(10.0F, 90.0F, 0.0F, PlacementRotation.fromQuaternion(original.toQuaternion()));
    }

    @Test
    void gimbalLockAtNegativeNinetyKeepsXPlusZAndZeroZ() {
        // y=-90: only x+z=30+20=50 is recoverable; y wraps to 270.
        PlacementRotation original = new PlacementRotation(30.0F, -90.0F, 20.0F);
        assertAngles(50.0F, 270.0F, 0.0F, PlacementRotation.fromQuaternion(original.toQuaternion()));
    }

    @Test
    void unnormalizedQuaternionDecomposesLikeItsUnitForm() {
        PlacementRotation original = new PlacementRotation(30.0F, 45.0F, 60.0F);
        Quaternionf scaled = new Quaternionf(original.toQuaternion()).mul(2.0F);
        assertAngles(30.0F, 45.0F, 60.0F, PlacementRotation.fromQuaternion(scaled));
    }

    @Test
    void degenerateAndNonFiniteQuaternionsDecomposeToIdentity() {
        assertSame(PlacementRotation.IDENTITY, PlacementRotation.fromQuaternion(new Quaternionf(0, 0, 0, 0)));
        assertSame(PlacementRotation.IDENTITY,
                PlacementRotation.fromQuaternion(new Quaternionf(Float.NaN, 0, 0, 1)));
        assertSame(PlacementRotation.IDENTITY,
                PlacementRotation.fromQuaternion(new Quaternionf(Float.POSITIVE_INFINITY, 0, 0, 1)));
    }

    @Test
    void roundTripPreservesOrientationOverTheAngleGrid() {
        // The decomposition may rename the triple at gimbal lock, but the orientation it
        // recomposes must be the original one: |dot| of two unit quaternions of the same
        // rotation is 1.
        for (int x = 0; x < 360; x += 45) {
            for (int y = 0; y < 360; y += 45) {
                for (int z = 0; z < 360; z += 45) {
                    PlacementRotation original = new PlacementRotation(x, y, z);
                    PlacementRotation decomposed = PlacementRotation.fromQuaternion(original.toQuaternion());
                    float dot = Math.abs(original.toQuaternion().dot(decomposed.toQuaternion()));
                    assertTrue(dot > 1.0F - 1.0E-5F,
                            "orientation lost at " + original + ": dot=" + dot);
                    float cosY = (float) Math.cos(Math.toRadians(y));
                    if (cosY > 1.0E-3F) {
                        assertAngles(x, y, z, decomposed);
                    } else if (cosY < -1.0E-3F) {
                        // asin keeps y in [-90, 90]: outside that range the equivalent triple
                        // is (x+180, 180-y, z+180), wrapped to [0, 360).
                        assertAngles((x + 180) % 360, (540 - y) % 360, (z + 180) % 360, decomposed);
                    }
                }
            }
        }
    }

    @Test
    void normalizedWrapsEveryAngleIntoTheCanonicalRange() {
        assertEquals(new PlacementRotation(270.0F, 40.0F, 0.0F),
                new PlacementRotation(-90.0F, 400.0F, 360.0F).normalized());
        assertEquals(new PlacementRotation(15.0F, 0.0F, 0.0F),
                new PlacementRotation(735.0F, -360.0F, 0.0F).normalized());
    }

    @Test
    void normalizedMapsNonFiniteAnglesToZero() {
        assertEquals(PlacementRotation.IDENTITY,
                new PlacementRotation(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).normalized());
    }

    @Test
    void normalizedCanonicalizesNegativeZeroAndTinyNegativeAngles() {
        // -0.0 == 0.0 in float comparison but not in record equality: the wrap must emit +0.
        assertEquals(PlacementRotation.IDENTITY, new PlacementRotation(-0.0F, -0.0F, -0.0F).normalized());
        // A subnormal negative angle rounds up to exactly 360 after the +360 correction.
        assertEquals(PlacementRotation.IDENTITY, new PlacementRotation(-1.0E-40F, 0.0F, 0.0F).normalized());
    }

    @Test
    void normalizedReturnsCanonicalInputUnchanged() {
        PlacementRotation canonical = new PlacementRotation(12.5F, 270.0F, 359.5F);
        assertSame(canonical, canonical.normalized());
        assertSame(PlacementRotation.IDENTITY, PlacementRotation.IDENTITY.normalized());
    }
}

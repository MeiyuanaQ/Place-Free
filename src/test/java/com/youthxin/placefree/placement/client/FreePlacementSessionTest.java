package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementTransform;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

/**
 * Issue 09 session lifecycle: hold-to-enter, release-to-exit, and reset-on-every-entry to the
 * caller-supplied default (item presses start at {@link PlacementTransform#ITEM_DEFAULT}, block
 * presses at identity). A repeated hold must NOT reset an adjusted transform; only the press
 * edge does. Issue 44 removed the wheel/cycle adjustment layer; the transform holder stays as
 * the config-book seam (issue 19), so the lifecycle tests keep driving it.
 */
class FreePlacementSessionTest {
    private static final PlacementTransform ADJUSTED =
            new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.5F);
    /** Book adjustment away from BOTH defaults, so a press-edge reset shows in the scale alone. */
    private static final PlacementTransform BOOK_ADJUSTED =
            new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 1.5F);

    @Test
    void freshSessionIsInactiveWithIdentityTransform() {
        FreePlacementSession session = new FreePlacementSession();

        assertFalse(session.isActive());
        assertEquals(PlacementTransform.IDENTITY, session.transform());
    }

    @Test
    void holdingTheKeyEntersAndReleasingExits() {
        FreePlacementSession session = new FreePlacementSession();

        session.setKeyHeld(true, PlacementTransform.IDENTITY);
        assertTrue(session.isActive());

        session.setKeyHeld(false, PlacementTransform.IDENTITY);
        assertFalse(session.isActive());
    }

    @Test
    void itemPressEdgeStartsAtHalfScale() {
        FreePlacementSession session = new FreePlacementSession();

        session.setKeyHeld(true, PlacementTransform.ITEM_DEFAULT);

        assertTrue(session.isActive());
        assertEquals(PlacementTransform.ITEM_DEFAULT, session.transform());
        assertEquals(0.5F, session.transform().scale());
    }

    @Test
    void reassertingHeldDoesNotResetAnAdjustedTransform() {
        FreePlacementSession session = new FreePlacementSession();
        session.setKeyHeld(true, PlacementTransform.ITEM_DEFAULT);
        session.setTransform(BOOK_ADJUSTED);

        session.setKeyHeld(true, PlacementTransform.ITEM_DEFAULT);

        assertTrue(session.isActive());
        assertEquals(BOOK_ADJUSTED, session.transform());
    }

    @Test
    void everyEntryResetsToTheGivenDefault() {
        FreePlacementSession session = new FreePlacementSession();
        session.setKeyHeld(true, PlacementTransform.ITEM_DEFAULT);
        session.setTransform(ADJUSTED);
        session.setKeyHeld(false, PlacementTransform.ITEM_DEFAULT);

        session.setKeyHeld(true, PlacementTransform.IDENTITY);

        assertTrue(session.isActive());
        assertEquals(PlacementTransform.IDENTITY, session.transform());
        assertEquals(1.0F, session.transform().scale());
        assertNotEquals(ADJUSTED, session.transform());
    }

    @Test
    void pressEdgeZeroesDepthAndContinuedHoldKeepsIt() throws Exception {
        FreePlacementSession session = new FreePlacementSession();
        session.setKeyHeld(true, PlacementTransform.ITEM_DEFAULT);
        seedDepth(session, 2.5);

        session.setKeyHeld(true, PlacementTransform.ITEM_DEFAULT);
        assertEquals(2.5, session.depth());

        session.setKeyHeld(false, PlacementTransform.ITEM_DEFAULT);
        session.setKeyHeld(true, PlacementTransform.ITEM_DEFAULT);
        assertEquals(0.0, session.depth());
    }

    @Test
    void releasingAFreshSessionIsANoOp() {
        FreePlacementSession session = new FreePlacementSession();

        session.setKeyHeld(false, PlacementTransform.IDENTITY);

        assertFalse(session.isActive());
        assertEquals(PlacementTransform.IDENTITY, session.transform());
    }

    @Test
    void activeSessionAdoptsTheNewFormDefaultInBothDirections() {
        FreePlacementSession session = new FreePlacementSession();
        session.setKeyHeld(true, PlacementTransform.IDENTITY);

        session.adoptFormDefault(PlacementTransform.ITEM_DEFAULT);
        assertEquals(PlacementTransform.ITEM_DEFAULT, session.transform());

        session.adoptFormDefault(PlacementTransform.IDENTITY);
        assertEquals(PlacementTransform.IDENTITY, session.transform());
    }

    @Test
    void inactiveSessionIgnoresFormDefaultAdoption() {
        FreePlacementSession session = new FreePlacementSession();

        session.adoptFormDefault(PlacementTransform.ITEM_DEFAULT);

        assertFalse(session.isActive());
        assertEquals(PlacementTransform.IDENTITY, session.transform());
    }

    @Test
    void formDefaultAdoptionSurvivesAReassertedHold() {
        FreePlacementSession session = new FreePlacementSession();
        session.setKeyHeld(true, PlacementTransform.IDENTITY);
        session.adoptFormDefault(PlacementTransform.ITEM_DEFAULT);

        session.setKeyHeld(true, PlacementTransform.IDENTITY);

        assertTrue(session.isActive());
        assertEquals(PlacementTransform.ITEM_DEFAULT, session.transform());
    }

    @Test
    void formDefaultAdoptionKeepsBookDepth() throws Exception {
        FreePlacementSession session = new FreePlacementSession();
        session.setKeyHeld(true, PlacementTransform.IDENTITY);
        seedDepth(session, 2.5);

        session.adoptFormDefault(PlacementTransform.ITEM_DEFAULT);

        assertEquals(PlacementTransform.ITEM_DEFAULT, session.transform());
        assertEquals(2.5, session.depth());
    }

    /** Depth has no write seam since issue 44; seed the private holder like the payload tests. */
    private static void seedDepth(FreePlacementSession session, double depth) throws Exception {
        Field field = FreePlacementSession.class.getDeclaredField("depth");
        field.setAccessible(true);
        field.setDouble(session, depth);
    }
}

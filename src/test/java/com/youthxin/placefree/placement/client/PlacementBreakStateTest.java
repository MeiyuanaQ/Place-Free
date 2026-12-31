package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.client.PlacementBreakState.Action;
import com.youthxin.placefree.placement.client.PlacementBreakState.Step;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;

/** Immediate item-placement retrieval breaks at most once per physical press and resets on release. */
class PlacementBreakStateTest {
    private final PlacementBreakState state = new PlacementBreakState();

    @Test
    void heldItemStartsOnceThenStaysNoneAcrossHeldNullAndNewTargetUntilRelease() {
        this.state.beginAttack();
        Step started = this.state.step(true, "A");
        assertEquals(Action.START, started.action());
        assertTrue(started.swing());
        assertTrue(this.state.ownsAttackPress());

        Step stillHeldA = this.state.step(true, "A");
        assertEquals(Action.NONE, stillHeldA.action());
        assertTrue(stillHeldA.swing());
        assertTrue(this.state.ownsAttackPress());
        assertEquals(Action.NONE, this.state.step(true, "A").action());

        Step aimOff = this.state.step(true, null);
        assertEquals(Action.NONE, aimOff.action());
        assertFalse(aimOff.swing());
        assertTrue(this.state.ownsAttackPress());

        Step switchedToB = this.state.step(true, "B");
        assertEquals(Action.NONE, switchedToB.action());
        assertTrue(switchedToB.swing());
        assertTrue(this.state.ownsAttackPress());
        assertEquals(Action.NONE, this.state.step(true, "B").action());
        assertEquals(Action.NONE, this.state.step(true, "A").action());

        Step released = this.state.step(false, "A");
        assertEquals(Action.NONE, released.action());
        assertFalse(released.swing());
        assertFalse(this.state.ownsAttackPress());

        Step nextPressB = this.state.step(true, "B");
        assertEquals(Action.START, nextPressB.action());
        assertTrue(nextPressB.swing());
        assertTrue(this.state.ownsAttackPress());
    }

    @Test
    void releasingStopsSwingAndRestartsTheNextPressImmediately() {
        this.state.beginAttack();
        assertEquals(Action.START, this.state.step(true, "A").action());
        Step released = this.state.step(false, "A");
        assertEquals(Action.NONE, released.action());
        assertFalse(released.swing());
        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, this.state.step(true, "B").action());
    }

    @Test
    void aimingOffDoesNotRearmThePressForANewTarget() {
        this.state.beginAttack();
        assertEquals(Action.START, this.state.step(true, "A").action());

        Step aimOff = this.state.step(true, null);
        assertEquals(Action.NONE, aimOff.action());
        assertFalse(aimOff.swing());
        assertTrue(this.state.ownsAttackPress());

        assertEquals(Action.NONE, this.state.step(true, "B").action());
        assertEquals(Action.NONE, this.state.step(true, "A").action());
        assertTrue(this.state.ownsAttackPress());

        this.state.step(false, "A");
        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, this.state.step(true, "B").action());
    }

    @Test
    void itemRetrievalOwnsContinuedAttackUntilPhysicalRelease() {
        this.state.step(true, "A");
        assertTrue(this.state.ownsAttackPress());

        this.state.step(true, null);
        assertTrue(this.state.ownsAttackPress());

        this.state.step(false, null);
        assertFalse(this.state.ownsAttackPress());
    }

    @Test
    void newPhysicalPressClearsPreviousOwnershipAndAllowsOneStart() {
        this.state.step(true, "A");
        this.state.step(true, null);

        this.state.beginAttack();

        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, this.state.step(true, "B").action());
        assertEquals(Action.NONE, this.state.step(true, "B").action());
    }

    @Test
    void altSuppressionWindowDoesNotRearmForBUntilPhysicalRelease() {
        this.state.beginAttack();
        assertEquals(Action.START, stepInput(true, false, false, "A").action());

        assertSuppressedWhileOwned(true, true, false, null);
        assertSuppressedWhileOwned(true, true, false, "B");
        assertEquals(Action.NONE, stepInput(true, false, false, "B").action());
        assertTrue(this.state.ownsAttackPress());

        Step released = stepInput(false, false, false, "B");
        assertEquals(Action.NONE, released.action());
        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, stepInput(true, false, false, "B").action());
    }

    @Test
    void screenSuppressionSurvivesKeyMappingReleaseAndRearmsAfterPhysicalRelease() {
        this.state.beginAttack();
        assertEquals(Action.START, stepInput(true, false, false, "A").action());

        // Opening a screen releases keyAttack in vanilla even though the physical left button stays down.
        assertSuppressedWhileOwned(true, false, true, "B");
        assertSuppressedWhileOwned(true, false, true, null);
        // Closing the screen must not turn the same physical press into a fresh START on B.
        assertEquals(Action.NONE, stepInput(true, false, false, "B").action());
        assertEquals(Action.NONE, stepInput(true, false, false, "B").action());
        assertTrue(this.state.ownsAttackPress());

        assertEquals(Action.NONE, stepInput(false, false, false, "B").action());
        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, stepInput(true, false, false, "B").action());
    }

    @Test
    void physicalReleaseInsideSuppressionAndBeginAttackBothRearm() {
        this.state.beginAttack();
        assertEquals(Action.START, stepInput(true, false, false, "A").action());
        assertSuppressedWhileOwned(true, true, true, "B");

        assertEquals(Action.NONE, stepInput(false, true, true, "B").action());
        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, stepInput(true, false, false, "B").action());

        assertSuppressedWhileOwned(true, false, true, "B");
        this.state.beginAttack();
        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, stepInput(true, false, false, "B").action());
    }

    private Step stepInput(
            boolean physicalLeftHeld, boolean altHeld, boolean screenOpen, @Nullable String target) {
        return this.state.step(physicalLeftHeld, !altHeld && !screenOpen, target);
    }

    private void assertSuppressedWhileOwned(
            boolean physicalLeftHeld, boolean altHeld, boolean screenOpen, @Nullable String target) {
        Step step = stepInput(physicalLeftHeld, altHeld, screenOpen, target);
        assertEquals(Action.NONE, step.action());
        assertFalse(step.swing());
        assertTrue(this.state.ownsAttackPress());
    }
}

package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.client.PlacementBreakState.Action;
import com.youthxin.placefree.placement.client.PlacementBreakState.Step;
import org.junit.jupiter.api.Test;

/** Immediate item-placement retrieval keeps its one-tick held-repeat gap and resets on release. */
class PlacementBreakStateTest {
    private final PlacementBreakState state = new PlacementBreakState();

    @Test
    void heldItemBreaksImmediatelyThenRepeatsAfterOneTick() {
        Step started = this.state.step(true, "A");
        assertEquals(Action.START, started.action());
        assertTrue(started.swing());

        Step coolingDown = this.state.step(true, "A");
        assertEquals(Action.NONE, coolingDown.action());
        assertTrue(coolingDown.swing());

        assertEquals(Action.START, this.state.step(true, "A").action());
    }

    @Test
    void releasingStopsSwingAndRestartsTheNextPressImmediately() {
        this.state.step(true, "A");
        Step released = this.state.step(false, "A");
        assertEquals(Action.NONE, released.action());
        assertFalse(released.swing());
        assertEquals(Action.START, this.state.step(true, "A").action());
    }

    @Test
    void aimingOffClearsTheRepeatGate() {
        this.state.step(true, "A");
        Step aimOff = this.state.step(true, null);
        assertEquals(Action.NONE, aimOff.action());
        assertFalse(aimOff.swing());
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
    void newPhysicalPressClearsPreviousOwnershipAndRepeatDelay() {
        this.state.step(true, "A");
        this.state.step(true, null);

        this.state.beginAttack();

        assertFalse(this.state.ownsAttackPress());
        assertEquals(Action.START, this.state.step(true, "B").action());
    }
}

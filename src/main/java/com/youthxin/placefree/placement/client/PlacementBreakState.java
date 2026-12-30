package com.youthxin.placefree.placement.client;

import javax.annotation.Nullable;

/**
 * Repeat gate for the custom immediate item-placement break path. Block placements are driven by
 * vanilla {@code MultiPlayerGameMode}; this state owns no hardness, progress or tool switching.
 */
public final class PlacementBreakState {
    /** One tick lets the S2C removal refresh the target before another instant break. */
    private static final int REPEAT_DELAY = 1;

    public enum Action { NONE, START }

    public record Step(Action action, boolean swing) {
    }

    private int repeatDelay;
    private boolean attackOwned;

    /** A physical press is a new ownership scope, even if release and press arrived within one tick. */
    public void beginAttack() {
        reset();
    }

    /** Whether this press already retrieved an item and must keep vanilla held attack consumed. */
    public boolean ownsAttackPress() {
        return this.attackOwned;
    }

    /** Advance the held-input repeat gate; item placements always break immediately. */
    public Step step(boolean attackHeld, @Nullable Object targetKey) {
        if (!attackHeld) {
            reset();
            return new Step(Action.NONE, false);
        }
        if (targetKey == null) {
            this.repeatDelay = 0;
            return new Step(Action.NONE, false);
        }
        if (this.repeatDelay > 0) {
            this.repeatDelay--;
            return new Step(Action.NONE, true);
        }
        this.repeatDelay = REPEAT_DELAY;
        this.attackOwned = true;
        return new Step(Action.START, true);
    }

    /** Drop repeat and ownership state on release or level/player switch. */
    public void reset() {
        this.repeatDelay = 0;
        this.attackOwned = false;
    }
}

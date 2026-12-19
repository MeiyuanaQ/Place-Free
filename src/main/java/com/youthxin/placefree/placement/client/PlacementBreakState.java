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

    /** Advance the held-input repeat gate; item placements always break immediately. */
    public Step step(boolean attackHeld, @Nullable Object targetKey) {
        if (!attackHeld || targetKey == null) {
            reset();
            return new Step(Action.NONE, false);
        }
        if (this.repeatDelay > 0) {
            this.repeatDelay--;
            return new Step(Action.NONE, true);
        }
        this.repeatDelay = REPEAT_DELAY;
        return new Step(Action.START, true);
    }

    /** Drop the repeat gate on release, aim-off or level/player switch. */
    public void reset() {
        this.repeatDelay = 0;
    }
}

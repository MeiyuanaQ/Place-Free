package com.youthxin.placefree.placement.client;

import javax.annotation.Nullable;

/**
 * Single-press latch for the custom immediate item-placement break path. Block placements are driven by
 * vanilla {@code MultiPlayerGameMode}; this state owns no hardness, progress or tool switching.
 */
public final class PlacementBreakState {
    public enum Action { NONE, START }

    public record Step(Action action, boolean swing) {
    }

    private boolean pressConsumed;
    private boolean attackOwned;

    /** A physical press is a new ownership scope, even if release and press arrived within one tick. */
    public void beginAttack() {
        reset();
    }

    /** Whether this press already retrieved an item and must keep vanilla held attack consumed. */
    public boolean ownsAttackPress() {
        return this.attackOwned;
    }

    /** Advance with interaction allowed; physical release resets the press latch. */
    public Step step(boolean attackHeld, @Nullable Object targetKey) {
        return step(attackHeld, true, targetKey);
    }

    /**
     * Advance the press latch with physical hold and interaction eligibility separated. Suppressed
     * windows neither start nor rearm an item break; only physical release resets the latch.
     */
    public Step step(boolean physicalAttackHeld, boolean interactionAllowed, @Nullable Object targetKey) {
        if (!physicalAttackHeld) {
            reset();
            return new Step(Action.NONE, false);
        }
        if (!interactionAllowed) {
            return new Step(Action.NONE, false);
        }
        if (this.pressConsumed) {
            return new Step(Action.NONE, targetKey != null);
        }
        if (targetKey == null) {
            return new Step(Action.NONE, false);
        }
        this.pressConsumed = true;
        this.attackOwned = true;
        return new Step(Action.START, true);
    }

    /** Drop the consumed-press latch and ownership on release or level/player switch. */
    public void reset() {
        this.pressConsumed = false;
        this.attackOwned = false;
    }
}

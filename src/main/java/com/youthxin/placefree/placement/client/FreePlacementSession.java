package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.PlacementTransform;

/**
 * Hold-to-enter free placement session. Every entry resets the placement parameters to the
 * caller-supplied default transform (items: {@link PlacementTransform#ITEM_DEFAULT}, blocks:
 * {@link PlacementTransform#IDENTITY}) and depth = 0. Position is re-derived from the aim each
 * frame and state from the item each placement, so they are inherently default. Issue 44 removed
 * the wheel/cycle adjustment layer: Alt placement always uses default parameters; the transform
 * and depth holders remain as in-package adjustment seams.
 * The BlockItem form state (issue 14, spec Q24) deliberately lives outside this session in
 * {@link PlacementClientConfig}: it is the only persistent placement state and never resets.
 *
 * <p>Release exits immediately (no sticky/toggle state). Pure state machine: no Minecraft types,
 * so the enter/exit/reset lifecycle is unit-testable.
 */
public final class FreePlacementSession {
    private boolean active;
    private PlacementTransform transform = PlacementTransform.IDENTITY;
    private double depth;

    /**
     * Enters on the press edge only, adopting the given default transform and zeroing depth;
     * a continued hold does not reset, so in-package adjustments survive re-asserted ticks.
     */
    public void setKeyHeld(boolean held, PlacementTransform defaultTransform) {
        if (held) {
            if (!active) {
                active = true;
                resetParameters(defaultTransform);
            }
        } else {
            active = false;
        }
    }

    public boolean isActive() {
        return active;
    }

    public PlacementTransform transform() {
        return transform;
    }

    /** In-package adjustment seam for tests. */
    void setTransform(PlacementTransform transform) {
        this.transform = transform;
    }

    /**
     * Form-toggle seam (Alt+X): an active session adopts the new form's default transform
     * immediately, so the next placement after the toggle uses the new form's size. Depth
     * survives the toggle; an inactive session ignores the call because the next press edge
     * adopts the default anyway.
     */
    public void adoptFormDefault(PlacementTransform defaultTransform) {
        if (active) {
            this.transform = defaultTransform;
        }
    }

    /** Signed offset in blocks along the current aim-face normal; applied at resolve time. */
    public double depth() {
        return this.depth;
    }

    private void resetParameters(PlacementTransform defaultTransform) {
        this.transform = defaultTransform;
        this.depth = 0.0;
    }
}

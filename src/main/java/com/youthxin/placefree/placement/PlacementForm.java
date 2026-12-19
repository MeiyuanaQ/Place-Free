package com.youthxin.placefree.placement;

/**
 * The placement form of a held item (spec Q24, 2026-12-10 revision). BlockItems start in
 * {@link #BLOCK} form; Alt+X toggles one global client-persistent state shared by every
 * BlockItem. Non-BlockItems are always {@link #ITEM}. The form is the only persistent placement
 * state: entering or leaving free placement never resets it, only Alt+X changes it.
 */
public enum PlacementForm {
    BLOCK("placefree.form.block"),
    ITEM("placefree.form.item");

    private final String translationKey;

    PlacementForm(String translationKey) {
        this.translationKey = translationKey;
    }

    /** The other form; the Alt+X toggle is its own inverse. */
    public PlacementForm toggled() {
        return this == BLOCK ? ITEM : BLOCK;
    }

    /**
     * The effective form for a held item: only BlockItems follow the global toggle state;
     * every other item is an item placement regardless of it (spec Q24).
     */
    public static PlacementForm forItem(boolean isBlockItem, PlacementForm blockItemForm) {
        return isBlockItem ? blockItemForm : ITEM;
    }

    /**
     * Server trust boundary (issue 14): a requested BLOCK form is only legal while actually
     * holding a BlockItem; ITEM is legal for every item. A forged BLOCK request for a
     * non-BlockItem must be rejected, never silently re-routed.
     */
    public boolean isCompatible(boolean isBlockItem) {
        return isBlockItem || this == ITEM;
    }

    public String translationKey() {
        return this.translationKey;
    }
}

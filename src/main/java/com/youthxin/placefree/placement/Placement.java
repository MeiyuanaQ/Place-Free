package com.youthxin.placefree.placement;

/**
 * One free placement in the world (spec Q2): a block state or an item stack, plus the fixed-point
 * anchor and the transform every consumer turns into an exact OBB. The sealed pair keeps block-only
 * behavior (states, vanilla loot) separate from item-only behavior (stack count, retrieval) while
 * sharing storage, synchronization, picking, collision and rendering.
 */
public sealed interface Placement permits BlockPlacement, ItemPlacement {
    PlacementPos center();

    PlacementTransform transform();

    /** The placement's untransformed local box, shared by picking, collision and face culling. */
    PlacementShape.LocalBox localBox();

    /** Persistent marker: removing this placement leaves a remembered outline behind. */
    boolean rememberOutline();
}

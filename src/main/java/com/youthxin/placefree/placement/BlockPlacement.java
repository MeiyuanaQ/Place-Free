package com.youthxin.placefree.placement;

import net.minecraft.world.level.block.state.BlockState;

/**
 * One free-placed block: its fixed-point anchor center, the vanilla-resolved state (whose
 * collision shape derives the local box) and the transform the geometry module turns into
 * an exact OBB.
 */
public record BlockPlacement(
        PlacementPos center, BlockState state, PlacementTransform transform, boolean rememberOutline)
        implements Placement {
    /** A placement without the remembered-outline marker. */
    public BlockPlacement(PlacementPos center, BlockState state, PlacementTransform transform) {
        this(center, state, transform, false);
    }

    /** An untransformed placement: grid-aligned orientation at full size. */
    public BlockPlacement(PlacementPos center, BlockState state) {
        this(center, state, PlacementTransform.IDENTITY, false);
    }

    @Override
    public PlacementShape.LocalBox localBox() {
        return PlacementShape.LocalBox.of(this.state);
    }
}

package com.youthxin.placefree.placement;

import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;

/**
 * One free-placed block: its fixed-point anchor center, vanilla-resolved state, transform and
 * optional immutable block-entity content snapshot. Snapshot metadata never overrides the
 * record's state or derived entity position.
 */
public record BlockPlacement(
        PlacementPos center,
        BlockState state,
        PlacementTransform transform,
        boolean rememberOutline,
        @Nullable CompoundTag blockEntityData)
        implements Placement {
    public BlockPlacement {
        blockEntityData = blockEntityData == null ? null : blockEntityData.copy();
    }

    /** A placement without block-entity content. */
    public BlockPlacement(PlacementPos center, BlockState state, PlacementTransform transform, boolean rememberOutline) {
        this(center, state, transform, rememberOutline, null);
    }

    /** A placement without content or the remembered-outline marker. */
    public BlockPlacement(PlacementPos center, BlockState state, PlacementTransform transform) {
        this(center, state, transform, false, null);
    }

    /** An untransformed placement: grid-aligned orientation at full size. */
    public BlockPlacement(PlacementPos center, BlockState state) {
        this(center, state, PlacementTransform.IDENTITY, false, null);
    }

    /** A defensive copy prevents callers from mutating stored or synchronized content. */
    @Override
    @Nullable
    public CompoundTag blockEntityData() {
        return blockEntityData == null ? null : blockEntityData.copy();
    }

    /** Rebuilds the pose while retaining the content without exposing its mutable tag. */
    public BlockPlacement withPose(PlacementPos newCenter, PlacementTransform newTransform) {
        return new BlockPlacement(newCenter, state, newTransform, rememberOutline, blockEntityData);
    }

    /** Rebuilds interaction state while retaining content and pose. */
    public BlockPlacement withState(BlockState newState) {
        return new BlockPlacement(center, newState, transform, rememberOutline, blockEntityData);
    }

    @Override
    public PlacementShape.LocalBox localBox() {
        return PlacementShape.LocalBox.of(this.state);
    }
}

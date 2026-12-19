package com.youthxin.placefree.placement;

import java.util.Objects;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * One free-placed item stack: the stack carries the item, its components and the actual placement
 * count (spec Q3/Q13). The local box follows the rendered form (issue 45, spec Q24): an item with
 * a measured {@link ItemGeometry} snapshot uses that model geometry for outline, picking,
 * collision and face-against placement; otherwise a non-BlockItem keeps the generated item
 * model's 1/16 extrusion and a BlockItem toggled to item form derives its box from the block's
 * default state like a block placement. Outline, picking, collision and face-against placement
 * all consume {@link #localBox()} — one geometry source, never a second.
 */
public record ItemPlacement(
        PlacementPos center,
        ItemStack stack,
        PlacementTransform transform,
        @Nullable ItemGeometry geometry,
        boolean rememberOutline) implements Placement {
    /** Half extents of the generated item model's 1/16 extrusion: 0.5 x 0.5 x 1/32. */
    public static final PlacementShape.LocalBox ITEM_BOX =
            new PlacementShape.LocalBox(new Vec3(0.5, 0.5, 0.5 / 16.0), Vec3.ZERO);

    public ItemPlacement {
        stack = stack.copy();
        geometry = ItemGeometry.sanitize(geometry);
    }

    /** A placement without a measured model snapshot (legacy box path). */
    public ItemPlacement(PlacementPos center, ItemStack stack, PlacementTransform transform) {
        this(center, stack, transform, null, false);
    }

    /** A placement without the remembered-outline marker. */
    public ItemPlacement(
            PlacementPos center, ItemStack stack, PlacementTransform transform,
            @Nullable ItemGeometry geometry) {
        this(center, stack, transform, geometry, false);
    }

    /** An untransformed placement: grid-aligned orientation at full size. */
    public ItemPlacement(PlacementPos center, ItemStack stack) {
        this(center, stack, PlacementTransform.IDENTITY, null, false);
    }

    public int count() {
        return this.stack.getCount();
    }

    /**
     * The item-form local box (issue 45, spec Q24): a measured snapshot wins; non-BlockItems
     * without one keep {@link #ITEM_BOX}; a BlockItem derives its box from the block's default
     * state through {@link PlacementShape.LocalBox#of(BlockState)}. When both the collision and
     * visual shapes of the default state are empty, {@code LocalBox.of} would throw on
     * {@code VoxelShape.bounds()}, so the thin box is kept and the item stays placeable — no new
     * placement rejection.
     */
    public static PlacementShape.LocalBox boxFor(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem blockItem)) {
            return ITEM_BOX;
        }
        BlockState state = blockItem.getBlock().defaultBlockState();
        if (state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()
                && state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()) {
            return ITEM_BOX;
        }
        return PlacementShape.LocalBox.of(state);
    }

    @Override
    public PlacementShape.LocalBox localBox() {
        return this.geometry != null ? this.geometry.box() : boxFor(this.stack);
    }

    /**
     * ItemStack has identity equality, so a record default would never match a decoded stack. The
     * placement identity is the item, its component patch, the count, the anchor, the transform,
     * the measured geometry snapshot and the remembered-outline marker.
     */
    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ItemPlacement that)) {
            return false;
        }
        return this.center.equals(that.center)
                && this.transform.equals(that.transform)
                && Objects.equals(this.geometry, that.geometry)
                && ItemStack.isSameItemSameComponents(this.stack, that.stack)
                && this.stack.getCount() == that.stack.getCount()
                && this.rememberOutline == that.rememberOutline;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                this.center, this.transform, this.geometry, this.stack.getItemHolder(),
                this.stack.getComponents(), this.stack.getCount(), this.rememberOutline);
    }

    @Override
    public String toString() {
        return "ItemPlacement[center=" + this.center + ", stack=" + this.stack + ", transform="
                + this.transform + ", geometry=" + this.geometry
                + ", rememberOutline=" + this.rememberOutline + "]";
    }
}

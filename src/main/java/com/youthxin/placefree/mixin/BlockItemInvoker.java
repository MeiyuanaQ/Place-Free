package com.youthxin.placefree.mixin;

import javax.annotation.Nullable;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Exposes the item's own read-only placement-state resolution, including subclass dispatch. */
@Mixin(BlockItem.class)
public interface BlockItemInvoker {
    @Nullable
    @Invoker("getPlacementState")
    BlockState placefree$getPlacementState(BlockPlaceContext context);
}

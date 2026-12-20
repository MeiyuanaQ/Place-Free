package com.youthxin.placefree.placement;

import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.state.BlockState;

/** Statically baked block-entity model families available on both logical sides. */
public final class PlacementEntityVisuals {
    private PlacementEntityVisuals() {
    }

    /** A family has a declared local model; arbitrary entity renderers are never executed. */
    public static boolean supports(BlockState state) {
        return state.getBlock() instanceof ChestBlock
                || state.getBlock() instanceof EnderChestBlock
                || state.getBlock() instanceof BedBlock
                || state.getBlock() instanceof BannerBlock
                || state.getBlock() instanceof WallBannerBlock
                || state.getBlock() instanceof EnchantingTableBlock
                || state.getBlock() instanceof ShulkerBoxBlock;
    }
}

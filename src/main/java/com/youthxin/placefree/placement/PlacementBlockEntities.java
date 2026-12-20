package com.youthxin.placefree.placement;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Vanilla-compatible block-item component capture and isolated block-entity restoration. */
public final class PlacementBlockEntities {
    private PlacementBlockEntities() {
    }

    /** The pure part of {@code BlockItem.updateBlockStateFromTag}, without its world write. */
    public static BlockState applyItemState(BlockState state, ItemStack source) {
        return source.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY).apply(state);
    }

    /**
     * Captures the same block-entity data and components that {@code BlockItem.place} applies
     * after its world write. The synthetic entity is never added to the level or ticked.
     */
    @Nullable
    public static CompoundTag capture(
            Level level, @Nullable Player player, BlockPos pos, BlockState state, ItemStack source) {
        if (!(state.getBlock() instanceof EntityBlock entityBlock)) {
            return null;
        }
        BlockEntity blockEntity = entityBlock.newBlockEntity(pos, state);
        if (blockEntity == null) {
            return null;
        }
        blockEntity.setLevel(level);
        CustomData customData = source.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY);
        if (!customData.isEmpty()
                && level.getServer() != null
                && (level.isClientSide
                        || !blockEntity.onlyOpCanSetNbt()
                        || player != null && player.canUseGameMasterBlocks())) {
            customData.loadInto(blockEntity, level.registryAccess());
        }
        blockEntity.applyComponentsFromItemStack(source);
        CompoundTag snapshot = blockEntity.saveWithoutMetadata(level.registryAccess());
        return snapshot.isEmpty() ? null : snapshot;
    }

    /**
     * Restores content into a fresh entity whose type and position come from the record, never
     * from snapshot metadata. A null snapshot preserves the legacy no-entity loot behavior.
     */
    @Nullable
    public static BlockEntity restore(BlockPlacement placement, Level level, BlockPos pos) {
        CompoundTag snapshot = placement.blockEntityData();
        if (snapshot == null || !(placement.state().getBlock() instanceof EntityBlock entityBlock)) {
            return null;
        }
        BlockEntity blockEntity = entityBlock.newBlockEntity(pos, placement.state());
        if (blockEntity == null) {
            return null;
        }
        blockEntity.setLevel(level);
        blockEntity.loadWithComponents(snapshot, level.registryAccess());
        return blockEntity;
    }

    /**
     * Runs vanilla loot with a level-bound synthetic entity. Nameable containers such as chests
     * release their contents separately in vanilla {@code onRemove}; synthetic records reproduce
     * that tail only when the loot result did not already copy {@code CONTAINER} (shulker boxes).
     */
    public static void dropResources(
            BlockPlacement placement, ServerLevel level, Player player, ItemStack tool) {
        BlockPos pos = placement.center().blockPos();
        BlockEntity blockEntity = restore(placement, level, pos);
        if (!(blockEntity instanceof Container container)) {
            Block.dropResources(placement.state(), level, pos, blockEntity, player, tool);
            return;
        }
        List<ItemStack> drops = Block.getDrops(placement.state(), level, pos, blockEntity, player, tool);
        NonNullList<ItemStack> items = NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
        for (int slot = 0; slot < items.size(); slot++) {
            items.set(slot, container.getItem(slot));
        }
        ItemContainerContents contents = ItemContainerContents.fromItems(items);
        boolean copied = drops.stream().anyMatch(drop -> contents.equals(drop.get(DataComponents.CONTAINER)));
        drops.forEach(drop -> Block.popResource(level, pos, drop));
        if (!contents.equals(ItemContainerContents.EMPTY) && !copied) {
            Containers.dropContents(level, pos, container);
        }
    }
}

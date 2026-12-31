package com.youthxin.placefree.placement;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.network.PacketDistributor;

/** Server-side placement writes, feedback, authoritative consumption and client notification. */
final class PlacementCommit {
    sealed interface TransformDecision {
        record Accept(Placement original, LevelChunk origin, Placement stored, Placement transformed)
                implements TransformDecision {}

        record Reject(Placement original) implements TransformDecision {}
    }

    private PlacementCommit() {}

    /** Stores a resolved placement, then plays feedback, consumes the source and notifies trackers. */
    static Optional<Placement> place(ServerLevel level, Player player, ItemStack source, Placement placement) {
        PlacementPos center = placement.center();
        ChunkPos chunkPos = center.chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return Optional.empty();
        }
        PlacementStorage.of(chunk).add(placement);
        playPlaceSound(level, player, placement);
        // Consumption follows the place sound and only ever runs after the record landed
        // (spec D): an unloaded chunk returns before this point and consumes nothing.
        consumeSource(player, source, placement);
        PacketDistributor.sendToPlayersTrackingChunk(level, chunkPos, new PlacementPlacedPayload(placement));
        return Optional.of(placement);
    }

    /** Restores a resolved record only after its outline was removed, then runs the place tail. */
    static Optional<Placement> restore(
            ServerLevel level,
            Player player,
            ItemStack source,
            PlacementStorage storage,
            PlacementOutline outline,
            Placement placement) {
        if (!storage.removeOutline(outline)) {
            return Optional.empty();
        }
        storage.add(placement);
        playPlaceSound(level, player, placement);
        consumeSource(player, source, placement);
        sendChunkSnapshot(level, placement.center().chunkPos());
        return Optional.of(placement);
    }

    /** Removes exactly the resolved outline and resends its layer only after removal succeeds. */
    static boolean clearOutline(ServerLevel level, PlacementStorage storage, PlacementOutline outline) {
        if (!storage.removeOutline(outline)) {
            return false;
        }
        sendChunkSnapshot(level, outline.center().chunkPos());
        return true;
    }

    /** Uses an item placement: take one, take half while sneaking, or restock a matching stack. */
    static Optional<Placement> retrieveOne(
            ServerLevel level, Player player, ItemPlacement placement, PlacementOutline outline, boolean sneaking) {
        if (sneaking) {
            ItemStack source = player.getMainHandItem();
            int transfer = Math.min(
                    source.getCount(), placement.stack().getMaxStackSize() - placement.count());
            if (transfer > 0 && ItemStack.isSameItemSameComponents(source, placement.stack())) {
                return restock(level, player, placement, source, transfer);
            }
            return retrieveAmount(level, player, placement, outline, Math.max(1, placement.count() / 2));
        }
        return retrieveAmount(level, player, placement, outline, 1);
    }

    /**
     * Commits an already resolved native result; the caller owns any item rollback on failure.
     * A null placement is the native algorithm's final air state and deletes the record; a
     * non-null one replaces it in place. Success replays the captured sound and sends exactly
     * one single-record packet to the chunk's trackers; failure writes nothing and sends nothing.
     */
    static boolean commitInteraction(
            ServerLevel level, ServerPlayer player, BlockPlacement target, PlacementInteraction.Result result) {
        ChunkPos chunkPos = target.center().chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return false;
        }
        PlacementStorage storage = PlacementStorage.of(chunk);
        BlockPlacement replacement = result.placement();
        boolean committed = replacement == null
                ? storage.remove(target)
                : storage.replace(target, replacement);
        if (!committed) {
            return false;
        }
        result.replayEffects(level, player);
        PacketDistributor.sendToPlayersTrackingChunk(
                level,
                chunkPos,
                replacement == null
                        ? new PlacementBrokenPayload(target)
                        : new PlacementPlacedPayload(replacement, target));
        return true;
    }

    /** Replaces one exact stored record's geometry, notifying trackers only after a successful swap. */
    static Optional<Placement> upgradeGeometry(
            ServerLevel level, PlacementStorage storage, ItemPlacement stored, ItemPlacement replacement) {
        if (!storage.replace(stored, replacement)) {
            return Optional.empty();
        }
        PacketDistributor.sendToPlayersTrackingChunk(
                level, stored.center().chunkPos(), new PlacementPlacedPayload(replacement, stored));
        return Optional.of(replacement);
    }

    /** Moves a held matching stack into the placement before consuming the authoritative source. */
    private static Optional<Placement> restock(
            ServerLevel level, Player player, ItemPlacement placement, ItemStack source, int transfer) {
        ChunkPos chunkPos = placement.center().chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return Optional.empty();
        }
        PlacementStorage storage = PlacementStorage.of(chunk);
        if (!storage.remove(placement)) {
            return Optional.empty();
        }
        ItemPlacement restocked = new ItemPlacement(
                placement.center(),
                placement.stack().copyWithCount(placement.count() + transfer),
                placement.transform(),
                placement.geometry(),
                placement.rememberOutline());
        storage.add(restocked);
        playPlaceSound(level, player, restocked);
        source.shrink(transfer);
        sendChunkSnapshot(level, chunkPos);
        return Optional.of(placement);
    }

    /** Retrieves the requested amount, routing a whole stack through the same atomic whole-stack path. */
    private static Optional<Placement> retrieveAmount(
            ServerLevel level, Player player, ItemPlacement placement, PlacementOutline outline, int amount) {
        if (placement.count() == amount) {
            return retrieveWhole(level, player, placement, outline);
        }
        ChunkPos chunkPos = placement.center().chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return Optional.empty();
        }
        Inventory inventory = player.getInventory();
        List<ItemStack> snapshot = snapshotInventory(inventory);
        ItemStack toInsert = placement.stack().copyWithCount(amount);
        // Vanilla insertion handles damaged and unstackable items; any remainder rolls everything back.
        inventory.add(toInsert);
        if (!toInsert.isEmpty()) {
            restoreInventory(inventory, snapshot);
            return Optional.empty();
        }
        PlacementStorage storage = PlacementStorage.of(chunk);
        if (!storage.remove(placement)) {
            restoreInventory(inventory, snapshot);
            return Optional.empty();
        }
        ItemPlacement remainder = new ItemPlacement(
                placement.center(),
                placement.stack().copyWithCount(placement.count() - amount),
                placement.transform(),
                placement.geometry(),
                placement.rememberOutline());
        storage.add(remainder);
        playItemRemoveSound(level, placement);
        sendChunkSnapshot(level, chunkPos);
        return Optional.of(placement);
    }

    /** Returns the insertable portion and leaves any remainder in the world; zero insertion rolls back. */
    private static Optional<Placement> retrieveWhole(
            ServerLevel level, Player player, ItemPlacement placement, PlacementOutline outline) {
        ChunkPos chunkPos = placement.center().chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return Optional.empty();
        }
        Inventory inventory = player.getInventory();
        List<ItemStack> snapshot = snapshotInventory(inventory);
        ItemStack toInsert = placement.stack().copy();
        int storedCount = toInsert.getCount();
        // Vanilla insertion merges matching stacks first and leaves only the uninsertable count here.
        inventory.add(toInsert);
        int insertedCount = storedCount - toInsert.getCount();
        PlacementStorage storage = PlacementStorage.of(chunk);
        if (insertedCount == 0 || !storage.remove(placement)) {
            restoreInventory(inventory, snapshot);
            return Optional.empty();
        }
        // No world write or notification until both insertion and record removal succeed.
        if (toInsert.isEmpty()) {
            storage.addOutline(outline);
        } else {
            storage.add(new ItemPlacement(
                    placement.center(),
                    placement.stack().copyWithCount(toInsert.getCount()),
                    placement.transform(),
                    placement.geometry(),
                    placement.rememberOutline()));
        }
        playItemRemoveSound(level, placement);
        sendChunkSnapshot(level, chunkPos);
        return Optional.of(placement);
    }

    /** Commits whole-stack item retrieval or the zero-grid-write vanilla block break tail. */
    static Optional<Placement> breakPlacement(
            ServerLevel level, Player player, Placement placement, ItemStack tool, PlacementOutline outline) {
        if (placement instanceof ItemPlacement item) {
            return retrieveWhole(level, player, item, outline);
        }
        BlockPlacement block = (BlockPlacement) placement;
        ChunkPos chunkPos = block.center().chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return Optional.empty();
        }
        PlacementStorage storage = PlacementStorage.of(chunk);
        if (!storage.remove(block)) {
            return Optional.empty();
        }
        storage.addOutline(outline);
        BlockPos pos = block.center().blockPos();
        BlockState state = block.state();
        // The client attack is suppressed, so the server broadcasts vanilla break feedback.
        level.levelEvent(2001, pos, Block.getId(state));
        if (!player.isCreative()) {
            // Loot sees the tool before durability loss; the grid block itself is never removed.
            ItemStack toolBeforeBreak = tool.copy();
            boolean canHarvest = state.canHarvestBlock(level, pos, player);
            tool.mineBlock(level, state, pos, player);
            if (canHarvest) {
                PlacementBlockEntities.dropResources(block, level, player, toolBeforeBreak);
            }
        }
        sendChunkSnapshot(level, chunkPos);
        return Optional.of(block);
    }

    /** Applies a resolved transform, or sends typed rejection feedback before the origin snapshot. */
    static void transform(ServerLevel level, ServerPlayer player, TransformDecision decision) {
        switch (decision) {
            case TransformDecision.Reject reject -> rejectTransform(level, player, reject.original());
            case TransformDecision.Accept accept -> {
                Placement original = accept.original();
                Placement record = accept.transformed();
                ChunkPos originChunk = original.center().chunkPos();
                ChunkPos targetChunk = record.center().chunkPos();
                boolean crossing = !targetChunk.equals(originChunk);
                if (crossing) {
                    LevelChunk target = level.getChunkSource().getChunk(targetChunk.x, targetChunk.z, false);
                    if (target == null) {
                        rejectTransform(level, player, original);
                        return;
                    }
                    PlacementStorage.of(accept.origin()).remove(accept.stored());
                    PlacementStorage.of(target).add(record);
                } else {
                    PlacementStorage storage = PlacementStorage.of(accept.origin());
                    storage.remove(accept.stored());
                    storage.add(record);
                }
                if (crossing) {
                    sendChunkSnapshot(level, targetChunk);
                }
                sendChunkSnapshot(level, originChunk);
            }
        }
    }

    private static void rejectTransform(ServerLevel level, ServerPlayer player, Placement original) {
        PacketDistributor.sendToPlayer(player, new PlacementTransformRejectedPayload(original));
        sendChunkSnapshot(level, original.center().chunkPos());
    }

    private static void playItemRemoveSound(ServerLevel level, ItemPlacement placement) {
        level.playSound(
                null,
                placement.center().blockPos(),
                SoundEvents.ITEM_FRAME_REMOVE_ITEM,
                SoundSource.BLOCKS,
                1.0F,
                1.0F);
    }

    static List<ItemStack> snapshotInventory(Inventory inventory) {
        List<ItemStack> snapshot = new ArrayList<>(inventory.getContainerSize());
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            snapshot.add(inventory.getItem(i).copy());
        }
        return snapshot;
    }

    static void restoreInventory(Inventory inventory, List<ItemStack> snapshot) {
        for (int i = 0; i < snapshot.size(); i++) {
            inventory.setItem(i, snapshot.get(i));
        }
    }

    /**
     * Consumes the authoritative item source after storage succeeds (spec D): a block placement
     * consumes one, with vanilla's creative instabuild exemption inside {@link ItemStack#consume};
     * an item placement shrinks by its stored count, guarded by item+components identity so a
     * swapped source is never shrunk (no creative exemption, the existing rule).
     */
    static void consumeSource(Player player, ItemStack source, Placement placement) {
        if (placement instanceof BlockPlacement) {
            source.consume(1, player);
        } else if (placement instanceof ItemPlacement item) {
            if (ItemStack.isSameItemSameComponents(source, item.stack())) {
                source.shrink(item.count());
            }
        }
    }

    /**
     * Free placement never runs the item's or {@code BlockItem#place} vanilla path on either side,
     * so the server broadcast excludes nobody — the actor hears the placement sound like every
     * tracking client.
     */
    static void playPlaceSound(ServerLevel level, Player player, Placement placement) {
        PlacementPos center = placement.center();
        if (placement instanceof BlockPlacement block) {
            SoundType soundType = block.state().getSoundType(level, center.blockPos(), player);
            level.playSound(
                    null,
                    center.blockX(),
                    center.blockY(),
                    center.blockZ(),
                    soundType.getPlaceSound(),
                    SoundSource.BLOCKS,
                    (soundType.getVolume() + 1.0F) / 2.0F,
                    soundType.getPitch() * 0.8F);
        } else if (placement instanceof ItemPlacement) {
            level.playSound(
                    null,
                    center.blockX(),
                    center.blockY(),
                    center.blockZ(),
                    SoundEvents.ITEM_FRAME_ADD_ITEM,
                    SoundSource.BLOCKS,
                    1.0F,
                    1.0F);
        }
    }

    /** Resends the authoritative full layer, including its attachment sync side effects. */
    static void sendChunkSnapshot(ServerLevel level, ChunkPos chunkPos) {
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return;
        }
        if (PlacementStorage.existing(chunk).isEmpty()) {
            // Default creation syncs a present empty attachment. A removal packet would bypass
            // read() and therefore skip the client's section-dirty side effects.
            PlacementStorage.of(chunk);
            return;
        }
        chunk.syncData(PlacementAttachments.BLOCK_PLACEMENTS.get());
    }
}

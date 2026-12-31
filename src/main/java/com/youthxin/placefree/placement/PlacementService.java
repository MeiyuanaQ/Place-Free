package com.youthxin.placefree.placement;

import com.youthxin.placefree.mixin.BlockItemInvoker;
import javax.annotation.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Free placement and block breaking. {@link #resolve} and {@code resolveCandidate} are the
 * shared read-only candidate path used by both the server write and the client preview;
 * {@code PlacementCommit} owns the server-only writes. The requested {@link PlacementForm} decides the path:
 * BLOCK uses the placement context and state-derived box; ITEM becomes an item placement carrying
 * the current slot's actual count (spec Q3/Q13/Q24). A BLOCK request without a held BlockItem is
 * rejected. Placement never calls {@link BlockItem#place}, so the clicked vanilla
 * position stays untouched; breaking only ever removes placement records, never the co-located
 * vanilla block.
 */
public final class PlacementService {
    private static final Map<UUID, BreakSession> BREAK_SESSIONS = new HashMap<>();
    /**
     * Trust-boundary bound for the client-supplied depth scalar: far past any legitimate
     * push/pull, but keeps a forged request from generating chunks at arbitrary distance.
     */
    private static final double MAX_DEPTH_OFFSET = 64.0;
    private static final ThreadLocal<Boolean> IGNORE_PLACEMENT_ENTITY_OBSTRUCTION = new ThreadLocal<>();

    /** True only while resolving a free-placement state through the item's own placement logic. */
    public static boolean shouldIgnorePlacementEntityObstruction() {
        return Boolean.TRUE.equals(IGNORE_PLACEMENT_ENTITY_OBSTRUCTION.get());
    }

    private record BreakSession(BlockPlacement target, ItemStack startingTool, long startGameTime) {
    }

    private PlacementService() {
    }

    /**
     * The free-placement mode whitelist: creative and survival place; adventure and spectator
     * stay rejected, exactly vanilla {@link GameType#isBlockPlacingRestricted()}. The client
     * gates on the synced game mode (Minecraft.gameMode.getPlayerMode()) because mayBuild never
     * reaches the client — ClientboundPlayerAbilitiesPacket omits it — while the server gates on
     * {@link Player#mayBuild()}, which the game mode keeps in sync.
     */
    public static boolean canFreePlace(GameType gameType) {
        return !gameType.isBlockPlacingRestricted();
    }

    /** The server-authoritative gate: abilities.mayBuild is true for creative and survival only. */
    private static boolean canFreePlace(Player player) {
        return player.mayBuild();
    }

    /**
     * The request entry point: the server re-picks from the player's own ray, so a turned-away
     * client can never place at a stale aim. A targeted placement wins ties against the vanilla
     * hit and defines its own surface: the exact OBB strike point and outward world normal (the
     * exit face when the eye is inside). Only a BLOCK hit defines a placement surface. The
     * client's depth and transform parameters are sanitized server-side and applied to that
     * server-computed surface, never a client position (issues 11/12); the requested form is
     * validated against the held item (issue 14).
     */
    public static Optional<Placement> place(
            ServerLevel level, Player player, InteractionHand hand, double depth, PlacementTransform transform,
            PlacementForm form) {
        return place(level, player, hand, depth, transform, form, null);
    }

    public static Optional<Placement> place(
            ServerLevel level,
            Player player,
            InteractionHand hand,
            double depth,
            PlacementTransform transform,
            PlacementForm form,
            @Nullable ItemGeometry geometry) {
        return resolve(level, player, hand, depth, transform, form, geometry)
                .flatMap(p -> PlacementCommit.place(level, player, player.getItemInHand(hand), p));
    }

    public static Optional<Placement> place(
            ServerLevel level,
            Player player,
            InteractionHand hand,
            BlockHitResult hit,
            double depth,
            PlacementTransform transform,
            PlacementForm form) {
        return place(level, player, hand, hit, depth, transform, form, null);
    }

    public static Optional<Placement> place(
            ServerLevel level,
            Player player,
            InteractionHand hand,
            BlockHitResult hit,
            double depth,
            PlacementTransform transform,
            PlacementForm form,
            @Nullable ItemGeometry geometry) {
        return resolveCandidate(level, player, hand, hit, surfaceOf(hit), depth, transform, form, geometry)
                .flatMap(p -> PlacementCommit.place(level, player, player.getItemInHand(hand), p));
    }

    /**
     * The shared read-only candidate resolution: a fresh pick from the player's own ray plus the
     * targeting dispatch, with no world writes. Used by both the server write path and the client
     * ghost preview, so the previewed placement is exactly what the server would place.
     */
    public static Optional<Placement> resolve(
            Level level, Player player, InteractionHand hand, double depth, PlacementTransform transform,
            PlacementForm form) {
        return resolve(level, player, hand, depth, transform, form, null);
    }

    /**
     * The same candidate resolution with the client-measured item geometry snapshot. The snapshot
     * is sanitized at {@link #resolveCandidate}; block placements ignore it.
     */
    public static Optional<Placement> resolve(
            Level level,
            Player player,
            InteractionHand hand,
            double depth,
            PlacementTransform transform,
            PlacementForm form,
            @Nullable ItemGeometry geometry) {
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        Optional<PlacementTargeting.Target> target = PlacementTargeting.pick(level, player, hit);
        if (target.isPresent()) {
            PlacementTargeting.Target placementTarget = target.get();
            return resolveCandidate(
                    level,
                    player,
                    hand,
                    placementTarget.surfaceHit(),
                    new PlacementShape.Hit(placementTarget.location(), placementTarget.normal()),
                    depth,
                    transform,
                    form,
                    geometry);
        }
        if (hit instanceof BlockHitResult blockHit) {
            return resolveCandidate(
                    level, player, hand, blockHit, surfaceOf(blockHit), depth, transform, form, geometry);
        }
        return Optional.empty();
    }

    /** The vanilla block-hit surface: strike point plus the snapped face normal. */
    private static PlacementShape.Hit surfaceOf(BlockHitResult hit) {
        return new PlacementShape.Hit(
                hit.getLocation(), Vec3.atLowerCornerOf(hit.getDirection().getNormal()));
    }

    private static Optional<Placement> resolveCandidate(
            Level level,
            Player player,
            InteractionHand hand,
            BlockHitResult hit,
            PlacementShape.Hit surface,
            double depth,
            PlacementTransform transform,
            PlacementForm form,
            @Nullable ItemGeometry geometry) {
        return resolveCandidate(
                level, player, hand, player.getItemInHand(hand), hit, surface, depth, transform, form, geometry);
    }

    /**
     * The same candidate resolution with an explicit item source. Form gate, sanitize and
     * placeAgainst stay shared, so the candidate is fully determined by the source stack.
     */
    private static Optional<Placement> resolveCandidate(
            Level level,
            Player player,
            InteractionHand hand,
            ItemStack stack,
            BlockHitResult hit,
            PlacementShape.Hit surface,
            double depth,
            PlacementTransform transform,
            PlacementForm form,
            @Nullable ItemGeometry geometry) {
        if (!canFreePlace(player)) {
            return Optional.empty();
        }
        if (stack.isEmpty()) {
            return Optional.empty();
        }
        // The re-pick can miss when the player turns away; only a BLOCK hit defines a placement
        // surface.
        if (hit.getType() != HitResult.Type.BLOCK) {
            return Optional.empty();
        }
        // Trust boundary (issue 14): the requested form must match the held item. A forged BLOCK
        // request for a non-BlockItem is rejected; BlockItems follow the client's persistent
        // toggle state, every other item is always an item placement (spec Q24).
        boolean isBlockItem = stack.getItem() instanceof BlockItem;
        if (!form.isCompatible(isBlockItem)) {
            return Optional.empty();
        }
        double offset = Double.isFinite(depth)
                ? Mth.clamp(depth, -MAX_DEPTH_OFFSET, MAX_DEPTH_OFFSET)
                : 0.0;
        PlacementRotation rotation = sanitizeRotation(transform.rotation());
        if (form == PlacementForm.ITEM) {
            return resolveItem(
                    level, stack, surface, offset, rotation, transform.scale(), ItemGeometry.sanitize(geometry));
        }
        BlockItem blockItem = (BlockItem) stack.getItem();
        if (!blockItem.getBlock().isEnabled(level.enabledFeatures())) {
            return Optional.empty();
        }
        BlockPlaceContext context = new BlockPlaceContext(player, hand, stack, hit);
        context = blockItem.updatePlacementContext(context);
        if (context == null) {
            return Optional.empty();
        }
        BlockState state = resolvePlacementState(blockItem, context);
        // Non-MODEL visuals require a declared static family; arbitrary entity renderers are not
        // admitted speculatively and never become a per-frame fallback.
        if (state == null
                || (state.getRenderShape() != RenderShape.MODEL
                        && !PlacementEntityVisuals.supports(state))) {
            return Optional.empty();
        }
        state = PlacementBlockEntities.applyItemState(state, stack);
        CompoundTag blockEntityData =
                PlacementBlockEntities.capture(level, player, context.getClickedPos(), state, stack);
        // Empty vanilla collision is a physical property, not an admission failure. LocalBox
        // retains the visual shape for targeting and rendering; PlacementCollisions skips the
        // record before voxelization when neither the state nor its derived second part collides.
        // The scale is client-supplied: snap to the 0.05 storage grid and clamp to the block range,
        // applied to the server-computed surface (issues 11/12).
        PlacementTransform sanitized = new PlacementTransform(
                rotation, PlacementTransform.sanitizeBlockScale(transform.scale()));
        PlacementPos center =
                PlacementShape.placeAgainst(surface, sanitized, PlacementShape.LocalBox.of(state), offset);
        return Optional.of(new BlockPlacement(center, state, sanitized, true, blockEntityData));
    }

    @Nullable
    private static BlockState resolvePlacementState(BlockItem blockItem, BlockPlaceContext context) {
        Boolean previousObstructionPolicy = IGNORE_PLACEMENT_ENTITY_OBSTRUCTION.get();
        IGNORE_PLACEMENT_ENTITY_OBSTRUCTION.set(Boolean.TRUE);
        try {
            return ((BlockItemInvoker) blockItem).placefree$getPlacementState(context);
        } finally {
            if (previousObstructionPolicy == null) {
                IGNORE_PLACEMENT_ENTITY_OBSTRUCTION.remove();
            } else {
                IGNORE_PLACEMENT_ENTITY_OBSTRUCTION.set(previousObstructionPolicy);
            }
        }
    }

    /**
     * Item-form placements (spec Q24): non-BlockItems and BlockItems toggled to item form. The
     * whole current-slot stack becomes the placement count, never gathered from other slots.
     * BlockItems use the default-state box, other items the 1/16 thin box (issue 45); the wider
     * 0.25x-2x item scale range stays (Q3/Q5/Q8).
     */
    private static Optional<Placement> resolveItem(
            Level level,
            ItemStack stack,
            PlacementShape.Hit surface,
            double depth,
            PlacementRotation rotation,
            float scale,
            @Nullable ItemGeometry geometry) {
        if (!stack.isItemEnabled(level.enabledFeatures())) {
            return Optional.empty();
        }
        PlacementTransform sanitized =
                new PlacementTransform(rotation, PlacementTransform.sanitizeItemScale(scale));
        // A measured snapshot is the client's trusted model box; otherwise the legacy 1/16 (or
        // item-form block) box keeps old saves and old clients placeable. The server never
        // rebuilds the model; the snapshot itself is the trust boundary.
        PlacementShape.LocalBox box =
                geometry != null ? geometry.box() : ItemPlacement.boxFor(stack);
        PlacementPos center = PlacementShape.placeAgainst(surface, sanitized, box, depth);
        return Optional.of(new ItemPlacement(center, stack, sanitized, geometry, true));
    }

    /**
     * Trust-boundary sanitize for the client-supplied rotation: non-finite angles become zero;
     * finite angles normalize to [0, 360) and snap to the common half-degree storage grid.
     */
    private static PlacementRotation sanitizeRotation(PlacementRotation rotation) {
        return new PlacementRotation(
                sanitizeAngle(rotation.x()), sanitizeAngle(rotation.y()), sanitizeAngle(rotation.z()));
    }

    private static float sanitizeAngle(float degrees) {
        if (!Float.isFinite(degrees)) {
            return 0.0F;
        }
        double normalized = degrees % 360.0;
        if (normalized < 0.0) {
            normalized += 360.0;
        }
        long steps = Math.round(normalized / PlacementRotation.STORAGE_STEP_DEGREES);
        return steps >= 360 / PlacementRotation.STORAGE_STEP_DEGREES
                ? 0.0F
                : steps * PlacementRotation.STORAGE_STEP_DEGREES;
    }

    /**
     * Server-authoritative outline restore (spec Q23): the outline at the named center becomes a
     * real placement again, atomically inside its chunk's storage — the record only lands once
     * the outline was actually removed. The outline must be remembered and the server re-picks
     * from the player's own ray, requiring the struck outline's center to equal the declared one,
     * with the main hand as the source. The tail mirrors {@link PlacementCommit#place}: place sound, source
     * consumption, then the full-layer snapshot.
     */
    public static Optional<Placement> restore(ServerLevel level, ServerPlayer player, PlacementPos center) {
        if (!canFreePlace(player)) {
            return Optional.empty();
        }
        ChunkPos chunkPos = center.chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return Optional.empty();
        }
        Optional<PlacementStorage> storage = PlacementStorage.existing(chunk);
        if (storage.isEmpty()) {
            return Optional.empty();
        }
        PlacementOutline outline = storage.get().outlineAt(center).orElse(null);
        if (outline == null || !outline.remembered()) {
            return Optional.empty();
        }
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        PlacementTargeting.Target realTarget = PlacementTargeting.pick(level, player, hit).orElse(null);
        BlockPos regionCenter =
                PlacementOutlineTargeting.regionCenter(realTarget, hit, player.blockPosition());
        Optional<PlacementOutlineTargeting.Target> picked =
                PlacementOutlineTargeting.pick(level, player, hit, realTarget, regionCenter);
        if (picked.isEmpty() || !picked.get().outline().center().equals(center)) {
            return Optional.empty();
        }
        ItemStack source = player.getMainHandItem();
        Optional<Placement> restored = restoredRecord(level, player, outline, source);
        if (restored.isEmpty()) {
            return Optional.empty();
        }
        Placement record = restored.get();
        return PlacementCommit.restore(level, player, source, storage.get(), outline, record);
    }

    /**
     * Server-authoritative restore: match the outline's content, then resolve a fresh state from
     * the actual source through the item's own placement logic. A virtual air origin prevents the
     * remembered evolved state from merging into itself; the old block-entity content is dropped
     * and the new source is captured against the remembered pose.
     */
    public static Optional<Placement> restoredRecord(
            Level level, @Nullable Player player, PlacementOutline outline, ItemStack source) {
        Optional<Placement> matched = restoredRecord(outline, source);
        if (matched.isEmpty() || !(matched.orElseThrow() instanceof BlockPlacement block)
                || !(source.getItem() instanceof BlockItem blockItem)) {
            return matched;
        }
        BlockPos origin = block.center().blockPos();
        BlockState state = block.state();
        if (player != null) {
            try (PlacementInteraction.Capture ignored = new PlacementInteraction.Capture(
                    level, player, origin, Blocks.AIR.defaultBlockState())) {
                BlockPlaceContext context = new BlockPlaceContext(
                        level, player, InteractionHand.MAIN_HAND, source,
                        new BlockHitResult(Vec3.atCenterOf(origin), Direction.UP, origin, false));
                context = blockItem.updatePlacementContext(context);
                if (context == null) {
                    return Optional.empty();
                }
                state = resolvePlacementState(blockItem, context);
            }
            if (state == null) {
                return Optional.empty();
            }
            state = PlacementBlockEntities.applyItemState(state, source);
        }
        CompoundTag blockEntityData = PlacementBlockEntities.capture(
                level, player, origin, state, source);
        return Optional.of(new BlockPlacement(
                block.center(), state, block.transform(), block.rememberOutline(), blockEntityData));
    }

    /**
     * The pure restore match and client gate: the source must be the outline's own content — the
     * same block for block content, the same item and components for item content. A block match
     * exposes only the source item's base state (plus its block-state component), never the
     * remembered evolved state; the server overload replaces that base with the item's fresh
     * context-resolved placement state. Both paths keep the outline's center, form and transform,
     * never the global form toggle. An item restore takes the whole current source stack as its
     * count (the outline content is normalized to one item; the count only ever comes from the
     * slot at restore time). The remembered marker is inherited, so a restored placement leaves
     * the same outline kind on its next removal. Block-entity content is deliberately absent;
     * the server overload recaptures the new source.
     */
    public static Optional<Placement> restoredRecord(PlacementOutline outline, ItemStack source) {
        Placement content = outline.content();
        if (content instanceof BlockPlacement block) {
            if (source.getItem() instanceof BlockItem blockItem && blockItem.getBlock() == block.state().getBlock()) {
                BlockState restoredState = PlacementBlockEntities.applyItemState(
                        blockItem.getBlock().defaultBlockState(), source);
                return Optional.of(new BlockPlacement(
                        content.center(), restoredState, content.transform(), outline.remembered()));
            }
            return Optional.empty();
        }
        ItemPlacement item = (ItemPlacement) content;
        if (source.isEmpty() || !ItemStack.isSameItemSameComponents(source, item.stack())) {
            return Optional.empty();
        }
        return Optional.of(new ItemPlacement(
                item.center(), source.copy(), item.transform(), item.geometry(), outline.remembered()));
    }

    /**
     * Server-authoritative individual outline clear (spec §4, D9): the entry-key + sneak + left
     * chord names one outline center and deletes exactly that record. The claim is re-validated
     * like the off-field {@link #restore} — mayBuild, a remembered outline stored at the declared
     * center, and the server's own ray re-pick striking that same outline inside the aim region —
     * so a client-reported hit is never trusted. Nothing is placed and no source stack is touched:
     * the record is removed and the full-layer snapshot follows. There is no batch exit.
     */
    public static boolean clearOutline(ServerLevel level, ServerPlayer player, PlacementPos center) {
        if (!canFreePlace(player)) {
            return false;
        }
        ChunkPos chunkPos = center.chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return false;
        }
        Optional<PlacementStorage> storage = PlacementStorage.existing(chunk);
        if (storage.isEmpty()) {
            return false;
        }
        PlacementOutline outline = storage.get().outlineAt(center).orElse(null);
        if (outline == null || !outline.remembered()) {
            return false;
        }
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        PlacementTargeting.Target realTarget = PlacementTargeting.pick(level, player, hit).orElse(null);
        BlockPos regionCenter =
                PlacementOutlineTargeting.regionCenter(realTarget, hit, player.blockPosition());
        Optional<PlacementOutlineTargeting.Target> picked =
                PlacementOutlineTargeting.pick(level, player, hit, realTarget, regionCenter);
        if (picked.isEmpty() || !picked.get().outline().center().equals(center)) {
            return false;
        }
        return PlacementCommit.clearOutline(level, storage.get(), outline);
    }

    /**
     * Server-authoritative break request. The target is recomputed from the player's own ray;
     * creative (and insta-mineable) targets commit immediately. Survival sessions are tracked
     * separately and never trust a client-reported progress.
     */
    public static Optional<Placement> startBreaking(ServerLevel level, Player player) {
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        Optional<PlacementTargeting.Target> target = PlacementTargeting.pick(level, player, hit);
        if (target.isEmpty()) {
            abortBreaking(player);
            return Optional.empty();
        }
        ItemStack tool = player.getMainHandItem();
        return startBreakingPicked(level, player, target.get().placement(), tool);
    }

    /**
     * Target-bound START: the server re-picks its own ray and requires the claimed record to
     * equal that pick in full and still exist in chunk storage. A repeated or stale START for
     * an already-removed placement never falls through to whatever sits behind it.
     */
    public static Optional<Placement> startBreaking(
            ServerLevel level, Player player, @Nullable Placement target) {
        if (target == null) {
            return Optional.empty();
        }
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        PlacementTargeting.Target picked = PlacementTargeting.pick(level, player, hit).orElse(null);
        if (picked == null || !target.equals(picked.placement()) || !isStoredRecord(level, target)) {
            return Optional.empty();
        }
        ItemStack tool = player.getMainHandItem();
        return startBreakingPicked(level, player, picked.placement(), tool);
    }

    /**
     * Survival release: re-pick the current target and tool, then apply the vanilla delayed-break
     * threshold {@code progress * (elapsed + 1) >= 0.7}. Any mismatch only clears the session.
     */
    public static Optional<Placement> stopBreaking(ServerLevel level, Player player) {
        BreakSession session = BREAK_SESSIONS.remove(player.getUUID());
        if (session == null) {
            return Optional.empty();
        }
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        Optional<PlacementTargeting.Target> current = PlacementTargeting.pick(level, player, hit);
        if (current.isEmpty() || !current.get().placement().equals(session.target())) {
            return Optional.empty();
        }
        ItemStack tool = player.getMainHandItem();
        return finishBreaking(level, player, session, tool);
    }

    /**
     * Target-bound STOP: every STOP consumes the active session at entry, so a target or ray
     * mismatch terminates the session without breaking. Only a claim equal to the session's
     * target (and still matching the server's own ray pick and stored record) breaks.
     */
    public static Optional<Placement> stopBreaking(
            ServerLevel level, Player player, @Nullable Placement target) {
        BreakSession session = BREAK_SESSIONS.remove(player.getUUID());
        if (session == null || target == null || !session.target().equals(target)) {
            return Optional.empty();
        }
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        Optional<PlacementTargeting.Target> current = PlacementTargeting.pick(level, player, hit);
        if (current.isEmpty() || !current.get().placement().equals(session.target())
                || !isStoredRecord(level, session.target())) {
            return Optional.empty();
        }
        ItemStack tool = player.getMainHandItem();
        return finishBreaking(level, player, session, tool);
    }

    /**
     * Server-authoritative item use: the claim names the target center only, never a client stack
     * or count. The server re-picks from the player's own ray and retrieves that re-picked record
     * when its center matches the claim. Ordinary use takes one; sneaking use restocks a matching,
     * non-full placement from the authoritative main hand, otherwise it takes half (rounded down,
     * at least one). Retrieval is atomic and a full inventory changes nothing.
     */
    public static Optional<Placement> retrieveOne(
            ServerLevel level, ServerPlayer player, PlacementRetrieveRequestPayload payload) {
        PlacementPos center = payload.center();
        ChunkPos chunkPos = center.chunkPos();
        if (level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false) == null) {
            return Optional.empty();
        }
        HitResult hit = player.pick(player.blockInteractionRange(), 1.0F, false);
        PlacementTargeting.Target target = PlacementTargeting.pick(level, player, hit).orElse(null);
        if (target == null || !(target.placement() instanceof ItemPlacement picked)
                || !picked.center().equals(center)) {
            return Optional.empty();
        }
        return PlacementCommit.retrieveOne(level, player, picked, offFieldOutline(picked), player.isShiftKeyDown());
    }

    /**
     * Server-authenticates the packet's claimed origin and returns the hit {@code handleUseItemOn}
     * validates. The re-pick above is the OBB coordinate validation, so the returned location is
     * the origin center to keep the vanilla "hit point within one block of the origin" guard from
     * rejecting a legitimately large or rotated OBB strike; the world face is kept for the
     * handler's build-height check, criteria and neighbour update. The vanilla algorithm itself
     * receives {@link PlacementTargeting.Target#localHit()} from {@link #nativeUseItemOn}.
     */
    public static BlockHitResult nativeUseHit(ServerPlayer player, BlockHitResult hit) {
        PlacementTargeting.Target target = nativeBlockTarget(player.serverLevel(), player, hit.getBlockPos());
        if (target == null) {
            return hit;
        }
        BlockPos origin = target.blockPos();
        return new BlockHitResult(
                Vec3.atCenterOf(origin), target.surfaceHit().getDirection(), origin, false);
    }

    /** Runs a verified placement merge in one capture session; placement misses never reach real blocks. */
    public static InteractionResult nativeUseItemOn(
            ServerPlayerGameMode gameMode,
            ServerPlayer player,
            ServerLevel level,
            ItemStack stack,
            InteractionHand hand,
            BlockHitResult hit) {
        BlockPos origin = hit.getBlockPos();
        PlacementTargeting.Target repicked = repickPlacement(level, player);
        if (!isNativeBlockTarget(repicked, origin)) {
            // A stale or forged packet must not fall through to a real block while the server ray
            // actually hits a placement, or when any placement still shares the claimed origin.
            if (repicked != null || hasPlacementAtOrigin(level, origin)) {
                return InteractionResult.FAIL;
            }
            return gameMode.useItemOn(player, level, stack, hand, hit);
        }
        PlacementTargeting.Target target = repicked;
        if (!canFreePlace(player)) {
            return InteractionResult.FAIL;
        }
        BlockPlacement picked = (BlockPlacement) target.placement();
        LevelChunk chunk = level.getChunkSource().getChunk(picked.center().chunkPos().x, picked.center().chunkPos().z, false);
        if (chunk == null || !picked.equals(storedAt(chunk, picked.center()))) {
            return InteractionResult.FAIL;
        }
        List<ItemStack> inventoryBefore = PlacementCommit.snapshotInventory(player.getInventory());
        InteractionResult action;
        Optional<PlacementInteraction.Captured> captured;
        boolean invalid;
        boolean activity;
        try (PlacementInteraction.Capture capture = new PlacementInteraction.Capture(
                level, player, target.blockPos(), picked.state(), PlacementShape.of(picked))) {
            if (!canNativeUse(level, target.blockPos(), picked.state())) {
                return InteractionResult.FAIL;
            }
            action = gameMode.useItemOn(player, level, stack, hand, target.localHit());
            captured = capture.finish(action);
            invalid = capture.isInvalid();
            activity = capture.hasActivity();
        }
        if (!invalid && captured.isPresent()) {
            PlacementInteraction.Captured outcome = captured.get();
            BlockState state = outcome.state();
            if (state == null) {
                // A consuming interaction may change only items/statistics. It commits without
                // dirtying storage or emitting a placement record packet.
                new PlacementInteraction.Result(
                        picked, outcome.sounds(), outcome.entities(), outcome.gameEvents())
                        .replayEffects(level, player);
                return action;
            }
            BlockPlacement replacement = state.isAir() ? null : PlacementInteraction.replaceState(picked, state);
            PlacementInteraction.Result result = new PlacementInteraction.Result(
                    replacement, outcome.sounds(), outcome.entities(), outcome.gameEvents());
            if (PlacementCommit.commitInteraction(level, player, picked, result)) {
                return action;
            }
        } else if (!invalid && !action.consumesAction() && !activity) {
            return action;
        }
        PlacementCommit.restoreInventory(player.getInventory(), inventoryBefore);
        // The client predicted the native interaction; broadcastChanges alone would see no
        // difference after the restore, so resend the authoritative container slots.
        player.inventoryMenu.sendAllDataToRemote();
        return action.consumesAction() ? InteractionResult.FAIL : action;
    }

    /** Menus and block-entity lifecycles require a persistent world block, not a use transaction. */
    public static boolean canNativeUse(Level level, BlockPos origin, BlockState state) {
        return !state.hasBlockEntity() && state.getMenuProvider(level, origin) == null;
    }

    /** Server re-pick from the player's own ray; null when the ray hits no placement. */
    @Nullable
    private static PlacementTargeting.Target repickPlacement(ServerLevel level, ServerPlayer player) {
        HitResult ray = player.pick(player.blockInteractionRange(), 1.0F, false);
        return PlacementTargeting.pick(level, player, ray).orElse(null);
    }

    /** Whether the re-picked placement is the block placement at the claimed origin. */
    private static boolean isNativeBlockTarget(@Nullable PlacementTargeting.Target target, BlockPos origin) {
        return target != null
                && target.placement() instanceof BlockPlacement
                && target.blockPos().equals(origin);
    }

    /** Re-picks a block placement at the claimed origin; client state is never used. */
    @Nullable
    private static PlacementTargeting.Target nativeBlockTarget(ServerLevel level, ServerPlayer player, BlockPos origin) {
        PlacementTargeting.Target target = repickPlacement(level, player);
        return isNativeBlockTarget(target, origin) ? target : null;
    }

    /** A stale or forged placement packet must not fall through to a real block at the same origin. */
    private static boolean hasPlacementAtOrigin(ServerLevel level, BlockPos origin) {
        ChunkPos chunkPos = new ChunkPos(origin);
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        return chunk != null
                && PlacementStorage.existing(chunk)
                        .map(storage -> storage.placements().stream()
                                .anyMatch(placement -> placement.center().blockPos().equals(origin)))
                        .orElse(false);
    }

    /** Whether the exact full placement record (not just its center) is stored in its chunk. */
    private static boolean isStoredRecord(ServerLevel level, Placement placement) {
        ChunkPos chunkPos = placement.center().chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        return chunk != null
                && PlacementStorage.existing(chunk)
                        .map(storage -> storage.placements().contains(placement))
                        .orElse(false);
    }

    /** The stored record at the exact center, or null. */
    @Nullable
    private static Placement storedAt(LevelChunk chunk, PlacementPos center) {
        return PlacementStorage.existing(chunk)
                .flatMap(storage -> storage.placements().stream()
                        .filter(candidate -> candidate.center().equals(center))
                        .findFirst())
                .orElse(null);
    }

    /** How a picked break commits: whole-stack item retrieval, an instant break, or tracked mining. */
    enum BreakRoute {
        ITEM_RETRIEVE,
        INSTANT_BREAK,
        TRACKED_MINE
    }

    /** The pure break classification both entries share; the progress is meaningless for items. */
    static BreakRoute breakRoute(Placement picked, boolean creative, float destroyProgress) {
        if (picked instanceof ItemPlacement) {
            return BreakRoute.ITEM_RETRIEVE;
        }
        return creative || destroyProgress >= 1.0F ? BreakRoute.INSTANT_BREAK : BreakRoute.TRACKED_MINE;
    }

    /**
     * The shared START core: item retrieval and creative/insta-mineable blocks commit at once,
     * clearing any tracked session; other blocks start a tracked survival session with the
     * tool's snapshot and the server's own game time. The destroy progress keeps vanilla's
     * {@code isCreative} short-circuit — it is only consulted for a non-creative block placement
     * — and reads the main hand, the off-field mining tool.
     */
    private static Optional<Placement> startBreakingPicked(
            ServerLevel level, Player player, Placement picked, ItemStack tool) {
        float progress = !player.isCreative() && picked instanceof BlockPlacement block
                ? block.state().getDestroyProgress(player, level, picked.center().blockPos())
                : 0.0F;
        if (breakRoute(picked, player.isCreative(), progress) == BreakRoute.TRACKED_MINE) {
            BREAK_SESSIONS.put(
                    player.getUUID(),
                    new BreakSession((BlockPlacement) picked, tool.copy(), level.getGameTime()));
            return Optional.empty();
        }
        BREAK_SESSIONS.remove(player.getUUID());
        return PlacementCommit.breakPlacement(level, player, picked, tool, offFieldOutline(picked));
    }

    /**
     * The shared STOP core: a change of the tool resets the break, then the vanilla delayed-break
     * threshold {@code progress * (elapsed + 1) >= 0.7} decides the commit, the progress read
     * from the main hand. The target match is the off-field re-pick equality.
     */
    private static Optional<Placement> finishBreaking(
            ServerLevel level, Player player, BreakSession session, ItemStack tool) {
        if (session.startingTool().shouldCauseBlockBreakReset(tool)) {
            return Optional.empty();
        }
        long elapsed = level.getGameTime() - session.startGameTime();
        BlockPlacement target = session.target();
        BlockPos pos = target.center().blockPos();
        float progress = target.state().getDestroyProgress(player, level, pos);
        if (progress * (elapsed + 1) >= 0.7F) {
            return PlacementCommit.breakPlacement(level, player, target, tool, offFieldOutline(target));
        }
        return Optional.empty();
    }

    /**
     * The outline an off-field removal leaves behind (spec §4 default remember): every retrieval
     * or break keeps a persistent remembered outline — it survives chunk saves — whatever the
     * record's {@code rememberOutline} marker says. The marker is save/wire compatibility only;
     * existence no longer has a switch. Item content normalizes to a single item inside the
     * outline constructor. Pure and headless.
     */
    static PlacementOutline offFieldOutline(Placement target) {
        return new PlacementOutline(target, true);
    }

    public static void abortBreaking(Player player) {
        BREAK_SESSIONS.remove(player.getUUID());
    }

    /**
     * Server-authoritative selection transform write-back (server-transform-selection), accepted
     * in any game mode. Identity is optimistic concurrency on content and pose: for an item
     * placement the wire original's center, transform, rememberOutline, stack and count must
     * match the origin chunk's stored record, ignoring geometry so a pure geometry upgrade
     * cannot reject a stale-geometry original; block placements still match by
     * {@link Placement#equals}. The rebuild keeps the stored record's latest geometry. A
     * replayed or forged original, or a record another writer already moved, finds no match
     * and is dropped. The server player's eye must also sit within
     * {@code blockInteractionRange} of both the original and requested target centers.
     * Every rejection snapshots the origin chunk so the operating client snaps back to the stored
     * pose. An accepted record writes back on both ends of a chunk crossing (the target chunk must
     * already be loaded) and snapshots the gained chunk first: a cross-chunk move must not
     * tombstone the client's slot while the target chunk's snapshot is still in flight.
     */
    public static void transform(ServerLevel level, ServerPlayer player, PlacementTransformPayload payload) {
        Placement original = payload.original();
        PlacementCommit.TransformDecision decision = new PlacementCommit.TransformDecision.Reject(original);
        if (withinTransformReach(player.getEyePosition(), player.blockInteractionRange(), payload)) {
            ChunkPos originChunk = original.center().chunkPos();
            LevelChunk chunk = level.getChunkSource().getChunk(originChunk.x, originChunk.z, false);
            Optional<PlacementStorage> storage = chunk == null
                    ? Optional.empty() : PlacementStorage.existing(chunk);
            Placement stored = storage.isEmpty()
                    ? null : findTransformMatch(storage.get().placements(), original);
            if (stored != null) {
                Optional<Placement> rebuilt = transformedRecord(stored, payload);
                if (rebuilt.isPresent()) {
                    decision = new PlacementCommit.TransformDecision.Accept(original, chunk, stored, rebuilt.get());
                }
            }
        }
        PlacementCommit.transform(level, player, decision);
    }

    /** Both centers use the exact eye-to-center predicate; either one outside rejects the write. */
    static boolean withinTransformReach(Vec3 eye, double range, PlacementTransformPayload payload) {
        return PlacementTargeting.withinReach(eye, range, payload.original().center())
                && PlacementTargeting.withinReach(eye, range, payload.center());
    }

    /**
     * The validated transform record for one selection request, or empty when rejected: a
     * non-finite rotation angle or scale. Finite rotations snap to the common half-degree storage
     * grid and finite scales snap to the 0.05 grid clamped to the form's range — a manipulated
     * selection rests on the placement grids. The requested center is already 1/64 fixed-point
     * and is kept verbatim after {@link #withinTransformReach} accepts both centers. Content is
     * rebuilt from the stored record; the wire carries identity and requested pose only.
     */
    static Optional<Placement> transformedRecord(Placement stored, PlacementTransformPayload payload) {
        PlacementRotation rotation = payload.transform().rotation();
        float scale = payload.transform().scale();
        if (!Float.isFinite(rotation.x()) || !Float.isFinite(rotation.y()) || !Float.isFinite(rotation.z())
                || !Float.isFinite(scale)) {
            return Optional.empty();
        }
        PlacementTransform sanitized = new PlacementTransform(
                sanitizeRotation(rotation),
                stored instanceof BlockPlacement
                        ? PlacementTransform.sanitizeBlockScale(scale)
                        : PlacementTransform.sanitizeItemScale(scale));
        PlacementPos center = payload.center();
        if (stored instanceof BlockPlacement block) {
            return Optional.of(block.withPose(center, sanitized));
        }
        ItemPlacement item = (ItemPlacement) stored;
        return Optional.of(new ItemPlacement(
                center, item.stack(), sanitized, item.geometry(), stored.rememberOutline()));
    }

    /**
     * Idempotent geometry upgrade: the wire names the full stored record (optimistic
     * concurrency) and supplies a valid current-revision snapshot. Permission and eye reach
     * gate the write, only an already-loaded chunk is read, and the replacement is rebuilt
     * from the stored record so only geometry changes. A replayed or stale original fails
     * the storage CAS and neither writes nor broadcasts.
     */
    public static Optional<Placement> upgradeGeometry(
            ServerLevel level, ServerPlayer player, PlacementGeometryUpgradePayload payload) {
        Placement original = payload.original();
        if (!canFreePlace(player)
                || !canUpgradeGeometry(player.gameMode.getGameModeForPlayer(), player.getEyePosition(),
                        player.blockInteractionRange(), original.center())) {
            return Optional.empty();
        }
        ChunkPos chunkPos = original.center().chunkPos();
        LevelChunk chunk = level.getChunkSource().getChunk(chunkPos.x, chunkPos.z, false);
        if (chunk == null) {
            return Optional.empty();
        }
        PlacementStorage storage = PlacementStorage.existing(chunk).orElse(null);
        if (storage == null) {
            return Optional.empty();
        }
        Placement stored = findStored(chunk, original);
        if (!(stored instanceof ItemPlacement storedItem)) {
            return Optional.empty();
        }
        Optional<ItemPlacement> rebuilt = upgradedGeometryRecord(storedItem, payload);
        return rebuilt.flatMap(record -> PlacementCommit.upgradeGeometry(level, storage, storedItem, record));
    }

    /** Game-mode permission plus the strict eye-to-center reach check, pure for headless tests. */
    static boolean canUpgradeGeometry(GameType gameType, Vec3 eye, double range, PlacementPos center) {
        return canFreePlace(gameType) && PlacementTargeting.withinReach(eye, range, center);
    }

    /**
     * The upgraded item record rebuilt from stored center/stack/transform/rememberOutline with
     * only geometry replaced, or empty when the claim is not the exact stored item record, the
     * stored geometry is already at or past the supplied revision (monotonic gate, so a
     * CURRENT original cannot re-upgrade CURRENT geometry), or the supplied geometry is
     * missing, invalid or not at {@link ItemGeometry#CURRENT_REVISION}.
     */
    static Optional<ItemPlacement> upgradedGeometryRecord(Placement stored, PlacementGeometryUpgradePayload payload) {
        if (!(stored instanceof ItemPlacement item)
                || !(payload.original() instanceof ItemPlacement)
                || !item.equals(payload.original())) {
            return Optional.empty();
        }
        ItemGeometry geometry = payload.geometry();
        if (geometry == null || !geometry.isValid() || geometry.revision() != ItemGeometry.CURRENT_REVISION) {
            return Optional.empty();
        }
        ItemGeometry current = item.geometry();
        if (current != null && current.revision() >= geometry.revision()) {
            return Optional.empty();
        }
        return Optional.of(new ItemPlacement(
                item.center(), item.stack(), item.transform(), geometry, item.rememberOutline()));
    }

    /**
     * Transform CAS lookup: item center, transform, rememberOutline, stack item/components and
     * count must match, ignoring geometry so a concurrent geometry upgrade does not reject the
     * write; block placements keep exact {@link Placement#equals}. Returns the stored record so
     * the rebuild uses its latest geometry and removal targets the stored entry.
     */
    @Nullable
    static Placement findTransformMatch(List<Placement> placements, Placement original) {
        for (Placement placement : placements) {
            if (placement instanceof BlockPlacement && placement.equals(original)) {
                return placement;
            }
            if (placement instanceof ItemPlacement a && original instanceof ItemPlacement b
                    && a.center().equals(b.center())
                    && a.transform().equals(b.transform())
                    && a.rememberOutline() == b.rememberOutline()
                    && ItemStack.isSameItemSameComponents(a.stack(), b.stack())
                    && a.stack().getCount() == b.stack().getCount()) {
                return placement;
            }
        }
        return null;
    }

    @Nullable
    private static Placement findStored(LevelChunk chunk, Placement original) {
        Optional<PlacementStorage> storage = PlacementStorage.existing(chunk);
        if (storage.isEmpty()) {
            return null;
        }
        for (Placement placement : storage.get().placements()) {
            if (placement.equals(original)) {
                return placement;
            }
        }
        return null;
    }

}

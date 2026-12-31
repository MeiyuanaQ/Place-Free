package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.BreakPlacementPayload;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementOutlineTargeting;
import com.youthxin.placefree.placement.PlacementTargeting;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.TerrainParticle;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/**
 * Client targeting and mixin adapter for placement breaking and native use. Block placements expose a synthetic
 * vanilla BLOCK hit to attack, mining and right-click. Mining borrows the placement state only inside vanilla methods, so {@code Minecraft} and {@code MultiPlayerGameMode} own swing,
 * progress, delays and aborts. The adapter never writes a placement into the block grid. Item placements retain
 * the original immediate custom break path.
 */
public final class PlacementClientAttack {
    private static final PlacementBreakState BREAK_STATE = new PlacementBreakState();
    private static PlacementTargeting.Target currentTarget;
    /** The remembered outline under the off-field Alt ray this frame; null outside Alt mode. */
    @Nullable
    private static PlacementOutlineTargeting.Target currentOutlineTarget;
    @Nullable
    private static BlockPlacement activeTarget;
    @Nullable
    private static BlockPlacement survivalTarget;
    private static int crackStage = -1;
    private static ClientLevel trackedLevel;
    private static LocalPlayer trackedPlayer;

    private PlacementClientAttack() {
    }

    /** The placement currently targeted by the shared ray, or null when no placement is hit. */
    @Nullable
    public static PlacementTargeting.Target currentTarget() {
        return currentTarget;
    }

    /**
     * The placement targeted by the shared ray for an external raytrace hook (Jade), or null when
     * no placement is hit. The empty fast path keeps the no-placement case to a single read; a
     * non-empty target is adopted only while the tracked level/player identity still matches, so a
     * stale cache from before a world switch is never reused ahead of the first fresh pick.
     */
    @Nullable
    public static PlacementTargeting.Target currentTarget(Minecraft minecraft) {
        return currentTargetIfTracked(
                currentTarget, minecraft.level, minecraft.player, trackedLevel, trackedPlayer);
    }

    /**
     * Pure identity gate behind {@link #currentTarget(Minecraft)}: reference equality only, so the
     * match/mismatch decision is unit-testable with plain identity tokens rather than a live client.
     */
    @Nullable
    public static PlacementTargeting.Target currentTargetIfTracked(
            @Nullable PlacementTargeting.Target target,
            @Nullable Object level, @Nullable Object player,
            @Nullable Object expectedLevel, @Nullable Object expectedPlayer) {
        if (target == null) {
            return null;
        }
        return level == expectedLevel && player == expectedPlayer ? target : null;
    }

    /** The persistent outline targeted by the off-field Alt ray, or null outside Alt mode. */
    @Nullable
    public static PlacementOutlineTargeting.Target currentOutlineTarget() {
        return currentOutlineTarget;
    }

    /** The survival mining target whose crack should render, or null when no session is live. */
    @Nullable
    public static BlockPlacement survivalTarget() {
        return survivalTarget;
    }

    /** The vanilla destroy stage (0-9) for the live survival session, or -1 when no crack. */
    public static int crackStage() {
        return crackStage;
    }

    /**
     * Uninterpolated overload for callers without a frame partial tick; delegates at {@code 1.0F}.
     */
    public static void updateTarget(Minecraft minecraft) {
        updateTarget(minecraft, 1.0F);
    }

    /**
     * Mixin tail of {@code GameRenderer.pick}: uses the interpolated eye and view vector at
     * {@code partialTicks} with vanilla's segment length. Block placements enter vanilla's BLOCK
     * branch; items and aim-off during a survival session remain MISS so support blocks are
     * protected and vanilla {@code stopDestroyBlock} runs.
     */
    public static void updateTarget(Minecraft minecraft, float partialTicks) {
        currentOutlineTarget = null;
        if (!ensureTracked(minecraft)) {
            return;
        }
        HitResult original = minecraft.hitResult;
        Vec3 from = minecraft.player.getEyePosition(partialTicks);
        Vec3 to = pickSegmentEnd(
                from, minecraft.player.getViewVector(partialTicks), original, minecraft.player.blockInteractionRange());
        currentTarget = PlacementTargeting.pick(minecraft.level, from, to, original).orElse(null);
        // Off-field Alt mode caches the outline under the same frame's ray, against the original
        // vanilla hit — the adaptation below must not feed its synthetic surface hit into the
        // outline occlusion. No cache without Alt held.
        if (PlacementKeyMappings.FREE_PLACEMENT.isDown()) {
            BlockPos regionCenter = PlacementOutlineTargeting.regionCenter(
                    currentTarget, original, minecraft.player.blockPosition());
            currentOutlineTarget = PlacementOutlineTargeting.pick(
                    minecraft.level, minecraft.player, original, currentTarget, regionCenter).orElse(null);
        }
        adaptHitResult(minecraft, original);
    }

    /**
     * Vanilla {@code GameRenderer.pick}'s {@code eye + view * d0}: a non-MISS original hit shortens
     * {@code d0} to {@code sqrt(hitLocation.distanceToSqr(eye))} (the hit distance, not squared
     * distance squared); a MISS segment spans the block interaction range. Placements tie against
     * the original surface inside {@link PlacementTargeting#pick}.
     */
    static Vec3 pickSegmentEnd(Vec3 from, Vec3 view, @Nullable HitResult original, double blockInteractionRange) {
        double distance = original == null || original.getType() == HitResult.Type.MISS
                ? blockInteractionRange
                : Math.sqrt(original.getLocation().distanceToSqr(from));
        return new Vec3(from.x + view.x * distance, from.y + view.y * distance, from.z + view.z * distance);
    }

    /** The vanilla hit adaptation: block placements enter the BLOCK branch, items stay MISS. */
    private static void adaptHitResult(Minecraft minecraft, HitResult original) {
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        if (selection.ownsPress()) {
            // A running gizmo drag or captured chord owns the whole physical press: no vanilla
            // break or retrieve may fire, even after Alt release or a visibility toggle.
            Vec3 location = original != null ? original.getLocation() : minecraft.player.getEyePosition();
            Direction direction = original instanceof BlockHitResult blockHit
                    ? blockHit.getDirection() : minecraft.player.getDirection();
            BlockPos pos = original instanceof BlockHitResult blockHit
                    ? blockHit.getBlockPos() : minecraft.player.blockPosition();
            minecraft.hitResult = BlockHitResult.miss(location, direction, pos);
            return;
        }
        if (BREAK_STATE.ownsAttackPress()) {
            // Item retrieval consumed this press: keep the hit MISS until physical release so a
            // vanished item cannot expose a block placement or ordinary block to held mining.
            Vec3 location = original != null ? original.getLocation() : minecraft.player.getEyePosition();
            Direction direction = original instanceof BlockHitResult blockHit
                    ? blockHit.getDirection() : minecraft.player.getDirection();
            BlockPos pos = original instanceof BlockHitResult blockHit
                    ? blockHit.getBlockPos() : minecraft.player.blockPosition();
            minecraft.hitResult = BlockHitResult.miss(location, direction, pos);
            return;
        }
        if (currentTarget != null && selection.protects(currentTarget.placement())) {
            // Selection protection: the visible gizmo's own placement never enters vanilla's
            // BLOCK attack branch — no break, no retrieve, no held mining repeat (spec §1).
            Direction direction = original instanceof BlockHitResult blockHit
                    ? blockHit.getDirection() : minecraft.player.getDirection();
            BlockPos pos = original instanceof BlockHitResult blockHit
                    ? blockHit.getBlockPos() : currentTarget.blockPos();
            minecraft.hitResult = BlockHitResult.miss(currentTarget.location(), direction, pos);
            return;
        }
        if (currentBlockTarget() != null) {
            minecraft.hitResult = currentTarget.surfaceHit();
            return;
        }
        if (activeTarget != null) {
            if (original == null || original.getType() == HitResult.Type.MISS) {
                return;
            }
            minecraft.hitResult = missForActiveTarget(minecraft, original);
            return;
        }
        if (currentTarget == null || original == null || original.getType() != HitResult.Type.BLOCK) {
            return;
        }
        BlockHitResult blockHit = (BlockHitResult) original;
        minecraft.hitResult = BlockHitResult.miss(
                currentTarget.location(), blockHit.getDirection(), blockHit.getBlockPos());
    }

    private static BlockHitResult missForActiveTarget(Minecraft minecraft, HitResult original) {
        Vec3 location = currentTarget != null ? currentTarget.location() : original.getLocation();
        Direction direction = original instanceof BlockHitResult blockHit
                ? blockHit.getDirection() : minecraft.player.getDirection();
        BlockPos pos = original instanceof BlockHitResult blockHit
                ? blockHit.getBlockPos() : activeTarget.center().blockPos();
        return BlockHitResult.miss(location, direction, pos);
    }

    /** Routes every block placement through vanilla use unless selection owns the press. */
    public static HitResult useItemHit(HitResult hit) {
        PlacementTargeting.Target target = currentBlockTarget();
        if (target == null || hit == null) {
            return hit;
        }
        BlockHitResult surface = target.surfaceHit();
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        if (selection.ownsPress() || selection.protects(target.placement())) {
            return BlockHitResult.miss(surface.getLocation(), surface.getDirection(), surface.getBlockPos());
        }
        return surface;
    }

    /** The authoritative client target for a native prediction call, or null for ordinary blocks. */
    @Nullable
    public static PlacementTargeting.Target nativeUseTarget(BlockHitResult hit) {
        PlacementTargeting.Target target = currentBlockTarget();
        if (target == null
                || !target.blockPos().equals(hit.getBlockPos())
                || target.location().distanceToSqr(hit.getLocation()) > 1.0E-6) {
            return null;
        }
        return target;
    }

    /**
     * Direct single-click driver used by the client scenarios. Real block input deliberately does
     * not call this method: its uncancelled vanilla {@code startAttack} reaches the same game-mode
     * call, while item input is cancelled after this custom immediate break.
     */
    public static boolean tryStartBreaking(Minecraft minecraft) {
        if (currentTarget == null || minecraft.player == null || minecraft.level == null) {
            return false;
        }
        PlacementTargeting.Target target = currentTarget;
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        if (selection.protects(target.placement())) {
            // Consumed no-op: the selected placement is protected while its gizmo shows.
            return true;
        }
        if (target.placement() instanceof BlockPlacement) {
            if (!BREAK_STATE.ownsAttackPress()) {
                minecraft.gameMode.startDestroyBlock(target.blockPos(), target.surfaceHit().getDirection());
            }
            return true;
        }
        PlacementBreakState.Step step = BREAK_STATE.step(
                true, target.placement());
        applyAction(step, target.placement());
        return true;
    }

    /** Start a new physical attack press before NeoForge emits its input event. */
    public static void beginAttack() {
        BREAK_STATE.beginAttack();
    }

    /** Whether item retrieval already consumed this press and must protect its held continuation. */
    public static boolean ownsAttackPress() {
        return BREAK_STATE.ownsAttackPress();
    }

    /** Client tick for the legacy item-placement path only; vanilla owns every block tick. */
    public static void tick(Minecraft minecraft) {
        if (!ensureTracked(minecraft)) {
            return;
        }
        // Ownership lasts until physical release: a block placement or active block session behind
        // a removed item must not reset the gate mid-press, nor feed a block key into item retrieval.
        // Screens release KeyMapping state and Alt/drag/selection suppress interaction, so keep those
        // eligibility gates separate from physical left-button hold (GLFW survives setScreen releaseAll).
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        boolean physicalAttackHeld = minecraft.options.keyAttack.isDown()
                || GLFW.glfwGetMouseButton(
                        minecraft.getWindow().getWindow(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        boolean interactionAllowed = minecraft.screen == null
                && !PlacementKeyMappings.FREE_PLACEMENT.isDown()
                && !selection.ownsPress()
                && !selection.protects(currentTarget != null ? currentTarget.placement() : null);
        Placement itemTarget = currentTarget != null && currentTarget.placement() instanceof ItemPlacement
                && activeTarget == null ? currentTarget.placement() : null;
        PlacementBreakState.Step step = BREAK_STATE.step(physicalAttackHeld, interactionAllowed, itemTarget);
        applyAction(step, itemTarget);
        if (step.swing()) {
            minecraft.player.swing(InteractionHand.MAIN_HAND);
        }
    }

    private static void applyAction(PlacementBreakState.Step step, @Nullable Placement target) {
        if (step.action() == PlacementBreakState.Action.START) {
            PacketDistributor.sendToServer(
                    new BreakPlacementPayload(BreakPlacementPayload.Action.START, target));
        }
    }

    /** Return the placement state only for the current synthetic block hit at this cell. */
    public static BlockState currentBlockState(ClientLevel level, BlockPos pos) {
        PlacementTargeting.Target target = currentBlockTarget(pos);
        return target != null
                ? ((BlockPlacement) target.placement()).state()
                : level.getBlockState(pos);
    }

    /** Start/continue may use the live session if a caller has no fresh picking target. */
    public static BlockState miningBlockState(ClientLevel level, BlockPos pos) {
        PlacementTargeting.Target target = currentBlockTarget(pos);
        if (target != null) {
            return ((BlockPlacement) target.placement()).state();
        }
        BlockPlacement active = activeBlockTarget(pos);
        return active != null ? active.state() : level.getBlockState(pos);
    }

    /** Stop always describes the session being aborted, never a newly aimed-at placement. */
    public static BlockState activeBlockState(ClientLevel level, BlockPos pos) {
        BlockPlacement active = activeBlockTarget(pos);
        return active != null ? active.state() : level.getBlockState(pos);
    }

    /** Redirect only the placement's vanilla hit particles to its exact OBB strike point. */
    public static boolean spawnHitParticles(Minecraft minecraft, ParticleEngine engine, BlockPos pos) {
        PlacementTargeting.Target target = currentBlockTarget(pos);
        if (target == null) {
            return false;
        }
        BlockState state = ((BlockPlacement) target.placement()).state();
        RandomSource random = minecraft.level.random;
        Vec3 hit = target.location();
        Vec3 normal = target.normal();
        double x = hit.x + normal.x * 0.1 + (random.nextDouble() - 0.5) * 0.1;
        double y = hit.y + normal.y * 0.1 + (random.nextDouble() - 0.5) * 0.1;
        double z = hit.z + normal.z * 0.1 + (random.nextDouble() - 0.5) * 0.1;
        TerrainParticle particle = new TerrainParticle(
                minecraft.level, x, y, z, 0.0, 0.0, 0.0, state, target.blockPos());
        particle.updateSprite(state, target.blockPos());
        particle.setPower(0.2F);
        particle.scale(0.6F);
        engine.add(particle);
        return true;
    }

    /** True only inside a current or active block-placement adaptation at the packet's cell. */
    public static boolean isPlacementContext(BlockPos pos) {
        return pos != null && (currentBlockTarget(pos) != null || activeBlockTarget(pos) != null);
    }

    /**
     * Borrowed state of the placement at this cell, or null outside any placement context.
     * Third-party mining hooks (e.g. punchy) query {@code level.getBlockState} from their own
     * injected code, outside the vanilla call sites our redirects cover; their compat mixins use
     * this accessor so those queries observe the placement instead of the real air cell.
     */
    @Nullable
    public static BlockState placementStateAt(BlockPos pos) {
        // Third-party hooks tolerate a null cell (punchy peekState after recordStop); keep that contract.
        if (pos == null) {
            return null;
        }
        PlacementTargeting.Target current = currentBlockTarget(pos);
        if (current != null) {
            return ((BlockPlacement) current.placement()).state();
        }
        BlockPlacement active = activeBlockTarget(pos);
        return active != null ? active.state() : null;
    }

    /**
     * Translate a vanilla destroy packet when its cell belongs to this adaptation, naming the full
     * block placement on START/STOP (STOP prefers the active session over a newly aimed block) and
     * no target on ABORT. A placement-context START/STOP whose target is missing is swallowed
     * (consumes the vanilla send without emitting a payload) rather than throwing on a null target
     * or letting the vanilla packet reach the real block behind. Other packet types and non-destroy
     * actions return false so the mixin invokes the original sender.
     */
    public static boolean sendBreakPacket(Packet<?> packet) {
        if (!(packet instanceof ServerboundPlayerActionPacket actionPacket)) {
            return false;
        }
        BlockPos pos = actionPacket.getPos();
        boolean placementContext = isPlacementContext(pos);
        BreakPlacementPayload.Action action = switch (actionPacket.getAction()) {
            case START_DESTROY_BLOCK -> BreakPlacementPayload.Action.START;
            case STOP_DESTROY_BLOCK -> BreakPlacementPayload.Action.STOP;
            case ABORT_DESTROY_BLOCK -> BreakPlacementPayload.Action.ABORT;
            default -> null;
        };
        Placement target = action == null || action == BreakPlacementPayload.Action.ABORT
                ? null : blockTargetFor(pos, action);
        return routeBreakPacket(action, placementContext, target,
                payload -> PacketDistributor.sendToServer(payload));
    }

    /**
     * Pure send routing behind {@link #sendBreakPacket(Packet)}. Returning true consumes the vanilla
     * packet at the mixin's {@code connection.send} redirect; the missing-target START/STOP branch
     * returns true with zero sender calls.
     */
    static boolean routeBreakPacket(
            @Nullable BreakPlacementPayload.Action action,
            boolean placementContext,
            @Nullable Placement target,
            Consumer<BreakPlacementPayload> sender) {
        if (action == null || !placementContext) {
            return false;
        }
        if (action == BreakPlacementPayload.Action.ABORT) {
            sender.accept(new BreakPlacementPayload(BreakPlacementPayload.Action.ABORT));
            return true;
        }
        if (target == null) {
            return true;
        }
        sender.accept(new BreakPlacementPayload(action, target));
        return true;
    }

    @Nullable
    private static Placement blockTargetFor(BlockPos pos, BreakPlacementPayload.Action action) {
        return blockTargetFor(activeBlockTarget(pos), currentBlockTarget(pos), action);
    }

    @Nullable
    static Placement blockTargetFor(
            @Nullable BlockPlacement active, @Nullable PlacementTargeting.Target current,
            BreakPlacementPayload.Action action) {
        if (action == BreakPlacementPayload.Action.STOP && active != null) {
            return active;
        }
        return current != null ? current.placement() : active;
    }

    /**
     * Consume vanilla crack updates for a placement. The active identity follows the session only
     * after vanilla sets {@code isDestroying}; creative and instant breaks never acquire it.
     * Returns false for ordinary blocks so their LevelRenderer call remains untouched.
     */
    public static boolean updateDestroyProgress(BlockPos pos, int stage, boolean destroying) {
        PlacementTargeting.Target current = currentBlockTarget(pos);
        BlockPlacement active = activeBlockTarget(pos);
        BlockPlacement placement = destroying && current != null
                ? (BlockPlacement) current.placement()
                : active != null ? active
                : current != null ? (BlockPlacement) current.placement() : null;
        if (placement == null) {
            return false;
        }
        if (destroying) {
            activeTarget = placement;
            survivalTarget = placement;
            crackStage = stage;
        } else {
            clearMining();
        }
        return true;
    }

    /** Add placement identity to vanilla's position/tool comparison. */
    public static boolean matchesActiveTarget(BlockPos pos) {
        if (activeTarget == null) {
            return true;
        }
        PlacementTargeting.Target current = currentBlockTarget(pos);
        return current != null && current.placement() == activeTarget;
    }

    /** Clear a stale previous session after creative/insta start, which emits no crack update. */
    public static void finishStart(BlockPos pos) {
        PlacementTargeting.Target current = currentBlockTarget(pos);
        if (activeTarget != null && (current == null || current.placement() != activeTarget)) {
            clearMining();
        }
    }

    @Nullable
    private static PlacementTargeting.Target currentBlockTarget() {
        return currentTarget != null && currentTarget.placement() instanceof BlockPlacement
                ? currentTarget : null;
    }

    @Nullable
    private static PlacementTargeting.Target currentBlockTarget(BlockPos pos) {
        PlacementTargeting.Target target = currentBlockTarget();
        return target != null && pos.equals(target.blockPos()) ? target : null;
    }

    @Nullable
    private static BlockPlacement activeBlockTarget(BlockPos pos) {
        return activeTarget != null && pos.equals(activeTarget.center().blockPos()) ? activeTarget : null;
    }

    private static void clearMining() {
        activeTarget = null;
        survivalTarget = null;
        crackStage = -1;
    }

    /** Level/player identity gate; a switch drops all local break state. */
    private static boolean ensureTracked(Minecraft minecraft) {
        if (minecraft.level == null || minecraft.player == null) {
            clear();
            return false;
        }
        if (minecraft.level != trackedLevel || minecraft.player != trackedPlayer) {
            clear();
            trackedLevel = minecraft.level;
            trackedPlayer = minecraft.player;
        }
        return true;
    }

    private static void clear() {
        currentTarget = null;
        currentOutlineTarget = null;
        clearMining();
        crackStage = -1;
        BREAK_STATE.reset();
        trackedLevel = null;
        trackedPlayer = null;
    }
}

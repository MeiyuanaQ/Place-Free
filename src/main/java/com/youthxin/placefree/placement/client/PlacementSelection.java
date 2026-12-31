package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementOutlineClearRequestPayload;
import com.youthxin.placefree.placement.PlacementOutlineTargeting;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementQuery;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.PlacementTransformPayload;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;

/**
 * The lightweight world selection: the entry chord (the FREE_PLACEMENT binding + left click)
 * toggles the gizmo on the placement under the shared ray, a plain left press on a visible
 * handle starts a constrained drag (move, world-axis ring rotation or axis-tip uniform scale),
 * and the drag predicts through the shared {@link GesturePose} revision/echo state machine —
 * mid-drag own echoes keep the prediction, the answered pose is adopted once the gesture ends,
 * a foreign write rebases and aborts the drag, a lost record cancels the
 * selection. The local revision bumps whenever the client mirror's stored record changes
 * identity, so the pose sync sees consistent answer/supersede semantics. Commits ride
 * {@link PlacementTransformPayload} with the wire original and
 * the quantized pose: centers use normal 1/16, sneak 1/64 or sprint whole-block grids;
 * rotations use normal 7.5°, sneak 1° or sprint 90° grids; scales use normal/sprint 0.25 or
 * sneak 0.05 steps, all clamped to the form's range. Active drags render one shared continuous
 * center/rotation/scale while only their staged commits are quantized. Sprint follows the
 * vanilla sprint binding and sneak wins when both are held. Minecraft access lives in the
 * tick/attack adapters; the package-private core takes plain values so the state machine tests
 * headlessly.
 */
public final class PlacementSelection {
    private record AdjustmentSteps(int moveUnits, float rotationDegrees, float scale) {}

    private static final AdjustmentSteps NORMAL_STEPS = new AdjustmentSteps(
            4, PlacementRotation.NORMAL_STEP_DEGREES, PlacementTransform.SCALE_STEP);
    private static final AdjustmentSteps FINE_STEPS = new AdjustmentSteps(
            1, PlacementRotation.STEP_DEGREES, PlacementTransform.FINE_SCALE_STEP);
    private static final AdjustmentSteps SPRINT_STEPS = new AdjustmentSteps(
            PlacementPos.UNITS_PER_BLOCK, 90.0F, PlacementTransform.SCALE_STEP);
    /** Search radius for a moved record: cross-chunk write-backs land in neighbouring chunks. */
    private static final double RESOLVE_RADIUS = 32.0;

    private static final GesturePose POSE = new GesturePose();
    private static final PlacementVisualTransition TRANSITION = new PlacementVisualTransition();
    /** Every center section whose authoritative record may have been suppressed by this prediction. */
    private static final Set<SectionPos> PREDICTION_SECTIONS = new HashSet<>();

    /** Test seam: replaces the wire send; null keeps the production packet path. */
    @FunctionalInterface
    interface TransformSender {
        void send(PlacementTransformPayload payload);
    }

    private static @Nullable TransformSender senderOverride;

    /** Test seam: replaces the outline-clear wire send; null keeps the production packet path. */
    @FunctionalInterface
    interface OutlineClearSender {
        void send(PlacementOutlineClearRequestPayload payload);
    }

    private static @Nullable OutlineClearSender clearSenderOverride;

    private static @Nullable Placement selected;
    /** The current mirror record of the selection; re-resolved every tick. */
    private static @Nullable Placement resolved;
    private static boolean visible;
    private static boolean screenOpen;
    /** MouseButton.Pre saw a fresh physical press which no attack dispatch has consumed yet. */
    private static boolean attackPressPending;
    /** Owns every repeat until physical left release, even if Alt or visibility changes. */
    private static boolean attackCaptured;
    /** Set by a matching transform rejection; consumed by the next tick. */
    private static boolean rejectionPending;
    private static long revision;
    private static @Nullable PlacementGizmo.Handle dragHandle;
    private static @Nullable PlacementGizmo.ViewLayout dragLayout;
    private static @Nullable PlacementGizmo.Handle hoverHandle;
    private static @Nullable Vec3 dragStartCenter;
    private static @Nullable Vec3 dragAnchor;
    private static @Nullable Vec3 freeCenter;
    private static @Nullable Quaternionf dragStartRotation;
    private static double dragAnchorAngle;
    private static @Nullable Quaternionf freeRotation;
    private static float dragStartScale;
    private static double dragAnchorParam;
    private static float freeScale;
    private static @Nullable ClientLevel trackedLevel;
    private static @Nullable LocalPlayer trackedPlayer;

    private PlacementSelection() {}

    /** Client tick: mirror sync, drag drive, hover and the owed-commit flush. */
    public static void tick(Minecraft minecraft) {
        if (!ensureTracked(minecraft)) {
            return;
        }
        screenOpen = minecraft.screen != null;
        Placement record = resolved == null ? null : resolveMirror(minecraft.level, resolved);
        boolean rejection = rejectionPending;
        rejectionPending = false;
        Set<SectionPos> rebuild = tickCore(
                minecraft.options.keyAttack.isDown(),
                minecraft.options.keyShift.isDown(),
                minecraft.options.keySprint.isDown(),
                screenOpen,
                minecraft.gameRenderer.getMainCamera().getPosition(),
                minecraft.player.getEyePosition(),
                minecraft.player.getViewVector(1.0F),
                record,
                rejection,
                minecraft.player.blockInteractionRange(),
                realTimeMillis());
        for (SectionPos section : rebuild) {
            // Echoes may have rebuilt any visited section with its dragged record suppressed.
            // Once the ghost goes away, restore every affected section's authoritative geometry.
            minecraft.levelRenderer.setSectionDirty(section.x(), section.y(), section.z());
        }
    }

    /**
     * The left-press decision: true cancels vanilla. The entry chord owns its click (hit
     * toggles/transfers the selection, air/vanilla block is a consumed no-op); without it, a
     * visible handle hit starts the drag and anything else keeps normal interaction.
     */
    public static boolean attack(Minecraft minecraft) {
        if (minecraft.level == null || minecraft.player == null || minecraft.screen != null) {
            return false;
        }
        PlacementTargeting.Target target = PlacementClientAttack.currentTarget();
        PlacementOutlineTargeting.Target outline = PlacementClientAttack.currentOutlineTarget();
        boolean hadPrediction = predictionActive();
        Set<SectionPos> previousSections = predictionRebuildSections();
        Placement previousSelection = selected;
        boolean captured = attackCore(
                PlacementKeyMappings.FREE_PLACEMENT.isDown(),
                minecraft.options.keyShift.isDown(),
                target != null ? target.placement() : null,
                outline != null ? outline.outline().center() : null,
                minecraft.gameRenderer.getMainCamera().getPosition(),
                minecraft.player.getEyePosition(),
                minecraft.player.getViewVector(1.0F));
        if (previousSelection != selected) {
            for (SectionPos section : previousSections) {
                minecraft.levelRenderer.setSectionDirty(section.x(), section.y(), section.z());
            }
        }
        if (!hadPrediction && predictionActive()) {
            // Suppress the authoritative bake before the first predicted frame, once per handoff.
            for (SectionPos section : PREDICTION_SECTIONS) {
                minecraft.levelRenderer.setSectionDirty(section.x(), section.y(), section.z());
            }
        }
        return captured;
    }

    /**
     * One vertical wheel notch on the currently hovered handle. Modifier chords, screens and
     * every non-handle hit stay with vanilla; the core performs a fresh ray hit rather than
     * trusting the last tick's highlight.
     */
    public static boolean scroll(Minecraft minecraft, double scrollDeltaY) {
        if (minecraft.level == null || minecraft.player == null || minecraft.screen != null) {
            return false;
        }
        boolean sneakHeld = minecraft.options.keyShift.isDown();
        boolean sprintHeld = minecraft.options.keySprint.isDown();
        boolean modifierHeld = Screen.hasAltDown()
                || PlacementKeyMappings.FREE_PLACEMENT.isDown()
                || unrecognizedModifierDown(minecraft, GLFW.GLFW_KEY_LEFT_SHIFT)
                || unrecognizedModifierDown(minecraft, GLFW.GLFW_KEY_RIGHT_SHIFT)
                || unrecognizedModifierDown(minecraft,
                        Minecraft.ON_OSX ? GLFW.GLFW_KEY_LEFT_SUPER : GLFW.GLFW_KEY_LEFT_CONTROL)
                || unrecognizedModifierDown(minecraft,
                        Minecraft.ON_OSX ? GLFW.GLFW_KEY_RIGHT_SUPER : GLFW.GLFW_KEY_RIGHT_CONTROL);
        boolean hadPrediction = predictionActive();
        boolean consumed = scrollCore(
                scrollDeltaY,
                sneakHeld,
                sprintHeld,
                modifierHeld,
                false,
                minecraft.gameRenderer.getMainCamera().getPosition(),
                minecraft.player.getEyePosition(),
                minecraft.player.getViewVector(1.0F),
                minecraft.player.blockInteractionRange(),
                realTimeMillis());
        if (!hadPrediction && consumed && predictionActive()) {
            for (SectionPos section : PREDICTION_SECTIONS) {
                minecraft.levelRenderer.setSectionDirty(section.x(), section.y(), section.z());
            }
        }
        return consumed;
    }

    /** World exit / player switch: nothing of the old selection may survive. */
    public static void reset() {
        selected = null;
        resolved = null;
        visible = false;
        screenOpen = false;
        attackPressPending = false;
        attackCaptured = false;
        rejectionPending = false;
        revision = 0L;
        dragHandle = null;
        dragLayout = null;
        hoverHandle = null;
        dragStartCenter = null;
        dragAnchor = null;
        freeCenter = null;
        dragStartRotation = null;
        dragAnchorAngle = 0.0;
        freeRotation = null;
        dragStartScale = 0.0F;
        dragAnchorParam = 0.0;
        freeScale = 0.0F;
        PREDICTION_SECTIONS.clear();
        TRANSITION.clear();
        POSE.reset();
        trackedLevel = null;
        trackedPlayer = null;
    }

    /** Physical release, not a polled modifier/key state, ends the captured press. */
    public static void onMouseButton(int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        if (action == GLFW.GLFW_RELEASE) {
            attackPressPending = false;
            attackCaptured = false;
        } else if (action == GLFW.GLFW_PRESS) {
            attackPressPending = true;
            attackCaptured = false;
        }
    }

    /**
     * One consistent selection sample. The visual center, scale and predicted record share one
     * pose; a later event must take a new view rather than expecting this one to track state.
     */
    public record SelectionView(
            @Nullable Placement selected,
            boolean gizmoVisible,
            boolean dragging,
            boolean ownsPress,
            @Nullable PlacementGizmo.Handle highlight,
            Vec3 center,
            float scale,
            @Nullable Placement preview,
            @Nullable Placement suppressed,
            @Nullable PlacementGizmo.ViewLayout frozenLayout) {
        /** Frozen mid-drag camera layout; otherwise the current camera-facing sampled center. */
        public PlacementGizmo.ViewLayout layout(Vec3 cameraPos) {
            return frozenLayout != null ? frozenLayout : PlacementGizmo.viewLayout(cameraPos, center);
        }

        /** Selection protection: a visible gizmo shields its own placement from break/retrieve. */
        public boolean protects(@Nullable Placement placement) {
            return placement != null && gizmoVisible && placement.equals(selected);
        }
    }

    public static SelectionView view() {
        return view(realTimeMillis());
    }

    static SelectionView view(long now) {
        Placement current = resolved != null ? resolved : selected;
        PlacementVisualTransition.Pose visual = visualPose(now);
        boolean predicted = predictionActive();
        float scale = 1.0F;
        if (current != null) {
            double half = current.localBox().halfExtents().length() * visual.scale();
            scale = (float) Math.max(1.25 * half, 0.35);
        }
        return new SelectionView(
                current,
                selected != null && visible && !screenOpen,
                dragHandle != null,
                dragHandle != null || attackCaptured,
                dragHandle != null ? dragHandle : hoverHandle,
                visual.center(),
                scale,
                predicted ? preview(visual) : null,
                predicted ? resolved : null,
                dragLayout);
    }

    /** The predicted record keeps its quantized identity anchor and consumes the sampled pose. */
    private static Placement preview(PlacementVisualTransition.Pose visual) {
        PlacementTransform transform = new PlacementTransform(
                PlacementRotation.fromQuaternion(visual.rotation()), visual.scale());
        if (resolved instanceof BlockPlacement block) {
            return block.withPose(POSE.center(), transform);
        }
        ItemPlacement item = (ItemPlacement) resolved;
        return new ItemPlacement(
                POSE.center(), item.stack(), transform, item.geometry(), item.rememberOutline());
    }

    /** Explicit server rejection for the current wire original; chunk snapshots are not answers. */
    public static void onTransformRejected(Placement original) {
        if (POSE.awaitingEcho() && original.equals(POSE.origin())) {
            rejectionPending = true;
        }
    }

    static void sender(@Nullable TransformSender replacement) {
        senderOverride = replacement;
    }

    static void clearSender(@Nullable OutlineClearSender replacement) {
        clearSenderOverride = replacement;
    }

    static boolean attackCore(
            boolean entryHeld,
            boolean sneakHeld,
            @Nullable Placement target,
            @Nullable PlacementPos outlineCenter,
            Vec3 cameraPos,
            Vec3 eye,
            Vec3 dir) {
        return attackCore(entryHeld, sneakHeld, target, outlineCenter, cameraPos, eye, dir,
                realTimeMillis());
    }

    static boolean attackCore(
            boolean entryHeld,
            boolean sneakHeld,
            @Nullable Placement target,
            @Nullable PlacementPos outlineCenter,
            Vec3 cameraPos,
            Vec3 eye,
            Vec3 dir,
            long now) {
        if (!attackPressPending) {
            // Every later dispatch belongs to the same physical press, whether it comes from
            // startAttack or continueAttack. Reuse its capture decision without a new selection,
            // visibility toggle, outline clear or drag start.
            return attackCaptured;
        }
        attackPressPending = false;
        attackCaptured = attackPressCore(
                entryHeld, sneakHeld, target, outlineCenter, cameraPos, eye, dir, now);
        return attackCaptured;
    }

    private static boolean attackPressCore(
            boolean entryHeld,
            boolean sneakHeld,
            @Nullable Placement target,
            @Nullable PlacementPos outlineCenter,
            Vec3 cameraPos,
            Vec3 eye,
            Vec3 dir,
            long now) {
        if (entryHeld) {
            // The chord consumes its click even mid-drag or on air: Alt+left never breaks.
            if (dragHandle != null) {
                return true;
            }
            if (target == null) {
                // Entry+sneak+left on a struck outline clears that one record (spec §4, D9);
                // a real placement under the ray keeps the selection chord, and without sneak
                // the click stays a consumed no-op.
                if (sneakHeld && outlineCenter != null) {
                    sendClear(outlineCenter);
                }
                return true;
            }
            if (resolved != null && resolved.equals(target)) {
                visible = !visible;
                return true;
            }
            select(target);
            return true;
        }
        SelectionView selection = view(now);
        if (!selection.gizmoVisible()) {
            return false;
        }
        if (dragHandle != null) {
            // Held repeats belong to the running drag; never restart the gesture mid-drag.
            return true;
        }
        PlacementGizmo.ViewLayout layout = selection.layout(cameraPos);
        Optional<PlacementGizmo.Hit> hit = PlacementGizmo.hit(
                eye, dir, selection.center(), selection.scale(), layout);
        if (hit.isEmpty()) {
            // Selection protection: a plain press on the selected placement is a consumed
            // no-op (no break/retrieve); anything else keeps normal interaction.
            return selection.protects(target);
        }
        beginDrag(hit.get().handle(), eye, dir, layout, now);
        return true;
    }

    private static boolean unrecognizedModifierDown(Minecraft minecraft, int keyCode) {
        return unrecognizedModifierDown(
                InputConstants.isKeyDown(minecraft.getWindow().getWindow(), keyCode),
                keyCode, minecraft.options.keyShift, minecraft.options.keySprint);
    }

    /** A physical Shift/Ctrl key is vanilla unless that exact key is bound to sneak or sprint. */
    static boolean unrecognizedModifierDown(
            boolean keyDown, int keyCode, KeyMapping sneak, KeyMapping sprint) {
        return keyDown && !isAdjustmentBinding(sneak, keyCode) && !isAdjustmentBinding(sprint, keyCode);
    }

    private static boolean isAdjustmentBinding(KeyMapping mapping, int keyCode) {
        InputConstants.Key bound = mapping.getKey();
        return bound.getType() == InputConstants.Type.KEYSYM && bound.getValue() == keyCode;
    }

    /**
     * The wheel decision without Minecraft input state. Sneak selects fine steps and wins over
     * sprint; unrecognized modifiers keep vanilla behavior. A consumed event always denotes a
     * supported handle; an unchanged clamped scale or rejected out-of-reach move still consumes
     * to protect the hotbar.
     */
    static boolean scrollCore(
            double scrollDeltaY,
            boolean sneakHeld,
            boolean sprintHeld,
            boolean modifierHeld,
            boolean screenOpen,
            Vec3 cameraPos,
            Vec3 eye,
            Vec3 dir,
            double reachRange,
            long now) {
        if (scrollDeltaY == 0.0
                || modifierHeld
                || screenOpen
                || dragHandle != null) {
            return false;
        }
        SelectionView selection = view(now);
        if (!selection.gizmoVisible()) {
            return false;
        }
        PlacementGizmo.Handle handle = handleUnder(selection, cameraPos, eye, dir);
        if (handle == null || handle == PlacementGizmo.Handle.CENTER) {
            return false;
        }
        wheelStep(handle, scrollDeltaY > 0.0 ? 1 : -1,
                adjustmentSteps(sneakHeld, sprintHeld), eye, reachRange, now);
        return true;
    }

    private static AdjustmentSteps adjustmentSteps(boolean sneakHeld, boolean sprintHeld) {
        if (sneakHeld) {
            return FINE_STEPS;
        }
        return sprintHeld ? SPRINT_STEPS : NORMAL_STEPS;
    }

    /**
     * Advances selection, gesture and visual transition state. Returned sections may leave dynamic
     * prediction now; every other visited section remains suppressed until the final handoff.
     */
    static Set<SectionPos> tickCore(
            boolean attackHeld,
            boolean sneakHeld,
            boolean sprintHeld,
            boolean screenOpen,
            Vec3 cameraPos,
            Vec3 eye,
            Vec3 dir,
            @Nullable Placement record,
            boolean rejectionReceived,
            double reachRange,
            long now) {
        rejectionReceived |= rejectionPending;
        rejectionPending = false;
        if (selected == null) {
            return Set.of();
        }
        PlacementSelection.screenOpen = screenOpen;
        if (record == null) {
            Set<SectionPos> rebuild = predictionRebuildSections();
            reset();
            return rebuild;
        }
        Placement previousOrigin = POSE.origin();
        boolean wasAwaitingEcho = POSE.awaitingEcho();
        boolean recordChanged = !record.equals(resolved);
        if (recordChanged) {
            resolved = record;
            revision++;
            if (predictionActive()) {
                PREDICTION_SECTIONS.add(record.center().sectionPos());
            }
        }
        if (eye.distanceToSqr(worldCenter(resolved)) >= reachRange * reachRange) {
            // The server's own reach attribute: out of reach drops the selection (spec §1).
            Set<SectionPos> rebuild = predictionRebuildSections();
            reset();
            return rebuild;
        }
        PlacementVisualTransition.Pose visualBeforeSync = visualPose(now);
        POSE.sync(resolved, revision, false);
        boolean rejected = rejectionReceived && POSE.awaitingEcho() && record.equals(POSE.origin());
        if (rejected) {
            // Roll the currently displayed pose back over 50 ms, without another network request.
            revision++;
            POSE.sync(record, revision, true);
            startTransition(visualBeforeSync, pose(record), now);
        } else if (recordChanged && dragHandle == null) {
            boolean geometryOnly = previousOrigin instanceof ItemPlacement
                    && GesturePose.sameContent(previousOrigin, record);
            boolean ownEcho = wasAwaitingEcho && previousOrigin != null
                    && GesturePose.sameIdentity(previousOrigin, record);
            if (geometryOnly || ownEcho) {
                // Identical targets and geometry-only swaps never restart the animation.
                TRANSITION.retarget(pose(POSE), now);
            } else {
                // Foreign writes are authoritative immediately, not another local transition.
                TRANSITION.reset(pose(record));
            }
        }
        if (dragHandle != null && POSE.dragButton() == -1) {
            // A foreign write rebase kills the drag; a rejection already staged its visual rollback.
            if (!rejected) {
                TRANSITION.reset(pose(record));
            }
            clearDragState();
        }
        if (screenOpen) {
            if (dragHandle != null) {
                finishDrag(now);
            }
            hoverHandle = null;
            return settlePrediction(now);
        }
        if (dragHandle != null) {
            AdjustmentSteps steps = adjustmentSteps(sneakHeld, sprintHeld);
            switch (dragHandle) {
                case RING_X, RING_Y, RING_Z -> driveRotation(eye, dir, steps);
                case SCALE_X, SCALE_Y, SCALE_Z -> driveScale(eye, dir, steps);
                default -> driveMove(eye, dir, steps, reachRange);
            }
            if (!attackHeld) {
                finishDrag(now);
                hoverHandle = null;
                return settlePrediction(now);
            }
            hoverHandle = dragHandle;
        } else {
            // The owed final step flushes the frame the echo frees the wire original.
            if (POSE.dirty() && !POSE.awaitingEcho()) {
                send();
            }
            SelectionView selection = view(now);
            hoverHandle = selection.gizmoVisible()
                    ? handleUnder(selection, cameraPos, eye, dir) : null;
        }
        return settlePrediction(now);
    }

    private static Set<SectionPos> predictionRebuildSections() {
        return Set.copyOf(PREDICTION_SECTIONS);
    }

    private static boolean predictionActive() {
        return resolved != null && !PREDICTION_SECTIONS.isEmpty();
    }

    /** Restores static geometry only after both independent handoff conditions have completed. */
    private static Set<SectionPos> settlePrediction(long now) {
        if (!predictionActive()
                || dragHandle != null
                || POSE.awaitingEcho()
                || POSE.dirty()
                || !TRANSITION.complete(now)) {
            return Set.of();
        }
        Set<SectionPos> rebuild = predictionRebuildSections();
        PREDICTION_SECTIONS.clear();
        TRANSITION.reset(pose(POSE));
        return rebuild;
    }

    private static PlacementVisualTransition.Pose visualPose(long now) {
        if (dragHandle != null && freeCenter != null && freeRotation != null) {
            return new PlacementVisualTransition.Pose(freeCenter, freeRotation, freeScale);
        }
        return TRANSITION.sample(now);
    }

    private static void startTransition(
            PlacementVisualTransition.Pose from,
            PlacementVisualTransition.Pose target,
            long now) {
        TRANSITION.reset(from);
        TRANSITION.retarget(target, now);
    }

    private static PlacementVisualTransition.Pose pose(Placement placement) {
        return new PlacementVisualTransition.Pose(
                worldCenter(placement), placement.transform().toQuaternion(), placement.transform().scale());
    }

    private static PlacementVisualTransition.Pose pose(GesturePose pose) {
        return new PlacementVisualTransition.Pose(vec3(pose.center()), pose.rotation(), pose.scale());
    }

    private static long realTimeMillis() {
        return System.nanoTime() / 1_000_000L;
    }

    private static void select(Placement target) {
        POSE.reset();
        selected = target;
        resolved = target;
        visible = true;
        revision = 0L;
        dragHandle = null;
        dragLayout = null;
        hoverHandle = null;
        dragStartCenter = null;
        dragAnchor = null;
        freeCenter = null;
        dragStartRotation = null;
        dragAnchorAngle = 0.0;
        freeRotation = null;
        dragStartScale = 0.0F;
        dragAnchorParam = 0.0;
        freeScale = 0.0F;
        PREDICTION_SECTIONS.clear();
        // focusSwitch forces the rebase even onto a same-content twin.
        POSE.sync(target, revision, true);
        TRANSITION.reset(pose(target));
    }

    private static void beginDrag(
            PlacementGizmo.Handle handle,
            Vec3 eye,
            Vec3 dir,
            PlacementGizmo.ViewLayout layout,
            long now) {
        PlacementVisualTransition.Pose visual = visualPose(now);
        TRANSITION.reset(visual);
        freeCenter = visual.center();
        freeRotation = visual.rotation();
        freeScale = visual.scale();
        dragHandle = handle;
        PREDICTION_SECTIONS.add(resolved.center().sectionPos());
        dragLayout = layout;
        dragStartCenter = freeCenter;
        switch (handle) {
            case RING_X, RING_Y, RING_Z -> {
                dragStartRotation = new Quaternionf(freeRotation);
                dragAnchorAngle = PlacementGizmo.ringAngle(handle, eye, dir, freeCenter);
            }
            case SCALE_X, SCALE_Y, SCALE_Z -> {
                dragStartScale = freeScale;
                dragAnchorParam = PlacementGizmo.axisParameter(handle, eye, dir, freeCenter);
            }
            default -> {
                // The start ray's own constraint point makes the first continuous frame jump-free.
                dragAnchor = PlacementGizmo.dragCenter(handle, eye, dir, freeCenter, freeCenter);
            }
        }
        POSE.beginDrag(GLFW.GLFW_MOUSE_BUTTON_LEFT);
    }

    /**
     * Applies one discrete wheel step to the predicted pose. Movement and scale are relative
     * increments; rotation retains GLOBAL world-axis left multiplication and only uses the
     * authoritative storage grid after applying the gesture angle.
     */
    private static void wheelStep(
            PlacementGizmo.Handle handle,
            int direction,
            AdjustmentSteps steps,
            Vec3 eye,
            double reachRange,
            long now) {
        PlacementPos center = POSE.center();
        int moveStep = steps.moveUnits();
        switch (handle) {
            case AXIS_X, PLANE_YZ -> {
                PlacementPos target = new PlacementPos(
                        center.x() + direction * moveStep, center.y(), center.z());
                if (!PlacementTargeting.withinReach(eye, reachRange, target)) {
                    return;
                }
                POSE.center(target);
            }
            case AXIS_Y, PLANE_ZX -> {
                PlacementPos target = new PlacementPos(
                        center.x(), center.y() + direction * moveStep, center.z());
                if (!PlacementTargeting.withinReach(eye, reachRange, target)) {
                    return;
                }
                POSE.center(target);
            }
            case AXIS_Z, PLANE_XY -> {
                PlacementPos target = new PlacementPos(
                        center.x(), center.y(), center.z() + direction * moveStep);
                if (!PlacementTargeting.withinReach(eye, reachRange, target)) {
                    return;
                }
                POSE.center(target);
            }
            case RING_X, RING_Y, RING_Z -> {
                float angle = (float) Math.toRadians(direction * steps.rotationDegrees());
                Quaternionf rotated = new Quaternionf()
                        .rotationAxis(
                                angle,
                                handle == PlacementGizmo.Handle.RING_X ? 1.0F : 0.0F,
                                handle == PlacementGizmo.Handle.RING_Y ? 1.0F : 0.0F,
                                handle == PlacementGizmo.Handle.RING_Z ? 1.0F : 0.0F)
                        .mul(POSE.rotation());
                PlacementRotation current = PlacementGizmo.quantizeRotation(
                        PlacementRotation.fromQuaternion(POSE.rotation()),
                        PlacementRotation.STORAGE_STEP_DEGREES);
                PlacementRotation quantized = PlacementGizmo.quantizeRotation(
                        PlacementRotation.fromQuaternion(rotated),
                        PlacementRotation.STORAGE_STEP_DEGREES);
                if (quantized.equals(current)) {
                    return;
                }
                POSE.rotation().set(quantized.toQuaternion());
            }
            case SCALE_X, SCALE_Y, SCALE_Z -> {
                float quantized = PlacementTransform.sanitizeScale(
                        POSE.scale() + direction * steps.scale(), minScale(), maxScale());
                if (quantized == POSE.scale()) {
                    return;
                }
                POSE.scale(quantized);
            }
            case CENTER -> {
                return;
            }
        }
        PREDICTION_SECTIONS.add(resolved.center().sectionPos());
        TRANSITION.retarget(pose(POSE), now);
        POSE.markStep();
        if (!POSE.awaitingEcho()) {
            send();
        }
    }

    /**
     * Move drag: solve the continuous center and stage its explicitly gridded pose for release.
     * Both the continuous candidate and its commit grid cell must be in reach; rejection keeps
     * the last legal visual and quantized pose so a later in-bound ray can resume normally.
     */
    private static void driveMove(Vec3 eye, Vec3 dir, AdjustmentSteps steps, double reachRange) {
        Vec3 free = PlacementGizmo.dragCenter(dragHandle, eye, dir, dragStartCenter, dragAnchor);
        if (!PlacementTargeting.withinReach(eye, reachRange, free)) {
            return;
        }
        PlacementPos quantized = PlacementGizmo.quantize(free, steps.moveUnits());
        if (!PlacementTargeting.withinReach(eye, reachRange, quantized)) {
            return;
        }
        freeCenter = free;
        if (!quantized.equals(POSE.center())) {
            POSE.center(quantized);
            POSE.markStep();
        }
    }

    /**
     * Ring drag: solve the free world-axis rotation and stage its current gesture grid. The
     * gesture-grid comparison suppresses angle changes within one cell; the storage-grid
     * comparison distinguishes quaternion round-trip drift from a real finer-grid staged value,
     * so switching to a coarser mode still re-grids on release.
     */
    private static void driveRotation(Vec3 eye, Vec3 dir, AdjustmentSteps steps) {
        Quaternionf free = PlacementGizmo.dragRotation(
                dragHandle, eye, dir, dragStartCenter, dragStartRotation, dragAnchorAngle);
        freeRotation = free;
        float step = steps.rotationDegrees();
        PlacementRotation quantized = PlacementGizmo.quantizeRotation(
                PlacementRotation.fromQuaternion(free), step);
        PlacementRotation current = PlacementRotation.fromQuaternion(POSE.rotation());
        if (!quantized.equals(PlacementGizmo.quantizeRotation(current, step))
                || !quantized.equals(PlacementGizmo.quantizeRotation(
                        current, PlacementRotation.STORAGE_STEP_DEGREES))) {
            POSE.rotation().set(quantized.toQuaternion());
            POSE.markStep();
        }
    }

    /** Scale drag: continuous axis-distance preview, explicit gesture grid for the staged pose. */
    private static void driveScale(Vec3 eye, Vec3 dir, AdjustmentSteps steps) {
        double param = PlacementGizmo.axisParameter(dragHandle, eye, dir, dragStartCenter);
        float min = minScale();
        float max = maxScale();
        double free = PlacementGizmo.dragScale(dragStartScale, dragAnchorParam, param);
        freeScale = (float) Math.max(min, Math.min(max, free));
        float quantized = PlacementTransform.snapScale(freeScale, steps.scale(), min, max);
        if (quantized != POSE.scale()) {
            POSE.scale(quantized);
            POSE.markStep();
        }
    }

    private static float minScale() {
        return resolved instanceof BlockPlacement
                ? PlacementTransform.BLOCK_MIN_SCALE
                : PlacementTransform.ITEM_MIN_SCALE;
    }

    private static float maxScale() {
        return resolved instanceof BlockPlacement
                ? PlacementTransform.BLOCK_MAX_SCALE
                : PlacementTransform.ITEM_MAX_SCALE;
    }

    private static void clearDragState() {
        dragHandle = null;
        dragLayout = null;
        dragAnchor = null;
        freeCenter = null;
        dragStartRotation = null;
        dragAnchorAngle = 0.0;
        freeRotation = null;
        dragStartScale = 0.0F;
        dragAnchorParam = 0.0;
        freeScale = 0.0F;
    }

    private static void finishDrag(long now) {
        PlacementVisualTransition.Pose visual = visualPose(now);
        POSE.endDrag();
        startTransition(visual, pose(POSE), now);
        clearDragState();
        // Release sends exactly one final quantized pose. An earlier wheel request may still be
        // in flight: sending now would carry a stale original, so the owed pose stays dirty for
        // the post-echo flush.
        if (!POSE.awaitingEcho() && POSE.dirty()) {
            send();
        }
    }

    private static void send() {
        Placement origin = POSE.origin();
        if (origin == null) {
            return;
        }
        PlacementTransformPayload payload = new PlacementTransformPayload(
                origin,
                POSE.center(),
                new PlacementTransform(PlacementRotation.fromQuaternion(POSE.rotation()), POSE.scale()));
        TransformSender override = senderOverride;
        if (override != null) {
            override.send(payload);
        } else {
            PacketDistributor.sendToServer(payload);
        }
        POSE.sent();
    }

    /** The clear claim names one outline center; existence is the whole payload (spec §4, D9). */
    private static void sendClear(PlacementPos center) {
        PlacementOutlineClearRequestPayload payload = new PlacementOutlineClearRequestPayload(center);
        OutlineClearSender override = clearSenderOverride;
        if (override != null) {
            override.send(payload);
        } else {
            PacketDistributor.sendToServer(payload);
        }
    }

    private static @Nullable PlacementGizmo.Handle handleUnder(
            SelectionView selection, Vec3 cameraPos, Vec3 eye, Vec3 dir) {
        return PlacementGizmo.hit(
                        eye, dir, selection.center(), selection.scale(), selection.layout(cameraPos))
                .map(PlacementGizmo.Hit::handle)
                .orElse(null);
    }

    /**
     * The selection's current stored record: the fast path finds it unchanged in its own chunk
     * layer; a write-back (own echo or foreign) or a geometry upgrade replaced it, so the
     * same-identity record at the pose's center wins, falling back to the nearest around the
     * old center. Nothing found
     * means the record was broken/retrieved or left the loaded mirror — the caller aborts.
     */
    private static @Nullable Placement resolveMirror(ClientLevel level, Placement current) {
        ChunkPos cell = current.center().chunkPos();
        if (level.hasChunk(cell.x, cell.z)) {
            LevelChunk chunk = level.getChunkSource().getChunk(cell.x, cell.z, false);
            if (chunk != null) {
                Optional<PlacementStorage> storage = PlacementStorage.existing(chunk);
                if (storage.isPresent()) {
                    for (Placement placement : storage.get().placements()) {
                        if (placement.equals(current)) {
                            return placement;
                        }
                    }
                }
            }
        }
        Vec3 oldCenter = worldCenter(current);
        PlacementPos predicted = POSE.center();
        Placement[] exact = new Placement[1];
        Placement[] found = new Placement[1];
        double[] best = {Double.MAX_VALUE};
        PlacementQuery.forEach(level, new AABB(current.center().blockPos()).inflate(RESOLVE_RADIUS), placement -> {
            if (!GesturePose.sameIdentity(current, placement)) {
                return;
            }
            // The pose's own center wins: own echoes and same-pose foreign writes resolve to
            // the intended record instead of stealing a same-content twin's identity.
            if (placement.center().equals(predicted)) {
                exact[0] = placement;
                return;
            }
            double distance = worldCenter(placement).distanceToSqr(oldCenter);
            if (distance < best[0]) {
                best[0] = distance;
                found[0] = placement;
            }
        });
        return exact[0] != null ? exact[0] : found[0];
    }

    /** Level/player identity gate; a switch drops the whole selection. */
    private static boolean ensureTracked(Minecraft minecraft) {
        if (minecraft.level == null || minecraft.player == null) {
            reset();
            return false;
        }
        if (minecraft.level != trackedLevel || minecraft.player != trackedPlayer) {
            reset();
            trackedLevel = minecraft.level;
            trackedPlayer = minecraft.player;
        }
        return true;
    }

    private static Vec3 worldCenter(Placement placement) {
        return vec3(placement.center());
    }

    private static Vec3 vec3(PlacementPos pos) {
        return new Vec3(pos.blockX(), pos.blockY(), pos.blockZ());
    }
}

package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import java.util.Objects;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

/**
 * The running gesture pose: the client's prediction of the focus placement's pose, plus the
 * revision state that decides when the server takes it back. Upstream applies a pose
 * optimistically and then sends it ({@code ClientStation.perform}), and the next notch or drag
 * step reads that local pose ({@code Placer.scrollPlaced}/{@code dragPlaced}): the server's
 * answer confirms or corrects the prediction, it never restarts the gesture. placefree's
 * session revision bumps on every write-back, so our own echo is recognised by an
 * unacknowledged send plus content identity — mid-gesture it keeps the pose and the drag,
 * once the gesture is over the answered pose is adopted, and a foreign focus rebases while a
 * lost one aborts. An A/D focus switch
 * rebases unconditionally via the payload's explicit {@code focusSwitch} flag: a twin placement
 * or a same-cell swap would fool content identity. One refinement keeps that identification
 * honest: a send stays unacknowledged until its echo — further sends defer meanwhile, so the
 * wire original never lags the server's advanced focus and trips the identity gate.
 */
public final class GesturePose {
    private long revision = -1L;
    private @Nullable Placement origin;
    private PlacementPos center;
    private final Quaternionf rotation = new Quaternionf();
    private float scale = 1.0F;
    private boolean dirty;
    private boolean inFlight;
    private int dragButton = -1;
    // A transform request the server has not answered yet: the next send must wait for the
    // echo, or its wire original (the focus copy) lags the server's advanced focus and the
    // identity gate rejects it — losing the commit and snapping back to a stale pose.
    private boolean awaitingEcho;

    /**
     * Whether a gesture may run, with the pose synced to the caller's revision. An empty focus
     * aborts it. {@code focusSwitch} marks a selection transfer, which rebases even when the new
     * focus matches the old content.
     */
    public boolean sync(@Nullable Placement focus, long revision, boolean focusSwitch) {
        if (focus == null) {
            reset();
            return false;
        }
        if (this.revision != revision) {
            this.revision = revision;
            if (!focusSwitch && origin instanceof ItemPlacement itemOrigin
                    && focus instanceof ItemPlacement itemFocus
                    && !Objects.equals(itemOrigin.geometry(), itemFocus.geometry())
                    && sameContent(origin, focus)) {
                // Pure geometry replacement: center, transform and item fields match the
                // confirmed origin, so neither the prediction nor an in-flight send moves.
                origin = focus;
                return true;
            }
            // Any other bump answers or supersedes the in-flight send: the focus copy is
            // current again, so the next send may carry it as the wire original. Only a bump
            // that answers an unacknowledged send can be our echo — pose-agnostic identity
            // ignores pose, so a same-item foreign focus would otherwise pass for one mid-drag.
            boolean answersOurSend = awaitingEcho;
            awaitingEcho = false;
            boolean ownEcho = answersOurSend && !focusSwitch && origin != null
                    && sameIdentity(origin, focus) && gesturing();
            if (ownEcho) {
                // Our own write-back, answered mid-gesture: the prediction and the drag live.
                origin = focus;
            } else {
                rebase(focus);
            }
        }
        return true;
    }

    /** Close / world change: nothing of the old gesture may survive into the next. */
    public void reset() {
        revision = -1L;
        origin = null;
        dragButton = -1;
        dirty = false;
        inFlight = false;
        awaitingEcho = false;
    }

    /** Whether the pose has been synced to a focus at least once (the book rows may display it). */
    public boolean synced() {
        return origin != null;
    }

    /**
     * Whether a running gesture owns the focus node and camera shot, from its first step until
     * the echo that answers the final send. Framing must leave them alone meanwhile.
     */
    public boolean ownsFocus() {
        return inFlight;
    }

    /** A drag is held, or steps are still owed to the server: the gesture is not over. */
    public boolean gesturing() {
        return dragButton != -1 || dirty;
    }

    public void beginDrag(int button) {
        dragButton = button;
        inFlight = true;
    }

    public void endDrag() {
        dragButton = -1;
    }

    public void markStep() {
        dirty = true;
        inFlight = true;
    }

    public void sent() {
        dirty = false;
        awaitingEcho = true;
        // The unacknowledged send owns the node until its echo rebases.
        inFlight = true;
    }

    public boolean awaitingEcho() {
        return awaitingEcho;
    }

    public PlacementPos center() {
        return center;
    }

    public void center(PlacementPos center) {
        this.center = center;
    }

    public Quaternionf rotation() {
        return rotation;
    }

    public float scale() {
        return scale;
    }

    public void scale(float scale) {
        this.scale = scale;
    }

    public boolean dirty() {
        return dirty;
    }

    public int dragButton() {
        return dragButton;
    }

    /** The wire original: the most recently confirmed server record of the focus placement. */
    public @Nullable Placement origin() {
        return origin;
    }

    public void rebase(Placement focus) {
        origin = focus;
        center = focus.center();
        rotation.set(focus.transform().toQuaternion());
        scale = focus.transform().scale();
        dragButton = -1;
        dirty = false;
        inFlight = false;
    }

    /**
     * Item content and pose with geometry ignored: center, stack (item, components and count),
     * transform and rememberOutline must all match. A pure geometry upgrade satisfies this,
     * while a transform write-back moves center/transform and is matched by {@link #sameIdentity}.
     * The stack comparison is {@link ItemPlacement#equals}'s own — ItemStack has identity
     * equality, so a decoded stack never matches by {@code equals}.
     */
    public static boolean sameContent(Placement left, Placement right) {
        if (left instanceof BlockPlacement a && right instanceof BlockPlacement b) {
            return a.state().equals(b.state());
        }
        if (left instanceof ItemPlacement a && right instanceof ItemPlacement b) {
            return a.center().equals(b.center())
                    && a.transform().equals(b.transform())
                    && ItemStack.isSameItemSameComponents(a.stack(), b.stack())
                    && a.stack().getCount() == b.stack().getCount()
                    && a.rememberOutline() == b.rememberOutline();
        }
        return false;
    }

    /**
     * Pose- and geometry-agnostic item/block identity for matching a record across a pose
     * write-back or a geometry upgrade (own transform echo, mirror re-resolution).
     */
    static boolean sameIdentity(Placement left, Placement right) {
        if (left instanceof BlockPlacement a && right instanceof BlockPlacement b) {
            return a.state().equals(b.state());
        }
        if (left instanceof ItemPlacement a && right instanceof ItemPlacement b) {
            return ItemStack.isSameItemSameComponents(a.stack(), b.stack())
                    && a.stack().getCount() == b.stack().getCount();
        }
        return false;
    }
}

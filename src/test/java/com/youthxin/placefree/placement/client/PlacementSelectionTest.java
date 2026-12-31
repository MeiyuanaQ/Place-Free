package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementOutlineClearRequestPayload;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.PlacementTransformPayload;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Headless state machine of the world selection: the entry chord's select/toggle/transfer/no-op
 * decisions, the entry+sneak individual outline clear, screen hiding and record loss, constrained
 * move/ring/scale drags (normal 1/16, sneak 1/64 or sprint whole-block centers; normal 7.5°,
 * sneak 1° or sprint 90° rotation; normal/sprint 0.25 or sneak 0.05 scale steps with form clamps),
 * continuous visual pose independent of those commit grids,
 * and the GesturePose-backed release-only commit, echo gate, owed flush and foreign-write rebase.
 * The Minecraft adapters stay out; the core takes plain values and the wire sends are recorded
 * through the sender seams.
 */
class PlacementSelectionTest {
    private static final PlacementPos CENTER_A = new PlacementPos(32, 32, 32);
    private static final Vec3 WORLD_A = new Vec3(0.5, 0.5, 0.5);
    /** The shared ray straight at A's center sphere: eye two blocks south on the Z axis. */
    private static final Vec3 EYE = new Vec3(0.5, 0.5, -2);
    private static final Vec3 DIR = new Vec3(0, 0, 1);
    /** Ray from the +Z side onto the SCALE_Z tip box; the slight tilt keeps it off the axis line. */
    private static final Vec3 SCALE_DIR = new Vec3(0, -0.01, -1).normalize();
    /** Generous reach for every scenario except the explicit reach-loss test. */
    private static final double REACH = 64.0;

    private final List<PlacementTransformPayload> sent = new ArrayList<>();
    private final List<PlacementOutlineClearRequestPayload> cleared = new ArrayList<>();
    private BlockPlacement blockA;
    private BlockPlacement blockB;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @BeforeEach
    void setUp() {
        PlacementSelection.reset();
        PlacementSelection.sender(this.sent::add);
        PlacementSelection.clearSender(this.cleared::add);
        this.blockA = new BlockPlacement(CENTER_A, Blocks.STONE.defaultBlockState());
        this.blockB = new BlockPlacement(new PlacementPos(160, 32, 32), Blocks.DIRT.defaultBlockState());
    }

    @AfterEach
    void tearDown() {
        PlacementSelection.reset();
        PlacementSelection.sender(null);
        PlacementSelection.clearSender(null);
    }

    private static boolean pressAttack(
            boolean entryHeld,
            boolean sneakHeld,
            @org.jetbrains.annotations.Nullable Placement target,
            @org.jetbrains.annotations.Nullable PlacementPos outlineCenter,
            Vec3 cameraPos,
            Vec3 eye,
            Vec3 dir) {
        PlacementSelection.onMouseButton(
                org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
        PlacementSelection.onMouseButton(
                org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT, org.lwjgl.glfw.GLFW.GLFW_PRESS);
        return PlacementSelection.attackCore(
                entryHeld, sneakHeld, target, outlineCenter, cameraPos, eye, dir);
    }

    private void selectA() {
        assertTrue(pressAttack(true, false, this.blockA, null, EYE, EYE, DIR));
    }

    private void startCenterDrag() {
        assertTrue(pressAttack(false, false, this.blockA, null, EYE, EYE, DIR));
        assertTrue(PlacementSelection.view().dragging());
        assertEquals(PlacementGizmo.Handle.CENTER, PlacementSelection.view().highlight());
    }

    private static Vec3 eyeX(double x) {
        return new Vec3(x, 0.5, -2);
    }

    private void dragTick(double eyeX, long now) {
        PlacementSelection.tickCore(true, false, false, false, eyeX(eyeX), eyeX(eyeX), DIR, this.blockA, false, REACH, now);
    }

    private Aim startAxisXDrag() {
        Aim initial = aim(PlacementGizmo.Handle.AXIS_X, WORLD_A, -1.0);
        assertTrue(pressAttack(
                false, false, this.blockA, null, initial.eye(), initial.eye(), initial.dir()));
        assertTrue(PlacementSelection.view().dragging());
        assertEquals(PlacementGizmo.Handle.AXIS_X, PlacementSelection.view().highlight());
        return initial;
    }

    /** Aim from a fixed eye along negative X so the solved center is centerX on the world axis. */
    private void fixedEyeDragTick(
            Aim initial, double centerX, boolean sprintHeld, double reachRange, long now) {
        Vec3 axisPoint = new Vec3(centerX - PlacementSelection.view().scale(), WORLD_A.y, WORLD_A.z);
        Vec3 dir = axisPoint.subtract(initial.eye()).normalize();
        PlacementSelection.tickCore(
                true, false, sprintHeld, false, initial.eye(), initial.eye(), dir,
                this.blockA, false, reachRange, now);
    }

    /**
     * Eye on the RING_Z band, 10 degrees around it: the radius derives from the same locked
     * world scale as hit testing, and the angle keeps the ray clear of the plane handles.
     */
    private static Vec3 ringEye(double degrees) {
        double angle = Math.toRadians(degrees);
        double radius = PlacementGizmo.RING_RADIUS * PlacementSelection.view().scale();
        return new Vec3(0.5 + radius * Math.cos(angle), 0.5 + radius * Math.sin(angle), -2);
    }

    private void startRingDrag() {
        assertTrue(pressAttack(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR));
        assertTrue(PlacementSelection.view().dragging());
        assertEquals(PlacementGizmo.Handle.RING_Z, PlacementSelection.view().highlight());
    }

    private void ringTick(double degrees, boolean sneak, boolean sprint, long now) {
        PlacementSelection.tickCore(true, sneak, sprint, false, ringEye(degrees), ringEye(degrees), DIR, this.blockA, false, REACH, now);
    }

    private void startScaleDrag(Placement record) {
        Vec3 eye = new Vec3(WORLD_A.x, WORLD_A.y, 3);
        float scale = PlacementSelection.view().scale();
        double tipZ = WORLD_A.z + PlacementGizmo.SCALE_TIP_OFFSET * scale;
        Vec3 aim = new Vec3(0.1 * scale, 0, tipZ - eye.z).normalize();
        assertTrue(pressAttack(false, false, record, null, eye, eye, aim));
        assertTrue(PlacementSelection.view().dragging());
        assertEquals(PlacementGizmo.Handle.SCALE_Z, PlacementSelection.view().highlight());
    }

    private void scaleTick(Placement record, double eyeZ, boolean sneak, long now) {
        PlacementSelection.tickCore(true, sneak, false, false, new Vec3(0.5, 0.5, eyeZ), new Vec3(0.5, 0.5, eyeZ), SCALE_DIR, record, false, REACH, now);
    }

    private record Aim(Vec3 eye, Vec3 dir) {}

    private record MoveCase(PlacementGizmo.Handle handle, int x, int y, int z) {}

    private static Aim aim(PlacementGizmo.Handle handle) {
        return aim(handle, WORLD_A, 1.0);
    }

    private static Aim aim(PlacementGizmo.Handle handle, Vec3 center) {
        return aim(handle, center, 1.0);
    }

    /** A real ray onto the requested handle, with no competing center/ring/plane hit. */
    private static Aim aim(PlacementGizmo.Handle handle, Vec3 center, double axisSide) {
        float scale = PlacementSelection.view().scale();
        double angle = Math.toRadians(10.0);
        double ring = PlacementGizmo.RING_RADIUS * scale;
        double plane = (PlacementGizmo.PLANE_INNER + PlacementGizmo.PLANE_OUTER) * 0.5 * scale;
        double axis = axisSide * scale;
        double tip = axisSide * PlacementGizmo.SCALE_TIP_OFFSET * scale;
        Vec3 target = switch (handle) {
            case CENTER -> center;
            case AXIS_X -> center.add(axis, 0, 0);
            case AXIS_Y -> center.add(0, axis, 0);
            case AXIS_Z -> center.add(0, 0, axis);
            case PLANE_XY -> center.add(plane, plane, 0);
            case PLANE_YZ -> center.add(0, plane, plane);
            case PLANE_ZX -> center.add(plane, 0, plane);
            case RING_X -> center.add(0, ring * Math.cos(angle), ring * Math.sin(angle));
            case RING_Y -> center.add(ring * Math.sin(angle), 0, ring * Math.cos(angle));
            case RING_Z -> center.add(ring * Math.cos(angle), ring * Math.sin(angle), 0);
            case SCALE_X -> center.add(tip, 0, 0);
            case SCALE_Y -> center.add(0, tip, 0);
            case SCALE_Z -> center.add(0, 0, tip);
        };
        Vec3 dir = switch (handle) {
            case PLANE_YZ, RING_X -> new Vec3(1, 0, 0);
            case PLANE_ZX, RING_Y -> new Vec3(0, 1, 0);
            case AXIS_Z, SCALE_Z -> new Vec3(1, 0, 0);
            default -> new Vec3(0, 0, 1);
        };
        Vec3 eye = target.subtract(dir.scale(3.0));
        assertEquals(handle, PlacementGizmo.hit(
                        eye, dir, center, scale, PlacementGizmo.viewLayout(eye, center))
                .orElseThrow()
                .handle());
        return new Aim(eye, dir);
    }

    private static boolean wheel(Aim aim, double scrollDeltaY, long now) {
        return wheel(aim, scrollDeltaY, false, false, REACH, now);
    }

    private static boolean wheel(Aim aim, double scrollDeltaY, boolean sprintHeld, long now) {
        return wheel(aim, scrollDeltaY, false, sprintHeld, REACH, now);
    }

    private static boolean wheel(
            Aim aim, double scrollDeltaY, boolean sneakHeld, boolean sprintHeld, long now) {
        return wheel(aim, scrollDeltaY, sneakHeld, sprintHeld, REACH, now);
    }

    private static boolean wheel(
            Aim aim, double scrollDeltaY, boolean sprintHeld, double reachRange, long now) {
        return wheel(aim, scrollDeltaY, false, sprintHeld, reachRange, now);
    }

    private static boolean wheel(
            Aim aim,
            double scrollDeltaY,
            boolean sneakHeld,
            boolean sprintHeld,
            double reachRange,
            long now) {
        return PlacementSelection.scrollCore(
                scrollDeltaY, sneakHeld, sprintHeld, false, false,
                aim.eye(), aim.eye(), aim.dir(), reachRange, now);
    }

    /** Seed one in-flight wheel request without moving the center used by the drag helpers. */
    private void sendInitialRingWheelStep() {
        assertTrue(wheel(aim(PlacementGizmo.Handle.RING_Z), 1.0, 100L));
        assertEquals(1, this.sent.size());
        assertSame(this.blockA, this.sent.get(0).original());
    }

    private static Placement echoedInitialRingStep() {
        return new BlockPlacement(CENTER_A, Blocks.STONE.defaultBlockState(),
                new PlacementTransform(new PlacementRotation(0.0F, 0.0F, 7.5F), 1.0F));
    }

    private static void assertRotationEquals(PlacementRotation expected, PlacementRotation actual) {
        assertEquals(expected.x(), actual.x(), 1.0E-3F);
        assertEquals(expected.y(), actual.y(), 1.0E-3F);
        assertEquals(expected.z(), actual.z(), 1.0E-3F);
    }

    private void resetWheelCase() {
        PlacementSelection.reset();
        this.sent.clear();
    }

    @Test
    void entryChordSelectsTogglesAndTransfers() {
        selectA();
        assertSame(this.blockA, PlacementSelection.view().selected());
        assertTrue(PlacementSelection.view().gizmoVisible());
        assertEquals(WORLD_A, PlacementSelection.view().center());

        assertTrue(pressAttack(true, false, this.blockA, null, EYE, EYE, DIR));
        assertFalse(PlacementSelection.view().gizmoVisible(), "re-click hides");
        assertSame(this.blockA, PlacementSelection.view().selected(), "hiding keeps the selection");

        assertTrue(pressAttack(true, false, this.blockA, null, EYE, EYE, DIR));
        assertTrue(PlacementSelection.view().gizmoVisible(), "third click shows again");

        assertTrue(pressAttack(true, false, this.blockB, null, EYE, EYE, DIR));
        assertSame(this.blockB, PlacementSelection.view().selected());
        assertEquals(new Vec3(2.5, 0.5, 0.5), PlacementSelection.view().center(),
                "transfer rebases the pose onto the new record");
    }

    @Test
    void entryChordOnAirConsumesWithoutSelectionChange() {
        assertTrue(pressAttack(true, false, null, null, EYE, EYE, DIR));
        assertNull(PlacementSelection.view().selected());
        selectA();
        assertTrue(pressAttack(true, false, null, null, EYE, EYE, DIR));
        assertSame(this.blockA, PlacementSelection.view().selected());
        assertTrue(PlacementSelection.view().gizmoVisible());
    }

    @Test
    void entrySneakChordClearsOneOutlinePerClickAndConsumesIt() {
        selectA();
        PlacementPos first = new PlacementPos(24, 64, 8);
        PlacementPos second = new PlacementPos(32, 64, 8);

        assertTrue(pressAttack(true, true, null, first, EYE, EYE, DIR));
        assertEquals(1, this.cleared.size());
        assertEquals(first, this.cleared.get(0).center());
        assertSame(this.blockA, PlacementSelection.view().selected(), "clearing never touches the selection");
        assertTrue(PlacementSelection.view().gizmoVisible());
        assertTrue(this.sent.isEmpty(), "the clear claim rides its own payload, not a transform");

        assertTrue(pressAttack(true, true, null, second, EYE, EYE, DIR));
        assertEquals(2, this.cleared.size(), "one record per click, no batch");
        assertEquals(second, this.cleared.get(1).center());
    }

    @Test
    void clearChordNeedsTheEntryKeySneakAndAStruckOutline() {
        assertTrue(pressAttack(true, false, null, CENTER_A, EYE, EYE, DIR));
        assertTrue(this.cleared.isEmpty(), "without sneak the click stays a consumed no-op");
        assertTrue(pressAttack(true, true, null, null, EYE, EYE, DIR));
        assertTrue(this.cleared.isEmpty(), "no struck outline means nothing to clear");
        assertFalse(pressAttack(false, true, null, CENTER_A, EYE, EYE, DIR),
                "without the entry key sneak+left keeps vanilla interaction");
        assertTrue(this.cleared.isEmpty());
        assertNull(PlacementSelection.view().selected());
    }

    @Test
    void entryChordOnARealPlacementKeepsTheSelectionChord() {
        assertTrue(pressAttack(true, true, this.blockA, CENTER_A, EYE, EYE, DIR));
        assertSame(this.blockA, PlacementSelection.view().selected());
        assertTrue(PlacementSelection.view().gizmoVisible());
        assertTrue(this.cleared.isEmpty(), "a real placement under the ray owns the chord");
    }

    @Test
    void clearChordMidDragIsConsumedWithoutSending() {
        selectA();
        startCenterDrag();
        assertTrue(pressAttack(true, true, null, CENTER_A, EYE, EYE, DIR));
        assertTrue(this.cleared.isEmpty(), "the chord consumes its click mid-drag");
        assertTrue(PlacementSelection.view().dragging());
    }

    @Test
    void plainPressWithoutSelectionOrOffTargetKeepsVanilla() {
        assertFalse(pressAttack(false, false, this.blockA, null, EYE, EYE, DIR));
        assertNull(PlacementSelection.view().selected());
        selectA();
        assertFalse(pressAttack(false, false, null, null, new Vec3(5, 5, -2), new Vec3(5, 5, -2), DIR),
                "off every handle and off any target is normal interaction");
        assertFalse(pressAttack(false, false, this.blockB, null, new Vec3(5, 5, -2), new Vec3(5, 5, -2), DIR),
                "another placement is not protected: it keeps break/retrieve interaction");
        assertFalse(PlacementSelection.view().dragging());
    }

    @Test
    void unconsumedHeldPressCannotStartSelectionOrDrag() {
        assertFalse(pressAttack(false, false, this.blockA, null, EYE, EYE, DIR));
        PlacementSelection.tickCore(true, false, false, false, EYE, EYE, DIR,
                null, false, REACH, 1000L);
        assertFalse(PlacementSelection.attackCore(true, false, this.blockA, null, EYE, EYE, DIR));
        assertNull(PlacementSelection.view().selected(), "pressing Alt mid-hold is not a new selection edge");

        PlacementSelection.reset();
        selectA();
        PlacementSelection.onMouseButton(
                org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
        Vec3 offHandle = new Vec3(5, 5, -2);
        assertFalse(pressAttack(false, false, this.blockB, null, offHandle, offHandle, DIR));
        PlacementSelection.tickCore(true, false, false, false, offHandle, offHandle, DIR,
                this.blockA, false, REACH, 1010L);
        assertFalse(PlacementSelection.attackCore(false, false, this.blockA, null, EYE, EYE, DIR));
        assertFalse(PlacementSelection.view().dragging(), "sweeping onto a handle mid-hold starts no drag");
    }

    @Test
    void plainPressOnSelectedPlacementOffHandleIsConsumed() {
        selectA();
        assertTrue(pressAttack(false, false, this.blockA, null, new Vec3(5, 5, -2), new Vec3(5, 5, -2), DIR),
                "selection protection: clicking the selected placement off-handle is a consumed no-op");
        assertFalse(PlacementSelection.view().dragging(), "protection never starts a drag");
        assertTrue(this.sent.isEmpty(), "protection sends no break or transform");
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        assertTrue(selection.gizmoVisible(), "protection keeps the gizmo visible");
        assertTrue(selection.protects(this.blockA));
        assertFalse(selection.protects(this.blockB));
        assertFalse(selection.protects(null));
    }

    @Test
    void plainPressMidDragIsConsumedWithoutRestarting() {
        selectA();
        startCenterDrag();
        assertTrue(PlacementSelection.attackCore(false, false, this.blockA, null, EYE, EYE, DIR),
                "held repeats belong to the running drag");
        assertTrue(PlacementSelection.view().dragging());
        assertEquals(PlacementGizmo.Handle.CENTER, PlacementSelection.view().highlight());
    }

    @Test
    void entryChordTransfersToSameStateTwinInsteadOfToggling() {
        selectA();
        BlockPlacement twin = new BlockPlacement(new PlacementPos(160, 32, 32), this.blockA.state());
        assertTrue(pressAttack(true, false, twin, null, EYE, EYE, DIR));
        assertSame(twin, PlacementSelection.view().selected(),
                "a same-state twin is a different record: transfer, not a hide toggle");
        assertTrue(PlacementSelection.view().gizmoVisible());
    }

    @Test
    void reachLossCancelsTheSelectionAndTheDrag() {
        selectA();
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, this.blockA, false, 1.0, 0L);
        assertNull(PlacementSelection.view().selected(), "eye distance 2.5 exceeds reach 1.0");

        selectA();
        startCenterDrag();
        PlacementSelection.tickCore(true, false, false, false, EYE, EYE, DIR, this.blockA, false, 1.0, 1000L);
        assertNull(PlacementSelection.view().selected(), "losing reach mid-drag drops the selection");
        assertFalse(PlacementSelection.view().dragging());
        assertTrue(this.sent.isEmpty(), "the cancelled drag commits nothing");
    }

    @Test
    void rejectedTransformRebasesThePredictionAndAbortsTheDrag() {
        selectA();
        sendInitialRingWheelStep();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        assertEquals(1, this.sent.size(), "the drag adds no intermediate packet");

        // In-flight ticks without a rejection keep the prediction and the drag alive.
        this.dragTick(0.9, 1010L);
        assertTrue(PlacementSelection.view().dragging());
        assertEquals(new PlacementPos(56, 32, 32), PlacementSelection.view().preview().center());
        assertEquals(1, this.sent.size(), "an in-flight wheel request does not enable drag packets");

        PlacementSelection.onTransformRejected(this.blockA);
        Set<SectionPos> rebuild = PlacementSelection.tickCore(true, false, false, false,
                eyeX(0.9), eyeX(0.9), DIR, this.blockA, false, REACH, 1020L);
        assertEquals(Set.of(), rebuild, "the rollback still owns the dynamic prediction");
        assertFalse(PlacementSelection.view().dragging(), "the rejected drag dies with its prediction");
        assertEquals(0.9, PlacementSelection.view(1020L).center().x, 1.0E-9);
        assertEquals(0.7, PlacementSelection.view(1045L).center().x, 1.0E-9,
                "the rejection returns to the stored pose over 50 ms");
        assertNotNull(PlacementSelection.view(1069L).preview());
        assertTrue(PlacementSelection.view().gizmoVisible(), "the selection itself survives the rejection");

        rebuild = PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, this.blockA, false, REACH, 1070L);
        assertEquals(Set.of(this.blockA.center().sectionPos()), rebuild);
        assertEquals(WORLD_A, PlacementSelection.view(1070L).center());
        assertNull(PlacementSelection.view(1070L).preview());
        assertEquals(1, this.sent.size(), "no owed flush after a rejection");
    }

    @Test
    void attackUsesTheMainCameraLayoutInsteadOfThePlayerEyeQuadrant() {
        selectA();
        Vec3 scaleTip = WORLD_A.add(0, 0, -PlacementGizmo.SCALE_TIP_OFFSET * PlacementSelection.view().scale());
        Vec3 eye = new Vec3(2, 0.5, 3);
        Vec3 dir = scaleTip.subtract(eye).normalize();

        assertTrue(pressAttack(false, false, this.blockA, null, EYE, eye, dir));
        assertEquals(PlacementGizmo.Handle.SCALE_Z, PlacementSelection.view().highlight(),
                "the negative-Z tip drawn by the main camera is the one the ray hits");
    }

    @Test
    void dragLayoutStaysFixedAcrossCameraMovementUntilRelease() {
        selectA();
        startCenterDrag();
        PlacementGizmo.ViewLayout start = PlacementSelection.view().layout(EYE);
        assertEquals(-1, start.quadrant().z());
        assertEquals(1.0, start.targetMinusCamera().z, 1.0E-9);
        Vec3 oppositeCamera = new Vec3(2, 2, 3);

        PlacementSelection.tickCore(true, false, false, false, oppositeCamera, EYE, DIR,
                this.blockA, false, REACH, 1000L);
        assertEquals(start, PlacementSelection.view().layout(oppositeCamera),
                "crossing every quadrant and the ring shading plane does not re-layout a drag");

        PlacementSelection.tickCore(false, false, false, false, oppositeCamera, EYE, DIR,
                this.blockA, false, REACH, 1010L);
        assertFalse(PlacementSelection.view().dragging());
        PlacementGizmo.ViewLayout released =
                PlacementSelection.view().layout(oppositeCamera);
        assertEquals(PlacementGizmo.viewLayout(oppositeCamera, WORLD_A), released);
        assertEquals(1, released.quadrant().z());
        assertTrue(released.targetMinusCamera().z < 0, "the ring shading follows the released camera");
    }

    @Test
    void rejectedDragClearsTheFrozenLayout() {
        selectA();
        sendInitialRingWheelStep();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        PlacementSelection.onTransformRejected(this.blockA);
        Vec3 oppositeCamera = new Vec3(2, 2, 3);

        PlacementSelection.tickCore(true, false, false, false, oppositeCamera, eyeX(0.9), DIR,
                this.blockA, false, REACH, 1020L);
        assertFalse(PlacementSelection.view().dragging());
        assertEquals(PlacementGizmo.viewLayout(oppositeCamera, WORLD_A),
                PlacementSelection.view().layout(oppositeCamera),
                "a cancelled drag cannot leave its camera snapshot behind");
    }

    @Test
    void resetClearsTheFrozenLayout() {
        selectA();
        startCenterDrag();
        Vec3 oppositeCamera = new Vec3(2, 2, 3);

        PlacementSelection.reset();
        assertEquals(PlacementGizmo.viewLayout(oppositeCamera, Vec3.ZERO),
                PlacementSelection.view().layout(oppositeCamera));
    }

    @Test
    void releasingEntryKeyMidClickKeepsTheChordCaptured() {
        selectA();
        PlacementSelection.tickCore(true, false, false, false, ringEye(10), ringEye(10), DIR,
                this.blockA, false, REACH, 1000L);

        assertTrue(PlacementSelection.attackCore(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR));
        assertFalse(PlacementSelection.view().dragging(),
                "releasing Alt must not reinterpret the same held click as a new ring drag");
        assertTrue(PlacementSelection.view().gizmoVisible());

        PlacementSelection.tickCore(false, false, false, false, ringEye(10), ringEye(10), DIR,
                this.blockA, false, REACH, 1010L);
        assertTrue(pressAttack(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR));
        assertEquals(PlacementGizmo.Handle.RING_Z, PlacementSelection.view().highlight(),
                "the next physical press owns a normal drag");
    }

    @Test
    void rejectionForAnotherOriginalKeepsTheRunningDrag() {
        selectA();
        sendInitialRingWheelStep();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        this.dragTick(0.9, 1010L);
        assertEquals(1, this.sent.size(), "an in-flight wheel request does not enable drag packets");

        PlacementSelection.onTransformRejected(this.blockB);
        PlacementSelection.tickCore(true, false, false, false, eyeX(0.9), eyeX(0.9), DIR,
                this.blockA, false, REACH, 1020L);

        assertTrue(PlacementSelection.view().dragging());
        assertEquals(new PlacementPos(56, 32, 32), PlacementSelection.view().preview().center());
        assertEquals(1, this.sent.size(), "an unrelated rejection does not release the owed step");
    }

    @Test
    void rejectedDragCapturesAttackUntilPhysicalRelease() {
        selectA();
        sendInitialRingWheelStep();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        PlacementSelection.onTransformRejected(this.blockA);
        PlacementSelection.tickCore(true, false, false, false, eyeX(0.9), eyeX(0.9), DIR,
                this.blockA, false, REACH, 1020L);
        assertFalse(PlacementSelection.view().dragging());

        assertTrue(PlacementSelection.attackCore(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR));
        assertFalse(PlacementSelection.view().dragging(),
                "a held button abandoned by a rejection must not capture another handle");
        PlacementSelection.tickCore(true, false, false, false, ringEye(20), ringEye(20), DIR,
                this.blockA, false, REACH, 1030L);
        assertFalse(PlacementSelection.view().dragging(), "held repeats stay captured after the abort");

        PlacementSelection.tickCore(false, false, false, false, ringEye(20), ringEye(20), DIR,
                this.blockA, false, REACH, 1040L);
        assertTrue(pressAttack(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR));
        assertEquals(PlacementGizmo.Handle.RING_Z, PlacementSelection.view().highlight(),
                "the next physical press may choose a handle normally");
    }

    @Test
    void physicalPressBeforeTickAndHitAdaptationStartsANewChordEdge() {
        selectA();
        PlacementSelection.onMouseButton(
                org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR,
                this.blockA, false, REACH, 1000L);

        // Real order: MouseButton.Pre(PRESS) -> GameRenderer.pick/updateTarget adapts the
        // selected placement's hitResult to MISS -> ClientTickEvent.Post polls keyAttack down
        // -> startAttack consumes the queued click. The tick must not turn this fresh physical
        // press into a held repeat before attackCore sees it.
        PlacementSelection.onMouseButton(
                org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT, org.lwjgl.glfw.GLFW.GLFW_PRESS);
        assertFalse(PlacementSelection.view().ownsPress(),
                "updateTarget queries capture before startAttack and must not consume the pending edge");
        PlacementSelection.tickCore(true, false, false, false, EYE, EYE, DIR,
                this.blockA, false, REACH, 1010L);

        assertTrue(PlacementSelection.attackCore(true, false, this.blockA, null, EYE, EYE, DIR),
                "startAttack consumes the second physical Alt+left press");
        assertFalse(PlacementSelection.view().gizmoVisible(), "the second press toggles the gizmo off");
        assertTrue(PlacementSelection.attackCore(true, false, this.blockA, null, EYE, EYE, DIR),
                "same-tick continueAttack reuses the captured press");
        assertFalse(PlacementSelection.view().gizmoVisible(), "the second dispatch cannot toggle the gizmo again");
        assertTrue(PlacementSelection.attackCore(false, false, this.blockA, null, EYE, EYE, DIR),
                "the rest of that physical press remains captured after Alt release");
        assertFalse(PlacementSelection.view().gizmoVisible(), "a held repeat cannot toggle the gizmo again");

        assertTrue(pressAttack(true, false, this.blockA, null, EYE, EYE, DIR),
                "a real release followed by a new press owns a fresh edge");
        assertTrue(PlacementSelection.view().gizmoVisible(), "only the new physical press toggles the gizmo back on");
    }

    @Test
    void physicalReleaseClearsCaptureWithoutWaitingForTick() {
        selectA();
        PlacementSelection.tickCore(true, false, false, false, ringEye(10), ringEye(10), DIR,
                this.blockA, false, REACH, 1000L);
        assertTrue(PlacementSelection.view().ownsPress());

        PlacementSelection.onMouseButton(
                org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
        assertFalse(PlacementSelection.view().ownsPress());
        assertTrue(pressAttack(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR));
        assertEquals(PlacementGizmo.Handle.RING_Z, PlacementSelection.view().highlight(),
                "the next physical press is fresh even before another client tick");
    }

    @Test
    void hiddenChordPressStaysCapturedAfterAltRelease() {
        selectA();
        assertTrue(pressAttack(true, false, this.blockA, null, EYE, EYE, DIR));
        assertFalse(PlacementSelection.view().gizmoVisible());
        PlacementSelection.tickCore(true, false, false, false, ringEye(10), ringEye(10), DIR,
                this.blockA, false, REACH, 1000L);

        assertTrue(PlacementSelection.attackCore(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR));
        assertTrue(PlacementSelection.view().ownsPress(),
                "hiding does not release the physical press back to vanilla breaking");
        assertFalse(PlacementSelection.view().dragging());
        PlacementSelection.onMouseButton(
                org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
        assertFalse(pressAttack(false, false, this.blockA, null, ringEye(10), ringEye(10), DIR),
                "a hidden gizmo leaves the next press untouched");
    }

    @Test
    void hiddenGizmoNeverInterceptsAndEntryChordMidDragIsConsumed() {
        selectA();
        startCenterDrag();
        assertTrue(PlacementSelection.attackCore(true, false, this.blockA, null, EYE, EYE, DIR),
                "the chord consumes its click mid-drag without toggling");
        assertTrue(PlacementSelection.view().dragging());
        assertTrue(PlacementSelection.view().gizmoVisible());
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, this.blockA, false, REACH, 10L);
        assertTrue(pressAttack(true, false, this.blockA, null, EYE, EYE, DIR));
        assertFalse(PlacementSelection.view().gizmoVisible());
        assertFalse(pressAttack(false, false, this.blockA, null, EYE, EYE, DIR),
                "a hidden gizmo leaves the mouse untouched");
    }

    @Test
    void screenOpenHidesButKeepsTheSelection() {
        selectA();
        PlacementSelection.tickCore(false, false, false, true, EYE, EYE, DIR, this.blockA, false, REACH, 0L);
        assertFalse(PlacementSelection.view().gizmoVisible());
        assertSame(this.blockA, PlacementSelection.view().selected());
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, this.blockA, false, REACH, 1L);
        assertTrue(PlacementSelection.view().gizmoVisible(), "closing the screen restores the gizmo");
    }

    @Test
    void lostRecordAbortsTheSelection() {
        selectA();
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, null, false, REACH, 0L);
        assertNull(PlacementSelection.view().selected());
    }

    @Test
    void hoverFollowsTheRayWhileIdle() {
        selectA();
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, this.blockA, false, REACH, 0L);
        assertEquals(PlacementGizmo.Handle.CENTER, PlacementSelection.view().highlight());
        PlacementSelection.tickCore(false, false, false, false, new Vec3(5, 5, -2), new Vec3(5, 5, -2), DIR, this.blockA, false, REACH, 1L);
        assertNull(PlacementSelection.view().highlight());
    }

    @Test
    void dragPreviewCenterStaysContinuousAndIndependentFromQuantizedCommit() {
        selectA();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        assertEquals(0.83, PlacementSelection.view().center().x, 1.0E-9,
                "the object and gizmo share the unsnapped visual center without sneak");
        assertEquals(0.5, PlacementSelection.view().center().y, 1.0E-9);
        assertEquals(0.5, PlacementSelection.view().center().z, 1.0E-9);
        assertEquals(new PlacementPos(52, 32, 32), PlacementSelection.view().preview().center(),
                "the record anchor remains quantized for identity, culling and lighting");
        assertTrue(this.sent.isEmpty(), "moving the drag sends no intermediate packet");

        Vec3 visual = PlacementSelection.view().center();
        PlacementSelection.tickCore(true, true, false, false, eyeX(0.83), eyeX(0.83), DIR, this.blockA, false, REACH, 1100L);
        assertEquals(visual, PlacementSelection.view().center(),
                "sneak no longer switches the object or gizmo to a different position");
        assertTrue(this.sent.isEmpty(), "the quantized center did not change");

        PlacementSelection.tickCore(false, false, false, false, eyeX(0.83), eyeX(0.83), DIR,
                this.blockA, false, REACH, 1110L);
        assertEquals(1, this.sent.size(), "release sends the final quantized pose once");
        PlacementTransformPayload payload = this.sent.get(0);
        assertSame(this.blockA, payload.original());
        assertEquals(new PlacementPos(52, 32, 32), payload.center(),
                "the independent commit remains on the 1/64 grid");
    }

    @Test
    void predictionAndSuppressionSurviveReleaseUntilTheAuthoritativeHandoff() {
        selectA();
        assertNull(PlacementSelection.view().suppressed());
        assertNull(PlacementSelection.view().preview());
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        assertSame(this.blockA, PlacementSelection.view().suppressed());
        Placement preview = PlacementSelection.view().preview();
        assertEquals(new PlacementPos(52, 32, 32), preview.center());
        assertEquals(this.blockA.state(), ((BlockPlacement) preview).state());

        PlacementSelection.tickCore(false, false, false, false, eyeX(0.83), eyeX(0.83), DIR,
                this.blockA, false, REACH, 1010L);
        assertSame(this.blockA, PlacementSelection.view().suppressed());
        assertNotNull(PlacementSelection.view(1060L).preview(),
                "a late echo keeps the predicted model after its animation completes");

        BlockPlacement echoed = new BlockPlacement(new PlacementPos(52, 32, 32), this.blockA.state());
        Set<SectionPos> rebuild = PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, echoed, false, REACH, 1070L);
        assertEquals(Set.of(this.blockA.center().sectionPos()), rebuild);
        assertNull(PlacementSelection.view().suppressed());
        assertNull(PlacementSelection.view(1070L).preview());
    }

    @Test
    void gizmoScaleStaysAtTheMaximumExtentThroughoutRotation() {
        selectA();
        float unrotated = PlacementSelection.view().scale();
        assertEquals(1.25F * (float) (Math.sqrt(3.0) * 0.5), unrotated, 1.0E-6F,
                "a unit cube's maximum rotated AABB half-extent is its half diagonal");

        BlockPlacement rotated = new BlockPlacement(CENTER_A, this.blockA.state(),
                new PlacementTransform(new PlacementRotation(17.0F, 31.0F, 43.0F), 1.0F));
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR,
                rotated, false, REACH, 1000L);
        assertEquals(unrotated, PlacementSelection.view().scale(), 0.0F,
                "rotation must not resize hit testing or drawing");
    }

    @Test
    void releaseAfterEarlierRequestEchoRestoresOnlyAfterAnimationAndFinalEcho() {
        selectA();
        sendInitialRingWheelStep();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        assertEquals(1, this.sent.size(), "the moved pose is not sent mid-drag");
        Placement echoed = echoedInitialRingStep();
        PlacementSelection.tickCore(true, false, false, false, eyeX(0.9), eyeX(0.9), DIR,
                echoed, false, REACH, 1040L);
        assertEquals(1, this.sent.size(), "the earlier wheel echo sends no drag pose");

        Set<SectionPos> rebuild = PlacementSelection.tickCore(false, false, false, false,
                eyeX(0.9), eyeX(0.9), DIR, echoed, false, REACH, 1050L);
        assertEquals(Set.of(), rebuild, "release starts the visual transition");
        assertEquals(2, this.sent.size(), "release sends only the final dragged pose");
        assertSame(echoed, this.sent.get(1).original());
        assertEquals(new PlacementPos(56, 32, 32), this.sent.get(1).center());

        Placement finalEcho = new BlockPlacement(new PlacementPos(56, 32, 32), this.blockA.state(),
                new PlacementTransform(new PlacementRotation(0.0F, 0.0F, 7.5F), 1.0F));
        assertEquals(Set.of(), PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, finalEcho, false, REACH, 1060L));
        rebuild = PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, finalEcho, false, REACH, 1100L);
        assertEquals(Set.of(this.blockA.center().sectionPos()), rebuild);
        assertNull(PlacementSelection.view(1100L).preview());
    }

    @Test
    void crossSectionDragRestoresEveryVisitedBakeAtFinalHandoff() {
        selectA();
        startCenterDrag();
        this.dragTick(16.83, 1000L);
        this.dragTick(32.83, 1070L);
        assertTrue(this.sent.isEmpty(), "crossing sections does not emit intermediate transforms");

        Set<SectionPos> rebuild = PlacementSelection.tickCore(false, false, false, false,
                eyeX(32.83), eyeX(32.83), DIR, this.blockA, false, REACH, 1110L);
        assertEquals(Set.of(), rebuild);
        assertEquals(1, this.sent.size());
        assertSame(this.blockA, this.sent.get(0).original());
        assertEquals(new PlacementPos(2100, 32, 32), this.sent.get(0).center(),
                "one request carries the final cross-section position");

        BlockPlacement echoed = new BlockPlacement(new PlacementPos(2100, 32, 32), this.blockA.state());
        assertEquals(Set.of(), PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, echoed, false, REACH, 1120L));
        rebuild = PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, echoed, false, REACH, 1160L);
        assertEquals(Set.of(this.blockA.center().sectionPos(), echoed.center().sectionPos()), rebuild);
        assertNull(PlacementSelection.view(1160L).preview());
    }

    @Test
    void continuousDragSendsNothingUntilOneFinalReleaseCommit() {
        selectA();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        this.dragTick(0.9, 1030L);
        this.dragTick(1.1, 1070L);
        assertTrue(this.sent.isEmpty(), "time and additional quantized steps never send mid-drag");
        assertEquals(new PlacementPos(72, 32, 32), PlacementSelection.view().preview().center(),
                "the latest quantized step remains staged locally");

        PlacementSelection.tickCore(false, false, false, false, eyeX(1.1), eyeX(1.1), DIR,
                this.blockA, false, REACH, 1080L);
        assertEquals(1, this.sent.size(), "release sends one request regardless of drag duration");
        assertSame(this.blockA, this.sent.get(0).original());
        assertEquals(new PlacementPos(72, 32, 32), this.sent.get(0).center());

        PlacementSelection.tickCore(false, false, false, false, eyeX(1.1), eyeX(1.1), DIR,
                this.blockA, false, REACH, 1090L);
        assertEquals(1, this.sent.size(), "an idle tick cannot duplicate the release commit");
    }

    @Test
    void sneakMoveDragCommitsFineGridAndWinsOverSprint() {
        selectA();
        startCenterDrag();
        PlacementSelection.tickCore(true, true, true, false, eyeX(1.1), eyeX(1.1), DIR,
                this.blockA, false, REACH, 1000L);
        assertTrue(this.sent.isEmpty());
        assertEquals(1.1, PlacementSelection.view().center().x, 1.0E-9,
                "sneak and sprint do not change the continuous visual position");
        assertEquals(new PlacementPos(70, 32, 32), PlacementSelection.view().preview().center());

        PlacementSelection.tickCore(false, true, true, false, eyeX(1.1), eyeX(1.1), DIR,
                this.blockA, false, REACH, 1010L);
        assertEquals(1, this.sent.size());
        assertEquals(new PlacementPos(70, 32, 32), this.sent.get(0).center(),
                "release uses the current 1/64 sneak grid rather than the sprint grid");
    }

    @Test
    void moveDragKeepsTheLastLegalPoseOutOfReachAndRecovers() {
        selectA();
        Aim initial = startAxisXDrag();
        double reach = 4.0;
        this.fixedEyeDragTick(initial, 0.83, false, reach, 1000L);
        Vec3 lastLegal = PlacementSelection.view().center();
        assertEquals(0.83, lastLegal.x, 1.0E-9);
        assertEquals(new PlacementPos(52, 32, 32), PlacementSelection.view().preview().center());

        this.fixedEyeDragTick(initial, 3.0, false, reach, 1010L);
        assertEquals(lastLegal, PlacementSelection.view().center(),
                "an out-of-reach ray cannot replace the continuous or quantized pose");
        assertEquals(new PlacementPos(52, 32, 32), PlacementSelection.view().preview().center());

        this.fixedEyeDragTick(initial, 0.9, false, reach, 1020L);
        assertEquals(0.9, PlacementSelection.view().center().x, 1.0E-9,
                "returning in bounds resumes from the same drag anchor");
        assertEquals(new PlacementPos(56, 32, 32), PlacementSelection.view().preview().center());
        assertTrue(this.sent.isEmpty(), "drag rejection and recovery never send mid-drag packets");
    }

    @Test
    void moveDragRejectsAContinuousCandidateWhoseQuantizedCenterIsInsideReach() {
        selectA();
        Aim initial = startAxisXDrag();
        Vec3 free = new Vec3(0.52, 0.5, 0.5);
        Vec3 quantized = new Vec3(0.5, 0.5, 0.5);
        double reach = (initial.eye().distanceTo(free) + initial.eye().distanceTo(quantized)) * 0.5;

        this.fixedEyeDragTick(initial, free.x, false, reach, 1000L);

        assertEquals(WORLD_A, PlacementSelection.view().center(),
                "rounding back inside reach cannot admit an out-of-reach continuous candidate");
        assertEquals(CENTER_A, PlacementSelection.view().preview().center());
    }

    @Test
    void moveDragRejectsAQuantizedCenterOutsideReach() {
        selectA();
        Aim initial = startAxisXDrag();
        Vec3 free = new Vec3(0.51, 0.5, 0.5);
        Vec3 quantized = new Vec3(0.5, 0.5, 0.5);
        double reach = (initial.eye().distanceTo(free) + initial.eye().distanceTo(quantized)) * 0.5;

        this.fixedEyeDragTick(initial, free.x, false, reach, 1000L);

        assertEquals(WORLD_A, PlacementSelection.view().center(),
                "an in-reach continuous candidate cannot stage an out-of-reach commit cell");
        assertEquals(CENTER_A, PlacementSelection.view().preview().center());
    }

    @Test
    void releaseInterpolatesToTheCommittedGridAndEchoDoesNotRestartIt() {
        selectA();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        PlacementSelection.tickCore(false, false, false, false, eyeX(0.83), eyeX(0.83), DIR,
                this.blockA, false, REACH, 1010L);
        assertFalse(PlacementSelection.view().dragging());
        assertEquals(1, this.sent.size(), "the final pose was already in flight");
        assertEquals(0.83, PlacementSelection.view(1010L).center().x, 1.0E-9);
        assertEquals(0.82125, PlacementSelection.view(1035L).center().x, 1.0E-9);

        BlockPlacement echoed = new BlockPlacement(new PlacementPos(52, 32, 32), this.blockA.state());
        assertEquals(Set.of(), PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, echoed, false, REACH, 1020L));
        assertEquals(1, this.sent.size());
        assertEquals(0.8125, PlacementSelection.view(1060L).center().x, 1.0E-9,
                "the original release timestamp survives the same-value echo");
        assertNotNull(PlacementSelection.view(1060L).preview());

        assertEquals(Set.of(echoed.center().sectionPos()), PlacementSelection.tickCore(
                false, false, false, false, EYE, EYE, DIR, echoed, false, REACH, 1060L));
        assertNull(PlacementSelection.view(1060L).preview());
    }

    @Test
    void secondDragBeforeEchoStartsAtThePredictedCenter() {
        selectA();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        PlacementSelection.tickCore(false, false, false, false, eyeX(0.83), eyeX(0.83), DIR,
                this.blockA, false, REACH, 1010L);
        assertEquals(new Vec3(0.8125, 0.5, 0.5), PlacementSelection.view().center());

        assertTrue(pressAttack(false, false, this.blockA, null, eyeX(0.8125), eyeX(0.8125), DIR));
        assertEquals(PlacementGizmo.Handle.CENTER, PlacementSelection.view().highlight());
        PlacementSelection.tickCore(true, false, false, false, eyeX(0.8125), eyeX(0.8125), DIR,
                this.blockA, false, REACH, 1020L);
        assertEquals(new Vec3(0.8125, 0.5, 0.5), PlacementSelection.view().center(),
                "a motionless second press must not roll the in-flight prediction back to the mirror");
        assertEquals(1, this.sent.size());

        BlockPlacement echoed = new BlockPlacement(new PlacementPos(52, 32, 32), this.blockA.state());
        PlacementSelection.tickCore(true, false, false, false, eyeX(0.8125), eyeX(0.8125), DIR,
                echoed, false, REACH, 1100L);
        PlacementSelection.tickCore(false, false, false, false, eyeX(0.8125), eyeX(0.8125), DIR,
                echoed, false, REACH, 1120L);
        assertEquals(1, this.sent.size(), "a motionless re-press has no inverse transform to commit");
        assertEquals(new Vec3(0.8125, 0.5, 0.5), PlacementSelection.view().center());
    }

    @Test
    void releaseDefersFinalStepUntilEarlierEchoFreesTheWire() {
        selectA();
        sendInitialRingWheelStep();
        startCenterDrag();
        this.dragTick(0.83, 1000L);
        this.dragTick(0.9, 1030L);
        assertEquals(1, this.sent.size(), "the earlier wheel request remains the only packet");
        PlacementSelection.tickCore(false, false, false, false, eyeX(0.9), eyeX(0.9), DIR,
                this.blockA, false, REACH, 1040L);
        assertFalse(PlacementSelection.view().dragging());
        assertEquals(1, this.sent.size(), "release cannot reuse the in-flight wheel original");

        Placement echoed = echoedInitialRingStep();
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR,
                echoed, false, REACH, 1050L);
        assertEquals(2, this.sent.size(), "the one owed final pose flushes after the echo");
        assertSame(echoed, this.sent.get(1).original());
        assertEquals(new PlacementPos(56, 32, 32), this.sent.get(1).center());
        assertRotationEquals(new PlacementRotation(0.0F, 0.0F, 7.5F),
                this.sent.get(1).transform().rotation());
    }

    @Test
    void foreignWriteRebasesAndAbortsTheDrag() {
        selectA();
        startCenterDrag();
        BlockPlacement foreign = new BlockPlacement(new PlacementPos(96, 32, 32), this.blockA.state());
        Set<SectionPos> rebuild = PlacementSelection.tickCore(true, false, false, false,
                EYE, EYE, DIR, foreign, false, REACH, 1000L);
        assertEquals(Set.of(foreign.center().sectionPos()), rebuild,
                "a same-section foreign-write abort must restore its suppressed bake once");
        assertFalse(PlacementSelection.view().dragging(), "a foreign write ends the drag");
        assertEquals(new Vec3(1.5, 0.5, 0.5), PlacementSelection.view().center());
        assertTrue(this.sent.isEmpty(), "the aborted drag commits nothing");
    }

    @Test
    void releaseWithoutMovementSendsNothing() {
        selectA();
        startCenterDrag();
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, this.blockA, false, REACH, 1000L);
        assertFalse(PlacementSelection.view().dragging());
        assertTrue(this.sent.isEmpty());
    }

    @Test
    void sprintMoveDragCommitsWholeBlocks() {
        selectA();
        startCenterDrag();
        PlacementSelection.tickCore(true, false, true, false, eyeX(0.83), eyeX(0.83), DIR,
                this.blockA, false, REACH, 1000L);
        assertTrue(this.sent.isEmpty());
        assertEquals(new PlacementPos(64, 64, 64), PlacementSelection.view().preview().center());

        PlacementSelection.tickCore(false, false, true, false, eyeX(0.83), eyeX(0.83), DIR,
                this.blockA, false, REACH, 1010L);
        assertEquals(1, this.sent.size());
        assertEquals(new PlacementPos(64, 64, 64), this.sent.get(0).center(),
                "every component rounds to the whole-block grid; the 0.5 ties round up");
    }

    @Test
    void ringDragPreviewStaysContinuousAndIndependentFromQuantizedCommit() {
        selectA();
        startRingDrag();
        this.ringTick(30, false, false, 1000L);
        assertTrue(this.sent.isEmpty(), "rotating the ring sends no intermediate packet");
        assertEquals(20.0F, PlacementSelection.view().preview().transform().rotation().z(), 1.0E-3F,
                "the visual rotation stays continuous without sneak");

        this.ringTick(30, true, false, 1100L);
        assertEquals(20.0F, PlacementSelection.view().preview().transform().rotation().z(), 1.0E-3F,
                "sneak does not select a different visual rotation");
        assertTrue(this.sent.isEmpty(), "changing gesture grids stays local");

        PlacementSelection.tickCore(false, false, false, false, ringEye(30), ringEye(30), DIR,
                this.blockA, false, REACH, 1110L);
        assertEquals(1, this.sent.size(), "release sends the final quantized rotation once");
        PlacementTransformPayload payload = this.sent.get(0);
        assertSame(this.blockA, payload.original());
        assertEquals(CENTER_A, payload.center());
        assertEquals(22.5F, payload.transform().rotation().z(), 1.0E-3F,
                "release re-grids the finer staged value to the current normal 7.5 degree grid");
        assertEquals(0.0F, payload.transform().rotation().x(), 1.0E-3F);
        assertEquals(0.0F, payload.transform().rotation().y(), 1.0E-3F);
    }

    @Test
    void sprintRingDragCommitsQuarterTurns() {
        selectA();
        startRingDrag();
        this.ringTick(60, false, true, 1000L);
        assertTrue(this.sent.isEmpty());
        PlacementSelection.tickCore(false, false, true, false, ringEye(60), ringEye(60), DIR,
                this.blockA, false, REACH, 1010L);
        assertEquals(1, this.sent.size());
        assertEquals(90.0F, this.sent.get(0).transform().rotation().z(), 1.0E-3F,
                "the 50 degree drag snaps to a quarter turn while sprinting");
    }

    @Test
    void ringReleaseKeepsThePredictionAndTheEchoAdoptsTheAnsweredRotation() {
        selectA();
        startRingDrag();
        this.ringTick(30, false, false, 1000L);
        PlacementSelection.tickCore(false, false, false, false, ringEye(30), ringEye(30), DIR, this.blockA, false, REACH, 1010L);
        assertFalse(PlacementSelection.view().dragging());
        assertEquals(1, this.sent.size(), "the final pose was already in flight");
        assertEquals(22.5F, this.sent.get(0).transform().rotation().z(), 1.0E-3F,
                "the continuous 20 degree drag commits on the normal 7.5 degree grid");
        assertEquals(WORLD_A, PlacementSelection.view().center(),
                "the prediction lives until the echo answers");

        BlockPlacement echoed = new BlockPlacement(CENTER_A, this.blockA.state(),
                new PlacementTransform(new PlacementRotation(0.0F, 0.0F, 22.5F), 1.0F));
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, echoed, false, REACH, 1020L);
        assertSame(echoed, PlacementSelection.view().selected());
        assertEquals(1, this.sent.size());
        assertEquals(WORLD_A, PlacementSelection.view().center());

        // The adopted 22.5° rotation seeds the next drag: another continuous 20° snaps 42.5°
        // to 45°, proving the echo's pose — not the stale identity — became the drag start.
        // The rotated shape has larger bounds, so the press uses its own ring band.
        double radius = PlacementGizmo.RING_RADIUS * PlacementSelection.view().scale();
        Vec3 ringPress = new Vec3(0.5 + radius * Math.cos(Math.toRadians(10)),
                0.5 + radius * Math.sin(Math.toRadians(10)), -2);
        assertTrue(pressAttack(false, false, echoed, null, ringPress, ringPress, DIR));
        assertEquals(PlacementGizmo.Handle.RING_Z, PlacementSelection.view().highlight());
        PlacementSelection.tickCore(true, false, false, false, ringEye(30), ringEye(30), DIR,
                echoed, false, REACH, 1100L);
        assertEquals(1, this.sent.size(), "the second drag stages its pose without sending");
        PlacementSelection.tickCore(false, false, false, false, ringEye(30), ringEye(30), DIR,
                echoed, false, REACH, 1110L);
        assertEquals(2, this.sent.size());
        assertSame(echoed, this.sent.get(1).original());
        assertEquals(45.0F, this.sent.get(1).transform().rotation().z(), 1.0E-3F);
    }

    @Test
    void ringDragSendsOnlyLastQuantizedRotationOnRelease() {
        selectA();
        startRingDrag();
        this.ringTick(30, false, false, 1000L);
        this.ringTick(45, false, false, 1030L);
        this.ringTick(60, false, false, 1070L);
        assertTrue(this.sent.isEmpty(), "multiple quantized rotation steps stay local");
        assertEquals(50.0F, PlacementSelection.view().preview().transform().rotation().z(), 1.0E-3F,
                "the continuous visual rotation still reaches the latest angle");

        PlacementSelection.tickCore(false, false, false, false, ringEye(60), ringEye(60), DIR,
                this.blockA, false, REACH, 1080L);
        assertEquals(1, this.sent.size(), "only the last quantized rotation is committed");
        assertSame(this.blockA, this.sent.get(0).original());
        assertEquals(52.5F, this.sent.get(0).transform().rotation().z(), 1.0E-3F,
                "the continuous 50 degree drag commits on the normal 7.5 degree grid");
    }

    @Test
    void scaleDragCommitsOnlyFinalQuarterStepAndClampsToTheBlockRange() {
        selectA();
        startScaleDrag(this.blockA);
        this.scaleTick(this.blockA, 2, false, 1000L);
        assertTrue(this.sent.isEmpty(), "scaling sends no intermediate packet");
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        assertEquals(CENTER_A, selection.preview().center());
        assertEquals(0.6F, selection.preview().transform().scale(), 1.0E-6F,
                "the visual scale stays continuous without sneak");
        assertEquals(1.25F * (float) (Math.sqrt(3.0) * 0.5) * 0.6F,
                selection.scale(), 1.0E-6F,
                "the gizmo consumes the same continuous visual scale");

        this.scaleTick(this.blockA, 2, true, 1100L);
        assertEquals(0.6F, PlacementSelection.view().preview().transform().scale(), 1.0E-6F,
                "sneak does not select a different visual scale");
        this.scaleTick(this.blockA, 20, true, 1200L);
        assertEquals(1.5F, PlacementSelection.view().preview().transform().scale(), 0.0F,
                "the block range caps the free preview");
        this.scaleTick(this.blockA, 0.6, true, 1300L);
        assertEquals(0.25F, PlacementSelection.view().preview().transform().scale(), 0.0F,
                "the block range floors the free preview");
        assertTrue(this.sent.isEmpty(), "range clamps and later steps remain local");

        this.scaleTick(this.blockA, 2, false, 1400L);
        PlacementSelection.tickCore(false, false, false, false, new Vec3(0.5, 0.5, 2),
                new Vec3(0.5, 0.5, 2), SCALE_DIR, this.blockA, false, REACH, 1410L);
        assertEquals(1, this.sent.size(), "release commits only the final scale");
        assertSame(this.blockA, this.sent.get(0).original());
        assertEquals(CENTER_A, this.sent.get(0).center());
        assertEquals(0.5F, this.sent.get(0).transform().scale(), 0.0F,
                "the final 0.6 distance ratio snaps to the 0.25 grid");
    }

    @Test
    void sneakScaleDragCommitsFineGridAndWinsOverSprint() {
        selectA();
        startScaleDrag(this.blockA);
        Vec3 eye = new Vec3(0.5, 0.5, 2);
        PlacementSelection.tickCore(true, true, true, false, eye, eye, SCALE_DIR,
                this.blockA, false, REACH, 1000L);
        assertTrue(this.sent.isEmpty());
        assertEquals(1.25F * (float) (Math.sqrt(3.0) * 0.5) * 0.6F,
                PlacementSelection.view().scale(), 1.0E-6F,
                "the gizmo consumes the continuous scale with sneak and sprint held");
        assertEquals(0.6F, PlacementSelection.view().preview().transform().scale(), 1.0E-6F);

        PlacementSelection.tickCore(false, true, true, false, eye, eye, SCALE_DIR,
                this.blockA, false, REACH, 1010L);
        assertEquals(1, this.sent.size());
        assertEquals(0.6F, this.sent.get(0).transform().scale(), 1.0E-6F,
                "release uses the current 0.05 sneak grid rather than the sprint grid");
    }

    @Test
    void hoverWheelMovesEveryAxisAndPlaneOneFixedWorldStep() {
        assertWheelMoveSteps(false, false, 4);
    }

    @Test
    void hoverWheelSneakMovesEveryAxisAndPlaneByOneFixedPointUnit() {
        assertWheelMoveSteps(true, false, 1);
    }

    private void assertWheelMoveSteps(boolean sneakHeld, boolean sprintHeld, int stepUnits) {
        List<MoveCase> cases = List.of(
                new MoveCase(PlacementGizmo.Handle.AXIS_X, 1, 0, 0),
                new MoveCase(PlacementGizmo.Handle.AXIS_Y, 0, 1, 0),
                new MoveCase(PlacementGizmo.Handle.AXIS_Z, 0, 0, 1),
                new MoveCase(PlacementGizmo.Handle.PLANE_XY, 0, 0, 1),
                new MoveCase(PlacementGizmo.Handle.PLANE_YZ, 1, 0, 0),
                new MoveCase(PlacementGizmo.Handle.PLANE_ZX, 0, 1, 0));
        for (MoveCase test : cases) {
            for (int direction : new int[] {1, -1}) {
                resetWheelCase();
                selectA();
                Aim aim = aim(test.handle());
                assertTrue(wheel(aim, direction * 8.0, sneakHeld, sprintHeld, 1000L),
                        "delta magnitude must not multiply the step");
                assertEquals(1, this.sent.size());
                PlacementTransformPayload payload = this.sent.get(0);
                assertEquals(new PlacementPos(
                                CENTER_A.x() + direction * test.x() * stepUnits,
                                CENTER_A.y() + direction * test.y() * stepUnits,
                                CENTER_A.z() + direction * test.z() * stepUnits),
                        payload.center());
                assertEquals(PlacementTransform.IDENTITY, payload.transform());
                assertFalse(PlacementSelection.view().dragging(), "a wheel step never starts a drag");
            }
        }
    }

    @Test
    void hoverWheelRejectsAnOutOfReachMoveWithoutChangingOrQueueingThePose() {
        selectA();
        Aim aim = aim(PlacementGizmo.Handle.AXIS_X);
        Vec3 rejected = WORLD_A.add(-4.0 / PlacementPos.UNITS_PER_BLOCK, 0.0, 0.0);
        double reach = (aim.eye().distanceTo(WORLD_A) + aim.eye().distanceTo(rejected)) * 0.5;

        assertTrue(wheel(aim, -1.0, false, reach, 1000L),
                "a supported handle still consumes the wheel to protect the hotbar");
        assertTrue(this.sent.isEmpty());
        assertEquals(WORLD_A, PlacementSelection.view().center());

        assertTrue(wheel(aim, 1.0, false, reach, 1010L));
        assertEquals(1, this.sent.size(), "the same range still admits an in-bound step");
        assertEquals(new PlacementPos(36, 32, 32), this.sent.get(0).center());
    }

    @Test
    void hoverWheelRehitsAndNegativeAxisKeepsPositiveWorldDirection() {
        selectA();
        PlacementSelection.tickCore(
                false, false, false, false, EYE, EYE, DIR, this.blockA, false, REACH, 0L);
        assertEquals(PlacementGizmo.Handle.CENTER, PlacementSelection.view().highlight());

        Aim negativeAxis = aim(PlacementGizmo.Handle.AXIS_X, WORLD_A, -1.0);
        assertTrue(wheel(negativeAxis, 1.0, 1000L));
        assertEquals(new PlacementPos(36, 32, 32), this.sent.get(0).center(),
                "the negative-side rod still steps toward fixed world +X");
    }

    @Test
    void hoverWheelRotatesEveryRingByNormalWorldSteps() {
        assertWheelRotationSteps(false, false, PlacementRotation.NORMAL_STEP_DEGREES);
    }

    @Test
    void hoverWheelSneakRotatesByOneDegreeAndWinsOverSprint() {
        assertWheelRotationSteps(true, false, PlacementRotation.STEP_DEGREES);
        assertWheelRotationSteps(true, true, PlacementRotation.STEP_DEGREES);
    }

    private void assertWheelRotationSteps(boolean sneakHeld, boolean sprintHeld, float stepDegrees) {
        for (PlacementGizmo.Handle handle : List.of(
                PlacementGizmo.Handle.RING_X,
                PlacementGizmo.Handle.RING_Y,
                PlacementGizmo.Handle.RING_Z)) {
            for (int direction : new int[] {1, -1}) {
                resetWheelCase();
                selectA();
                assertTrue(wheel(aim(handle), direction * 4.0, sneakHeld, sprintHeld, 1000L));
                assertEquals(1, this.sent.size());
                PlacementTransformPayload payload = this.sent.get(0);
                float angle = direction > 0 ? stepDegrees : 360.0F - stepDegrees;
                assertRotationEquals(new PlacementRotation(
                                handle == PlacementGizmo.Handle.RING_X ? angle : 0.0F,
                                handle == PlacementGizmo.Handle.RING_Y ? angle : 0.0F,
                                handle == PlacementGizmo.Handle.RING_Z ? angle : 0.0F),
                        payload.transform().rotation());
                assertEquals(CENTER_A, payload.center());
                assertEquals(1.0F, payload.transform().scale(), 0.0F);
            }
        }
    }

    @Test
    void hoverWheelRingRotationUsesWorldNotPlacementLocalAxes() {
        BlockPlacement rotated = new BlockPlacement(CENTER_A, this.blockA.state(),
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.0F));
        assertTrue(pressAttack(true, false, rotated, null, EYE, EYE, DIR));

        assertTrue(wheel(aim(PlacementGizmo.Handle.RING_X), 1.0, 1000L));
        Quaternionf expected = new Quaternionf()
                .rotationX((float) Math.toRadians(PlacementRotation.NORMAL_STEP_DEGREES))
                .mul(rotated.transform().toQuaternion());
        Quaternionf actual = this.sent.get(0).transform().rotation().toQuaternion();
        assertEquals(1.0F, Math.abs(expected.dot(actual)), 1.0E-4F,
                "the +7.5 degree delta is left-multiplied about world X");
    }

    @Test
    void hoverWheelRotationAddsToOffGestureGridValuesWithoutRegriddingFirst() {
        BlockPlacement rotated = new BlockPlacement(CENTER_A, this.blockA.state(),
                new PlacementTransform(new PlacementRotation(0.0F, 0.0F, 1.0F), 1.0F));
        assertTrue(pressAttack(true, false, rotated, null, EYE, EYE, DIR));

        assertTrue(wheel(aim(PlacementGizmo.Handle.RING_Z), 1.0, 1000L));

        assertRotationEquals(new PlacementRotation(0.0F, 0.0F, 8.5F),
                this.sent.get(0).transform().rotation());
    }

    @Test
    void hoverWheelSprintMovesWholeBlocksOnEveryAxisAndPlane() {
        assertWheelMoveSteps(false, true, PlacementPos.UNITS_PER_BLOCK);
    }

    @Test
    void hoverWheelSprintRotatesEveryRingByQuarterTurns() {
        assertWheelRotationSteps(false, true, 90.0F);
    }

    @Test
    void hoverWheelSprintKeepsTheQuarterScaleStep() {
        selectA();
        assertTrue(wheel(aim(PlacementGizmo.Handle.SCALE_Z), -1.0, true, 1000L));
        assertEquals(1, this.sent.size());
        assertEquals(1.0F - PlacementTransform.SCALE_STEP,
                this.sent.get(0).transform().scale(), 0.0F,
                "sprint does not enlarge the scale step");
    }

    @Test
    void hoverWheelScalesEveryTipByOneQuarterStep() {
        for (PlacementGizmo.Handle handle : List.of(
                PlacementGizmo.Handle.SCALE_X,
                PlacementGizmo.Handle.SCALE_Y,
                PlacementGizmo.Handle.SCALE_Z)) {
            for (int direction : new int[] {1, -1}) {
                resetWheelCase();
                float initial = direction > 0 ? 0.75F : 1.0F;
                BlockPlacement record = new BlockPlacement(CENTER_A, this.blockA.state(),
                        new PlacementTransform(PlacementRotation.IDENTITY, initial));
                assertTrue(pressAttack(true, false, record, null, EYE, EYE, DIR));
                assertTrue(wheel(aim(handle), direction * 3.0, 1000L));
                assertEquals(1, this.sent.size());
                assertEquals(initial + direction * PlacementTransform.SCALE_STEP,
                        this.sent.get(0).transform().scale(), 0.0F);
                assertEquals(CENTER_A, this.sent.get(0).center());
            }
        }
    }

    @Test
    void hoverWheelSneakScalesByFiveHundredthsAndWinsOverSprint() {
        for (boolean sprintHeld : new boolean[] {false, true}) {
            for (int direction : new int[] {1, -1}) {
                resetWheelCase();
                float initial = direction > 0 ? 0.75F : 1.0F;
                BlockPlacement record = new BlockPlacement(CENTER_A, this.blockA.state(),
                        new PlacementTransform(PlacementRotation.IDENTITY, initial));
                assertTrue(pressAttack(true, false, record, null, EYE, EYE, DIR));

                assertTrue(wheel(aim(PlacementGizmo.Handle.SCALE_Z), direction * 3.0,
                        true, sprintHeld, 1000L));

                assertEquals(1, this.sent.size());
                assertEquals(initial + direction * PlacementTransform.FINE_SCALE_STEP,
                        this.sent.get(0).transform().scale(), 0.0F);
            }
        }
    }

    @Test
    void hoverWheelNormalScaleAddsToOffGestureGridValuesWithoutRegriddingFirst() {
        BlockPlacement record = new BlockPlacement(CENTER_A, this.blockA.state(),
                new PlacementTransform(PlacementRotation.IDENTITY, 0.55F));
        assertTrue(pressAttack(true, false, record, null, EYE, EYE, DIR));

        assertTrue(wheel(aim(PlacementGizmo.Handle.SCALE_Z), 1.0, 1000L));

        assertEquals(0.8F, this.sent.get(0).transform().scale(), 0.0F);
    }

    @Test
    void hoverWheelConsumesItemScaleLimitsWithoutSending() {
        ItemPlacement maximum = new ItemPlacement(CENTER_A, new ItemStack(Items.APPLE),
                new PlacementTransform(PlacementRotation.IDENTITY, PlacementTransform.ITEM_MAX_SCALE));
        assertTrue(pressAttack(true, false, maximum, null, EYE, EYE, DIR));
        Aim scale = aim(PlacementGizmo.Handle.SCALE_Z);
        assertTrue(wheel(scale, 1.0, 1000L));
        assertTrue(this.sent.isEmpty());
        assertTrue(wheel(scale, -1.0, 1010L));
        assertEquals(1.75F, this.sent.get(0).transform().scale(), 0.0F);

        resetWheelCase();
        ItemPlacement minimum = new ItemPlacement(CENTER_A, new ItemStack(Items.APPLE),
                new PlacementTransform(PlacementRotation.IDENTITY, PlacementTransform.ITEM_MIN_SCALE));
        assertTrue(pressAttack(true, false, minimum, null, EYE, EYE, DIR));
        scale = aim(PlacementGizmo.Handle.SCALE_Z);
        assertTrue(wheel(scale, -1.0, true, false, 1000L));
        assertTrue(this.sent.isEmpty());
        assertTrue(wheel(scale, 1.0, true, false, 1010L));
        assertEquals(0.30F, this.sent.get(0).transform().scale(), 0.0F);
    }

    @Test
    void hoverWheelConsumesScaleLimitsWithoutSendingTheUnchangedPose() {
        BlockPlacement maximum = new BlockPlacement(CENTER_A, this.blockA.state(),
                new PlacementTransform(PlacementRotation.IDENTITY, PlacementTransform.BLOCK_MAX_SCALE));
        assertTrue(pressAttack(true, false, maximum, null, EYE, EYE, DIR));
        Aim scale = aim(PlacementGizmo.Handle.SCALE_Z);
        assertTrue(wheel(scale, 1.0, 1000L), "block maximum still consumes wheel up");
        assertTrue(this.sent.isEmpty());
        assertTrue(wheel(scale, -1.0, 1010L));
        assertEquals(PlacementTransform.BLOCK_MAX_SCALE - PlacementTransform.SCALE_STEP,
                this.sent.get(0).transform().scale(), 0.0F,
                "the rejected boundary step left the previous value intact");

        resetWheelCase();
        BlockPlacement minimum = new BlockPlacement(CENTER_A, this.blockA.state(),
                new PlacementTransform(PlacementRotation.IDENTITY, PlacementTransform.BLOCK_MIN_SCALE));
        assertTrue(pressAttack(true, false, minimum, null, EYE, EYE, DIR));
        scale = aim(PlacementGizmo.Handle.SCALE_Z);
        assertTrue(wheel(scale, -1.0, 1000L), "block minimum still consumes wheel down");
        assertTrue(this.sent.isEmpty());
        assertTrue(wheel(scale, 1.0, 1010L));
        assertEquals(PlacementTransform.BLOCK_MIN_SCALE + PlacementTransform.SCALE_STEP,
                this.sent.get(0).transform().scale(), 0.0F);
    }

    @Test
    void wheelPhysicalModifiersFollowTheExactSneakAndSprintBindings() {
        KeyMapping sneak = new KeyMapping("test.placefree.cross_sneak",
                InputConstants.Type.KEYSYM, InputConstants.KEY_LCONTROL, "test");
        KeyMapping sprint = new KeyMapping("test.placefree.cross_sprint",
                InputConstants.Type.KEYSYM, InputConstants.KEY_LSHIFT, "test");
        assertFalse(PlacementSelection.unrecognizedModifierDown(
                true, InputConstants.KEY_LCONTROL, sneak, sprint));
        assertFalse(PlacementSelection.unrecognizedModifierDown(
                true, InputConstants.KEY_LSHIFT, sneak, sprint));
        assertTrue(PlacementSelection.unrecognizedModifierDown(
                true, InputConstants.KEY_RSHIFT, sneak, sprint),
                "a binding on left shift does not make a physical right shift an adjustment key");

        KeyMapping unrelated = new KeyMapping("test.placefree.unrelated_modifier",
                InputConstants.Type.KEYSYM, InputConstants.KEY_X, "test");
        assertTrue(PlacementSelection.unrecognizedModifierDown(
                true, InputConstants.KEY_LCONTROL, unrelated, unrelated));
        assertFalse(PlacementSelection.unrecognizedModifierDown(
                false, InputConstants.KEY_LCONTROL, unrelated, unrelated));
    }

    @Test
    void hoverWheelLeavesModifiersCenterMissGuiDragAndHiddenStateUntouched() {
        selectA();
        Aim axis = aim(PlacementGizmo.Handle.AXIS_X);
        assertFalse(wheel(aim(PlacementGizmo.Handle.CENTER), 1.0, 1000L));
        assertFalse(wheel(new Aim(new Vec3(5, 5, -2), DIR), 1.0, 1000L));
        assertFalse(wheel(axis, 0.0, 1000L), "horizontal-only scrolling falls through");
        assertFalse(PlacementSelection.scrollCore(
                1.0, false, false, true, false, axis.eye(), axis.eye(), axis.dir(), REACH, 1000L));
        assertFalse(PlacementSelection.scrollCore(
                1.0, false, false, false, true, axis.eye(), axis.eye(), axis.dir(), REACH, 1000L));
        assertTrue(this.sent.isEmpty());

        startCenterDrag();
        assertFalse(wheel(axis, 1.0, 1010L), "an active left drag owns no wheel step");
        assertTrue(this.sent.isEmpty());

        resetWheelCase();
        selectA();
        assertTrue(pressAttack(true, false, this.blockA, null, EYE, EYE, DIR));
        assertFalse(PlacementSelection.view().gizmoVisible());
        assertFalse(wheel(axis, 1.0, 1000L));
        assertTrue(this.sent.isEmpty());
    }

    @Test
    void hoverWheelAccumulatesInFlightStepsAndFlushesAfterTheEcho() {
        selectA();
        assertTrue(wheel(aim(PlacementGizmo.Handle.AXIS_X), 1.0, 1000L));
        assertEquals(1, this.sent.size());
        assertEquals(new PlacementPos(36, 32, 32), this.sent.get(0).center());

        Aim second = aim(PlacementGizmo.Handle.AXIS_X, PlacementSelection.view().center());
        assertTrue(wheel(second, 12.0, 1010L));
        assertEquals(1, this.sent.size(), "the in-flight original cannot be reused");
        assertEquals(new Vec3(0.625, 0.5, 0.5), PlacementSelection.view().center());

        BlockPlacement echoed = new BlockPlacement(new PlacementPos(36, 32, 32), this.blockA.state());
        PlacementSelection.tickCore(
                false, false, false, false, second.eye(), second.eye(), second.dir(),
                echoed, false, REACH, 1020L);
        assertEquals(2, this.sent.size(), "the echo frees the owed second step");
        assertSame(echoed, this.sent.get(1).original());
        assertEquals(new PlacementPos(40, 32, 32), this.sent.get(1).center());
        assertFalse(PlacementSelection.view().dragging());
    }

    @Test
    void wheelUsesTimedInterpolationAndEarlyEchoWaitsForAnimation() {
        selectA();
        assertTrue(wheel(aim(PlacementGizmo.Handle.AXIS_X), 1.0, 1000L));
        assertEquals(WORLD_A, PlacementSelection.view(1000L).center());
        assertEquals(0.53125, PlacementSelection.view(1025L).center().x, 1.0E-9);

        BlockPlacement echoed = new BlockPlacement(new PlacementPos(36, 32, 32), this.blockA.state());
        assertEquals(Set.of(), PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, echoed, false, REACH, 1025L));
        assertEquals(0.5625, PlacementSelection.view(1050L).center().x, 1.0E-9,
                "the echo confirms the target without restarting the clock");
        assertNotNull(PlacementSelection.view(1050L).preview());

        assertEquals(Set.of(this.blockA.center().sectionPos()), PlacementSelection.tickCore(
                false, false, false, false, EYE, EYE, DIR, echoed, false, REACH, 1050L));
        assertNull(PlacementSelection.view(1050L).preview());
        assertEquals(Set.of(), PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, echoed, false, REACH, 1060L), "the bake restores exactly once");
    }

    @Test
    void completedWheelAnimationWaitsForLateEcho() {
        selectA();
        assertTrue(wheel(aim(PlacementGizmo.Handle.AXIS_X), 1.0, 1000L));
        assertEquals(Set.of(), PlacementSelection.tickCore(false, false, false, false,
                EYE, EYE, DIR, this.blockA, false, REACH, 1050L));
        assertEquals(0.5625, PlacementSelection.view(1050L).center().x, 1.0E-9);
        assertNotNull(PlacementSelection.view(1100L).preview(),
                "the stored bake stays suppressed while the request is unanswered");

        BlockPlacement echoed = new BlockPlacement(new PlacementPos(36, 32, 32), this.blockA.state());
        assertEquals(Set.of(this.blockA.center().sectionPos()), PlacementSelection.tickCore(
                false, false, false, false, EYE, EYE, DIR, echoed, false, REACH, 1100L));
        assertNull(PlacementSelection.view(1100L).preview());
    }

    @Test
    void rapidWheelRedirectsFromDisplayedPoseAndKeepsLatestCommitTarget() {
        selectA();
        assertTrue(wheel(aim(PlacementGizmo.Handle.AXIS_X), 1.0, 1000L));
        Aim second = aim(PlacementGizmo.Handle.AXIS_X, PlacementSelection.view(1025L).center());
        assertTrue(wheel(second, 1.0, 1025L));
        assertEquals(1, this.sent.size(), "the in-flight original cannot be reused");
        assertEquals(34.0 / 64.0, PlacementSelection.view(1025L).center().x, 1.0E-9);
        assertEquals(37.0 / 64.0, PlacementSelection.view(1050L).center().x, 1.0E-9);
        assertEquals(40.0 / 64.0, PlacementSelection.view(1075L).center().x, 1.0E-9);

        BlockPlacement firstEcho = new BlockPlacement(new PlacementPos(36, 32, 32), this.blockA.state());
        assertEquals(Set.of(), PlacementSelection.tickCore(false, false, false, false,
                second.eye(), second.eye(), second.dir(), firstEcho, false, REACH, 1075L));
        assertEquals(2, this.sent.size());
        assertEquals(new PlacementPos(40, 32, 32), this.sent.get(1).center());

        BlockPlacement secondEcho = new BlockPlacement(new PlacementPos(40, 32, 32), this.blockA.state());
        assertEquals(Set.of(this.blockA.center().sectionPos()), PlacementSelection.tickCore(
                false, false, false, false, second.eye(), second.eye(), second.dir(),
                secondEcho, false, REACH, 1100L));
        assertEquals(40.0 / 64.0, PlacementSelection.view(1100L).center().x, 1.0E-9);
        assertNull(PlacementSelection.view(1100L).preview());
    }

    @Test
    void emptyViewHasNeutralPoseAndNoDerivedState() {
        PlacementSelection.SelectionView empty = PlacementSelection.view(1010L);
        assertNull(empty.selected());
        assertFalse(empty.gizmoVisible());
        assertFalse(empty.dragging());
        assertFalse(empty.ownsPress());
        assertNull(empty.highlight());
        assertEquals(Vec3.ZERO, empty.center());
        assertEquals(1.0F, empty.scale());
        assertNull(empty.preview());
        assertNull(empty.suppressed());
        assertFalse(empty.protects(this.blockA));
        assertEquals(PlacementGizmo.viewLayout(EYE, Vec3.ZERO), empty.layout(EYE));
    }

    @Test
    void resetDropsTransitionAndPredictionState() {
        selectA();
        assertTrue(wheel(aim(PlacementGizmo.Handle.AXIS_X), 1.0, 1000L));
        assertNotNull(PlacementSelection.view(1010L).preview());

        PlacementSelection.reset();

        assertNull(PlacementSelection.view(1010L).preview());
        assertNull(PlacementSelection.view().suppressed());
        selectA();
        assertEquals(WORLD_A, PlacementSelection.view(1010L).center());
        assertNull(PlacementSelection.view(1010L).preview());
    }

    @Test
    void itemSelectionStaysStableAcrossAltTicksRegardlessOfOrientation() {
        for (PlacementTransform transform : List.of(
                PlacementTransform.ITEM_DEFAULT,
                new PlacementTransform(new PlacementRotation(90.0F, 0.0F, 0.0F), 0.5F))) {
            PlacementSelection.reset();
            ItemPlacement item = new ItemPlacement(CENTER_A, new ItemStack(Items.APPLE), transform);
            assertTrue(pressAttack(true, false, item, null, EYE, EYE, DIR));

            PlacementSelection.tickCore(true, false, false, false, EYE, EYE, DIR, item, false, REACH, 1000L);
            PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR, item, false, REACH, 1010L);

            assertSame(item, PlacementSelection.view().selected());
            assertTrue(PlacementSelection.view().gizmoVisible());
            assertEquals(transform, PlacementSelection.view().selected().transform());
        }
    }

    @Test
    void itemScaleDragUsesTheItemRange() {
        ItemPlacement item = new ItemPlacement(CENTER_A, new ItemStack(Items.APPLE), PlacementTransform.ITEM_DEFAULT);
        assertTrue(pressAttack(true, false, item, null, EYE, EYE, DIR));
        startScaleDrag(item);
        assertEquals(0.5F, PlacementSelection.view().preview().transform().scale(), 0.0F,
                "the item form starts at its default scale");

        this.scaleTick(item, 4.5, false, 1000L);
        assertTrue(this.sent.isEmpty());
        assertEquals(0.8F, PlacementSelection.view().preview().transform().scale(), 1.0E-6F);
        this.scaleTick(item, 20, true, 1100L);
        assertEquals(2.0F, PlacementSelection.view().preview().transform().scale(), 0.0F,
                "the item range caps the free preview at 2");
        this.scaleTick(item, 0.5, true, 1200L);
        assertEquals(0.25F, PlacementSelection.view().preview().transform().scale(), 0.0F,
                "the item range floors the free preview at 0.25");
        assertTrue(this.sent.isEmpty(), "item range changes send nothing before release");

        this.scaleTick(item, 4.5, false, 1300L);
        PlacementSelection.tickCore(false, false, false, false, new Vec3(0.5, 0.5, 4.5),
                new Vec3(0.5, 0.5, 4.5), SCALE_DIR, item, false, REACH, 1310L);
        assertEquals(1, this.sent.size());
        assertSame(item, this.sent.get(0).original());
        assertEquals(0.75F, this.sent.get(0).transform().scale(), 0.0F,
                "the final 0.5 x ratio 1.6 = 0.8 snaps to 0.75");
    }

    private static ItemGeometry legacyItemGeometry() {
        return new ItemGeometry(new Vec3(0.3, 0.3, 0.1), 1.0F / 16.0F);
    }

    private static ItemGeometry currentItemGeometry() {
        return new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
    }

    @Test
    void pureGeometryUpgradeDuringLocalItemDragKeepsDragPredictionAndCommitsFreshGeometry() {
        ItemPlacement item = new ItemPlacement(CENTER_A, new ItemStack(Items.APPLE, 2),
                PlacementTransform.ITEM_DEFAULT, legacyItemGeometry(), true);
        assertTrue(pressAttack(true, false, item, null, EYE, EYE, DIR));
        startScaleDrag(item);
        this.scaleTick(item, 4.5, false, 1000L);
        assertEquals(0.8F, PlacementSelection.view().preview().transform().scale(), 1.0E-6F);
        assertTrue(this.sent.isEmpty());

        ItemPlacement upgraded = new ItemPlacement(item.center(), item.stack(), item.transform(),
                currentItemGeometry(), item.rememberOutline());
        Vec3 eye = new Vec3(0.5, 0.5, 4.5);
        PlacementSelection.tickCore(true, false, false, false, eye, eye, SCALE_DIR,
                upgraded, false, REACH, 1010L);

        assertTrue(PlacementSelection.view().gizmoVisible(), "geometry upgrade keeps the gizmo");
        assertTrue(PlacementSelection.view().dragging(), "geometry upgrade must not kill the local drag");
        assertEquals(currentItemGeometry(),
                ((ItemPlacement) PlacementSelection.view().selected()).geometry());
        assertEquals(0.8F, PlacementSelection.view().preview().transform().scale(), 1.0E-6F,
                "predicted scale is not rebased to the pre-drag pose");
        assertTrue(this.sent.isEmpty(), "geometry upgrade alone sends no transform commit");

        PlacementSelection.tickCore(false, false, false, false, eye, eye, SCALE_DIR,
                upgraded, false, REACH, 1020L);
        assertEquals(1, this.sent.size(), "release still commits the dragged pose once");
        ItemPlacement wireOriginal = (ItemPlacement) this.sent.get(0).original();
        assertEquals(currentItemGeometry(), wireOriginal.geometry(),
                "wire original carries the latest confirmed geometry");
        assertEquals(0.75F, this.sent.get(0).transform().scale(), 0.0F);
    }

    @Test
    void pureGeometryUpgradeOnIdleItemSelectionDoesNotResetOrRebase() {
        ItemPlacement item = new ItemPlacement(CENTER_A, new ItemStack(Items.APPLE, 2),
                PlacementTransform.ITEM_DEFAULT, legacyItemGeometry(), false);
        assertTrue(pressAttack(true, false, item, null, EYE, EYE, DIR));
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR,
                item, false, REACH, 1000L);
        Vec3 centerBefore = PlacementSelection.view().center();

        ItemPlacement upgradedByOther = new ItemPlacement(item.center(), item.stack(), item.transform(),
                currentItemGeometry(), false);
        PlacementSelection.tickCore(false, false, false, false, EYE, EYE, DIR,
                upgradedByOther, false, REACH, 1010L);

        assertTrue(PlacementSelection.view().gizmoVisible());
        assertFalse(PlacementSelection.view().dragging());
        assertEquals(centerBefore, PlacementSelection.view().center());
        assertEquals(currentItemGeometry(),
                ((ItemPlacement) PlacementSelection.view().selected()).geometry());
        assertTrue(this.sent.isEmpty());
    }

    @Test
    void foreignItemPoseWriteWithNewGeometryStillAbortsDrag() {
        ItemPlacement item = new ItemPlacement(CENTER_A, new ItemStack(Items.APPLE),
                PlacementTransform.ITEM_DEFAULT, legacyItemGeometry(), false);
        assertTrue(pressAttack(true, false, item, null, EYE, EYE, DIR));
        startScaleDrag(item);
        this.scaleTick(item, 4.5, false, 1000L);

        ItemPlacement foreign = new ItemPlacement(
                new PlacementPos(CENTER_A.x() + 64, CENTER_A.y(), CENTER_A.z()), item.stack(),
                new PlacementTransform(new PlacementRotation(0.0F, 30.0F, 0.0F), 0.6F),
                currentItemGeometry(), false);
        PlacementSelection.tickCore(true, false, false, false, new Vec3(0.5, 0.5, 4.5),
                new Vec3(0.5, 0.5, 4.5), SCALE_DIR, foreign, false, REACH, 1010L);

        assertFalse(PlacementSelection.view().dragging(),
                "a foreign pose write must still abort the drag even when geometry also changes");
    }
}

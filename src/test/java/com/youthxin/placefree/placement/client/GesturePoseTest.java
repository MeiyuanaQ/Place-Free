package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.List;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The GesturePose revision/echo state machine (migrated from the retired edit-session
 * presentation suite): which revision keeps the running prediction, which adopts the server's
 * answer, and which aborts the gesture. The selection gizmo drives the same machine
 * ({@link PlacementSelection}): an unacknowledged send plus content identity recognises our own
 * write-back echo mid-gesture, the answered pose is adopted once the gesture is over, a foreign
 * focus rebases while a lost one aborts, and the explicit focus-switch flag
 * rebases even a same-content twin.
 */
class GesturePoseTest {
    private static final float EPSILON = 1.0E-5F;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void ownWriteBackEchoKeepsTheRunningDrag() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(0);
        PlacementPos dragged = new PlacementPos(20, 8, 4);
        Quaternionf free = new Quaternionf().rotationY((float) Math.toRadians(37.0));
        pose.center(dragged);
        pose.rotation().set(free);
        pose.scale(1.5F);
        pose.markStep();
        pose.sent();

        // The write-back of that very request: same stack, the server's snapped pose, new revision.
        ItemPlacement echo = stoneItem(new PlacementPos(16, 8, 0),
                new PlacementTransform(new PlacementRotation(0.0F, 30.0F, 0.0F), 1.5F));
        assertTrue(pose.sync(echo, 1L, false));

        assertEquals(0, pose.dragButton(), "our own echo must not kill the drag");
        assertEquals(dragged, pose.center(), "the running translation survives the echo");
        assertEquals(1.5F, pose.scale(), EPSILON);
        assertRotation(free, pose.rotation());
        assertTrue(pose.ownsFocus(), "framing must not glide the node back mid-drag");
    }

    @Test
    void answeredEchoAfterReleaseAdoptsTheServerPose() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(1);
        pose.rotation().set(new Quaternionf().rotationY((float) Math.toRadians(37.0)));
        pose.markStep();
        pose.endDrag();
        pose.sent();
        assertTrue(pose.ownsFocus(), "the commit owns the node until the server answers it");

        ItemPlacement echo = stoneItem(focus.center(),
                new PlacementTransform(new PlacementRotation(0.0F, 30.0F, 0.0F), 1.0F));
        assertTrue(pose.sync(echo, 1L, false));

        assertFalse(pose.ownsFocus(), "the answered pose goes back to framing, which settles it");
        assertEquals(-1, pose.dragButton());
        assertEquals(echo.center(), pose.center());
        assertEquals(echo.transform().scale(), pose.scale(), EPSILON);
        assertRotation(echo.transform().toQuaternion(), pose.rotation());
    }

    @Test
    void unsentYawStepSurvivesTheEchoOfThePreviousOne() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.rotation().set(yawStep(pose.rotation()));
        pose.markStep();
        pose.sent();
        // The second step lands inside the throttle window: owed, not yet sent.
        Quaternionf second = yawStep(pose.rotation());
        pose.rotation().set(second);
        pose.markStep();

        ItemPlacement echo = stoneItem(focus.center(),
                new PlacementTransform(new PlacementRotation(0.0F, 1.0F, 0.0F), 1.0F));
        assertTrue(pose.sync(echo, 1L, false));

        assertTrue(pose.dirty(), "the unsent step is still owed to the server");
        assertRotation(second, pose.rotation());
        assertTrue(pose.ownsFocus());

        pose.sent();
        ItemPlacement answered = stoneItem(focus.center(),
                new PlacementTransform(new PlacementRotation(0.0F, 2.0F, 0.0F), 1.0F));
        assertTrue(pose.sync(answered, 2L, false));
        assertFalse(pose.dirty());
        assertFalse(pose.ownsFocus());
        // Two yaw steps are on the server's 1° grid: its answer agrees with the prediction,
        // and adopting it must not drop back to the one step the first echo carried.
        assertRotation(second, pose.rotation());
    }

    @Test
    void foreignFocusSwitchRebasesAndAbortsTheDrag() {
        GesturePose pose = new GesturePose();
        assertTrue(pose.sync(stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY), 0L, false));
        pose.beginDrag(0);
        pose.center(new PlacementPos(20, 8, 4));
        pose.rotation().set(new Quaternionf().rotationY((float) Math.toRadians(37.0)));
        pose.scale(1.5F);
        pose.markStep();

        ItemPlacement other = new ItemPlacement(
                new PlacementPos(40, 8, 40), new ItemStack(Items.DIRT), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(other, 1L, false));

        assertEquals(-1, pose.dragButton(), "a foreign focus ends the drag it never started");
        assertFalse(pose.dirty());
        assertFalse(pose.ownsFocus());
        assertEquals(other.center(), pose.center());
        assertEquals(other.transform().scale(), pose.scale(), EPSILON);
        assertRotation(other.transform().toQuaternion(), pose.rotation());

        BlockPlacement block = new BlockPlacement(new PlacementPos(56, 8, 56), Blocks.STONE.defaultBlockState());
        assertTrue(pose.sync(block, 2L, false));
        assertEquals(block.center(), pose.center());
        assertFalse(pose.ownsFocus());
    }

    @Test
    void focusSwitchFlagRebasesEvenASameContentTwin() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(0);
        pose.center(new PlacementPos(20, 8, 4));
        pose.markStep();

        // A selection transfer to a twin: same stack, different cell. Content identity alone
        // would read it as our own write-back echo and keep the drag; the explicit flag must
        // force the rebase.
        ItemPlacement twin = stoneItem(new PlacementPos(40, 8, 40), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(twin, 1L, true));

        assertEquals(-1, pose.dragButton(), "a focus switch ends the drag it never started");
        assertFalse(pose.dirty());
        assertFalse(pose.ownsFocus());
        assertEquals(twin.center(), pose.center());
    }

    @Test
    void emptyFocusAbortsTheGesture() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(0);
        pose.markStep();

        assertFalse(pose.sync(null, 1L, false));
        assertEquals(-1, pose.dragButton());
        assertFalse(pose.dirty());
        assertFalse(pose.ownsFocus());

        assertTrue(pose.sync(focus, 2L, false), "a returning focus rebases after the abort");
        assertEquals(focus.center(), pose.center());
    }

    @Test
    void sameContentIgnoresGeometryButKeepsPoseStackAndMarker() {
        PlacementPos center = new PlacementPos(8, 8, 8);
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.5, 0.25, 0.125), 0.25F);
        ItemPlacement base = new ItemPlacement(
                center, new ItemStack(Items.STONE), PlacementTransform.IDENTITY, geometry, true);
        assertTrue(GesturePose.sameContent(base, new ItemPlacement(
                center, new ItemStack(Items.STONE), PlacementTransform.IDENTITY, null, true)),
                "a pure geometry replacement keeps content identity");
        assertTrue(GesturePose.sameContent(base, new ItemPlacement(
                center, new ItemStack(Items.STONE), PlacementTransform.IDENTITY,
                new ItemGeometry(new Vec3(0.4, 0.2, 0.1), 0.25F), true)));

        assertFalse(GesturePose.sameContent(base, new ItemPlacement(
                new PlacementPos(24, 16, 8), base.stack(), base.transform(), geometry, true)),
                "a different center is a different pose record");
        assertFalse(GesturePose.sameContent(base, new ItemPlacement(
                center, base.stack(), new PlacementTransform(new PlacementRotation(45.0F, 15.0F, 0.0F), 1.5F),
                geometry, true)), "a different transform is a different pose record");
        assertFalse(GesturePose.sameContent(base, new ItemPlacement(
                center, new ItemStack(Items.STONE, 2), base.transform(), geometry, true)));
        assertFalse(GesturePose.sameContent(base, new ItemPlacement(
                center, new ItemStack(Items.DIRT), base.transform(), geometry, true)));
        assertFalse(GesturePose.sameContent(base, new ItemPlacement(
                center, base.stack(), base.transform(), geometry, false)),
                "rememberOutline remains part of the compared fields");
        assertFalse(GesturePose.sameContent(
                base, new BlockPlacement(center, Blocks.STONE.defaultBlockState())));

        ItemPlacement posed = stoneItem(new PlacementPos(24, 16, 8),
                new PlacementTransform(new PlacementRotation(45.0F, 15.0F, 0.0F), 1.5F));
        assertTrue(GesturePose.sameIdentity(base, posed),
                "pose-agnostic item identity still recognises a moved echo of the same item");
        assertFalse(GesturePose.sameIdentity(base, new ItemPlacement(
                posed.center(), new ItemStack(Items.DIRT), posed.transform())));
    }

    @Test
    void pureGeometryUpgradeKeepsRunningDragPredictionAndFreshOrigin() {
        PlacementPos center = new PlacementPos(8, 8, 8);
        ItemGeometry legacy = new ItemGeometry(new Vec3(0.3, 0.3, 0.1), 1.0F / 16.0F);
        ItemGeometry current = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        ItemPlacement focus = new ItemPlacement(
                center, new ItemStack(Items.STONE, 2), PlacementTransform.IDENTITY, legacy, true);
        GesturePose pose = new GesturePose();
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(0);
        PlacementPos dragged = new PlacementPos(20, 8, 4);
        Quaternionf free = new Quaternionf().rotationY((float) Math.toRadians(37.0));
        pose.center(dragged);
        pose.rotation().set(free);
        pose.scale(1.5F);
        pose.markStep();

        ItemPlacement upgraded = new ItemPlacement(
                center, focus.stack(), focus.transform(), current, true);
        assertTrue(pose.sync(upgraded, 1L, false), "a pure geometry upgrade is not a focus loss");

        assertEquals(0, pose.dragButton(), "pure geometry upgrade must not end the held drag");
        assertEquals(dragged, pose.center(), "predicted center survives geometry replacement");
        assertEquals(1.5F, pose.scale(), EPSILON);
        assertRotation(free, pose.rotation());
        assertTrue(pose.dirty(), "unsent steps remain owed");
        assertTrue(pose.ownsFocus(), "the gesture still owns the focus");
        assertFalse(pose.awaitingEcho(), "no transform send was acknowledged by a geometry update");
        assertEquals(current, ((ItemPlacement) pose.origin()).geometry(),
                "the wire original adopts the upgraded geometry");
    }

    @Test
    void pureGeometryUpgradeWhileAwaitingEchoDoesNotAcknowledgeTransform() {
        PlacementPos center = new PlacementPos(8, 8, 8);
        ItemGeometry legacy = new ItemGeometry(new Vec3(0.3, 0.3, 0.1), 1.0F / 16.0F);
        ItemGeometry current = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        ItemPlacement focus = new ItemPlacement(
                center, new ItemStack(Items.STONE), PlacementTransform.IDENTITY, legacy, false);
        GesturePose pose = new GesturePose();
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(0);
        PlacementPos predictedCenter = new PlacementPos(24, 8, 8);
        pose.center(predictedCenter);
        pose.scale(1.5F);
        pose.markStep();
        pose.sent();

        ItemPlacement geometryOnly = new ItemPlacement(
                center, focus.stack(), focus.transform(), current, false);
        assertTrue(pose.sync(geometryOnly, 1L, false));

        assertTrue(pose.awaitingEcho(), "a geometry-only record does not answer our transform send");
        assertEquals(predictedCenter, pose.center());
        assertEquals(1.5F, pose.scale(), EPSILON);
        assertEquals(0, pose.dragButton());

        ItemPlacement echo = new ItemPlacement(
                new PlacementPos(24, 8, 0), focus.stack(),
                new PlacementTransform(new PlacementRotation(0.0F, 0.0F, 0.0F), 1.5F), current, false);
        assertTrue(pose.sync(echo, 2L, false));
        assertFalse(pose.awaitingEcho(), "the later transform echo now answers the request");
        assertEquals(0, pose.dragButton(), "the real echo still keeps the running drag");
        assertEquals(current, ((ItemPlacement) pose.origin()).geometry());
    }

    @Test
    void pureGeometryUpgradeAfterReleaseKeepsInFlightCommit() {
        ItemGeometry legacy = new ItemGeometry(new Vec3(0.3, 0.3, 0.1), 1.0F / 16.0F);
        ItemGeometry current = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        ItemPlacement focus = new ItemPlacement(
                new PlacementPos(8, 8, 8), new ItemStack(Items.STONE), PlacementTransform.IDENTITY, legacy, true);
        GesturePose pose = new GesturePose();
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(1);
        pose.rotation().set(new Quaternionf().rotationY((float) Math.toRadians(45.0)));
        pose.markStep();
        pose.endDrag();
        pose.sent();

        ItemPlacement geometryOnly = new ItemPlacement(
                focus.center(), focus.stack(), focus.transform(), current, true);
        assertTrue(pose.sync(geometryOnly, 1L, false));
        assertTrue(pose.ownsFocus(), "the unacknowledged release commit still owns the node");
        assertTrue(pose.awaitingEcho());

        ItemPlacement answered = new ItemPlacement(
                focus.center(), focus.stack(),
                new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F), current, true);
        assertTrue(pose.sync(answered, 2L, false));
        assertFalse(pose.ownsFocus(), "the answered final pose settles back to framing");
        assertRotation(answered.transform().toQuaternion(), pose.rotation());
    }

    @Test
    void geometryChangeDoesNotMaskForeignPoseOrFocusSwitch() {
        ItemGeometry legacy = new ItemGeometry(new Vec3(0.3, 0.3, 0.1), 1.0F / 16.0F);
        ItemGeometry current = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        ItemPlacement focus = new ItemPlacement(
                new PlacementPos(8, 8, 8), new ItemStack(Items.STONE), PlacementTransform.IDENTITY, legacy, false);
        GesturePose pose = new GesturePose();
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(0);
        pose.center(new PlacementPos(20, 8, 4));
        pose.markStep();

        ItemPlacement foreignPose = new ItemPlacement(
                new PlacementPos(32, 16, 32), focus.stack(),
                new PlacementTransform(new PlacementRotation(0.0F, 60.0F, 0.0F), 1.0F), current, false);
        assertTrue(pose.sync(foreignPose, 1L, false));
        assertEquals(-1, pose.dragButton(), "a foreign pose write with new geometry still aborts the drag");
        assertEquals(foreignPose.center(), pose.center());

        pose.beginDrag(0);
        pose.center(new PlacementPos(48, 16, 48));
        pose.markStep();
        ItemPlacement geometryOnly = new ItemPlacement(
                focus.center(), focus.stack(), focus.transform(), current, false);
        assertTrue(pose.sync(geometryOnly, 2L, true), "focusSwitch flag rebases unconditionally");
        assertEquals(focus.center(), pose.center(), "focusSwitch rebases pose even for same-pose geometry update");
        assertEquals(-1, pose.dragButton());
    }

    @Test
    void unackedSendDefersFurtherSendsUntilEcho() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.markStep();
        pose.sent();
        assertTrue(pose.awaitingEcho(), "the request is in flight");

        // A second step lands while the first is unacknowledged: owed, but the behavior must not
        // send it yet — its wire original would lag the server's advanced focus and be rejected.
        pose.markStep();
        assertTrue(pose.dirty());
        assertTrue(pose.awaitingEcho());

        ItemPlacement echo = stoneItem(focus.center(),
                new PlacementTransform(new PlacementRotation(0.0F, 15.0F, 0.0F), 1.0F));
        assertTrue(pose.sync(echo, 1L, false));
        assertFalse(pose.awaitingEcho(), "the echo answers the in-flight request");
        assertTrue(pose.dirty(), "the deferred step is still owed");
        assertTrue(pose.ownsFocus());

        pose.sent();
        assertFalse(pose.dirty());
        assertTrue(pose.awaitingEcho());
    }

    @Test
    void endWhileUnackedFlushesFinalPoseOnEcho() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(1);
        pose.markStep();
        pose.sent();
        // More rotation, then release while the request is still in flight: END must not send a
        // stale original; the final pose stays owed and the echo's arrival releases it.
        pose.rotation().set(new Quaternionf().rotationY((float) Math.toRadians(45.0)));
        pose.markStep();
        pose.endDrag();
        assertEquals(-1, pose.dragButton());
        assertTrue(pose.dirty(), "the final pose is still owed");
        assertTrue(pose.awaitingEcho());
        assertTrue(pose.gesturing(), "the owed pose keeps the gesture alive past release");

        ItemPlacement echo = stoneItem(focus.center(),
                new PlacementTransform(new PlacementRotation(0.0F, 15.0F, 0.0F), 1.0F));
        assertTrue(pose.sync(echo, 1L, false));
        assertFalse(pose.awaitingEcho());
        assertTrue(pose.dirty(), "the tick flushes the final pose now the original is current");
        assertTrue(pose.ownsFocus());

        pose.sent();
        ItemPlacement answered = stoneItem(focus.center(),
                new PlacementTransform(new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F));
        assertTrue(pose.sync(answered, 2L, false));
        assertFalse(pose.dirty());
        assertFalse(pose.ownsFocus(), "the answered final pose goes back to framing");
        assertRotation(answered.transform().toQuaternion(), pose.rotation());
    }

    @Test
    void poseAxisWriteKeepsTheOtherAxes() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 16, 24),
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 1.0F));
        assertTrue(pose.sync(focus, 0L, false));

        // One center axis in 1/16-block units, the other axes kept.
        pose.center(new PlacementPos(40, pose.center().y(), pose.center().z()));
        assertEquals(new PlacementPos(40, 16, 24), pose.center(), "the other axes keep their units");
        pose.center(new PlacementPos(pose.center().x(), pose.center().y(), -8));
        assertEquals(new PlacementPos(40, 16, -8), pose.center());

        // One Euler axis written through the quaternion round-trip, the other axes kept.
        PlacementRotation euler = PlacementRotation.fromQuaternion(pose.rotation());
        pose.rotation().set(new PlacementRotation(euler.x(), 60.0F, euler.z()).toQuaternion());
        euler = PlacementRotation.fromQuaternion(pose.rotation());
        assertEquals(15.0F, euler.x(), 0.01F);
        assertEquals(60.0F, euler.y(), 0.01F);
        assertEquals(45.0F, euler.z(), 0.01F);

        pose.scale(1.75F);
        assertEquals(1.75F, pose.scale(), EPSILON);
        assertEquals(40, pose.center().x());
        assertEquals(60.0F, PlacementRotation.fromQuaternion(pose.rotation()).y(), 0.01F);
        assertEquals(1.75F, pose.scale(), EPSILON);
    }

    @Test
    void worldDragKeepsPredictionThroughOwnEchoAndRebaseCancels() {
        GesturePose pose = new GesturePose();
        ItemPlacement focus = stoneItem(new PlacementPos(8, 8, 8), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(focus, 0L, false));
        pose.beginDrag(0);
        assertTrue(pose.gesturing(), "a held drag is a gesture even before its first step");
        assertTrue(pose.ownsFocus());
        pose.scale(1.5F);
        pose.markStep();
        pose.sent();
        assertFalse(pose.dirty());

        // The echo of a drag step arrives mid-drag: the prediction and the drag live.
        ItemPlacement echo = stoneItem(focus.center(),
                new PlacementTransform(PlacementRotation.IDENTITY, 1.0F));
        assertTrue(pose.sync(echo, 1L, false));
        assertEquals(0, pose.dragButton(), "our own echo must not kill the held drag");
        assertEquals(1.5F, pose.scale(), EPSILON);
        assertTrue(pose.ownsFocus());
        pose.endDrag();
        assertEquals(-1, pose.dragButton());

        // A foreign focus rebases and cancels a held drag; a close resets it too.
        pose.beginDrag(0);
        ItemPlacement other = stoneItem(new PlacementPos(40, 8, 40), PlacementTransform.IDENTITY);
        assertTrue(pose.sync(other, 2L, false));
        assertEquals(-1, pose.dragButton(), "a foreign focus ends the drag it never started");
        assertFalse(pose.ownsFocus());
        assertEquals(other.center(), pose.center());
        pose.beginDrag(0);
        pose.reset();
        assertEquals(-1, pose.dragButton());
        assertFalse(pose.gesturing());
    }

    private static ItemPlacement stoneItem(PlacementPos center, PlacementTransform transform) {
        return new ItemPlacement(center, new ItemStack(Items.STONE), transform);
    }

    /** One 1° yaw step on the server's grid, pre-multiplied in world space. */
    private static Quaternionf yawStep(Quaternionfc rotation) {
        float angle = (float) Math.toRadians(PlacementRotation.STEP_DEGREES);
        return new Quaternionf().rotationY(angle).mul(rotation).normalize();
    }

    private static void assertRotation(Quaternionfc expected, Quaternionfc actual) {
        for (Vector3f axis : List.of(new Vector3f(1.0F, 0.0F, 0.0F), new Vector3f(0.0F, 1.0F, 0.0F),
                new Vector3f(0.0F, 0.0F, 1.0F))) {
            assertVector(expected.transform(new Vector3f(axis)), actual.transform(new Vector3f(axis)));
        }
    }

    private static void assertVector(Vector3fc expected, Vector3fc actual) {
        assertEquals(expected.x(), actual.x(), EPSILON);
        assertEquals(expected.y(), actual.y(), EPSILON);
        assertEquals(expected.z(), actual.z(), EPSILON);
    }
}

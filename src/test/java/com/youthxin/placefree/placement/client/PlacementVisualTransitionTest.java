package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PlacementVisualTransitionTest {
    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void samplesZeroHalfFullAndOvertimeByAbsoluteMilliseconds() {
        PlacementVisualTransition transition = new PlacementVisualTransition();
        transition.reset(pose(0.0, 0.0F, 1.0F));
        transition.retarget(pose(2.0, 90.0F, 3.0F), 1000L);

        assertPose(pose(0.0, 0.0F, 1.0F), transition.sample(1000L));
        assertPose(pose(1.0, 45.0F, 2.0F), transition.sample(1025L));
        assertPose(pose(2.0, 90.0F, 3.0F), transition.sample(1050L));
        assertPose(pose(2.0, 90.0F, 3.0F), transition.sample(1100L));
        assertFalse(transition.complete(1049L));
        assertTrue(transition.complete(1050L));
    }

    @Test
    void frameSequenceDoesNotChangeThePoseAtTheSameTime() {
        PlacementVisualTransition.Pose start = pose(0.0, 10.0F, 0.5F);
        PlacementVisualTransition.Pose target = pose(3.0, 80.0F, 1.5F);
        PlacementVisualTransition sampledFrames = new PlacementVisualTransition();
        PlacementVisualTransition directFrame = new PlacementVisualTransition();
        sampledFrames.reset(start);
        directFrame.reset(start);
        sampledFrames.retarget(target, 500L);
        directFrame.retarget(target, 500L);

        sampledFrames.sample(503L);
        sampledFrames.sample(517L);
        sampledFrames.sample(521L);

        assertPose(directFrame.sample(525L), sampledFrames.sample(525L));
    }

    @Test
    void retargetStartsAtTheDisplayedPoseWithoutQueueingTheOldTarget() {
        PlacementVisualTransition transition = new PlacementVisualTransition();
        transition.reset(pose(0.0, 0.0F, 1.0F));
        transition.retarget(pose(2.0, 0.0F, 1.0F), 0L);
        assertPose(pose(1.0, 0.0F, 1.0F), transition.sample(25L));

        transition.retarget(pose(-2.0, 0.0F, 1.0F), 25L);

        assertPose(pose(1.0, 0.0F, 1.0F), transition.sample(25L));
        assertPose(pose(-0.5, 0.0F, 1.0F), transition.sample(50L));
        assertPose(pose(-2.0, 0.0F, 1.0F), transition.sample(75L));
    }

    @Test
    void identicalTargetDoesNotRestartAnActiveTransition() {
        PlacementVisualTransition transition = new PlacementVisualTransition();
        transition.reset(pose(0.0, 0.0F, 1.0F));
        PlacementVisualTransition.Pose target = pose(2.0, 20.0F, 2.0F);
        transition.retarget(target, 0L);
        transition.sample(25L);

        transition.retarget(target, 40L);

        assertPose(target, transition.sample(50L));
    }

    @Test
    void rotationUsesTheNormalizedShortestQuaternionPath() {
        PlacementVisualTransition transition = new PlacementVisualTransition();
        transition.reset(pose(0.0, 1.0F, 1.0F));
        transition.retarget(pose(0.0, 359.0F, 1.0F), 0L);

        assertPose(pose(0.0, 0.0F, 1.0F), transition.sample(25L));
        assertPose(pose(0.0, 359.0F, 1.0F), transition.sample(50L));
    }

    private static PlacementVisualTransition.Pose pose(double x, float degrees, float scale) {
        return new PlacementVisualTransition.Pose(
                new Vec3(x, 0.0, 0.0),
                new Quaternionf().rotationZ((float) Math.toRadians(degrees)),
                scale);
    }

    private static void assertPose(
            PlacementVisualTransition.Pose expected, PlacementVisualTransition.Pose actual) {
        assertEquals(expected.center().x, actual.center().x, 1.0E-6);
        assertEquals(expected.center().y, actual.center().y, 1.0E-6);
        assertEquals(expected.center().z, actual.center().z, 1.0E-6);
        assertEquals(expected.scale(), actual.scale(), 1.0E-6F);
        PlacementRotation expectedRotation = PlacementRotation.fromQuaternion(expected.rotation());
        PlacementRotation actualRotation = PlacementRotation.fromQuaternion(actual.rotation());
        assertEquals(expectedRotation.x(), actualRotation.x(), 1.0E-3F);
        assertEquals(expectedRotation.y(), actualRotation.y(), 1.0E-3F);
        assertEquals(expectedRotation.z(), actualRotation.z(), 1.0E-3F);
    }
}

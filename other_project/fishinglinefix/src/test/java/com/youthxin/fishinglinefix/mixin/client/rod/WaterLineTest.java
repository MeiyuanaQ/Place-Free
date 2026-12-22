package com.youthxin.fishinglinefix.mixin.client.rod;

import com.youthxin.fishinglinefix.client.rod.WaterLine;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.pockyl.handson_fishing.look.LineStyle;
import com.pockyl.handson_fishing.look.Ramp;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaterLineTest {
    private static final Vec3 ORIGIN = new Vec3(10.0D, 64.0D, -6.0D);
    private static final float DELTA = 1.0E-4F;

    @Test
    void splitsTwoEntriesAndExitsIntoFiveAlternatingSegments() {
        Vector3f[] points = points(16.0F, -16.0F, 16.0F, -16.0F, 16.0F);
        float[] widths = {1.0F, 0.9F, 0.8F, 0.7F, 0.6F};

        List<WaterLine.Segment> segments = WaterLine.split(ORIGIN, points, widths, (x, y, z) -> 64.0D);

        assertEquals(5, segments.size());
        assertFalse(segments.get(0).underWater());
        assertTrue(segments.get(1).underWater());
        assertFalse(segments.get(2).underWater());
        assertTrue(segments.get(3).underWater());
        assertFalse(segments.get(4).underWater());
        for (int i = 1; i < segments.size(); i++) {
            List<WaterLine.Segment> pair = segments.subList(i - 1, i + 1);
            Vector3f[] left = pair.get(0).points();
            Vector3f[] right = pair.get(1).points();
            assertVector(left[left.length - 1], right[0]);
            float[] leftWidths = pair.get(0).widths();
            assertEquals(leftWidths[leftWidths.length - 1], pair.get(1).widths()[0], DELTA);
        }
    }

    @Test
    void keepsWholeLineLateWhenAboveOrAtWater() {
        Vector3f[] points = points(16.0F, 0.0F, 8.0F);
        float[] widths = {1.0F, 0.8F, 0.6F};

        List<WaterLine.Segment> segments = WaterLine.split(ORIGIN, points, widths, (x, y, z) -> 64.0D);

        assertEquals(1, segments.size());
        assertFalse(segments.get(0).underWater());
        assertArrayEquals(points, segments.get(0).points());
        assertArrayEquals(widths, segments.get(0).widths());
    }

    @Test
    void keepsWholeLineInEntityPassWhenUnderWater() {
        Vector3f[] points = points(-16.0F, -8.0F, -32.0F);
        float[] widths = {1.0F, 0.8F, 0.6F};

        List<WaterLine.Segment> segments = WaterLine.split(ORIGIN, points, widths, (x, y, z) -> 64.0D);

        assertEquals(1, segments.size());
        assertTrue(segments.get(0).underWater());
        assertArrayEquals(points, segments.get(0).points());
        assertArrayEquals(widths, segments.get(0).widths());
    }

    @Test
    void treatsMissingWaterAsAboveEvenBelowItsUsualHeight() {
        Vector3f[] points = points(16.0F, -16.0F, 0.0F);
        float[] widths = {1.0F, 0.8F, 0.6F};

        List<WaterLine.Segment> segments = WaterLine.split(ORIGIN, points, widths, (x, y, z) -> Double.NaN);

        assertEquals(1, segments.size());
        assertFalse(segments.get(0).underWater());
        assertArrayEquals(points, segments.get(0).points());
        assertArrayEquals(widths, segments.get(0).widths());
    }

    @Test
    void bisectsAgainstActualSurfaceAndInterpolatesWidth() {
        Vector3f[] points = {new Vector3f(0.0F, 16.0F, 0.0F), new Vector3f(32.0F, -16.0F, 0.0F)};
        float[] widths = {1.0F, 0.0F};

        List<WaterLine.Segment> segments = WaterLine.split(ORIGIN, points, widths,
                (x, y, z) -> 64.0D + 0.25D * (x - ORIGIN.x));

        assertEquals(2, segments.size());
        WaterLine.Segment above = segments.get(0);
        WaterLine.Segment below = segments.get(1);
        assertFalse(above.underWater());
        assertTrue(below.underWater());
        assertVector(new Vector3f(12.8F, 3.2F, 0.0F), above.points()[1]);
        assertVector(above.points()[1], below.points()[0]);
        assertEquals(0.6F, above.widths()[1], DELTA);
        assertEquals(above.widths()[1], below.widths()[0], DELTA);
    }

    @Test
    void keepsBraidedTonePhaseAcrossSplitCalls() {
        Ramp ramp = new Ramp(0xA00000, 0x00A000, 0x0000A0);
        Vector3f from = new Vector3f(0.0F, 0.0F, 0.0F);
        Vector3f crossing = new Vector3f(2.5F, 0.0F, 0.0F);
        Vector3f to = new Vector3f(5.0F, 0.0F, 0.0F);
        List<Integer> wholeColors = new ArrayList<>();
        path(recordingColors(wholeColors), ramp, new Vector3f[] {from, to}, 0.0F);

        List<Integer> splitColors = new ArrayList<>();
        VertexConsumer out = recordingColors(splitColors);
        float travelled = path(out, ramp, new Vector3f[] {from, crossing}, 0.0F);
        path(out, ramp, new Vector3f[] {crossing, to}, travelled);

        assertEquals(List.of(ramp.light(), ramp.shadow(), ramp.light(), ramp.shadow(), ramp.light()),
                consecutiveTones(wholeColors));
        assertEquals(consecutiveTones(wholeColors), consecutiveTones(splitColors));
    }

    @Test
    void doesNotDropBothQuadsWhenMiddleTangentFacesEye() {
        List<Integer> colors = new ArrayList<>();
        VertexConsumer out = recordingColors(colors);
        Vector3f[] points = {new Vector3f(-4.0F, 0.0F, 0.0F), new Vector3f(0.0F, 0.0F, 8.0F),
                new Vector3f(-4.0F, 0.0F, 8.0F)};

        path(out, null, LineStyle.PLAIN, 0xFFFFFF, points, 0.0F);

        assertEquals(8, colors.size());
    }

    private static float path(VertexConsumer out, Ramp ramp, Vector3f[] points, float travelled) {
        return path(out, ramp, LineStyle.BRAIDED, ramp.light(), points, travelled);
    }

    private static float path(VertexConsumer out, Ramp ramp, LineStyle style, int rgb, Vector3f[] points, float travelled) {
        try {
            var method = LineRibbonMixin.class.getDeclaredMethod("fishinglinefix$path", VertexConsumer.class, Matrix4f.class,
                    Vector3f.class, int.class, Ramp.class, LineStyle.class, int.class, float.class, boolean.class,
                    Vector3f[].class, float[].class, float.class);
            method.setAccessible(true);
            return (float) method.invoke(null, out, new Matrix4f(), new Vector3f(0.0F, 0.0F, 16.0F), 0, ramp, style, rgb,
                    0.5F, false, points, null, travelled);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static VertexConsumer recordingColors(List<Integer> colors) {
        return (VertexConsumer) Proxy.newProxyInstance(VertexConsumer.class.getClassLoader(),
                new Class<?>[] {VertexConsumer.class}, (proxy, method, args) -> {
                    if (method.getName().equals("setColor")) {
                        colors.add((int) args[0] << 16 | (int) args[1] << 8 | (int) args[2]);
                    }
                    return proxy;
                });
    }

    private static List<Integer> consecutiveTones(List<Integer> colors) {
        List<Integer> tones = new ArrayList<>();
        for (int color : colors) {
            if (tones.isEmpty() || tones.getLast() != color) {
                tones.add(color);
            }
        }
        return tones;
    }

    private static Vector3f[] points(float... y) {
        Vector3f[] points = new Vector3f[y.length];
        for (int i = 0; i < y.length; i++) {
            points[i] = new Vector3f(0.0F, y[i], 0.0F);
        }
        return points;
    }

    private static void assertVector(Vector3f expected, Vector3f actual) {
        assertEquals(expected.x, actual.x, DELTA);
        assertEquals(expected.y, actual.y, DELTA);
        assertEquals(expected.z, actual.z, DELTA);
    }
}

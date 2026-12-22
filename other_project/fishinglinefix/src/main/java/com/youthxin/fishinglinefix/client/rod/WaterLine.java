package com.youthxin.fishinglinefix.client.rod;

import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/** Splits a line wherever it crosses the actual water surface, keeping every original point in its own section. */
public final class WaterLine {
    private static final double PIXELS_PER_BLOCK = 16.0D;
    private static final int CROSSING_STEPS = 20;

    private WaterLine() {
    }

    @FunctionalInterface
    public interface Surface {
        double at(double x, double y, double z);
    }

    /** A continuous above- or underwater section; adjacent sections share their interpolated crossing point and width. */
    public record Segment(boolean underWater, Vector3f[] points, float[] widths) {
    }

    private record Crossing(Vector3f point, float width) {
    }

    /** {@code points} are pixels from {@code origin}; {@code surface} takes world coordinates and may return NaN for no water. */
    public static List<Segment> split(Vec3 origin, Vector3f[] points, float[] widths, Surface surface) {
        boolean previousUnder = underWater(origin, points[0], surface);
        boolean sectionUnder = previousUnder;
        List<Segment> sections = null;
        Crossing previousCrossing = null;
        int start = 0;
        for (int i = 1; i < points.length; i++) {
            boolean under = underWater(origin, points[i], surface);
            if (under == previousUnder) {
                continue;
            }
            Crossing crossing = crossing(origin, points[i - 1], points[i], widths[i - 1], widths[i], previousUnder, surface);
            if (sections == null) {
                sections = new ArrayList<>();
            }
            sections.add(section(points, widths, start, i, previousCrossing, crossing, sectionUnder));
            start = i;
            previousCrossing = crossing;
            sectionUnder = under;
            previousUnder = under;
        }
        if (sections == null) {
            return List.of(new Segment(sectionUnder, points, widths));
        }
        sections.add(section(points, widths, start, points.length, previousCrossing, null, sectionUnder));
        return sections;
    }

    private static Crossing crossing(Vec3 origin, Vector3f from, Vector3f to, float fromWidth, float toWidth,
            boolean fromUnder, Surface surface) {
        double low = 0.0D;
        double high = 1.0D;
        Vector3f middle = new Vector3f();
        for (int step = 0; step < CROSSING_STEPS; step++) {
            double at = (low + high) * 0.5D;
            from.lerp(to, (float) at, middle);
            if (underWater(origin, middle, surface) == fromUnder) {
                low = at;
            } else {
                high = at;
            }
        }
        float at = (float) ((low + high) * 0.5D);
        return new Crossing(from.lerp(to, at, new Vector3f()), fromWidth + (toWidth - fromWidth) * at);
    }

    private static Segment section(Vector3f[] points, float[] widths, int start, int end, Crossing before, Crossing after,
            boolean underWater) {
        int length = end - start + (before == null ? 0 : 1) + (after == null ? 0 : 1);
        Vector3f[] sectionPoints = new Vector3f[length];
        float[] sectionWidths = new float[length];
        int out = 0;
        if (before != null) {
            sectionPoints[out] = before.point;
            sectionWidths[out++] = before.width;
        }
        for (int i = start; i < end; i++) {
            sectionPoints[out] = points[i];
            sectionWidths[out++] = widths[i];
        }
        if (after != null) {
            sectionPoints[out] = after.point;
            sectionWidths[out] = after.width;
        }
        return new Segment(underWater, sectionPoints, sectionWidths);
    }

    private static boolean underWater(Vec3 origin, Vector3f point, Surface surface) {
        double x = origin.x + point.x / PIXELS_PER_BLOCK;
        double y = origin.y + point.y / PIXELS_PER_BLOCK;
        double z = origin.z + point.z / PIXELS_PER_BLOCK;
        double height = surface.at(x, y, z);
        return !Double.isNaN(height) && y < height;
    }
}

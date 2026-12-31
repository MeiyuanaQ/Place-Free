package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ItemOutlineGeometryTest {
    private static final float DELTA = 1.0E-4F;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void spriteSidesExcludesZFacesAndKeepsSideStrips() {
        List<BakedQuad> sides = slabSideQuads();
        List<BakedQuad> all = new ArrayList<>(sides);
        all.add(quad(Direction.NORTH, new float[][] {
            {0.5F, 0.25F, 0.5F}, {1.5F, 0.25F, 0.5F}, {1.5F, 1.25F, 0.5F}, {0.5F, 1.25F, 0.5F}}));
        all.add(quad(Direction.SOUTH, new float[][] {
            {0.5F, 1.25F, 0.5625F}, {1.5F, 1.25F, 0.5625F}, {1.5F, 0.25F, 0.5625F}, {0.5F, 0.25F, 0.5625F}}));

        ItemOutlineGeometry withFaces = ItemOutlineGeometry.fromQuads(all, true);
        ItemOutlineGeometry sidesOnly = ItemOutlineGeometry.fromQuads(sides, true);
        ItemOutlineGeometry facesOnly = ItemOutlineGeometry.fromQuads(all.subList(4, 6), true);

        assertEquals(12, withFaces.segmentCount());
        assertEquals(12, sidesOnly.segmentCount());
        assertEquals(undirectedKeys(withFaces.segments()), undirectedKeys(sidesOnly.segments()));
        assertTrue(facesOnly.isEmpty());
        assertEquals(0, facesOnly.segmentCount());
        RecordingConsumer consumer = new RecordingConsumer();
        facesOnly.render(new PoseStack(), consumer);
        assertEquals(0, consumer.positions.size());
    }

    @Test
    void fullSquareZFacesWithSideStripsKeepFeatureEdgesWithoutDuplicates() {
        List<BakedQuad> sides = slabSideQuads();
        List<BakedQuad> all = new ArrayList<>(sides);
        all.add(quad(Direction.NORTH, new float[][] {
            {0.5F, 0.25F, 0.5F}, {1.5F, 0.25F, 0.5F}, {1.5F, 1.25F, 0.5F}, {0.5F, 1.25F, 0.5F}}));
        all.add(quad(Direction.SOUTH, new float[][] {
            {0.5F, 1.25F, 0.5625F}, {1.5F, 1.25F, 0.5625F}, {1.5F, 0.25F, 0.5625F}, {0.5F, 0.25F, 0.5625F}}));

        ItemOutlineGeometry spriteOutline = ItemOutlineGeometry.fromQuads(all, true);
        assertEquals(12, spriteOutline.segmentCount());
        assertEquals(12, undirectedKeys(spriteOutline.segments()).size());
        assertEquals(undirectedKeys(ItemOutlineGeometry.fromQuads(sides, true).segments()),
                undirectedKeys(spriteOutline.segments()));

        ItemOutlineGeometry featureOutline = ItemOutlineGeometry.fromQuads(all, false);
        assertEquals(12, featureOutline.segmentCount());
        assertEquals(12, undirectedKeys(featureOutline.segments()).size());
        assertTrue(hasUndirectedEdge(featureOutline.segments(),
                new float[] {0.0F, -0.25F, 0.0F}, new float[] {1.0F, -0.25F, 0.0F}));
    }

    @Test
    void duplicateAndReversedSideEdgesAreDeduplicated() {
        float[][] corners = {{0.5F, 0.25F, 0.5F}, {0.5F, 1.25F, 0.5F}, {0.5F, 1.25F, 0.5625F}, {0.5F, 0.25F, 0.5625F}};
        BakedQuad forward = quad(Direction.WEST, corners);
        BakedQuad reversed = quad(Direction.WEST, new float[][] {corners[3], corners[2], corners[1], corners[0]});

        ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(
                List.of(forward, reversed, forward), true);

        assertEquals(4, geometry.segmentCount());
        assertEquals(4, undirectedKeys(geometry.segments()).size());
    }

    @Test
    void shiftsHalfOffsetBackToOriginCenteredSpace() {
        BakedQuad quad = quad(Direction.EAST, new float[][] {
            {0.0F, 0.0F, 0.25F}, {1.0F, 0.0F, 0.25F}, {1.0F, 2.0F, 0.25F}, {0.0F, 2.0F, 0.25F}});

        ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(List.of(quad), true);
        assertEquals(4, geometry.segmentCount());
        RecordingConsumer consumer = new RecordingConsumer();
        geometry.render(new PoseStack(), consumer);

        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (float[] p : consumer.positions) {
            minX = Math.min(minX, p[0]);
            maxX = Math.max(maxX, p[0]);
            minY = Math.min(minY, p[1]);
            maxY = Math.max(maxY, p[1]);
            assertEquals(-0.25F, p[2], DELTA);
        }
        assertEquals(-0.5F, minX, DELTA);
        assertEquals(0.5F, maxX, DELTA);
        assertEquals(-0.5F, minY, DELTA);
        assertEquals(1.5F, maxY, DELTA);
    }

    @Test
    void cubeKeepsTwelveFeatureEdges() {
        ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(cubeQuads(), false);

        assertFalse(geometry.isEmpty());
        assertEquals(12, geometry.segmentCount());
        assertEquals(12, undirectedKeys(geometry.segments()).size());
        Set<String> expectedMidpoints = new HashSet<>();
        for (float a : new float[] {-0.5F, 0.5F}) {
            for (float b : new float[] {-0.5F, 0.5F}) {
                expectedMidpoints.add(midpointKey(new float[] {0.0F, a, b}));
                expectedMidpoints.add(midpointKey(new float[] {a, 0.0F, b}));
                expectedMidpoints.add(midpointKey(new float[] {a, b, 0.0F}));
            }
        }
        Set<String> actualMidpoints = new HashSet<>();
        for (ItemOutlineGeometry.Segment s : geometry.segments()) {
            actualMidpoints.add(midpointKey(new float[] {
                    (s.x1() + s.x2()) * 0.5F, (s.y1() + s.y2()) * 0.5F, (s.z1() + s.z2()) * 0.5F}));
        }
        assertEquals(expectedMidpoints, actualMidpoints);
        assertEquals(12, geometry.segments().size());
        assertThrows(UnsupportedOperationException.class, () -> geometry.segments().clear());
    }

    @Test
    void coplanarAdjacentQuadsDropInternalEdgeAndKeepOuterBoundary() {
        List<BakedQuad> pair = coplanarPair(false);
        ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(pair, false);

        assertEquals(6, geometry.segmentCount());
        assertOuterRectangleBoundaryOnly(geometry.segments());
    }

    @Test
    void oppositeWindingCoplanarQuadsFormNoCrease() {
        ItemOutlineGeometry pair = ItemOutlineGeometry.fromQuads(coplanarPair(true), false);
        assertEquals(6, pair.segmentCount());
        assertOuterRectangleBoundaryOnly(pair.segments());

        BakedQuad single = quad(Direction.UP, new float[][] {
            {0.0F, 0.5F, 0.0F}, {0.0F, 0.5F, 1.0F}, {1.0F, 0.5F, 1.0F}, {1.0F, 0.5F, 0.0F}});
        BakedQuad reversed = quad(Direction.UP, new float[][] {
            {1.0F, 0.5F, 0.0F}, {1.0F, 0.5F, 1.0F}, {0.0F, 0.5F, 1.0F}, {0.0F, 0.5F, 0.0F}});
        ItemOutlineGeometry duplicates = ItemOutlineGeometry.fromQuads(List.of(single, reversed), false);
        assertEquals(4, duplicates.segmentCount());
        assertEquals(undirectedKeys(ItemOutlineGeometry.fromQuads(List.of(single), false).segments()),
                undirectedKeys(duplicates.segments()));
    }

    @Test
    void smoothedBakedNormalsDoNotCreateFakeCreases() {
        BakedQuad a = quad(Direction.UP, new float[][] {
            {0.0F, 0.5F, 0.0F}, {0.0F, 0.5F, 1.0F}, {0.5F, 0.5F, 1.0F}, {0.5F, 0.5F, 0.0F}},
                packNormal(0, 0, 127));
        BakedQuad b = quad(Direction.UP, new float[][] {
            {0.5F, 0.5F, 0.0F}, {0.5F, 0.5F, 1.0F}, {1.0F, 0.5F, 1.0F}, {1.0F, 0.5F, 0.0F}},
                packNormal(127, 0, 0));

        ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(List.of(a, b), false);

        assertEquals(6, geometry.segmentCount());
        assertOuterRectangleBoundaryOnly(geometry.segments());
    }

    @Test
    void nonParallelFacesKeepSharedCreaseEdge() {
        BakedQuad horizontal = quad(Direction.UP, new float[][] {
            {0.0F, 0.5F, 0.0F}, {0.0F, 0.5F, 1.0F}, {0.5F, 0.5F, 1.0F}, {0.5F, 0.5F, 0.0F}});
        BakedQuad vertical = quad(Direction.EAST, new float[][] {
            {0.5F, 0.5F, 0.0F}, {0.5F, 1.0F, 0.0F}, {0.5F, 1.0F, 1.0F}, {0.5F, 0.5F, 1.0F}});

        ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(List.of(horizontal, vertical), false);

        assertEquals(7, geometry.segmentCount());
        assertTrue(hasUndirectedEdge(geometry.segments(),
                new float[] {0.0F, 0.0F, -0.5F}, new float[] {0.0F, 0.0F, 0.5F}));
    }

    @Test
    void degenerateAndNonFiniteInputsAreSafe() {
        assertTrue(ItemOutlineGeometry.fromQuads(List.of(), false).isEmpty());
        assertTrue(ItemOutlineGeometry.fromQuads(null, true).isEmpty());

        BakedQuad nanQuad = quad(Direction.EAST, new float[][] {
            {Float.NaN, 0.5F, 0.5F}, {1.0F, 0.5F, 0.5F}, {1.0F, 1.5F, 0.5F}, {0.5F, 1.5F, 0.5F}});
        BakedQuad posInfQuad = quad(Direction.EAST, new float[][] {
            {0.5F, Float.POSITIVE_INFINITY, 0.5F}, {1.0F, 0.5F, 0.5F},
            {1.0F, 1.5F, 0.5F}, {0.5F, 1.5F, 0.5F}});
        BakedQuad negInfQuad = quad(Direction.UP, new float[][] {
            {0.5F, 0.5F, Float.NEGATIVE_INFINITY}, {1.0F, 0.5F, 0.5F},
            {1.0F, 0.5F, 1.0F}, {0.5F, 0.5F, 1.0F}});
        BakedQuad pointQuad = quad(Direction.EAST, new float[][] {
            {0.5F, 0.5F, 0.5F}, {0.5F, 0.5F, 0.5F}, {0.5F, 0.5F, 0.5F}, {0.5F, 0.5F, 0.5F}});
        BakedQuad repeatedVertexQuad = quad(Direction.EAST, new float[][] {
            {0.5F, 0.5F, 0.5F}, {1.0F, 0.5F, 0.5F}, {1.5F, 0.5F, 0.5F}, {1.5F, 0.5F, 0.5F}});
        List<BakedQuad> mixed = new ArrayList<>(Arrays.asList(
                null, nanQuad, posInfQuad, negInfQuad, pointQuad, repeatedVertexQuad));

        for (boolean spriteSides : new boolean[] {false, true}) {
            ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(mixed, spriteSides);
            assertFalse(geometry.isEmpty());
            for (ItemOutlineGeometry.Segment s : geometry.segments()) {
                float length = (float) Math.sqrt(
                        (s.x2() - s.x1()) * (s.x2() - s.x1())
                                + (s.y2() - s.y1()) * (s.y2() - s.y1())
                                + (s.z2() - s.z1()) * (s.z2() - s.z1()));
                assertTrue(length > 1.0E-6F && Float.isFinite(length));
            }
            RecordingConsumer consumer = new RecordingConsumer();
            geometry.render(new PoseStack(), consumer);
            assertEquals(geometry.segmentCount() * 2, consumer.positions.size());
            for (float[] p : consumer.positions) {
                assertTrue(Float.isFinite(p[0]) && Float.isFinite(p[1]) && Float.isFinite(p[2]));
            }
            for (float[] n : consumer.normals) {
                assertTrue(Float.isFinite(n[0]) && Float.isFinite(n[1]) && Float.isFinite(n[2]));
                assertEquals(1.0F, Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]), DELTA);
            }
        }
    }

    @Test
    void quantizationSupportsFineResolutionAndMergesTinyJitter() {
        float epsJitter = 2.0E-7F;
        BakedQuad a = quad(Direction.UP, new float[][] {
            {0.0F, 0.5F, 0.0F}, {0.0F, 0.5F, 1.0F}, {0.5F, 0.5F, 1.0F}, {0.5F, 0.5F, 0.0F}});
        BakedQuad b = quad(Direction.UP, new float[][] {
            {0.5F + epsJitter, 0.5F, epsJitter}, {0.5F + epsJitter, 0.5F, 1.0F},
            {1.0F, 0.5F, 1.0F}, {1.0F, 0.5F, 0.0F}});
        ItemOutlineGeometry merged = ItemOutlineGeometry.fromQuads(List.of(a, b), false);
        assertEquals(6, merged.segmentCount());

        float fine = 1.0F / 256.0F;
        BakedQuad tiny = quad(Direction.EAST, new float[][] {
            {0.5F, 0.5F, 0.5F}, {0.5F + fine, 0.5F, 0.5F},
            {0.5F + fine, 0.5F + fine, 0.5F}, {0.5F, 0.5F + fine, 0.5F}});
        ItemOutlineGeometry tinyOutline = ItemOutlineGeometry.fromQuads(List.of(tiny), true);
        assertEquals(4, tinyOutline.segmentCount());
        for (ItemOutlineGeometry.Segment s : tinyOutline.segments()) {
            float length = (float) Math.hypot(s.x2() - s.x1(), s.y2() - s.y1());
            assertEquals(fine, length, DELTA);
        }
    }

    @Test
    void renderUsesPositionColorNormalFormatAndPoseTransform() {
        BakedQuad quad = quad(Direction.EAST, new float[][] {
            {0.5F, 0.5F, 0.5F}, {1.5F, 0.5F, 0.5F}, {1.5F, 1.5F, 0.5F}, {0.5F, 1.5F, 0.5F}});
        ItemOutlineGeometry geometry = ItemOutlineGeometry.fromQuads(List.of(quad), true);

        PoseStack pose = new PoseStack();
        pose.translate(2.0F, -1.0F, 0.25F);
        pose.mulPose(new Quaternionf().rotationY((float) Math.PI / 2.0F));
        pose.scale(2.0F, 3.0F, 4.0F);
        RecordingConsumer consumer = new RecordingConsumer();

        geometry.render(pose, consumer);

        assertEquals(geometry.segmentCount() * 2, consumer.positions.size());
        assertEquals(0, consumer.uvCalls);
        List<ItemOutlineGeometry.Segment> segments = geometry.segments();
        for (int i = 0; i < segments.size(); i++) {
            ItemOutlineGeometry.Segment s = segments.get(i);
            assertVertexMatches(pose, consumer, i * 2, s.x1(), s.y1(), s.z1(), s);
            assertVertexMatches(pose, consumer, i * 2 + 1, s.x2(), s.y2(), s.z2(), s);
        }

        RecordingConsumer identityConsumer = new RecordingConsumer();
        geometry.render(new PoseStack(), identityConsumer);
        for (int i = 0; i < segments.size(); i++) {
            ItemOutlineGeometry.Segment s = segments.get(i);
            float[] n = identityConsumer.normals.get(i * 2);
            float dx = s.x2() - s.x1();
            float dy = s.y2() - s.y1();
            float dz = s.z2() - s.z1();
            float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            assertEquals(dx / len, n[0], DELTA);
            assertEquals(dy / len, n[1], DELTA);
            assertEquals(dz / len, n[2], DELTA);
        }
    }

    @Test
    void excessiveGeometryReturnsEmptyForBoxFallback() {
        List<BakedQuad> disjoint = new ArrayList<>();
        for (int i = 0; i < 1025; i++) {
            float x = i * 2.0F;
            disjoint.add(quad(Direction.EAST, new float[][] {
                {x, 0.5F, 0.5F}, {x + 1.0F, 0.5F, 0.5F},
                {x + 1.0F, 1.5F, 0.5F}, {x, 1.5F, 0.5F}}));
        }

        assertTrue(ItemOutlineGeometry.fromQuads(disjoint, true).isEmpty());
        assertTrue(ItemOutlineGeometry.fromQuads(
                java.util.Collections.nCopies(4097, disjoint.get(0)), true).isEmpty());
    }

    private static void assertVertexMatches(
            PoseStack pose, RecordingConsumer consumer, int index,
            float x, float y, float z, ItemOutlineGeometry.Segment s) {
        Vector3f expected = pose.last().pose().transformPosition(x, y, z, new Vector3f());
        float[] actual = consumer.positions.get(index);
        assertEquals(expected.x, actual[0], DELTA);
        assertEquals(expected.y, actual[1], DELTA);
        assertEquals(expected.z, actual[2], DELTA);
        assertNotNull(consumer.colors.get(index));
        assertArrayEquals(new int[] {0, 0, 0, 102}, consumer.colors.get(index));
        float[] n = consumer.normals.get(index);
        float length = (float) Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
        assertEquals(1.0F, length, DELTA);
        Vector3f expectedDir = new Vector3f(s.x2() - s.x1(), s.y2() - s.y1(), s.z2() - s.z1()).normalize();
        pose.last().normal().transform(expectedDir);
        expectedDir.normalize();
        assertEquals(expectedDir.x, n[0], DELTA);
        assertEquals(expectedDir.y, n[1], DELTA);
        assertEquals(expectedDir.z, n[2], DELTA);
    }

    private static void assertOuterRectangleBoundaryOnly(List<ItemOutlineGeometry.Segment> segments) {
        for (ItemOutlineGeometry.Segment s : segments) {
            boolean onXBoundary = Math.abs(Math.abs(s.x1()) - 0.5F) < DELTA
                    && Math.abs(s.x1() - s.x2()) < DELTA;
            boolean onZBoundary = Math.abs(Math.abs(s.z1()) - 0.5F) < DELTA
                    && Math.abs(s.z1() - s.z2()) < DELTA;
            assertTrue(onXBoundary || onZBoundary, "segment crosses shared interior: " + s);
            assertTrue(Math.abs(s.y1()) < DELTA && Math.abs(s.y2()) < DELTA);
        }
        assertFalse(hasUndirectedEdge(segments,
                new float[] {0.0F, 0.0F, -0.5F}, new float[] {0.0F, 0.0F, 0.5F}));
    }

    private static boolean hasUndirectedEdge(
            List<ItemOutlineGeometry.Segment> segments, float[] a, float[] b) {
        for (ItemOutlineGeometry.Segment s : segments) {
            boolean forward = close(s.x1(), a[0]) && close(s.y1(), a[1]) && close(s.z1(), a[2])
                    && close(s.x2(), b[0]) && close(s.y2(), b[1]) && close(s.z2(), b[2]);
            boolean backward = close(s.x1(), b[0]) && close(s.y1(), b[1]) && close(s.z1(), b[2])
                    && close(s.x2(), a[0]) && close(s.y2(), a[1]) && close(s.z2(), a[2]);
            if (forward || backward) {
                return true;
            }
        }
        return false;
    }

    private static boolean close(float a, float b) {
        return Math.abs(a - b) < DELTA;
    }

    private static Set<String> undirectedKeys(List<ItemOutlineGeometry.Segment> segments) {
        Set<String> keys = new HashSet<>();
        for (ItemOutlineGeometry.Segment s : segments) {
            String a = pointKey(s.x1(), s.y1(), s.z1());
            String b = pointKey(s.x2(), s.y2(), s.z2());
            keys.add(a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a);
        }
        return keys;
    }

    private static String pointKey(float x, float y, float z) {
        return String.format(java.util.Locale.ROOT, "%.4f,%.4f,%.4f", x, y, z);
    }

    private static String midpointKey(float[] p) {
        return pointKey(p[0], p[1], p[2]);
    }

    private static List<BakedQuad> slabSideQuads() {
        float x0 = 0.5F;
        float x1 = 1.5F;
        float y0 = 0.25F;
        float y1 = 1.25F;
        float z0 = 0.5F;
        float z1 = 0.5625F;
        return List.of(
                quad(Direction.WEST, new float[][] {{x0, y0, z0}, {x0, y1, z0}, {x0, y1, z1}, {x0, y0, z1}}),
                quad(Direction.EAST, new float[][] {{x1, y0, z1}, {x1, y1, z1}, {x1, y1, z0}, {x1, y0, z0}}),
                quad(Direction.DOWN, new float[][] {{x0, y0, z0}, {x0, y0, z1}, {x1, y0, z1}, {x1, y0, z0}}),
                quad(Direction.UP, new float[][] {{x0, y1, z1}, {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}}));
    }

    private static List<BakedQuad> cubeQuads() {
        return List.of(
                quad(Direction.DOWN, new float[][] {{0, 0, 0}, {0, 0, 1}, {1, 0, 1}, {1, 0, 0}}),
                quad(Direction.UP, new float[][] {{0, 1, 1}, {0, 1, 0}, {1, 1, 0}, {1, 1, 1}}),
                quad(Direction.NORTH, new float[][] {{1, 0, 0}, {1, 1, 0}, {0, 1, 0}, {0, 0, 0}}),
                quad(Direction.SOUTH, new float[][] {{0, 0, 1}, {0, 1, 1}, {1, 1, 1}, {1, 0, 1}}),
                quad(Direction.WEST, new float[][] {{0, 0, 0}, {0, 1, 0}, {0, 1, 1}, {0, 0, 1}}),
                quad(Direction.EAST, new float[][] {{1, 0, 1}, {1, 1, 1}, {1, 1, 0}, {1, 0, 0}}));
    }

    private static List<BakedQuad> coplanarPair(boolean secondReversed) {
        BakedQuad a = quad(Direction.UP, new float[][] {
            {0.0F, 0.5F, 0.0F}, {0.0F, 0.5F, 1.0F}, {0.5F, 0.5F, 1.0F}, {0.5F, 0.5F, 0.0F}});
        BakedQuad b = secondReversed
                ? quad(Direction.UP, new float[][] {
                    {1.0F, 0.5F, 0.0F}, {1.0F, 0.5F, 1.0F}, {0.5F, 0.5F, 1.0F}, {0.5F, 0.5F, 0.0F}})
                : quad(Direction.UP, new float[][] {
                    {0.5F, 0.5F, 0.0F}, {0.5F, 0.5F, 1.0F}, {1.0F, 0.5F, 1.0F}, {1.0F, 0.5F, 0.0F}});
        return List.of(a, b);
    }

    private static BakedQuad quad(Direction direction, float[][] positions) {
        return quad(direction, positions, 0);
    }

    private static BakedQuad quad(Direction direction, float[][] positions, int packedNormal) {
        int[] vertices = new int[32];
        for (int v = 0; v < 4; v++) {
            int base = v * 8;
            vertices[base] = Float.floatToRawIntBits(positions[v][0]);
            vertices[base + 1] = Float.floatToRawIntBits(positions[v][1]);
            vertices[base + 2] = Float.floatToRawIntBits(positions[v][2]);
            vertices[base + 3] = -1;
            vertices[base + 6] = 0x00F000F0;
            vertices[base + 7] = packedNormal;
        }
        return new BakedQuad(vertices, -1, direction, null, true, true);
    }

    private static int packNormal(int x, int y, int z) {
        return (x & 0xFF) | ((y & 0xFF) << 8) | ((z & 0xFF) << 16);
    }

    private static final class RecordingConsumer implements VertexConsumer {
        final List<float[]> positions = new ArrayList<>();
        final List<int[]> colors = new ArrayList<>();
        final List<float[]> normals = new ArrayList<>();
        int uvCalls;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            positions.add(new float[] {x, y, z});
            colors.add(null);
            normals.add(null);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            colors.set(colors.size() - 1, new int[] {red, green, blue, alpha});
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            uvCalls++;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            uvCalls++;
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            uvCalls++;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
            normals.set(normals.size() - 1, new float[] {normalX, normalY, normalZ});
            return this;
        }
    }
}

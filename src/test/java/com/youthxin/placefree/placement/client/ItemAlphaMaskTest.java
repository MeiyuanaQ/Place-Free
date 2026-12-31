package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ItemAlphaMaskTest {
    @Test
    void lShapeHasOuterBoundaryWithoutInteriorSeamsAndMergesVerticalRuns() {
        boolean[] opaque = {
            true, false, false,
            true, false, false,
            true, true, false
        };
        ItemAlphaMask mask = ItemAlphaMask.of(3, 3, opaque);

        assertEquals(3, mask.width());
        assertEquals(3, mask.height());
        assertTrue(mask.opaque(0, 0));
        assertFalse(mask.opaque(1, 0));

        Set<ItemAlphaMask.Edge> expectedEdges = Set.of(
                new ItemAlphaMask.Edge(0, 0, 1, 0),
                new ItemAlphaMask.Edge(1, 2, 2, 2),
                new ItemAlphaMask.Edge(0, 3, 2, 3),
                new ItemAlphaMask.Edge(0, 0, 0, 3),
                new ItemAlphaMask.Edge(1, 0, 1, 2),
                new ItemAlphaMask.Edge(2, 2, 2, 3));
        List<ItemAlphaMask.Edge> edges = mask.boundaryEdges();
        assertEquals(expectedEdges.size(), edges.size());
        assertEquals(expectedEdges, new HashSet<>(edges));

        assertEquals(List.of(
                new ItemAlphaMask.Rect(0, 0, 1, 2),
                new ItemAlphaMask.Rect(0, 2, 2, 3)), mask.rectangles(0));
    }

    @Test
    void holeContributesItsInnerBoundaryAndSplitsRowRuns() {
        boolean[] opaque = {
            true, true, true,
            true, false, true,
            true, true, true
        };
        ItemAlphaMask mask = ItemAlphaMask.of(3, 3, opaque);

        Set<ItemAlphaMask.Edge> expectedEdges = Set.of(
                new ItemAlphaMask.Edge(0, 0, 3, 0),
                new ItemAlphaMask.Edge(1, 1, 2, 1),
                new ItemAlphaMask.Edge(1, 2, 2, 2),
                new ItemAlphaMask.Edge(0, 3, 3, 3),
                new ItemAlphaMask.Edge(0, 0, 0, 3),
                new ItemAlphaMask.Edge(1, 1, 1, 2),
                new ItemAlphaMask.Edge(2, 1, 2, 2),
                new ItemAlphaMask.Edge(3, 0, 3, 3));
        List<ItemAlphaMask.Edge> edges = mask.boundaryEdges();
        assertEquals(expectedEdges.size(), edges.size());
        assertEquals(expectedEdges, new HashSet<>(edges));

        assertEquals(List.of(
                new ItemAlphaMask.Rect(0, 0, 3, 1),
                new ItemAlphaMask.Rect(0, 1, 1, 2),
                new ItemAlphaMask.Rect(2, 1, 3, 2),
                new ItemAlphaMask.Rect(0, 2, 3, 3)), mask.rectangles(0));
    }

    @Test
    void fullyTransparentMaskProducesNoGeometry() {
        ItemAlphaMask mask = ItemAlphaMask.of(4, 2, new boolean[8]);

        assertEquals(4, mask.width());
        assertEquals(2, mask.height());
        for (int y = 0; y < mask.height(); y++) {
            for (int x = 0; x < mask.width(); x++) {
                assertFalse(mask.opaque(x, y));
            }
        }
        assertTrue(mask.boundaryEdges().isEmpty());
        assertTrue(mask.rectangles(0.5).isEmpty());
    }

    @Test
    void collinearPixelEdgesMergeIntoSingleRuns() {
        boolean[] opaque = {
            true, true, true, true,
            false, false, true, true
        };
        ItemAlphaMask mask = ItemAlphaMask.of(4, 2, opaque);

        Set<ItemAlphaMask.Edge> expectedEdges = Set.of(
                new ItemAlphaMask.Edge(0, 0, 4, 0),
                new ItemAlphaMask.Edge(0, 1, 2, 1),
                new ItemAlphaMask.Edge(2, 2, 4, 2),
                new ItemAlphaMask.Edge(0, 0, 0, 1),
                new ItemAlphaMask.Edge(2, 1, 2, 2),
                new ItemAlphaMask.Edge(4, 0, 4, 2));
        List<ItemAlphaMask.Edge> edges = mask.boundaryEdges();
        assertEquals(expectedEdges.size(), edges.size());
        assertEquals(expectedEdges, new HashSet<>(edges));
    }

    @Test
    void rectanglesExpandByHalfTexelPaddingWithoutClamping() {
        boolean[] opaque = {
            true, false,
            true, true
        };
        ItemAlphaMask mask = ItemAlphaMask.of(2, 2, opaque);

        assertEquals(List.of(
                new ItemAlphaMask.Rect(-0.5, -0.5, 1.5, 1.5),
                new ItemAlphaMask.Rect(-0.5, 0.5, 2.5, 2.5)), mask.rectangles(0.5));
    }

    @Test
    void rectanglesExpandEachAxisByItsOwnPadding() {
        boolean[] opaque = new boolean[16 * 32];
        for (int y = 8; y < 16; y++) {
            for (int x = 4; x < 6; x++) {
                opaque[y * 16 + x] = true;
            }
        }
        ItemAlphaMask mask = ItemAlphaMask.of(16, 32, opaque);

        assertEquals(List.of(
                new ItemAlphaMask.Rect(3.75, 6.5, 6.25, 17.5)), mask.rectangles(0.25, 1.5));
        assertEquals(List.of(
                new ItemAlphaMask.Rect(2.5, 7.75, 7.5, 16.25)), mask.rectangles(1.5, 0.25));
        assertEquals(mask.rectangles(0.75), mask.rectangles(0.75, 0.75));
        assertEquals(List.of(), ItemAlphaMask.of(4, 4, new boolean[16]).rectangles(0.25, 1.5));
    }

    @Test
    void inputArrayIsDefensivelyCopied() {
        boolean[] source = {
            true, false,
            false, true
        };
        ItemAlphaMask mask = ItemAlphaMask.of(2, 2, source);
        source[0] = false;
        source[1] = true;

        assertTrue(mask.opaque(0, 0));
        assertFalse(mask.opaque(1, 0));
        assertThrows(UnsupportedOperationException.class, () -> mask.boundaryEdges().clear());
        assertThrows(UnsupportedOperationException.class, () -> mask.rectangles(0).clear());
    }

    @Test
    void factoryValidatesDimensionsAndArrayLengthAndOpaqueHandlesBounds() {
        assertThrows(IllegalArgumentException.class, () -> ItemAlphaMask.of(0, 1, new boolean[1]));
        assertThrows(IllegalArgumentException.class, () -> ItemAlphaMask.of(1, -1, new boolean[1]));
        assertThrows(IllegalArgumentException.class, () -> ItemAlphaMask.of(2, 2, new boolean[3]));
        assertThrows(NullPointerException.class, () -> ItemAlphaMask.of(2, 2, null));

        ItemAlphaMask mask = ItemAlphaMask.of(2, 2, new boolean[] {true, true, true, true});
        assertFalse(mask.opaque(-1, 0));
        assertFalse(mask.opaque(2, 0));
        assertFalse(mask.opaque(0, -1));
        assertFalse(mask.opaque(0, 2));
    }
}

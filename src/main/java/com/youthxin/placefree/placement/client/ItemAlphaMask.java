package com.youthxin.placefree.placement.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable alpha mask in texel coordinates. Pixel {@code (x,y)} covers
 * {@code [x,x+1] x [y,y+1]}; out-of-bounds samples are transparent.
 */
final class ItemAlphaMask {
    private final int width;
    private final int height;
    private final boolean[] opaque;
    private final List<Edge> boundaryEdges;
    private final List<Rect> rectangles;

    private ItemAlphaMask(int width, int height, boolean[] opaque) {
        this.width = width;
        this.height = height;
        this.opaque = opaque.clone();
        this.boundaryEdges = List.copyOf(computeBoundaryEdges());
        this.rectangles = List.copyOf(computeRectangles());
    }

    static ItemAlphaMask of(int width, int height, boolean[] opaque) {
        Objects.requireNonNull(opaque, "opaque");
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Mask dimensions must be positive: " + width + "x" + height);
        }
        if ((long) width * height != opaque.length) {
            throw new IllegalArgumentException(
                    "Expected " + (long) width * height + " mask entries, got " + opaque.length);
        }
        return new ItemAlphaMask(width, height, opaque);
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    boolean opaque(int x, int y) {
        return inBounds(x, y) && opaque[y * width + x];
    }

    List<Edge> boundaryEdges() {
        return boundaryEdges;
    }

    List<Rect> rectangles(double padding) {
        return rectangles(padding, padding);
    }

    List<Rect> rectangles(double paddingX, double paddingY) {
        if (rectangles.isEmpty()) {
            return List.of();
        }
        List<Rect> padded = new ArrayList<>(rectangles.size());
        for (Rect rect : rectangles) {
            padded.add(new Rect(
                    rect.x0() - paddingX, rect.y0() - paddingY,
                    rect.x1() + paddingX, rect.y1() + paddingY));
        }
        return List.copyOf(padded);
    }

    private boolean inBounds(int x, int y) {
        return x >= 0 && x < width && y >= 0 && y < height;
    }

    private List<Edge> computeBoundaryEdges() {
        List<Edge> edges = new ArrayList<>();
        for (int y = 0; y <= height; y++) {
            int start = -1;
            for (int x = 0; x <= width; x++) {
                boolean boundary = x < width && sample(x, y - 1) != sample(x, y);
                if (boundary && start < 0) {
                    start = x;
                } else if (!boundary && start >= 0) {
                    edges.add(new Edge(start, y, x, y));
                    start = -1;
                }
            }
        }
        for (int x = 0; x <= width; x++) {
            int start = -1;
            for (int y = 0; y <= height; y++) {
                boolean boundary = y < height && sample(x - 1, y) != sample(x, y);
                if (boundary && start < 0) {
                    start = y;
                } else if (!boundary && start >= 0) {
                    edges.add(new Edge(x, start, x, y));
                    start = -1;
                }
            }
        }
        return edges;
    }

    private List<Rect> computeRectangles() {
        List<Rect> merged = new ArrayList<>();
        List<Rect> active = List.of();
        for (int y = 0; y < height; y++) {
            List<Rect> rowRuns = new ArrayList<>();
            int start = -1;
            for (int x = 0; x <= width; x++) {
                boolean filled = x < width && opaque[y * width + x];
                if (filled && start < 0) {
                    start = x;
                } else if (!filled && start >= 0) {
                    rowRuns.add(new Rect(start, y, x, y + 1));
                    start = -1;
                }
            }

            List<Rect> nextActive = new ArrayList<>(rowRuns.size());
            boolean[] matched = new boolean[active.size()];
            for (Rect run : rowRuns) {
                int match = -1;
                for (int i = 0; i < active.size(); i++) {
                    Rect open = active.get(i);
                    if (!matched[i] && open.x0() == run.x0() && open.x1() == run.x1()) {
                        match = i;
                        break;
                    }
                }
                if (match >= 0) {
                    matched[match] = true;
                    Rect open = active.get(match);
                    nextActive.add(new Rect(open.x0(), open.y0(), open.x1(), y + 1));
                } else {
                    nextActive.add(run);
                }
            }
            for (int i = 0; i < active.size(); i++) {
                if (!matched[i]) {
                    merged.add(active.get(i));
                }
            }
            active = nextActive;
        }
        merged.addAll(active);
        return merged;
    }

    private boolean sample(int x, int y) {
        return inBounds(x, y) && opaque[y * width + x];
    }

    record Edge(double x1, double y1, double x2, double y2) {}

    record Rect(double x0, double y0, double x1, double y1) {}
}

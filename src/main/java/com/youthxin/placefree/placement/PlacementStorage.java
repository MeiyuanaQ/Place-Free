package com.youthxin.placefree.placement;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Placement layer of one chunk. Data lives in a chunk attachment persisted through chunk NBT;
 * every mutation marks the owning chunk unsaved so the chunk save loop writes it out. Real
 * placements and outlines live in separate partitions: collision, picking, breaking, physics and
 * chunk baking only ever walk the real placements, while outlines serve explicit outline picking,
 * restore and translucent drawing.
 */
public final class PlacementStorage {
    private final ChunkAccess chunk;
    private final List<Placement> placements = new ArrayList<>();
    private final List<PlacementOutline> outlines = new ArrayList<>();

    public PlacementStorage(ChunkAccess chunk) {
        this.chunk = chunk;
    }

    /** Snapshot install: the received layer arrives complete, so no unsaved mark is written. */
    PlacementStorage(ChunkAccess chunk, List<Placement> placements, List<PlacementOutline> outlines) {
        this.chunk = chunk;
        this.placements.addAll(placements);
        this.outlines.addAll(outlines);
    }

    public static PlacementStorage of(ChunkAccess chunk) {
        return chunk.getData(PlacementAttachments.BLOCK_PLACEMENTS);
    }

    public static Optional<PlacementStorage> existing(ChunkAccess chunk) {
        return chunk.getExistingData(PlacementAttachments.BLOCK_PLACEMENTS);
    }

    public void add(Placement placement) {
        this.placements.add(placement);
        this.chunk.setUnsaved(true);
    }

    public boolean remove(Placement placement) {
        boolean removed = this.placements.remove(placement);
        if (removed) {
            this.chunk.setUnsaved(true);
        }
        return removed;
    }

    /**
     * In-place replacement of one exact record: the replacement keeps the original's index so
     * insertion order survives native interactions. Only an equal stored record matches; a
     * missing original leaves the layer untouched and unmarked.
     */
    public boolean replace(Placement original, Placement replacement) {
        int index = this.placements.indexOf(original);
        if (index < 0) {
            return false;
        }
        this.placements.set(index, replacement);
        this.chunk.setUnsaved(true);
        return true;
    }

    /**
     * Client single-record upsert: an existing record at the same center is replaced in place,
     * a new center appends. Repeated placed packets for one cell never stack duplicates.
     */
    public void addOrReplace(Placement placement) {
        for (int i = 0; i < this.placements.size(); i++) {
            if (this.placements.get(i).center().equals(placement.center())) {
                this.placements.set(i, placement);
                this.chunk.setUnsaved(true);
                return;
            }
        }
        add(placement);
    }

    /** Whether this layer owns any real placement in the target section, without a snapshot. */
    public boolean hasPlacementsInSection(int sectionX, int sectionY, int sectionZ) {
        int unitsPerSection = PlacementPos.UNITS_PER_BLOCK * net.minecraft.core.SectionPos.SECTION_SIZE;
        for (Placement placement : this.placements) {
            PlacementPos center = placement.center();
            if (Math.floorDiv(center.x(), unitsPerSection) == sectionX
                    && Math.floorDiv(center.y(), unitsPerSection) == sectionY
                    && Math.floorDiv(center.z(), unitsPerSection) == sectionZ) {
                return true;
            }
        }
        return false;
    }

    /** The real placements only (outlines live in their own partition), in insertion order. */
    public List<Placement> placements() {
        return List.copyOf(this.placements);
    }

    /**
     * One outline per center (spec §2): the latest removal replaces any older record at the same
     * anchor, so repeated place/remove cycles never stack ghosts over one cell.
     */
    public void addOutline(PlacementOutline outline) {
        this.outlines.removeIf(existing -> existing.center().equals(outline.center()));
        this.outlines.add(outline);
        this.chunk.setUnsaved(true);
    }

    public boolean removeOutline(PlacementOutline outline) {
        boolean removed = this.outlines.remove(outline);
        if (removed) {
            this.chunk.setUnsaved(true);
        }
        return removed;
    }

    /** The outlines of the layer, in insertion order. */
    public List<PlacementOutline> outlines() {
        return List.copyOf(this.outlines);
    }

    /** The outline stored at this exact anchor, if any: the restore and clear claims both name it. */
    public Optional<PlacementOutline> outlineAt(PlacementPos center) {
        for (PlacementOutline outline : this.outlines) {
            if (outline.center().equals(center)) {
                return Optional.of(outline);
            }
        }
        return Optional.empty();
    }

    /**
     * Visits the outlines that draw: a real placement at the same center hides its outline
     * (spec §4, "放置物存在时不渲染"). An equal center is an equal chunk, so this layer's own real
     * records are the whole occupancy test. No copy and no per-call set — the render walk stays
     * allocation-free. The visitor must not mutate the layer.
     */
    public void forEachRenderableOutline(Consumer<PlacementOutline> action) {
        for (PlacementOutline outline : this.outlines) {
            if (!occupied(outline.center())) {
                action.accept(outline);
            }
        }
    }

    private boolean occupied(PlacementPos center) {
        for (Placement placement : this.placements) {
            if (placement.center().equals(center)) {
                return true;
            }
        }
        return false;
    }

    /** Block-only view of the real placements for block placement rules and their tests. */
    public List<BlockPlacement> blockSnapshot() {
        List<BlockPlacement> blocks = new ArrayList<>(this.placements.size());
        for (Placement placement : this.placements) {
            if (placement instanceof BlockPlacement block) {
                blocks.add(block);
            }
        }
        return List.copyOf(blocks);
    }

    /** Visits the real placements in insertion order without copying; the visitor must not mutate it. */
    public void forEach(Consumer<Placement> action) {
        for (Placement placement : this.placements) {
            action.accept(placement);
        }
    }
}

package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementGeometryUpgradePayload;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTargeting;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Client main-thread background upgrader for legacy placement geometry snapshots: every
 * {@link #SCAN_INTERVAL_TICKS} ticks it walks loaded {@link LevelChunk}s around the player and
 * re-measures at most a small batch of {@link ItemPlacement}s whose geometry is missing or carries an older
 * revision, sending each upgraded snapshot once to the server. Each original is attempted at most once per
 * session (and per resource-reload cycle) so custom-rendered (BEWLR) or unmeasurable models never trigger
 * repeated measurement or network storms. Selected or mid-drag records are skipped without consuming their
 * attempt so a replacement never interrupts a gesture. Candidates outside block interaction reach are
 * likewise skipped without consuming an attempt, and only valid current-revision measurements are sent.
 * The decision core is plain values so unit tests run without a live client.
 */
public final class PlacementGeometryUpgrader {
    static final int SCAN_INTERVAL_TICKS = 20;
    static final int MAX_SENDS_PER_SCAN = 8;
    static final int SCAN_CHUNK_RADIUS = 4;

    private static final Core CORE = new Core();
    private static @Nullable ClientLevel trackedLevel;

    private PlacementGeometryUpgrader() {}

    public static void tick(Minecraft minecraft) {
        if (!minecraft.isSameThread()) {
            return;
        }
        ClientLevel level = minecraft.level;
        if (level == null || minecraft.player == null) {
            reset();
            return;
        }
        if (level != trackedLevel) {
            CORE.reset();
            trackedLevel = level;
        }
        if (!CORE.dueTick()) {
            return;
        }
        List<ItemPlacement> candidates = new ArrayList<>();
        ChunkPos centerChunk = minecraft.player.chunkPosition();
        for (int dx = -SCAN_CHUNK_RADIUS; dx <= SCAN_CHUNK_RADIUS; dx++) {
            for (int dz = -SCAN_CHUNK_RADIUS; dz <= SCAN_CHUNK_RADIUS; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunk(
                        centerChunk.x + dx, centerChunk.z + dz, false);
                if (chunk == null) {
                    continue;
                }
                PlacementStorage.existing(chunk).ifPresent(storage -> storage.forEach(placement -> {
                    if (placement instanceof ItemPlacement item) {
                        candidates.add(item);
                    }
                }));
            }
        }
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        Vec3 eye = minecraft.player.getEyePosition();
        double blockInteractionRange = minecraft.player.blockInteractionRange();
        CORE.upgradeBatch(
                candidates,
                selection.selected(),
                selection.suppressed(),
                MAX_SENDS_PER_SCAN,
                item -> PlacementTargeting.withinReach(eye, blockInteractionRange, item.center()),
                item -> ItemModelEngine.measure(item.stack(), level),
                (original, geometry) -> PacketDistributor.sendToServer(
                        new PlacementGeometryUpgradePayload(original, geometry)));
    }

    public static void reset() {
        CORE.reset();
        trackedLevel = null;
    }

    static boolean needsUpgrade(@Nullable ItemPlacement placement) {
        if (placement == null) {
            return false;
        }
        ItemGeometry geometry = placement.geometry();
        return geometry == null || geometry.revision() < ItemGeometry.CURRENT_REVISION;
    }

    /** Session-scoped attempt dedup and scan pacing; never reached from section workers. */
    static final class Core {
        private final Set<ItemPlacement> attempted = new HashSet<>();
        private int tickCounter;

        boolean dueTick() {
            this.tickCounter++;
            if (this.tickCounter < SCAN_INTERVAL_TICKS) {
                return false;
            }
            this.tickCounter = 0;
            return true;
        }

        boolean shouldAttempt(
                ItemPlacement candidate, @Nullable Placement selected, @Nullable Placement suppressed) {
            return needsUpgrade(candidate)
                    && !candidate.equals(selected)
                    && !candidate.equals(suppressed)
                    && !this.attempted.contains(candidate);
        }

        /** Marks each chosen reachable original attempted before measuring; returns how many were attempted. */
        int upgradeBatch(
                List<ItemPlacement> candidates,
                @Nullable Placement selected,
                @Nullable Placement suppressed,
                int limit,
                Function<ItemPlacement, ItemGeometry> measurer,
                BiConsumer<ItemPlacement, ItemGeometry> sender) {
            return upgradeBatch(candidates, selected, suppressed, limit, item -> true, measurer, sender);
        }

        int upgradeBatch(
                List<ItemPlacement> candidates,
                @Nullable Placement selected,
                @Nullable Placement suppressed,
                int limit,
                Predicate<ItemPlacement> reachable,
                Function<ItemPlacement, ItemGeometry> measurer,
                BiConsumer<ItemPlacement, ItemGeometry> sender) {
            int attemptedNow = 0;
            for (ItemPlacement candidate : candidates) {
                if (attemptedNow >= limit) {
                    break;
                }
                if (!reachable.test(candidate) || !shouldAttempt(candidate, selected, suppressed)) {
                    continue;
                }
                this.attempted.add(candidate);
                attemptedNow++;
                ItemGeometry measured = measurer.apply(candidate);
                if (measured != null
                        && measured.isValid()
                        && measured.revision() == ItemGeometry.CURRENT_REVISION) {
                    sender.accept(candidate, measured);
                }
            }
            return attemptedNow;
        }

        void reset() {
            this.attempted.clear();
            this.tickCounter = 0;
        }
    }
}

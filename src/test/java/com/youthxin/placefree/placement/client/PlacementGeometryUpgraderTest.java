package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PlacementGeometryUpgraderTest {
    private record Sent(ItemPlacement original, ItemGeometry geometry) {}

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void needsUpgradeMatchesMissingOrOlderRevisionOnly() {
        assertFalse(PlacementGeometryUpgrader.needsUpgrade(null));
        assertTrue(PlacementGeometryUpgrader.needsUpgrade(legacyItem(0)));
        assertTrue(PlacementGeometryUpgrader.needsUpgrade(itemWithRevision(1, ItemGeometry.LEGACY_REVISION)));
        assertFalse(PlacementGeometryUpgrader.needsUpgrade(itemWithRevision(2, ItemGeometry.CURRENT_REVISION)));
    }

    @Test
    void batchMeasuresAndSendsOnlyUpgradeCandidates() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        ItemPlacement missing = legacyItem(0);
        ItemPlacement oldRevision = itemWithRevision(1, ItemGeometry.LEGACY_REVISION);
        ItemPlacement current = itemWithRevision(2, ItemGeometry.CURRENT_REVISION);
        List<ItemPlacement> measured = new ArrayList<>();
        List<Sent> sent = new ArrayList<>();
        ItemGeometry fresh = new ItemGeometry(new Vec3(0.4, 0.3, 0.2), 1.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);

        int attempts = core.upgradeBatch(
                List.of(missing, current, oldRevision), null, null, 8,
                item -> {
                    measured.add(item);
                    return fresh;
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));

        assertEquals(2, attempts);
        assertEquals(List.of(missing, oldRevision), measured);
        assertEquals(List.of(
                new Sent(missing, fresh), new Sent(oldRevision, fresh)), sent);
        assertFalse(core.shouldAttempt(missing, null, null));
    }

    @Test
    void failedMeasureIsAttemptedAtMostOncePerSessionUntilReset() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        ItemPlacement bewlr = legacyItem(0);
        ItemPlacement normal = legacyItem(1);
        List<ItemPlacement> measured = new ArrayList<>();
        List<Sent> sent = new ArrayList<>();

        for (int scan = 0; scan < 5; scan++) {
            core.upgradeBatch(
                    List.of(bewlr, normal), null, null, 8,
                    item -> {
                        measured.add(item);
                        return item == bewlr ? null
                                : new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F)
                                        .withRevision(ItemGeometry.CURRENT_REVISION);
                    },
                    (original, geometry) -> sent.add(new Sent(original, geometry)));
        }

        assertEquals(List.of(bewlr, normal), measured);
        assertEquals(1, sent.size());
        assertEquals(normal, sent.get(0).original());

        core.reset();
        core.upgradeBatch(
                List.of(bewlr), null, null, 8,
                item -> {
                    measured.add(item);
                    return null;
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));
        assertEquals(List.of(bewlr, normal, bewlr), measured);
    }

    @Test
    void perScanLimitBoundsAttemptsAndSendsWithoutStarvingLaterCandidates() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        List<ItemPlacement> candidates = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            candidates.add(legacyItem(i));
        }
        List<ItemPlacement> measured = new ArrayList<>();
        List<Sent> sent = new ArrayList<>();
        int limit = 2;

        int firstAttempts = core.upgradeBatch(
                candidates, null, null, limit,
                item -> {
                    measured.add(item);
                    // First candidate behaves like an unsupported/BEWLR model: measured once, never sent.
                    return item.equals(legacyItem(0)) ? null
                            : new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F)
                                    .withRevision(ItemGeometry.CURRENT_REVISION);
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));
        assertEquals(limit, firstAttempts);
        assertTrue(measured.size() <= limit);
        assertTrue(sent.size() <= limit);
        assertEquals(List.of(legacyItem(0), legacyItem(1)), measured);

        int totalAttempts = firstAttempts;
        for (int scan = 0; scan < 4; scan++) {
            totalAttempts += core.upgradeBatch(
                    candidates, null, null, limit,
                    item -> {
                        measured.add(item);
                        return new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F)
                                .withRevision(ItemGeometry.CURRENT_REVISION);
                    },
                    (original, geometry) -> sent.add(new Sent(original, geometry)));
        }

        assertEquals(6, totalAttempts);
        assertEquals(candidates, measured);
        assertEquals(5, sent.size());
    }

    @Test
    void duplicatesWithinAndAcrossScansAreAttemptedOnce() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        ItemPlacement candidate = legacyItem(3);
        List<ItemPlacement> measured = new ArrayList<>();
        List<Sent> sent = new ArrayList<>();

        core.upgradeBatch(
                List.of(candidate, legacyItem(3), candidate), null, null, 8,
                item -> {
                    measured.add(item);
                    return new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F)
                            .withRevision(ItemGeometry.CURRENT_REVISION);
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));

        assertEquals(List.of(candidate), measured);
        assertEquals(1, sent.size());
    }

    @Test
    void selectedAndSuppressedRecordsAreSkippedWithoutBurningTheirAttempt() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        ItemPlacement selected = legacyItem(0);
        ItemPlacement suppressed = legacyItem(1);
        ItemPlacement other = legacyItem(2);
        List<ItemPlacement> measured = new ArrayList<>();
        List<Sent> sent = new ArrayList<>();

        core.upgradeBatch(
                List.of(selected, suppressed, other), selected, suppressed, 8,
                item -> {
                    measured.add(item);
                    return new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F)
                            .withRevision(ItemGeometry.CURRENT_REVISION);
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));
        assertEquals(List.of(other), measured);
        assertTrue(core.shouldAttempt(selected, null, null));
        assertTrue(core.shouldAttempt(suppressed, null, null));

        core.upgradeBatch(
                List.of(selected, suppressed), null, null, 8,
                item -> {
                    measured.add(item);
                    return new ItemGeometry(new Vec3(0.2, 0.2, 0.2), 1.0F)
                            .withRevision(ItemGeometry.CURRENT_REVISION);
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));
        assertEquals(List.of(other, selected, suppressed), measured);
        assertFalse(core.shouldAttempt(selected, null, null));
        assertFalse(core.shouldAttempt(suppressed, null, null));
    }

    @Test
    void replacementWithCurrentGeometryStopsMatching() {
        ItemPlacement original = itemWithRevision(0, ItemGeometry.LEGACY_REVISION);
        ItemPlacement replacement = new ItemPlacement(
                original.center(), original.stack(), original.transform(),
                original.geometry().withRevision(ItemGeometry.CURRENT_REVISION), original.rememberOutline());

        assertTrue(PlacementGeometryUpgrader.needsUpgrade(original));
        assertFalse(PlacementGeometryUpgrader.needsUpgrade(replacement));
    }

    @Test
    void dueTickScansAtLowFrequencyAndResetRestartsInterval() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        for (int tick = 1; tick < PlacementGeometryUpgrader.SCAN_INTERVAL_TICKS; tick++) {
            assertFalse(core.dueTick());
        }
        assertTrue(core.dueTick());
        assertFalse(core.dueTick());

        for (int tick = 1; tick < PlacementGeometryUpgrader.SCAN_INTERVAL_TICKS; tick++) {
            core.dueTick();
        }
        core.reset();
        for (int tick = 1; tick < PlacementGeometryUpgrader.SCAN_INTERVAL_TICKS; tick++) {
            assertFalse(core.dueTick());
        }
        assertTrue(core.dueTick());
    }

    @Test
    void outOfReachCandidatesDoNotBurnAttemptsAndRecoverWhenInReach() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        ItemPlacement near = legacyItem(4);
        ItemPlacement far = legacyItem(40);
        double range = 4.5;
        Vec3 initialEye = new Vec3(0.0, 1.0, 0.0);
        List<ItemPlacement> measured = new ArrayList<>();
        List<Sent> sent = new ArrayList<>();
        ItemGeometry fresh = new ItemGeometry(new Vec3(0.4, 0.3, 0.2), 1.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);

        int firstAttempts = core.upgradeBatch(
                List.of(far, near), null, null, 1,
                item -> PlacementTargeting.withinReach(initialEye, range, item.center()),
                item -> {
                    measured.add(item);
                    return fresh;
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));

        assertEquals(1, firstAttempts);
        assertEquals(List.of(near), measured);
        assertEquals(List.of(new Sent(near, fresh)), sent);
        assertTrue(core.shouldAttempt(far, null, null));

        Vec3 closerEye = new Vec3(8.0, 1.0, 0.0);
        int secondAttempts = core.upgradeBatch(
                List.of(far), null, null, 8,
                item -> PlacementTargeting.withinReach(closerEye, range, item.center()),
                item -> {
                    measured.add(item);
                    return fresh;
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));

        assertEquals(1, secondAttempts);
        assertEquals(List.of(near, far), measured);
        assertEquals(List.of(new Sent(near, fresh), new Sent(far, fresh)), sent);
        assertFalse(core.shouldAttempt(far, null, null));
    }

    @Test
    void invalidOrNonCurrentMeasuredGeometryIsNotSent() {
        PlacementGeometryUpgrader.Core core = new PlacementGeometryUpgrader.Core();
        ItemPlacement invalid = legacyItem(0);
        ItemPlacement oldRevision = legacyItem(1);
        ItemPlacement valid = legacyItem(2);
        ItemGeometry invalidCurrent = new ItemGeometry(
                new Vec3(0.0, 0.3, 0.3), 1.0F, List.of(), ItemGeometry.CURRENT_REVISION);
        ItemGeometry stale = new ItemGeometry(
                new Vec3(0.3, 0.3, 0.3), 1.0F, List.of(), ItemGeometry.LEGACY_REVISION);
        ItemGeometry current = stale.withRevision(ItemGeometry.CURRENT_REVISION);
        assertFalse(invalidCurrent.isValid());
        assertTrue(stale.isValid());

        List<ItemPlacement> measured = new ArrayList<>();
        List<Sent> sent = new ArrayList<>();
        int attempts = core.upgradeBatch(
                List.of(invalid, oldRevision, valid), null, null, 8,
                item -> true,
                item -> {
                    measured.add(item);
                    if (item.equals(invalid)) {
                        return invalidCurrent;
                    }
                    return item.equals(oldRevision) ? stale : current;
                },
                (original, geometry) -> sent.add(new Sent(original, geometry)));

        assertEquals(3, attempts);
        assertEquals(List.of(invalid, oldRevision, valid), measured);
        assertEquals(List.of(new Sent(valid, current)), sent);
    }

    private static ItemPlacement legacyItem(int x) {
        return new ItemPlacement(new PlacementPos(x * 16, 64, 0), new ItemStack(Items.DIAMOND_SWORD));
    }

    private static ItemPlacement itemWithRevision(int x, int revision) {
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.3, 0.3, 0.3), 1.0F, List.of(), revision);
        return new ItemPlacement(
                new PlacementPos(x * 16, 64, 0), new ItemStack(Items.DIAMOND_SWORD),
                PlacementTransform.IDENTITY, geometry);
    }
}

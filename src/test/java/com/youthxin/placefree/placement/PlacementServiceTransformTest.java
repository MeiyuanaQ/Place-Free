package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Headless trust boundary of the selection transform write-back
 * ({@link PlacementService#transformedRecord} and {@link PlacementService#withinTransformReach}): finite
 * rotations snap to the half-degree grid and finite scales snap to the 0.05 grid clamped to the
 * form's range, the requested 1/64 center is kept verbatim after the reach gate, content is
 * rebuilt from the stored record, non-finite values are rejected, and the reach gate compares
 * both eye-to-center distances against the interaction range.
 */
class PlacementServiceTransformTest {
    private static final PlacementPos STORED_CENTER = new PlacementPos(192, 1028, -288);
    private static final ItemGeometry GEOMETRY = new ItemGeometry(new Vec3(0.25, 0.25, 0.25), 1.0F / 16.0F);
    private static final int UNIT = PlacementPos.UNITS_PER_BLOCK;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    private static ItemPlacement storedItem() {
        return new ItemPlacement(STORED_CENTER, new ItemStack(Items.APPLE, 3), PlacementTransform.IDENTITY, GEOMETRY);
    }

    private static BlockPlacement storedBlock() {
        return new BlockPlacement(STORED_CENTER, Blocks.STONE.defaultBlockState());
    }

    private static Optional<Placement> transform(Placement stored, PlacementPos center, PlacementTransform transform) {
        return PlacementService.transformedRecord(stored, new PlacementTransformPayload(stored, center, transform));
    }

    @Test
    void rotationSnapsToTheHalfDegreeGrid() {
        Optional<Placement> rebuilt = transform(storedItem(), STORED_CENTER,
                new PlacementTransform(new PlacementRotation(10.25F, 370.75F, -30.75F), 1.0F));
        assertTrue(rebuilt.isPresent(), "a finite transform is accepted");
        assertEquals(new PlacementRotation(10.5F, 11.0F, 329.5F), rebuilt.get().transform().rotation(),
                "finite angles normalize to [0,360) and round half-up to 0.5 degree");
        Optional<Placement> preserved = transform(storedItem(), STORED_CENTER,
                new PlacementTransform(new PlacementRotation(7.5F, 22.5F, 1.0F), 1.0F));
        assertEquals(new PlacementRotation(7.5F, 22.5F, 1.0F),
                preserved.orElseThrow().transform().rotation(),
                "normal and fine wheel rotations pass through unchanged");
        Optional<Placement> wrapped = transform(storedItem(), STORED_CENTER,
                new PlacementTransform(new PlacementRotation(359.9F, 0.0F, 0.0F), 1.0F));
        assertEquals(PlacementRotation.IDENTITY, wrapped.orElseThrow().transform().rotation(),
                "an angle snapping up to 360 wraps back to zero");
    }

    @Test
    void scaleSnapsToTheFiveHundredthGridAndClampsByForm() {
        assertEquals(1.35F, transform(storedItem(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 1.37F)).orElseThrow().transform().scale());
        assertEquals(0.55F, transform(storedItem(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 0.55F)).orElseThrow().transform().scale());
        assertEquals(0.95F, transform(storedBlock(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 0.95F)).orElseThrow().transform().scale());
        assertEquals(2.0F, transform(storedItem(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 3.0F)).orElseThrow().transform().scale());
        assertEquals(0.25F, transform(storedItem(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 0.1F)).orElseThrow().transform().scale());
        assertEquals(0.8F, transform(storedBlock(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 0.8F)).orElseThrow().transform().scale());
        assertEquals(1.5F, transform(storedBlock(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 3.0F)).orElseThrow().transform().scale());
        assertEquals(0.25F, transform(storedBlock(), STORED_CENTER,
                new PlacementTransform(PlacementRotation.IDENTITY, 0.1F)).orElseThrow().transform().scale());
    }

    @Test
    void targetCenterIsKeptVerbatimBeforeTheReachGate() {
        PlacementPos diagonal = new PlacementPos(
                STORED_CENTER.x() + UNIT, STORED_CENTER.y() + UNIT, STORED_CENTER.z() - UNIT);
        assertEquals(diagonal, transform(storedItem(), diagonal, PlacementTransform.IDENTITY).orElseThrow().center(),
                "a one-cell diagonal move is kept exactly");
        // The pure record sanitizer never clamps or wraps position; transform rejects reach first.
        PlacementPos farX = new PlacementPos(STORED_CENTER.x() + 3 * UNIT, STORED_CENTER.y(), STORED_CENTER.z());
        assertEquals(farX, transform(storedItem(), farX, PlacementTransform.IDENTITY).orElseThrow().center(),
                "+3 blocks is kept verbatim by sanitization");
        PlacementPos farMixed = new PlacementPos(
                STORED_CENTER.x() - 40 * UNIT, STORED_CENTER.y() + 7 * UNIT, STORED_CENTER.z() - 9 * UNIT);
        assertEquals(farMixed, transform(storedBlock(), farMixed, PlacementTransform.IDENTITY).orElseThrow().center(),
                "a far mixed-axis target is kept verbatim for blocks too");
    }

    @Test
    void contentIsRebuiltFromTheStoredRecordNeverTheWire() {
        ItemPlacement stored = storedItem();
        ItemPlacement forged = new ItemPlacement(
                STORED_CENTER, new ItemStack(Items.DIAMOND, 64), PlacementTransform.IDENTITY);
        Optional<Placement> rebuilt = PlacementService.transformedRecord(
                stored, new PlacementTransformPayload(forged, STORED_CENTER, PlacementTransform.IDENTITY));
        assertTrue(rebuilt.isPresent());
        ItemPlacement record = (ItemPlacement) rebuilt.get();
        assertEquals(3, record.count(), "the stored count survives, never the wire's");
        assertTrue(ItemStack.isSameItemSameComponents(stored.stack(), record.stack()));
        assertEquals(GEOMETRY, record.geometry(), "the stored geometry snapshot is reused");
        BlockPlacement block = storedBlock();
        Optional<Placement> rebuiltBlock = transform(block, STORED_CENTER,
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 0.75F));
        assertEquals(block.state(), ((BlockPlacement) rebuiltBlock.orElseThrow()).state(),
                "the stored block state is reused");
    }

    @Test
    void blockTransformKeepsStoredSnapshotAndIgnoresWireContent() {
        net.minecraft.nbt.CompoundTag storedContent = new net.minecraft.nbt.CompoundTag();
        storedContent.putString("Source", "stored");
        BlockPlacement stored = new BlockPlacement(
                STORED_CENTER, Blocks.CHEST.defaultBlockState(), PlacementTransform.IDENTITY, true, storedContent);
        net.minecraft.nbt.CompoundTag forgedContent = new net.minecraft.nbt.CompoundTag();
        forgedContent.putString("Source", "wire");
        BlockPlacement forged = new BlockPlacement(
                STORED_CENTER, Blocks.CHEST.defaultBlockState(), PlacementTransform.IDENTITY, false, forgedContent);
        PlacementPos target = new PlacementPos(STORED_CENTER.x() + UNIT, STORED_CENTER.y(), STORED_CENTER.z());
        PlacementTransform pose = new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 0.75F);

        BlockPlacement rebuilt = (BlockPlacement) PlacementService.transformedRecord(
                        stored, new PlacementTransformPayload(forged, target, pose))
                .orElseThrow();

        assertEquals(target, rebuilt.center());
        assertEquals(pose, rebuilt.transform());
        assertEquals(stored.state(), rebuilt.state());
        assertTrue(rebuilt.rememberOutline());
        assertEquals(storedContent, rebuilt.blockEntityData());
        forgedContent.putString("Source", "mutated");
        assertEquals(storedContent, rebuilt.blockEntityData());
    }

    @Test
    void nonFiniteRotationIsRejected() {
        for (PlacementRotation bad : new PlacementRotation[] {
                new PlacementRotation(Float.NaN, 0.0F, 0.0F),
                new PlacementRotation(0.0F, Float.POSITIVE_INFINITY, 0.0F),
                new PlacementRotation(0.0F, 0.0F, Float.NEGATIVE_INFINITY)}) {
            assertTrue(transform(storedItem(), STORED_CENTER, new PlacementTransform(bad, 1.0F)).isEmpty());
        }
    }

    @Test
    void oldGeometryOriginalMatchesTransformLookupAndKeepsStoredGeometry() {
        ItemGeometry oldGeometry = new ItemGeometry(new Vec3(0.4, 0.4, 0.2), 1.0F / 16.0F)
                .withRevision(ItemGeometry.LEGACY_REVISION);
        ItemGeometry storedGeometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F)
                .withRevision(ItemGeometry.CURRENT_REVISION);
        ItemPlacement stored = new ItemPlacement(
                STORED_CENTER, new ItemStack(Items.APPLE, 3), PlacementTransform.IDENTITY, storedGeometry, true);
        ItemPlacement staleGeometryOriginal = new ItemPlacement(
                STORED_CENTER, new ItemStack(Items.APPLE, 3), PlacementTransform.IDENTITY, oldGeometry, true);
        ItemPlacement nullGeometryOriginal = new ItemPlacement(
                STORED_CENTER, new ItemStack(Items.APPLE, 3), PlacementTransform.IDENTITY, null, true);
        PlacementPos target = new PlacementPos(STORED_CENTER.x() + UNIT, STORED_CENTER.y(), STORED_CENTER.z());
        PlacementTransform requested = new PlacementTransform(new PlacementRotation(0.0F, 30.0F, 0.0F), 1.25F);

        for (ItemPlacement original : new ItemPlacement[] {staleGeometryOriginal, nullGeometryOriginal}) {
            PlacementTransformPayload payload = new PlacementTransformPayload(original, target, requested);
            Placement matched = PlacementService.findTransformMatch(java.util.List.of(stored), original);
            assertEquals(stored, matched, "geometry snapshot drift must not reject a matching transform CAS");
            Placement rebuilt = PlacementService.transformedRecord(matched, payload).orElseThrow();
            ItemPlacement rebuiltItem = (ItemPlacement) rebuilt;
            assertEquals(storedGeometry, rebuiltItem.geometry(),
                    "transform write-back preserves the stored latest geometry, never the wire's old one");
            assertEquals(target, rebuiltItem.center());
            assertEquals(requested, rebuiltItem.transform());
            assertTrue(rebuiltItem.rememberOutline());

            ItemPlacement movedStored = new ItemPlacement(
                    rebuiltItem.center(), stored.stack(), rebuiltItem.transform(), storedGeometry, true);
            assertNull(PlacementService.findTransformMatch(java.util.List.of(movedStored), original),
                    "replaying an already-consumed transform original still fails CAS");
        }
    }

    @Test
    void transformLookupStillRejectsForgedStableIdentityTransformOrMarker() {
        ItemPlacement stored = new ItemPlacement(
                STORED_CENTER, new ItemStack(Items.APPLE, 3),
                new PlacementTransform(new PlacementRotation(10.0F, 20.0F, 30.0F), 1.0F),
                GEOMETRY, true);
        List<Placement> candidates = List.of(stored);

        List<Placement> rejectedOriginals = List.of(
                new ItemPlacement(stored.center(), new ItemStack(Items.DIAMOND, 3), stored.transform(), null, true),
                new ItemPlacement(stored.center(), new ItemStack(Items.APPLE, 1), stored.transform(), null, true),
                new ItemPlacement(new PlacementPos(STORED_CENTER.x() + 1, STORED_CENTER.y(), STORED_CENTER.z()),
                        stored.stack(), stored.transform(), null, true),
                new ItemPlacement(stored.center(), stored.stack(), PlacementTransform.IDENTITY, null, true),
                new ItemPlacement(stored.center(), stored.stack(), stored.transform(), null, false),
                new BlockPlacement(stored.center(), Blocks.STONE.defaultBlockState(), stored.transform(), true));

        for (Placement forged : rejectedOriginals) {
            assertNull(PlacementService.findTransformMatch(candidates, forged),
                    "forged identity/transform original must fail transform CAS: " + forged);
        }

        BlockPlacement storedBlock = storedBlock();
        assertEquals(storedBlock, PlacementService.findTransformMatch(List.of(storedBlock), storedBlock),
                "block records still match their exact transform CAS identity");
        assertNull(PlacementService.findTransformMatch(List.of(storedBlock), new BlockPlacement(
                storedBlock.center(), Blocks.STONE.defaultBlockState(), PlacementTransform.IDENTITY, true)),
                "block transform mismatch is rejected");
    }

    @Test
    void nonFiniteScaleIsRejected() {
        for (float scale : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertTrue(transform(storedItem(), STORED_CENTER,
                    new PlacementTransform(PlacementRotation.IDENTITY, scale)).isEmpty());
        }
    }

    private static boolean transformReach(Vec3 eye, double range, PlacementPos target) {
        ItemPlacement stored = storedItem();
        return PlacementService.withinTransformReach(
                eye, range, new PlacementTransformPayload(stored, target, PlacementTransform.IDENTITY));
    }

    @Test
    void reachGateIsStrictEyeToCenterDistanceInsideTheRange() {
        Vec3 center = new Vec3(STORED_CENTER.blockX(), STORED_CENTER.blockY(), STORED_CENTER.blockZ());
        double range = 4.5;
        assertTrue(PlacementTargeting.withinReach(center, range, STORED_CENTER), "the eye on the center is in reach");
        assertTrue(PlacementTargeting.withinReach(center.add(range - 0.01, 0.0, 0.0), range, STORED_CENTER),
                "just inside the range is in reach");
        assertFalse(PlacementTargeting.withinReach(center.add(range, 0.0, 0.0), range, STORED_CENTER),
                "exactly at the range is out of reach, mirroring vanilla's strict comparison");
        assertFalse(PlacementTargeting.withinReach(center.add(0.0, range + 0.01, 0.0), range, STORED_CENTER),
                "beyond the range on any axis is out of reach");
        // Euclidean sphere, not a per-axis box: the diagonal shares the range budget.
        double inside = (range - 0.01) / Math.sqrt(3.0);
        assertTrue(PlacementTargeting.withinReach(center.add(inside, inside, inside), range, STORED_CENTER));
        double outside = (range + 0.01) / Math.sqrt(3.0);
        assertFalse(PlacementTargeting.withinReach(center.add(outside, outside, outside), range, STORED_CENTER));
    }

    @Test
    void transformReachGateChecksBothOriginalAndTargetCenters() {
        Vec3 eye = new Vec3(STORED_CENTER.blockX(), STORED_CENTER.blockY(), STORED_CENTER.blockZ());
        double range = 4.5;
        assertTrue(transformReach(eye, range, STORED_CENTER));
        assertTrue(transformReach(eye, range,
                new PlacementPos(STORED_CENTER.x() + (int) ((range - 0.01) * UNIT),
                        STORED_CENTER.y(), STORED_CENTER.z())));
        assertFalse(transformReach(eye, range,
                new PlacementPos(STORED_CENTER.x() + (int) (range * UNIT), STORED_CENTER.y(), STORED_CENTER.z())),
                "an in-reach original cannot move its target onto or beyond the boundary");

        Vec3 originalOutOfReachEye = eye.add(range, 0.0, 0.0);
        PlacementPos targetAtEye = new PlacementPos(
                STORED_CENTER.x() + (int) (range * UNIT), STORED_CENTER.y(), STORED_CENTER.z());
        assertTrue(PlacementTargeting.withinReach(originalOutOfReachEye, range, targetAtEye));
        assertFalse(transformReach(originalOutOfReachEye, range, targetAtEye),
                "an in-reach target cannot bypass an out-of-reach original");
    }
}

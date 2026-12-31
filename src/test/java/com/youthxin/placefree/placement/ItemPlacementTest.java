package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Item-form geometry: measured snapshots take precedence; without one, plain items use the thin
 * generated-model box and block items derive their box from the default block state.
 */
class ItemPlacementTest {
    @BeforeAll
    static void bootstrap() {
        // The plain-JVM bootstrap registers and freezes the vanilla registries (same sequence
        // as the wire payload tests, no syncing needed here because nothing is encoded).
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void itemBoxIsOneBlockSquareAndOneSixteenthThick() {
        PlacementShape.LocalBox box = ItemPlacement.ITEM_BOX;

        assertEquals(0.5, box.halfExtents().x);
        assertEquals(0.5, box.halfExtents().y);
        assertEquals(1.0 / 32.0, box.halfExtents().z);
        assertEquals(0.0, box.offset().x);
        assertEquals(0.0, box.offset().y);
        assertEquals(0.0, box.offset().z);
    }

    @Test
    void plainItemsKeepTheGeneratedModelBox() {
        ItemStack apple = new ItemStack(Items.APPLE);

        assertEquals(ItemPlacement.ITEM_BOX, ItemPlacement.boxFor(apple));
        assertEquals(ItemPlacement.ITEM_BOX,
                new ItemPlacement(new PlacementPos(0, 0, 0), apple).localBox());
    }

    @Test
    void fullCubeBlockItemsUseTheDefaultBlockShape() {
        ItemStack stone = new ItemStack(Items.STONE);

        assertEquals(PlacementShape.LocalBox.UNIT_CUBE, ItemPlacement.boxFor(stone));
        assertEquals(PlacementShape.LocalBox.UNIT_CUBE,
                new ItemPlacement(new PlacementPos(0, 0, 0), stone).localBox());
    }

    @Test
    void bottomSlabBoundsAreHalfHeightAndShiftedDown() {
        PlacementShape.LocalBox expected = new PlacementShape.LocalBox(
                new Vec3(0.5, 0.25, 0.5), new Vec3(0.0, -0.25, 0.0));
        ItemStack slab = new ItemStack(Items.OAK_SLAB);

        assertEquals(expected, ItemPlacement.boxFor(slab));
        assertEquals(expected, new ItemPlacement(new PlacementPos(0, 0, 0), slab).localBox());
    }

    @Test
    void dualEmptyBlockShapesFallBackToTheItemBox() {
        assertEquals(ItemPlacement.ITEM_BOX, ItemPlacement.boxFor(new ItemStack(Items.LIGHT)));
    }

    @Test
    void untransformedItemBoundsAreTheFlatBoxAroundTheAnchor() {
        AABB bounds = PlacementShape.of(
                new PlacementPos(0, 0, 0), PlacementTransform.IDENTITY, ItemPlacement.ITEM_BOX)
                .bounds();

        // Anchor (0,0,0), half extents 0.5 x 0.5 x 1/32: x/y in [-0.5, 0.5], z in [-1/32, 1/32].
        assertEquals(-0.5, bounds.minX);
        assertEquals(0.5, bounds.maxX);
        assertEquals(-0.5, bounds.minY);
        assertEquals(0.5, bounds.maxY);
        assertEquals(-1.0 / 32.0, bounds.minZ);
        assertEquals(1.0 / 32.0, bounds.maxZ);
    }

    @Test
    void geometryIsTheLocalBoxAndInvalidSnapshotsBecomeNull() {
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.125, 0.05), 1.0F);

        assertEquals(new PlacementShape.LocalBox(new Vec3(0.25, 0.125, 0.05), Vec3.ZERO), geometry.box());
        ItemPlacement measured = new ItemPlacement(
                new PlacementPos(0, 0, 0), new ItemStack(Items.STONE), PlacementTransform.IDENTITY, geometry);
        assertEquals(geometry.box(), measured.localBox());

        ItemGeometry invalid = new ItemGeometry(new Vec3(0.0, 0.25, 0.25), 1.0F);
        assertNull(ItemGeometry.sanitize(invalid));
        assertNull(ItemGeometry.sanitize(null));
        assertSame(geometry, ItemGeometry.sanitize(geometry));
    }

    @Test
    void geometryScaleAndRotationBoundsAreHandComputed() {
        // Local half (0.25, 0.125, 0.05), yaw 90, scale 2: the X/Z halves swap after scaling,
        // giving world half (0.10, 0.25, 0.50) around the anchor (1,1,1).
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.125, 0.05), 1.0F);
        AABB bounds = PlacementShape.of(
                new PlacementPos(64, 64, 64),
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 2.0F),
                geometry.box())
                .bounds();

        assertEquals(0.90, bounds.minX, 1.0E-6);
        assertEquals(1.10, bounds.maxX, 1.0E-6);
        assertEquals(0.75, bounds.minY, 1.0E-6);
        assertEquals(1.25, bounds.maxY, 1.0E-6);
        assertEquals(0.50, bounds.minZ, 1.0E-6);
        assertEquals(1.50, bounds.maxZ, 1.0E-6);
    }

    @Test
    void validityBoundaries() {
        assertTrue(new ItemGeometry(new Vec3(0.5, 0.25, 0.01), 1.0F).isValid());
        assertTrue(new ItemGeometry(new Vec3(ItemGeometry.MAX_HALF_EXTENT, 0.25, 0.01), 1.0F).isValid());
        assertFalse(new ItemGeometry(new Vec3(0.0, 0.25, 0.25), 1.0F).isValid());
        assertFalse(new ItemGeometry(new Vec3(Double.NaN, 0.25, 0.25), 1.0F).isValid());
        assertFalse(new ItemGeometry(new Vec3(0.51, 0.25, 0.25), 1.0F).isValid());
        assertFalse(new ItemGeometry(new Vec3(0.25, 0.25, 0.25), 0.0F).isValid());
        assertFalse(new ItemGeometry(new Vec3(0.25, 0.25, 0.25), -1.0F).isValid());
        assertFalse(new ItemGeometry(new Vec3(0.25, 0.25, 0.25), 4.1F).isValid());
        assertFalse(new ItemGeometry(new Vec3(0.25, 0.25, 0.25), Float.NaN).isValid());
    }

    @Test
    void scaleAndRotationStayOnTheSameLocalBox() {
        AABB bounds = PlacementShape.of(
                new PlacementPos(64, 64, 64),
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 2.0F),
                ItemPlacement.ITEM_BOX)
                .bounds();

        // Anchor (1,1,1). Yaw 90 swaps the square X/Z extents; scale 2 makes the square 2 x 2
        // and keeps the thickness 2/16 = 0.125 (half 0.0625) on the rotated X axis. The float
        // quaternion leaves a sub-1e-6 residue, so compare within that tolerance.
        assertEquals(1.0 - 0.0625, bounds.minX, 1.0E-6);
        assertEquals(1.0 + 0.0625, bounds.maxX, 1.0E-6);
        assertEquals(0.0, bounds.minY, 1.0E-6);
        assertEquals(2.0, bounds.maxY, 1.0E-6);
        assertEquals(0.0, bounds.minZ, 1.0E-6);
        assertEquals(2.0, bounds.maxZ, 1.0E-6);
    }
}

package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PlacementPickOutlineGeometryTest {
    private static final double DELTA = 1.0E-4;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void emptyModelOutlineLeavesLocalBoxFallbackGeometry() {
        ItemPlacement legacy = new ItemPlacement(
                new PlacementPos(0, 0, 0), new ItemStack(Items.APPLE), PlacementTransform.IDENTITY,
                new ItemGeometry(new Vec3(0.2, 0.3, 0.25), 1.0F));
        assertTrue(ItemOutlineGeometry.EMPTY.isEmpty());
        assertEquals(new PlacementShape.LocalBox(new Vec3(0.2, 0.3, 0.25), Vec3.ZERO), legacy.localBox());

        ItemPlacement noGeometry = new ItemPlacement(
                new PlacementPos(0, 0, 0), new ItemStack(Items.APPLE), PlacementTransform.IDENTITY, null);
        assertEquals(ItemPlacement.ITEM_BOX, noGeometry.localBox());
    }

    @Test
    void blockOutlineBoxesContainsEveryVisualSubBoxInAnchorBasis() {
        BlockState multiBox = Blocks.OAK_FENCE.defaultBlockState()
                .setValue(FenceBlock.NORTH, true)
                .setValue(FenceBlock.EAST, true);
        List<AABB> shapeBoxes = multiBox.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs();
        assertTrue(shapeBoxes.size() > 1, "connected fence state must be multi-box for this test to be meaningful");

        List<AABB> outlineBoxes = PlacementOutlineRenderer.blockOutlineBoxes(multiBox);
        List<AABB> expected = shifted(shapeBoxes, -0.5, -0.5, -0.5);
        assertEquals(expected.size(), outlineBoxes.size());
        assertTrue(sameBoxes(expected, outlineBoxes));

        BlockPlacement placement = new BlockPlacement(
                new PlacementPos(0, 64 * PlacementPos.UNITS_PER_BLOCK, 0), multiBox);
        assertBlockClipHitsOutlineBoxes(placement, outlineBoxes);

        BlockState slab = Blocks.OAK_SLAB.defaultBlockState();
        List<AABB> slabBoxes = PlacementOutlineRenderer.blockOutlineBoxes(slab);
        assertEquals(1, slabBoxes.size());
        PlacementShape.LocalBox localBox = slab.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()
                ? PlacementShape.LocalBox.UNIT_CUBE : PlacementShape.LocalBox.of(slab);
        assertEquals(localBox.offset().y - localBox.halfExtents().y, slabBoxes.get(0).minY, DELTA);
        assertEquals(localBox.offset().y + localBox.halfExtents().y, slabBoxes.get(0).maxY, DELTA);
        assertEquals(-0.5, slabBoxes.get(0).minY, DELTA);
        assertEquals(0.0, slabBoxes.get(0).maxY, DELTA);
    }

    @Test
    void blockOutlineBoxesIncludesDerivedSecondPart() {
        BlockState foot = Blocks.RED_BED.defaultBlockState()
                .setValue(BedBlock.PART, BedPart.FOOT)
                .setValue(BedBlock.FACING, net.minecraft.core.Direction.EAST);
        PlacementShape.SecondPart second = PlacementShape.secondPart(foot);
        assertTrue(second != null && (second.offset().x != 0.0 || second.offset().z != 0.0),
                "bed foot derives an offset head part");

        List<AABB> outlineBoxes = PlacementOutlineRenderer.blockOutlineBoxes(foot);
        List<AABB> expected = shifted(
                foot.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs(), -0.5, -0.5, -0.5);
        expected.addAll(shifted(
                second.state().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs(),
                second.offset().x - 0.5, second.offset().y - 0.5, second.offset().z - 0.5));
        assertTrue(expected.size() >= 2);
        assertEquals(expected.size(), outlineBoxes.size());
        assertTrue(sameBoxes(expected, outlineBoxes));
        boolean extendsIntoSecondCell = outlineBoxes.stream().anyMatch(box -> box.maxX > 0.5 || box.maxZ > 0.5);
        assertTrue(extendsIntoSecondCell, "second part boxes are drawn beyond the anchor half block");

        BlockPlacement placement = new BlockPlacement(
                new PlacementPos(0, 64 * PlacementPos.UNITS_PER_BLOCK, 0), foot);
        assertBlockClipHitsOutlineBoxes(placement, outlineBoxes);
    }

    private static void assertBlockClipHitsOutlineBoxes(BlockPlacement placement, List<AABB> boxes) {
        PlacementShape shape = PlacementShape.of(placement);
        double cx = placement.center().blockX();
        double cy = placement.center().blockY();
        double cz = placement.center().blockZ();
        boolean anyHitInsideDrawnBoxes = false;
        for (AABB box : boxes) {
            double midX = cx + (box.minX + box.maxX) * 0.5;
            double midY = cy + (box.minY + box.maxY) * 0.5;
            double midZ = cz + (box.minZ + box.maxZ) * 0.5;
            Vec3 from = new Vec3(midX, midY + 3.0, midZ);
            Vec3 to = new Vec3(midX, midY - 3.0, midZ);
            var hit = shape.clip(from, to);
            if (hit.isEmpty()) {
                continue;
            }
            Vec3 localHit = hit.get().location().subtract(cx, cy, cz);
            for (AABB drawn : boxes) {
                if (containsWithTolerance(drawn, localHit)) {
                    anyHitInsideDrawnBoxes = true;
                    break;
                }
            }
        }
        assertTrue(anyHitInsideDrawnBoxes, "clip strikes on the drawn sub-boxes");
    }

    private static boolean containsWithTolerance(AABB box, Vec3 point) {
        double eps = 1.0E-5;
        return point.x >= box.minX - eps && point.x <= box.maxX + eps
                && point.y >= box.minY - eps && point.y <= box.maxY + eps
                && point.z >= box.minZ - eps && point.z <= box.maxZ + eps;
    }

    private static List<AABB> shifted(List<AABB> source, double dx, double dy, double dz) {
        List<AABB> out = new ArrayList<>();
        for (AABB box : source) {
            out.add(new AABB(box.minX + dx, box.minY + dy, box.minZ + dz,
                    box.maxX + dx, box.maxY + dy, box.maxZ + dz));
        }
        return out;
    }

    private static boolean sameBoxes(List<AABB> expected, List<AABB> actual) {
        if (expected.size() != actual.size()) {
            return false;
        }
        for (AABB a : expected) {
            boolean found = false;
            for (AABB b : actual) {
                if (Math.abs(a.minX - b.minX) < DELTA && Math.abs(a.minY - b.minY) < DELTA
                        && Math.abs(a.minZ - b.minZ) < DELTA && Math.abs(a.maxX - b.maxX) < DELTA
                        && Math.abs(a.maxY - b.maxY) < DELTA && Math.abs(a.maxZ - b.maxZ) < DELTA) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

}

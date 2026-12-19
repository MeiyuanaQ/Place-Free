package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pins the measured-item section draw ownership seam ({@code drawsMeasuredItem}): only the section
 * owning the placement's center may bake its measured geometry; halo sections must not draw it.
 */
class PlacementSectionRendererTest {
    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void measuredItemIsDrawnOnlyByItsCenterSection() {
        ItemPlacement measured = new ItemPlacement(
                new PlacementPos(0, 64 * PlacementPos.UNITS_PER_BLOCK, 0),
                new ItemStack(Items.APPLE),
                PlacementTransform.IDENTITY,
                new ItemGeometry(new Vec3(0.25, 0.25, 0.25), 1.0F / 16.0F));
        assertTrue(PlacementSectionRenderer.drawsMeasuredItem(measured, true),
                "the center section owns the measured geometry bake");
        assertFalse(PlacementSectionRenderer.drawsMeasuredItem(measured, false),
                "a halo section must not draw a measured item whose center it does not own");
    }

    @Test
    void legacyItemNeverEntersTheMeasuredDrawGate() {
        ItemPlacement legacy = new ItemPlacement(
                new PlacementPos(0, 64 * PlacementPos.UNITS_PER_BLOCK, 0), new ItemStack(Items.APPLE));
        assertFalse(PlacementSectionRenderer.drawsMeasuredItem(legacy, true));
        assertFalse(PlacementSectionRenderer.drawsMeasuredItem(legacy, false));
    }
}

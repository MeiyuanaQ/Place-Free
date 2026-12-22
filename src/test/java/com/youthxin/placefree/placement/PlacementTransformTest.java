package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

/**
 * Scale trust boundaries: finite scales snap to the 0.05 storage grid and clamp to the spec Q5
 * block range [0.25, 1.5] or item range [0.25, 2.0]; non-finite input falls back to 1. Every
 * expectation is hand-computed (steps = round(scale / 0.05), snapped = steps * 0.05, then clamp),
 * never recomputed from the production math.
 */
class PlacementTransformTest {
    @Test
    void onGridScalesPassThroughUnchanged() {
        // Every value is on the 0.05 storage grid and inside the block range.
        assertEquals(0.25F, PlacementTransform.sanitizeBlockScale(0.25F));
        assertEquals(0.5F, PlacementTransform.sanitizeBlockScale(0.5F));
        assertEquals(0.75F, PlacementTransform.sanitizeBlockScale(0.75F));
        assertEquals(1.0F, PlacementTransform.sanitizeBlockScale(1.0F));
        assertEquals(1.25F, PlacementTransform.sanitizeBlockScale(1.25F));
        assertEquals(1.5F, PlacementTransform.sanitizeBlockScale(1.5F));
    }

    @Test
    void offGridScalesSnapToTheNearestFiveHundredth() {
        // 0.4/0.05 = 8 and 0.6/0.05 = 12; 0.9/0.05 = 18.
        assertEquals(0.4F, PlacementTransform.sanitizeBlockScale(0.4F));
        assertEquals(0.6F, PlacementTransform.sanitizeBlockScale(0.6F));
        assertEquals(0.9F, PlacementTransform.sanitizeBlockScale(0.9F));
        // Exact half-step ties round half-up: 0.625 -> 0.65, 0.375 -> 0.4,
        // and 0.875 -> 0.9.
        assertEquals(0.65F, PlacementTransform.sanitizeBlockScale(0.625F));
        assertEquals(0.4F, PlacementTransform.sanitizeBlockScale(0.375F));
        assertEquals(0.9F, PlacementTransform.sanitizeBlockScale(0.875F));
        assertEquals(0.55F, PlacementTransform.sanitizeBlockScale(0.55F));
        assertEquals(0.95F, PlacementTransform.sanitizeBlockScale(0.95F));
    }

    @Test
    void outOfRangeScalesClampToTheBlockBounds() {
        // 0.2/0.05 = 4, so it snaps to 0.2 and clamps up; -3 also clamps to 0.25.
        assertEquals(0.25F, PlacementTransform.sanitizeBlockScale(0.2F));
        assertEquals(0.25F, PlacementTransform.sanitizeBlockScale(-3.0F));
        // 1.6/0.05 = 32, so it snaps to 1.6 and clamps down; 2.0 also clamps to 1.5.
        assertEquals(1.5F, PlacementTransform.sanitizeBlockScale(1.6F));
        assertEquals(1.5F, PlacementTransform.sanitizeBlockScale(2.0F));
        // Float.MAX_VALUE is finite: the snap stays finite in float math, so the clamp wins.
        assertEquals(1.5F, PlacementTransform.sanitizeBlockScale(Float.MAX_VALUE));
    }

    @Test
    void nonFiniteScalesFallBackToOne() {
        assertEquals(1.0F, PlacementTransform.sanitizeBlockScale(Float.NaN));
        assertEquals(1.0F, PlacementTransform.sanitizeBlockScale(Float.POSITIVE_INFINITY));
        assertEquals(1.0F, PlacementTransform.sanitizeBlockScale(Float.NEGATIVE_INFINITY));
    }

    @Test
    void itemScalesClampToTheWiderItemRange() {
        // 0.25/0.5/1.0/1.5/2.0 are on grid and inside [0.25, 2.0].
        assertEquals(0.25F, PlacementTransform.sanitizeItemScale(0.25F));
        assertEquals(0.5F, PlacementTransform.sanitizeItemScale(0.5F));
        assertEquals(1.0F, PlacementTransform.sanitizeItemScale(1.0F));
        assertEquals(1.5F, PlacementTransform.sanitizeItemScale(1.5F));
        assertEquals(2.0F, PlacementTransform.sanitizeItemScale(2.0F));
        // 0.2 snaps to 0.2 then clamps up; 2.25/3.0 clamp down to 2.0.
        assertEquals(0.25F, PlacementTransform.sanitizeItemScale(0.2F));
        assertEquals(2.0F, PlacementTransform.sanitizeItemScale(2.25F));
        assertEquals(2.0F, PlacementTransform.sanitizeItemScale(3.0F));
        // Non-finite input still falls back to 1 regardless of the range.
        assertEquals(1.0F, PlacementTransform.sanitizeItemScale(Float.NaN));
    }

    @Test
    void wireRoundtripCarriesRotationThenScale() {
        // Wire order: rotation x/y/z floats then the scale float; 15/30/45 and 0.75 are exact
        // in binary, so the decoded record equals the original field for field.
        PlacementTransform transform =
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        transform.write(buffer);
        buffer.readerIndex(0);
        assertEquals(transform, PlacementTransform.read(buffer));

        buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        PlacementTransform.IDENTITY.write(buffer);
        buffer.readerIndex(0);
        assertEquals(PlacementTransform.IDENTITY, PlacementTransform.read(buffer));
    }
}

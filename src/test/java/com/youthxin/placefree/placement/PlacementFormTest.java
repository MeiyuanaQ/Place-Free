package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Issue 14 form rules (spec Q24): the Alt+X toggle is its own inverse, non-BlockItems are always
 * item placements regardless of the global state, BlockItems follow it, and the server trust
 * boundary rejects a BLOCK request that does not match a held BlockItem.
 */
class PlacementFormTest {
    @Test
    void toggleFlipsBothWaysAndIsItsOwnInverse() {
        assertEquals(PlacementForm.ITEM, PlacementForm.BLOCK.toggled());
        assertEquals(PlacementForm.BLOCK, PlacementForm.ITEM.toggled());
        assertEquals(PlacementForm.BLOCK, PlacementForm.BLOCK.toggled().toggled());
        assertEquals(PlacementForm.ITEM, PlacementForm.ITEM.toggled().toggled());
    }

    @Test
    void nonBlockItemsAreAlwaysItemFormRegardlessOfTheGlobalState() {
        assertEquals(PlacementForm.ITEM, PlacementForm.forItem(false, PlacementForm.BLOCK));
        assertEquals(PlacementForm.ITEM, PlacementForm.forItem(false, PlacementForm.ITEM));
    }

    @Test
    void blockItemsFollowTheGlobalState() {
        assertEquals(PlacementForm.BLOCK, PlacementForm.forItem(true, PlacementForm.BLOCK));
        assertEquals(PlacementForm.ITEM, PlacementForm.forItem(true, PlacementForm.ITEM));
    }

    @Test
    void serverRejectsABlockRequestWithoutAHeldBlockItem() {
        assertFalse(PlacementForm.BLOCK.isCompatible(false));
        assertTrue(PlacementForm.BLOCK.isCompatible(true));
        assertTrue(PlacementForm.ITEM.isCompatible(false));
        assertTrue(PlacementForm.ITEM.isCompatible(true));
    }
}

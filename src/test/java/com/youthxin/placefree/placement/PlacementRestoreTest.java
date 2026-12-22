package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Matched-item outline restore (spec Q23, restore-display): the pure restore match keeps the
 * outline's center, form and transform and inherits its remembered marker; the off-field aim
 * region and the client restore gate are pure mappings; the C2S claim is a 3-varint center.
 * The server storage tail and every render path are covered by the Windows acceptance.
 */
class PlacementRestoreTest {
    private static final PlacementPos CENTER = new PlacementPos(8, 24, 8);
    private static final PlacementTransform TRANSFORM =
            new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 1.5F);

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void blockRestoreKeepsPoseAndInheritsRememberedMarker() {
        PlacementOutline remembered = new PlacementOutline(
                new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState(), TRANSFORM), true);
        Optional<Placement> restored = PlacementService.restoredRecord(remembered, new ItemStack(Items.STONE));
        assertTrue(restored.isPresent());
        BlockPlacement record = assertInstanceOf(BlockPlacement.class, restored.get());
        assertEquals(CENTER, record.center());
        assertEquals(Blocks.STONE.defaultBlockState(), record.state());
        assertEquals(TRANSFORM, record.transform());
        assertTrue(record.rememberOutline(), "a remembered outline restores a remembering record");

        PlacementOutline temporary = new PlacementOutline(
                new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState(), TRANSFORM), false);
        assertTrue(PlacementService.restoredRecord(temporary, new ItemStack(Items.STONE))
                .isPresent());
        assertFalse(PlacementService.restoredRecord(temporary, new ItemStack(Items.STONE))
                .orElseThrow().rememberOutline(), "a temporary outline restores a non-remembering record");
    }

    @Test
    void doubleSlabRestoreRebuildsOnlyTheSingleHeldSlab() {
        BlockState merged = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE);
        PlacementOutline outline = new PlacementOutline(
                new BlockPlacement(CENTER, merged, TRANSFORM), true);

        Optional<Placement> restored = PlacementService.restoredRecord(outline, new ItemStack(Items.OAK_SLAB));

        BlockPlacement record = assertInstanceOf(BlockPlacement.class, restored.orElseThrow());
        assertEquals(Blocks.OAK_SLAB.defaultBlockState(), record.state(),
                "one held slab must rebuild one ordinary slab, never the remembered double slab");
        assertEquals(TRANSFORM, record.transform());
    }

    @Test
    void evolvedCandleRestoreRebuildsOnlyOneCandle() {
        BlockState merged = Blocks.CANDLE.defaultBlockState()
                .setValue(CandleBlock.CANDLES, 4)
                .setValue(CandleBlock.LIT, true);
        PlacementOutline outline = new PlacementOutline(
                new BlockPlacement(CENTER, merged, TRANSFORM), true);

        BlockPlacement record = assertInstanceOf(BlockPlacement.class,
                PlacementService.restoredRecord(outline, new ItemStack(Items.CANDLE)).orElseThrow());

        assertEquals(Blocks.CANDLE.defaultBlockState(), record.state(),
                "one held candle must not restore the remembered count or lit state");
    }

    @Test
    void evolvedSeaPickleRestoreRebuildsOnlyOnePickle() {
        BlockState merged = Blocks.SEA_PICKLE.defaultBlockState().setValue(SeaPickleBlock.PICKLES, 4);
        PlacementOutline outline = new PlacementOutline(
                new BlockPlacement(CENTER, merged, TRANSFORM), true);

        BlockPlacement record = assertInstanceOf(BlockPlacement.class,
                PlacementService.restoredRecord(outline, new ItemStack(Items.SEA_PICKLE)).orElseThrow());

        assertEquals(Blocks.SEA_PICKLE.defaultBlockState(), record.state(),
                "one held sea pickle must rebuild one item's base state, never four pickles");
    }

    @Test
    void pottedFlowerPotOutlineRejectsSourcesThatCannotRebuildIt() {
        PlacementOutline outline = new PlacementOutline(
                new BlockPlacement(CENTER, Blocks.POTTED_POPPY.defaultBlockState(), TRANSFORM), true);

        assertTrue(PlacementService.restoredRecord(outline, new ItemStack(Items.FLOWER_POT)).isEmpty(),
                "an empty pot item cannot legitimately rebuild a potted flower");
        assertTrue(PlacementService.restoredRecord(outline, new ItemStack(Items.POPPY)).isEmpty(),
                "a flower alone cannot legitimately rebuild pot and flower");
        assertEquals(Blocks.POTTED_POPPY.defaultBlockState(),
                ((BlockPlacement) outline.content()).state(), "rejection must not mutate the outline");
    }

    @Test
    void blockRestoreRejectsMismatchedSources() {
        PlacementOutline outline = new PlacementOutline(
                new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState(), TRANSFORM), true);
        assertTrue(PlacementService.restoredRecord(outline, new ItemStack(Items.DIRT)).isEmpty(),
                "a different BlockItem is not the outline's block");
        assertTrue(PlacementService.restoredRecord(outline, new ItemStack(Items.APPLE)).isEmpty(),
                "a non-BlockItem never matches block content");
        assertTrue(PlacementService.restoredRecord(outline, ItemStack.EMPTY).isEmpty());
    }

    @Test
    void itemRestoreTakesTheWholeSourceStackAndKeepsGeometry() {
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.5, 0.5, 0.5), 1.0F);
        PlacementOutline outline = new PlacementOutline(
                new ItemPlacement(CENTER, new ItemStack(Items.STONE), TRANSFORM, geometry), true);
        assertEquals(1, ((ItemPlacement) outline.content()).count(),
                "the outline content is normalized to a single item");

        Optional<Placement> restored = PlacementService.restoredRecord(outline, new ItemStack(Items.STONE, 7));
        assertTrue(restored.isPresent());
        ItemPlacement record = assertInstanceOf(ItemPlacement.class, restored.get(),
                "a BlockItem against item content still restores the item record, never the global form toggle");
        assertEquals(7, record.count(), "the count comes from the current slot, not the outline content");
        assertEquals(CENTER, record.center());
        assertEquals(TRANSFORM, record.transform());
        assertEquals(geometry, record.geometry());
        assertTrue(record.rememberOutline());
    }

    @Test
    void itemRestoreRejectsMismatchedSources() {
        PlacementOutline outline = new PlacementOutline(
                new ItemPlacement(CENTER, new ItemStack(Items.STONE), TRANSFORM, null), true);
        assertTrue(PlacementService.restoredRecord(outline, new ItemStack(Items.APPLE)).isEmpty(),
                "a different item never matches");
        ItemStack renamed = new ItemStack(Items.STONE);
        renamed.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("named"));
        assertTrue(PlacementService.restoredRecord(outline, renamed).isEmpty(),
                "same item with a different component patch never matches");
        assertTrue(PlacementService.restoredRecord(outline, ItemStack.EMPTY).isEmpty());
    }

    @Test
    void regionCenterFallsBackFromRealTargetToVanillaHitToPlayer() {
        BlockPos playerPos = new BlockPos(3, 64, 3);
        BlockPos hitPos = new BlockPos(5, 65, 5);
        BlockHitResult hit = new BlockHitResult(new Vec3(5.5, 66.0, 5.5), Direction.UP, hitPos, false);
        assertEquals(hitPos, PlacementOutlineTargeting.regionCenter(null, hit, playerPos));

        PlacementTargeting.Target target = new PlacementTargeting.Target(
                new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState()),
                new Vec3(0.5, 2.0, 0.5), new Vec3(0.0, 1.0, 0.0), 1.0);
        assertEquals(CENTER.blockPos(), PlacementOutlineTargeting.regionCenter(target, hit, playerPos),
                "a targeted real placement's origin cell wins over the vanilla hit");

        assertEquals(playerPos, PlacementOutlineTargeting.regionCenter(null,
                BlockHitResult.miss(new Vec3(0.0, 0.0, 0.0), Direction.UP, hitPos), playerPos));
        assertEquals(playerPos, PlacementOutlineTargeting.regionCenter(null, null, playerPos));
    }

    @Test
    void regionMembershipIsTheChebyshevCellRule() {
        BlockPos region = new BlockPos(10, 64, 10);
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(12, 66, 12)),
                "the region's corner cell is inside");
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 64, 10)));
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(12, 64, 10)));
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 66, 10)));
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 64, 12)));
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(8, 64, 10)));
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 62, 10)));
        assertTrue(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 64, 8)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, cellCenter(13, 64, 10)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 67, 10)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 64, 13)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, cellCenter(7, 64, 10)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 61, 10)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, cellCenter(10, 64, 7)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, cellCenter(13, 67, 13)));
        // Fixed-point centers resolve to their origin cell, sub-cell offsets included.
        int unit = PlacementPos.UNITS_PER_BLOCK;
        assertTrue(PlacementOutlineTargeting.inRegion(region,
                new PlacementPos(12 * unit + unit - 1, 64 * unit + 1, 10 * unit + 7)));
        assertFalse(PlacementOutlineTargeting.inRegion(region, new PlacementPos(13 * unit, 64 * unit, 10 * unit)));
        assertTrue(PlacementOutlineTargeting.inRegion(region,
                new PlacementPos(8 * unit + unit - 1, 64 * unit + unit - 1, 10 * unit + unit - 1)));
    }

    @Test
    void restoreRequestMapsOnlyMatchingNonEmptySources() {
        PlacementOutline outline = new PlacementOutline(
                new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState(), TRANSFORM), true);
        PlacementOutlineTargeting.Target target = new PlacementOutlineTargeting.Target(
                outline, new Vec3(0.5, 2.0, 0.5), new Vec3(0.0, 1.0, 0.0), 1.0);
        Optional<PlacementRestoreRequestPayload> request =
                PlacementOutlineTargeting.restoreRequest(target, new ItemStack(Items.STONE));
        assertTrue(request.isPresent());
        assertEquals(CENTER, request.get().center());
        assertTrue(PlacementOutlineTargeting.restoreRequest(target, new ItemStack(Items.DIRT)).isEmpty());
        assertTrue(PlacementOutlineTargeting.restoreRequest(target, ItemStack.EMPTY).isEmpty());
        assertTrue(PlacementOutlineTargeting.restoreRequest(null, new ItemStack(Items.STONE)).isEmpty());
    }

    @Test
    void payloadIsAStableThreeVarintClaim() {
        PlacementRestoreRequestPayload payload =
                new PlacementRestoreRequestPayload(new PlacementPos(-123456, 2048, 987654));
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        PlacementRestoreRequestPayload.STREAM_CODEC.encode(buffer, payload);
        assertEquals(payload, PlacementRestoreRequestPayload.STREAM_CODEC.decode(buffer));
        assertEquals(0, buffer.readableBytes(), "the wire is exactly the three center varints");
        assertEquals("placefree:restore_outline", PlacementRestoreRequestPayload.TYPE.id().toString());
    }

    private static PlacementPos cellCenter(int x, int y, int z) {
        int unit = PlacementPos.UNITS_PER_BLOCK;
        int half = unit / 2;
        return new PlacementPos(x * unit + half, y * unit + half, z * unit + half);
    }
}

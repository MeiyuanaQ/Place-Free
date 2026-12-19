package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The mode-dependent server rules, headless. The free-placement whitelist
 * ({@link PlacementService#canFreePlace(GameType)}): creative and survival place; adventure and
 * spectator stay rejected. The matrix mirrors vanilla GameType.isBlockPlacingRestricted so the
 * client gate (synced game mode) and the server gate (abilities.mayBuild) can never drift apart.
 * {@link PlacementService#breakRoute} pins the shared START classification both break entries
 * use, and {@link PlacementCommit#consumeSource} is the post-commit consumption from the
 * authoritative source (both migrated from the retired session service/payload suites).
 *
 * <p>A real headless {@code Player} is infeasible under the sanctioned empty-LoadingModList
 * bootstrap: {@code DefaultAttributes.<clinit>} eagerly builds an {@code AttributeInstance} for
 * every living entity and dereferences the unbound {@code neoforge:swim_speed} DeferredHolder
 * (probe run 20261214T183433.028284Z-79196ca3, NullPointerException). The consumption matrix
 * therefore exercises the real {@link ItemStack#consume} survival branch through its null-entity
 * path plus the identity-guarded item shrink — never a boolean exemption replacing {@code consume}
 * (spec D). The creative instabuild exemption lives inside vanilla {@code consume} and the
 * main-hand isolation is structural (consumeSource only touches the passed source); both ride the
 * Windows acceptance and the CI gametest-smoke, like the other ServerLevel wiring.
 */
class PlacementServiceAccessTest {
    private static final PlacementPos CENTER = new PlacementPos(8, 8, 8);

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    private static BlockPlacement stone() {
        return new BlockPlacement(CENTER, Blocks.STONE.defaultBlockState());
    }

    @Test
    void freePlacementGameModes() {
        assertTrue(PlacementService.canFreePlace(GameType.CREATIVE), "creative must free-place");
        assertTrue(PlacementService.canFreePlace(GameType.SURVIVAL), "survival must free-place");
        assertFalse(PlacementService.canFreePlace(GameType.ADVENTURE), "adventure must stay rejected");
        assertFalse(PlacementService.canFreePlace(GameType.SPECTATOR), "spectator must stay rejected");
    }

    @Test
    void blockPlacementConsumesOneFromTheSource() {
        ItemStack source = new ItemStack(Items.STONE, 3);

        PlacementCommit.consumeSource(null, source, stone());

        assertEquals(2, source.getCount(), "a block placement consumes exactly one (survival)");
    }

    @Test
    void itemPlacementConsumesTheWholeStoredStack() {
        ItemStack apple = new ItemStack(Items.APPLE, 5);
        ItemPlacement item = new ItemPlacement(CENTER, apple);
        ItemStack source = apple.copy();

        PlacementCommit.consumeSource(null, source, item);

        assertTrue(source.isEmpty(), "an item placement takes the whole stored stack");
    }

    @Test
    void itemPlacementConsumesItsStoredCountNotTheSourceCount() {
        ItemStack source = new ItemStack(Items.APPLE, 5);
        ItemPlacement item = new ItemPlacement(CENTER, new ItemStack(Items.APPLE, 3));

        PlacementCommit.consumeSource(null, source, item);

        assertEquals(2, source.getCount(), "the shrink follows the placement count, not the source count");
    }

    @Test
    void mismatchedSourceIsNeverShrunk() {
        ItemPlacement item = new ItemPlacement(CENTER, new ItemStack(Items.APPLE, 5));
        ItemStack source = new ItemStack(Items.STONE, 3);

        PlacementCommit.consumeSource(null, source, item);

        assertEquals(3, source.getCount(), "a swapped source fails the identity guard and stays intact");
    }

    @Test
    void breakRouteClassifiesItemRetrieval() {
        ItemPlacement item = new ItemPlacement(
                new PlacementPos(8, 8, 8), new ItemStack(Items.STONE, 3), PlacementTransform.IDENTITY);
        assertEquals(PlacementService.BreakRoute.ITEM_RETRIEVE, PlacementService.breakRoute(item, false, 0.0F));
        assertEquals(PlacementService.BreakRoute.ITEM_RETRIEVE, PlacementService.breakRoute(item, true, 0.0F));
        assertEquals(PlacementService.BreakRoute.ITEM_RETRIEVE, PlacementService.breakRoute(item, false, 1.0F));
    }

    @Test
    void breakRouteClassifiesCreativeAndInstaBreak() {
        BlockPlacement block = new BlockPlacement(new PlacementPos(8, 8, 8), Blocks.STONE.defaultBlockState());
        assertEquals(PlacementService.BreakRoute.INSTANT_BREAK, PlacementService.breakRoute(block, true, 0.0F));
        assertEquals(PlacementService.BreakRoute.INSTANT_BREAK, PlacementService.breakRoute(block, false, 1.0F));
    }

    @Test
    void breakRouteTracksSurvivalMining() {
        BlockPlacement block = new BlockPlacement(new PlacementPos(8, 8, 8), Blocks.STONE.defaultBlockState());
        assertEquals(PlacementService.BreakRoute.TRACKED_MINE, PlacementService.breakRoute(block, false, 0.0F));
        assertEquals(PlacementService.BreakRoute.TRACKED_MINE, PlacementService.breakRoute(block, false, 0.5F));
    }
}

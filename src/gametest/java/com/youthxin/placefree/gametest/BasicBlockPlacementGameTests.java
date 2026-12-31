package com.youthxin.placefree.gametest;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Issue 03 server-side placement: drives the single placement service with mock creative/survival
 * players against the versioned stone template, and observes only the public storage snapshot.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class BasicBlockPlacementGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final int UNITS_PER_BLOCK = 64;
    private static final int UNITS_PER_CHUNK_SECTION = UNITS_PER_BLOCK * 16;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);
    private static final double HIT_X_FRACTION = 0.31;
    private static final double HIT_Z_FRACTION = 0.19;

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void creative_block_item_is_recorded(GameTestHelper helper) {
        if (System.getProperty("placefree.aiTest.inject", "").equals("assertion-failure")) {
            // Fault injection goes through the same real world assertion API as the normal path.
            helper.assertBlockPresent(Blocks.DIRT, SUPPORT);
        }

        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION);
        PlacementPos expectedCenter = handComputedCenter(supportAbs);
        LevelChunk chunk = loadedChunk(helper, expectedCenter);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "creative stone placement was rejected");
        List<BlockPlacement> after = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                after.size() == before + 1,
                "expected exactly one new placement, got " + (after.size() - before));
        BlockPlacement recorded = after.get(after.size() - 1);
        helper.assertTrue(
                recorded.center().equals(expectedCenter),
                "expected center " + expectedCenter + ", got " + recorded.center());
        helper.assertTrue(
                recorded.state().equals(Blocks.STONE.defaultBlockState()),
                "expected the stone default state, got " + recorded.state());
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
        helper.assertTrue(
                held.is(Blocks.STONE.asItem()) && held.getCount() == 1,
                "creative placement must not consume the held stack");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void vanilla_block_orientation_is_preserved(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.FURNACE));
        player.setYRot(0.0F);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        BlockHitResult hit = topFaceHit(supportAbs, 0.5, 0.5);
        // Hand-computed 1/64 offsets for the centered (0.5, 0.5) top-face hit:
        // round(0.5 * 64) = 32, round(1.5 * 64) = 96.
        PlacementPos expectedCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, expectedCenter);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, hit, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "creative furnace placement was rejected");
        List<BlockPlacement> after = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                after.size() == before + 1,
                "expected exactly one new placement, got " + (after.size() - before));
        BlockPlacement recorded = after.get(after.size() - 1);
        helper.assertTrue(recorded.state().is(Blocks.FURNACE), "expected a furnace placement");
        helper.assertTrue(
                recorded.state().getValue(FurnaceBlock.FACING) == Direction.NORTH,
                "expected the vanilla placement rule to face NORTH, got "
                        + recorded.state().getValue(FurnaceBlock.FACING));
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void survival_block_item_is_recorded_and_consumed(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE, 2));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        LevelChunk chunk = loadedChunk(helper, handComputedCenter(supportAbs));
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "survival stone placement was rejected");
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "survival placement must write exactly one record");
        ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
        helper.assertTrue(
                held.is(Blocks.STONE.asItem()) && held.getCount() == 1,
                "survival placement must consume exactly one, left " + held.getCount());

        // A second placement at a different surface point spends the last item: the hand empties.
        Optional<Placement> last = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, 0.61, 0.79), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);
        helper.assertTrue(last.isPresent(), "the last survival stone placement was rejected");
        helper.assertTrue(
                player.getItemInHand(InteractionHand.MAIN_HAND).isEmpty(),
                "consuming the last item must empty the hand");
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 2,
                "both survival placements must be stored");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void survival_failed_placement_does_not_consume(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        // Issue 14 trust boundary: a BLOCK request is only legal while holding a BlockItem.
        // An apple is not a BlockItem, so the forged BLOCK form is rejected regardless of render
        // shape (slice two admits entity-block visuals such as chests through the same path).
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE, 3));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        LevelChunk chunk = loadedChunk(helper, handComputedCenter(supportAbs));
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND,
                topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION), 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isEmpty(), "a BLOCK request for a non-BlockItem must be rejected in survival");
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before,
                "a rejected placement must not write storage");
        ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
        helper.assertTrue(
                held.is(Items.APPLE) && held.getCount() == 3,
                "a rejected placement must not consume the held stack");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void adventure_and_spectator_block_placement_is_rejected(GameTestHelper helper) {
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        LevelChunk chunk = loadedChunk(helper, handComputedCenter(supportAbs));
        int before = PlacementStorage.of(chunk).blockSnapshot().size();
        for (GameType mode : new GameType[] {GameType.ADVENTURE, GameType.SPECTATOR}) {
            Player player = GameTestPlayers.mock(helper, mode);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));

            Optional<Placement> placed = PlacementService.place(
                    helper.getLevel(), player, InteractionHand.MAIN_HAND,
                    topFaceHit(supportAbs, HIT_X_FRACTION, HIT_Z_FRACTION), 0.0,
                    PlacementTransform.IDENTITY, PlacementForm.BLOCK);

            helper.assertTrue(placed.isEmpty(), mode + " placement must be rejected");
            ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
            helper.assertTrue(
                    held.is(Blocks.STONE.asItem()) && held.getCount() == 1,
                    mode + " rejection must not change the held stack");
        }
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before,
                "restricted-mode rejection must not write storage");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void non_block_items_place_as_item_stacks(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        LevelChunk chunk = loadedChunk(helper, handComputedCenter(supportAbs));
        PlacementStorage storage = PlacementStorage.of(chunk);
        int[] counts = {1, 5, 64};
        double[][] aims = {{0.11, 0.13}, {0.21, 0.23}, {0.31, 0.33}};

        for (int i = 0; i < counts.length; i++) {
            int before = storage.placements().size();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.APPLE, counts[i]));
            // A second apple stack elsewhere: placement must consume only the hand slot.
            player.getInventory().setItem(1, new ItemStack(Items.APPLE, 7));
            Optional<Placement> placed = PlacementService.place(
                    helper.getLevel(),
                    player,
                    InteractionHand.MAIN_HAND,
                    topFaceHit(supportAbs, aims[i][0], aims[i][1]),
                    0.0,
                    PlacementTransform.IDENTITY,
                    PlacementForm.ITEM);

            helper.assertTrue(placed.isPresent(), "apple placement with count " + counts[i] + " was rejected");
            helper.assertTrue(
                    placed.get() instanceof ItemPlacement,
                    "a non-BlockItem must place as an item placement, got " + placed.get());
            ItemPlacement item = (ItemPlacement) placed.get();
            helper.assertTrue(
                    item.count() == counts[i],
                    "expected the actual slot count " + counts[i] + ", got " + item.count());
            helper.assertTrue(
                    player.getMainHandItem().isEmpty(),
                    "successful placement must consume the resolved count, left " + player.getMainHandItem());
            helper.assertTrue(
                    player.getInventory().getItem(1).getCount() == 7,
                    "placement must not gather from other slots, left " + player.getInventory().getItem(1));
            helper.assertTrue(
                    storage.placements().size() == before + 1,
                    "accepted item placement must write exactly one layer entry");

            ItemPlacement stored = null;
            for (Placement placement : storage.placements()) {
                if (placement instanceof ItemPlacement candidate && candidate.center().equals(item.center())) {
                    stored = candidate;
                }
            }
            helper.assertTrue(
                    stored != null && stored.count() == counts[i],
                    "expected stored item count " + counts[i] + ", got " + stored);
        }

        // Retrieval (ticket 13 acceptance): left-click break returns the whole stack atomically.
        // The aim mirrors pointed_placement_breaks_before_vanilla_block: straight down the support
        // cell center, where the placement wins the coplanar tie against the support top.
        Player breaker = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        PlacementPos itemCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        breaker.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - breaker.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        breaker.setYHeadRot(breaker.getYRot());

        ItemPlacement apples = new ItemPlacement(itemCenter, new ItemStack(Items.APPLE, 5));
        PlacementStorage.of(chunk).add(apples);
        for (int slot = 0; slot < breaker.getInventory().getContainerSize(); slot++) {
            breaker.getInventory().setItem(slot, new ItemStack(Blocks.STONE.asItem(), 64));
        }
        int storedBefore = storage.placements().size();
        helper.assertTrue(
                PlacementService.startBreaking(helper.getLevel(), breaker).isEmpty(),
                "a full inventory must refuse item retrieval");
        helper.assertTrue(
                storage.placements().size() == storedBefore,
                "refused retrieval must not remove the placement");
        breaker.getInventory().clearContent();
        Optional<Placement> retrieved = PlacementService.startBreaking(helper.getLevel(), breaker);
        helper.assertTrue(
                retrieved.isPresent() && retrieved.get().equals(apples),
                "item retrieval did not commit the targeted placement, got " + retrieved);
        helper.assertTrue(
                breaker.getInventory().countItem(Items.APPLE) == 5,
                "retrieval must return the full stored count to the inventory");
        helper.assertTrue(
                storage.placements().stream().noneMatch(p -> p.equals(apples)),
                "retrieved placement must be removed from storage");

        // A full inventory can still have stack capacity in the selected slot: merge four of
        // five apples into the held stack and leave the uninsertable remainder in the world.
        ItemPlacement partialApples = new ItemPlacement(itemCenter, new ItemStack(Items.APPLE, 5));
        PlacementStorage.of(chunk).add(partialApples);
        for (int slot = 0; slot < breaker.getInventory().getContainerSize(); slot++) {
            breaker.getInventory().setItem(slot, new ItemStack(Blocks.STONE.asItem(), 64));
        }
        breaker.getInventory().selected = 0;
        breaker.getInventory().setItem(0, new ItemStack(Items.APPLE, 60));
        Optional<Placement> partiallyRetrieved =
                PlacementService.startBreaking(helper.getLevel(), breaker);
        helper.assertTrue(
                partiallyRetrieved.isPresent() && partiallyRetrieved.get().equals(partialApples),
                "partial item retrieval did not commit the targeted placement, got " + partiallyRetrieved);
        helper.assertTrue(
                breaker.getMainHandItem().is(Items.APPLE) && breaker.getMainHandItem().getCount() == 64,
                "partial retrieval must fill the selected apple stack to 64, got "
                        + breaker.getMainHandItem());
        helper.assertTrue(
                storage.placements().stream()
                        .filter(p -> p instanceof ItemPlacement item && item.center().equals(itemCenter))
                        .map(p -> (ItemPlacement) p)
                        .anyMatch(item -> item.count() == 1),
                "partial retrieval must leave the uninsertable apple in the world, got "
                        + storage.placements());
        helper.assertTrue(
                storage.placements().stream().noneMatch(p -> p.equals(partialApples)),
                "partial retrieval must replace the original five-apple record");
        breaker.getInventory().clearContent();
        helper.assertTrue(
                PlacementService.startBreaking(helper.getLevel(), breaker).isPresent(),
                "the partial-retrieval remainder must be removable before the damaged-item fixture");

        // Damaged stacks only insert into a free MAIN slot (vanilla Inventory.add), never the
        // offhand: a full main inventory with an empty offhand must still refuse, not lose items.
        ItemStack damagedPick = new ItemStack(Items.DIAMOND_PICKAXE);
        damagedPick.setDamageValue(damagedPick.getMaxDamage() / 2);
        ItemPlacement damaged = new ItemPlacement(itemCenter, damagedPick);
        PlacementStorage.of(chunk).add(damaged);
        for (int slot = 0; slot < breaker.getInventory().getContainerSize() - 1; slot++) {
            breaker.getInventory().setItem(slot, new ItemStack(Blocks.STONE.asItem(), 64));
        }
        breaker.getInventory().setItem(breaker.getInventory().getContainerSize() - 1, ItemStack.EMPTY);
        int damagedBefore = storage.placements().size();
        helper.assertTrue(
                PlacementService.startBreaking(helper.getLevel(), breaker).isEmpty(),
                "a damaged stack must not retrieve through the offhand when the main inventory is full");
        helper.assertTrue(
                storage.placements().size() == damagedBefore,
                "refused damaged retrieval must not remove the placement");
        breaker.getInventory().clearContent();
        Optional<Placement> retrievedDamaged = PlacementService.startBreaking(helper.getLevel(), breaker);
        helper.assertTrue(
                retrievedDamaged.isPresent() && retrievedDamaged.get().equals(damaged),
                "damaged item retrieval did not commit, got " + retrievedDamaged);
        helper.assertTrue(
                breaker.getInventory().countItem(Items.DIAMOND_PICKAXE) == 1,
                "damaged retrieval must return the tool to the inventory");
        ItemStack returnedPick = breaker.getInventory().getItem(0);
        helper.assertTrue(
                returnedPick.is(Items.DIAMOND_PICKAXE) && returnedPick.isDamaged()
                        && returnedPick.getDamageValue() == damagedPick.getDamageValue(),
                "damaged retrieval must preserve the tool's damage, got " + returnedPick);

        // A measured snapshot is part of the record identity: store and read it back equal.
        ItemPlacement measured = new ItemPlacement(
                itemCenter, new ItemStack(Items.APPLE, 3), PlacementTransform.IDENTITY,
                new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F));
        storage.add(measured);
        helper.assertTrue(
                storage.placements().contains(measured),
                "a stored measured item must be read back equal, got " + storage.placements());
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void repeated_targeted_item_start_does_not_retrieve_next_stacked_item(GameTestHelper helper) {
        Player breaker = GameTestPlayers.mock(helper, GameType.SURVIVAL);
        breaker.getInventory().clearContent();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Two 1-block-tall item boxes stacked along the same downward ray above the arena's
        // barrier lid (lid top = supportAbs.y + 3.0, eye = supportAbs.y + 6.5): A spans
        // [support+5, support+6] and B spans [support+4, support+5] relative to supportAbs.y,
        // so neither the lid nor its top face shadows B after A is removed.
        PlacementPos centerA = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 352,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos centerB = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 288,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, centerA);
        PlacementStorage storage = PlacementStorage.of(chunk);
        ItemPlacement a = new ItemPlacement(centerA, new ItemStack(Items.APPLE, 3));
        ItemPlacement b = new ItemPlacement(centerB, new ItemStack(Items.BREAD, 4));
        storage.add(a);
        storage.add(b);

        breaker.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 6.5 - breaker.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        breaker.setYHeadRot(breaker.getYRot());
        PlacementTargeting.Target initial = PlacementTargeting.pick(
                helper.getLevel(), breaker, breaker.pick(breaker.blockInteractionRange(), 1.0F, false))
                .orElse(null);
        helper.assertTrue(
                initial != null && initial.placement().equals(a),
                "the nearer stacked placement A must win the initial ray pick, got " + initial);

        Optional<Placement> first = PlacementService.startBreaking(helper.getLevel(), breaker, a);
        helper.assertTrue(
                first.isPresent() && first.get().equals(a),
                "the first targeted START must retrieve A, got " + first);
        helper.assertTrue(
                !storage.placements().contains(a) && storage.placements().contains(b),
                "only A may be removed by the first START, got " + storage.placements());
        helper.assertTrue(
                breaker.getInventory().countItem(Items.APPLE) == 3
                        && breaker.getInventory().countItem(Items.BREAD) == 0,
                "only A's stack may enter the inventory on the first START");

        // With A gone the live server ray now picks B; a repeated START naming A must not use that
        // fresh re-pick to retrieve B behind it.
        PlacementTargeting.Target afterA = PlacementTargeting.pick(
                helper.getLevel(), breaker, breaker.pick(breaker.blockInteractionRange(), 1.0F, false))
                .orElse(null);
        helper.assertTrue(
                afterA != null && afterA.placement().equals(b),
                "after removing A the server ray naturally re-picks B, got " + afterA);

        int sizeAfterFirst = storage.placements().size();
        Optional<Placement> repeated = PlacementService.startBreaking(helper.getLevel(), breaker, a);
        helper.assertTrue(repeated.isEmpty(), "repeating START for already-removed A must be rejected");
        helper.assertTrue(
                storage.placements().contains(b) && storage.placements().size() == sizeAfterFirst,
                "repeating START for A must leave stacked B and storage size untouched, got "
                        + storage.placements());
        helper.assertTrue(
                breaker.getInventory().countItem(Items.BREAD) == 0
                        && breaker.getInventory().countItem(Items.APPLE) == 3,
                "repeating START for A must not put B's stack into the inventory");

        // Target binding rejects only the stale claim, not an explicit claim for B's live target.
        Optional<Placement> targetedB = PlacementService.startBreaking(helper.getLevel(), breaker, b);
        helper.assertTrue(
                targetedB.isPresent() && targetedB.get().equals(b),
                "an explicit START naming B must still retrieve B, got " + targetedB);
        helper.assertTrue(
                !storage.placements().contains(b)
                        && breaker.getInventory().countItem(Items.BREAD) == 4,
                "targeted B retrieval must remove B and return its 4 bread");
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void pointed_placement_breaks_before_vanilla_block(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // The furnace placement shares the support stone's cell; the bystander stone placement
        // sits two blocks above it, in the same chunk and out of the aim ray.
        PlacementPos targetCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        PlacementPos bystanderCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                (supportAbs.getY() + 2) * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, targetCenter);
        BlockPlacement target = new BlockPlacement(targetCenter, Blocks.FURNACE.defaultBlockState());
        BlockPlacement bystander = new BlockPlacement(bystanderCenter, Blocks.STONE.defaultBlockState());
        PlacementStorage.of(chunk).add(target);
        PlacementStorage.of(chunk).add(bystander);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();

        // Look straight down the center column from above the shared cell: the arena's barrier
        // walls only encase the sides, and the vanilla pick lands on the support stone's top
        // face at exactly the placement's top face (a distance tie the placement must win).
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult vanillaHit = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanillaHit instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(supportAbs),
                "expected the vanilla pick to hit the support stone, got " + vanillaHit);
        Optional<PlacementTargeting.Target> picked =
                PlacementTargeting.pick(helper.getLevel(), player, vanillaHit);
        helper.assertTrue(picked.isPresent(), "the shared targeting ray missed the co-located placement");
        helper.assertTrue(
                picked.get().placement().equals(target),
                "the targeting ray preferred " + picked.get().placement() + " over the pointed placement");

        Optional<Placement> broken = PlacementService.startBreaking(helper.getLevel(), player);
        helper.assertTrue(
                broken.isPresent() && broken.get().equals(target),
                "creative break did not commit the pointed placement");
        List<BlockPlacement> after = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                after.size() == before - 1,
                "expected exactly one removal, got " + (before - after.size()));
        helper.assertTrue(!after.contains(target), "the broken placement is still stored");
        helper.assertTrue(after.contains(bystander), "the bystander placement was removed");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void placement_against_placement_face_does_not_pass_through(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // The furnace placement sits in the support stone's cell but 44/64 up, so its top face
        // (support+1.1875) is nearer than the support's top face (support+1.0 is BELOW it):
        // aiming straight down, the placement face is at distance 0.2125 and the vanilla pick
        // passes through to the support top at distance 0.4. Pass-through would quantize the
        // support hit to support+1.5, the correct surface hit to support+1.6875.
        PlacementPos existingCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 44,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, existingCenter);
        PlacementStorage.of(chunk)
                .add(new BlockPlacement(existingCenter, Blocks.FURNACE.defaultBlockState()));
        int before = PlacementStorage.of(chunk).blockSnapshot().size();
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        player.setYHeadRot(player.getYRot());
        HitResult vanillaHit = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanillaHit instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(supportAbs),
                "expected the vanilla pick to pass through to the support stone, got " + vanillaHit);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "placing against the placement face produced nothing");
        PlacementPos expected = new PlacementPos(
                existingCenter.x(), existingCenter.y() + UNITS_PER_BLOCK, existingCenter.z());
        helper.assertTrue(
                placed.get().center().equals(expected),
                "placement passed through the existing placement: got " + placed.get().center()
                        + ", expected " + expected);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement record");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void eye_inside_placement_uses_downward_exit_face(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // The furnace floats centered in the cell above the support (support+1.5); its box spans
        // [support+1, support+2]. The eye sits inside it at support+1.4, below the barrier lid at
        // support+2, looking straight down. Containment is a distance-0 hit and the surface point
        // clips to the DOWNWARD exit face (support+1), so the new center lands one block BELOW the
        // existing (support+0.5). The pre-fix ray entry instead re-picks the support top face
        // (support+1) and quantizes it back to the existing center (support+1.5), duplicating it.
        PlacementPos existingCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                (supportAbs.getY() + 1) * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, existingCenter);
        PlacementStorage.of(chunk)
                .add(new BlockPlacement(existingCenter, Blocks.FURNACE.defaultBlockState()));
        int before = PlacementStorage.of(chunk).blockSnapshot().size();
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.4 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        player.setYHeadRot(player.getYRot());
        HitResult vanillaHit = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanillaHit instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(supportAbs),
                "expected the vanilla pick to pass through to the support stone, got " + vanillaHit);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(placed.isPresent(), "placing from inside the placement produced nothing");
        PlacementPos expected = new PlacementPos(
                existingCenter.x(), existingCenter.y() - UNITS_PER_BLOCK, existingCenter.z());
        helper.assertTrue(
                placed.get().center().equals(expected),
                "the downward exit face was not used: got " + placed.get().center()
                        + ", expected " + expected);
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before + 1,
                "expected exactly one new placement record");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void placement_with_no_block_behind_still_places_on_face(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // A furnace floats ten blocks above the support, far above every arena barrier (the same
        // elevation the survival break fixture uses, inside the framework's cleared air column).
        // The eye stands two and a half blocks east of its center at the same height and looks due
        // west at the EAST face; beyond the placement the through-ray exits into open sky, so the
        // vanilla pick is a MISS. The shared ray must still place against the EAST face, one block
        // east of the existing center. The pre-fix ray entry returns empty on a MISS, storing nothing.
        int floatY = supportAbs.getY() + 10;
        PlacementPos existingCenter = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                floatY * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, existingCenter);
        PlacementStorage.of(chunk)
                .add(new BlockPlacement(existingCenter, Blocks.FURNACE.defaultBlockState()));
        player.moveTo(
                supportAbs.getX() + 3.0,
                floatY + 0.5 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                90.0F,
                0.0F);
        player.setYHeadRot(player.getYRot());
        HitResult vanillaHit = player.pick(player.blockInteractionRange(), 1.0F, false);
        helper.assertTrue(
                vanillaHit.getType() == HitResult.Type.MISS,
                "expected open sky behind the floating placement, got " + vanillaHit);

        Optional<Placement> placed = PlacementService.place(
                helper.getLevel(), player, InteractionHand.MAIN_HAND, 0.0,
                PlacementTransform.IDENTITY, PlacementForm.BLOCK);

        helper.assertTrue(
                placed.isPresent(), "a MISS behind the placement must still place against its face");
        PlacementPos expected = new PlacementPos(
                existingCenter.x() + UNITS_PER_BLOCK, existingCenter.y(), existingCenter.z());
        helper.assertTrue(
                placed.get().center().equals(expected),
                "expected the EAST face to place one block east, got " + placed.get().center()
                        + ", expected " + expected);
        // The new record lives one block east: when the support sits in a chunk's last column
        // that is the neighbouring chunk, so read the storage of the chunk owning the new center.
        helper.assertTrue(
                recordsAt(PlacementStorage.of(loadedChunk(helper, expected)).blockSnapshot(), expected)
                        .equals(List.of(placed.get())),
                "expected exactly one new placement record at the new center");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void creative_break_removes_without_drops(GameTestHelper helper) {
        Player player = GameTestPlayers.mock(helper, GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        PlacementPos center = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                (supportAbs.getY() + 1) * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
        LevelChunk chunk = loadedChunk(helper, center);
        BlockPlacement target = new BlockPlacement(center, Blocks.STONE.defaultBlockState());
        PlacementStorage.of(chunk).add(target);
        int before = PlacementStorage.of(chunk).blockSnapshot().size();
        AABB dropArea = new AABB(supportAbs.above()).inflate(3.0);
        for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, dropArea)) {
            entity.discard();
        }
        // Look straight down from inside the target cell (the arena's barrier lid sits one
        // block above it): the eye is inside the collision-free placement, a distance-0 hit.
        player.moveTo(
                supportAbs.getX() + 0.5,
                supportAbs.getY() + 1.5 - player.getEyeHeight(),
                supportAbs.getZ() + 0.5,
                180.0F,
                90.0F);
        player.setYHeadRot(player.getYRot());
        Optional<Placement> broken = PlacementService.startBreaking(helper.getLevel(), player);
        helper.assertTrue(broken.isPresent(), "creative break did not commit the stone placement");
        List<BlockPlacement> after = PlacementStorage.of(chunk).blockSnapshot();
        helper.assertTrue(
                after.size() == before - 1 && !after.contains(target),
                "expected exactly the pointed placement to be removed");
        helper.assertTrue(
                helper.getLevel().getEntitiesOfClass(ItemEntity.class, dropArea).isEmpty(),
                "creative break must not drop items");

        helper.assertTrue(
                PlacementService.stopBreaking(helper.getLevel(), player).isEmpty(),
                "a repeated STOP must not break again");
        // Look straight up so no other test's structure can enter the repeated request's ray.
        player.setXRot(-90.0F);
        helper.assertTrue(
                PlacementService.startBreaking(helper.getLevel(), player).isEmpty(),
                "a repeated START must not break again");
        helper.assertTrue(
                helper.getLevel().getEntitiesOfClass(ItemEntity.class, dropArea).isEmpty(),
                "repeated requests spawned drops");
        helper.assertTrue(
                PlacementStorage.of(chunk).blockSnapshot().size() == before - 1,
                "repeated requests removed extra placements");
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 200)
    public static void survival_break_follows_vanilla_rules(GameTestHelper helper) {
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        // Nine floating targets in separate columns, high above every arena so no other test's
        // structure or barrier can enter their aim rays. Wave 1 (tick 5): A=0 diamond/stone breaks
        // after the vanilla delay; B=1 diamond/obsidian stays; C=2 bare-hand/stone stays; D=3 early
        // STOP stays; E=4 swaps the tool mid-session and stays. Wave 2 (tick 110) covers the vanilla
        // loot chain: F=5 silk-touch/stone drops stone; G=6 bare-hand/stone breaks without drops;
        // H=7 fortune-III/coal ore drops 1-4 coal; I=8 diamond/diamond ore drops a diamond and XP.
        int baseY = supportAbs.getY() + 10;
        Block[] blocks = {
            Blocks.STONE, Blocks.OBSIDIAN, Blocks.STONE, Blocks.STONE, Blocks.STONE,
            Blocks.STONE, Blocks.STONE, Blocks.COAL_ORE, Blocks.DIAMOND_ORE
        };
        HolderLookup.RegistryLookup<Enchantment> enchantments =
                helper.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        ItemStack silkTouchPickaxe = new ItemStack(Items.DIAMOND_PICKAXE);
        silkTouchPickaxe.enchant(enchantments.getOrThrow(Enchantments.SILK_TOUCH), 1);
        ItemStack fortunePickaxe = new ItemStack(Items.DIAMOND_PICKAXE);
        fortunePickaxe.enchant(enchantments.getOrThrow(Enchantments.FORTUNE), 3);
        ItemStack[] tools = {
            new ItemStack(Items.DIAMOND_PICKAXE), new ItemStack(Items.DIAMOND_PICKAXE), ItemStack.EMPTY,
            new ItemStack(Items.DIAMOND_PICKAXE), new ItemStack(Items.DIAMOND_PICKAXE),
            silkTouchPickaxe, ItemStack.EMPTY, fortunePickaxe, new ItemStack(Items.DIAMOND_PICKAXE)
        };
        BlockPlacement[] targets = new BlockPlacement[9];
        Player[] players = new Player[9];
        AABB[] dropAreas = new AABB[9];
        for (int i = 0; i < 9; i++) {
            int x = supportAbs.getX() + 3 + i * 3;
            PlacementPos center = new PlacementPos(
                    x * UNITS_PER_BLOCK + 32,
                    baseY * UNITS_PER_BLOCK + 32,
                    supportAbs.getZ() * UNITS_PER_BLOCK + 32);
            targets[i] = new BlockPlacement(center, blocks[i].defaultBlockState());
            PlacementStorage.of(loadedChunk(helper, center)).add(targets[i]);
            dropAreas[i] = AABB.ofSize(
                    new Vec3(x + 0.5, baseY + 0.5, supportAbs.getZ() + 0.5), 3.0, 14.0, 3.0);
            for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, dropAreas[i])) {
                entity.discard();
            }
            players[i] = GameTestPlayers.mock(helper, GameType.SURVIVAL);
            players[i].moveTo(
                    x + 0.5, baseY + 1.4 - players[i].getEyeHeight(), supportAbs.getZ() + 0.5, 180.0F, 90.0F);
            players[i].setYHeadRot(players[i].getYRot());
            // Vanilla divides dig speed by five while airborne; the fixture simulates a grounded player.
            players[i].setOnGround(true);
            players[i].setItemInHand(InteractionHand.MAIN_HAND, tools[i]);
        }
        for (int i = 0; i < 9; i++) {
            helper.assertTrue(
                    PlacementService.startBreaking(helper.getLevel(), players[i]).isEmpty(),
                    "survival START must not insta-break target " + i);
        }
        helper.runAfterDelay(1, () -> {
            helper.assertTrue(
                    PlacementService.stopBreaking(helper.getLevel(), players[3]).isEmpty(),
                    "an early STOP must not break the target");
            helper.assertTrue(
                    PlacementService.stopBreaking(helper.getLevel(), players[3]).isEmpty(),
                    "a cleared session must not break on a repeated STOP");
        });
        helper.runAfterDelay(3, () -> players[4].setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY));
        helper.runAfterDelay(5, () -> {
            Optional<Placement> broken = PlacementService.stopBreaking(helper.getLevel(), players[0]);
            helper.assertTrue(
                    broken.isPresent() && broken.get().equals(targets[0]),
                    "a diamond pickaxe must break stone after the vanilla hardness delay");
            for (int i = 1; i < 5; i++) {
                helper.assertTrue(
                        PlacementService.stopBreaking(helper.getLevel(), players[i]).isEmpty(),
                        "target " + i + " must survive its STOP");
            }
            helper.assertTrue(
                    PlacementService.stopBreaking(helper.getLevel(), players[0]).isEmpty(),
                    "a repeated STOP must not break again");
            for (int i = 0; i < 5; i++) {
                boolean present = PlacementStorage.of(loadedChunk(helper, targets[i].center()))
                        .blockSnapshot().contains(targets[i]);
                helper.assertTrue(present == (i != 0), "unexpected storage state for target " + i);
            }
            helper.assertTrue(
                    itemCount(helper, dropAreas[0], Blocks.COBBLESTONE.asItem()) == 1,
                    "expected exactly one cobblestone drop for the broken stone (vanilla loot)");
            helper.assertTrue(
                    players[0].getMainHandItem().getDamageValue() == 1,
                    "breaking stone must cost the pickaxe one durability");
            helper.assertTrue(
                    itemCount(helper, dropAreas[1], Blocks.OBSIDIAN.asItem()) == 0,
                    "obsidian must not drop");
            for (int i = 2; i < 5; i++) {
                helper.assertTrue(
                        itemCount(helper, dropAreas[i], Blocks.STONE.asItem()) == 0,
                        "target " + i + " must not drop");
            }
        });
        helper.runAfterDelay(110, () -> {
            for (int i = 5; i < 9; i++) {
                Optional<Placement> broken =
                        PlacementService.stopBreaking(helper.getLevel(), players[i]);
                helper.assertTrue(
                        broken.isPresent() && broken.get().equals(targets[i]),
                        "target " + i + " must break after its vanilla hardness delay");
                helper.assertTrue(
                        !PlacementStorage.of(loadedChunk(helper, targets[i].center()))
                                .blockSnapshot().contains(targets[i]),
                        "target " + i + " must be removed from storage");
            }
            helper.assertTrue(
                    itemCount(helper, dropAreas[5], Blocks.STONE.asItem()) == 1
                            && itemCount(helper, dropAreas[5], Blocks.COBBLESTONE.asItem()) == 0,
                    "silk touch must drop exactly one stone, not cobblestone");
            helper.assertTrue(
                    itemCount(helper, dropAreas[6], Blocks.STONE.asItem()) == 0
                            && itemCount(helper, dropAreas[6], Blocks.COBBLESTONE.asItem()) == 0,
                    "a bare-hand break of stone must not drop anything (correct-tool gate)");
            int coal = itemCount(helper, dropAreas[7], Items.COAL);
            helper.assertTrue(
                    coal >= 1 && coal <= 4 && itemCount(helper, dropAreas[7], Blocks.COAL_ORE.asItem()) == 0,
                    "fortune III must drop 1-4 coal, got " + coal);
            helper.assertTrue(
                    itemCount(helper, dropAreas[8], Items.DIAMOND) == 1,
                    "diamond ore must drop exactly one diamond");
            helper.assertTrue(
                    !helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, dropAreas[8]).isEmpty(),
                    "diamond ore must spawn experience orbs");
            helper.succeed();
        });
    }

    private static int itemCount(GameTestHelper helper, AABB area, net.minecraft.world.item.Item item) {
        int count = 0;
        for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
            if (entity.getItem().is(item)) {
                count += entity.getItem().getCount();
            }
        }
        return count;
    }

    private static BlockHitResult topFaceHit(BlockPos supportAbs, double xFraction, double zFraction) {
        return new BlockHitResult(
                new Vec3(
                        supportAbs.getX() + xFraction,
                        supportAbs.getY() + 1.0,
                        supportAbs.getZ() + zFraction),
                Direction.UP,
                supportAbs,
                false);
    }

    // Hand-computed 1/64 offsets for the shared (0.31, 0.19) top-face hit:
    // round(0.31 * 64) = 20, round(1.5 * 64) = 96, round(0.19 * 64) = 12.
    // Only the structure's absolute origin is added at runtime; the quantization
    // itself is never recomputed from the production algorithm.
    private static PlacementPos handComputedCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 20,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 12);
    }

    private static LevelChunk loadedChunk(GameTestHelper helper, PlacementPos center) {
        ChunkPos chunkPos = new ChunkPos(
                Math.floorDiv(center.x(), UNITS_PER_CHUNK_SECTION),
                Math.floorDiv(center.z(), UNITS_PER_CHUNK_SECTION));
        return helper.getLevel().getChunk(chunkPos.x, chunkPos.z);
    }

    // Exact filter to this test's centers: the batch shares chunk columns with other suites'
    // floating fixtures, so a chunk-wide record count would race their placements.
    private static List<BlockPlacement> recordsAt(List<BlockPlacement> stored, PlacementPos... centers) {
        Set<PlacementPos> wanted = Set.of(centers);
        List<BlockPlacement> filtered = new ArrayList<>();
        for (BlockPlacement placement : stored) {
            if (wanted.contains(placement.center())) {
                filtered.add(placement);
            }
        }
        return filtered;
    }
}

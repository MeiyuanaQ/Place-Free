package com.youthxin.placefree.compat.jade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.client.PlacementClientAttack;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import snownee.jade.api.Accessor;
import snownee.jade.api.BlockAccessor;
import snownee.jade.api.ITooltip;
import snownee.jade.api.ui.IElement;
import snownee.jade.api.ui.ScreenDirection;
import snownee.jade.impl.BlockAccessorImpl;

/**
 * Headless coverage of the Jade placement-tooltip bridge, isolated accessor and count provider.
 * The pure helpers ({@code bridgeTarget}, {@code currentTargetIfTracked}, {@code rayTraceAccessor},
 * {@code isolatedAccessor}, {@code itemCount}, {@code appendCount}) are exercised with plain values
 * and a real {@link BlockAccessorImpl.Builder}. The live {@code RayTracingMixin} injection and the
 * {@code Minecraft.getInstance()} reads in the registration lambda / provider need a running client
 * and are out of plain-JUnit reach.
 */
class JadePlacementPluginTest {
    private static final PlacementPos CENTER = new PlacementPos(64, 64, 64);
    private static final Vec3 LOC = new Vec3(1.0, 1.5, 1.0);
    private static final Vec3 NORMAL = new Vec3(0.0, 1.0, 0.0);

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    // --- Mixin bridge: no placement keeps Jade's original object; air item synthesizes exact BLOCK ---

    @Test
    void noPlacementKeepsNull() {
        assertNull(JadePlacementPlugin.bridgeTarget(null, null));
    }

    @Test
    void noPlacementKeepsOrdinaryBlockHit() {
        BlockHitResult original = new BlockHitResult(new Vec3(0.0, 0.0, 0.0), Direction.UP, BlockPos.ZERO, false);
        assertSame(original, JadePlacementPlugin.bridgeTarget(null, original));
    }

    @Test
    void noPlacementKeepsEntityHit() {
        EntityHitResult original = entityHit(new Vec3(0.0, 0.0, 0.0));
        assertSame(original, JadePlacementPlugin.bridgeTarget(null, original));
    }

    @Test
    void airItemPlacementSynthesizesExactBlockHit() {
        PlacementTargeting.Target target = target(itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17)));
        HitResult result = JadePlacementPlugin.bridgeTarget(target, null);
        BlockHitResult surface = assertInstanceOf(BlockHitResult.class, result);
        assertEquals(HitResult.Type.BLOCK, surface.getType());
        assertEquals(LOC, surface.getLocation());
        assertEquals(Direction.getNearest(NORMAL), surface.getDirection());
        assertEquals(CENTER.blockPos(), surface.getBlockPos());
    }

    // --- Identity gate: empty fast path, match adopts, world/player mismatch drops the stale target ---

    @Test
    void emptyTargetIsFastPathNull() {
        Object level = new Object();
        Object player = new Object();
        assertNull(PlacementClientAttack.currentTargetIfTracked(null, level, player, level, player));
    }

    @Test
    void matchingIdentityAdoptsTarget() {
        PlacementTargeting.Target target = target(itemPlacement(new ItemStack(Items.STONE)));
        Object level = new Object();
        Object player = new Object();
        assertSame(target, PlacementClientAttack.currentTargetIfTracked(target, level, player, level, player));
    }

    @Test
    void mismatchedLevelDropsStaleTarget() {
        PlacementTargeting.Target target = target(itemPlacement(new ItemStack(Items.STONE)));
        Object level = new Object();
        Object player = new Object();
        assertNull(PlacementClientAttack.currentTargetIfTracked(target, new Object(), player, level, player));
    }

    @Test
    void mismatchedPlayerDropsStaleTarget() {
        PlacementTargeting.Target target = target(itemPlacement(new ItemStack(Items.STONE)));
        Object level = new Object();
        Object player = new Object();
        assertNull(PlacementClientAttack.currentTargetIfTracked(target, level, new Object(), level, player));
    }

    @Test
    void nullCurrentIdentityDropsWhenTrackedNonNull() {
        PlacementTargeting.Target target = target(itemPlacement(new ItemStack(Items.STONE)));
        assertNull(PlacementClientAttack.currentTargetIfTracked(target, null, null, new Object(), new Object()));
    }

    // --- Form mapping and isolated accessor: real state / single fake copy, empty server data ---

    @Test
    void blockFormUsesRealStateAndEmptyFakeStack() {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockPlacement block = new BlockPlacement(CENTER, grass);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), block, target(block).surfaceHit(), null, null);
        assertEquals(grass, accessor.getBlockState());
        assertTrue(accessor.getFakeBlock().isEmpty());
        assertFalse(accessor.isFakeBlock());
    }

    @Test
    void blockItemFormUsesDefaultBlockStateAndSingleFakeStack() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, target(item).surfaceHit(), null, null);
        assertEquals(Blocks.GRASS_BLOCK.defaultBlockState(), accessor.getBlockState());
        ItemStack fake = accessor.getFakeBlock();
        assertEquals(Items.GRASS_BLOCK, fake.getItem());
        assertEquals(1, fake.getCount());
        assertTrue(accessor.isFakeBlock());
    }

    @Test
    void nonBlockItemFormUsesAirStateAndSingleFakeStack() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.DIAMOND, 5));
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, target(item).surfaceHit(), null, null);
        assertEquals(Blocks.AIR.defaultBlockState(), accessor.getBlockState());
        ItemStack fake = accessor.getFakeBlock();
        assertEquals(Items.DIAMOND, fake.getItem());
        assertEquals(1, fake.getCount());
    }

    @Test
    void accessorOverridesPrefilledServerDataConnectionAndBlockEntity() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        CompoundTag staleData = new CompoundTag();
        staleData.putString("placefree_test", "stale");
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder()
                        .serverData(staleData)
                        .serverConnected(true)
                        .blockEntity(() -> {
                            throw new AssertionError("origin block entity must not be read");
                        }),
                item, target(item).surfaceHit(), null, null);
        assertTrue(accessor.getServerData().isEmpty());
        assertFalse(accessor.isServerConnected());
        assertNull(accessor.getBlockEntity());
    }

    @Test
    void fakeStackIsASingleCopyPreservingHoverNameAndComponentsNotWrittenBack() {
        ItemStack stored = new ItemStack(Items.GRASS_BLOCK, 17);
        stored.set(DataComponents.CUSTOM_NAME, Component.literal("Renamed Grass"));
        ItemPlacement item = itemPlacement(stored);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, target(item).surfaceHit(), null, null);
        ItemStack fake = accessor.getFakeBlock();
        assertEquals(17, item.stack().getCount());
        assertEquals(1, fake.getCount());
        assertNotSame(item.stack(), fake);
        assertTrue(ItemStack.isSameItemSameComponents(fake, item.stack()));
        assertEquals(item.stack().getHoverName(), fake.getHoverName());
    }

    // --- Count provider: real stored count, isolation on no placement / block form / hit / components ---

    @Test
    void countReadsRealStoredCountNotFakeCount() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        PlacementTargeting.Target target = target(item);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, target.surfaceHit(), null, null);
        assertEquals(17, JadePlacementPlugin.itemCount(accessor, target));
        assertEquals(1, accessor.getFakeBlock().getCount());
    }

    @Test
    void noPlacementYieldsNoCount() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, target(item).surfaceHit(), null, null);
        assertEquals(-1, JadePlacementPlugin.itemCount(accessor, null));
    }

    @Test
    void blockFormYieldsNoCount() {
        BlockPlacement block = new BlockPlacement(CENTER, Blocks.GRASS_BLOCK.defaultBlockState());
        PlacementTargeting.Target target = target(block);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), block, target.surfaceHit(), null, null);
        assertEquals(-1, JadePlacementPlugin.itemCount(accessor, target));
    }

    @Test
    void hitPositionMismatchIsolatesCount() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        BlockHitResult foreign = new BlockHitResult(LOC, Direction.UP, new BlockPos(9, 9, 9), false);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, foreign, null, null);
        assertEquals(-1, JadePlacementPlugin.itemCount(accessor, target(item)));
    }

    @Test
    void hitDirectionMismatchIsolatesCount() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        BlockHitResult foreign = new BlockHitResult(LOC, Direction.DOWN, CENTER.blockPos(), false);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, foreign, null, null);
        assertEquals(-1, JadePlacementPlugin.itemCount(accessor, target(item)));
    }

    @Test
    void hitLocationMismatchIsolatesCount() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        BlockHitResult foreign = new BlockHitResult(new Vec3(2.0, 2.5, 2.0), Direction.UP, CENTER.blockPos(), false);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, foreign, null, null);
        assertEquals(-1, JadePlacementPlugin.itemCount(accessor, target(item)));
    }

    @Test
    void componentMismatchIsolatesCount() {
        ItemStack storedA = new ItemStack(Items.GRASS_BLOCK, 17);
        storedA.set(DataComponents.CUSTOM_NAME, Component.literal("A"));
        ItemStack storedB = new ItemStack(Items.GRASS_BLOCK, 17);
        storedB.set(DataComponents.CUSTOM_NAME, Component.literal("B"));
        ItemPlacement itemA = itemPlacement(storedA);
        ItemPlacement itemB = itemPlacement(storedB);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), itemB, target(itemA).surfaceHit(), null, null);
        assertEquals(-1, JadePlacementPlugin.itemCount(accessor, target(itemA)));
    }

    @Test
    void itemMismatchIsolatesCount() {
        ItemPlacement grass = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        ItemPlacement diamond = itemPlacement(new ItemStack(Items.DIAMOND, 17));
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), diamond, target(grass).surfaceHit(), null, null);
        assertEquals(-1, JadePlacementPlugin.itemCount(accessor, target(grass)));
    }

    // --- Provider append: only the localized count line, only on a match ---

    @Test
    void appendsCountLineWhenMatching() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        PlacementTargeting.Target target = target(item);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, target.surfaceHit(), null, null);
        RecordingTooltip tooltip = new RecordingTooltip();
        JadePlacementPlugin.appendCount(tooltip, accessor, target);
        assertEquals(1, tooltip.added.size());
        assertEquals(Component.translatable(JadePlacementPlugin.ITEM_COUNT_KEY, 17), tooltip.added.get(0));
    }

    @Test
    void appendsNothingWithoutPlacement() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), item, target(item).surfaceHit(), null, null);
        RecordingTooltip tooltip = new RecordingTooltip();
        JadePlacementPlugin.appendCount(tooltip, accessor, null);
        assertTrue(tooltip.added.isEmpty());
    }

    @Test
    void appendsNothingOnComponentMismatch() {
        ItemStack storedA = new ItemStack(Items.GRASS_BLOCK, 17);
        storedA.set(DataComponents.CUSTOM_NAME, Component.literal("A"));
        ItemStack storedB = new ItemStack(Items.GRASS_BLOCK, 17);
        storedB.set(DataComponents.CUSTOM_NAME, Component.literal("B"));
        ItemPlacement itemA = itemPlacement(storedA);
        ItemPlacement itemB = itemPlacement(storedB);
        BlockAccessor accessor = JadePlacementPlugin.isolatedAccessor(
                new BlockAccessorImpl.Builder(), itemB, target(itemA).surfaceHit(), null, null);
        RecordingTooltip tooltip = new RecordingTooltip();
        JadePlacementPlugin.appendCount(tooltip, accessor, target(itemA));
        assertTrue(tooltip.added.isEmpty());
    }

    // --- Raytrace callback: passthrough without placement, reuse of the same synthetic hit ---

    @Test
    void rayTraceWithoutPlacementReturnsOriginalAccessor() {
        BlockAccessor original = new BlockAccessorImpl.Builder().build();
        PlacementTargeting.Target target = target(itemPlacement(new ItemStack(Items.STONE)));
        assertSame(original, JadePlacementPlugin.rayTraceAccessor(
                new BlockAccessorImpl.Builder(), null, target.surfaceHit(), original, null, null));
    }

    @Test
    void rayTraceReusesTheSameSyntheticHit() {
        ItemPlacement item = itemPlacement(new ItemStack(Items.GRASS_BLOCK, 17));
        PlacementTargeting.Target target = target(item);
        BlockHitResult surface = target.surfaceHit();
        BlockAccessor original = new BlockAccessorImpl.Builder().build();
        Accessor<?> result = JadePlacementPlugin.rayTraceAccessor(
                new BlockAccessorImpl.Builder(), target, surface, original, null, null);
        BlockAccessor accessor = assertInstanceOf(BlockAccessor.class, result);
        assertSame(surface, accessor.getHitResult());
        assertNotSame(original, accessor);
    }

    @Test
    void rayTraceWithNonBlockHitReturnsOriginalAccessor() {
        PlacementTargeting.Target target = target(itemPlacement(new ItemStack(Items.STONE)));
        EntityHitResult entityHit = entityHit(LOC);
        BlockAccessor original = new BlockAccessorImpl.Builder().build();
        assertSame(original, JadePlacementPlugin.rayTraceAccessor(
                new BlockAccessorImpl.Builder(), target, entityHit, original, null, null));
    }

    // --- helpers ---

    private static ItemPlacement itemPlacement(ItemStack stack) {
        return new ItemPlacement(CENTER, stack);
    }

    private static PlacementTargeting.Target target(Placement placement) {
        return new PlacementTargeting.Target(placement, LOC, NORMAL, 0.0);
    }

    /**
     * A real ENTITY-type hit. The bridge preserves the object and never reads its entity, so a null
     * entity is used: a live {@code Entity} cannot be constructed headlessly (its constructor binds
     * the NeoForge fluid_type registry, which the plain bootstrap does not stand up).
     */
    private static EntityHitResult entityHit(Vec3 location) {
        return new EntityHitResult(null, location);
    }

    /** Records {@code add(Component)} directly, bypassing the client-singleton element helper. */
    private static final class RecordingTooltip implements ITooltip {
        final List<Component> added = new ArrayList<>();

        @Override
        public void add(Component component) {
            added.add(component);
        }

        @Override
        public void clear() {
        }

        @Override
        public int size() {
            return added.size();
        }

        @Override
        public void add(int index, IElement element) {
        }

        @Override
        public void append(int index, IElement element) {
        }

        @Override
        public boolean remove(ResourceLocation tag) {
            return false;
        }

        @Override
        public boolean replace(ResourceLocation tag, UnaryOperator<List<List<IElement>>> elements) {
            return false;
        }

        @Override
        public boolean replace(ResourceLocation tag, Component component) {
            return false;
        }

        @Override
        public List<IElement> get(ResourceLocation tag) {
            return List.of();
        }

        @Override
        public List<IElement> get(int index, IElement.Align align) {
            return List.of();
        }

        @Override
        public String getMessage() {
            return "";
        }

        @Override
        public String getMessage(ResourceLocation tag) {
            return "";
        }

        @Override
        public void setLineMargin(int index, ScreenDirection side, int margin) {
        }
    }
}

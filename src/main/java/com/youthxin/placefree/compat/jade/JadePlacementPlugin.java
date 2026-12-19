package com.youthxin.placefree.compat.jade;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.client.PlacementClientAttack;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import snownee.jade.api.Accessor;
import snownee.jade.api.BlockAccessor;
import snownee.jade.api.IBlockComponentProvider;
import snownee.jade.api.ITooltip;
import snownee.jade.api.IWailaClientRegistration;
import snownee.jade.api.IWailaPlugin;
import snownee.jade.api.WailaPlugin;
import snownee.jade.api.config.IPluginConfig;

/**
 * Jade tooltip compat for free placements, discovered by Jade through {@link WailaPlugin} (the
 * placefree main class never references it). The optional {@code RayTracingMixin} feeds Jade a
 * synthetic BLOCK hit for both placement forms; this plugin then rebuilds an isolated
 * {@link BlockAccessor} on the public raytrace callback so the tooltip reads the placement's own
 * state/stack rather than the real origin cell, and appends the item count for item placements.
 * Without a placement every hook returns Jade's original object untouched.
 */
@WailaPlugin
public final class JadePlacementPlugin implements IWailaPlugin {
    static final String ITEM_COUNT_KEY = "placefree.jade.item_count";
    private static final ResourceLocation ITEM_COUNT_UID = ResourceLocation.parse("placefree:jade_item_count");
    /** Runs after Jade's built-in raytrace callbacks (-1000, -10, 5000) so it replaces their accessor. */
    private static final int RAYTRACE_PRIORITY = 10000;

    @Override
    public void registerClient(IWailaClientRegistration registration) {
        registration.addRayTraceCallback(RAYTRACE_PRIORITY, (hitResult, accessor, originalAccessor) -> {
            Minecraft minecraft = Minecraft.getInstance();
            PlacementTargeting.Target target = PlacementClientAttack.currentTarget(minecraft);
            // No placement (or a non-BLOCK hit): return Jade's accessor untouched without allocating
            // a builder or reading server data — blockAccessor() is only called once we will override.
            if (target == null || !(hitResult instanceof BlockHitResult)) {
                return accessor;
            }
            return rayTraceAccessor(
                    registration.blockAccessor(), target, hitResult, accessor, minecraft.level, minecraft.player);
        });
        registration.registerBlockComponent(new ItemCountProvider(), Block.class);
    }

    /**
     * Mixin bridge: with a placement, both forms enter Jade's BLOCK path through the same synthetic
     * surface hit; without one, Jade's original target (BLOCK, ENTITY or null) is returned as-is.
     */
    @Nullable
    public static HitResult bridgeTarget(
            @Nullable PlacementTargeting.Target target, @Nullable HitResult jadeTarget) {
        return target != null ? target.surfaceHit() : jadeTarget;
    }

    /**
     * Public raytrace callback body: reuse the synthetic hit the hook already produced and rebuild
     * an isolated accessor, ignoring the incoming and original real-cell accessors. No placement (or
     * a non-BLOCK hit) leaves Jade's accessor untouched.
     */
    @Nullable
    static Accessor<?> rayTraceAccessor(
            BlockAccessor.Builder builder,
            @Nullable PlacementTargeting.Target target,
            HitResult hitResult,
            @Nullable Accessor<?> accessor,
            @Nullable Level level,
            @Nullable Player player) {
        if (target == null || !(hitResult instanceof BlockHitResult surface)) {
            return accessor;
        }
        return isolatedAccessor(builder, target.placement(), surface, level, player);
    }

    /**
     * Build an isolated block accessor for a placement: the real block state for block form, or a
     * single-count fake stack copy for item form (a BlockItem carries its default block state for the
     * icon, a non-BlockItem uses air). Empty server data, a disconnected server and a null block
     * entity keep the origin cell's state/BE/NBT out and trigger no server request.
     */
    static BlockAccessor isolatedAccessor(
            BlockAccessor.Builder builder,
            Placement placement,
            BlockHitResult hit,
            @Nullable Level level,
            @Nullable Player player) {
        BlockState state;
        ItemStack fakeStack;
        if (placement instanceof BlockPlacement block) {
            state = block.state();
            fakeStack = ItemStack.EMPTY;
        } else {
            ItemPlacement item = (ItemPlacement) placement;
            fakeStack = item.stack().copyWithCount(1);
            state = fakeStack.getItem() instanceof BlockItem blockItem
                    ? blockItem.getBlock().defaultBlockState()
                    : Blocks.AIR.defaultBlockState();
        }
        return builder
                .level(level)
                .player(player)
                .serverData(new CompoundTag())
                .serverConnected(false)
                .blockEntity(() -> null)
                .hit(hit)
                .blockState(state)
                .fakeBlock(fakeStack)
                .build();
    }

    /**
     * The real count of the current item placement, or -1 when this accessor is not its isolated
     * synthetic hit. Guards the current ItemPlacement, the hit location/direction/origin cell and the
     * fake stack's item and components, so a replaced hit or a foreign accessor never leaks a count.
     */
    static int itemCount(BlockAccessor accessor, @Nullable PlacementTargeting.Target target) {
        if (target == null || !(target.placement() instanceof ItemPlacement item)) {
            return -1;
        }
        // Compare the target's own hit fields directly (no synthetic BlockHitResult allocation):
        // surfaceHit() is exactly (location, Direction.getNearest(normal), blockPos).
        if (!accessor.getPosition().equals(target.blockPos())
                || accessor.getSide() != Direction.getNearest(target.normal())
                || !accessor.getHitResult().getLocation().equals(target.location())) {
            return -1;
        }
        if (!ItemStack.isSameItemSameComponents(accessor.getFakeBlock(), item.stack())) {
            return -1;
        }
        return item.count();
    }

    /** Appends only the localized count line for the current item placement; never replaces the name. */
    static final class ItemCountProvider implements IBlockComponentProvider {
        @Override
        public ResourceLocation getUid() {
            return ITEM_COUNT_UID;
        }

        @Override
        public void appendTooltip(ITooltip tooltip, BlockAccessor accessor, IPluginConfig config) {
            appendCount(tooltip, accessor, PlacementClientAttack.currentTarget(Minecraft.getInstance()));
        }
    }

    /** Pure append: add the localized count line only when this accessor is the current item placement. */
    static void appendCount(
            ITooltip tooltip, BlockAccessor accessor, @Nullable PlacementTargeting.Target target) {
        int count = itemCount(accessor, target);
        if (count >= 0) {
            tooltip.add(Component.translatable(ITEM_COUNT_KEY, count));
        }
    }
}

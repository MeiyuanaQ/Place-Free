package com.youthxin.placefree.mixin.lithium;

import com.youthxin.placefree.placement.PlacementCollisions;
import java.util.List;
import javax.annotation.Nullable;
import net.caffeinemc.mods.lithium.common.entity.movement.ChunkAwareBlockCollisionSweeper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Feeds placement shapes into Lithium's shared sweeper ahead of the block grid. Every placement but
 * the last is yielded at HEAD; the last is parked in Lithium's max-shape slot without touching its
 * max-hit coordinates, so Lithium's own loop either replaces and emits it first on the first grid
 * hit, or yields/keeps it through the original tail logic when the grid has no collision.
 */
@Mixin(ChunkAwareBlockCollisionSweeper.class)
public abstract class ChunkAwareBlockCollisionSweeperMixin {
    @Shadow
    @Final
    private Level world;
    @Shadow
    @Final
    private AABB box;
    @Shadow
    private VoxelShape maxShape;

    @Unique
    private Entity placefree$entity;
    @Unique
    private List<PlacementCollisions.PlacementCollision> placefree$placements;
    @Unique
    private int placefree$placementIndex;

    @Inject(method = "<init>(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Z)V", at = @At("RETURN"))
    private void placefree$captureEntity(Level world, @Nullable Entity entity, AABB box,
            boolean hideLastCollision, CallbackInfo ci) {
        this.placefree$entity = entity;
    }

    @Inject(method = "computeNext()Lnet/minecraft/world/phys/shapes/VoxelShape;", at = @At("HEAD"), cancellable = true)
    private void placefree$yieldPlacements(CallbackInfoReturnable<VoxelShape> cir) {
        if (this.placefree$placements == null) {
            this.placefree$placements = PlacementCollisions.shapes(this.world, this.box, false, this.placefree$entity);
        }
        if (this.placefree$placementIndex < this.placefree$placements.size() - 1) {
            cir.setReturnValue(this.placefree$placements.get(this.placefree$placementIndex++).shape());
        } else if (this.placefree$placementIndex < this.placefree$placements.size()) {
            this.maxShape = this.placefree$placements.get(this.placefree$placementIndex++).shape();
        }
    }
}

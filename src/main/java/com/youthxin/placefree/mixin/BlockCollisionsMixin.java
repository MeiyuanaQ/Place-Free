package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.PlacementCollisions;
import java.util.Collections;
import java.util.Iterator;
import java.util.function.BiFunction;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.CollisionGetter;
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
 * Yields the voxelized placement shapes before the vanilla block-grid cursor, so entity
 * collision, suffocation and supporting-block lookup see placements without any anchor block.
 */
@Mixin(BlockCollisions.class)
public abstract class BlockCollisionsMixin<T> {
    @Shadow
    @Final
    private AABB box;
    @Shadow
    @Final
    private CollisionGetter collisionGetter;
    @Shadow
    @Final
    private BlockPos.MutableBlockPos pos;
    @Shadow
    @Final
    private BiFunction<BlockPos.MutableBlockPos, VoxelShape, T> resultProvider;
    @Unique
    private Iterator<PlacementCollisions.PlacementCollision> placefree$placements;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void placefree$collectPlacements(CollisionGetter collisionGetter, @Nullable Entity entity, AABB box,
            boolean onlySuffocatingBlocks, BiFunction<BlockPos.MutableBlockPos, VoxelShape, T> resultProvider,
            CallbackInfo ci) {
        this.placefree$placements = collisionGetter instanceof Level level
                ? PlacementCollisions.shapes(level, box, onlySuffocatingBlocks, entity).iterator()
                : Collections.emptyIterator();
    }

    @Inject(method = "computeNext", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/Cursor3D;advance()Z"),
            cancellable = true)
    private void placefree$yieldPlacements(CallbackInfoReturnable<T> cir) {
        if (this.placefree$placements.hasNext()) {
            PlacementCollisions.PlacementCollision collision = this.placefree$placements.next();
            this.pos.set(collision.pos());
            cir.setReturnValue(this.resultProvider.apply(this.pos, collision.shape()));
        }
    }
}

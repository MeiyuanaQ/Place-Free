package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.PlacementService;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EntityGetter;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Ignores the clicked grid cell's entities only during free-placement state resolution. */
@Mixin(EntityGetter.class)
public interface EntityGetterMixin {
    @Inject(method = "isUnobstructed", at = @At("HEAD"), cancellable = true)
    default void placefree$ignorePlacementEntityObstruction(
            @Nullable Entity entity, VoxelShape shape, CallbackInfoReturnable<Boolean> cir) {
        if (PlacementService.shouldIgnorePlacementEntityObstruction()) {
            cir.setReturnValue(true);
        }
    }
}

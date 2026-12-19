package com.youthxin.placefree.mixin.punchy;

import com.youthxin.placefree.placement.client.PlacementClientAttack;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Punchy's {@code MiningActionTracker.resolveState} feeds {@code recordStart/Continue} caching
 * and the per-frame {@code peekTarget()} liveness check with {@code level.getBlockState(pos)}.
 * For a placement cell that query must return the borrowed placement state, otherwise the cached
 * target is never warm and {@code peekTarget()} reports the mining target as gone every frame.
 */
@Mixin(targets = "punchy.client.state.MiningActionTracker", remap = false)
public abstract class MiningActionTrackerMixin {
    @Inject(method = "resolveState", at = @At("HEAD"), cancellable = true)
    private static void placefree$resolvePlacementState(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        @Nullable BlockState state = PlacementClientAttack.placementStateAt(pos);
        if (state != null) {
            cir.setReturnValue(state);
        }
    }
}

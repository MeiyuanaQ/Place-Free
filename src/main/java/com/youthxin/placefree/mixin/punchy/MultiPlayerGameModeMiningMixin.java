package com.youthxin.placefree.mixin.punchy;

import com.youthxin.placefree.placement.client.PlacementClientAttack;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Punchy's mining mixin decides at {@code start/continueDestroyBlock} HEAD whether the target is
 * trackable by querying {@code level.getBlockState(pos)} from its own injected code. Our vanilla
 * redirects cannot cover that call site, so a placement cell reads as air and punchy never starts
 * its mining animation (while also cancelling the vanilla swing). The {@code @Unique} predicate
 * is merged into {@link MultiPlayerGameMode}; this config applies after punchy's (priority 1500)
 * so the method exists. A placement context is trackable; ordinary blocks fall through.
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMiningMixin {
    @Inject(
            method = "punchy$isTrackableMiningTarget(Lnet/minecraft/core/BlockPos;)Z",
            at = @At("HEAD"),
            cancellable = true,
            remap = false)
    private void placefree$trackPlacementTarget(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (PlacementClientAttack.isPlacementContext(pos)) {
            cir.setReturnValue(true);
        }
    }
}

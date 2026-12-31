package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.client.PlacementClientAttack;
import com.youthxin.placefree.placement.client.PlacementGizmoRenderer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs after every vanilla pick so placement targeting sees the fresh hit before the attack
 * keybind reads it. Block placements become synthetic BLOCK hits for vanilla mining; item hits
 * and aim-off during an active session stay MISS. Only the public {@code pick(float)} overload is
 * injected. The captured gizmo is drawn after the optional vanilla hand pass. Shader packs consume
 * it earlier at AFTER_LEVEL, after Iris's solid and translucent hand passes and final pass.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Shadow
    Minecraft minecraft;

    @Inject(method = "pick(F)V", at = @At("RETURN"))
    private void placefree$UpdatePlacementTarget(float partialTicks, CallbackInfo ci) {
        PlacementClientAttack.updateTarget(this.minecraft, partialTicks);
    }

    @Inject(
            method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/util/profiling/ProfilerFiller;pop()V"))
    private void placefree$DrawGizmoAfterHand(DeltaTracker deltaTracker, CallbackInfo ci) {
        PlacementGizmoRenderer.drawAfterHand();
    }
}

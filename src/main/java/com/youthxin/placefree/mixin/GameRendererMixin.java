package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.client.PlacementClientAttack;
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
 * injected.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Shadow
    Minecraft minecraft;

    @Inject(method = "pick(F)V", at = @At("RETURN"))
    private void placefree$UpdatePlacementTarget(float partialTicks, CallbackInfo ci) {
        PlacementClientAttack.updateTarget(this.minecraft);
    }
}

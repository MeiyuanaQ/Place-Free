package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.PlacementInteraction;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Suppresses scheduled ticks reached through the LevelAccessor default methods during capture. */
@Mixin(LevelTicks.class)
public abstract class LevelTicksMixin {
    @Inject(method = "schedule(Lnet/minecraft/world/ticks/ScheduledTick;)V", at = @At("HEAD"), cancellable = true)
    private void placefree$captureScheduleTick(ScheduledTick<?> tick, CallbackInfo ci) {
        if (PlacementInteraction.captureScheduleTick(tick.pos())) {
            ci.cancel();
        }
    }
}

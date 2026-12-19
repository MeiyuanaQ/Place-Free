package com.youthxin.placefree.mixin.jade;

import com.youthxin.placefree.compat.jade.JadePlacementPlugin;
import com.youthxin.placefree.placement.client.PlacementClientAttack;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Single optional entry into Jade's raytrace: at every {@code fire()} return, a current placement
 * replaces Jade's target with its synthetic BLOCK surface hit so both forms (including an item
 * floating in air, where Jade's own target is null) reach Jade's BLOCK tooltip path. Without a
 * placement Jade's original BLOCK/ENTITY/null target is kept. Never writes {@code Minecraft.hitResult}.
 * Bound to Jade 15.11.0's internal {@code RayTracing.fire/target}; {@code defaultRequire=1} surfaces
 * any future incompatibility instead of silently showing a wrong target.
 */
@Mixin(targets = "snownee.jade.overlay.RayTracing", remap = false)
public abstract class RayTracingMixin {
    @Shadow
    @Nullable
    private HitResult target;

    @Inject(method = "fire()V", at = @At("RETURN"))
    private void placefree$afterFire(CallbackInfo ci) {
        this.target = JadePlacementPlugin.bridgeTarget(
                PlacementClientAttack.currentTarget(Minecraft.getInstance()), this.target);
    }
}

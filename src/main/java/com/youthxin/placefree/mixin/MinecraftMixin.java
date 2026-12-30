package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.client.PlacementClientAttack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Supplies a placement's state during vanilla attack branches and routes right-click through the
 * native use pipeline without materializing a grid block.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "startAttack", at = @At("HEAD"))
    private void placefree$beginAttack(CallbackInfoReturnable<Boolean> cir) {
        PlacementClientAttack.beginAttack();
    }

    @Redirect(
            method = "startUseItem",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/Minecraft;hitResult:Lnet/minecraft/world/phys/HitResult;"))
    private HitResult placefree$useItemHitResult(Minecraft minecraft) {
        return PlacementClientAttack.useItemHit(minecraft.hitResult);
    }

    @Redirect(
            method = "startAttack",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState placefree$startAttackState(ClientLevel level, BlockPos pos) {
        return PlacementClientAttack.currentBlockState(level, pos);
    }

    @Redirect(
            method = "continueAttack",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState placefree$continueAttackState(ClientLevel level, BlockPos pos) {
        return PlacementClientAttack.currentBlockState(level, pos);
    }

    @Redirect(
            method = "continueAttack",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/particle/ParticleEngine;addBlockHitEffects(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/BlockHitResult;)V"))
    private void placefree$placementHitParticles(
            ParticleEngine engine, BlockPos pos, BlockHitResult hit) {
        Minecraft minecraft = (Minecraft) (Object) this;
        if (!PlacementClientAttack.spawnHitParticles(minecraft, engine, pos)) {
            engine.addBlockHitEffects(pos, hit);
        }
    }
}

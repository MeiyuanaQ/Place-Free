package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.client.PlacementClientAttack;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Adapts vanilla mining state and packets without materializing a placement in the block grid. */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {
    @Shadow
    private boolean isDestroying;

    @Redirect(
            method = {"startDestroyBlock", "continueDestroyBlock"},
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState placefree$miningState(ClientLevel level, BlockPos pos) {
        return PlacementClientAttack.miningBlockState(level, pos);
    }

    @Redirect(
            method = "stopDestroyBlock",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState placefree$stoppingState(ClientLevel level, BlockPos pos) {
        return PlacementClientAttack.activeBlockState(level, pos);
    }

    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void placefree$destroyPlacementOnly(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (PlacementClientAttack.isPlacementContext(pos)) {
            cir.setReturnValue(true);
        }
    }

    @Redirect(
            method = {"startDestroyBlock", "continueDestroyBlock", "stopDestroyBlock"},
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientLevel;destroyBlockProgress(ILnet/minecraft/core/BlockPos;I)V"))
    private void placefree$placementCracks(ClientLevel level, int breakerId, BlockPos pos, int stage) {
        if (!PlacementClientAttack.updateDestroyProgress(pos, stage, this.isDestroying)) {
            level.destroyBlockProgress(breakerId, pos, stage);
        }
    }

    @Redirect(
            method = {"startDestroyBlock", "stopDestroyBlock", "startPrediction"},
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;send(Lnet/minecraft/network/protocol/Packet;)V"))
    private void placefree$sendDestroyIntent(ClientPacketListener connection, Packet<?> packet) {
        if (!PlacementClientAttack.sendBreakPacket(packet)) {
            connection.send(packet);
        }
    }

    @Inject(method = "sameDestroyTarget", at = @At("RETURN"), cancellable = true)
    private void placefree$checkPlacementIdentity(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && !PlacementClientAttack.matchesActiveTarget(pos)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "startDestroyBlock", at = @At("RETURN"))
    private void placefree$finishInstantStart(
            BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> cir) {
        PlacementClientAttack.finishStart(pos);
    }
}

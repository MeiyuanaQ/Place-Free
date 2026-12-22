package com.youthxin.placefree.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementInteraction;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.client.PlacementClientAttack;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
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

    /**
     * Uses one virtual-origin session for admission and the complete vanilla client prediction.
     * {@code ClientLevel.setBlock} records the virtual pre-write state as the prediction's known
     * server state even though the captured write never touches the grid; re-verify the real grid
     * state afterwards so the block-changed ack can never materialize the placement.
     */
    @WrapMethod(method = "performUseItemOn")
    private InteractionResult placefree$nativeUse(
            LocalPlayer player,
            InteractionHand hand,
            BlockHitResult hit,
            Operation<InteractionResult> original) {
        PlacementTargeting.Target target = PlacementClientAttack.nativeUseTarget(hit);
        if (target == null) {
            return original.call(player, hand, hit);
        }
        Minecraft minecraft = Minecraft.getInstance();
        // Mirror the server's authoritative rejection so the hand loop stops instead of retrying.
        if (!PlacementService.canFreePlace(minecraft.gameMode.getPlayerMode())) {
            return InteractionResult.FAIL;
        }
        BlockPlacement placement = (BlockPlacement) target.placement();
        ItemStack beforeUse = player.getItemInHand(hand).copy();
        InteractionResult result;
        Optional<PlacementInteraction.Captured> captured;
        boolean invalid;
        boolean activity;
        try (PlacementInteraction.Capture capture = new PlacementInteraction.Capture(
                minecraft.level, player, target.blockPos(), placement.state(), PlacementShape.of(placement))) {
            if (!PlacementService.canNativeUse(minecraft.level, target.blockPos(), placement.state())) {
                return InteractionResult.FAIL;
            }
            result = original.call(player, hand, target.localHit());
            captured = capture.finish(result);
            invalid = capture.isInvalid();
            activity = capture.hasActivity();
        }
        minecraft.level.setServerVerifiedBlockState(
                target.blockPos(), minecraft.level.getBlockState(target.blockPos()), 19);
        if (invalid || (result.consumesAction() && captured.isEmpty()) || (!result.consumesAction() && activity)) {
            player.setItemInHand(hand, beforeUse);
            return result.consumesAction() ? InteractionResult.FAIL : result;
        }
        return result;
    }
}

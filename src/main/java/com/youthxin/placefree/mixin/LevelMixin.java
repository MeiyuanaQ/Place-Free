package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.PlacementCollisions;
import com.youthxin.placefree.placement.PlacementInteraction;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Merges placement voxel strikes into the vanilla block raycast for physics clips. OUTLINE (and
 * every other mode) is deliberately left untouched: placement picking and the selection outline
 * use the exact OBB path in {@code PlacementTargeting}; only COLLIDER clips — arrows and
 * other projectile/physics rays — get the voxel approximation.
 */
@Mixin(Level.class)
public abstract class LevelMixin implements BlockGetter {
    @Override
    public BlockHitResult clip(ClipContext context) {
        BlockHitResult result = BlockGetter.super.clip(context);
        if (((ClipContextAccessor) context).placefree$blockShape() != ClipContext.Block.COLLIDER) {
            return result;
        }
        BlockHitResult placementHit = PlacementCollisions.clip((Level) (Object) this, context, result);
        return placementHit != null ? placementHit : result;
    }

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD"),
            cancellable = true)
    private void placefree$capturePlacementState(
            BlockPos pos, BlockState state, int flags, int recursionLeft, CallbackInfoReturnable<Boolean> cir) {
        Boolean captured = PlacementInteraction.captureSetBlock(
                (Level) (Object) this, pos, state, flags, recursionLeft);
        if (captured != null) {
            cir.setReturnValue(captured);
        }
    }

    @Inject(
            method = "playSound(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FF)V",
            at = @At("HEAD"),
            cancellable = true)
    private void placefree$capturePlacementSound(
            @Nullable Player player,
            BlockPos pos,
            SoundEvent sound,
            SoundSource source,
            float volume,
            float pitch,
            CallbackInfo ci) {
        if (PlacementInteraction.captureSound((Level) (Object) this, player, pos, sound, source, volume, pitch)) {
            ci.cancel();
        }
    }
}

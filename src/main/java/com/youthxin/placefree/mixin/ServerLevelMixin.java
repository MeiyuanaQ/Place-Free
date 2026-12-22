package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.PlacementInteraction;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Captures concrete server side effects before they can escape a native use transaction. */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Inject(
            method = "gameEvent(Lnet/minecraft/core/Holder;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/gameevent/GameEvent$Context;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void placefree$capturePlacementGameEvent(
            Holder<GameEvent> event, Vec3 pos, GameEvent.Context context, CallbackInfo ci) {
        if (PlacementInteraction.captureGameEvent(
                (LevelAccessor) (Object) this, event, pos, context)) {
            ci.cancel();
        }
    }

    @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
    private void placefree$capturePlacementEntity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        Boolean captured = PlacementInteraction.captureEntity((LevelAccessor) (Object) this, entity);
        if (captured != null) {
            cir.setReturnValue(captured);
        }
    }

    @Inject(
            method = "playSeededSound(Lnet/minecraft/world/entity/player/Player;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"),
            cancellable = true)
    private void placefree$capturePlacementSound(
            @Nullable Player player,
            double x,
            double y,
            double z,
            Holder<SoundEvent> sound,
            SoundSource source,
            float volume,
            float pitch,
            long seed,
            CallbackInfo ci) {
        if (PlacementInteraction.captureSound(
                (ServerLevel) (Object) this, player, new Vec3(x, y, z), sound, source, volume, pitch, seed)) {
            ci.cancel();
        }
    }

    @Inject(
            method = "playSeededSound(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
            at = @At("HEAD"),
            cancellable = true)
    private void placefree$capturePlacementEntitySound(
            @Nullable Player player,
            Entity entity,
            Holder<SoundEvent> sound,
            SoundSource source,
            float volume,
            float pitch,
            long seed,
            CallbackInfo ci) {
        if (PlacementInteraction.captureUnsupportedSideEffect(
                (LevelAccessor) (Object) this, entity.blockPosition())) {
            ci.cancel();
        }
    }

    @Inject(
            method = "levelEvent(Lnet/minecraft/world/entity/player/Player;ILnet/minecraft/core/BlockPos;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void placefree$capturePlacementLevelEvent(
            @Nullable Player player, int type, BlockPos pos, int data, CallbackInfo ci) {
        if (PlacementInteraction.captureUnsupportedSideEffect((LevelAccessor) (Object) this, pos)) {
            ci.cancel();
        }
    }

    @Inject(method = "globalLevelEvent", at = @At("HEAD"), cancellable = true)
    private void placefree$capturePlacementGlobalLevelEvent(int id, BlockPos pos, int data, CallbackInfo ci) {
        if (PlacementInteraction.captureUnsupportedSideEffect((LevelAccessor) (Object) this, pos)) {
            ci.cancel();
        }
    }

    @Inject(method = "destroyBlockProgress", at = @At("HEAD"), cancellable = true)
    private void placefree$capturePlacementDestroyProgress(int breakerId, BlockPos pos, int progress, CallbackInfo ci) {
        if (PlacementInteraction.captureUnsupportedSideEffect((LevelAccessor) (Object) this, pos)) {
            ci.cancel();
        }
    }
}

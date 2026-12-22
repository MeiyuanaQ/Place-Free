package com.youthxin.placefree.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.youthxin.placefree.placement.PlacementInteraction;
import javax.annotation.Nullable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Transforms client-predicted native feedback and rejects unsupported concrete world effects. */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @WrapMethod(
            method = "playSeededSound(Lnet/minecraft/world/entity/player/Player;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V")
    private void placefree$predictPlacementSound(
            @Nullable Player player,
            double x,
            double y,
            double z,
            Holder<SoundEvent> sound,
            SoundSource source,
            float volume,
            float pitch,
            long seed,
            Operation<Void> original) {
        PlacementInteraction.Feedback feedback = PlacementInteraction.predictSound(
                (ClientLevel) (Object) this, player, new Vec3(x, y, z));
        if (feedback == null) {
            original.call(player, x, y, z, sound, source, volume, pitch, seed);
        } else if (feedback.pos() != null) {
            Vec3 pos = feedback.pos();
            original.call(player, pos.x, pos.y, pos.z, sound, source, volume, pitch, seed);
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

    @WrapMethod(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V")
    private void placefree$predictPlacementParticle(
            ParticleOptions particle,
            double x,
            double y,
            double z,
            double xSpeed,
            double ySpeed,
            double zSpeed,
            Operation<Void> original) {
        PlacementInteraction.Feedback feedback = PlacementInteraction.predictParticle(
                (ClientLevel) (Object) this, new Vec3(x, y, z), new Vec3(xSpeed, ySpeed, zSpeed));
        if (feedback == null) {
            original.call(particle, x, y, z, xSpeed, ySpeed, zSpeed);
        } else if (feedback.pos() != null) {
            Vec3 pos = feedback.pos();
            Vec3 speed = feedback.velocity();
            original.call(particle, pos.x, pos.y, pos.z, speed.x, speed.y, speed.z);
        }
    }

    @WrapMethod(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V")
    private void placefree$predictPlacementForcedParticle(
            ParticleOptions particle,
            boolean forceAlwaysRender,
            double x,
            double y,
            double z,
            double xSpeed,
            double ySpeed,
            double zSpeed,
            Operation<Void> original) {
        PlacementInteraction.Feedback feedback = PlacementInteraction.predictParticle(
                (ClientLevel) (Object) this, new Vec3(x, y, z), new Vec3(xSpeed, ySpeed, zSpeed));
        if (feedback == null) {
            original.call(particle, forceAlwaysRender, x, y, z, xSpeed, ySpeed, zSpeed);
        } else if (feedback.pos() != null) {
            Vec3 pos = feedback.pos();
            Vec3 speed = feedback.velocity();
            original.call(particle, forceAlwaysRender, pos.x, pos.y, pos.z, speed.x, speed.y, speed.z);
        }
    }

    @WrapMethod(method = "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V")
    private void placefree$predictPlacementVisibleParticle(
            ParticleOptions particle,
            double x,
            double y,
            double z,
            double xSpeed,
            double ySpeed,
            double zSpeed,
            Operation<Void> original) {
        PlacementInteraction.Feedback feedback = PlacementInteraction.predictParticle(
                (ClientLevel) (Object) this, new Vec3(x, y, z), new Vec3(xSpeed, ySpeed, zSpeed));
        if (feedback == null) {
            original.call(particle, x, y, z, xSpeed, ySpeed, zSpeed);
        } else if (feedback.pos() != null) {
            Vec3 pos = feedback.pos();
            Vec3 speed = feedback.velocity();
            original.call(particle, pos.x, pos.y, pos.z, speed.x, speed.y, speed.z);
        }
    }

    @WrapMethod(method = "addAlwaysVisibleParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V")
    private void placefree$predictPlacementVisibleForcedParticle(
            ParticleOptions particle,
            boolean ignoreRange,
            double x,
            double y,
            double z,
            double xSpeed,
            double ySpeed,
            double zSpeed,
            Operation<Void> original) {
        PlacementInteraction.Feedback feedback = PlacementInteraction.predictParticle(
                (ClientLevel) (Object) this, new Vec3(x, y, z), new Vec3(xSpeed, ySpeed, zSpeed));
        if (feedback == null) {
            original.call(particle, ignoreRange, x, y, z, xSpeed, ySpeed, zSpeed);
        } else if (feedback.pos() != null) {
            Vec3 pos = feedback.pos();
            Vec3 speed = feedback.velocity();
            original.call(particle, ignoreRange, pos.x, pos.y, pos.z, speed.x, speed.y, speed.z);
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

package com.youthxin.placefree.mixin.sodium;

import com.youthxin.placefree.placement.client.SodiumSectionAdmission;
import net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSectionCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Lets placement-owned air sections reach Sodium's chunk mesh appenders. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.world.LevelSlice", remap = false)
public abstract class LevelSliceMixin {
    @Redirect(
            method = "prepare",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;hasOnlyAir()Z"))
    private static boolean placefree$hasOnlyAir(
            LevelChunkSection section, Level level, SectionPos pos, ClonedChunkSectionCache cache) {
        boolean hasOnlyAir = section.hasOnlyAir();
        return !SodiumSectionAdmission.shouldBuild(
                hasOnlyAir,
                hasOnlyAir && SodiumSectionAdmission.hasPlacements(
                        level, pos.getX(), pos.getY(), pos.getZ()));
    }
}

package com.youthxin.placefree.mixin.sodium;

import com.youthxin.placefree.placement.client.SodiumSectionAdmission;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.tree.RemovableMultiForest;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Admits placement-owned air sections without replacing Sodium's rebuild scheduling. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public abstract class RenderSectionManagerMixin {
    @Shadow
    @Final
    private ClientLevel level;

    @Shadow
    @Final
    private Long2ReferenceMap<RenderSection> sectionByPosition;

    @Shadow
    @Final
    private RemovableMultiForest renderableSectionTree;

    @Redirect(
            method = "onSectionAdded",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;hasOnlyAir()Z"))
    private boolean placefree$hasOnlyAir(LevelChunkSection section, int x, int y, int z) {
        boolean hasOnlyAir = section.hasOnlyAir();
        return !SodiumSectionAdmission.shouldBuild(
                hasOnlyAir,
                hasOnlyAir && SodiumSectionAdmission.hasPlacements(this.level, x, y, z));
    }

    @Inject(method = "scheduleRebuild", at = @At("HEAD"))
    private void placefree$admitForRebuild(int x, int y, int z, boolean important, CallbackInfo ci) {
        RenderSection section = this.sectionByPosition.get(SectionPos.asLong(x, y, z));
        if (section != null) {
            SodiumSectionAdmission.admitForRebuild(
                    this.renderableSectionTree,
                    section,
                    SodiumSectionAdmission.hasPlacements(this.level, x, y, z));
        }
    }
}

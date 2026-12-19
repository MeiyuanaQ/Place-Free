package com.youthxin.placefree.mixin.sodium;

import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.client.PlacementSectionRenderBounds;
import com.youthxin.placefree.placement.client.SodiumSectionVisibility;

import java.util.Optional;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Preserves Sodium's native fast path, then considers placefree's shared expanded bounds. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller", remap = false)
public abstract class OcclusionCullerMixin {
    @Inject(method = "isWithinFrustum", at = @At("RETURN"), cancellable = true)
    private static void placefree$isExpandedSectionVisible(
            Viewport viewport, RenderSection section, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return;
        }
        SectionPos sectionPos = section.getPosition();
        LevelChunk chunk = level.getChunkSource().getChunk(sectionPos.x(), sectionPos.z(), false);
        if (chunk == null) {
            return;
        }
        Optional<PlacementStorage> storage = PlacementStorage.existing(chunk);
        if (storage.isEmpty()) {
            return;
        }
        int originX = section.getOriginX();
        int originY = section.getOriginY();
        int originZ = section.getOriginZ();
        AABB sectionBounds = new AABB(
                originX, originY, originZ,
                originX + 16.0, originY + 16.0, originZ + 16.0);
        AABB expandedBounds = PlacementSectionRenderBounds.view(
                level, sectionPos.asLong(), sectionBounds, storage.get(), minecraft.isSameThread());
        if (SodiumSectionVisibility.isExpandedBoxVisible(
                ((ViewportAccessor) (Object) viewport).placefree$frustum(),
                viewport.getTransform(), sectionBounds, expandedBounds)) {
            cir.setReturnValue(true);
        }
    }
}

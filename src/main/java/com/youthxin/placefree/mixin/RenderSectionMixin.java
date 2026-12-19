package com.youthxin.placefree.mixin;

import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.client.PlacementSectionRenderBounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Includes off-grid placement geometry in the vanilla render section's frustum bounds. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection")
public abstract class RenderSectionMixin {
    @Shadow
    private AABB bb;
    @Shadow
    @Final
    private BlockPos.MutableBlockPos origin;

    @Inject(method = "setOrigin", at = @At("RETURN"))
    private void placefree$resetRenderBounds(int x, int y, int z, CallbackInfo ci) {
        PlacementSectionRenderBounds.invalidate(
                Minecraft.getInstance().level, SectionPos.of(this.origin).asLong());
    }

    /** Compile cancellation can call setDirty on a worker; concurrent-cache removal is safe there. */
    @Inject(method = "setDirty", at = @At("RETURN"))
    private void placefree$markRenderBoundsDirty(boolean playerChanged, CallbackInfo ci) {
        PlacementSectionRenderBounds.invalidate(
                Minecraft.getInstance().level, SectionPos.of(this.origin).asLong());
    }

    @Inject(method = "getBoundingBox", at = @At("HEAD"), cancellable = true)
    private void placefree$getRenderBounds(CallbackInfoReturnable<AABB> cir) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        SectionPos section = SectionPos.of(this.origin);
        PlacementStorage storage = null;
        if (level != null) {
            LevelChunk chunk = level.getChunkSource().getChunk(section.x(), section.z(), false);
            if (chunk != null) {
                storage = PlacementStorage.existing(chunk).orElse(null);
            }
        }
        cir.setReturnValue(PlacementSectionRenderBounds.view(
                level, section.asLong(), this.bb, storage, minecraft.isSameThread()));
    }
}

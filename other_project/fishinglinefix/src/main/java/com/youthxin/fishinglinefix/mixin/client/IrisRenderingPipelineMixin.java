package com.youthxin.fishinglinefix.mixin.client;

import com.youthxin.fishinglinefix.client.rod.LineFixRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs after Iris's solid hand and before it copies solid depth or composites deferred/water buffers. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
abstract class IrisRenderingPipelineMixin {
    @Inject(method = "beginTranslucents()V", at = @At("HEAD"), require = 0)
    private void fishinglinefix$underwaterLines(CallbackInfo ci) {
        LineFixRenderer.beforeComposite(this);
    }
}

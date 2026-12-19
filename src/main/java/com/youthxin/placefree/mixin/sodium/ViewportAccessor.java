package com.youthxin.placefree.mixin.sodium;

import net.caffeinemc.mods.sodium.client.render.viewport.frustum.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes Sodium's exact frustum for the false-verdict placement fallback. */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.viewport.Viewport", remap = false)
public interface ViewportAccessor {
    @Accessor("frustum")
    Frustum placefree$frustum();
}

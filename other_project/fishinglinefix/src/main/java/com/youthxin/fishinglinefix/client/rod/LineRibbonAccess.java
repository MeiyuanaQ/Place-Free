package com.youthxin.fishinglinefix.client.rod;

import org.joml.Vector3f;

/** Added to the main mod's LineRibbon by mixin; public because the target remains in the main mod's package. */
public interface LineRibbonAccess {
    float fishinglinefix$path(Vector3f[] points, float[] widths, float travelled);
}

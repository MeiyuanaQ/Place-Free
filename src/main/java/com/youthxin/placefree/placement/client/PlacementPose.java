package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementTransform;

/**
 * The one place a placement's transform reaches a pose stack, so the selection outline and the
 * baked model rotate and scale exactly like the pick ray's OBB. The caller translates to the
 * placement center first (camera-relative or section-relative).
 */
final class PlacementPose {
    private PlacementPose() {
    }

    static void applyTransform(PoseStack pose, Placement placement) {
        PlacementTransform transform = placement.transform();
        pose.mulPose(transform.toQuaternion());
        float scale = transform.scale();
        pose.scale(scale, scale, scale);
    }
}

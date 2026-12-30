package com.youthxin.placefree.placement.client;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;

/** Shared sheet classification for the measured-item bake and its ghost preview. */
final class PlacementRenderTypes {
    private PlacementRenderTypes() {
    }

    static boolean isGhostSheet(RenderType type) {
        return type == Sheets.cutoutBlockSheet() || type == Sheets.solidBlockSheet()
                || type == Sheets.translucentCullBlockSheet()
                || type == Sheets.translucentItemSheet() || type == RenderType.cutout();
    }

    static boolean isGlint(RenderType type) {
        return type == RenderType.glint() || type == RenderType.glintTranslucent()
                || type == RenderType.entityGlint() || type == RenderType.entityGlintDirect();
    }

    static boolean isTranslucent(RenderType type) {
        return type == RenderType.translucent()
                || type == Sheets.translucentCullBlockSheet()
                || type == Sheets.translucentItemSheet();
    }
}

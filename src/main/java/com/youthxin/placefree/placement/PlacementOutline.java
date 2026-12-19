package com.youthxin.placefree.placement;

/**
 * One outline left behind by a removed placement: the full placement content (anchor, transform,
 * block state or item identity with measured geometry) plus its persistence kind. A remembered
 * outline survives chunk saves; a temporary outline lives only in memory. Item outlines always
 * hold a single item — the restore count comes from the current slot at restore time, never from
 * the removed stack.
 */
public record PlacementOutline(Placement content, boolean remembered) {
    public PlacementOutline {
        if (content instanceof ItemPlacement item && item.count() != 1) {
            content = new ItemPlacement(
                    item.center(), item.stack().copyWithCount(1), item.transform(), item.geometry(),
                    item.rememberOutline());
        }
    }

    public PlacementPos center() {
        return this.content.center();
    }

    public PlacementTransform transform() {
        return this.content.transform();
    }

    public PlacementShape.LocalBox localBox() {
        return this.content.localBox();
    }
}

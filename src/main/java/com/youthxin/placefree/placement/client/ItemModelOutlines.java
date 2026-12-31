package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.world.item.ItemStack;

/** Client-thread cache of model-derived selection outlines. */
final class ItemModelOutlines {
    private static final int CACHE_LIMIT = 256;
    private static final Map<ItemModelSnapshot.CacheKey, ItemOutlineGeometry> CACHE =
            new LinkedHashMap<>(256, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<ItemModelSnapshot.CacheKey, ItemOutlineGeometry> eldest) {
                    return size() > CACHE_LIMIT;
                }
            };

    private ItemModelOutlines() {
    }

    /**
     * Selection outline for the placement's model, in origin-centered local space. Generated sprite
     * models prefer the alpha-mask silhouette outline ({@link ItemAlphaGeometry#outline()}) so only
     * the sprite boundary is drawn rather than every side strip; when alpha extraction fails or the
     * model has no generated sprite sides, falls back to {@link ItemOutlineGeometry#fromQuads}.
     */
    static ItemOutlineGeometry get(ItemPlacement placement, ClientLevel level) {
        ItemGeometry geometry = placement.geometry();
        if (geometry == null || placement.stack().isEmpty()) {
            return ItemOutlineGeometry.EMPTY;
        }
        ItemStack stack = ItemModelEngine.withoutFoil(placement.stack());
        ItemModelShape shape = ItemModelShape.of(stack, level);
        if (!shape.castsShadow()) {
            return ItemOutlineGeometry.EMPTY;
        }
        ItemModelSnapshot.CacheKey key = ItemModelSnapshot.cacheKey(
                stack, shape.model(), geometry.unit());
        synchronized (CACHE) {
            ItemOutlineGeometry cached = CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }
        List<BakedQuad> quads = ItemModelEngine.captureNormalizedQuads(placement, level);
        boolean spriteSides = shape.hasGeneratedSpriteSides();
        ItemOutlineGeometry outline = null;
        if (spriteSides) {
            ItemAlphaGeometry alpha = ItemAlphaGeometry.fromQuads(quads);
            if (alpha != null) {
                outline = alpha.outline();
            }
        }
        if (outline == null) {
            outline = ItemOutlineGeometry.fromQuads(quads, spriteSides);
        }
        synchronized (CACHE) {
            CACHE.put(key, outline);
        }
        return outline;
    }

    static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }
}

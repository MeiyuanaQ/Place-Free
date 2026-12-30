package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.world.item.ItemStack;

/** Shared geometry-only cache for coplanar culling and model-derived outlines. */
final class ItemModelQuads {
    private static final int CACHE_LIMIT = 256;
    private static final Map<ItemModelSnapshot.CacheKey, List<BakedQuad>> CACHE =
            new LinkedHashMap<>(256, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<ItemModelSnapshot.CacheKey, List<BakedQuad>> eldest) {
                    return size() > CACHE_LIMIT;
                }
            };

    private ItemModelQuads() {
    }

    static List<BakedQuad> get(ItemPlacement placement, ClientLevel level) {
        ItemGeometry geometry = placement.geometry();
        if (geometry == null || placement.stack().isEmpty()) {
            return List.of();
        }
        ItemStack stack = ItemModelEngine.withoutFoil(placement.stack());
        ItemModelShape shape = ItemModelShape.of(stack, level);
        if (!shape.castsShadow()) {
            return List.of();
        }
        ItemModelSnapshot.CacheKey key = ItemModelSnapshot.cacheKey(
                stack, shape.model(), geometry.unit());
        synchronized (CACHE) {
            List<BakedQuad> cached = CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }
        List<BakedQuad> quads = List.copyOf(
                ItemModelEngine.captureNormalizedQuadsUncached(placement, level));
        synchronized (CACHE) {
            CACHE.put(key, quads);
        }
        return quads;
    }

    static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }
}

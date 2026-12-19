package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.youthxin.placefree.placefree;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;

/**
 * Client key mappings for free placement. Free placement defaults to Left Alt and the
 * BlockItem form toggle to Alt+X
 * (issue 14, user decision 2026-12-10: Alt+Z proved unusable
 * on the user's Windows machine via external hotkey occupation, program unconfirmed; rebinding
 * restored it). Issue 44 removed the parameter cycle and wheel stepping: placement always uses
 * default parameters.
 * {@link RegisterKeyMappingsEvent} is an IModBusEvent, so registration listens on the MOD bus.
 */
@EventBusSubscriber(modid = placefree.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class PlacementKeyMappings {
    public static final KeyMapping FREE_PLACEMENT = new KeyMapping(
            "key.placefree.free_placement", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, InputConstants.KEY_LALT, "key.categories.placefree");

    public static final KeyMapping TOGGLE_FORM = new KeyMapping(
            "key.placefree.toggle_form", KeyConflictContext.IN_GAME, KeyModifier.ALT,
            InputConstants.Type.KEYSYM, InputConstants.KEY_X, "key.categories.placefree");

    private PlacementKeyMappings() {}

    @SubscribeEvent
    static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(FREE_PLACEMENT);
        event.register(TOGGLE_FORM);
    }
}

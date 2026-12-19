package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placefreeClient;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.Placement;
import com.youthxin.placefree.placement.PlacementOutlineTargeting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/**
 * The free-placement form HUD (issue 14, spec Q24): while the hold-to-enter session is active
 * and a BlockItem is held, names the current placement form centered above the hotbar — a
 * BlockItem's ghost looks alike in both forms. Issue 44 removed the parameter name/value line;
 * placement parameters are always default.
 * Registered as a vanilla GUI layer, so it hides with the rest of the GUI under F1.
 */
@EventBusSubscriber(modid = placefree.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class PlacementFormHud implements LayeredDraw.Layer {
    @SubscribeEvent
    static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(
                VanillaGuiLayers.HOTBAR,
                ResourceLocation.fromNamespaceAndPath(placefree.MODID, "form_hud"),
                new PlacementFormHud());
    }

    @Override
    public void render(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {
        if (!placefreeClient.session().isActive()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }
        // Hovered outline name (restore-display): above the form line and independent of the
        // held item — an item outline names its stack while any item may be held.
        PlacementOutlineTargeting.Target outlineTarget = PlacementClientAttack.currentOutlineTarget();
        if (outlineTarget != null) {
            Component name = nameOf(outlineTarget.outline().content());
            int nameY = guiGraphics.guiHeight() - 52;
            int nameX = (guiGraphics.guiWidth() - minecraft.font.width(name)) / 2;
            guiGraphics.drawString(minecraft.font, name, nameX, nameY, 0xFFFFFF, true);
        }
        if (!(minecraft.player.getMainHandItem().getItem() instanceof BlockItem)) {
            return;
        }
        Component form = Component.translatable(PlacementClientConfig.blockItemForm().translationKey());
        int y = guiGraphics.guiHeight() - 40;
        int x = (guiGraphics.guiWidth() - minecraft.font.width(form)) / 2;
        guiGraphics.drawString(minecraft.font, form, x, y, 0xFFFFFF, true);
    }

    /** The hovered outline's display name: a block placement names its block, an item its stack. */
    private static Component nameOf(Placement placement) {
        if (placement instanceof BlockPlacement block) {
            return block.state().getBlock().getName();
        }
        return ((ItemPlacement) placement).stack().getHoverName();
    }
}

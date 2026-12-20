package com.youthxin.placefree;

import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.placement.ItemPlacement;
import com.youthxin.placefree.placement.PlacementInteractRequestPayload;
import com.youthxin.placefree.placement.PlacementInteraction;
import com.youthxin.placefree.placement.PlacementOutlineTargeting;
import com.youthxin.placefree.placement.PlacementRequestPayload;
import com.youthxin.placefree.placement.PlacementRestoreRequestPayload;
import com.youthxin.placefree.placement.PlacementRetrieveRequestPayload;
import com.youthxin.placefree.placement.PlacementService;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.client.ItemModelEngine;
import com.youthxin.placefree.placement.client.PlacementClientAttack;
import com.youthxin.placefree.placement.client.PlacementClientConfig;
import com.youthxin.placefree.placement.client.PlacementAimOrientation;
import com.youthxin.placefree.placement.client.FreePlacementSession;
import com.youthxin.placefree.placement.client.PlacementKeyMappings;
import com.youthxin.placefree.placement.client.PlacementOutlineRenderer;
import com.youthxin.placefree.placement.client.PlacementCrackRenderer;
import com.youthxin.placefree.placement.client.PlacementDynamicRenderer;
import com.youthxin.placefree.placement.client.PlacementEntityModels;
import com.youthxin.placefree.placement.client.PlacementGizmoRenderer;
import com.youthxin.placefree.placement.client.PlacementPreviewRenderer;
import com.youthxin.placefree.placement.client.PlacementSectionRenderer;
import com.youthxin.placefree.placement.client.PlacementSelection;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.fml.ModContainer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Optional;

// This class will not load on dedicated servers. Accessing client side code from here is safe.
@Mod(value = placefree.MODID, dist = Dist.CLIENT)
@EventBusSubscriber(modid = placefree.MODID, value = Dist.CLIENT)
public class placefreeClient {
    private static final FreePlacementSession SESSION = new FreePlacementSession();

    public placefreeClient(ModContainer modContainer, IEventBus modBus) {
        // The BlockItem form state is a CLIENT config: FML loads it at startup and keeps the
        // file in sync, so the toggle survives restarts (spec Q24).
        modContainer.registerConfig(ModConfig.Type.CLIENT, PlacementClientConfig.spec());
        modBus.addListener(RegisterClientReloadListenersEvent.class, event ->
                event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> {
                    ItemModelEngine.clearModelCache();
                    PlacementEntityModels.clearCache();
                }));
        NeoForge.EVENT_BUS.register(PlacementSectionRenderer.class);
        NeoForge.EVENT_BUS.register(PlacementOutlineRenderer.class);
        NeoForge.EVENT_BUS.register(PlacementCrackRenderer.class);
        NeoForge.EVENT_BUS.register(PlacementPreviewRenderer.class);
        NeoForge.EVENT_BUS.register(PlacementGizmoRenderer.class);
        NeoForge.EVENT_BUS.register(PlacementDynamicRenderer.class);
    }

    public static FreePlacementSession session() {
        return SESSION;
    }

    @SubscribeEvent
    static void onInteractionKeyMappingTriggered(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (event.isAttack()) {
            // The selection chord and gizmo drag own the attack press (selection-gizmo-move):
            // entry-key+left toggles/transfers the handle selection, a plain left press on a
            // visible handle starts the drag. Everything else keeps the item break path.
            if (PlacementSelection.attack(minecraft)) {
                event.setCanceled(true);
                event.setSwingHand(true);
                return;
            }
            PlacementTargeting.Target target = PlacementClientAttack.currentTarget();
            if (target != null
                    && target.placement() instanceof ItemPlacement
                    && PlacementClientAttack.survivalTarget() == null
                    && PlacementClientAttack.tryStartBreaking(minecraft)) {
                event.setCanceled(true);
                event.setSwingHand(true);
            }
            return;
        }
        if (!event.isUseItem()) {
            return;
        }
        boolean held = PlacementKeyMappings.FREE_PLACEMENT.isDown();
        if (tryStartPlacement(minecraft, event.getHand(), held)) {
            event.setCanceled(true);
        }
        // Main-hand right-click uses an item placement: take one, or sneak to restock/take half;
        // an openable block placement (door/trapdoor/fence gate) sends a center-only interact
        // request instead of the native use. Alt keeps its placement/restore priority, and the
        // server re-picks the target and applies its authoritative held stack and sneak state.
        if (!held && event.getHand() == InteractionHand.MAIN_HAND && minecraft.player != null
                && minecraft.level != null
                && PlacementService.canFreePlace(minecraft.gameMode.getPlayerMode())) {
            PlacementTargeting.Target target = PlacementClientAttack.currentTarget();
            if (target != null && target.placement() instanceof ItemPlacement) {
                PacketDistributor.sendToServer(
                        new PlacementRetrieveRequestPayload(target.placement().center()));
                event.setCanceled(true);
                event.setSwingHand(true);
            } else if (target != null && target.placement() instanceof BlockPlacement block
                    && PlacementInteraction.isOpenable(block.state())) {
                PacketDistributor.sendToServer(new PlacementInteractRequestPayload(block.center()));
                event.setCanceled(true);
                event.setSwingHand(true);
            }
        }
    }

    @SubscribeEvent
    static void onMouseButton(InputEvent.MouseButton.Pre event) {
        PlacementSelection.onMouseButton(event.getButton(), event.getAction());
    }

    @SubscribeEvent
    static void onMouseScrolling(InputEvent.MouseScrollingEvent event) {
        if (PlacementSelection.scroll(Minecraft.getInstance(), event.getScrollDeltaY())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        // A screen owns the keyboard (vanilla stops feeding KeyMapping while one is open), so an
        // open screen ends the hold instead of freezing it: no preview ghost while a screen
        // owns input (ticket 41).
        boolean held = minecraft.level != null && minecraft.player != null
                && minecraft.screen == null
                && PlacementKeyMappings.FREE_PLACEMENT.isDown();
        SESSION.setKeyHeld(held, defaultTransformFor(minecraft));
        // Alt+X toggles the persistent BlockItem form, only inside free-placement mode (Q24/Q25).
        // placement-feedback (switch-actionbar): a real switch announces the new form on the
        // action bar through the existing form translation keys; a no-op press stays silent.
        // placement-feedback (switch-sound): the same decision also plays one restrained click;
        // a no-op press plays nothing.
        while (PlacementKeyMappings.TOGGLE_FORM.consumeClick()) {
            Optional<PlacementForm> decision = PlacementClientConfig.switchDecision(
                    SESSION.isActive(), PlacementClientConfig.blockItemForm());
            decision.ifPresent(form -> {
                PlacementClientConfig.setBlockItemForm(form);
                // Adopt the new form's default so the next placement uses the new form's size.
                SESSION.adoptFormDefault(defaultTransformFor(minecraft));
                minecraft.player.displayClientMessage(
                        Component.translatable(form.translationKey()), true);
            });
            PlacementClientConfig.switchSound(decision).ifPresent(sound ->
                    minecraft.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), sound.volume(), sound.pitch()));
        }
        PlacementSelection.tick(minecraft);
        PlacementClientAttack.tick(minecraft);
    }

    /** A disconnect must not carry the selection into the next world. */
    @SubscribeEvent
    static void onLoggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        PlacementSelection.reset();
        PlacementEntityModels.clearCache();
    }

    /**
     * Actual client-side gate, callable from the real-client scenario. Feeds the held key into
     * the free-placement session; returns true only when a free-placement or outline-restore
     * request was sent, and every non-held path stays untouched.
     */
    public static boolean tryStartPlacement(
            Minecraft minecraft, InteractionHand hand, boolean keyHeld) {
        SESSION.setKeyHeld(keyHeld, defaultTransformFor(minecraft));
        if (!keyHeld || hand != InteractionHand.MAIN_HAND) {
            return false;
        }
        if (minecraft.player == null || minecraft.level == null) {
            return false;
        }
        // mayBuild never reaches the client (the abilities packet omits it), so the client gate
        // reads the synced game mode; the server re-checks mayBuild authoritatively.
        if (!PlacementService.canFreePlace(minecraft.gameMode.getPlayerMode())) {
            return false;
        }
        ItemStack stack = minecraft.player.getItemInHand(hand);
        if (stack.isEmpty()) {
            return false;
        }
        // Alt+right-click on a remembered outline with the matching item restores it instead of
        // placing. The outline ray can hit while the vanilla hit is MISS (outlines sit in air
        // cells), so this precedes the placement hit gate; a mismatched stack falls through to
        // the normal placement rules. The server re-validates the declared center.
        Optional<PlacementRestoreRequestPayload> restore = PlacementOutlineTargeting.restoreRequest(
                PlacementClientAttack.currentOutlineTarget(), stack);
        if (restore.isPresent()) {
            PacketDistributor.sendToServer(restore.get());
            return true;
        }
        if (!(minecraft.hitResult instanceof BlockHitResult)
                && PlacementClientAttack.currentTarget() == null) {
            return false;
        }
        ItemGeometry geometry = ItemModelEngine.measure(stack, minecraft.level);
        PacketDistributor.sendToServer(new PlacementRequestPayload(
                SESSION.depth(),
                PlacementAimOrientation.effectiveTransform(minecraft, hand, SESSION.transform()),
                PlacementClientConfig.formFor(stack),
                geometry));
        return true;
    }

    /**
     * Fresh-press default for the held main-hand stack: ITEM form starts at half linear scale
     * (1/8 volume); BLOCK form, empty hands and no player keep identity.
     */
    private static PlacementTransform defaultTransformFor(Minecraft minecraft) {
        if (minecraft.player == null) {
            return PlacementTransform.IDENTITY;
        }
        ItemStack stack = minecraft.player.getItemInHand(InteractionHand.MAIN_HAND);
        if (stack.isEmpty() || PlacementClientConfig.formFor(stack) != PlacementForm.ITEM) {
            return PlacementTransform.IDENTITY;
        }
        return PlacementTransform.ITEM_DEFAULT;
    }
}

package com.youthxin.placefree.placement;

import com.youthxin.placefree.placement.client.ClientPlacementHandler;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Explicit payload registration. The server recomputes the hit from the sending player; the
 * client-supplied depth and transform parameters are both sanitized server-side and applied to
 * the server's own re-picked surface (issues 11/12).
 */
public final class PlacementNetwork {
    private PlacementNetwork() {
    }

    public static void register(RegisterPayloadHandlersEvent event, String version) {
        PayloadRegistrar registrar = event.registrar(version);
        registrar.playToServer(
                PlacementRequestPayload.TYPE, PlacementRequestPayload.STREAM_CODEC, PlacementNetwork::onPlaceRequest);
        registrar.playToClient(
                PlacementPlacedPayload.TYPE, PlacementPlacedPayload.STREAM_CODEC, PlacementNetwork::onPlaced);
        registrar.playToServer(
                BreakPlacementPayload.TYPE, BreakPlacementPayload.STREAM_CODEC, PlacementNetwork::onBreakRequest);
        registrar.playToServer(
                PlacementTransformPayload.TYPE, PlacementTransformPayload.STREAM_CODEC,
                PlacementNetwork::onTransformRequest);
        registrar.playToClient(
                PlacementTransformRejectedPayload.TYPE, PlacementTransformRejectedPayload.STREAM_CODEC,
                PlacementNetwork::onTransformRejected);
        registrar.playToServer(
                PlacementRestoreRequestPayload.TYPE, PlacementRestoreRequestPayload.STREAM_CODEC,
                PlacementNetwork::onRestoreRequest);
        registrar.playToServer(
                PlacementOutlineClearRequestPayload.TYPE, PlacementOutlineClearRequestPayload.STREAM_CODEC,
                PlacementNetwork::onOutlineClearRequest);
        registrar.playToServer(
                PlacementRetrieveRequestPayload.TYPE, PlacementRetrieveRequestPayload.STREAM_CODEC,
                PlacementNetwork::onRetrieveRequest);
        registrar.playToClient(
                PlacementBrokenPayload.TYPE, PlacementBrokenPayload.STREAM_CODEC, PlacementNetwork::onBroken);
        registrar.playToServer(
                PlacementGeometryUpgradePayload.TYPE, PlacementGeometryUpgradePayload.STREAM_CODEC,
                PlacementNetwork::onGeometryUpgradeRequest);
    }

    private static void onPlaceRequest(PlacementRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                PlacementService.place(
                        player.serverLevel(), player, InteractionHand.MAIN_HAND,
                        payload.depth(), payload.transform(), payload.form(), payload.geometry());
            }
        });
    }

    private static void onTransformRequest(PlacementTransformPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                PlacementService.transform(player.serverLevel(), player, payload);
            }
        });
    }

    private static void onTransformRejected(PlacementTransformRejectedPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientPlacementHandler.receive(payload));
    }

    private static void onRestoreRequest(PlacementRestoreRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                // A committed restore changed the main-hand stack; broadcast the container so the
                // authoritative count reaches the client.
                if (PlacementService.restore(player.serverLevel(), player, payload.center()).isPresent()) {
                    player.inventoryMenu.broadcastChanges();
                }
            }
        });
    }

    private static void onOutlineClearRequest(PlacementOutlineClearRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                PlacementService.clearOutline(player.serverLevel(), player, payload.center());
            }
        });
    }

    private static void onRetrieveRequest(PlacementRetrieveRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                PlacementService.retrieveOne(player.serverLevel(), player, payload);
            }
        });
    }

    private static void onPlaced(PlacementPlacedPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientPlacementHandler.receive(payload));
    }

    private static void onBreakRequest(BreakPlacementPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                switch (payload.action()) {
                    case START -> PlacementService.startBreaking(player.serverLevel(), player, payload.target());
                    case STOP -> PlacementService.stopBreaking(player.serverLevel(), player, payload.target());
                    case ABORT -> PlacementService.abortBreaking(player);
                }
            }
        });
    }

    private static void onBroken(PlacementBrokenPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientPlacementHandler.receive(payload));
    }

    private static void onGeometryUpgradeRequest(PlacementGeometryUpgradePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                PlacementService.upgradeGeometry(player.serverLevel(), player, payload);
            }
        });
    }
}

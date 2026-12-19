package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S item-use intent: the gesture names the target's center explicitly. The wire order is the
 * center's x/y/z varints, the same shape as the outline restore. The server re-validates the
 * stored item with a server-side re-pick against the player's own ray; it never trusts a
 * client-reported stack, count or match. No item, quantity or surface data is exported: existence
 * plus the matching gate is the whole claim. The authoritative hand and sneak state select take
 * one, take half or restock.
 */
public record PlacementRetrieveRequestPayload(PlacementPos center) implements CustomPacketPayload {
    public static final Type<PlacementRetrieveRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "retrieve_item"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementRetrieveRequestPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeVarInt(payload.center().x());
                        buffer.writeVarInt(payload.center().y());
                        buffer.writeVarInt(payload.center().z());
                    },
                    buffer -> new PlacementRetrieveRequestPayload(
                            new PlacementPos(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt())));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S block-use intent: the gesture names the target's center explicitly. The wire order is the
 * center's x/y/z varints, the same shape as the item retrieve. The server re-validates the stored
 * block with a server-side re-pick against the player's own ray; it never trusts a client-reported
 * state, position or transform. No surface or state data is exported: existence plus the matching
 * gate is the whole claim. The server-side interaction resolves the new state and the commit
 * replaces the record in place, replaying the sound and resyncing the chunk.
 */
public record PlacementInteractRequestPayload(PlacementPos center) implements CustomPacketPayload {
    public static final Type<PlacementInteractRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "interact_block"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementInteractRequestPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeVarInt(payload.center().x());
                        buffer.writeVarInt(payload.center().y());
                        buffer.writeVarInt(payload.center().z());
                    },
                    buffer -> new PlacementInteractRequestPayload(
                            new PlacementPos(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt())));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

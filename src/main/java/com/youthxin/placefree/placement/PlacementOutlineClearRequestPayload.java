package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S individual outline clear intent (spec §4, D9): the entry-key + sneak + left chord names one
 * outline center, the same 3-varint shape as the restore claim. The server re-validates mayBuild,
 * a remembered outline stored at that center and its own ray re-pick striking that same outline
 * inside the aim region; it never trusts a client-reported hit. Existence is the whole claim — no
 * surface point, normal or content is exported, and there is no batch clear.
 */
public record PlacementOutlineClearRequestPayload(PlacementPos center) implements CustomPacketPayload {
    public static final Type<PlacementOutlineClearRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "clear_outline"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementOutlineClearRequestPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeVarInt(payload.center().x());
                        buffer.writeVarInt(payload.center().y());
                        buffer.writeVarInt(payload.center().z());
                    },
                    buffer -> new PlacementOutlineClearRequestPayload(
                            new PlacementPos(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt())));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

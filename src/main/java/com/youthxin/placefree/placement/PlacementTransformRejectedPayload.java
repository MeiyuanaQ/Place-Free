package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C rejection of one selection transform. The original identity lets the client ignore a
 * delayed rejection that no longer matches its in-flight request; unrelated chunk snapshots
 * carry no gesture-control meaning.
 */
public record PlacementTransformRejectedPayload(Placement original) implements CustomPacketPayload {
    public static final Type<PlacementTransformRejectedPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(placefree.MODID, "placement_transform_rejected"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementTransformRejectedPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> PlacementCodec.write(buffer, payload.original()),
                    buffer -> new PlacementTransformRejectedPayload(PlacementCodec.read(buffer)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

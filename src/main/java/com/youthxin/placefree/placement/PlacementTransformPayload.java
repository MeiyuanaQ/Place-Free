package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S single-entry transform request from the operating client's gizmo selection (S1
 * server-transform); no edit session is required. The original placement identity rides the shared {@link PlacementCodec}
 * wire form — block and item alike, never filtered to one form — plus the requested center and
 * transform. The wire carries identity and requested pose only: the server rebuilds the record
 * from its own stored content, so stack, state and geometry never ride the wire as authority.
 */
public record PlacementTransformPayload(Placement original, PlacementPos center, PlacementTransform transform)
        implements CustomPacketPayload {
    public static final Type<PlacementTransformPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "placement_transform"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementTransformPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        PlacementCodec.write(buffer, payload.original());
                        buffer.writeVarInt(payload.center().x());
                        buffer.writeVarInt(payload.center().y());
                        buffer.writeVarInt(payload.center().z());
                        payload.transform().write(buffer);
                    },
                    buffer -> {
                        Placement original = PlacementCodec.read(buffer);
                        PlacementPos center = new PlacementPos(
                                buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt());
                        return new PlacementTransformPayload(original, center, PlacementTransform.read(buffer));
                    });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

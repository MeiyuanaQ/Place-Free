package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C record of one newly placed object. The fixed-point center, transform and content (block
 * state or item stack with its actual count) travel; the client never supplies any of them.
 */
public record PlacementPlacedPayload(Placement placement) implements CustomPacketPayload {
    public static final Type<PlacementPlacedPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "placement_placed"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementPlacedPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> PlacementCodec.write(buffer, payload.placement()),
                    buffer -> new PlacementPlacedPayload(PlacementCodec.read(buffer)));

    public PlacementPos center() {
        return this.placement.center();
    }

    public PlacementTransform transform() {
        return this.placement.transform();
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C record of one removed placement. The full record lets the client remove exactly the
 * matching entry, never a different placement sharing the cell.
 */
public record PlacementBrokenPayload(Placement placement) implements CustomPacketPayload {
    public static final Type<PlacementBrokenPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "placement_broken"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementBrokenPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> PlacementCodec.write(buffer, payload.placement()),
                    buffer -> new PlacementBrokenPayload(PlacementCodec.read(buffer)));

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

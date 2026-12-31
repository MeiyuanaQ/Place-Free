package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S idempotent geometry upgrade: the full stored placement identity for optimistic
 * concurrency plus the freshly measured current-revision geometry snapshot. The server
 * rebuilds the record from its own stored fields and only ever swaps the geometry.
 */
public record PlacementGeometryUpgradePayload(Placement original, ItemGeometry geometry)
        implements CustomPacketPayload {
    public static final Type<PlacementGeometryUpgradePayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "placement_geometry_upgrade"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementGeometryUpgradePayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        PlacementCodec.write(buffer, payload.original());
                        payload.geometry().write(buffer);
                    },
                    buffer -> new PlacementGeometryUpgradePayload(
                            PlacementCodec.read(buffer), ItemGeometry.read(buffer)));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import javax.annotation.Nullable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C record of one newly placed object, or of one in-place replacement when {@code previous}
 * names the exact replaced record. The fixed-point center, transform and content (block state
 * or item stack with its actual count) travel; the client never supplies any of them.
 */
public record PlacementPlacedPayload(Placement placement, @Nullable Placement previous)
        implements CustomPacketPayload {
    public static final Type<PlacementPlacedPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "placement_placed"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementPlacedPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        PlacementCodec.write(buffer, payload.placement());
                        buffer.writeBoolean(payload.previous() != null);
                        if (payload.previous() != null) {
                            PlacementCodec.write(buffer, payload.previous());
                        }
                    },
                    buffer -> {
                        Placement placement = PlacementCodec.read(buffer);
                        Placement previous = buffer.readBoolean() ? PlacementCodec.read(buffer) : null;
                        return new PlacementPlacedPayload(placement, previous);
                    });

    public PlacementPlacedPayload(Placement placement) {
        this(placement, null);
    }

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

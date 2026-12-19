package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import javax.annotation.Nullable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S request to free-place whatever is held in the main hand in the requested
 * {@link PlacementForm} (issue 14): BlockItems default to BLOCK and Alt+X toggles a persistent
 * client state; the server validates the form against the held item. The server re-picks the hit
 * from the player's own ray; the client supplies the depth parameter, the transform and the
 * requested form: depth and transform are sanitized server-side before being applied to its own
 * surface, and the form is validated against the held item.
 */
public record PlacementRequestPayload(
        double depth, PlacementTransform transform, PlacementForm form, @Nullable ItemGeometry geometry)
        implements CustomPacketPayload {
    public static final Type<PlacementRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "place_placement"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementRequestPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeDouble(payload.depth());
                        payload.transform().write(buffer);
                        buffer.writeEnum(payload.form());
                        ItemGeometry geometry = payload.geometry();
                        buffer.writeBoolean(geometry != null);
                        if (geometry != null) {
                            geometry.write(buffer);
                        }
                    },
                    buffer -> {
                        double depth = buffer.readDouble();
                        PlacementTransform transform = PlacementTransform.read(buffer);
                        PlacementForm form = buffer.readEnum(PlacementForm.class);
                        ItemGeometry geometry = buffer.readBoolean() ? ItemGeometry.read(buffer) : null;
                        return new PlacementRequestPayload(depth, transform, form, geometry);
                    });

    /** No measured snapshot: the server falls back to the item's legacy box. */
    public PlacementRequestPayload(double depth, PlacementTransform transform, PlacementForm form) {
        this(depth, transform, form, null);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

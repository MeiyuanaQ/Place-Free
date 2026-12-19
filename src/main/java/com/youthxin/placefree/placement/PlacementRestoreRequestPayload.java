package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S outline restore intent: the gesture names the target outline's center explicitly. The wire
 * order is the center's x/y/z varints. The server re-validates mayBuild, the stored remembered
 * outline at the named center and the main-hand item source with a server-side outline re-pick
 * against the player's own ray; it never trusts a client-reported match. No surface point, normal
 * or transform is exported: existence plus the matching source is the whole claim, and the
 * restored pose always comes from the stored outline.
 */
public record PlacementRestoreRequestPayload(PlacementPos center) implements CustomPacketPayload {
    public static final Type<PlacementRestoreRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "restore_outline"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PlacementRestoreRequestPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeVarInt(payload.center().x());
                        buffer.writeVarInt(payload.center().y());
                        buffer.writeVarInt(payload.center().z());
                    },
                    buffer -> new PlacementRestoreRequestPayload(
                            new PlacementPos(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt())));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

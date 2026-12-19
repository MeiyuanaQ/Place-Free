package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S break intent only. The server recomputes the target, tool and elapsed ticks from the
 * sending player; the action enum is the entire payload, so nothing here can be forged into
 * an instant break.
 */
public record BreakPlacementPayload(Action action) implements CustomPacketPayload {
    public enum Action {
        START,
        STOP,
        ABORT
    }

    public static final Type<BreakPlacementPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "break_placement"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BreakPlacementPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> buffer.writeVarInt(payload.action().ordinal()),
                    buffer -> {
                        int ordinal = buffer.readVarInt();
                        Action[] actions = Action.values();
                        if (ordinal < 0 || ordinal >= actions.length) {
                            throw new IllegalArgumentException("Unknown break action ordinal: " + ordinal);
                        }
                        return new BreakPlacementPayload(actions[ordinal]);
                    });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

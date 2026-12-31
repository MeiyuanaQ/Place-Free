package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import javax.annotation.Nullable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S break intent bound to a claimed full placement record: START and STOP carry the non-null
 * target the client meant, ABORT may omit it. The server still recomputes the ray pick, tool and
 * elapsed ticks from the sending player and only acts when the claimed record equals that pick.
 */
public record BreakPlacementPayload(Action action, @Nullable Placement target)
        implements CustomPacketPayload {
    public BreakPlacementPayload {
        if (action == null) {
            throw new IllegalArgumentException("Break action must not be null");
        }
        if ((action == Action.START || action == Action.STOP) && target == null) {
            throw new IllegalArgumentException("START and STOP break payloads require a target");
        }
    }

    /** Legacy/ABORT-only shorthand; START and STOP reject the missing target. */
    public BreakPlacementPayload(Action action) {
        this(action, null);
    }

    public enum Action {
        START,
        STOP,
        ABORT
    }

    public static final Type<BreakPlacementPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(placefree.MODID, "break_placement"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BreakPlacementPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, payload) -> {
                        buffer.writeVarInt(payload.action().ordinal());
                        buffer.writeBoolean(payload.target() != null);
                        if (payload.target() != null) {
                            PlacementCodec.write(buffer, payload.target());
                        }
                    },
                    buffer -> {
                        int ordinal = buffer.readVarInt();
                        Action[] actions = Action.values();
                        if (ordinal < 0 || ordinal >= actions.length) {
                            throw new IllegalArgumentException("Unknown break action ordinal: " + ordinal);
                        }
                        Placement target = buffer.readBoolean() ? PlacementCodec.read(buffer) : null;
                        return new BreakPlacementPayload(actions[ordinal], target);
                    });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}

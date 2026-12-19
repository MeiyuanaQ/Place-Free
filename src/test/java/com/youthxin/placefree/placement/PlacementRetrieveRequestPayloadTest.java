package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * s1 C2S retrieve payload: the target center's x/y/z varints, nothing else — the server
 * re-validates the stored item at the named center (session gate or off-field ray re-pick) and
 * never trusts a client-reported stack or count.
 */
class PlacementRetrieveRequestPayloadTest {
    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
    }

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void streamCodecRoundtripsCenters() {
        PlacementPos[] centers = {
            new PlacementPos(8, 8, 8),
            new PlacementPos(-16, -32, -48),
            new PlacementPos(1_000_000, -1_000_000, 512),
            new PlacementPos(Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE)
        };
        for (PlacementPos center : centers) {
            PlacementRetrieveRequestPayload payload = new PlacementRetrieveRequestPayload(center);
            RegistryFriendlyByteBuf buffer = buffer();

            PlacementRetrieveRequestPayload.STREAM_CODEC.encode(buffer, payload);
            PlacementRetrieveRequestPayload decoded = PlacementRetrieveRequestPayload.STREAM_CODEC.decode(buffer);

            assertEquals(payload, decoded);
            assertEquals(0, buffer.readableBytes(), "no trailing bytes after " + center);
        }
    }

    @Test
    void writesCenterVarintsInOrder() {
        PlacementRetrieveRequestPayload payload =
                new PlacementRetrieveRequestPayload(new PlacementPos(-16, 8, 1_000_000));
        RegistryFriendlyByteBuf buffer = buffer();

        PlacementRetrieveRequestPayload.STREAM_CODEC.encode(buffer, payload);

        assertEquals(-16, buffer.readVarInt());
        assertEquals(8, buffer.readVarInt());
        assertEquals(1_000_000, buffer.readVarInt());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void typeIdIsStable() {
        assertEquals(ResourceLocation.fromNamespaceAndPath("placefree", "retrieve_item"),
                PlacementRetrieveRequestPayload.TYPE.id());
    }
}

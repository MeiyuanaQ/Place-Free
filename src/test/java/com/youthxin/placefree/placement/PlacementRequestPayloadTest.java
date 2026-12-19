package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Issues 11/12/14 C2S place payload codec: depth (double), the transform (rotation x/y/z
 * floats, scale float), the requested form enum, then an optional measured item geometry
 * (presence flag, half extents x/y/z, unit). Values are exact in binary, so the decoded record
 * must equal the original field for field.
 */
class PlacementRequestPayloadTest {
    @Test
    void streamCodecRoundtripsDepthTransformAndBlockForm() {
        PlacementRequestPayload payload = new PlacementRequestPayload(
                0.125, new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F),
                PlacementForm.BLOCK, null);
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);

        PlacementRequestPayload.STREAM_CODEC.encode(buffer, payload);

        assertEquals(payload, PlacementRequestPayload.STREAM_CODEC.decode(buffer));
    }

    @Test
    void streamCodecRoundtripsIdentityTransformAndItemForm() {
        PlacementRequestPayload payload = new PlacementRequestPayload(
                0.0, PlacementTransform.IDENTITY, PlacementForm.ITEM,
                new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F));
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);

        PlacementRequestPayload.STREAM_CODEC.encode(buffer, payload);

        assertEquals(payload, PlacementRequestPayload.STREAM_CODEC.decode(buffer));
    }
}

package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.registries.BaseMappedRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Transform request and rejection codecs: placement identity rides the shared {@link PlacementCodec}
 * form — block and item alike, geometry variants included. The request adds its target center
 * (varints) and transform (floats). Values are exact in binary, so decoded payloads must equal
 * the originals field for field; the wire carries identity and requested pose only, never content
 * authority.
 */
class PlacementTransformPayloadTest {
    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() throws Exception {
        NeoForgeTestBootstrap.bootstrap();
        // NeoForge marks the vanilla sync registries in ModifyRegistriesEvent on the mod bus
        // (NeoForgeRegistriesSetup.modifyRegistries); without mod loading that event never fires
        // and ByteBufCodecs refuses ID syncing. Mark the item registry the same way.
        Method setSync = BaseMappedRegistry.class.getDeclaredMethod("setSync", boolean.class);
        setSync.setAccessible(true);
        setSync.invoke(BuiltInRegistries.ITEM, true);
        // NeoForge fills the global block-state ID map in the registry bake (GameData.onBake),
        // which never runs without mod loading; mirror that population so Block.getId/stateById
        // round-trip block placements headlessly.
        if (Block.BLOCK_STATE_REGISTRY.size() == 0) {
            for (Block block : BuiltInRegistries.BLOCK) {
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    Block.BLOCK_STATE_REGISTRY.add(state);
                }
            }
        }
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
    }

    private static PlacementTransformPayload roundtrip(PlacementTransformPayload payload) {
        RegistryFriendlyByteBuf buffer = buffer();
        PlacementTransformPayload.STREAM_CODEC.encode(buffer, payload);
        return PlacementTransformPayload.STREAM_CODEC.decode(buffer);
    }

    @Test
    void streamCodecRoundtripsBlockFormPreservingIdentity() {
        BlockPlacement original = new BlockPlacement(
                new PlacementPos(16, 32, -8),
                Blocks.STONE.defaultBlockState(),
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F));
        PlacementTransformPayload payload = new PlacementTransformPayload(
                original,
                new PlacementPos(20, 30, -12),
                new PlacementTransform(new PlacementRotation(10.5F, 0.0F, 359.5F), 1.0F));

        PlacementTransformPayload decoded = roundtrip(payload);

        assertEquals(payload, decoded);
        BlockPlacement identity = (BlockPlacement) decoded.original();
        assertEquals(original.center(), identity.center());
        assertEquals(original.state(), identity.state());
        assertEquals(original.transform(), identity.transform());
        assertEquals(payload.center(), decoded.center());
        assertEquals(payload.transform(), decoded.transform());
    }

    @Test
    void streamCodecRoundtripsItemFormPreservingCountAndGeometry() {
        ItemPlacement original = new ItemPlacement(
                new PlacementPos(16, 32, -8),
                new ItemStack(Items.APPLE, 3),
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F),
                new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F));
        PlacementTransformPayload payload = new PlacementTransformPayload(
                original,
                new PlacementPos(20, 30, -12),
                new PlacementTransform(new PlacementRotation(10.5F, 0.0F, 359.5F), 1.25F));

        PlacementTransformPayload decoded = roundtrip(payload);

        assertEquals(payload, decoded);
        ItemPlacement identity = (ItemPlacement) decoded.original();
        assertEquals(original.center(), identity.center());
        assertEquals(original.transform(), identity.transform());
        assertEquals(3, identity.count(), "the placement count rides the wire identity");
        assertTrue(ItemStack.isSameItemSameComponents(original.stack(), identity.stack()));
        assertEquals(original.geometry(), identity.geometry());
        assertEquals(payload.center(), decoded.center());
        assertEquals(payload.transform(), decoded.transform());
    }

    @Test
    void streamCodecRoundtripsLegacyItemFormWithoutGeometry() {
        ItemPlacement original = new ItemPlacement(
                new PlacementPos(16, 32, -8), new ItemStack(Items.STONE, 1), PlacementTransform.IDENTITY);
        PlacementTransformPayload payload = new PlacementTransformPayload(
                original, new PlacementPos(16, 32, -8), PlacementTransform.IDENTITY);

        PlacementTransformPayload decoded = roundtrip(payload);

        assertEquals(payload, decoded);
        ItemPlacement identity = (ItemPlacement) decoded.original();
        assertNull(identity.geometry());
        assertEquals(1, identity.count());
    }

    @Test
    void rejectionStreamCodecRoundtripsOriginalIdentity() {
        PlacementTransformRejectedPayload payload = new PlacementTransformRejectedPayload(new BlockPlacement(
                new PlacementPos(16, 32, -8),
                Blocks.STONE.defaultBlockState(),
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F)));
        RegistryFriendlyByteBuf buffer = buffer();

        PlacementTransformRejectedPayload.STREAM_CODEC.encode(buffer, payload);
        PlacementTransformRejectedPayload decoded = PlacementTransformRejectedPayload.STREAM_CODEC.decode(buffer);

        assertEquals(payload, decoded);
    }
}

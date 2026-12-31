package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;
import java.util.List;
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
 * Geometry upgrade request codec: the full placement identity rides {@link PlacementCodec}
 * and the replacement snapshot rides {@link ItemGeometry}; both survive a binary round trip.
 */
class PlacementGeometryUpgradePayloadTest {
    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() throws Exception {
        NeoForgeTestBootstrap.bootstrap();
        Method setSync = BaseMappedRegistry.class.getDeclaredMethod("setSync", boolean.class);
        setSync.setAccessible(true);
        setSync.invoke(BuiltInRegistries.ITEM, true);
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

    private static ItemGeometry geometry(int revision) {
        List<ItemGeometry.PickQuad> quads = List.of(new ItemGeometry.PickQuad(
                new Vec3(-0.25, -0.25, 0.0),
                new Vec3(0.25, -0.25, 0.0),
                new Vec3(0.25, 0.25, 0.0),
                new Vec3(-0.25, 0.25, 0.0)));
        return new ItemGeometry(new Vec3(0.25, 0.25, 0.0625), 1.0F / 16.0F, quads)
                .withRevision(revision);
    }

    private static PlacementGeometryUpgradePayload roundtrip(PlacementGeometryUpgradePayload payload) {
        RegistryFriendlyByteBuf buffer = buffer();
        PlacementGeometryUpgradePayload.STREAM_CODEC.encode(buffer, payload);
        return PlacementGeometryUpgradePayload.STREAM_CODEC.decode(buffer);
    }

    @Test
    void streamCodecRoundtripsOriginalAndCurrentGeometry() {
        ItemPlacement original = new ItemPlacement(
                new PlacementPos(64, 1024, -32),
                new ItemStack(Items.APPLE, 5),
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F),
                geometry(ItemGeometry.CURRENT_REVISION - 1),
                true);
        ItemGeometry replacementGeometry = geometry(ItemGeometry.CURRENT_REVISION);
        PlacementGeometryUpgradePayload payload =
                new PlacementGeometryUpgradePayload(original, replacementGeometry);

        PlacementGeometryUpgradePayload decoded = roundtrip(payload);

        assertEquals(payload, decoded);
        assertEquals(original, decoded.original());
        assertEquals(replacementGeometry, decoded.geometry());
        assertEquals(replacementGeometry.revision(), decoded.geometry().revision());
        assertEquals(1, decoded.geometry().pickQuads().size());
        ItemPlacement decodedItem = (ItemPlacement) decoded.original();
        assertEquals(5, decodedItem.count());
        assertTrue(decodedItem.rememberOutline());
        assertTrue(ItemStack.isSameItemSameComponents(original.stack(), decodedItem.stack()));
        assertEquals(payload.type(), PlacementGeometryUpgradePayload.TYPE);
        assertEquals(placefree.MODID, PlacementGeometryUpgradePayload.TYPE.id().getNamespace());
        assertEquals("placement_geometry_upgrade", PlacementGeometryUpgradePayload.TYPE.id().getPath());
    }

    @Test
    void streamCodecRoundtripsLegacyOriginalWithoutGeometry() {
        ItemPlacement original = new ItemPlacement(
                new PlacementPos(16, 80, 16),
                new ItemStack(Items.STONE, 2),
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 1.25F),
                null,
                false);
        PlacementGeometryUpgradePayload payload = new PlacementGeometryUpgradePayload(
                original, geometry(ItemGeometry.CURRENT_REVISION));

        PlacementGeometryUpgradePayload decoded = roundtrip(payload);

        assertEquals(payload, decoded);
        assertEquals(original.center(), decoded.original().center());
        assertEquals(original.transform(), decoded.original().transform());
        assertFalse(((ItemPlacement) decoded.original()).rememberOutline());
        assertNull(((ItemPlacement) decoded.original()).geometry());
    }
}

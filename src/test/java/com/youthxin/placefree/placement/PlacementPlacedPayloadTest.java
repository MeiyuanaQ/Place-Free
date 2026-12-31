package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PlacementPlacedPayloadTest {
    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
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

    @Test
    void singleArgumentConstructorHasNullPreviousAndRoundTrips() {
        Placement placement = new BlockPlacement(
                new PlacementPos(8, 64, -8), Blocks.STONE.defaultBlockState());
        PlacementPlacedPayload payload = new PlacementPlacedPayload(placement);
        assertNull(payload.previous());

        RegistryFriendlyByteBuf buffer = buffer();
        PlacementPlacedPayload.STREAM_CODEC.encode(buffer, payload);
        PlacementPlacedPayload decoded = PlacementPlacedPayload.STREAM_CODEC.decode(buffer);

        assertEquals(payload, decoded);
        assertNull(decoded.previous());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void previousRecordRoundTripsInFullForBlockAndItemReplacements() {
        PlacementTransform transform =
                new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
        CompoundTag data = new CompoundTag();
        data.putInt("Custom", 7);
        Placement originalBlock = new BlockPlacement(
                new PlacementPos(8, 64, -8), Blocks.OAK_SIGN.defaultBlockState(), transform, true, data);
        Placement replacementBlock = new BlockPlacement(
                new PlacementPos(8, 64, -8), Blocks.BIRCH_PLANKS.defaultBlockState(), transform, false);
        PlacementPlacedPayload blockPayload =
                new PlacementPlacedPayload(replacementBlock, originalBlock);

        RegistryFriendlyByteBuf blockBuffer = buffer();
        PlacementPlacedPayload.STREAM_CODEC.encode(blockBuffer, blockPayload);
        assertEquals(blockPayload, PlacementPlacedPayload.STREAM_CODEC.decode(blockBuffer));
        assertEquals(0, blockBuffer.readableBytes());

        Placement originalItem = new ItemPlacement(
                new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 3), transform, null, true);
        Placement replacementItem = new ItemPlacement(
                new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 5), transform, null, true);
        PlacementPlacedPayload itemPayload =
                new PlacementPlacedPayload(replacementItem, originalItem);

        RegistryFriendlyByteBuf itemBuffer = buffer();
        PlacementPlacedPayload.STREAM_CODEC.encode(itemBuffer, itemPayload);
        assertEquals(itemPayload, PlacementPlacedPayload.STREAM_CODEC.decode(itemBuffer));
        assertEquals(0, itemBuffer.readableBytes());
    }
}

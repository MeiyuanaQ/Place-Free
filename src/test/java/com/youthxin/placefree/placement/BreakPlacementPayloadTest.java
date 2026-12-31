package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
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
 * Target-bound break payload: START and STOP carry the full placement record the press/session
 * meant, ABORT may omit it. Wire identity is the full record (item stack count/components,
 * transform, geometry and marker included), never the shared center alone.
 */
class BreakPlacementPayloadTest {
    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() throws Exception {
        NeoForgeTestBootstrap.bootstrap();
        // Same headless codec bootstrap as PlacementOutlineTest: item holder IDs need a synced
        // item registry and Block.getId needs the baked block-state ID map.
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

    private static BreakPlacementPayload roundtrip(BreakPlacementPayload payload) {
        RegistryFriendlyByteBuf buffer = buffer();
        BreakPlacementPayload.STREAM_CODEC.encode(buffer, payload);
        BreakPlacementPayload decoded = BreakPlacementPayload.STREAM_CODEC.decode(buffer);
        assertEquals(0, buffer.readableBytes(), "no trailing bytes after payload");
        return decoded;
    }

    @Test
    void startPayloadRoundtripsFullItemTarget() {
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.125, 0.0625), 1.0F);
        PlacementTransform transform = new PlacementTransform(
                new PlacementRotation(10.0F, 25.0F, -15.0F), 0.75F);
        ItemPlacement item = new ItemPlacement(
                new PlacementPos(40, 72, -24), new ItemStack(Items.STONE, 7), transform, geometry, true);
        BreakPlacementPayload payload = new BreakPlacementPayload(BreakPlacementPayload.Action.START, item);

        BreakPlacementPayload decoded = roundtrip(payload);

        assertEquals(payload, decoded);
        assertEquals(item, decoded.target());
        assertEquals(BreakPlacementPayload.Action.START, decoded.action());
    }

    @Test
    void stopPayloadRoundtripsBlockTarget() {
        PlacementTransform transform = new PlacementTransform(
                new PlacementRotation(5.0F, 45.0F, 0.0F), 0.5F);
        BlockPlacement block = new BlockPlacement(
                new PlacementPos(16, 64, 16), Blocks.FURNACE.defaultBlockState(), transform, false);
        BreakPlacementPayload payload = new BreakPlacementPayload(BreakPlacementPayload.Action.STOP, block);

        BreakPlacementPayload decoded = roundtrip(payload);

        assertEquals(payload, decoded);
        assertEquals(block, decoded.target());
        assertEquals(BreakPlacementPayload.Action.STOP, decoded.action());
    }

    @Test
    void targetIdentityIsFullRecordNotCenter() {
        PlacementPos center = new PlacementPos(40, 64, 40);
        ItemPlacement count3 = new ItemPlacement(center, new ItemStack(Items.STONE, 3));
        ItemPlacement count5 = new ItemPlacement(center, new ItemStack(Items.STONE, 5));
        ItemPlacement dirt = new ItemPlacement(center, new ItemStack(Items.DIRT, 3));
        assertEquals(count3.center(), count5.center());
        assertEquals(count3.center(), dirt.center());

        BreakPlacementPayload decoded3 = roundtrip(
                new BreakPlacementPayload(BreakPlacementPayload.Action.START, count3));
        BreakPlacementPayload decoded5 = roundtrip(
                new BreakPlacementPayload(BreakPlacementPayload.Action.START, count5));
        BreakPlacementPayload decodedDirt = roundtrip(
                new BreakPlacementPayload(BreakPlacementPayload.Action.START, dirt));

        assertEquals(count3, decoded3.target());
        assertNotEquals(decoded3.target(), decoded5.target());
        assertNotEquals(decoded3.target(), decodedDirt.target());
    }

    @Test
    void startAndStopRejectMissingTarget() {
        assertThrows(IllegalArgumentException.class,
                () -> new BreakPlacementPayload(BreakPlacementPayload.Action.START, null));
        assertThrows(IllegalArgumentException.class,
                () -> new BreakPlacementPayload(BreakPlacementPayload.Action.STOP, null));
    }

    @Test
    void abortAllowsNullTargetAndLegacySingleArgConstructor() {
        BreakPlacementPayload abort = new BreakPlacementPayload(BreakPlacementPayload.Action.ABORT);
        assertEquals(BreakPlacementPayload.Action.ABORT, abort.action());
        assertNull(abort.target());
        assertEquals(new BreakPlacementPayload(BreakPlacementPayload.Action.ABORT, null), abort);
        assertEquals(abort, roundtrip(abort));
    }

    @Test
    void typeIdIsStable() {
        assertEquals(ResourceLocation.fromNamespaceAndPath("placefree", "break_placement"),
                BreakPlacementPayload.TYPE.id());
    }
}

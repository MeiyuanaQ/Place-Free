package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounterException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Block-entity snapshot slice: the optional {@link CompoundTag} is a defensive deep copy at
 * construction, on every accessor read and through {@code withPose}/{@code withState}; the shared
 * {@link PlacementCodec} round-trips both snapshot and snapshot-less records with no leftover
 * bytes, keeps the snapshot-less (MODEL) binary form unchanged, and enforces vanilla's 2 MiB
 * {@link ByteBufCodecs#COMPOUND_TAG} decode quota while a snapshot just under that quota survives.
 */
class PlacementBlockEntityTest {
    private static final PlacementPos CENTER = new PlacementPos(8, 64, -8);
    private static final BlockState STATE = Blocks.STONE.defaultBlockState();
    private static final PlacementTransform TRANSFORM =
            new PlacementTransform(new PlacementRotation(15.0F, 30.0F, 45.0F), 0.75F);
    private static final int VANILLA_NBT_QUOTA = 2 * 1024 * 1024;

    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
        // NeoForge fills the global block-state ID map in the registry bake (GameData.onBake),
        // which never runs without mod loading; mirror that population so Block.getId/stateById
        // round-trip block placements headlessly (same pattern as PlacementOutlineTest).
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

    /** A non-trivial snapshot: scalar fields plus a nested compound and a byte array. */
    private static CompoundTag snapshot() {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:chest");
        tag.putInt("version", 3);
        CompoundTag nested = new CompoundTag();
        nested.putString("lock", "key");
        tag.put("container", nested);
        tag.putByteArray("payload", new byte[] {1, 2, 3});
        return tag;
    }

    @Test
    void constructorCopiesSnapshotDefensively() {
        CompoundTag input = snapshot();
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, false, input);

        // Mutating the caller's tag (including nested content) must not leak into the record.
        input.putString("id", "mutated");
        input.getCompound("container").putString("lock", "mutated");

        assertEquals("minecraft:chest", placement.blockEntityData().getString("id"));
        assertEquals("key", placement.blockEntityData().getCompound("container").getString("lock"));
    }

    @Test
    void accessorReturnsIndependentDeepCopy() {
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, false, snapshot());

        CompoundTag first = placement.blockEntityData();
        CompoundTag second = placement.blockEntityData();
        assertNotSame(first, second);

        first.putString("id", "mutated");
        first.getCompound("container").putString("lock", "mutated");

        assertEquals("minecraft:chest", placement.blockEntityData().getString("id"));
        assertEquals("key", placement.blockEntityData().getCompound("container").getString("lock"));
    }

    @Test
    void nullSnapshotStaysNullAcrossConstructors() {
        assertNull(new BlockPlacement(CENTER, STATE).blockEntityData());
        assertNull(new BlockPlacement(CENTER, STATE, TRANSFORM).blockEntityData());
        assertNull(new BlockPlacement(CENTER, STATE, TRANSFORM, true).blockEntityData());
        assertNull(new BlockPlacement(CENTER, STATE, TRANSFORM, true, null).blockEntityData());
    }

    @Test
    void withPoseRetainsSnapshotAndAppliesPose() {
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, true, snapshot());
        PlacementPos newCenter = new PlacementPos(16, 32, 8);
        PlacementTransform newTransform =
                new PlacementTransform(new PlacementRotation(0.0F, 90.0F, 0.0F), 0.5F);

        BlockPlacement moved = placement.withPose(newCenter, newTransform);

        assertEquals(newCenter, moved.center());
        assertEquals(newTransform, moved.transform());
        assertEquals(STATE, moved.state());
        assertTrue(moved.rememberOutline());
        assertEquals(placement.blockEntityData(), moved.blockEntityData());

        BlockPlacement bare = new BlockPlacement(CENTER, STATE, TRANSFORM, true);
        assertNull(bare.withPose(newCenter, newTransform).blockEntityData());
    }

    @Test
    void withStateRetainsSnapshotAndPose() {
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, true, snapshot());
        BlockState newState = Blocks.DIRT.defaultBlockState();

        BlockPlacement changed = placement.withState(newState);

        assertEquals(newState, changed.state());
        assertEquals(CENTER, changed.center());
        assertEquals(TRANSFORM, changed.transform());
        assertTrue(changed.rememberOutline());
        assertEquals(placement.blockEntityData(), changed.blockEntityData());

        BlockPlacement bare = new BlockPlacement(CENTER, STATE, TRANSFORM, true);
        assertNull(bare.withState(newState).blockEntityData());
    }

    @Test
    void codecRoundtripsSnapshotPlacement() {
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, true, snapshot());

        RegistryFriendlyByteBuf buffer = buffer();
        PlacementCodec.write(buffer, placement);
        BlockPlacement decoded = assertInstanceOf(BlockPlacement.class, PlacementCodec.read(buffer));

        assertEquals(placement, decoded);
        assertEquals(placement.blockEntityData(), decoded.blockEntityData());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void codecRoundtripsSnapshotlessPlacement() {
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, true);

        RegistryFriendlyByteBuf buffer = buffer();
        PlacementCodec.write(buffer, placement);
        BlockPlacement decoded = assertInstanceOf(BlockPlacement.class, PlacementCodec.read(buffer));

        assertEquals(placement, decoded);
        assertNull(decoded.blockEntityData());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void snapshotlessModelRecordKeepsOriginalBinaryForm() {
        // The snapshot is purely additive: a snapshot-less (MODEL) record and a snapshot record
        // that differ only in content share an identical prefix, and the legacy form still ends
        // with the optional-absent marker, so old snapshot-less records are unregressed.
        BlockPlacement bare = new BlockPlacement(CENTER, STATE, TRANSFORM, true);
        BlockPlacement withSnapshot = new BlockPlacement(CENTER, STATE, TRANSFORM, true, snapshot());

        RegistryFriendlyByteBuf bareBuffer = buffer();
        PlacementCodec.write(bareBuffer, bare);
        RegistryFriendlyByteBuf snapshotBuffer = buffer();
        PlacementCodec.write(snapshotBuffer, withSnapshot);

        byte[] bareBytes = ByteBufUtil.getBytes(bareBuffer);
        byte[] snapshotBytes = ByteBufUtil.getBytes(snapshotBuffer);
        int marker = bareBytes.length - 1;

        assertEquals(0, bareBytes[marker]);
        assertEquals(1, snapshotBytes[marker]);
        assertArrayEquals(Arrays.copyOf(bareBytes, marker), Arrays.copyOf(snapshotBytes, marker));
    }

    @Test
    void oversizedSnapshotRejectedAtVanillaDecodeQuota() {
        CompoundTag huge = new CompoundTag();
        huge.putByteArray("payload", new byte[3 * 1024 * 1024]);

        // Vanilla COMPOUND_TAG has no write-side quota: encoding the oversized tag succeeds and
        // produces the over-limit decode input. The 2 MiB cap is a decode-only contract.
        ByteBuf nbt = Unpooled.buffer();
        ByteBufCodecs.COMPOUND_TAG.encode(nbt, huge);
        assertTrue(nbt.readableBytes() > VANILLA_NBT_QUOTA);
        assertThrows(NbtAccounterException.class, () -> ByteBufCodecs.COMPOUND_TAG.decode(nbt));

        // The same oversized snapshot on the placement wire is rejected by PlacementCodec.read.
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, false, huge);
        RegistryFriendlyByteBuf frame = buffer();
        PlacementCodec.write(frame, placement);
        assertThrows(NbtAccounterException.class, () -> PlacementCodec.read(frame));
    }

    @Test
    void snapshotNearDecodeQuotaRoundtrips() {
        // A byte-array snapshot whose accounted size sits just under the 2 MiB decode quota must
        // still round-trip; the fixed overhead is far smaller than the 16 KiB safety margin.
        CompoundTag near = new CompoundTag();
        near.putByteArray("payload", new byte[VANILLA_NBT_QUOTA - 16384]);
        BlockPlacement placement = new BlockPlacement(CENTER, STATE, TRANSFORM, true, near);

        RegistryFriendlyByteBuf buffer = buffer();
        PlacementCodec.write(buffer, placement);
        BlockPlacement decoded = assertInstanceOf(BlockPlacement.class, PlacementCodec.read(buffer));

        assertEquals(placement, decoded);
        assertArrayEquals(
                near.getByteArray("payload"), decoded.blockEntityData().getByteArray("payload"));
        assertEquals(0, buffer.readableBytes());
    }
}

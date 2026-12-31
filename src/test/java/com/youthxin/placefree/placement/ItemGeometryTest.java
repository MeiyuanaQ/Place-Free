package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Pick-quad grid contract on the measured item geometry snapshot. */
class ItemGeometryTest {
    private static final Vec3 HALF_EXTENTS = new Vec3(0.25, 0.25, 0.125);
    private static final float UNIT = 1.0F;
    private static final int PICK_QUAD_LIMIT = 128;
    private static RegistryAccess registries;

    @BeforeAll
    static void bootstrap() throws Exception {
        NeoForgeTestBootstrap.bootstrap();
        java.lang.reflect.Method setSync = net.neoforged.neoforge.registries.BaseMappedRegistry.class
                .getDeclaredMethod("setSync", boolean.class);
        setSync.setAccessible(true);
        setSync.invoke(BuiltInRegistries.ITEM, true);
        if (net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.size() == 0) {
            for (net.minecraft.world.level.block.Block block : BuiltInRegistries.BLOCK) {
                for (net.minecraft.world.level.block.state.BlockState state
                        : block.getStateDefinition().getPossibleStates()) {
                    net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.add(state);
                }
            }
        }
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    @Test
    void legacyTwoArgConstructorKeepsEmptyPickGrid() {
        ItemGeometry geometry = new ItemGeometry(HALF_EXTENTS, UNIT);

        assertTrue(geometry.pickQuads().isEmpty());
        assertEquals(geometry, ItemGeometry.sanitize(geometry));
    }

    @Test
    void threeArgConstructorExposesPickQuads() {
        List<ItemGeometry.PickQuad> quads = List.of(quad(0.1));

        ItemGeometry geometry = new ItemGeometry(HALF_EXTENTS, UNIT, quads);

        assertEquals(quads, geometry.pickQuads());
        assertEquals(geometry, ItemGeometry.sanitize(geometry));
    }

    @Test
    void pickQuadCountLimitIsExplicitAndBounded() {
        assertEquals(PICK_QUAD_LIMIT, ItemGeometry.MAX_PICK_QUADS);
        assertTrue(ItemGeometry.MAX_PICK_QUADS <= 256);

        List<ItemGeometry.PickQuad> atLimit = new ArrayList<>();
        for (int i = 0; i < PICK_QUAD_LIMIT; i++) {
            atLimit.add(quad(0.05 + i * 0.001));
        }
        ItemGeometry valid = new ItemGeometry(HALF_EXTENTS, UNIT, atLimit);
        assertEquals(atLimit, ItemGeometry.sanitize(valid).pickQuads());

        List<ItemGeometry.PickQuad> overLimit = new ArrayList<>(atLimit);
        overLimit.add(quad(0.2));
        assertNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, overLimit)));
    }

    @Test
    void nonFiniteAndOutOfBoundsPickVerticesAreRejectedBySanitize() {
        ItemGeometry.PickQuad nanQuad = new ItemGeometry.PickQuad(
                new Vec3(Double.NaN, 0.0, 0.0), new Vec3(0.1, 0.0, 0.0),
                new Vec3(0.1, 0.1, 0.0), new Vec3(0.0, 0.1, 0.0));
        ItemGeometry.PickQuad infiniteQuad = new ItemGeometry.PickQuad(
                new Vec3(0.0, 0.0, 0.0), new Vec3(Double.POSITIVE_INFINITY, 0.0, 0.0),
                new Vec3(0.1, 0.1, 0.0), new Vec3(0.0, 0.1, 0.0));
        ItemGeometry.PickQuad outOfBoundsQuad = new ItemGeometry.PickQuad(
                new Vec3(0.75, 0.0, 0.0), new Vec3(0.1, 0.0, 0.0),
                new Vec3(0.1, 0.1, 0.0), new Vec3(0.0, 0.1, 0.0));

        assertNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, List.of(nanQuad))));
        assertNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, List.of(infiniteQuad))));
        assertNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, List.of(outOfBoundsQuad))));
        assertNotNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, List.of(quad(0.1)))));
    }

    @Test
    void nullGridElementsAreRejectedAndListIsDefensivelyImmutable() {
        assertNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, null)));
        assertNull(ItemGeometry.sanitize(new ItemGeometry(
                HALF_EXTENTS, UNIT, Arrays.asList((ItemGeometry.PickQuad) null))));
        ItemGeometry.PickQuad nullVertex = new ItemGeometry.PickQuad(
                new Vec3(0.0, 0.0, 0.0), null, new Vec3(0.1, 0.1, 0.0), new Vec3(0.0, 0.1, 0.0));
        assertNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, List.of(nullVertex))));

        List<ItemGeometry.PickQuad> source = new ArrayList<>(List.of(quad(0.1)));
        ItemGeometry geometry = new ItemGeometry(HALF_EXTENTS, UNIT, source);
        source.clear();
        assertEquals(1, geometry.pickQuads().size());
        assertThrows(UnsupportedOperationException.class,
                () -> geometry.pickQuads().add(quad(0.2)));
    }

    @Test
    void pickQuadsRoundtripThroughWireAndPlacementCodec() {
        List<ItemGeometry.PickQuad> quads = List.of(
                quad(0.125),
                new ItemGeometry.PickQuad(
                        new Vec3(-0.25, -0.0625, 0.03125), new Vec3(0.1875, -0.0625, 0.03125),
                        new Vec3(0.1875, 0.125, 0.0625), new Vec3(-0.25, 0.125, 0.0625)));
        ItemGeometry geometry = new ItemGeometry(HALF_EXTENTS, 1.25F, quads);

        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            geometry.write(buffer);
            ItemGeometry decoded = ItemGeometry.read(buffer);
            assertEquals(geometry, decoded);
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }

        ItemPlacement expected = new ItemPlacement(
                new PlacementPos(40, 64, -24), new ItemStack(Items.STONE, 3),
                PlacementTransform.IDENTITY, geometry, true);
        RegistryFriendlyByteBuf placementBuffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            PlacementCodec.write(placementBuffer, expected);
            Placement decoded = PlacementCodec.read(placementBuffer);
            assertTrue(decoded instanceof ItemPlacement);
            ItemPlacement decodedItem = (ItemPlacement) decoded;
            assertEquals(expected.center(), decodedItem.center());
            assertTrue(ItemStack.matches(expected.stack(), decodedItem.stack()));
            assertEquals(expected.transform(), decodedItem.transform());
            assertEquals(expected.rememberOutline(), decodedItem.rememberOutline());
            assertEquals(geometry, decodedItem.geometry());
            assertEquals(quads, decodedItem.geometry().pickQuads());
            assertEquals(0, placementBuffer.readableBytes());
        } finally {
            placementBuffer.release();
        }

        ItemGeometry legacy = new ItemGeometry(HALF_EXTENTS, UNIT);
        RegistryFriendlyByteBuf legacyBuffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            legacy.write(legacyBuffer);
            ItemGeometry decodedLegacy = ItemGeometry.read(legacyBuffer);
            assertNotNull(decodedLegacy);
            assertEquals(legacy, decodedLegacy);
            assertTrue(decodedLegacy.pickQuads().isEmpty());
            assertEquals(0, legacyBuffer.readableBytes());
        } finally {
            legacyBuffer.release();
        }
    }

    @Test
    void legacyConstructorsDefaultToLegacyRevisionAndWithRevisionUpgrades() {
        assertEquals(0, ItemGeometry.LEGACY_REVISION);
        assertEquals(1, ItemGeometry.ALPHA_REVISION);
        assertEquals(ItemGeometry.ALPHA_REVISION, ItemGeometry.CURRENT_REVISION);

        ItemGeometry twoArg = new ItemGeometry(HALF_EXTENTS, UNIT);
        assertEquals(ItemGeometry.LEGACY_REVISION, twoArg.revision());
        List<ItemGeometry.PickQuad> quads = List.of(quad(0.1));
        ItemGeometry threeArg = new ItemGeometry(HALF_EXTENTS, UNIT, quads);
        assertEquals(ItemGeometry.LEGACY_REVISION, threeArg.revision());

        ItemGeometry alpha = threeArg.withRevision(ItemGeometry.ALPHA_REVISION);
        assertEquals(ItemGeometry.ALPHA_REVISION, alpha.revision());
        assertEquals(HALF_EXTENTS, alpha.halfExtents());
        assertEquals(UNIT, alpha.unit());
        assertEquals(quads, alpha.pickQuads());
        assertEquals(threeArg, alpha.withRevision(ItemGeometry.LEGACY_REVISION));
    }

    @Test
    void alphaRevisionSurvivesSanitizeAndWireInOrderAfterUnit() {
        ItemGeometry alpha = new ItemGeometry(HALF_EXTENTS, 1.25F, List.of(quad(0.125)), ItemGeometry.ALPHA_REVISION);
        assertEquals(alpha, ItemGeometry.sanitize(alpha));

        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            alpha.write(buffer);
            assertEquals((float) HALF_EXTENTS.x, buffer.readFloat());
            assertEquals((float) HALF_EXTENTS.y, buffer.readFloat());
            assertEquals((float) HALF_EXTENTS.z, buffer.readFloat());
            assertEquals(1.25F, buffer.readFloat());
            assertEquals(ItemGeometry.ALPHA_REVISION, buffer.readVarInt());
            assertEquals(1, buffer.readVarInt());
            assertEquals(4 * 3 * 4, buffer.readableBytes());
        } finally {
            buffer.release();
        }

        RegistryFriendlyByteBuf roundtrip = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            alpha.write(roundtrip);
            assertEquals(alpha, ItemGeometry.read(roundtrip));
            assertEquals(0, roundtrip.readableBytes());
        } finally {
            roundtrip.release();
        }
    }

    @Test
    void invalidRevisionIsRejectedBySanitizeAndWire() {
        ItemGeometry negative = new ItemGeometry(HALF_EXTENTS, UNIT, List.of(), -1);
        ItemGeometry unknown = new ItemGeometry(HALF_EXTENTS, UNIT, List.of(), 2);
        assertNull(ItemGeometry.sanitize(negative));
        assertNull(ItemGeometry.sanitize(unknown));

        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            unknown.write(buffer);
            assertThrows(IllegalArgumentException.class, () -> ItemGeometry.read(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    void pickQuadsOutsideCoarseHalfExtentsAreSupportedWithoutChangingCoarseBox() {
        ItemGeometry.PickQuad beyondCoarseX = new ItemGeometry.PickQuad(
                new Vec3(0.375, -0.0625, 0.0), new Vec3(0.375, 0.0625, 0.0),
                new Vec3(0.375, 0.0625, 0.125), new Vec3(0.375, -0.0625, 0.125));
        ItemGeometry geometry = new ItemGeometry(new Vec3(0.25, 0.25, 0.125), UNIT, List.of(beyondCoarseX));

        assertEquals(geometry, ItemGeometry.sanitize(geometry));
        assertEquals(geometry.box(), new PlacementShape.LocalBox(new Vec3(0.25, 0.25, 0.125), Vec3.ZERO));

        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            geometry.write(buffer);
            assertEquals(geometry, ItemGeometry.read(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void vertexLimitBoundaryIsExactOnMemoryAndWire() {
        double limit = ItemGeometry.MAX_HALF_EXTENT;
        ItemGeometry.PickQuad atLimit = new ItemGeometry.PickQuad(
                new Vec3(limit, 0.0, 0.0), new Vec3(-limit, 0.0, 0.0),
                new Vec3(-limit, limit, 0.0), new Vec3(limit, limit, 0.0));
        assertNotNull(ItemGeometry.sanitize(new ItemGeometry(HALF_EXTENTS, UNIT, List.of(atLimit))));

        ItemGeometry.PickQuad beyondLimit = new ItemGeometry.PickQuad(
                new Vec3(limit + 0.001, 0.0, 0.0), new Vec3(-limit, 0.0, 0.0),
                new Vec3(-limit, limit, 0.0), new Vec3(limit, limit, 0.0));
        ItemGeometry invalid = new ItemGeometry(HALF_EXTENTS, UNIT, List.of(beyondLimit));
        assertNull(ItemGeometry.sanitize(invalid));

        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            invalid.write(buffer);
            assertNull(ItemGeometry.read(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    void maxHalfExtentIsFloatExactAndSurvivesWireRoundtrip() {
        double limit = ItemGeometry.MAX_HALF_EXTENT;
        assertEquals((float) limit, limit, 0.0);
        assertTrue((float) limit <= limit);
        assertTrue(0.5 < limit);

        ItemGeometry.PickQuad boundaryQuad = new ItemGeometry.PickQuad(
                new Vec3(-limit, -limit, -limit), new Vec3(limit, -limit, -limit),
                new Vec3(limit, limit, -limit), new Vec3(-limit, limit, -limit));
        ItemGeometry boundary = new ItemGeometry(
                new Vec3(limit, limit, limit), UNIT, List.of(boundaryQuad), ItemGeometry.ALPHA_REVISION);
        assertNotNull(ItemGeometry.sanitize(boundary));

        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            boundary.write(buffer);
            assertEquals(boundary, ItemGeometry.read(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }

        double bigger = Math.nextUp((float) limit);
        ItemGeometry invalidExtents = new ItemGeometry(new Vec3(bigger, 0.25, 0.25), UNIT, List.of());
        ItemGeometry invalidQuad = new ItemGeometry(HALF_EXTENTS, UNIT, List.of(new ItemGeometry.PickQuad(
                new Vec3(bigger, 0.0, 0.0), new Vec3(0.1, 0.0, 0.0),
                new Vec3(0.1, 0.1, 0.0), new Vec3(0.0, 0.1, 0.0))));
        assertNull(ItemGeometry.sanitize(invalidExtents));
        assertNull(ItemGeometry.sanitize(invalidQuad));

        for (ItemGeometry invalid : List.of(invalidExtents, invalidQuad)) {
            RegistryFriendlyByteBuf invalidBuffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
            try {
                invalid.write(invalidBuffer);
                assertNull(ItemGeometry.read(invalidBuffer));
            } finally {
                invalidBuffer.release();
            }
        }
    }

    private static ItemGeometry.PickQuad quad(double offset) {
        return new ItemGeometry.PickQuad(
                new Vec3(-offset, -offset, -offset),
                new Vec3(offset, -offset, -offset),
                new Vec3(offset, offset, -offset),
                new Vec3(-offset, offset, -offset));
    }
}

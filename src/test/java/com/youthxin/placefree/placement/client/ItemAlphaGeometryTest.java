package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.NativeImage;
import com.youthxin.placefree.placement.ItemGeometry;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceMetadata;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ItemAlphaGeometryTest {
    private static final double DELTA = 1.0E-4;

    private final List<NativeImage> images = new ArrayList<>();
    private final List<SpriteContents> contents = new ArrayList<>();

    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @AfterEach
    void closeSprites() {
        for (SpriteContents content : contents) {
            content.close();
        }
        for (NativeImage image : images) {
            image.close();
        }
        contents.clear();
        images.clear();
    }

    @Test
    void alphaThresholdSeparates25From26() {
        TextureAtlasSprite sprite = sprite(16, 16, 256, 256, 32, 64);
        fill(sprite, 0);
        pixel(sprite, 8, 8, 26);
        pixel(sprite, 2, 2, 25);

        ItemAlphaGeometry geometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.53125F, sprite)));

        assertNotNull(geometry);
        List<ItemGeometry.PickQuad> quads = geometry.pickQuads();
        assertEquals(1, quads.size());
        ItemGeometry.PickQuad q = quads.get(0);
        assertEquals(-0.03125, minX(q), DELTA);
        assertEquals(0.09375, maxX(q), DELTA);
        assertEquals(-0.09375, minY(q), DELTA);
        assertEquals(0.03125, maxY(q), DELTA);
        for (Vec3 v : corners(q)) {
            assertEquals(0.03125, v.z, DELTA);
        }
        assertPerimeterOrder(q);
        assertFalse(geometry.outline().isEmpty());
    }

    @Test
    void allTransparentOrNoFullSpanZFaceReturnsNull() {
        TextureAtlasSprite transparent = sprite(16, 16, 256, 256, 16, 32);
        fill(transparent, 25);

        assertNull(ItemAlphaGeometry.fromQuads(null));
        assertNull(ItemAlphaGeometry.fromQuads(List.of()));
        assertNull(ItemAlphaGeometry.fromQuads(List.of(zQuad(Direction.NORTH, 0.5F, transparent))));

        TextureAtlasSprite opaque = sprite(16, 16, 256, 256, 16, 32);
        fill(opaque, 255);
        List<BakedQuad> onlySides = List.of(
                sideQuad(Direction.WEST, opaque), sideQuad(Direction.UP, opaque));
        assertNull(ItemAlphaGeometry.fromQuads(onlySides));

        BakedQuad partialUvZ = quad(Direction.NORTH, new float[][] {
            {0.0F, 1.0F, 0.5F}, {0.0F, 0.0F, 0.5F}, {0.5F, 0.0F, 0.5F}, {0.5F, 1.0F, 0.5F}},
                spriteUvs(opaque, 0, 0, 8, 16, 16, 16), opaque);
        assertNull(ItemAlphaGeometry.fromQuads(List.of(partialUvZ)));
    }

    @Test
    void sideStripsAndPartialUvQuadsAreExcludedFromMixedCapture() {
        TextureAtlasSprite sprite = sprite(16, 16, 128, 128, 20, 36);
        fill(sprite, 0);
        block(sprite, 4, 4, 2, 2, 255);
        BakedQuad south = zQuad(Direction.SOUTH, 0.53125F, sprite);
        BakedQuad side = sideQuad(Direction.EAST, sprite);
        BakedQuad partial = quad(Direction.NORTH, new float[][] {
            {0.0F, 1.0F, 0.47F}, {0.0F, 0.0F, 0.47F}, {0.5F, 0.0F, 0.47F}, {0.5F, 1.0F, 0.47F}},
                spriteUvs(sprite, 0, 0, 8, 16, 16, 16), sprite);

        ItemAlphaGeometry withExtras = ItemAlphaGeometry.fromQuads(List.of(side, partial, south));
        ItemAlphaGeometry plain = ItemAlphaGeometry.fromQuads(List.of(south));

        assertNotNull(withExtras);
        assertNotNull(plain);
        assertEquals(plain.pickQuads(), withExtras.pickQuads());
        assertEquals(plain.outline().segments(), withExtras.outline().segments());
    }

    @Test
    void transparentCornerYieldsMatchingFrontBackSilhouettes() {
        TextureAtlasSprite sprite = sprite(16, 16, 256, 128, 40, 20);
        fill(sprite, 255);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                pixel(sprite, x, y, 0);
            }
        }

        ItemAlphaGeometry geometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.NORTH, 0.4375F, sprite),
                zQuad(Direction.SOUTH, 0.5625F, sprite)));

        assertNotNull(geometry);
        assertEquals(12, geometry.outline().segmentCount());
        assertTrue(hasUndirectedEdge(geometry.outline().segments(),
                -0.5, 0.25, -0.0625, -0.25, 0.25, -0.0625));
        assertTrue(hasUndirectedEdge(geometry.outline().segments(),
                -0.25, 0.5, -0.0625, -0.25, 0.25, -0.0625));
        assertTrue(hasUndirectedEdge(geometry.outline().segments(),
                -0.5, 0.25, 0.0625, -0.25, 0.25, 0.0625));
        assertTrue(hasUndirectedEdge(geometry.outline().segments(),
                -0.25, 0.5, 0.0625, -0.25, 0.25, 0.0625));

        Set<String> negativeZ = new HashSet<>();
        Set<String> positiveZ = new HashSet<>();
        for (ItemOutlineGeometry.Segment s : geometry.outline().segments()) {
            String key = xyKey(s);
            if (Math.abs(s.z1() + 0.0625F) < 1.0E-4F && Math.abs(s.z2() + 0.0625F) < 1.0E-4F) {
                negativeZ.add(key);
            } else if (Math.abs(s.z1() - 0.0625F) < 1.0E-4F && Math.abs(s.z2() - 0.0625F) < 1.0E-4F) {
                positiveZ.add(key);
            } else {
                throw new AssertionError("Unexpected outline Z plane: " + s);
            }
        }
        assertEquals(negativeZ, positiveZ);
    }

    @Test
    void uvMirroredCarrierFaceMapsThroughUvsNotFixedAxes() {
        TextureAtlasSprite sprite = sprite(16, 16, 128, 128, 32, 16);
        fill(sprite, 0);
        block(sprite, 1, 1, 2, 2, 255);

        BakedQuad mirrored = quad(Direction.SOUTH, new float[][] {
            {0.0F, 1.0F, 0.5F}, {0.0F, 0.0F, 0.5F}, {1.0F, 0.0F, 0.5F}, {1.0F, 1.0F, 0.5F}},
                new float[][] {
                    {sprite.getU(1.0F), sprite.getV(0.0F)},
                    {sprite.getU(1.0F), sprite.getV(1.0F)},
                    {sprite.getU(0.0F), sprite.getV(1.0F)},
                    {sprite.getU(0.0F), sprite.getV(0.0F)}}, sprite);

        ItemAlphaGeometry geometry = ItemAlphaGeometry.fromQuads(List.of(mirrored));

        assertNotNull(geometry);
        assertEquals(1, geometry.pickQuads().size());
        ItemGeometry.PickQuad q = geometry.pickQuads().get(0);
        assertEquals(0.28125, minX(q), DELTA);
        assertEquals(0.46875, maxX(q), DELTA);
        assertPerimeterOrder(q);
    }

    @Test
    void hdTextureInflatesPickByHalfOriginalTexel() {
        TextureAtlasSprite sprite = sprite(128, 128, 512, 512, 64, 96);
        fill(sprite, 0);
        pixel(sprite, 64, 64, 255);

        ItemAlphaGeometry geometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.5F, sprite)));

        assertNotNull(geometry);
        assertEquals(1, geometry.pickQuads().size());
        ItemGeometry.PickQuad q = geometry.pickQuads().get(0);
        assertEquals(-0.00390625, minX(q), DELTA);
        assertEquals(0.03515625, maxX(q), DELTA);
        assertEquals(-0.03515625, minY(q), DELTA);
        assertEquals(0.00390625, maxY(q), DELTA);
        assertEquals(5.0 / 128.0, maxX(q) - minX(q), DELTA);
    }

    @Test
    void nonSquareTextureInflatesEachAxisByHalfOriginalTexel() {
        TextureAtlasSprite tall = sprite(16, 32, 256, 256, 64, 96);
        fill(tall, 0);
        block(tall, 4, 8, 2, 8, 255);

        ItemAlphaGeometry tallGeometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.5F, tall)));

        assertNotNull(tallGeometry);
        assertEquals(1, tallGeometry.pickQuads().size());
        ItemGeometry.PickQuad tallQuad = tallGeometry.pickQuads().get(0);
        assertEquals(-0.28125, minX(tallQuad), DELTA);
        assertEquals(-0.09375, maxX(tallQuad), DELTA);
        assertEquals(-0.015625, minY(tallQuad), DELTA);
        assertEquals(0.265625, maxY(tallQuad), DELTA);
        assertPerimeterOrder(tallQuad);

        TextureAtlasSprite wide = sprite(32, 16, 256, 256, 128, 64);
        fill(wide, 0);
        block(wide, 8, 4, 8, 4, 255);

        ItemAlphaGeometry wideGeometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.5F, wide)));

        assertNotNull(wideGeometry);
        assertEquals(1, wideGeometry.pickQuads().size());
        ItemGeometry.PickQuad wideQuad = wideGeometry.pickQuads().get(0);
        assertEquals(-0.265625, minX(wideQuad), DELTA);
        assertEquals(0.015625, maxX(wideQuad), DELTA);
        assertEquals(-0.03125, minY(wideQuad), DELTA);
        assertEquals(0.28125, maxY(wideQuad), DELTA);
        assertPerimeterOrder(wideQuad);
    }

    @Test
    void pickQuadsClampToSafetyBoundsAndAreValid() {
        TextureAtlasSprite sprite = sprite(16, 16, 128, 128, 8, 24);
        fill(sprite, 255);

        ItemAlphaGeometry geometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.53F, sprite)));

        assertNotNull(geometry);
        List<ItemGeometry.PickQuad> quads = geometry.pickQuads();
        assertEquals(1, quads.size());
        ItemGeometry.PickQuad q = quads.get(0);
        assertEquals(-0.5, minX(q), 1.0E-6);
        assertEquals(0.5, maxX(q), 1.0E-6);
        assertEquals(-0.5, minY(q), 1.0E-6);
        assertEquals(0.5, maxY(q), 1.0E-6);
        for (Vec3 v : corners(q)) {
            assertTrue(Math.abs(v.z) <= 0.5);
        }
        assertPerimeterOrder(q);
        ItemGeometry stored = new ItemGeometry(new Vec3(0.5, 0.5, 0.5), 1.0F, quads);
        assertTrue(stored.isValid());
        assertThrows(UnsupportedOperationException.class, () -> quads.clear());
    }

    @Test
    void borderPixelInflationClampsAtPositiveHalf() {
        TextureAtlasSprite sprite = sprite(16, 16, 128, 128, 8, 24);
        fill(sprite, 0);
        block(sprite, 15, 15, 1, 1, 255);

        ItemAlphaGeometry geometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.5F, sprite)));

        assertNotNull(geometry);
        ItemGeometry.PickQuad q = geometry.pickQuads().get(0);
        assertEquals(0.5, maxX(q), 1.0E-6);
        assertEquals(-0.5, minY(q), 1.0E-6);
        assertTrue(minX(q) < 0.5 && maxY(q) < 0.5 && maxY(q) > -0.5);
    }

    @Test
    void fragmentedMaskRetriesLowerResolutionWithinLimits() {
        TextureAtlasSprite sprite = sprite(16, 16, 128, 128, 12, 28);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                pixel(sprite, x, y, (x + y) % 2 == 0 ? 255 : 0);
            }
        }

        ItemAlphaGeometry geometry = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.5F, sprite)));

        assertNotNull(geometry);
        assertFalse(geometry.pickQuads().isEmpty());
        assertTrue(geometry.pickQuads().size() <= ItemGeometry.MAX_PICK_QUADS);
        assertFalse(geometry.outline().isEmpty());
        assertTrue(geometry.outline().segmentCount() <= 4096);
    }

    @Test
    void multiLayerSpritesAndUniqueFramesTakeAlphaUnion() {
        TextureAtlasSprite layer0 = sprite(16, 16, 128, 128, 0, 16);
        fill(layer0, 0);
        block(layer0, 2, 2, 2, 2, 255);
        TextureAtlasSprite layer1 = sprite(16, 16, 128, 128, 32, 16);
        fill(layer1, 0);
        block(layer1, 10, 10, 2, 2, 255);

        ItemAlphaGeometry layered = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.5F, layer0),
                zQuad(Direction.SOUTH, 0.52F, layer1)));
        assertNotNull(layered);
        assertEquals(2, layered.pickQuads().size());

        NativeImage image = new NativeImage(16, 32, true);
        images.add(image);
        SpriteContents animatedContents = new SpriteContents(
                ResourceLocation.parse("placefree:test/animated"), new FrameSize(16, 16), image,
                ResourceMetadata.EMPTY);
        contents.add(animatedContents);
        TextureAtlasSprite animated = new TextureAtlasSprite(
                TextureAtlas.LOCATION_BLOCKS, animatedContents, 128, 128, 48, 32) {
        };
        fill(animated, 0);
        block(animated, 3, 3, 2, 2, 255);
        for (int y = 16; y < 32; y++) {
            for (int x = 10; x < 12; x++) {
                image.setPixelRGBA(x, y, rgba(255));
            }
        }

        ItemAlphaGeometry union = ItemAlphaGeometry.fromQuads(List.of(
                zQuad(Direction.SOUTH, 0.5F, animated)));
        assertNotNull(union);
        assertEquals(2, union.pickQuads().size());
        boolean hasLeft = union.pickQuads().stream()
                .anyMatch(q -> Math.abs(minX(q) + 0.34375) < DELTA && Math.abs(maxX(q) + 0.15625) < DELTA);
        boolean hasRight = union.pickQuads().stream()
                .anyMatch(q -> Math.abs(minX(q) - 0.09375) < DELTA && Math.abs(maxX(q) - 0.28125) < DELTA);
        assertTrue(hasLeft && hasRight, "both unique frame blocks contribute to the union");
    }

    @Test
    void partiallyDegeneratePickQuadsRetryInsteadOfReturningIncompleteGrid() {
        TextureAtlasSprite sprite = sprite(16, 16, 128, 128, 8, 24);
        fill(sprite, 0);
        block(sprite, 2, 4, 3, 4, 255);
        block(sprite, 12, 4, 3, 4, 255);

        float z = 0.5F;
        float[][] positions = {
            {0.0F, 0.8F, z}, {0.0F, 0.2F, z}, {1.6F, 0.2F, z}, {1.6F, 0.8F, z}};
        float[][] uvs = spriteUvs(sprite, new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}});
        BakedQuad mixed = quad(Direction.SOUTH, positions, uvs, sprite);

        TextureAtlasSprite insideOnly = sprite(16, 16, 128, 128, 40, 24);
        fill(insideOnly, 0);
        block(insideOnly, 2, 4, 3, 4, 255);
        BakedQuad insideQuad = quad(Direction.SOUTH, positions,
                spriteUvs(insideOnly, new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}}), insideOnly);
        assertNotNull(ItemAlphaGeometry.fromQuads(List.of(insideQuad)));

        assertNull(ItemAlphaGeometry.fromQuads(List.of(mixed)));
    }

    @Test
    void thinDiagonalSliverWithWideBoundsIsRejectedByCrossProductArea() {
        TextureAtlasSprite sprite = sprite(16, 16, 128, 128, 8, 24);
        fill(sprite, 255);

        float z = 0.5F;
        float[][] positions = {
            {0.6F, 0.6F, z}, {0.9F, 0.9F, z},
            {0.900001F, 0.899999F, z}, {0.600001F, 0.599999F, z}};
        float[][] uvs = spriteUvs(sprite, new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}});
        BakedQuad sliver = quad(Direction.SOUTH, positions, uvs, sprite);

        assertNull(ItemAlphaGeometry.fromQuads(List.of(sliver)));
    }

    private TextureAtlasSprite sprite(int w, int h, int atlasW, int atlasH, int offsetX, int offsetY) {
        NativeImage image = new NativeImage(w, h, true);
        images.add(image);
        SpriteContents content = new SpriteContents(
                ResourceLocation.parse("placefree:test/sprite"), new FrameSize(w, h), image,
                ResourceMetadata.EMPTY);
        contents.add(content);
        return new TextureAtlasSprite(
                TextureAtlas.LOCATION_BLOCKS, content, atlasW, atlasH, offsetX, offsetY) {
        };
    }

    private static void fill(TextureAtlasSprite sprite, int alpha) {
        NativeImage image = sprite.contents().getOriginalImage();
        int value = rgba(alpha);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setPixelRGBA(x, y, value);
            }
        }
    }

    private static void block(TextureAtlasSprite sprite, int x0, int y0, int w, int h, int alpha) {
        NativeImage image = sprite.contents().getOriginalImage();
        for (int y = y0; y < y0 + h; y++) {
            for (int x = x0; x < x0 + w; x++) {
                image.setPixelRGBA(x, y, rgba(alpha));
            }
        }
    }

    private static void pixel(TextureAtlasSprite sprite, int x, int y, int alpha) {
        sprite.contents().getOriginalImage().setPixelRGBA(x, y, rgba(alpha));
    }

    private static int rgba(int alpha) {
        return ((alpha & 0xFF) << 24) | 0x00FFFFFF;
    }

    private static BakedQuad zQuad(Direction direction, float capturedZ, TextureAtlasSprite sprite) {
        float[][] positions;
        float[][] uvFractions;
        if (direction == Direction.SOUTH) {
            positions = new float[][] {
                {0.0F, 1.0F, capturedZ}, {0.0F, 0.0F, capturedZ},
                {1.0F, 0.0F, capturedZ}, {1.0F, 1.0F, capturedZ}};
            uvFractions = new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
        } else {
            positions = new float[][] {
                {1.0F, 1.0F, capturedZ}, {1.0F, 0.0F, capturedZ},
                {0.0F, 0.0F, capturedZ}, {0.0F, 1.0F, capturedZ}};
            uvFractions = new float[][] {{1, 0}, {1, 1}, {0, 1}, {0, 0}};
        }
        return quad(direction, positions, spriteUvs(sprite, uvFractions), sprite);
    }

    private static BakedQuad sideQuad(Direction direction, TextureAtlasSprite sprite) {
        return quad(direction, new float[][] {
            {0.5F, 0.5F, 0.5F}, {0.5F, 1.0F, 0.5F},
            {0.5F, 1.0F, 0.5625F}, {0.5F, 0.5F, 0.5625F}},
                spriteUvs(sprite, 0, 0, 1, 16, 16, 16), sprite);
    }

    private static float[][] spriteUvs(TextureAtlasSprite sprite, float[][] fractions) {
        float[][] uvs = new float[fractions.length][2];
        for (int i = 0; i < fractions.length; i++) {
            uvs[i][0] = sprite.getU(fractions[i][0]);
            uvs[i][1] = sprite.getV(fractions[i][1]);
        }
        return uvs;
    }

    private static float[][] spriteUvs(TextureAtlasSprite sprite, float u0, float v0,
            float u1, float v1, int w, int h) {
        return new float[][] {
            {sprite.getU(u0 / w), sprite.getV(v0 / h)},
            {sprite.getU(u0 / w), sprite.getV(v1 / h)},
            {sprite.getU(u1 / w), sprite.getV(v1 / h)},
            {sprite.getU(u1 / w), sprite.getV(v0 / h)}};
    }

    private static BakedQuad quad(Direction direction, float[][] positions, float[][] uvs,
            TextureAtlasSprite sprite) {
        int[] vertices = new int[32];
        for (int v = 0; v < 4; v++) {
            int base = v * 8;
            vertices[base] = Float.floatToRawIntBits(positions[v][0]);
            vertices[base + 1] = Float.floatToRawIntBits(positions[v][1]);
            vertices[base + 2] = Float.floatToRawIntBits(positions[v][2]);
            vertices[base + 3] = -1;
            vertices[base + 4] = Float.floatToRawIntBits(uvs[v][0]);
            vertices[base + 5] = Float.floatToRawIntBits(uvs[v][1]);
            vertices[base + 6] = 0x00F000F0;
        }
        return new BakedQuad(vertices, -1, direction, sprite, true, true);
    }

    private static List<Vec3> corners(ItemGeometry.PickQuad q) {
        return List.of(q.a(), q.b(), q.c(), q.d());
    }

    private static double minX(ItemGeometry.PickQuad q) {
        return Math.min(Math.min(q.a().x, q.b().x), Math.min(q.c().x, q.d().x));
    }

    private static double maxX(ItemGeometry.PickQuad q) {
        return Math.max(Math.max(q.a().x, q.b().x), Math.max(q.c().x, q.d().x));
    }

    private static double minY(ItemGeometry.PickQuad q) {
        return Math.min(Math.min(q.a().y, q.b().y), Math.min(q.c().y, q.d().y));
    }

    private static double maxY(ItemGeometry.PickQuad q) {
        return Math.max(Math.max(q.a().y, q.b().y), Math.max(q.c().y, q.d().y));
    }

    private static void assertPerimeterOrder(ItemGeometry.PickQuad q) {
        Vec3[] p = {q.a(), q.b(), q.c(), q.d()};
        Double sign = null;
        for (int i = 0; i < 4; i++) {
            Vec3 e1 = p[(i + 1) % 4].subtract(p[i]);
            Vec3 e2 = p[(i + 2) % 4].subtract(p[(i + 1) % 4]);
            double crossZ = e1.x * e2.y - e1.y * e2.x;
            assertTrue(Math.abs(crossZ) > 1.0E-8, "collinear consecutive edges: " + q);
            double s = Math.signum(crossZ);
            if (sign == null) {
                sign = s;
            } else {
                assertEquals(sign, s, 0.0, "quad corners must walk perimeter without bowtie");
            }
        }
    }

    private static boolean hasUndirectedEdge(List<ItemOutlineGeometry.Segment> segments,
            double x1, double y1, double z1, double x2, double y2, double z2) {
        for (ItemOutlineGeometry.Segment s : segments) {
            boolean forward = close(s.x1(), x1) && close(s.y1(), y1) && close(s.z1(), z1)
                    && close(s.x2(), x2) && close(s.y2(), y2) && close(s.z2(), z2);
            boolean backward = close(s.x1(), x2) && close(s.y1(), y2) && close(s.z1(), z2)
                    && close(s.x2(), x1) && close(s.y2(), y1) && close(s.z2(), z1);
            if (forward || backward) {
                return true;
            }
        }
        return false;
    }

    private static String xyKey(ItemOutlineGeometry.Segment s) {
        String a = String.format(java.util.Locale.ROOT, "%.4f,%.4f", s.x1(), s.y1());
        String b = String.format(java.util.Locale.ROOT, "%.4f,%.4f", s.x2(), s.y2());
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    private static boolean close(float actual, double expected) {
        return Math.abs(actual - expected) < DELTA;
    }
}

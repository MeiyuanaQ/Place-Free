package com.youthxin.placefree.gametest;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.placement.BlockPlacement;
import com.youthxin.placefree.placement.PlacementTargeting;
import com.youthxin.placefree.placement.PlacementPos;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementShape;
import com.youthxin.placefree.placement.PlacementStorage;
import com.youthxin.placefree.placement.PlacementTransform;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Issue 08 collision and picking: a full-block placement supports a standing entity, rotated and
 * scaled placements collide within 1/16 of their exact OBB (never as a bounding-box fill), an
 * arrow is blocked by the collision shape, the exact-OBB ray strikes a rotated face and
 * {@code placeAgainst} yields the hand-computed flush center, and the voxel strike agrees with
 * the exact strike within 1/16. Expectations are hand-computed literals; the production geometry
 * is only ever the thing under test, never the source of an expected value.
 *
 * <p>Arena note: the template is [1,2,1] with its stone at relative SUPPORT=(0,1,0); the only
 * free interior cell is C = SUPPORT.above() and the vanilla framework encases the structure with
 * a barrier LID at relative (0,3,0) = supportY+2. The standing and arrow tests open that lid with
 * {@code helper.setBlock} (arena setup, as the sibling suites swap the support for slabs/stairs)
 * so an entity can rest above the placement top at supportY+2; no test ever writes C itself.
 * Standing/walking and arrow-blocking visuals belong to the user's Windows real-machine pass.
 */
@GameTestHolder(placefree.MODID)
@PrefixGameTestTemplate(false)
public final class PlacementCollisionGameTests {
    private static final String STRUCTURE = "basic_block_placement";
    private static final int UNITS_PER_BLOCK = PlacementPos.UNITS_PER_BLOCK;

    // StructureUtils.prepareTestStructure places the structure block one below the template
    // origin, so the template's [0,0,0] stone sits at relative (0,1,0).
    private static final BlockPos SUPPORT = new BlockPos(0, 1, 0);

    // Hand-computed 45° yaw constants: sqrt(2)/2 = 0.70710678 (the rotated unit cube's support
    // along a world axis and along its diagonal face normal), sqrt(2)/4 = 0.35355339.
    private static final double DIAG_HALF = 0.70710678;
    private static final double FACE_STRIKE_OFFSET = 0.14644661; // 0.5 - sqrt(2)/4
    private static final double VOXEL_STRIKE_OFFSET = 0.125; // entry into voxel cell (2,2)
    private static final double STRIKE_SEPARATION = 0.03033009; // sqrt(2)*(0.14644661-0.125)

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void full_block_placement_supports_standing_entity(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Open the arena lid so an entity can rest above the placement top at sy+2.
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        addPlacement(helper, cellCenter(supportAbs), PlacementRotation.IDENTITY, 1.0F);
        // C stays air in the vanilla grid: the collision comes from the placement layer only.
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.assertBlockPresent(Blocks.STONE, SUPPORT);

        // Standing response: a 0.5x0.6x0.5 box whose bottom sits 0.1 above the placement top
        // (sy+2), swept down by 1. The sweep reaches sy+1.1, above the support stone top (sy+1),
        // so the placement's full-cube voxel shape is the only collider: hand-computed clamp
        // 2.1 - 2.0 = 0.1. Without the placement the box would fall the full -1 through air.
        AABB aboveTop = new AABB(sx + 0.25, sy + 2.1, sz + 0.25, sx + 0.75, sy + 2.7, sz + 0.75);
        Vec3 response = Entity.collideBoundingBox(null, new Vec3(0.0, -1.0, 0.0), aboveTop, level, List.of());
        helper.assertTrue(
                Math.abs(response.x) < 1.0E-9 && Math.abs(response.z) < 1.0E-9 && Math.abs(response.y + 0.1) < 1.0E-9,
                "expected the placement top to clamp the fall to (0,-0.1,0), got " + response);

        // Real gravity entity: an armor stand dropped 0.5 above the top must rest exactly on sy+2.
        ArmorStand stand = helper.spawn(
                EntityType.ARMOR_STAND, helper.relativeVec(new Vec3(sx + 0.5, sy + 2.5, sz + 0.5)));
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(stand.onGround(), "the armor stand never landed on the placement");
            helper.assertTrue(
                    Math.abs(stand.getY() - (sy + 2.0)) < 1.0E-6
                            && Math.abs(stand.getX() - (sx + 0.5)) < 1.0E-6
                            && Math.abs(stand.getZ() - (sz + 0.5)) < 1.0E-6,
                    "expected the armor stand resting at (" + (sx + 0.5) + ", " + (sy + 2.0) + ", "
                            + (sz + 0.5) + "), got " + stand.position());
            helper.succeed();
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void rotated_and_scaled_placements_collide_near_exact_obb(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        PlacementPos center = cellCenter(supportAbs);

        // Phase A: 45° yaw at full scale. The exact OBB is the diamond |dx|+|dz| <= sqrt(2)/2
        // around (sx+0.5, sz+0.5); its AABB bounds reach 0.70710678 past the center.
        BlockPlacement rotated = addPlacement(helper, center, new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F);
        AABB bounds = PlacementShape.of(rotated).bounds();
        helper.assertTrue(
                Math.abs(bounds.minX - (sx + 0.5 - DIAG_HALF)) < 1.0E-6
                        && Math.abs(bounds.maxX - (sx + 0.5 + DIAG_HALF)) < 1.0E-6
                        && Math.abs(bounds.minY - (sy + 1.0)) < 1.0E-6
                        && Math.abs(bounds.maxY - (sy + 2.0)) < 1.0E-6
                        && Math.abs(bounds.minZ - (sz + 0.5 - DIAG_HALF)) < 1.0E-6
                        && Math.abs(bounds.maxZ - (sz + 0.5 + DIAG_HALF)) < 1.0E-6,
                "expected the 45° OBB bounds center +/- (0.70710678, 0.5, 0.70710678), got " + bounds);
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.45, sy + 1.45, sz + 0.45, sx + 0.55, sy + 1.55, sz + 0.55)),
                "the 45° placement must collide at its center");
        // 0.49 along the face normal n=(sqrt(2)/2,0,sqrt(2)/2) is inside the exact face (support
        // 0.5). Its voxel cell (13,13) center (0.84375,0.84375) has |dx|+|dz| = 0.6875 < 0.70710678,
        // so the cell is filled and the probe collides.
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.82648232, sy + 1.45, sz + 0.82648232, sx + 0.86648232, sy + 1.55, sz + 0.86648232)),
                "the voxel shape must cover a point 0.49 along the rotated face normal (exact face at 0.5)");
        // 0.56 along n is 0.06 outside the exact face (< 1/16). Its voxel cell (14,14) center
        // (0.90625,0.90625) has |dx|+|dz| = 0.8125 > 0.70710678, so the cell is empty. The voxel
        // boundary therefore sits between 0.49 and 0.56: within 1/16 of the exact face at 0.5.
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.89097980, sy + 1.45, sz + 0.89097980, sx + 0.90097980, sy + 1.55, sz + 0.90097980)),
                "the voxel shape must not reach 0.56 along the rotated face normal (0.06 past the exact face)");
        // The cell corner (0.0625,0.0625) lies inside the AABB bounds but outside the diamond
        // (|dx|+|dz| = 0.875 > 0.70710678): the bounding-box corner the OBB misses stays empty,
        // so the collision is not a bounding-box fill.
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.01, sy + 1.45, sz + 0.01, sx + 0.11, sy + 1.55, sz + 0.11)),
                "the 45° placement must not fill the bounding-box corner its OBB misses");

        // Phase B: half scale, identity rotation. Exact on the 1/64 lattice: the box
        // [0.25,0.75] x [1.25,1.75] x [0.25,0.75] relative to the support cell corner.
        PlacementStorage.of(level.getChunk(center.chunkPos().x, center.chunkPos().z)).remove(rotated);
        addPlacement(helper, center, PlacementRotation.IDENTITY, 0.5F);
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.45, sy + 1.45, sz + 0.45, sx + 0.55, sy + 1.55, sz + 0.55)),
                "the half-scale placement must collide at its center");
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.45, sy + 1.76, sz + 0.45, sx + 0.55, sy + 1.80, sz + 0.55)),
                "0.01 above the half-scale top (sy+1.75) must be empty");
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.76, sy + 1.45, sz + 0.45, sx + 0.80, sy + 1.55, sz + 0.55)),
                "0.01 past the half-scale x face (sx+0.75) must be empty");
        // Standing on the half-scale top: a box bottom at sy+1.85 swept down 0.5 stays inside C
        // and clamps at the top sy+1.75: hand-computed 1.85 - 1.75 = 0.1.
        Vec3 response = Entity.collideBoundingBox(
                null,
                new Vec3(0.0, -0.5, 0.0),
                new AABB(sx + 0.35, sy + 1.85, sz + 0.35, sx + 0.65, sy + 1.95, sz + 0.65),
                level,
                List.of());
        helper.assertTrue(
                Math.abs(response.x) < 1.0E-9 && Math.abs(response.z) < 1.0E-9 && Math.abs(response.y + 0.1) < 1.0E-9,
                "expected the half-scale top to clamp the fall to (0,-0.1,0), got " + response);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void arrow_is_blocked_by_placement_collision_shape(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        // Open the arena lid so the arrow can fall onto the placement top at sy+2.
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        addPlacement(helper, cellCenter(supportAbs), PlacementRotation.IDENTITY, 1.0F);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());

        // A real arrow dropped from sy+3.2 straight down at 0.5/tick. AbstractArrow.tick clips
        // ClipContext.Block.COLLIDER, which must strike the placement's voxel top at sy+2; cell C
        // is air in the vanilla grid, so without the placement the arrow would fall through to the
        // support stone top at sy+1 and rest near sy+1.05 instead.
        Arrow arrow = helper.spawn(
                EntityType.ARROW, helper.relativeVec(new Vec3(sx + 0.5, sy + 3.2, sz + 0.5)));
        arrow.setDeltaMovement(new Vec3(0.0, -0.5, 0.0));
        helper.runAfterDelay(10, () -> {
            // 1.21.1 exposes no public inGround accessor; AbstractArrow.isPickable() is
            // `super.isPickable() && !inGround`, so a stuck arrow is not pickable.
            helper.assertTrue(!arrow.isPickable(), "the arrow never stuck in a surface (still in flight)");
            // onHitBlock backs the arrow 0.05 off the strike along its motion, then adds the
            // remaining delta (hit - pos): the resting y is exactly strike + 0.05 = sy+2.05,
            // independent of the impact speed.
            helper.assertTrue(
                    Math.abs(arrow.getY() - (sy + 2.05)) < 1.0E-6,
                    "expected the arrow blocked at the placement top sy+2 (resting y " + (sy + 2.05)
                            + "), got y=" + arrow.getY());
            helper.assertTrue(
                    Math.abs(arrow.getX() - (sx + 0.5)) < 1.0E-9 && Math.abs(arrow.getZ() - (sz + 0.5)) < 1.0E-9,
                    "the arrow drifted sideways off the placement, got " + arrow.position());
            helper.succeed();
        });
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void rotated_face_pick_and_place_against_center(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        BlockPlacement rotated = addPlacement(helper, cellCenter(supportAbs), new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F);

        // Eye in the free cell corner (sx+0.05, sy+1.5, sz+0.05), outside the diamond
        // (|dx|+|dz| = 0.9 > 0.70710678), aiming horizontally along (sqrt(2)/2,0,sqrt(2)/2):
        // yaw -45° gives that view vector. The vanilla pick reaches the barrier wall corner
        // (distance² 2*0.95² = 1.805); the rotated face is far nearer.
        player.moveTo(sx + 0.05, sy + 1.5 - player.getEyeHeight(), sz + 0.05, -45.0F, 0.0F);
        // LivingEntity's view vector reads yHeadRot, which moveTo does not sync.
        player.setYHeadRot(player.getYRot());
        HitResult vanilla = player.pick(player.blockInteractionRange(), 1.0F, false);

        Optional<PlacementTargeting.Target> target = PlacementTargeting.pick(level, player, vanilla);

        helper.assertTrue(target.isPresent(), "the exact-OBB pick missed the 45° placement face");
        PlacementTargeting.Target struck = target.get();
        helper.assertTrue(struck.placement().equals(rotated), "expected the rotated placement, got " + struck.placement());
        // The ray meets the face plane dx+dz = -0.70710678 at dx=dz=-0.35355339: strike
        // (sx+0.14644661, sy+1.5, sz+0.14644661), outward normal (-sqrt(2)/2,0,-sqrt(2)/2).
        helper.assertTrue(
                Math.abs(struck.location().x - (sx + FACE_STRIKE_OFFSET)) < 1.0E-4
                        && Math.abs(struck.location().y - (sy + 1.5)) < 1.0E-4
                        && Math.abs(struck.location().z - (sz + FACE_STRIKE_OFFSET)) < 1.0E-4,
                "expected the rotated face strike at (sx+0.14644661, sy+1.5, sz+0.14644661), got " + struck.location());
        helper.assertTrue(
                Math.abs(struck.normal().x + DIAG_HALF) < 1.0E-4
                        && Math.abs(struck.normal().y) < 1.0E-4
                        && Math.abs(struck.normal().z + DIAG_HALF) < 1.0E-4,
                "expected the outward rotated face normal (-0.70710678,0,-0.70710678), got " + struck.normal());
        // distance² = 2*(0.14644661-0.05)² = 0.01860390.
        helper.assertTrue(
                Math.abs(struck.distanceSquared() - 0.01860390) < 1.0E-4,
                "expected strike distance² 0.01860390, got " + struck.distanceSquared());

        // placeAgainst with an identity unit new block: support along n = 0.5*(|nx|+|ny|+|nz|)
        // = 0.70710678, so C_new = strike + n*0.70710678 = (sx-0.35355339, sy+1.5, sz-0.35355339).
        // Quantized: round(-0.35355339*64) = round(-22.62742) = -23 -> (sx*64-23, sy*64+96, sz*64-23).
        PlacementPos against = PlacementShape.placeAgainst(
                new PlacementShape.Hit(struck.location(), struck.normal()),
                PlacementTransform.IDENTITY,
                PlacementShape.LocalBox.UNIT_CUBE,
                0.0);
        PlacementPos expected = new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK - 23,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK - 23);
        helper.assertTrue(against.equals(expected), "expected flush center " + expected + ", got " + against);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void voxel_collision_and_exact_pick_agree_within_one_sixteenth(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        addPlacement(helper, cellCenter(supportAbs), new PlacementRotation(0.0F, 45.0F, 0.0F), 1.0F);

        // Same ray as the face-pick test: eye (sx+0.05, sy+1.5, sz+0.05), yaw -45°.
        player.moveTo(sx + 0.05, sy + 1.5 - player.getEyeHeight(), sz + 0.05, -45.0F, 0.0F);
        player.setYHeadRot(player.getYRot());
        Vec3 eye = player.getEyePosition();
        Vec3 view = player.getViewVector(1.0F);

        // Exact OBB pick: strike at offset 0.14644661 on the rotated face.
        Optional<PlacementTargeting.Target> target = PlacementTargeting.pick(
                level, player, player.pick(player.blockInteractionRange(), 1.0F, false));
        helper.assertTrue(target.isPresent(), "the exact-OBB pick missed the 45° placement");
        Vec3 exact = target.get().location();

        // Physics COLLIDER clip over the same ray, one block long. The first filled voxel cell
        // along the diagonal is (2,2) (center 0.15625: |dx|+|dz| = 0.6875 < 0.70710678); cells
        // (0,0) and (1,1) are empty. The ray enters cell (2,2) at offset 0.125, so the voxel
        // strike is (sx+0.125, sy+1.5, sz+0.125) — 0.03033009 before the exact strike, < 1/16.
        BlockHitResult voxel = level.clip(new ClipContext(
                eye, eye.add(view.scale(1.0)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE,
                CollisionContext.empty()));
        helper.assertTrue(
                voxel.getType() == HitResult.Type.BLOCK,
                "the COLLIDER clip missed the placement voxels, got " + voxel);
        helper.assertTrue(
                Math.abs(voxel.getLocation().x - (sx + VOXEL_STRIKE_OFFSET)) < 1.0E-4
                        && Math.abs(voxel.getLocation().y - (sy + 1.5)) < 1.0E-4
                        && Math.abs(voxel.getLocation().z - (sz + VOXEL_STRIKE_OFFSET)) < 1.0E-4,
                "expected the voxel strike at (sx+0.125, sy+1.5, sz+0.125), got " + voxel.getLocation());
        double separation = exact.distanceTo(voxel.getLocation());
        helper.assertTrue(
                Math.abs(separation - STRIKE_SEPARATION) < 1.0E-4 && separation < 0.0625,
                "expected voxel and exact strikes 0.03033009 apart (< 1/16), got " + separation);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void straddling_placement_collides_only_inside_its_outline(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        // Center (sx+0.5, sy+1.75, sz+0.5): the unit box spans y [sy+1.25, sy+2.25], straddling
        // cells sy+1 and sy+2 while leaving the bottom 0.25 of sy+1 and the top 0.75 of sy+2
        // visually empty. Only the outline may collide, never the whole straddled cell.
        addPlacement(helper, new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                (supportAbs.getY() + 1) * UNITS_PER_BLOCK + 48,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32), PlacementRotation.IDENTITY, 1.0F);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above().above());

        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.25, sy + 1.05, sz + 0.25, sx + 0.75, sy + 1.15, sz + 0.75)),
                "the empty bottom of straddled cell sy+1 became solid");
        helper.assertTrue(
                level.noCollision(new AABB(sx + 0.25, sy + 2.35, sz + 0.25, sx + 0.75, sy + 2.45, sz + 0.75)),
                "the empty top of straddled cell sy+2 became solid");
        helper.assertTrue(
                !level.noCollision(new AABB(sx + 0.25, sy + 1.5, sz + 0.25, sx + 0.75, sy + 1.6, sz + 0.75)),
                "the placement interior has no collision");

        // Vanilla solid feel: falling onto the top face at sy+2.25 clamps flush to -0.1, never
        // short of it (a push-back or an early stop means an inflated collider).
        AABB aboveTop = new AABB(sx + 0.25, sy + 2.35, sz + 0.25, sx + 0.75, sy + 2.95, sz + 0.75);
        Vec3 response = Entity.collideBoundingBox(null, new Vec3(0.0, -1.0, 0.0), aboveTop, level, List.of());
        helper.assertTrue(
                response.x == 0.0 && response.z == 0.0 && Math.abs(response.y + 0.1) < 1.0E-9,
                "expected the flush clamp (0,-0.1,0) at the placement top sy+2.25, got " + response);
        helper.succeed();
    }

    @GameTest(template = STRUCTURE, timeoutTicks = 100)
    public static void flush_contact_with_placement_face_does_not_suffocate(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        BlockPos supportAbs = helper.absolutePos(SUPPORT);
        double sx = supportAbs.getX();
        double sy = supportAbs.getY();
        double sz = supportAbs.getZ();
        helper.setBlock(SUPPORT.above().above(), Blocks.AIR);
        // Half-scale placement centered at (sx+0.875, sy+1.5, sz+0.5): box x [sx+0.625, sx+1.125],
        // y [sy+1.25, sy+1.75], z [sz+0.25, sz+0.75]. The -x face at sx+0.625 is off the integer
        // grid, so its voxels reach into the player's own cell while the player stands flush.
        addPlacement(helper, new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 56,
                (supportAbs.getY() + 1) * UNITS_PER_BLOCK + 32,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32), PlacementRotation.IDENTITY, 0.5F);
        helper.assertBlockPresent(Blocks.AIR, SUPPORT.above());

        // LocalPlayer.aiStep probes the four bbox corners at +/-0.35*width (=0.21) and
        // suffocatesAt scans the probe cell's full column over the player's bbox height (1.8),
        // deflated 1e-7. Every probe below stays in cell (sx, sy+1, sz), so one hand-built
        // column reproduces the scan exactly.
        AABB column = new AABB(sx, sy + 1.0, sz, sx + 1.0, sy + 2.8, sz + 1.0).deflate(1.0E-7);

        // Approaching: bbox x [sx+0.0, sx+0.6], still 0.025 short of the face. The column hits
        // the protruding voxels, but the player is not inside the placement: no suffocation.
        player.moveTo(sx + 0.3, sy + 1.0, sz + 0.5, 0.0F, 0.0F);
        helper.assertTrue(
                !level.collidesWithSuffocatingBlock(player, column),
                "approaching 0.025 short of the off-grid face registered as suffocating (the client push-away)");

        // Solid feel: advancing +0.5 from maxX sx+0.6 clamps exactly at the face sx+0.625.
        Vec3 response = Entity.collideBoundingBox(
                player, new Vec3(0.5, 0.0, 0.0), player.getBoundingBox(), level, List.of());
        helper.assertTrue(
                Math.abs(response.x - 0.025) < 1.0E-6 && response.y == 0.0 && response.z == 0.0,
                "expected the advance clamped flush to 0.025 at the face sx+0.625, got " + response);

        // Flush: bbox x [sx+0.025, sx+0.625] touches the face; touching is not being inside.
        player.moveTo(sx + 0.325, sy + 1.0, sz + 0.5, 0.0F, 0.0F);
        helper.assertTrue(
                !level.collidesWithSuffocatingBlock(player, column),
                "flush contact with the off-grid face registered as suffocating (the client push-away)");

        // Penetrating 0.1 into the face: bbox x [sx+0.125, sx+0.725] really overlaps the voxels,
        // so the push-out scan must still fire.
        player.moveTo(sx + 0.425, sy + 1.0, sz + 0.5, 0.0F, 0.0F);
        helper.assertTrue(
                level.collidesWithSuffocatingBlock(player, column),
                "penetrating the placement no longer registered as suffocating (push-out lost)");
        helper.succeed();
    }

    // Hand-computed center of C = SUPPORT.above(): world box [sx,sy+1,sz]->[sx+1,sy+2,sz+1],
    // center (sx+0.5, sy+1.5, sz+0.5) -> 1/64 units (32, 96, 32) relative to the support corner.
    private static PlacementPos cellCenter(BlockPos supportAbs) {
        return new PlacementPos(
                supportAbs.getX() * UNITS_PER_BLOCK + 32,
                supportAbs.getY() * UNITS_PER_BLOCK + 96,
                supportAbs.getZ() * UNITS_PER_BLOCK + 32);
    }

    // Writes the placement layer directly (the service place path is identity-only until issues
    // 11/12); never touches the vanilla grid.
    private static BlockPlacement addPlacement(
            GameTestHelper helper, PlacementPos center, PlacementRotation rotation, float scale) {
        BlockPlacement placement =
                new BlockPlacement(center, Blocks.STONE.defaultBlockState(), new PlacementTransform(rotation, scale));
        PlacementStorage.of(helper.getLevel().getChunk(center.chunkPos().x, center.chunkPos().z)).add(placement);
        return placement;
    }
}

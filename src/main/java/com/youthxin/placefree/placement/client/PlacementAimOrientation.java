package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementTransform;
import com.youthxin.placefree.placement.PlacementTargeting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Face-aligned default orientation for flat item placements (issue 13 / absorbs issue 15's
 * default). Flatness is the engine's own {@link ItemModelEngine#isFlat} criterion, decided from
 * the <b>currently loaded model</b> through the local {@code ItemModelShape}, never from the vanilla
 * item class, so a resource pack that swaps a sprite for a 3D model (or vice versa) changes the
 * behaviour. A flat item's texture plane is laid flush against the aimed block face (top face ->
 * lying flat, side face -> stuck to that side); a model with a body keeps the normal placement
 * rules. A BlockItem that stands as its block (grass, a flower pot) is not flat and keeps the
 * default up orientation; BlockItems toggled to item form (issue 14) enter the same path.
 *
 * <p>The wheel increments the euler components of the base (parameter space), keeping every
 * rotation on Q5's 15-degree grid so the server snap is a no-op; the result is sent as the
 * request transform, so the preview, the server commit and the chunk bake all agree.
 */
public final class PlacementAimOrientation {
    private PlacementAimOrientation() {
    }

    /**
     * The transform to preview and to submit: the face-aligned base (flat items only) plus the
     * session's wheel adjustment in parameter space. The face comes from the same surface
     * {@code PlacementService.resolve} uses: a targeted placement's OBB exit normal wins over
     * the vanilla block hit (the client attack path downgrades {@code hitResult} to MISS, so it
     * cannot be read here).
     */
    public static PlacementTransform effectiveTransform(
            Minecraft minecraft, InteractionHand hand, PlacementTransform adjust) {
        if (minecraft.player == null) {
            return adjust;
        }
        ItemStack stack = minecraft.player.getItemInHand(hand);
        if (stack.isEmpty() || PlacementClientConfig.formFor(stack) == PlacementForm.BLOCK) {
            return adjust;
        }
        if (!isFlatSprite(minecraft, stack)) {
            return adjust;
        }
        HitResult hit = minecraft.player.pick(minecraft.player.blockInteractionRange(), 1.0F, false);
        Direction face = PlacementTargeting.pick(minecraft.level, minecraft.player, hit)
                .map(target -> Direction.getNearest(target.normal()))
                .orElseGet(() -> hit instanceof BlockHitResult blockHit
                        && blockHit.getType() == HitResult.Type.BLOCK
                                ? blockHit.getDirection()
                                : Direction.UP);
        PlacementRotation base = baseFor(face, minecraft.player.getYHeadRot());
        // Q5 keeps every rotation parameter on the 15-degree grid. Composing quaternions and
        // re-extracting euler lands off-grid for two-axis adjustments and the server snap would
        // distort them, so the wheel increments the base's euler components instead.
        PlacementRotation adjustment = adjust.rotation();
        return new PlacementTransform(
                new PlacementRotation(
                        base.x() + adjustment.x(),
                        base.y() + adjustment.y(),
                        base.z() + adjustment.z()),
                adjust.scale());
    }

    /**
     * Base euler angles mapping the slab's local +Z (texture front) onto the face normal and the
     * texture up onto world up for side faces, or the cardinal nearest the player's look for
     * top/bottom faces. All values are 90-degree multiples, so the server's 15-degree snap is a
     * no-op and preview equals commit.
     */
    public static PlacementRotation baseFor(Direction face, float yaw) {
        int cardinal = Math.round(yaw / 90.0F) * 90;
        return switch (face) {
            case DOWN -> new PlacementRotation(90.0F, -cardinal, 0.0F);
            case UP -> new PlacementRotation(-90.0F, 180 - cardinal, 0.0F);
            case NORTH -> new PlacementRotation(0.0F, 180.0F, 0.0F);
            case SOUTH -> PlacementRotation.IDENTITY;
            case WEST -> new PlacementRotation(0.0F, -90.0F, 0.0F);
            case EAST -> new PlacementRotation(0.0F, 90.0F, 0.0F);
        };
    }

    /**
     * Resource-pack-aware flatness, delegated to the engine so the preview, the draw and the
     * coplanar capture share one criterion: {@code ItemModelShape.of(stack, level)} must cast a
     * shadow (not a custom renderer) and be flat ({@code block == null} and a shortest axis under a
     * fifth of the longest). Unlike the old icon thin-Z test, any thin axis counts and a BlockItem
     * drawn as its block is never flat.
     */
    public static boolean isFlatSprite(Minecraft minecraft, ItemStack stack) {
        return ItemModelEngine.isFlat(stack, minecraft.level);
    }
}

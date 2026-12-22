package com.youthxin.fishinglinefix.mixin.client.rod;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.pockyl.handson_fishing.client.rod.CastMotion;
import com.pockyl.handson_fishing.client.rod.TackleRenderer;
import com.pockyl.handson_fishing.look.LineStyle;
import com.pockyl.handson_fishing.look.Ramp;
import com.pockyl.handson_fishing.look.RodLayout;
import com.pockyl.handson_fishing.rod.RodParts;
import com.pockyl.handson_fishing.tackle.TackleEntity;
import com.pockyl.handson_fishing.tackle.WaterSurface;
import com.youthxin.fishinglinefix.client.rod.IrisHands;
import com.youthxin.fishinglinefix.client.rod.LineFixRenderer;
import com.youthxin.fishinglinefix.client.rod.LineRibbonAccess;
import com.youthxin.fishinglinefix.client.rod.MainModAccess;
import com.youthxin.fishinglinefix.client.rod.WaterLine;

import java.util.List;

/**
 * Replays the pure cast line through the addon's water split instead of the main mod's single late ribbon. The main mod's
 * {@code LateLines} is kept off the cast line so the entity buffer still carries it when the addon is idle; when the addon is
 * active the sagging line is split at the real water surface and each section is drawn to its own recorder, preserving the
 * braided phase across sections. Only the sagging line is touched: the leader and the rest of the tackle render unchanged.
 */
@Mixin(TackleRenderer.class)
abstract class TackleRendererMixin {
    @Shadow @Final private static int LINE_STEPS;
    @Shadow @Final private static float TIP_WIDTH;

    /**
     * Keeps the pure render's {@code overWater} on the entity {@code line}: the addon, not the main mod's {@code LateLines},
     * decides where the cast line over the water goes. With the addon idle the line is drawn with the entity as without shaders.
     */
    @Redirect(method = "render(Lcom/pockyl/handson_fishing/tackle/TackleEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(value = "INVOKE", target = "Lcom/pockyl/handson_fishing/client/rod/LateLines;active()Z"))
    private static boolean fishinglinefix$keepEntityLine() {
        return false;
    }

    /**
     * The pure {@code sagging} laid the whole line on one ribbon; here it is split at the actual water surface. The points and
     * widths are the pure ones ({@link CastMotion#castLine}, narrowing to the tip). With the addon idle the original entity
     * {@code line.path} runs; otherwise each section goes to the over-water or the underwater recorder, the braided distance
     * carried across sections. The underwater section only gets its own ribbon for the angler's own hand under Iris's
     * pre-composite pass; anyone else's line stays in the entity buffer.
     */
    @Redirect(method = "render(Lcom/pockyl/handson_fishing/tackle/TackleEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/pockyl/handson_fishing/client/rod/TackleRenderer;sagging("
                            + "Lcom/pockyl/handson_fishing/client/rod/LineRibbon;"
                            + "Lcom/pockyl/handson_fishing/tackle/TackleEntity;"
                            + "Lorg/joml/Vector3f;Lorg/joml/Vector3f;)V"))
    private static void fishinglinefix$splitSagging(@Coerce Object line, TackleEntity bobber, Vector3f from, Vector3f to,
            @Local(name = "at") Vec3 at, @Local(name = "pose") PoseStack pose, @Local(name = "angler") Player angler,
            @Local(name = "eye") Vector3f eye, @Local(name = "light") int light, @Local(name = "lineTones") Ramp lineTones) {
        Vector3f[] points = CastMotion.castLine(bobber, from, to, LINE_STEPS);
        float[] widths = new float[LINE_STEPS + 1];
        for (int i = 0; i <= LINE_STEPS; i++) {
            widths[i] = 1.0F - (1.0F - TIP_WIDTH) * i / LINE_STEPS;
        }
        LineRibbonAccess original = (LineRibbonAccess) line;
        if (!LineFixRenderer.active()) {
            original.fishinglinefix$path(points, widths, 0.0F);
            return;
        }
        // The private Look record cannot be a handler parameter; its line style is the rod's, read as look() reads it.
        RodParts rod = RodParts.of(bobber.rod());
        LineStyle style = rod == null ? LineStyle.PLAIN : rod.lineStyle();
        LineRibbonAccess overWater = MainModAccess.ribbon(LineFixRenderer.consumer(), pose.last().pose(), eye, light,
                lineTones, style, RodLayout.LINE_WIDTH);
        LineRibbonAccess underWater = MainModAccess.ownHand(angler) && IrisHands.preComposite()
                ? MainModAccess.ribbon(LineFixRenderer.underWaterConsumer(), pose.last().pose(), eye, light, lineTones, style,
                        RodLayout.LINE_WIDTH)
                : original;
        List<WaterLine.Segment> sections = WaterLine.split(at, points, widths,
                (x, y, z) -> WaterSurface.at(bobber.level(), x, y, z));
        float travelled = 0.0F;
        for (WaterLine.Segment section : sections) {
            LineRibbonAccess ribbon = section.underWater() ? underWater : overWater;
            travelled = ribbon.fishinglinefix$path(section.points(), section.widths(), travelled);
        }
    }
}

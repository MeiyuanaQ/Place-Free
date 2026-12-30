package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.OptionalDouble;
import javax.annotation.Nullable;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.lwjgl.opengl.GL11;

/**
 * The GLOBAL selection gizmo in Axiom's line style: center wire cube, three world-axis lines
 * with wire cones, three centered plane quad outlines, three 64-segment rotation rings and
 * three axis-tip scale wire cubes, drawn camera-relative at the selection's preview center
 * with the same fixed world-size factor the hit test uses, so what draws is exactly what
 * clicks. Axes, plane quadrants and scale tips face the camera's signed world octant; rotation
 * rings are complete, with their back halves darkened and crossing segments split at Axiom's
 * 0.05 plane. X red, Y green, Z blue, planes blend their two axes, center white; the hovered or
 * dragged handle brightens. A custom POSITION_COLOR_NORMAL/LINES render type keeps vanilla's
 * line shader and normals while drawing through blocks (no depth test, color-only write), so the
 * center and plane handles stay visible on block placements. Line width scales from 6px at a
 * 1920px physical window width, with a 6px minimum. The AFTER_BLOCK_ENTITIES stage captures the
 * frame. Shader packs restore that entity depth and draw at
 * AFTER_LEVEL, after both Iris hand passes and the final pass; vanilla draws after GameRenderer's
 * hand. The event matrices are installed explicitly because LevelRenderer has already popped its
 * camera model-view by the deferred stages.
 */
public final class PlacementGizmoRenderer {
    private static final float ALPHA = 0.85F;
    private static final float BACK_RING_RGB = 0.45F;
    private static final float BASE_LINE_WIDTH = 6.0F;
    private static final float BASE_WINDOW_WIDTH = 1920.0F;
    private static final int RING_SEGMENTS = 64;
    private static final int CONE_SEGMENTS = 16;
    private static final RenderStateShard.LineStateShard GIZMO_LINE_STATE =
            new RenderStateShard.LineStateShard(OptionalDouble.empty()) {
                @Override
                public void setupRenderState() {
                    RenderSystem.lineWidth(
                            lineWidth(Minecraft.getInstance().getWindow().getWidth()));
                }

                @Override
                public void clearRenderState() {
                    RenderSystem.lineWidth(1.0F);
                }
            };
    static final RenderStateShard.DepthTestStateShard GIZMO_DEPTH_TEST =
            new RenderStateShard.DepthTestStateShard("<=", GL11.GL_LEQUAL) {
                @Override
                public void setupRenderState() {
                    RenderSystem.disableDepthTest();
                }
            };
    private static final RenderType GIZMO_LINES = RenderType.create(
            "placefree_gizmo_lines",
            DefaultVertexFormat.POSITION_COLOR_NORMAL,
            VertexFormat.Mode.LINES,
            1536,
            RenderType.CompositeState.builder()
                    .setShaderState(RenderStateShard.RENDERTYPE_LINES_SHADER)
                    .setLineState(GIZMO_LINE_STATE)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setDepthTestState(GIZMO_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .setCullState(RenderStateShard.NO_CULL)
                    .createCompositeState(false));
    @Nullable private static RenderLevelStageEvent pendingEvent;
    @Nullable private static PlacementSelection.SelectionView pendingSelection;
    private static boolean pendingShaderPack;

    private PlacementGizmoRenderer() {}

    static float lineWidth(int physicalWindowWidth) {
        return Math.max(BASE_LINE_WIDTH, physicalWindowWidth / BASE_WINDOW_WIDTH * BASE_LINE_WIDTH);
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            captureFrame(event);
            return;
        }
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL && pendingShaderPack) {
            ShaderPackDepth.restore();
            drawAfterHand();
        }
    }

    private static void captureFrame(RenderLevelStageEvent event) {
        pendingEvent = null;
        pendingSelection = null;
        pendingShaderPack = false;
        ShaderPackDepth.discard();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        PlacementSelection.SelectionView selection = PlacementSelection.view();
        if (!selection.gizmoVisible()) {
            return;
        }
        pendingEvent = event;
        pendingSelection = selection;
        pendingShaderPack = ShaderPackDepth.packInUse();
        if (pendingShaderPack) {
            ShaderPackDepth.capture();
        }
    }

    /** Draws after Iris's final pass or after the optional vanilla hand, whichever applies. */
    public static void drawAfterHand() {
        RenderLevelStageEvent event = pendingEvent;
        PlacementSelection.SelectionView selection = pendingSelection;
        pendingEvent = null;
        pendingSelection = null;
        pendingShaderPack = false;
        ShaderPackDepth.discard();
        if (event == null || selection == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        Matrix4f previousProjection = RenderSystem.getProjectionMatrix();
        VertexSorting previousSorting = RenderSystem.getVertexSorting();
        modelView.pushMatrix();
        try {
            modelView.set(event.getModelViewMatrix());
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(event.getProjectionMatrix(), VertexSorting.DISTANCE_TO_ORIGIN);
            drawGizmo(event, minecraft, selection);
        } finally {
            RenderSystem.setProjectionMatrix(previousProjection, previousSorting);
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private static void drawGizmo(
            RenderLevelStageEvent event, Minecraft minecraft, PlacementSelection.SelectionView selection) {
        Camera camera = event.getCamera();
        Vec3 cameraPos = camera.getPosition();
        Vec3 center = selection.center();
        double scale = selection.scale();
        PlacementGizmo.ViewLayout layout = selection.layout(cameraPos);
        PlacementGizmo.Quadrant quadrant = layout.quadrant();
        Vec3 targetMinusCamera = layout.targetMinusCamera();
        PlacementGizmo.Handle highlight = selection.highlight();
        VertexConsumer buffer = minecraft.renderBuffers().bufferSource().getBuffer(GIZMO_LINES);
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        pose.translate(center.x - cameraPos.x, center.y - cameraPos.y, center.z - cameraPos.z);
        double centerHalf = PlacementGizmo.CENTER_CUBE_HALF * scale;
        drawBox(pose, buffer, -centerHalf, -centerHalf, -centerHalf, centerHalf, centerHalf, centerHalf,
                1.0F, 1.0F, 1.0F, highlight == PlacementGizmo.Handle.CENTER);
        drawAxis(pose, buffer, 0, scale, quadrant.x(), 1.0F, 0.0F, 0.0F,
                highlight == PlacementGizmo.Handle.AXIS_X);
        drawAxis(pose, buffer, 1, scale, quadrant.y(), 0.0F, 1.0F, 0.0F,
                highlight == PlacementGizmo.Handle.AXIS_Y);
        drawAxis(pose, buffer, 2, scale, quadrant.z(), 0.0F, 0.0F, 1.0F,
                highlight == PlacementGizmo.Handle.AXIS_Z);
        double planeInner = PlacementGizmo.PLANE_INNER * scale;
        double planeOuter = PlacementGizmo.PLANE_OUTER * scale;
        double planeOffset = PlacementGizmo.PLANE_OFFSET * scale;
        drawQuad(pose, buffer, 2, planeInner, planeOuter, planeOffset, quadrant.x(), quadrant.y(),
                1.0F, 1.0F, 0.0F, highlight == PlacementGizmo.Handle.PLANE_XY);
        drawQuad(pose, buffer, 0, planeInner, planeOuter, planeOffset, quadrant.y(), quadrant.z(),
                0.0F, 1.0F, 1.0F, highlight == PlacementGizmo.Handle.PLANE_YZ);
        drawQuad(pose, buffer, 1, planeInner, planeOuter, planeOffset, quadrant.z(), quadrant.x(),
                1.0F, 0.0F, 1.0F, highlight == PlacementGizmo.Handle.PLANE_ZX);
        double ringRadius = PlacementGizmo.RING_RADIUS * scale;
        drawRing(pose, buffer, 0, ringRadius, targetMinusCamera, 1.0F, 0.0F, 0.0F,
                highlight == PlacementGizmo.Handle.RING_X);
        drawRing(pose, buffer, 1, ringRadius, targetMinusCamera, 0.0F, 1.0F, 0.0F,
                highlight == PlacementGizmo.Handle.RING_Y);
        drawRing(pose, buffer, 2, ringRadius, targetMinusCamera, 0.0F, 0.0F, 1.0F,
                highlight == PlacementGizmo.Handle.RING_Z);
        double tipCenter = PlacementGizmo.SCALE_TIP_OFFSET * scale;
        double tipHalf = PlacementGizmo.SCALE_TIP_HALF * scale;
        double tipX = quadrant.x() * tipCenter;
        double tipY = quadrant.y() * tipCenter;
        double tipZ = quadrant.z() * tipCenter;
        drawBox(pose, buffer, tipX - tipHalf, -tipHalf, -tipHalf, tipX + tipHalf, tipHalf, tipHalf,
                1.0F, 0.0F, 0.0F, highlight == PlacementGizmo.Handle.SCALE_X);
        drawBox(pose, buffer, -tipHalf, tipY - tipHalf, -tipHalf, tipHalf, tipY + tipHalf, tipHalf,
                0.0F, 1.0F, 0.0F, highlight == PlacementGizmo.Handle.SCALE_Y);
        drawBox(pose, buffer, -tipHalf, -tipHalf, tipZ - tipHalf, tipHalf, tipHalf, tipZ + tipHalf,
                0.0F, 0.0F, 1.0F, highlight == PlacementGizmo.Handle.SCALE_Z);
        pose.popPose();
        minecraft.renderBuffers().bufferSource().endBatch(GIZMO_LINES);
    }

    /** One move axis: the bidirectional rod plus a wire cone on its camera-facing end. */
    private static void drawAxis(
            PoseStack pose, VertexConsumer buffer, int axis, double scale, int direction,
            float red, float green, float blue, boolean highlighted) {
        double rodEnd = PlacementGizmo.AXIS_LENGTH * scale;
        double coneBase = direction * rodEnd;
        double tip = direction * (rodEnd + PlacementGizmo.CONE_LENGTH * scale);
        double radius = PlacementGizmo.CONE_RADIUS * scale;
        drawLine(pose, buffer, axis == 0 ? -rodEnd : 0, axis == 1 ? -rodEnd : 0,
                axis == 2 ? -rodEnd : 0, axis == 0 ? rodEnd : 0, axis == 1 ? rodEnd : 0,
                axis == 2 ? rodEnd : 0, red, green, blue, highlighted);
        // Cone base circle in the axis's ring plane plus four spokes to the tip.
        double prevU = radius;
        double prevV = 0;
        for (int i = 1; i <= CONE_SEGMENTS; i++) {
            double angle = 2.0 * Math.PI * i / CONE_SEGMENTS;
            double u = radius * Math.cos(angle);
            double v = radius * Math.sin(angle);
            drawPlaneLine(pose, buffer, axis, coneBase, prevU, prevV, coneBase, u, v,
                    red, green, blue, highlighted);
            if (i % (CONE_SEGMENTS / 4) == 0) {
                drawPlaneLine(pose, buffer, axis, coneBase, u, v, tip, 0, 0,
                        red, green, blue, highlighted);
            }
            prevU = u;
            prevV = v;
        }
    }

    /** One centered plane handle: the four edges of its camera-facing quadrant. */
    private static void drawQuad(
            PoseStack pose, VertexConsumer buffer, int axis, double inner, double outer,
            double offset, int uDirection, int vDirection,
            float red, float green, float blue, boolean highlighted) {
        double signedInnerU = uDirection * inner;
        double signedOuterU = uDirection * outer;
        double signedInnerV = vDirection * inner;
        double signedOuterV = vDirection * outer;
        drawPlaneLine(pose, buffer, axis, offset, signedInnerU, signedInnerV,
                offset, signedOuterU, signedInnerV, red, green, blue, highlighted);
        drawPlaneLine(pose, buffer, axis, offset, signedOuterU, signedInnerV,
                offset, signedOuterU, signedOuterV, red, green, blue, highlighted);
        drawPlaneLine(pose, buffer, axis, offset, signedOuterU, signedOuterV,
                offset, signedInnerU, signedOuterV, red, green, blue, highlighted);
        drawPlaneLine(pose, buffer, axis, offset, signedInnerU, signedOuterV,
                offset, signedInnerU, signedInnerV, red, green, blue, highlighted);
    }

    /** A complete 64-segment ring, split at the front/back shading boundary without gaps. */
    static void drawRing(
            PoseStack pose, VertexConsumer buffer, int axis, double radius, Vec3 targetMinusCamera,
            float red, float green, float blue, boolean highlighted) {
        double prevU = radius;
        double prevV = 0;
        double prevDistance = PlacementGizmo.ringPlaneDistance(axis, 0, prevU, prevV, targetMinusCamera);
        for (int i = 1; i <= RING_SEGMENTS; i++) {
            double angle = 2.0 * Math.PI * i / RING_SEGMENTS;
            double u = radius * Math.cos(angle);
            double v = radius * Math.sin(angle);
            double distance = PlacementGizmo.ringPlaneDistance(axis, 0, u, v, targetMinusCamera);
            boolean prevFront = PlacementGizmo.frontRingPoint(prevDistance);
            boolean front = PlacementGizmo.frontRingPoint(distance);
            if (prevFront == front) {
                drawRingSegment(pose, buffer, axis, prevU, prevV, u, v,
                        red, green, blue, prevFront, highlighted);
            } else {
                double factor = PlacementGizmo.ringClipFactor(prevDistance, distance);
                double transitionU = prevU + (u - prevU) * factor;
                double transitionV = prevV + (v - prevV) * factor;
                if (factor > 0.0) {
                    drawRingSegment(pose, buffer, axis, prevU, prevV, transitionU, transitionV,
                            red, green, blue, prevFront, highlighted);
                }
                if (factor < 1.0) {
                    drawRingSegment(pose, buffer, axis, transitionU, transitionV, u, v,
                            red, green, blue, front, highlighted);
                }
            }
            prevU = u;
            prevV = v;
            prevDistance = distance;
        }
    }

    private static void drawRingSegment(
            PoseStack pose, VertexConsumer buffer, int axis,
            double startU, double startV, double endU, double endV,
            float red, float green, float blue, boolean front, boolean highlighted) {
        drawPlaneLine(pose, buffer, axis, 0, startU, startV, 0, endU, endV,
                red, green, blue, front ? 1.0F : BACK_RING_RGB, highlighted);
    }

    /** One wire cube as twelve edges; the active handle brightens toward white at full alpha. */
    private static void drawBox(
            PoseStack pose, VertexConsumer buffer,
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
            float red, float green, float blue, boolean highlighted) {
        for (int edge = 0; edge < 12; edge++) {
            // Four edges per axis; the two side bits pick the fixed corner coordinates.
            int fixedAxis = edge / 4;
            int side = edge % 4;
            boolean highA = (side & 1) != 0;
            boolean highB = (side & 2) != 0;
            double x1;
            double y1;
            double z1;
            double x2;
            double y2;
            double z2;
            switch (fixedAxis) {
                case 0 -> {
                    x1 = minX;
                    x2 = maxX;
                    y1 = y2 = highA ? maxY : minY;
                    z1 = z2 = highB ? maxZ : minZ;
                }
                case 1 -> {
                    y1 = minY;
                    y2 = maxY;
                    x1 = x2 = highA ? maxX : minX;
                    z1 = z2 = highB ? maxZ : minZ;
                }
                default -> {
                    z1 = minZ;
                    z2 = maxZ;
                    x1 = x2 = highA ? maxX : minX;
                    y1 = y2 = highB ? maxY : minY;
                }
            }
            drawLine(pose, buffer, x1, y1, z1, x2, y2, z2, red, green, blue, highlighted);
        }
    }

    /**
     * One segment addressed by axis plane: {@code along} sits on the handle's axis (X=0, Y=1,
     * Z=2), {@code u}/{@code v} on its two in-plane axes (cyclic: X→Y/Z, Y→Z/X, Z→X/Y).
     */
    private static void drawPlaneLine(
            PoseStack pose, VertexConsumer buffer, int axis,
            double along1, double u1, double v1, double along2, double u2, double v2,
            float red, float green, float blue, boolean highlighted) {
        drawPlaneLine(pose, buffer, axis, along1, u1, v1, along2, u2, v2,
                red, green, blue, 1.0F, highlighted);
    }

    private static void drawPlaneLine(
            PoseStack pose, VertexConsumer buffer, int axis,
            double along1, double u1, double v1, double along2, double u2, double v2,
            float red, float green, float blue, float brightness, boolean highlighted) {
        double x1 = axis == 0 ? along1 : (axis == 1 ? v1 : u1);
        double y1 = axis == 1 ? along1 : (axis == 0 ? u1 : v1);
        double z1 = axis == 2 ? along1 : (axis == 0 ? v1 : u1);
        double x2 = axis == 0 ? along2 : (axis == 1 ? v2 : u2);
        double y2 = axis == 1 ? along2 : (axis == 0 ? u2 : v2);
        double z2 = axis == 2 ? along2 : (axis == 0 ? v2 : u2);
        drawLine(pose, buffer, x1, y1, z1, x2, y2, z2, red, green, blue, brightness, highlighted);
    }

    /** One segment in vanilla's line format: position + color + normalized direction. */
    private static void drawLine(
            PoseStack pose, VertexConsumer buffer,
            double x1, double y1, double z1, double x2, double y2, double z2,
            float red, float green, float blue, boolean highlighted) {
        drawLine(pose, buffer, x1, y1, z1, x2, y2, z2, red, green, blue, 1.0F, highlighted);
    }

    private static void drawLine(
            PoseStack pose, VertexConsumer buffer,
            double x1, double y1, double z1, double x2, double y2, double z2,
            float red, float green, float blue, float brightness, boolean highlighted) {
        float r = (highlighted ? red * 0.5F + 0.5F : red) * brightness;
        float g = (highlighted ? green * 0.5F + 0.5F : green) * brightness;
        float b = (highlighted ? blue * 0.5F + 0.5F : blue) * brightness;
        float alpha = highlighted ? 1.0F : ALPHA;
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        double inverseLength = 1.0 / Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = (float) (dx * inverseLength);
        float ny = (float) (dy * inverseLength);
        float nz = (float) (dz * inverseLength);
        PoseStack.Pose last = pose.last();
        buffer.addVertex(last, (float) x1, (float) y1, (float) z1)
                .setColor(r, g, b, alpha).setNormal(last, nx, ny, nz);
        buffer.addVertex(last, (float) x2, (float) y2, (float) z2)
                .setColor(r, g, b, alpha).setNormal(last, nx, ny, nz);
    }
}

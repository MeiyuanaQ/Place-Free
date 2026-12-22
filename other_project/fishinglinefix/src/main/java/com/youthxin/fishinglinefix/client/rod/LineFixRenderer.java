package com.youthxin.fishinglinefix.client.rod;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;

import java.util.Arrays;

/** Records split cast lines for replay around Iris's water and hand passes. */
@EventBusSubscriber(modid = "fishinglinefix", value = Dist.CLIENT)
public final class LineFixRenderer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Recorder RECORDER = new Recorder();
    private static final Recorder UNDER_WATER = new Recorder();
    private static final MultiBufferSource.BufferSource OWN = MultiBufferSource.immediate(new ByteBufferBuilder(1024));
    /** False once a frame went by without the required stages: lines are drawn with the entity again. */
    private static boolean stageCame = true;
    private static int depthReader = -1;
    private static int depthWriter = -1;
    private static int depthSnapshot = -1;
    private static int handDepth = -1;
    private static int snapshotWidth;
    private static int snapshotHeight;
    private static boolean depthReady;

    private LineFixRenderer() {
    }

    /** Whether split line rendering goes here this frame instead of wholly to the entity's buffers. */
    public static boolean active() {
        return stageCame && MainModAccess.shaderPack() && !MainModAccess.shadowPass();
    }

    public static VertexConsumer consumer() {
        return RECORDER;
    }

    public static VertexConsumer underWaterConsumer() {
        return UNDER_WATER;
    }

    /** Called after Iris's solid hand, before its solid-depth copies and water composition. */
    public static void beforeComposite(Object pipeline) {
        if (UNDER_WATER.count == 0) {
            return;
        }
        int noHand = IrisHands.noHandDepth(pipeline);
        int destination = attachedDepth();
        if (noHand == 0 || destination == 0 || !captureDepth(handDepth)) {
            stageCame = false;
            UNDER_WATER.clear();
            return;
        }
        var main = Minecraft.getInstance().getMainRenderTarget();
        try {
            copyDepth(noHand, destination, main.width, main.height);
            // LevelRenderer still has the camera model-view here, unlike AFTER_LEVEL.
            replay(UNDER_WATER);
            // Keep world/line depth where it is nearer; restore the hand everywhere else without overwriting line colour.
            DepthMerge.merge(handDepth);
        } catch (RuntimeException | LinkageError e) {
            stageCame = false;
            copyDepth(handDepth, destination, main.width, main.height);
            LOGGER.warn("Unable to composite underwater fishing line; using entity rendering next frame", e);
        } finally {
            UNDER_WATER.clear();
        }
    }

    @SubscribeEvent
    public static void onStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            if (RECORDER.count > 0 || UNDER_WATER.count > 0) {
                // Recorded last frame and never drawn: this setup has no complete replay stages.
                stageCame = false;
                RECORDER.clear();
                UNDER_WATER.clear();
            }
            depthReady = false;
            return;
        }
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            if (RECORDER.count > 0) {
                // Entity order must not decide whether the player's depth is present in the late-replay snapshot.
                try {
                    depthReady = captureDepth(depthSnapshot);
                    if (!depthReady) {
                        stageCame = false;
                    }
                } catch (RuntimeException | LinkageError e) {
                    depthReady = false;
                    stageCame = false;
                    LOGGER.warn("Unable to capture fishing-line depth; using entity rendering next frame", e);
                }
            }
            return;
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        if (UNDER_WATER.count > 0) {
            // An Iris version without the expected injection must not keep this path alive.
            stageCame = false;
            UNDER_WATER.clear();
        }
        if (RECORDER.count == 0) {
            return;
        }
        // LevelRenderer has popped the camera rotation by AFTER_LEVEL; restore it for the recorded view-space vertices.
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        modelView.mul(event.getModelViewMatrix());
        RenderSystem.applyModelViewMatrix();
        try {
            if (depthReady) {
                // Replace later hand depth with the complete entity/block-entity depth captured above.
                var main = Minecraft.getInstance().getMainRenderTarget();
                copyDepth(depthSnapshot, main.getDepthTextureId(), main.width, main.height);
            }
            replay(RECORDER);
        } catch (RuntimeException | LinkageError e) {
            stageCame = false;
            RECORDER.clear();
            LOGGER.warn("Unable to replay fishing line; using entity rendering next frame", e);
        } finally {
            depthReady = false;
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private static void replay(Recorder recorder) {
        VertexConsumer out = OWN.getBuffer(MainModAccess.lineType());
        for (int i = 0; i < recorder.count; i++) {
            int color = recorder.data[i * 2];
            int light = recorder.data[i * 2 + 1];
            out.addVertex(recorder.places[i * 3], recorder.places[i * 3 + 1], recorder.places[i * 3 + 2])
                    .setColor(color >>> 24, color >> 16 & 0xFF, color >> 8 & 0xFF, color & 0xFF)
                    .setUv2(light & 0xFFFF, light >>> 16);
        }
        recorder.clear();
        // Our own buffer source: with Oculus the game's endBatch(type) does nothing.
        OWN.endBatch();
    }

    private static int attachedDepth() {
        RenderSystem.assertOnRenderThread();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var value = stack.mallocInt(1);
            GL30.glGetFramebufferAttachmentParameteriv(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                    GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE, value);
            if (value.get(0) != GL30.GL_TEXTURE) {
                return 0;
            }
            GL30.glGetFramebufferAttachmentParameteriv(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                    GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME, value);
            return value.get(0);
        }
    }

    private static boolean captureDepth(int destinationTexture) {
        int source = attachedDepth();
        if (source == 0) {
            return false;
        }
        var main = Minecraft.getInstance().getMainRenderTarget();
        ensureDepthObjects(main.width, main.height);
        copyDepth(source, destinationTexture, main.width, main.height);
        return true;
    }

    private static void ensureDepthObjects(int width, int height) {
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            if (depthReader < 0) {
                depthReader = GlStateManager.glGenFramebuffers();
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, depthReader);
                GL11.glDrawBuffer(GL11.GL_NONE);
                GL11.glReadBuffer(GL11.GL_NONE);
            }
            if (depthWriter < 0) {
                depthWriter = GlStateManager.glGenFramebuffers();
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, depthWriter);
                GL11.glDrawBuffer(GL11.GL_NONE);
                GL11.glReadBuffer(GL11.GL_NONE);
            }
            if (depthSnapshot < 0) {
                depthSnapshot = TextureUtil.generateTextureId();
            }
            if (handDepth < 0) {
                handDepth = TextureUtil.generateTextureId();
            }
            if (width != snapshotWidth || height != snapshotHeight) {
                snapshotWidth = width;
                snapshotHeight = height;
                allocateDepth(depthSnapshot, width, height);
                allocateDepth(handDepth, width, height);
            }
        } finally {
            GlStateManager._bindTexture(texture);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
        }
    }

    private static void allocateDepth(int texture, int width, int height) {
        GlStateManager._bindTexture(texture);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL30.GL_CLAMP_TO_BORDER);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL30.GL_CLAMP_TO_BORDER);
        GlStateManager._texImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_DEPTH_COMPONENT, width, height, 0,
                GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, null);
    }

    /** Copies matching dimensions directly; a differently sized shader depth texture needs a nearest-depth blit. */
    private static void copyDepth(int source, int destination, int width, int height) {
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            GlStateManager._bindTexture(source);
            int sourceWidth = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int sourceHeight = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, depthReader);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, source, 0);
            if (sourceWidth == width && sourceHeight == height) {
                GlStateManager._bindTexture(destination);
                GlStateManager._glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
            } else {
                GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, depthWriter);
                GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D,
                        destination, 0);
                GL30.glBlitFramebuffer(0, 0, sourceWidth, sourceHeight, 0, 0, width, height,
                        GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
            }
        } finally {
            GlStateManager._bindTexture(texture);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
        }
    }

    /** Position (camera-relative), colour and light for one independent replay stream. */
    private static final class Recorder implements VertexConsumer {
        private float[] places = new float[3 * 256];
        private int[] data = new int[2 * 256];
        private int count;

        private void clear() {
            count = 0;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            if ((count + 1) * 3 > places.length) {
                places = Arrays.copyOf(places, places.length * 2);
                data = Arrays.copyOf(data, data.length * 2);
            }
            places[count * 3] = x;
            places[count * 3 + 1] = y;
            places[count * 3 + 2] = z;
            data[count * 2] = 0xFFFFFFFF;
            data[count * 2 + 1] = 0;
            count++;
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            if (count > 0) {
                data[(count - 1) * 2] = r << 24 | g << 16 | b << 8 | a;
            }
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            if (count > 0) {
                data[(count - 1) * 2 + 1] = v << 16 | u & 0xFFFF;
            }
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }
    }
}

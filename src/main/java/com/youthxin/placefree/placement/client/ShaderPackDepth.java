package com.youthxin.placefree.placement.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import java.lang.reflect.Method;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/**
 * Saves the entity-pass depth for a gizmo drawn after a shader pack's final pass. Iris's final
 * pass leaves hand depth behind, and the vanilla hand prologue clears depth again; the entity depth
 * is restored before the overlay. The gizmo's render type disables depth testing separately. Iris
 * API access is reflective so vanilla and installations without Iris never load an Iris class.
 */
final class ShaderPackDepth {
    @Nullable private static final Object IRIS_API;
    @Nullable private static final Method PACK_IN_USE;

    private static int depthReader = -1;
    private static int snapshot = -1;
    private static int snapshotWidth;
    private static int snapshotHeight;
    private static boolean ready;

    static {
        Object api = null;
        Method inUse = null;
        try {
            Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            api = type.getMethod("getInstance").invoke(null);
            inUse = type.getMethod("isShaderPackInUse");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            api = null;
        }
        IRIS_API = api;
        PACK_IN_USE = inUse;
    }

    private ShaderPackDepth() {}

    static boolean packInUse() {
        if (IRIS_API == null || PACK_IN_USE == null) {
            return false;
        }
        try {
            return (Boolean) PACK_IN_USE.invoke(IRIS_API);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /** Captures the current depth attachment without retaining any framebuffer binding. */
    static void capture() {
        ready = false;
        int source = attachedDepth();
        if (source == 0) {
            return;
        }
        var main = Minecraft.getInstance().getMainRenderTarget();
        ensureDepthObjects(main.width, main.height);
        copyDepth(source, snapshot, main.width, main.height);
        ready = true;
    }

    /** Restores the captured entity depth over the final-pass hand depth. */
    static void restore() {
        if (!ready) {
            return;
        }
        var main = Minecraft.getInstance().getMainRenderTarget();
        try {
            copyDepth(snapshot, main.getDepthTextureId(), main.width, main.height);
        } finally {
            ready = false;
        }
    }

    static void discard() {
        ready = false;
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
            if (snapshot < 0) {
                snapshot = TextureUtil.generateTextureId();
            }
            if (width != snapshotWidth || height != snapshotHeight) {
                snapshotWidth = width;
                snapshotHeight = height;
                GlStateManager._bindTexture(snapshot);
                GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL30.GL_CLAMP_TO_BORDER);
                GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL30.GL_CLAMP_TO_BORDER);
                GlStateManager._texImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_DEPTH_COMPONENT, width, height, 0,
                        GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, null);
            }
        } finally {
            GlStateManager._bindTexture(texture);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
        }
    }

    /** Copies one depth texture into another at the shader target's native pixel dimensions. */
    private static void copyDepth(int source, int destination, int width, int height) {
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, depthReader);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                    GL11.GL_TEXTURE_2D, source, 0);
            GlStateManager._bindTexture(destination);
            GlStateManager._glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
        } finally {
            GlStateManager._bindTexture(texture);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
        }
    }
}

package com.youthxin.fishinglinefix.client.rod;

import com.mojang.blaze3d.systems.RenderSystem;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MAJOR;
import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MINOR;
import static org.lwjgl.glfw.GLFW.GLFW_FALSE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_CORE_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_VISIBLE;
import static org.lwjgl.glfw.GLFW.glfwCreateWindow;
import static org.lwjgl.glfw.GLFW.glfwDefaultWindowHints;
import static org.lwjgl.glfw.GLFW.glfwDestroyWindow;
import static org.lwjgl.glfw.GLFW.glfwMakeContextCurrent;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.glfw.GLFW.glfwWindowHint;
import static org.lwjgl.system.MemoryUtil.NULL;

class DepthCopyTest {
    private static final float DELTA = 1.0E-6F;
    private static long window;

    @BeforeAll
    static void createContext() {
        assertTrue(org.lwjgl.glfw.GLFW.glfwInit());
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        window = glfwCreateWindow(1, 1, "DepthCopyTest", NULL, NULL);
        assertNotEquals(NULL, window);
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        RenderSystem.initRenderThread();
    }

    @AfterAll
    static void destroyContext() {
        if (window != NULL) {
            glfwDestroyWindow(window);
        }
        glfwTerminate();
    }

    @Test
    void copiesDepthBetweenDifferentSizedTextures() throws Exception {
        assertDepthCopy(4, 4, 8, 8);
    }

    @Test
    void copiesDepthBetweenSameSizedTextures() throws Exception {
        assertDepthCopy(4, 4, 4, 4);
    }

    @Test
    void preservesNearerBlockDepthDuringMerge() {
        int blockDepth = depthTexture(4, 4, 0.25F);
        int fartherLineDepth = depthTexture(4, 4, 0.75F);
        int framebuffer = GL30.glGenFramebuffers();
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int[] viewport = new int[4];
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        try {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, blockDepth, 0);
            GL11.glDrawBuffer(GL11.GL_NONE);
            GL11.glReadBuffer(GL11.GL_NONE);
            GL11.glViewport(0, 0, 4, 4);
            assertEquals(GL30.GL_FRAMEBUFFER_COMPLETE, GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER));

            DepthMerge.merge(fartherLineDepth);

            assertEquals(GL11.GL_NO_ERROR, GL11.glGetError());
            FloatBuffer pixels = readDepth(blockDepth, 4, 4);
            try {
                for (int i = 0; i < 16; i++) {
                    assertEquals(0.25F, pixels.get(i), DELTA);
                }
            } finally {
                MemoryUtil.memFree(pixels);
            }
        } finally {
            GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
            GL30.glDeleteFramebuffers(framebuffer);
            GL11.glDeleteTextures(blockDepth);
            GL11.glDeleteTextures(fartherLineDepth);
        }
    }

    private static void assertDepthCopy(int sourceWidth, int sourceHeight, int destinationWidth, int destinationHeight)
            throws Exception {
        int source = depthTexture(sourceWidth, sourceHeight, 0.25F);
        int destination = depthTexture(destinationWidth, destinationHeight, 1.0F);
        try {
            assertTrue(GL11.glIsTexture(source));
            assertTrue(GL11.glIsTexture(destination));
            Method ensure = LineFixRenderer.class.getDeclaredMethod("ensureDepthObjects", int.class, int.class);
            ensure.setAccessible(true);
            ensure.invoke(null, destinationWidth, destinationHeight);
            Method copy = LineFixRenderer.class.getDeclaredMethod("copyDepth", int.class, int.class, int.class, int.class);
            copy.setAccessible(true);
            while (GL11.glGetError() != GL11.GL_NO_ERROR) {
                // Discard context-setup errors before exercising the copy.
            }
            copy.invoke(null, source, destination, destinationWidth, destinationHeight);

            int error = GL11.glGetError();
            FloatBuffer pixels = readDepth(destination, destinationWidth, destinationHeight);
            try {
                assertEquals(GL11.GL_NO_ERROR, error);
                assertEquals(GL30.GL_FRAMEBUFFER_COMPLETE, sourceFramebufferStatus());
                assertEquals(0.25F, pixels.get(0), DELTA);
                int center = (destinationHeight / 2) * destinationWidth + destinationWidth / 2;
                assertEquals(0.25F, pixels.get(center), DELTA);
            } finally {
                MemoryUtil.memFree(pixels);
            }
        } finally {
            GL11.glDeleteTextures(source);
            GL11.glDeleteTextures(destination);
        }
    }

    private static int sourceFramebufferStatus() throws Exception {
        Field reader = LineFixRenderer.class.getDeclaredField("depthReader");
        reader.setAccessible(true);
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, reader.getInt(null));
        try {
            return GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
        }
    }

    private static int depthTexture(int width, int height, float depth) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        FloatBuffer pixels = MemoryUtil.memAllocFloat(width * height);
        try {
            for (int i = 0; i < width * height; i++) {
                pixels.put(depth);
            }
            pixels.flip();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_DEPTH_COMPONENT32F, width, height, 0,
                    GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, pixels);
        } finally {
            MemoryUtil.memFree(pixels);
        }
        return texture;
    }

    private static FloatBuffer readDepth(int texture, int width, int height) {
        FloatBuffer pixels = MemoryUtil.memAllocFloat(width * height);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, pixels);
        return pixels;
    }
}

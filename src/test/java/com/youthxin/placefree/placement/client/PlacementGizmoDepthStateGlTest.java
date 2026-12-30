package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mojang.blaze3d.systems.RenderSystem;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;

class PlacementGizmoDepthStateGlTest {
    private static final int EGL_SURFACE_TYPE = 0x3033;
    private static final int EGL_PBUFFER_BIT = 0x0001;
    private static final int EGL_RENDERABLE_TYPE = 0x3040;
    private static final int EGL_OPENGL_BIT = 0x0008;
    private static final int EGL_RED_SIZE = 0x3024;
    private static final int EGL_GREEN_SIZE = 0x3023;
    private static final int EGL_BLUE_SIZE = 0x3022;
    private static final int EGL_DEPTH_SIZE = 0x3025;
    private static final int EGL_NONE = 0x3038;
    private static final int EGL_OPENGL_API = 0x30A2;

    private interface EglLibrary extends Library {
        Pointer eglGetDisplay(long nativeDisplay);

        boolean eglInitialize(Pointer display, int[] major, int[] minor);

        boolean eglBindAPI(int api);

        boolean eglChooseConfig(
                Pointer display, int[] attribs, Pointer[] configs, int configSize, int[] numConfigs);

        Pointer eglCreateContext(Pointer display, Pointer config, Pointer shareContext, int[] attribs);

        boolean eglMakeCurrent(Pointer display, Pointer draw, Pointer read, Pointer context);

        int eglGetError();

        boolean eglDestroyContext(Pointer display, Pointer context);

        boolean eglTerminate(Pointer display);
    }

    private static EglLibrary egl;
    private static Pointer display;
    private static Pointer context;

    @BeforeAll
    static void setUpSurfacelessGlContext() {
        try {
            egl = Native.load("EGL", EglLibrary.class);
            display = egl.eglGetDisplay(0L);
            int[] major = new int[1];
            int[] minor = new int[1];
            assumeTrue(
                    display != null && egl.eglInitialize(display, major, minor),
                    "EGL display initialization failed");
            assumeTrue(
                    egl.eglBindAPI(EGL_OPENGL_API),
                    () -> "eglBindAPI(EGL_OPENGL_API) failed: 0x"
                            + Integer.toHexString(egl.eglGetError()));
            int[] configAttribs = {
                EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
                EGL_RENDERABLE_TYPE, EGL_OPENGL_BIT,
                EGL_RED_SIZE, 8,
                EGL_GREEN_SIZE, 8,
                EGL_BLUE_SIZE, 8,
                EGL_DEPTH_SIZE, 24,
                EGL_NONE
            };
            Pointer[] configs = new Pointer[1];
            int[] numConfigs = new int[1];
            assumeTrue(
                    egl.eglChooseConfig(display, configAttribs, configs, 1, numConfigs)
                            && numConfigs[0] > 0
                            && configs[0] != null,
                    "No surfaceless EGL OpenGL config available");
            context = egl.eglCreateContext(display, configs[0], null, new int[] {EGL_NONE});
            assumeTrue(
                    context != null,
                    () -> "eglCreateContext failed: 0x" + Integer.toHexString(egl.eglGetError()));
            assumeTrue(
                    egl.eglMakeCurrent(display, null, null, context),
                    "eglMakeCurrent(EGL_NO_SURFACE) failed");
        } catch (RuntimeException | LinkageError t) {
            tearDownSurfacelessGlContext();
            assumeTrue(false, "Surfaceless EGL OpenGL unavailable: " + t);
        }
        GL.createCapabilities();
        NeoForgeTestBootstrap.bootstrap();
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.initRenderThread();
        }
    }

    @AfterAll
    static void tearDownSurfacelessGlContext() {
        if (egl != null && display != null) {
            GL.setCapabilities(null);
            if (context != null) {
                egl.eglMakeCurrent(display, null, null, null);
                egl.eglDestroyContext(display, context);
                context = null;
            }
            egl.eglTerminate(display);
            display = null;
        }
    }

    @Test
    void gizmoDepthSetupDisablesRawDepthTestAndClearRestoresDisabledLequal() {
        RenderSystem.disableDepthTest();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LESS);
        assertTrue(GL11.glIsEnabled(GL11.GL_DEPTH_TEST), "test precondition must enable raw GL_DEPTH_TEST");
        assertEquals(
                GL11.GL_LESS,
                GL11.glGetInteger(GL11.GL_DEPTH_FUNC),
                "test precondition must set raw depth function to GL_LESS");
        try {
            PlacementGizmoRenderer.GIZMO_DEPTH_TEST.setupRenderState();
            assertFalse(
                    GL11.glIsEnabled(GL11.GL_DEPTH_TEST),
                    "GIZMO_DEPTH_TEST.setupRenderState() must turn off raw GL_DEPTH_TEST");
        } finally {
            PlacementGizmoRenderer.GIZMO_DEPTH_TEST.clearRenderState();
        }
        assertFalse(
                GL11.glIsEnabled(GL11.GL_DEPTH_TEST),
                "GIZMO_DEPTH_TEST.clearRenderState() must leave raw GL_DEPTH_TEST disabled");
        assertEquals(
                GL11.GL_LEQUAL,
                GL11.glGetInteger(GL11.GL_DEPTH_FUNC),
                "GIZMO_DEPTH_TEST.clearRenderState() must restore GL_LEQUAL depth function");
    }
}

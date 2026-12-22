package com.youthxin.fishinglinefix.client.rod;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import org.jetbrains.annotations.Nullable;

/** Iris/Oculus hand passes and pre-composite depth, accessed only when either mod is present. */
public final class IrisHands {
    @Nullable
    private static final Object RENDERER;
    @Nullable
    private static final Method ACTIVE;
    @Nullable
    private static final Method SOLID;
    @Nullable
    private static final Field RENDER_TARGETS;
    @Nullable
    private static final Method NO_HAND;
    @Nullable
    private static final Method TEXTURE_ID;
    @Nullable
    private static final Method PRE_COMPOSITE;

    static {
        Object renderer = null;
        Method active = null;
        Method solid = null;
        Field renderTargets = null;
        Method noHand = null;
        Method textureId = null;
        Method preComposite = null;
        try {
            Class<?> type = Class.forName("net.irisshaders.iris.pathways.HandRenderer");
            renderer = type.getField("INSTANCE").get(null);
            active = type.getMethod("isActive");
            solid = type.getMethod("isRenderingSolid");

            Class<?> pipeline = Class.forName("net.irisshaders.iris.pipeline.IrisRenderingPipeline");
            preComposite = pipeline.getMethod("beginTranslucents");
            renderTargets = pipeline.getDeclaredField("renderTargets");
            renderTargets.setAccessible(true);
            noHand = Class.forName("net.irisshaders.iris.targets.RenderTargets").getMethod("getDepthTextureNoHand");
            textureId = Class.forName("net.irisshaders.iris.targets.DepthTexture").getMethod("getTextureId");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            renderer = null;
            renderTargets = null;
            noHand = null;
            textureId = null;
            preComposite = null;
        }
        RENDERER = renderer;
        ACTIVE = active;
        SOLID = solid;
        RENDER_TARGETS = renderTargets;
        NO_HAND = noHand;
        TEXTURE_ID = textureId;
        PRE_COMPOSITE = preComposite;
    }

    private IrisHands() {
    }

    /** Whether this Iris version exposes the hand-after, pre-composite hook and its pre-hand depth texture. */
    public static boolean preComposite() {
        return RENDER_TARGETS != null && NO_HAND != null && TEXTURE_ID != null && PRE_COMPOSITE != null;
    }

    /** Iris's depthtex2: the solid world before its hand pass, or 0 when this version is incompatible. */
    static int noHandDepth(Object pipeline) {
        if (!preComposite()) {
            return 0;
        }
        try {
            Object targets = RENDER_TARGETS.get(pipeline);
            Object depth = NO_HAND.invoke(targets);
            return (Integer) TEXTURE_ID.invoke(depth);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return 0;
        }
    }

    /** Whether the shader pack draws the hands now (either pass). */
    static boolean active() {
        if (RENDERER == null || ACTIVE == null) {
            return false;
        }
        try {
            return (Boolean) ACTIVE.invoke(RENDERER);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Whether the shader pack draws the translucent hands now, its second pass. */
    static boolean translucentPass() {
        if (!active() || SOLID == null) {
            return false;
        }
        try {
            return !(Boolean) SOLID.invoke(RENDERER);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }
}

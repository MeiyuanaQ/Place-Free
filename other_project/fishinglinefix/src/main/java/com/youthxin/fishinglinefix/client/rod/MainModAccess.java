package com.youthxin.fishinglinefix.client.rod;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.pockyl.handson_fishing.look.LineStyle;
import com.pockyl.handson_fishing.look.Ramp;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.player.Player;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Package-private handson_fishing entry points used by the addon without copying their implementations. */
public final class MainModAccess {
    private static final String ROD_PACKAGE = "com.pockyl.handson_fishing.client.rod.";
    private static final Method SHADER_PACK;
    private static final Method SHADOW_PASS;
    private static final Method OWN_HAND;
    private static final Constructor<?> RIBBON;
    private static final RenderType LINE;

    static {
        try {
            Class<?> hanging = Class.forName(ROD_PACKAGE + "Hanging");
            SHADER_PACK = accessible(hanging.getDeclaredMethod("shaderPack"));
            SHADOW_PASS = accessible(hanging.getDeclaredMethod("shadowPass"));
            OWN_HAND = accessible(Class.forName(ROD_PACKAGE + "Unhook").getDeclaredMethod("ownHand", Player.class));

            Class<?> ribbon = Class.forName(ROD_PACKAGE + "LineRibbon", false, MainModAccess.class.getClassLoader());
            RIBBON = accessible(ribbon.getDeclaredConstructor(VertexConsumer.class, Matrix4f.class, Vector3f.class, int.class,
                    Ramp.class, LineStyle.class, float.class));
            Field line = accessible(Class.forName(ROD_PACKAGE + "FishingRenderTypes").getDeclaredField("LINE"));
            LINE = (RenderType) line.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private MainModAccess() {
    }

    static boolean shaderPack() {
        return (boolean) invoke(SHADER_PACK);
    }

    static boolean shadowPass() {
        return (boolean) invoke(SHADOW_PASS);
    }

    public static boolean ownHand(Player angler) {
        return (boolean) invoke(OWN_HAND, angler);
    }

    static RenderType lineType() {
        return LINE;
    }

    public static LineRibbonAccess ribbon(VertexConsumer out, Matrix4f pose, Vector3f eye, int light, Ramp ramp,
            LineStyle style, float width) {
        try {
            return (LineRibbonAccess) RIBBON.newInstance(out, pose, eye, light, ramp, style, width);
        } catch (ReflectiveOperationException e) {
            throw invocationFailure(e);
        }
    }

    private static Object invoke(Method method, Object... arguments) {
        try {
            return method.invoke(null, arguments);
        } catch (ReflectiveOperationException e) {
            throw invocationFailure(e);
        }
    }

    private static <T extends java.lang.reflect.AccessibleObject> T accessible(T object) {
        object.setAccessible(true);
        return object;
    }

    private static RuntimeException invocationFailure(ReflectiveOperationException exception) {
        if (exception instanceof InvocationTargetException invocation) {
            Throwable cause = invocation.getCause();
            if (cause instanceof RuntimeException runtime) {
                return runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
        }
        return new IllegalStateException("Unable to access handson_fishing package-private rendering API", exception);
    }
}

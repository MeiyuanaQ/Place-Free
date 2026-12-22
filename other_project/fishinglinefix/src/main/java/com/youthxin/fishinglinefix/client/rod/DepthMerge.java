package com.youthxin.fishinglinefix.client.rod;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/** Merges a saved hand depth back without replacing nearer line or world depth. */
final class DepthMerge {
    private static final String VERTEX = """
            #version 330 core
            out vec2 uv;
            void main() {
                vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                uv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            uniform sampler2D handDepth;
            in vec2 uv;
            void main() {
                gl_FragDepth = texture(handDepth, uv).r;
            }
            """;
    private static int program = -1;
    private static int vertexArray = -1;
    private static int sampler;

    private DepthMerge() {
    }

    /** Writes only hand fragments closer than the current world/line depth; colour attachments stay untouched. */
    static void merge(int handDepth) {
        ensureProgram();
        int oldProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int oldVertexArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int oldActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        boolean oldDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean oldBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean oldCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean oldScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        int oldDepthFunction = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean oldDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var colorMask = stack.malloc(4);
            GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, colorMask);
            byte red = colorMask.get();
            byte green = colorMask.get();
            byte blue = colorMask.get();
            byte alpha = colorMask.get();

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            int oldTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            try {
                GL20.glUseProgram(program);
                GL30.glBindVertexArray(vertexArray);
                GlStateManager._bindTexture(handDepth);
                GL20.glUniform1i(sampler, 0);
                RenderSystem.disableBlend();
                RenderSystem.disableCull();
                GlStateManager._disableScissorTest();
                RenderSystem.enableDepthTest();
                RenderSystem.depthFunc(GL11.GL_LESS);
                RenderSystem.depthMask(true);
                RenderSystem.colorMask(false, false, false, false);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
            } finally {
                GlStateManager._bindTexture(oldTexture);
                GL13.glActiveTexture(oldActiveTexture);
                GL20.glUseProgram(oldProgram);
                GL30.glBindVertexArray(oldVertexArray);
                RenderSystem.colorMask(red != 0, green != 0, blue != 0, alpha != 0);
                RenderSystem.depthMask(oldDepthMask);
                RenderSystem.depthFunc(oldDepthFunction);
                restore(GL11.GL_DEPTH_TEST, oldDepth);
                restore(GL11.GL_BLEND, oldBlend);
                restore(GL11.GL_CULL_FACE, oldCull);
                restore(GL11.GL_SCISSOR_TEST, oldScissor);
            }
        }
    }

    private static void restore(int state, boolean enabled) {
        switch (state) {
            case GL11.GL_DEPTH_TEST -> {
                if (enabled) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
            }
            case GL11.GL_BLEND -> {
                if (enabled) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
            }
            case GL11.GL_CULL_FACE -> {
                if (enabled) RenderSystem.enableCull(); else RenderSystem.disableCull();
            }
            case GL11.GL_SCISSOR_TEST -> {
                if (enabled) GlStateManager._enableScissorTest(); else GlStateManager._disableScissorTest();
            }
            default -> throw new IllegalArgumentException("Unknown GL state " + state);
        }
    }

    private static void ensureProgram() {
        if (program >= 0) {
            return;
        }
        int vertex = shader(GL20.GL_VERTEX_SHADER, VERTEX);
        int fragment = shader(GL20.GL_FRAGMENT_SHADER, FRAGMENT);
        int linked = GL20.glCreateProgram();
        GL20.glAttachShader(linked, vertex);
        GL20.glAttachShader(linked, fragment);
        GL20.glLinkProgram(linked);
        GL20.glDeleteShader(vertex);
        GL20.glDeleteShader(fragment);
        if (GL20.glGetProgrami(linked, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(linked);
            GL20.glDeleteProgram(linked);
            throw new IllegalStateException("Unable to link hand depth merge: " + log);
        }
        program = linked;
        sampler = GL20.glGetUniformLocation(program, "handDepth");
        vertexArray = GL30.glGenVertexArrays();
    }

    private static int shader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("Unable to compile hand depth merge: " + log);
        }
        return shader;
    }
}

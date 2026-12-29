package com.mcjournal.client;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.lwjgl.opengl.GL20.*;

public class ShaderProgram {
    private int programId;
    private final String vertexResourcePath;
    private final String fragmentResourcePath;
    private final Map<String, Integer> uniforms = new HashMap<>();
    private final Set<String> warnedMissingUniforms = new HashSet<>();

    public ShaderProgram(String vertexResourcePath, String fragmentResourcePath) {
        this.vertexResourcePath = vertexResourcePath;
        this.fragmentResourcePath = fragmentResourcePath;

        int createdProgram = 0;
        int vShader = 0;
        int fShader = 0;
        boolean linked = false;
        try {
            String vertexSource = loadResource(vertexResourcePath);
            String fragmentSource = loadResource(fragmentResourcePath);

            createdProgram = glCreateProgram();
            if (createdProgram == 0) {
                throw new RuntimeException("Could not create OpenGL Shader Program for "
                        + vertexResourcePath + " + " + fragmentResourcePath);
            }

            vShader = createShader(vertexSource, GL_VERTEX_SHADER, vertexResourcePath);
            fShader = createShader(fragmentSource, GL_FRAGMENT_SHADER, fragmentResourcePath);

            glAttachShader(createdProgram, vShader);
            glAttachShader(createdProgram, fShader);
            glLinkProgram(createdProgram);

            if (glGetProgrami(createdProgram, GL_LINK_STATUS) == 0) {
                throw new RuntimeException("Error linking Shader Program (" + vertexResourcePath
                        + " + " + fragmentResourcePath + "): " + glGetProgramInfoLog(createdProgram, 1024));
            }

            this.programId = createdProgram;
            linked = true;
        } finally {
            if (vShader != 0) {
                if (createdProgram != 0) glDetachShader(createdProgram, vShader);
                glDeleteShader(vShader);
            }
            if (fShader != 0) {
                if (createdProgram != 0) glDetachShader(createdProgram, fShader);
                glDeleteShader(fShader);
            }
            if (!linked && createdProgram != 0) {
                glDeleteProgram(createdProgram);
                this.programId = 0;
            }
        }
    }

    private int createShader(String shaderCode, int shaderType, String path) {
        int shaderId = glCreateShader(shaderType);
        String stage = (shaderType == GL_VERTEX_SHADER) ? "VERTEX" : "FRAGMENT";
        if (shaderId == 0) {
            throw new RuntimeException("Error creating " + stage + " shader for " + path);
        }

        glShaderSource(shaderId, shaderCode);
        glCompileShader(shaderId);

        if (glGetShaderi(shaderId, GL_COMPILE_STATUS) == 0) {
            String log = glGetShaderInfoLog(shaderId, 1024);
            glDeleteShader(shaderId);
            throw new RuntimeException("Error compiling " + stage + " shader (" + path + "): " + log);
        }

        return shaderId;
    }

    public static String loadResource(String path) {
        String cleanPath = path.startsWith("/") ? path.substring(1) : path;

        // 1. Try Classpath
        try (InputStream in = ShaderProgram.class.getResourceAsStream("/" + cleanPath)) {
            if (in != null) {
                return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                        .lines().collect(Collectors.joining("\n"));
            }
        } catch (Exception ignored) {}

        // 2. Try Local File System
        java.io.File file = new java.io.File("engine/resources/" + cleanPath);
        if (file.exists()) {
            try {
                return java.nio.file.Files.readString(file.toPath(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                throw new RuntimeException("Failed to read shader file: " + file.getAbsolutePath(), e);
            }
        }

        throw new RuntimeException("Shader resource not found: " + path);
    }

    public void bind() {
        if (programId != 0) {
            glUseProgram(programId);
        }
    }

    public void unbind() {
        glUseProgram(0);
    }

    public int getProgramId() {
        return programId;
    }

    public boolean isCleanedUp() {
        return programId == 0;
    }

    public void cleanup() {
        unbind();
        if (programId != 0) {
            glDeleteProgram(programId);
            programId = 0;
        }
        uniforms.clear();
        warnedMissingUniforms.clear();
    }

    public int getUniformLocation(String uniformName) {
        if (programId == 0) {
            return -1;
        }
        Integer cached = uniforms.get(uniformName);
        if (cached != null) {
            return cached;
        }
        int location = glGetUniformLocation(programId, uniformName);
        uniforms.put(uniformName, location);
        if (location < 0 && warnedMissingUniforms.add(uniformName)) {
            System.err.println("[ShaderProgram] Warning: Uniform '" + uniformName
                    + "' not found or optimized out in (" + vertexResourcePath
                    + " + " + fragmentResourcePath + ")");
        }
        return location;
    }

    public void setUniform(String uniformName, int value) {
        glUniform1i(getUniformLocation(uniformName), value);
    }

    public void setUniform(String uniformName, float value) {
        glUniform1f(getUniformLocation(uniformName), value);
    }

    public void setUniform(String uniformName, org.joml.Vector2f value) {
        glUniform2f(getUniformLocation(uniformName), value.x, value.y);
    }

    public void setUniform(String uniformName, Vector3f value) {
        glUniform3f(getUniformLocation(uniformName), value.x, value.y, value.z);
    }

    public void setUniform(String uniformName, Vector4f value) {
        glUniform4f(getUniformLocation(uniformName), value.x, value.y, value.z, value.w);
    }

    public void setUniform(String uniformName, Matrix4f value) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer fb = stack.mallocFloat(16);
            value.get(fb);
            glUniformMatrix4fv(getUniformLocation(uniformName), false, fb);
        }
    }
}

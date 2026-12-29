package com.mcjournal.client;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.SkyVisibilityCalculator;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeSampler;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL31.*;
import static org.lwjgl.opengl.GL33.*;

/**
 * Manages both gameplay splash debris particles and Phase 2.5 M8 ambient environmental particles.
 *
 * Ambient particles use a bounded, zero-allocation Structure-of-Arrays (SoA) pool rendered in
 * a single OpenGL 3.3 Core instanced draw call ({@code glDrawArraysInstanced}), respecting
 * biome identity, M7 sky visibility, time of day, solid terrain, and loaded chunk boundaries.
 */
public class ParticleManager {
    public static final int MAX_SPLASH_PARTICLES = 128;
    public static final int MAX_AMBIENT_PARTICLES = 256;
    private static final int INSTANCE_FLOATS = 11; // posSize(4) + colorAlpha(4) + glowShapeSpin(3)
    private static final float CULL_PADDING = 6.0f;
    private static final float CULL_HEIGHT_PAD = 14.0f;

    public enum AmbientKind {
        POLLEN,
        FOREST_LEAF,
        FIREFLY,
        CAVE_DUST,
        DESERT_DUST,
        SHORE_MIST
    }

    public static class Particle {
        public Vector3f pos = new Vector3f();
        public Vector3f velocity = new Vector3f();
        public Vector4f color = new Vector4f();
        public float scale;
        public float lifetime;
        public float maxLifetime;
    }

    // Legacy splash debris pool (bounded)
    private final List<Particle> particles = new ArrayList<>();
    private final Random random = new Random();

    // M8 bounded zero-allocation SoA ambient particle pool
    private final float[] ambX = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambY = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambZ = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambVx = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambVy = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambVz = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambR = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambG = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambB = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambAlpha = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambSize = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambAge = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambMaxAge = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambPhase = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambGlow = new float[MAX_AMBIENT_PARTICLES];
    private final float[] ambShape = new float[MAX_AMBIENT_PARTICLES]; // 0 = soft mote, 1 = leaf flake
    private final float[] ambSpin = new float[MAX_AMBIENT_PARTICLES];
    private final AmbientKind[] ambKind = new AmbientKind[MAX_AMBIENT_PARTICLES];
    private int ambientCount = 0;
    private float ambientTime = 0.0f;
    private float spawnAccum = 0.0f;
    private float lastSunDirY = 0.94f;
    private long lastAmbientUpdateNanos = 0L;
    private int lastAmbientDrawCalls = 0;

    // Reusable scratch buffers/colors (zero per-frame heap allocation)
    private final Vector4f tmpSplashColor = new Vector4f();
    private final Random detRandom = new Random();

    // Splash GL resources
    private ShaderProgram shader;
    private int vao;
    private int vbo;

    // Ambient instanced GL resources
    private ShaderProgram ambientShader;
    private int ambientVao;
    private int ambientQuadVbo;
    private int ambientInstanceVbo;
    private FloatBuffer ambientInstanceBuffer;

    public void init() {
        this.shader = new ShaderProgram("/shaders/particle_vertex.glsl", "/shaders/particle_fragment.glsl");
        initCube();
        this.ambientShader = new ShaderProgram("/shaders/ambient_particle_vertex.glsl", "/shaders/ambient_particle_fragment.glsl");
        initAmbientInstancing();
    }

    private void initCube() {
        float min = -0.5f;
        float max = 0.5f;

        float[] vertices = {
            // Front
            min, min, max, 0, 0,  max, min, max, 1, 0,  max, max, max, 1, 1,
            min, min, max, 0, 0,  max, max, max, 1, 1,  min, max, max, 0, 1,
            // Back
            max, min, min, 0, 0,  min, min, min, 1, 0,  min, max, min, 1, 1,
            max, min, min, 0, 0,  min, max, min, 1, 1,  max, max, min, 0, 1,
            // Top
            min, max, max, 0, 0,  max, max, max, 1, 0,  max, max, min, 1, 1,
            min, max, max, 0, 0,  max, max, min, 1, 1,  min, max, min, 0, 1,
            // Bottom
            min, min, min, 0, 0,  max, min, min, 1, 0,  max, min, max, 1, 1,
            min, min, min, 0, 0,  max, min, max, 1, 1,  min, min, max, 0, 1,
            // Right
            max, min, max, 0, 0,  max, min, min, 1, 0,  max, max, min, 1, 1,
            max, min, max, 0, 0,  max, max, min, 1, 1,  max, max, max, 0, 1,
            // Left
            min, min, min, 0, 0,  min, min, max, 1, 0,  min, max, max, 1, 1,
            min, min, min, 0, 0,  min, max, max, 1, 1,  min, max, min, 0, 1
        };

        FloatBuffer vertexBuffer = MemoryUtil.memAllocFloat(vertices.length);
        vertexBuffer.put(vertices).flip();

        vao = glGenVertexArrays();
        vbo = glGenBuffers();

        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, vertexBuffer, GL_STATIC_DRAW);

        glVertexAttribPointer(0, 3, GL_FLOAT, false, 5 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);

        glVertexAttribPointer(1, 2, GL_FLOAT, false, 5 * Float.BYTES, 3 * Float.BYTES);
        glEnableVertexAttribArray(1);

        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);

        MemoryUtil.memFree(vertexBuffer);
    }

    private void initAmbientInstancing() {
        float[] quad = {
            -0.5f, -0.5f, 0.0f, 0.0f,
             0.5f, -0.5f, 1.0f, 0.0f,
             0.5f,  0.5f, 1.0f, 1.0f,
            -0.5f, -0.5f, 0.0f, 0.0f,
             0.5f,  0.5f, 1.0f, 1.0f,
            -0.5f,  0.5f, 0.0f, 1.0f
        };

        ambientInstanceBuffer = MemoryUtil.memAllocFloat(MAX_AMBIENT_PARTICLES * INSTANCE_FLOATS);

        ambientVao = glGenVertexArrays();
        glBindVertexArray(ambientVao);

        ambientQuadVbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, ambientQuadVbo);
        FloatBuffer qb = MemoryUtil.memAllocFloat(quad.length);
        qb.put(quad).flip();
        glBufferData(GL_ARRAY_BUFFER, qb, GL_STATIC_DRAW);
        MemoryUtil.memFree(qb);

        glVertexAttribPointer(0, 2, GL_FLOAT, false, 4 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, 4 * Float.BYTES, 2 * Float.BYTES);
        glEnableVertexAttribArray(1);

        ambientInstanceVbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, ambientInstanceVbo);
        glBufferData(GL_ARRAY_BUFFER, (long) MAX_AMBIENT_PARTICLES * INSTANCE_FLOATS * Float.BYTES, GL_DYNAMIC_DRAW);

        int stride = INSTANCE_FLOATS * Float.BYTES;
        glVertexAttribPointer(2, 4, GL_FLOAT, false, stride, 0);
        glEnableVertexAttribArray(2);
        glVertexAttribDivisor(2, 1);

        glVertexAttribPointer(3, 4, GL_FLOAT, false, stride, 4L * Float.BYTES);
        glEnableVertexAttribArray(3);
        glVertexAttribDivisor(3, 1);

        glVertexAttribPointer(4, 3, GL_FLOAT, false, stride, 8L * Float.BYTES);
        glEnableVertexAttribArray(4);
        glVertexAttribDivisor(4, 1);

        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
    }

    /**
     * Resolves the maximum active ambient particle cap for the given density level.
     *   0 = Off (0), 1 = Low (64), 2 = Medium/Default (144), 3 = High (256)
     */
    public static int getDensityCap(int densityLevel) {
        return switch (Math.clamp(densityLevel, 0, 3)) {
            case 0 -> 0;
            case 1 -> 64;
            case 2 -> 144;
            default -> MAX_AMBIENT_PARTICLES;
        };
    }

    /**
     * Pure environmental selection rule reused by live spawning and unit tests.
     * Returns null when no ambient effect belongs at the sampled condition.
     */
    public static AmbientKind selectAmbientKind(String biomeId, float skyVis, float sunDirY,
                                                boolean nearLeaves, boolean nearWater, double roll) {
        String id = (biomeId == null) ? "" : biomeId.toLowerCase().trim();

        // 1. Sheltered caves & deep overhangs always receive subtle suspended cave dust
        if (skyVis <= 0.35f) {
            return AmbientKind.CAVE_DUST;
        }

        // 2. Dusk / night: calm fireflies only in plains and forests (zero desert/mountain/ocean fireflies)
        if (sunDirY < 0.08f) {
            if (("plains".equals(id) || "forest".equals(id)) && skyVis >= 0.35f) {
                return AmbientKind.FIREFLY;
            }
            return null;
        }

        // 3. Daytime & golden hour biome-appropriate subtle particles
        return switch (id) {
            case "desert" -> (skyVis >= 0.50f) ? AmbientKind.DESERT_DUST : null;
            case "forest" -> {
                if (nearLeaves && skyVis >= 0.25f && roll < 0.52) {
                    yield AmbientKind.FOREST_LEAF;
                }
                if (nearWater && skyVis >= 0.55f && roll > 0.86) {
                    yield AmbientKind.SHORE_MIST;
                }
                yield (skyVis >= 0.45f) ? AmbientKind.POLLEN : null;
            }
            case "plains" -> {
                if (nearWater && skyVis >= 0.55f && roll < 0.34) {
                    yield AmbientKind.SHORE_MIST;
                }
                yield (skyVis >= 0.45f) ? AmbientKind.POLLEN : null;
            }
            case "ocean" -> (nearWater && skyVis >= 0.55f) ? AmbientKind.SHORE_MIST : null;
            case "mountains" -> null; // Keep exposed alpine peaks crisp & clean (caves still get CAVE_DUST)
            default -> null;
        };
    }

    public void setSunElevation(float sunDirY) {
        this.lastSunDirY = sunDirY;
    }

    public void spawnWaterSplashParticles(int bx, int by, int bz, BlockState state) {
        if (state == null) return;
        Vector4f baseColor = parseHexColor(state.getBlock().getColorHex());
        int count = 3;

        for (int i = 0; i < count; i++) {
            if (particles.size() >= MAX_SPLASH_PARTICLES) {
                particles.remove(0);
            }
            Particle p = new Particle();
            float rx = bx + 0.5f + (random.nextFloat() - 0.5f) * 0.4f;
            float ry = by + 0.8f + (random.nextFloat() - 0.5f) * 0.2f;
            float rz = bz + 0.5f + (random.nextFloat() - 0.5f) * 0.4f;
            p.pos.set(rx, ry, rz);

            float vx = (random.nextFloat() - 0.5f) * 1.5f;
            float vy = Math.max(0.5f, 1.2f + random.nextFloat() * 1.5f);
            float vz = (random.nextFloat() - 0.5f) * 1.5f;
            p.velocity.set(vx, vy, vz);

            float shade = 0.8f + random.nextFloat() * 0.3f;
            p.color.set(baseColor.x * shade, baseColor.y * shade, baseColor.z * shade, 1.0f);

            p.scale = 0.05f + random.nextFloat() * 0.04f;
            p.maxLifetime = 0.3f + random.nextFloat() * 0.3f;
            p.lifetime = p.maxLifetime;

            particles.add(p);
        }
    }

    public void update(double deltaTime, ChunkManager world) {
        float dt = (float) deltaTime;
        float gravity = -18.0f;

        Iterator<Particle> it = particles.iterator();
        while (it.hasNext()) {
            Particle p = it.next();
            p.lifetime -= dt;
            if (p.lifetime <= 0) {
                it.remove();
                continue;
            }

            p.velocity.y += gravity * dt;
            p.velocity.x *= 0.96f;
            p.velocity.z *= 0.96f;

            p.pos.x += p.velocity.x * dt;
            p.pos.y += p.velocity.y * dt;
            p.pos.z += p.velocity.z * dt;

            int floorX = (int) Math.floor(p.pos.x);
            int floorY = (int) Math.floor(p.pos.y);
            int floorZ = (int) Math.floor(p.pos.z);

            if (world != null && world.getBlockStateAt(floorX, floorY, floorZ).isSolid()) {
                p.pos.y = floorY + 1.01f;
                p.velocity.y = -p.velocity.y * 0.3f;
                p.velocity.x *= 0.6f;
                p.velocity.z *= 0.6f;
            }
        }
    }

    /**
     * Advances and spawns bounded biome/sky/time-aware ambient particles around {@code centerPos}.
     * Pure CPU (headless-safe). Immediately clears and returns when M8 is disabled or density is 0.
     */
    public void updateAmbient(double deltaTime, ChunkManager world, float centerX, float centerY, float centerZ, float sunDirY) {
        long t0 = System.nanoTime();
        this.lastSunDirY = sunDirY;
        int cap = RenderingConfig.m8AmbientParticlesEnabled ? getDensityCap(RenderingConfig.m8ParticleDensity) : 0;
        if (cap <= 0 || world == null) {
            ambientCount = 0;
            lastAmbientUpdateNanos = System.nanoTime() - t0;
            return;
        }

        float dt = (float) Math.max(0.0, deltaTime);
        ambientTime += dt;
        float radius = Math.max(6.0f, RenderingConfig.m8ParticleRadius);
        float maxDistSq = (radius + CULL_PADDING) * (radius + CULL_PADDING);

        // 1. Update & cull existing ambient particles (O(1) swap-remove)
        int i = 0;
        while (i < ambientCount) {
            ambAge[i] += dt;
            if (ambAge[i] >= ambMaxAge[i]) {
                removeAmbientAt(i);
                continue;
            }

            float dx = ambX[i] - centerX;
            float dy = ambY[i] - centerY;
            float dz = ambZ[i] - centerZ;
            if (dx * dx + dz * dz > maxDistSq || Math.abs(dy) > CULL_HEIGHT_PAD) {
                removeAmbientAt(i);
                continue;
            }

            int cx = Math.floorDiv((int) Math.floor(ambX[i]), Chunk.SIZE);
            int cz = Math.floorDiv((int) Math.floor(ambZ[i]), Chunk.SIZE);
            if (!world.isChunkLoaded(cx, cz)) {
                removeAmbientAt(i);
                continue;
            }

            // Gentle analytical drift matched to M5 breeze direction (0.86, 0.51)
            float phase = ambPhase[i];
            AmbientKind kind = ambKind[i];
            float wx, wy, wz;
            if (kind == AmbientKind.FOREST_LEAF) {
                wx = ambVx[i] + (float) Math.sin(ambientTime * 1.4f + phase) * 0.36f;
                wz = ambVz[i] + (float) Math.cos(ambientTime * 1.1f + phase * 1.3f) * 0.28f;
                wy = ambVy[i] + (float) Math.sin(ambientTime * 2.1f + phase) * 0.08f;
            } else if (kind == AmbientKind.FIREFLY) {
                wx = ambVx[i] + (float) Math.sin(ambientTime * 0.9f + phase) * 0.24f;
                wz = ambVz[i] + (float) Math.cos(ambientTime * 0.75f + phase * 1.5f) * 0.24f;
                wy = ambVy[i] + (float) Math.sin(ambientTime * 1.35f + phase * 0.7f) * 0.16f;
            } else if (kind == AmbientKind.CAVE_DUST) {
                wx = ambVx[i] + (float) Math.sin(ambientTime * 0.55f + phase) * 0.06f;
                wz = ambVz[i] + (float) Math.cos(ambientTime * 0.50f + phase * 1.2f) * 0.06f;
                wy = ambVy[i] + (float) Math.sin(ambientTime * 0.65f + phase) * 0.05f;
            } else if (kind == AmbientKind.DESERT_DUST) {
                wx = ambVx[i] + (float) Math.sin(ambientTime * 0.8f + phase) * 0.22f;
                wz = ambVz[i] + (float) Math.cos(ambientTime * 0.7f + phase) * 0.15f;
                wy = ambVy[i] + (float) Math.sin(ambientTime * 1.1f + phase) * 0.06f;
            } else {
                wx = ambVx[i] + (float) Math.sin(ambientTime * 0.85f + phase) * 0.14f;
                wz = ambVz[i] + (float) Math.cos(ambientTime * 0.70f + phase * 1.1f) * 0.12f;
                wy = ambVy[i] + (float) Math.sin(ambientTime * 0.95f + phase) * 0.07f;
            }

            float nx = ambX[i] + wx * dt;
            float ny = ambY[i] + wy * dt;
            float nz = ambZ[i] + wz * dt;

            // Stop particles from passing through solid blocks or water
            BlockState target = world.getBlockStateAt((int) Math.floor(nx), (int) Math.floor(ny), (int) Math.floor(nz));
            if (target.isSolid() || target.isWater()) {
                removeAmbientAt(i);
                continue;
            }

            ambX[i] = nx;
            ambY[i] = ny;
            ambZ[i] = nz;
            i++;
        }

        // Trim if density setting was lowered at runtime
        while (ambientCount > cap) {
            ambientCount--;
        }

        // 2. Spawn new particles gradually up to cap (clamp hitch dt burst to 4 spawns/tick)
        float targetRate = cap / 5.5f;
        spawnAccum = Math.min(spawnAccum + dt * targetRate, 4.0f);
        int attempts = 0;
        int maxAttempts = Math.min(16, (int) Math.ceil(spawnAccum) * 4);
        while (spawnAccum >= 1.0f && ambientCount < cap && attempts < maxAttempts) {
            attempts++;
            if (trySpawnOne(random, world, centerX, centerY, centerZ, radius, sunDirY, false, 0f, 0f, 1f)) {
                spawnAccum -= 1.0f;
            }
        }
        lastAmbientUpdateNanos = System.nanoTime() - t0;
    }

    /**
     * Deterministically populates the ambient pool around a viewpoint for repeatable visual captures.
     * Pure CPU (zero OpenGL calls). Biases spawns subtly inside the camera's forward hemisphere.
     */
    public void populateDeterministic(long seed, ChunkManager world, Vector3f camPos,
                                      Vector3f lookDir, float sunDirY, float animTime) {
        long t0 = System.nanoTime();
        this.lastSunDirY = sunDirY;
        this.ambientTime = animTime;
        this.ambientCount = 0;

        int cap = RenderingConfig.m8AmbientParticlesEnabled ? getDensityCap(RenderingConfig.m8ParticleDensity) : 0;
        if (cap <= 0 || world == null || camPos == null) {
            lastAmbientUpdateNanos = System.nanoTime() - t0;
            return;
        }

        long mixedSeed = seed
                ^ (Double.doubleToLongBits(camPos.x) * 0x9E3779B97F4A7C15L)
                ^ (Double.doubleToLongBits(camPos.y) * 0xBF58476D1CE4E5B9L)
                ^ (Double.doubleToLongBits(camPos.z) * 0x94D049BB133111EBL)
                ^ (Float.floatToIntBits(sunDirY) * 31L);
        detRandom.setSeed(mixedSeed);

        float lx = (lookDir != null) ? lookDir.x : 0.0f;
        float lz = (lookDir != null) ? lookDir.z : -1.0f;
        float len = (float) Math.hypot(lx, lz);
        if (len > 1e-4f) {
            lx /= len;
            lz /= len;
        } else {
            lx = 0.0f;
            lz = -1.0f;
        }

        float radius = Math.max(6.0f, RenderingConfig.m8ParticleRadius);
        int maxAttempts = cap * 8;
        int attempts = 0;
        while (ambientCount < cap && attempts < maxAttempts) {
            attempts++;
            trySpawnOne(detRandom, world, camPos.x, camPos.y, camPos.z, radius, sunDirY, true, lx, lz, 0.72f);
        }
        lastAmbientUpdateNanos = System.nanoTime() - t0;
    }

    private boolean trySpawnOne(Random rng, ChunkManager world, float cx0, float cy0, float cz0,
                                float radius, float sunDirY, boolean biasForward, float lookX, float lookZ,
                                float forwardChance) {
        if (ambientCount >= MAX_AMBIENT_PARTICLES) return false;

        float dist = 1.6f + (float) Math.sqrt(rng.nextFloat()) * (radius - 1.6f);
        float px, pz;
        if (biasForward && rng.nextFloat() < forwardChance) {
            float coneAngle = (rng.nextFloat() - 0.5f) * 1.45f; // ~83 deg forward cone
            float baseAngle = (float) Math.atan2(lookZ, lookX);
            float ang = baseAngle + coneAngle;
            px = cx0 + (float) Math.cos(ang) * dist;
            pz = cz0 + (float) Math.sin(ang) * dist;
        } else {
            float ang = rng.nextFloat() * (float) (Math.PI * 2.0);
            px = cx0 + (float) Math.cos(ang) * dist;
            pz = cz0 + (float) Math.sin(ang) * dist;
        }
        float py = cy0 + (rng.nextFloat() - 0.45f) * 10.5f;

        int bx = (int) Math.floor(px);
        int by = (int) Math.floor(py);
        int bz = (int) Math.floor(pz);
        if (by < 1 || by >= Chunk.HEIGHT - 2) return false;
        if (!world.isChunkLoaded(Math.floorDiv(bx, Chunk.SIZE), Math.floorDiv(bz, Chunk.SIZE))) return false;

        // Require strictly open non-solid, non-water air
        BlockState state = world.getBlockStateAt(bx, by, bz);
        if (!state.isAir() && !state.isPlant()) return false;

        float skyVis = SkyVisibilityCalculator.samplePointSkyVisibility(world, bx, by, bz);
        String biomeId = "plains";
        com.mcjournal.TerrainGenerator gen = world.getGenerator();
        if (gen != null) {
            Biome b = gen.isGeographyV6()
                ? gen.resolveBiomeAt(bx, bz)
                : (gen.getBiomeSampler() != null ? gen.getBiomeSampler().getBiome(bx, bz) : null);
            if (b != null) biomeId = b.getId();
        }

        boolean nearLeaves = hasNearbyLeaves(world, bx, by, bz);
        boolean nearWater = hasNearbyWaterBelow(world, bx, by, bz);

        AmbientKind kind = selectAmbientKind(biomeId, skyVis, sunDirY, nearLeaves, nearWater, rng.nextDouble());
        if (kind == null) return false;

        // Keep shore mist low near water level
        if (kind == AmbientKind.SHORE_MIST && !hasNearbyWaterBelow(world, bx, by, bz)) {
            return false;
        }

        initAmbientParticle(ambientCount++, kind, rng, px, py, pz, biomeId, biasForward);
        return true;
    }

    private void initAmbientParticle(int idx, AmbientKind kind, Random rng,
                                     float px, float py, float pz, String biomeId, boolean deterministic) {
        ambX[idx] = px;
        ambY[idx] = py;
        ambZ[idx] = pz;
        ambKind[idx] = kind;
        ambPhase[idx] = rng.nextFloat() * (float) (Math.PI * 2.0);
        ambSpin[idx] = rng.nextFloat() * (float) (Math.PI * 2.0);

        switch (kind) {
            case POLLEN -> {
                ambVx[idx] = 0.22f + rng.nextFloat() * 0.16f;
                ambVz[idx] = 0.12f + rng.nextFloat() * 0.10f;
                ambVy[idx] = -0.02f + rng.nextFloat() * 0.06f;
                ambR[idx] = 1.05f;
                ambG[idx] = 0.94f + rng.nextFloat() * 0.10f;
                ambB[idx] = 0.56f + rng.nextFloat() * 0.16f;
                ambAlpha[idx] = 0.44f + rng.nextFloat() * 0.26f;
                ambSize[idx] = 0.075f + rng.nextFloat() * 0.045f;
                ambMaxAge[idx] = 5.0f + rng.nextFloat() * 4.0f;
                ambGlow[idx] = 0.20f;
                ambShape[idx] = 0.0f;
            }
            case FOREST_LEAF -> {
                BiomeVisualPalette.TintSet tint = BiomeVisualPalette.getForBiomeId(biomeId);
                float tone = 0.85f + rng.nextFloat() * 0.35f;
                if (rng.nextFloat() < 0.28f) {
                    // Warm sunlit olive-gold leaf variation
                    ambR[idx] = 0.42f * tone * tint.foliageR();
                    ambG[idx] = 0.40f * tone * tint.foliageG();
                    ambB[idx] = 0.10f * tone * tint.foliageB();
                } else {
                    ambR[idx] = 0.16f * tone * tint.foliageR();
                    ambG[idx] = 0.38f * tone * tint.foliageG();
                    ambB[idx] = 0.09f * tone * tint.foliageB();
                }
                ambVx[idx] = 0.34f + rng.nextFloat() * 0.24f;
                ambVz[idx] = 0.18f + rng.nextFloat() * 0.16f;
                ambVy[idx] = -0.42f - rng.nextFloat() * 0.24f;
                ambAlpha[idx] = 0.78f + rng.nextFloat() * 0.16f;
                ambSize[idx] = 0.13f + rng.nextFloat() * 0.06f;
                ambMaxAge[idx] = 6.0f + rng.nextFloat() * 4.0f;
                ambGlow[idx] = 0.0f;
                ambShape[idx] = 1.0f;
            }
            case FIREFLY -> {
                ambVx[idx] = (rng.nextFloat() - 0.5f) * 0.16f;
                ambVz[idx] = (rng.nextFloat() - 0.5f) * 0.16f;
                ambVy[idx] = (rng.nextFloat() - 0.5f) * 0.08f;
                ambR[idx] = 1.05f;
                ambG[idx] = 0.92f + rng.nextFloat() * 0.16f;
                ambB[idx] = 0.22f + rng.nextFloat() * 0.10f;
                ambAlpha[idx] = 0.72f + rng.nextFloat() * 0.24f;
                ambSize[idx] = 0.09f + rng.nextFloat() * 0.05f;
                ambMaxAge[idx] = 6.5f + rng.nextFloat() * 4.5f;
                ambGlow[idx] = 0.95f;
                ambShape[idx] = 0.0f;
            }
            case CAVE_DUST -> {
                ambVx[idx] = (rng.nextFloat() - 0.5f) * 0.05f;
                ambVz[idx] = (rng.nextFloat() - 0.5f) * 0.05f;
                ambVy[idx] = -0.02f + rng.nextFloat() * 0.04f;
                float grey = 0.16f + rng.nextFloat() * 0.10f;
                ambR[idx] = grey * 0.95f;
                ambG[idx] = grey;
                ambB[idx] = grey * 1.08f;
                ambAlpha[idx] = 0.42f + rng.nextFloat() * 0.22f;
                ambSize[idx] = 0.06f + rng.nextFloat() * 0.04f;
                ambMaxAge[idx] = 7.0f + rng.nextFloat() * 5.0f;
                ambGlow[idx] = 0.0f;
                ambShape[idx] = 0.0f;
            }
            case DESERT_DUST -> {
                ambVx[idx] = 0.65f + rng.nextFloat() * 0.45f;
                ambVz[idx] = 0.32f + rng.nextFloat() * 0.22f;
                ambVy[idx] = -0.03f + rng.nextFloat() * 0.05f;
                ambR[idx] = 0.92f;
                ambG[idx] = 0.78f;
                ambB[idx] = 0.52f;
                ambAlpha[idx] = 0.32f + rng.nextFloat() * 0.18f;
                ambSize[idx] = 0.095f + rng.nextFloat() * 0.055f;
                ambMaxAge[idx] = 4.5f + rng.nextFloat() * 3.5f;
                ambGlow[idx] = 0.0f;
                ambShape[idx] = 0.0f;
            }
            case SHORE_MIST -> {
                ambVx[idx] = 0.18f + rng.nextFloat() * 0.12f;
                ambVz[idx] = 0.10f + rng.nextFloat() * 0.08f;
                ambVy[idx] = 0.04f + rng.nextFloat() * 0.06f;
                ambR[idx] = 0.74f;
                ambG[idx] = 0.88f;
                ambB[idx] = 0.96f;
                ambAlpha[idx] = 0.24f + rng.nextFloat() * 0.14f;
                ambSize[idx] = 0.14f + rng.nextFloat() * 0.08f;
                ambMaxAge[idx] = 4.0f + rng.nextFloat() * 3.0f;
                ambGlow[idx] = 0.0f;
                ambShape[idx] = 0.0f;
            }
        }

        // Start deterministic captures mid-lifecycle so fade-in/out shows natural brightness mix
        ambAge[idx] = deterministic ? (0.20f + rng.nextFloat() * 0.60f) * ambMaxAge[idx] : 0.0f;
    }

    private boolean hasNearbyLeaves(ChunkManager world, int bx, int by, int bz) {
        for (int dy = 1; dy <= 5; dy++) {
            int y = by + dy;
            if (y >= Chunk.HEIGHT) break;
            if (world.getBlockStateAt(bx, y, bz).isLeaves()) return true;
        }
        return world.getBlockStateAt(bx + 2, by + 2, bz).isLeaves()
            || world.getBlockStateAt(bx - 2, by + 2, bz).isLeaves()
            || world.getBlockStateAt(bx, by + 2, bz + 2).isLeaves()
            || world.getBlockStateAt(bx, by + 2, bz - 2).isLeaves();
    }

    private boolean hasNearbyWaterBelow(ChunkManager world, int bx, int by, int bz) {
        for (int dy = 1; dy <= 3; dy++) {
            int y = by - dy;
            if (y < 0) break;
            if (world.getBlockStateAt(bx, y, bz).is(Blocks.WATER)) return true;
        }
        return false;
    }

    private void removeAmbientAt(int idx) {
        int last = --ambientCount;
        if (idx == last) return;
        ambX[idx] = ambX[last];
        ambY[idx] = ambY[last];
        ambZ[idx] = ambZ[last];
        ambVx[idx] = ambVx[last];
        ambVy[idx] = ambVy[last];
        ambVz[idx] = ambVz[last];
        ambR[idx] = ambR[last];
        ambG[idx] = ambG[last];
        ambB[idx] = ambB[last];
        ambAlpha[idx] = ambAlpha[last];
        ambSize[idx] = ambSize[last];
        ambAge[idx] = ambAge[last];
        ambMaxAge[idx] = ambMaxAge[last];
        ambPhase[idx] = ambPhase[last];
        ambGlow[idx] = ambGlow[last];
        ambShape[idx] = ambShape[last];
        ambSpin[idx] = ambSpin[last];
        ambKind[idx] = ambKind[last];
    }

    public void render(Camera camera) {
        render(camera, 0.0f, null, RenderingConfig.FOG_START, RenderingConfig.FOG_END, RenderingConfig.exposure);
    }

    public void render(Camera camera, float time, Vector3f fogColor, float fogStart, float fogEnd, float exposure) {
        lastAmbientDrawCalls = 0;

        // 1. Existing splash debris particles
        if (!particles.isEmpty() && shader != null && vao != 0) {
            shader.bind();
            shader.setUniform("uProjection", camera.getProjectionMatrix());
            shader.setUniform("uView", camera.getViewMatrix());
            glBindVertexArray(vao);
            for (Particle p : particles) {
                float alpha = Math.min(1.0f, p.lifetime / (p.maxLifetime * 0.4f));
                tmpSplashColor.set(p.color.x, p.color.y, p.color.z, alpha);
                shader.setUniform("uParticlePos", p.pos);
                shader.setUniform("uParticleScale", p.scale);
                shader.setUniform("uParticleColor", tmpSplashColor);
                glDrawArrays(GL_TRIANGLES, 0, 36);
            }
            glBindVertexArray(0);
            shader.unbind();
        }

        // 2. M8 single-draw-call instanced ambient environmental particles
        if (!RenderingConfig.m8AmbientParticlesEnabled || getDensityCap(RenderingConfig.m8ParticleDensity) <= 0
                || ambientCount <= 0 || ambientShader == null || ambientVao == 0 || ambientInstanceBuffer == null) {
            return;
        }

        ambientInstanceBuffer.clear();
        for (int i = 0; i < ambientCount; i++) {
            float lifeFrac = Math.clamp(ambAge[i] / Math.max(ambMaxAge[i], 0.001f), 0.0f, 1.0f);
            float fadeIn = Math.min(1.0f, lifeFrac / 0.16f);
            float fadeOut = Math.min(1.0f, (1.0f - lifeFrac) / 0.20f);
            float lifeAlpha = fadeIn * fadeOut;

            float alpha = ambAlpha[i] * lifeAlpha;
            float glow = ambGlow[i];
            if (ambKind[i] == AmbientKind.FIREFLY) {
                float pulse = 0.45f + 0.55f * (float) Math.sin(time * 2.1f + ambPhase[i]);
                alpha *= pulse;
                glow *= (0.45f + 0.55f * pulse);
            }

            ambientInstanceBuffer.put(ambX[i]).put(ambY[i]).put(ambZ[i]).put(ambSize[i]);
            ambientInstanceBuffer.put(ambR[i]).put(ambG[i]).put(ambB[i]).put(alpha);
            ambientInstanceBuffer.put(glow).put(ambShape[i]).put(ambSpin[i]);
        }
        ambientInstanceBuffer.flip();

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDepthMask(false);
        glDisable(GL_CULL_FACE);

        ambientShader.bind();
        ambientShader.setUniform("uProjection", camera.getProjectionMatrix());
        ambientShader.setUniform("uView", camera.getViewMatrix());
        ambientShader.setUniform("uTime", time);
        if (fogColor != null) {
            ambientShader.setUniform("uFogColor", fogColor);
        } else {
            ambientShader.setUniform("uFogColor", RenderingConfig.M2_DAY_HORIZON_COLOR);
        }
        ambientShader.setUniform("uFogStart", fogStart);
        ambientShader.setUniform("uFogEnd", fogEnd);
        ambientShader.setUniform("uExposure", exposure);

        glBindVertexArray(ambientVao);
        glBindBuffer(GL_ARRAY_BUFFER, ambientInstanceVbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, ambientInstanceBuffer);
        glDrawArraysInstanced(GL_TRIANGLES, 0, 6, ambientCount);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
        ambientShader.unbind();

        glDepthMask(true);
        glDisable(GL_BLEND);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        lastAmbientDrawCalls = 1;
    }

    public int getAmbientCount() {
        return ambientCount;
    }

    public int getSplashCount() {
        return particles.size();
    }

    public float getLastSunDirY() {
        return lastSunDirY;
    }

    public long getLastAmbientUpdateNanos() {
        return lastAmbientUpdateNanos;
    }

    public int getLastAmbientDrawCalls() {
        return lastAmbientDrawCalls;
    }

    public AmbientKind getAmbientKindAt(int index) {
        return ambKind[index];
    }

    public float getAmbientX(int index) { return ambX[index]; }
    public float getAmbientY(int index) { return ambY[index]; }
    public float getAmbientZ(int index) { return ambZ[index]; }

    public static int getAmbientCpuBytes() {
        // 17 float arrays + 1 object ref array (8B on compressed OOPs ~4B) + native FloatBuffer
        return MAX_AMBIENT_PARTICLES * (17 * Float.BYTES + 4 + INSTANCE_FLOATS * Float.BYTES);
    }

    public void clear() {
        particles.clear();
        ambientCount = 0;
        spawnAccum = 0.0f;
    }

    private Vector4f parseHexColor(String hex) {
        try {
            if (hex.startsWith("#")) hex = hex.substring(1);
            int r = Integer.parseInt(hex.substring(0, 2), 16);
            int g = Integer.parseInt(hex.substring(2, 4), 16);
            int b = Integer.parseInt(hex.substring(4, 6), 16);
            return new Vector4f(r / 255.0f, g / 255.0f, b / 255.0f, 1.0f);
        } catch (Exception e) {
            return new Vector4f(0.5f, 0.5f, 0.5f, 1.0f);
        }
    }

    public void cleanup() {
        if (shader != null) { shader.cleanup(); shader = null; }
        if (vbo != 0) { glDeleteBuffers(vbo); vbo = 0; }
        if (vao != 0) { glDeleteVertexArrays(vao); vao = 0; }

        if (ambientShader != null) { ambientShader.cleanup(); ambientShader = null; }
        if (ambientInstanceVbo != 0) { glDeleteBuffers(ambientInstanceVbo); ambientInstanceVbo = 0; }
        if (ambientQuadVbo != 0) { glDeleteBuffers(ambientQuadVbo); ambientQuadVbo = 0; }
        if (ambientVao != 0) { glDeleteVertexArrays(ambientVao); ambientVao = 0; }
        if (ambientInstanceBuffer != null) {
            MemoryUtil.memFree(ambientInstanceBuffer);
            ambientInstanceBuffer = null;
        }
        clear();
    }
}

package com.mcjournal.client;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.SkyVisibilityCalculator;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.environment.MutableEnvironment;
import com.mcjournal.world.environment.PrecipitationKind;
import com.mcjournal.world.environment.WeatherConfig;

import java.util.Arrays;

/**
 * Pure CPU-side precipitation particle simulation for E5.3a (zero OpenGL, zero per-frame allocations).
 *
 * <p><strong>Design invariants:</strong></p>
 * <ul>
 *   <li><strong>Authoritative weather:</strong> Contains zero hardcoded biome exclusions. Follows
 *       {@link MutableEnvironment} ({@code precipitationIntensity}, {@code precipitationKind},
 *       {@code temperature}, {@code snowLine}, {@code outdoorWindStrength}) and {@link WeatherConfig}
 *       directly. Uses {@code precipitationKind} (not {@code effectivePrecipitationKind}) so rain
 *       outside a doorway remains visible while sheltered columns stay dry.</li>
 *   <li><strong>Elevation-aware snowline:</strong> Reuses {@link BiomeSampler#computeEffectiveTemperature}
 *       and {@link WeatherConfig} thresholds directly so rain, sleet, and snow coexist across
 *       elevations in a single scene without duplicating the snowline formula.</li>
 *   <li><strong>Three-state column occlusion cache:</strong> Fixed {@code 53x53 = 2,809}-slot
 *       Euclidean-modulo ring cache storing {@code topSolidY}, {@code topLeafY}, {@code topWaterY},
 *       and selective {@code canopyVisibility}. Distinguishes {@code EXPOSED}, {@code BLOCKED}
 *       (under solid roofs/caves OR beneath water surfaces since water skips depth writes), and
 *       {@code PARTIAL_CANOPY} (reuses {@link SkyVisibilityCalculator#samplePointSkyVisibility}
 *       ONLY at cache-slot fill time, never per particle per frame). Strictly loaded chunks only
 *       (zero terrain generation).</li>
 *   <li><strong>Separated runtime &amp; capture state:</strong> Deterministic capture mode
 *       ({@code fixedAnimationTime >= 0}) writes exclusively into capture-only arrays via a pure
 *       closed-form hash + ballistic wrap without reading, mutating, or resetting runtime state.</li>
 * </ul>
 */
public final class PrecipitationSystem {

    /** Hard array ceiling allowing E5.3b visual/perf comparisons up to 2,400 rain streaks. */
    public static final int MAX_PARTICLES = 2400;

    /** Fixed wind direction matched verbatim to {@code chunk_vertex.glsl} foliage sway. */
    public static final double BASE_WIND_X = 0.860;
    public static final double BASE_WIND_Z = 0.510;
    private static final double WIND_LEN = Math.hypot(BASE_WIND_X, BASE_WIND_Z);
    public static final double WIND_DIR_X = BASE_WIND_X / WIND_LEN;
    public static final double WIND_DIR_Z = BASE_WIND_Z / WIND_LEN;

    /** Cylindrical camera-relative spawning dimensions (blocks). */
    public static final float RAIN_RADIUS = 24.0f;
    public static final float RAIN_HEIGHT_BELOW = 10.0f;
    public static final float RAIN_HEIGHT_ABOVE = 18.0f;
    public static final float SNOW_RADIUS = 26.0f;
    public static final float SNOW_HEIGHT_BELOW = 8.0f;
    public static final float SNOW_HEIGHT_ABOVE = 16.0f;

    /** Exponential smoothing rate (1/s) for precipitation intensity fade-in/out. */
    public static final double INTENSITY_FADE_RATE = 1.50;

    /** Maximum column-cache refreshes per frame during rolling maintenance. */
    public static final int MAX_CACHE_REFRESH_PER_FRAME = 64;

    /** Power-of-two ring cache dimension (covers any arbitrary radius-31 window with zero collisions, bitwise & 63 indexing). */
    public static final int CACHE_DIM = 64;
    private static final int CACHE_MASK = CACHE_DIM - 1;
    public static final int CACHE_SLOTS = CACHE_DIM * CACHE_DIM; // 4,096

    /** Per-frame chunk-header lookup table (covers up to 7x7 chunks around camera; cleared after update). */
    private static final int FRAME_CHUNK_DIM = 8;
    private static final int FRAME_CHUNK_SLOTS = FRAME_CHUNK_DIM * FRAME_CHUNK_DIM;

    /** Maximum integer Y levels supported by the precomputed snowline phase LUT. */
    private static final int MAX_BAND_HEIGHT = 48;

    /** Phase indices matching shader contract. */
    public static final byte KIND_RAIN = 0;
    public static final byte KIND_SLEET = 1;
    public static final byte KIND_SNOW = 2;

    public enum OcclusionState {
        EXPOSED,
        BLOCKED,
        PARTIAL_CANOPY
    }

    // ---------------------------------------------------------
    // Fixed-size runtime SoA arrays (never mutated in capture mode)
    // ---------------------------------------------------------
    private final float[] rtX = new float[MAX_PARTICLES];
    private final float[] rtY = new float[MAX_PARTICLES];
    private final float[] rtZ = new float[MAX_PARTICLES];
    private final float[] rtVx = new float[MAX_PARTICLES];
    private final float[] rtVy = new float[MAX_PARTICLES];
    private final float[] rtVz = new float[MAX_PARTICLES];
    private final float[] rtWidth = new float[MAX_PARTICLES];
    private final float[] rtLength = new float[MAX_PARTICLES];
    private final float[] rtAlpha = new float[MAX_PARTICLES];
    private final float[] rtPhase = new float[MAX_PARTICLES];
    private final byte[] rtKind = new byte[MAX_PARTICLES];
    private final byte[] rtVisible = new byte[MAX_PARTICLES];
    private final float[] rtBaseHx = new float[MAX_PARTICLES]; // Stable world-offset horizontal seed
    private final float[] rtBaseHz = new float[MAX_PARTICLES];
    private final float[] rtBaseHy = new float[MAX_PARTICLES];
    private final float[] rtSpeedRand = new float[MAX_PARTICLES];
    private int rtCount = 0;
    private boolean rtInitialized = false;
    private double rtTime = 0.0;
    private float rtSmoothedIntensity = 0.0f;

    // ---------------------------------------------------------
    // Separate capture-only SoA arrays (pure closed-form output)
    // ---------------------------------------------------------
    private final float[] capX = new float[MAX_PARTICLES];
    private final float[] capY = new float[MAX_PARTICLES];
    private final float[] capZ = new float[MAX_PARTICLES];
    private final float[] capVx = new float[MAX_PARTICLES];
    private final float[] capVy = new float[MAX_PARTICLES];
    private final float[] capVz = new float[MAX_PARTICLES];
    private final float[] capWidth = new float[MAX_PARTICLES];
    private final float[] capLength = new float[MAX_PARTICLES];
    private final float[] capAlpha = new float[MAX_PARTICLES];
    private final float[] capPhase = new float[MAX_PARTICLES];
    private final byte[] capKind = new byte[MAX_PARTICLES];
    private final byte[] capVisible = new byte[MAX_PARTICLES];
    private int capCount = 0;
    private boolean captureModeActive = false;

    // ---------------------------------------------------------
    // 53x53 Euclidean-modulo three-state column occlusion cache
    // Automatically validates chunk load/unload, reload identity, and dataVersion mutations.
    // ---------------------------------------------------------
    private final int[] colKeyX = new int[CACHE_SLOTS];
    private final int[] colKeyZ = new int[CACHE_SLOTS];
    private final short[] colTopSolidY = new short[CACHE_SLOTS];
    private final short[] colTopLeafY = new short[CACHE_SLOTS];
    private final short[] colTopWaterY = new short[CACHE_SLOTS];
    private final float[] colCanopyVis = new float[CACHE_SLOTS];
    private final long[] colDataVersion = new long[CACHE_SLOTS];
    private final int[] colChunkHash = new int[CACHE_SLOTS];
    private final boolean[] colWasLoaded = new boolean[CACHE_SLOTS];
    private final boolean[] colValid = new boolean[CACHE_SLOTS];
    private ChunkManager lastChunkManager = null;

    // Transient per-frame chunk snapshot (zero retained Chunk references across frames)
    private final Chunk[] frameChunks = new Chunk[FRAME_CHUNK_SLOTS];
    private final long[] frameVersions = new long[FRAME_CHUNK_SLOTS];
    private final int[] frameChunkHashes = new int[FRAME_CHUNK_SLOTS];
    private final int[] frameChunkX = new int[FRAME_CHUNK_SLOTS];
    private final int[] frameChunkZ = new int[FRAME_CHUNK_SLOTS];

    // Precomputed integer-Y snowline phase LUT (eliminates per-particle ClimateParameters allocs)
    private final byte[] bandKind = new byte[MAX_BAND_HEIGHT];
    private int bandBaseY = 0;
    private int bandSpanY = 0;
    private boolean bandUniform = true;
    private byte bandUniformKind = KIND_RAIN;

    // Reusable scratch metrics
    private int activeVisibleCount = 0;
    private int activeRainCount = 0;
    private int activeSleetCount = 0;
    private int activeSnowCount = 0;
    private int lastEvaluatedCount = 0;
    private long lastUpdateNanos = 0L;

    public PrecipitationSystem() {
        Arrays.fill(colValid, false);
    }

    /** Clears both particle state and column occlusion cache (e.g., on world unload). */
    public void reset() {
        rtCount = 0;
        rtInitialized = false;
        rtTime = 0.0;
        rtSmoothedIntensity = 0.0f;
        capCount = 0;
        captureModeActive = false;
        activeVisibleCount = activeRainCount = activeSleetCount = activeSnowCount = lastEvaluatedCount = 0;
        lastChunkManager = null;
        clearOcclusionCache();
    }

    public void clearOcclusionCache() {
        Arrays.fill(colValid, false);
        Arrays.fill(colWasLoaded, false);
        Arrays.fill(colDataVersion, -1L);
        Arrays.fill(colChunkHash, 0);
    }

    /** Invalidates a single block column after a block edit (O(1)). */
    public void invalidateColumn(int bx, int bz) {
        int slot = cacheSlot(bx, bz);
        if (colValid[slot] && colKeyX[slot] == bx && colKeyZ[slot] == bz) {
            colValid[slot] = false;
        }
    }

    /** Invalidates all cached columns belonging to chunk {@code (cx, cz)}. */
    public void invalidateChunk(int cx, int cz) {
        int minX = cx * Chunk.SIZE;
        int maxX = minX + Chunk.SIZE - 1;
        int minZ = cz * Chunk.SIZE;
        int maxZ = minZ + Chunk.SIZE - 1;
        for (int z = minZ; z <= maxZ; z++) {
            int row = (z & CACHE_MASK) * CACHE_DIM;
            for (int x = minX; x <= maxX; x++) {
                int slot = row + (x & CACHE_MASK);
                if (colValid[slot] && colKeyX[slot] == x && colKeyZ[slot] == z) {
                    colValid[slot] = false;
                }
            }
        }
    }

    /**
     * Advances runtime precipitation or evaluates deterministic capture precipitation.
     * Pure CPU (headless-safe), zero heap allocations.
     */
    public void update(double deltaTime,
                       long worldSeed,
                       float fixedAnimationTime,
                       double camX, double camY, double camZ,
                       ChunkManager chunkManager,
                       MutableEnvironment env,
                       WeatherConfig weatherConfig,
                       double effectiveWindStrength,
                       boolean precipitationEnabled,
                       boolean isUnderwater,
                       boolean snapImmediate) {
        long t0 = System.nanoTime();
        boolean deterministic = fixedAnimationTime >= 0.0f;
        captureModeActive = deterministic;

        if (chunkManager != lastChunkManager) {
            clearOcclusionCache();
            lastChunkManager = chunkManager;
        }

        // Disabled, underwater, or no environment sample -> zero active particles
        if (!precipitationEnabled || isUnderwater || env == null || env.precipitationKind == PrecipitationKind.NONE) {
            if (deterministic) {
                capCount = 0;
            } else {
                rtSmoothedIntensity = snapImmediate ? 0.0f : (float) lerp(rtSmoothedIntensity, 0.0, smoothAlpha(INTENSITY_FADE_RATE, clampDt(deltaTime)));
                if (rtSmoothedIntensity < 0.005f) {
                    rtSmoothedIntensity = 0.0f;
                    rtCount = 0;
                }
            }
            activeVisibleCount = activeRainCount = activeSleetCount = activeSnowCount = lastEvaluatedCount = 0;
            lastUpdateNanos = System.nanoTime() - t0;
            return;
        }

        WeatherConfig cfg = (weatherConfig != null) ? weatherConfig : WeatherConfig.DEFAULT;
        double targetIntensity = clamp01(env.precipitationIntensity);
        double wind = Math.max(0.0, Double.isFinite(effectiveWindStrength) ? effectiveWindStrength : 1.0);

        // Compute volume Y bounds for fast uniform-phase check
        double rad = (env.precipitationKind == PrecipitationKind.SNOW) ? SNOW_RADIUS : RAIN_RADIUS;
        double hBelow = (env.precipitationKind == PrecipitationKind.SNOW) ? SNOW_HEIGHT_BELOW : RAIN_HEIGHT_BELOW;
        double hAbove = (env.precipitationKind == PrecipitationKind.SNOW) ? SNOW_HEIGHT_ABOVE : RAIN_HEIGHT_ABOVE;

        // Precompute integer-Y phase LUT and snapshot active chunks once per frame (zero per-particle allocations/CHM lookups)
        precomputePhaseBand(camY - hBelow, camY + hAbove, env.temperature, env.moisture, env.continentalness, env.snowLine, cfg);
        boolean hasChunkSnapshot = false;
        if (chunkManager != null) {
            snapshotFrameChunks(chunkManager, camX, camZ, rad);
            hasChunkSnapshot = true;
        }

        try {
            if (deterministic) {
                evaluateDeterministic(worldSeed, fixedAnimationTime, camX, camY, camZ, chunkManager,
                        env, targetIntensity, wind, rad, hBelow, hAbove);
            } else {
                double dt = clampDt(deltaTime);
                if (!rtInitialized || snapImmediate) {
                    rtSmoothedIntensity = (float) targetIntensity;
                    initRuntimeSeeds(worldSeed);
                    rtInitialized = true;
                } else {
                    rtSmoothedIntensity = (float) lerp(rtSmoothedIntensity, targetIntensity, smoothAlpha(INTENSITY_FADE_RATE, dt));
                }
                stepRuntime(dt, camX, camY, camZ, chunkManager, env, rtSmoothedIntensity, wind, rad, hBelow, hAbove);
            }
        } finally {
            if (hasChunkSnapshot) {
                clearFrameChunkSnapshot();
            }
        }

        lastUpdateNanos = System.nanoTime() - t0;
    }

    private void initRuntimeSeeds(long worldSeed) {
        for (int i = 0; i < MAX_PARTICLES; i++) {
            long h1 = mix64(worldSeed ^ (i * 0x9E3779B97F4A7C15L));
            long h2 = mix64(h1 ^ 0xBF58476D1CE4E5B9L);
            long h3 = mix64(h2 ^ 0x94D049BB133111EBL);
            rtBaseHx[i] = unitFloat(h1);
            rtBaseHz[i] = unitFloat(h2);
            rtBaseHy[i] = unitFloat(h3);
            rtSpeedRand[i] = 0.85f + 0.30f * unitFloat(mix64(h3 ^ 0xD6E8FEB86659FD93L));
            rtPhase[i] = unitFloat(mix64(h1 ^ 0xA0761D6478BD642FL)) * (float) (Math.PI * 2.0);
        }
    }

    private void stepRuntime(double dt, double camX, double camY, double camZ,
                             ChunkManager cm, MutableEnvironment env,
                             double intensity, double wind, double rad, double hBelow, double hAbove) {
        int desired = resolveDesiredCount(env.precipitationKind, intensity);
        rtCount = desired;
        rtTime += dt;

        double ySpan = hBelow + hAbove;
        double spanXZ = rad * 2.0;
        double invSpanXZ = 1.0 / spanXZ;
        double dHx = (WIND_DIR_X * dt) / spanXZ;
        double dHz = (WIND_DIR_Z * dt) / spanXZ;
        double invYSpan = dt / ySpan;
        double baseY0 = camY - hBelow;
        double minX = camX - rad;
        double minZ = camZ - rad;
        double snowSwayScale = (rtTime != 0.0) ? 1.0 : 0.0;

        int vis = 0, nRain = 0, nSleet = 0, nSnow = 0;
        for (int i = 0; i < desired; i++) {
            float hy = rtBaseHy[i];
            byte kind = bandUniform ? bandUniformKind : lookupBandKind(baseY0 + hy * ySpan);

            float speedRand = rtSpeedRand[i];
            float tRand = (speedRand - 0.85f) * (1.0f / 0.30f);
            float fallSpeed, windSpeed, width, length, baseAlpha;
            if (kind == KIND_SNOW) {
                fallSpeed = 1.5f + 1.1f * tRand;
                windSpeed = (float) ((0.75 + 0.55 * intensity) * wind);
                width = 0.068f + 0.055f * tRand;
                length = 0.0f;
                baseAlpha = (float) (0.62 + 0.22 * intensity);
            } else if (kind == KIND_SLEET) {
                fallSpeed = 10.5f + 3.2f * tRand;
                windSpeed = (float) ((1.7 + 1.2 * intensity) * wind);
                width = 0.038f + 0.012f * tRand;
                length = 0.20f + 0.12f * (float) intensity;
                baseAlpha = (float) (0.45 + 0.20 * intensity);
            } else {
                fallSpeed = 17.5f + 5.0f * tRand;
                windSpeed = (float) ((2.0 + 1.8 * intensity) * wind);
                width = 0.022f + 0.010f * tRand;
                length = 0.65f + 0.55f * (float) (0.4 + 0.6 * intensity);
                baseAlpha = (float) (0.30 + 0.22 * intensity);
            }

            // Advance normalized toroidal coords (fast branch wrap — zero fmod!)
            float hx = rtBaseHx[i] + (float) (dHx * windSpeed);
            if (hx >= 1.0f) hx -= 1.0f; else if (hx < 0.0f) hx += 1.0f;
            float hz = rtBaseHz[i] + (float) (dHz * windSpeed);
            if (hz >= 1.0f) hz -= 1.0f; else if (hz < 0.0f) hz += 1.0f;
            hy -= (float) (fallSpeed * invYSpan);
            if (hy < 0.0f) hy += 1.0f; else if (hy >= 1.0f) hy -= 1.0f;
            rtBaseHx[i] = hx;
            rtBaseHz[i] = hz;
            rtBaseHy[i] = hy;

            double worldX = hx * spanXZ;
            double worldZ = hz * spanXZ;
            if (kind == KIND_SNOW && snowSwayScale > 0.0) {
                worldX += Math.sin(rtTime * 1.3 + rtPhase[i]) * 0.45;
                worldZ += Math.cos(rtTime * 1.1 + rtPhase[i] * 1.3) * 0.35;
            }
            double px = minX + (worldX - minX) - Math.floor((worldX - minX) * invSpanXZ) * spanXZ;
            double pz = minZ + (worldZ - minZ) - Math.floor((worldZ - minZ) * invSpanXZ) * spanXZ;
            double py = baseY0 + hy * ySpan;

            float occAlpha = sampleOcclusionFactor(cm, px, py, pz, rtPhase[i]);
            rtX[i] = (float) px;
            rtY[i] = (float) py;
            rtZ[i] = (float) pz;
            rtVx[i] = (float) (WIND_DIR_X * windSpeed);
            rtVy[i] = -fallSpeed;
            rtVz[i] = (float) (WIND_DIR_Z * windSpeed);
            rtWidth[i] = width;
            rtLength[i] = length;
            rtAlpha[i] = baseAlpha * occAlpha;
            rtKind[i] = kind;
            if (occAlpha > 0.005f) {
                rtVisible[i] = 1;
                vis++;
                if (kind == KIND_SNOW) nSnow++;
                else if (kind == KIND_SLEET) nSleet++;
                else nRain++;
            } else {
                rtVisible[i] = 0;
            }
        }
        lastEvaluatedCount = desired;
        activeVisibleCount = vis;
        activeRainCount = nRain;
        activeSleetCount = nSleet;
        activeSnowCount = nSnow;
    }

    private void evaluateDeterministic(long worldSeed, float fixedAnimTime,
                                       double camX, double camY, double camZ,
                                       ChunkManager cm, MutableEnvironment env,
                                       double intensity, double wind, double rad, double hBelow, double hAbove) {
        int desired = resolveDesiredCount(env.precipitationKind, intensity);
        capCount = desired;

        double ySpan = hBelow + hAbove;
        double spanXZ = rad * 2.0;

        int vis = 0, nRain = 0, nSleet = 0, nSnow = 0;
        for (int i = 0; i < desired; i++) {
            long h1 = mix64(worldSeed ^ (i * 0x9E3779B97F4A7C15L));
            long h2 = mix64(h1 ^ 0xBF58476D1CE4E5B9L);
            long h3 = mix64(h2 ^ 0x94D049BB133111EBL);
            float baseHx = unitFloat(h1);
            float baseHz = unitFloat(h2);
            float baseHy = unitFloat(h3);
            float speedRand = 0.85f + 0.30f * unitFloat(mix64(h3 ^ 0xD6E8FEB86659FD93L));
            float phase = unitFloat(mix64(h1 ^ 0xA0761D6478BD642FL)) * (float) (Math.PI * 2.0);

            double py0 = camY - hBelow + baseHy * ySpan;
            byte kind = lookupBandKind(py0);

            float fallSpeed, windSpeed, width, length, baseAlpha;
            if (kind == KIND_SNOW) {
                fallSpeed = (1.5f + 1.1f * (speedRand - 0.85f) / 0.30f);
                windSpeed = (float) ((0.75 + 0.55 * intensity) * wind);
                width = 0.068f + 0.055f * (speedRand - 0.85f) / 0.30f;
                length = 0.0f;
                baseAlpha = (float) (0.62 + 0.22 * intensity);
            } else if (kind == KIND_SLEET) {
                fallSpeed = (10.5f + 3.2f * (speedRand - 0.85f) / 0.30f);
                windSpeed = (float) ((1.7 + 1.2 * intensity) * wind);
                width = 0.038f + 0.012f * (speedRand - 0.85f) / 0.30f;
                length = 0.20f + 0.12f * (float) intensity;
                baseAlpha = (float) (0.45 + 0.20 * intensity);
            } else {
                fallSpeed = (17.5f + 5.0f * (speedRand - 0.85f) / 0.30f);
                windSpeed = (float) ((2.0 + 1.8 * intensity) * wind);
                width = 0.022f + 0.010f * (speedRand - 0.85f) / 0.30f;
                length = 0.65f + 0.55f * (float) (0.4 + 0.6 * intensity);
                baseAlpha = (float) (0.30 + 0.22 * intensity);
            }

            double t = fixedAnimTime;
            double swayX = (kind == KIND_SNOW) ? Math.sin(t * 1.3 + phase) * 0.45 : 0.0;
            double swayZ = (kind == KIND_SNOW) ? Math.cos(t * 1.1 + phase * 1.3) * 0.35 : 0.0;
            double px = wrapAround(baseHx * spanXZ + WIND_DIR_X * windSpeed * t + swayX, camX, rad);
            double pz = wrapAround(baseHz * spanXZ + WIND_DIR_Z * windSpeed * t + swayZ, camZ, rad);
            double py = camY - hBelow + modPos(baseHy * ySpan - fallSpeed * t, ySpan);

            // Capture mode reuses column cache cleanly (never touches runtime particle arrays)
            float occAlpha = sampleOcclusionFactor(cm, px, py, pz, phase);
            capX[i] = (float) px;
            capY[i] = (float) py;
            capZ[i] = (float) pz;
            capVx[i] = (float) (WIND_DIR_X * windSpeed);
            capVy[i] = -fallSpeed;
            capVz[i] = (float) (WIND_DIR_Z * windSpeed);
            capWidth[i] = width;
            capLength[i] = length;
            capAlpha[i] = baseAlpha * occAlpha;
            capPhase[i] = phase;
            capKind[i] = kind;
            if (occAlpha > 0.005f) {
                capVisible[i] = 1;
                vis++;
                if (kind == KIND_SNOW) nSnow++;
                else if (kind == KIND_SLEET) nSleet++;
                else nRain++;
            } else {
                capVisible[i] = 0;
            }
        }
        lastEvaluatedCount = desired;
        activeVisibleCount = vis;
        activeRainCount = nRain;
        activeSleetCount = nSleet;
        activeSnowCount = nSnow;
    }

    /**
     * Exact reuse of E5.1's {@link BiomeSampler#computeEffectiveTemperature} and {@link WeatherConfig}
     * snowline blend logic (zero duplicate snowline formula).
     */
    public static double evaluateSnowWeight(double y, double rawTemp, double moisture, double cont,
                                            double snowLine, WeatherConfig cfg) {
        int iy = Math.clamp((int) Math.floor(y), 0, Chunk.HEIGHT - 1);
        double effTemp = BiomeSampler.computeEffectiveTemperature(new ClimateParameters(rawTemp, moisture, cont), iy);
        double tempSnow = 1.0 - smoothstep(cfg.freezeTempLow(), cfg.freezeTempHigh(), effTemp);
        double elevSnow = Double.isFinite(snowLine)
            ? smoothstep(snowLine - cfg.snowLineBlendBelow(), snowLine - cfg.snowLineSolidBelow(), y)
            : 0.0;
        return Math.max(tempSnow, elevSnow);
    }

    /** Matches {@code EnvironmentSampler.classifyPrecipitation} thresholds verbatim. */
    public static byte phaseFromSnowWeight(double snowWeight) {
        if (snowWeight >= 0.70) return KIND_SNOW;
        if (snowWeight >= 0.25) return KIND_SLEET;
        return KIND_RAIN;
    }

    public static int resolveDesiredCount(PrecipitationKind kind, double intensity) {
        double i = clamp01(intensity);
        if (kind == PrecipitationKind.NONE || i < 0.05) return 0;
        int cap = switch (kind) {
            case SNOW -> Math.clamp(RenderingConfig.e5SnowMaxParticles, 0, MAX_PARTICLES);
            case SLEET -> Math.clamp(RenderingConfig.e5SleetMaxParticles, 0, MAX_PARTICLES);
            case RAIN -> Math.clamp(RenderingConfig.e5RainMaxParticles, 0, MAX_PARTICLES);
            case NONE -> 0;
        };
        return Math.min(cap, Math.max(0, (int) Math.round(cap * i)));
    }

    /**
     * Three-state occlusion query at {@code (wx, wy, wz)}.
     * Returns {@code 1.0} for {@code EXPOSED}, {@code 0.0} for {@code BLOCKED} (under solid ceiling
     * or beneath water surface), and attenuated gap visibility for {@code PARTIAL_CANOPY}.
     */
    public OcclusionState classifyOcclusion(ChunkManager cm, double wx, double wy, double wz) {
        if (cm == null) return OcclusionState.EXPOSED;
        int bx = (int) Math.floor(wx);
        int bz = (int) Math.floor(wz);
        int slot = ensureColumn(cm, bx, bz);
        int topSolid = colTopSolidY[slot];
        int topWater = colTopWaterY[slot];
        int topLeaf = colTopLeafY[slot];
        if (wy <= Math.max(topSolid, topWater)) return OcclusionState.BLOCKED;
        if (wy <= topLeaf) return OcclusionState.PARTIAL_CANOPY;
        return OcclusionState.EXPOSED;
    }

    private float sampleOcclusionFactor(ChunkManager cm, double wx, double wy, double wz, float phaseSeed) {
        if (cm == null) return 1.0f;
        int bx = (int) Math.floor(wx);
        int bz = (int) Math.floor(wz);
        int slot = ensureColumn(cm, bx, bz);
        int topSolid = colTopSolidY[slot];
        int topWater = colTopWaterY[slot];
        if (wy <= Math.max(topSolid, topWater)) {
            return 0.0f;
        }
        int topLeaf = colTopLeafY[slot];
        if (wy <= topLeaf) {
            float cVis = colCanopyVis[slot];
            if (cVis <= 0.35f) return 0.0f;
            float gapProb = (cVis - 0.35f) / 0.65f;
            // Deterministic per-particle gap filter so partial canopies show light dappled drops
            float gate = (phaseSeed * 0.15915494f) % 1.0f;
            return (gate <= gapProb) ? gapProb : 0.0f;
        }
        return 1.0f;
    }

    private void precomputePhaseBand(double yMin, double yMax, double rawTemp, double moist, double cont,
                                     double snowLine, WeatherConfig cfg) {
        int lo = Math.clamp((int) Math.floor(yMin), 0, Chunk.HEIGHT - 1);
        int hi = Math.clamp((int) Math.ceil(yMax), lo, Chunk.HEIGHT - 1);
        double swLo = evaluateSnowWeight(lo, rawTemp, moist, cont, snowLine, cfg);
        double swHi = evaluateSnowWeight(hi, rawTemp, moist, cont, snowLine, cfg);
        byte kLo = phaseFromSnowWeight(swLo);
        byte kHi = phaseFromSnowWeight(swHi);
        if (kLo == kHi) {
            bandUniform = true;
            bandUniformKind = kLo;
            bandBaseY = lo;
            bandSpanY = 1;
            return;
        }
        bandUniform = false;
        bandBaseY = lo;
        bandSpanY = Math.min(MAX_BAND_HEIGHT, hi - lo + 1);
        for (int i = 0; i < bandSpanY; i++) {
            bandKind[i] = phaseFromSnowWeight(evaluateSnowWeight(lo + i, rawTemp, moist, cont, snowLine, cfg));
        }
    }

    private byte lookupBandKind(double py) {
        if (bandUniform) return bandUniformKind;
        int idx = (int) Math.floor(py) - bandBaseY;
        if (idx < 0) idx = 0;
        else if (idx >= bandSpanY) idx = bandSpanY - 1;
        return bandKind[idx];
    }

    private void snapshotFrameChunks(ChunkManager cm, double camX, double camZ, double rad) {
        int minCx = Math.floorDiv((int) Math.floor(camX - rad - 1.0), Chunk.SIZE);
        int maxCx = Math.floorDiv((int) Math.floor(camX + rad + 1.0), Chunk.SIZE);
        int minCz = Math.floorDiv((int) Math.floor(camZ - rad - 1.0), Chunk.SIZE);
        int maxCz = Math.floorDiv((int) Math.floor(camZ + rad + 1.0), Chunk.SIZE);
        for (int cz = minCz; cz <= maxCz; cz++) {
            int rz = (cz & (FRAME_CHUNK_DIM - 1)) * FRAME_CHUNK_DIM;
            for (int cx = minCx; cx <= maxCx; cx++) {
                int s = rz + (cx & (FRAME_CHUNK_DIM - 1));
                Chunk ch = cm.getChunk(cx, cz);
                frameChunks[s] = ch;
                frameChunkX[s] = cx;
                frameChunkZ[s] = cz;
                if (ch != null) {
                    frameVersions[s] = ch.getDataVersion();
                    frameChunkHashes[s] = System.identityHashCode(ch);
                } else {
                    frameVersions[s] = -1L;
                    frameChunkHashes[s] = 0;
                }
            }
        }
    }

    private void clearFrameChunkSnapshot() {
        Arrays.fill(frameChunks, null);
    }

    private int ensureColumn(ChunkManager cm, int bx, int bz) {
        int slot = cacheSlot(bx, bz);
        int cx = bx >> 4;
        int cz = bz >> 4;
        int fs = ((cz & (FRAME_CHUNK_DIM - 1)) * FRAME_CHUNK_DIM) + (cx & (FRAME_CHUNK_DIM - 1));

        Chunk chunk;
        long ver;
        int hash;
        if (frameChunkX[fs] == cx && frameChunkZ[fs] == cz && (frameVersions[fs] == -1L || frameChunks[fs] != null)) {
            chunk = frameChunks[fs];
            ver = frameVersions[fs];
            hash = frameChunkHashes[fs];
        } else {
            chunk = cm.getChunk(cx, cz);
            ver = (chunk != null) ? chunk.getDataVersion() : -1L;
            hash = (chunk != null) ? System.identityHashCode(chunk) : 0;
        }
        boolean loaded = (chunk != null);

        if (colValid[slot] && colKeyX[slot] == bx && colKeyZ[slot] == bz
                && colWasLoaded[slot] == loaded
                && (!loaded || (colDataVersion[slot] == ver && colChunkHash[slot] == hash))) {
            return slot;
        }

        if (!loaded) {
            // Unloaded chunk: strictly suppress precipitation (no terrain generation, no void rain)
            colTopSolidY[slot] = Short.MAX_VALUE;
            colTopLeafY[slot] = Short.MAX_VALUE;
            colTopWaterY[slot] = Short.MAX_VALUE;
            colCanopyVis[slot] = 0.0f;
            colWasLoaded[slot] = false;
            colDataVersion[slot] = -1L;
            colChunkHash[slot] = 0;
        } else {
            int lx = bx & 15;
            int lz = bz & 15;
            int topSolid = -1;
            int topLeaf = -1;
            int topWater = -1;
            for (int y = Chunk.HEIGHT - 1; y >= 0; y--) {
                int sid = chunk.getStateId(lx, y, lz);
                if (sid == 0) continue;
                BlockState st = BlockStateRegistry.getStateById(sid);
                if (st == null) continue;
                // Match SkyVisibilityCalculator.buildOpacityTable() order: leaves & water also report isSolid()==true!
                if (st.isWater()) {
                    if (topWater < 0) topWater = y;
                } else if (st.isLeaves()) {
                    if (topLeaf < 0) topLeaf = y;
                } else if (st.isSolid()) {
                    topSolid = y;
                    break; // Nothing below solid roof/ground matters for overhead blocking
                }
            }
            colTopSolidY[slot] = (short) topSolid;
            colTopLeafY[slot] = (short) topLeaf;
            colTopWaterY[slot] = (short) topWater;
            colWasLoaded[slot] = true;
            colDataVersion[slot] = ver;
            colChunkHash[slot] = hash;
            // Selective reuse of SkyVisibilityCalculator ONLY on PARTIAL_CANOPY columns at cache-fill time
            if (topLeaf > Math.max(topSolid, topWater)) {
                int queryY = Math.max(0, Math.max(topSolid, topWater) + 1);
                colCanopyVis[slot] = SkyVisibilityCalculator.samplePointSkyVisibility(cm, bx, queryY, bz);
            } else {
                colCanopyVis[slot] = 1.0f;
            }
        }
        colKeyX[slot] = bx;
        colKeyZ[slot] = bz;
        colValid[slot] = true;
        return slot;
    }

    private static int cacheSlot(int bx, int bz) {
        return ((bz & CACHE_MASK) << 6) | (bx & CACHE_MASK);
    }

    private static double wrapAround(double worldCoord, double center, double halfSpan) {
        double span = halfSpan * 2.0;
        double rel = modPos(worldCoord - (center - halfSpan), span);
        return (center - halfSpan) + rel;
    }

    private static double modPos(double v, double mod) {
        double r = v % mod;
        return (r < 0.0) ? r + mod : r;
    }

    private static double clampDt(double dt) {
        return (Double.isFinite(dt) && dt > 0.0) ? Math.min(dt, 0.05) : 0.0;
    }

    private static double smoothAlpha(double ratePerSec, double dt) {
        return 1.0 - Math.exp(-ratePerSec * dt);
    }

    private static double clamp01(double v) {
        if (!Double.isFinite(v) || v < 0.0) return 0.0;
        return Math.min(v, 1.0);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static double smoothstep(double edge0, double edge1, double x) {
        if (edge1 <= edge0) return (x >= edge1) ? 1.0 : 0.0;
        double t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static float unitFloat(long h) {
        return ((h >>> 40) / (float) (1L << 24));
    }

    // ---------------------------------------------------------
    // Read-only telemetry & E5.3b renderer accessors
    // ---------------------------------------------------------
    public boolean isCaptureModeActive() { return captureModeActive; }
    public int getEvaluatedCount() { return lastEvaluatedCount; }
    public int getVisibleCount() { return activeVisibleCount; }
    public int getActiveRainCount() { return activeRainCount; }
    public int getActiveSleetCount() { return activeSleetCount; }
    public int getActiveSnowCount() { return activeSnowCount; }
    public int getRuntimeCount() { return rtCount; }
    public int getCaptureCount() { return capCount; }
    public double getRuntimeTime() { return rtTime; }
    public float getRuntimeSmoothedIntensity() { return rtSmoothedIntensity; }
    public long getLastUpdateNanos() { return lastUpdateNanos; }

    public float getX(int i) { return captureModeActive ? capX[i] : rtX[i]; }
    public float getY(int i) { return captureModeActive ? capY[i] : rtY[i]; }
    public float getZ(int i) { return captureModeActive ? capZ[i] : rtZ[i]; }
    public float getVx(int i) { return captureModeActive ? capVx[i] : rtVx[i]; }
    public float getVy(int i) { return captureModeActive ? capVy[i] : rtVy[i]; }
    public float getVz(int i) { return captureModeActive ? capVz[i] : rtVz[i]; }
    public float getWidth(int i) { return captureModeActive ? capWidth[i] : rtWidth[i]; }
    public float getLength(int i) { return captureModeActive ? capLength[i] : rtLength[i]; }
    public float getAlpha(int i) { return captureModeActive ? capAlpha[i] : rtAlpha[i]; }
    public float getPhase(int i) { return captureModeActive ? capPhase[i] : rtPhase[i]; }
    public byte getKind(int i) { return captureModeActive ? capKind[i] : rtKind[i]; }
    public boolean isVisible(int i) { return (captureModeActive ? capVisible[i] : rtVisible[i]) != 0; }
    public float getRuntimeX(int i) { return rtX[i]; }
    public float getRuntimeY(int i) { return rtY[i]; }

    public static int getCacheBytes() {
        // 3 ints (12) + 3 shorts (6) + 1 float (4) + 1 long (8) + 2 booleans (2) = 32 bytes/slot
        return CACHE_SLOTS * 32;
    }
}

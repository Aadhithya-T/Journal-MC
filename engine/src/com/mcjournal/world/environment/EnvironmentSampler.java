package com.mcjournal.world.environment;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.SkyVisibilityCalculator;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.terrain.FloraEcologyModel;
import com.mcjournal.world.time.WorldClock;

/**
 * Reusable environmental sampler combining an immutable {@link RegionalWeatherModel}
 * with existing {@link TerrainGenerator}, {@link BiomeSampler}, {@link FloraEcologyModel},
 * and loaded-chunk sky/shelter queries.
 *
 * <p><strong>Cache contract:</strong></p>
 * <ul>
 *   <li>Uses a fixed-size {@code 18x18 = 324}-slot Euclidean-modulo primitive SoA ring cache
 *       at {@code STRIDE = 4} blocks (~14.6 KB). Guarantees zero intra-cell collisions and
 *       full simultaneous residency for any arbitrary (even unaligned) {@code 64x64}-block box.</li>
 *   <li>The cached {@link #sample} methods are <strong>render/tick-thread-owned</strong>.</li>
 *   <li>Concurrent or background callers MUST use the stateless {@link #sampleUncached} methods.</li>
 * </ul>
 */
public final class EnvironmentSampler {

    public static final int STRIDE = 4;
    public static final int GRID_DIM = 18;
    public static final int SLOT_COUNT = GRID_DIM * GRID_DIM; // 324

    private final RegionalWeatherModel weatherModel;
    private final TerrainGenerator terrainGenerator;
    private final WorldBounds bounds;
    private final ClimateSamplerHolder climateHolder;
    private final FloraEcologyModel floraEcologyModel;
    private final WeatherConfig config;

    // Fixed-size 18x18 primitive SoA ring cache (46 bytes/slot = 14,904 bytes total)
    private final int[] keyGx = new int[SLOT_COUNT];
    private final int[] keyGz = new int[SLOT_COUNT];
    private final boolean[] valid = new boolean[SLOT_COUNT];
    private final float[] cTemp = new float[SLOT_COUNT];
    private final float[] cMoist = new float[SLOT_COUNT];
    private final float[] cCont = new float[SLOT_COUNT];
    private final float[] cSurfaceY = new float[SLOT_COUNT];
    private final float[] cBandWarp = new float[SLOT_COUNT];
    private final float[] cPrecipAff = new float[SLOT_COUNT];
    private final float[] cStormAff = new float[SLOT_COUNT];
    private final float[] cMistBase = new float[SLOT_COUNT];
    private final float[] cWindMult = new float[SLOT_COUNT];
    private final byte[] cBiomeIdx = new byte[SLOT_COUNT];

    private final MutableWeatherSample tmpWeather = new MutableWeatherSample();

    // Small helper wrapper keeping constructor concise and null-safe
    private record ClimateSamplerHolder(
        com.mcjournal.world.biome.ClimateSampler climateSampler,
        BiomeSampler biomeSampler
    ) {}

    public EnvironmentSampler(RegionalWeatherModel weatherModel, TerrainGenerator terrainGenerator) {
        this(weatherModel, terrainGenerator, (terrainGenerator != null) ? terrainGenerator.getWorldBounds() : WorldBounds.DEFAULT);
    }

    public EnvironmentSampler(RegionalWeatherModel weatherModel, TerrainGenerator terrainGenerator, WorldBounds bounds) {
        if (weatherModel == null) {
            throw new IllegalArgumentException("weatherModel must not be null");
        }
        this.weatherModel = weatherModel;
        this.terrainGenerator = terrainGenerator;
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.config = weatherModel.getConfig();
        if (terrainGenerator != null) {
            this.climateHolder = new ClimateSamplerHolder(
                terrainGenerator.getClimateSampler(),
                terrainGenerator.getBiomeSampler()
            );
            this.floraEcologyModel = terrainGenerator.getFloraEcologyModel();
        } else {
            this.climateHolder = new ClimateSamplerHolder(null, null);
            this.floraEcologyModel = null;
        }
    }

    public RegionalWeatherModel getWeatherModel() {
        return weatherModel;
    }

    public void clearCache() {
        java.util.Arrays.fill(valid, false);
    }

    /**
     * Render/tick-thread-owned cached bilinear sampling into {@code out} (zero heap allocation on hit).
     */
    public void sample(double totalTicks, double wx, double wy, double wz,
                       ChunkManager chunkManager, WeatherEvalContext evalContext,
                       MutableEnvironment out) {
        if (out == null) {
            throw new IllegalArgumentException("out must not be null");
        }
        weatherModel.sample(totalTicks, wx, wz, evalContext, tmpWeather);

        int floorX = (int) Math.floor(wx);
        int floorZ = (int) Math.floor(wz);
        int gx = Math.floorDiv(floorX, STRIDE);
        int gz = Math.floorDiv(floorZ, STRIDE);
        int sx0 = clampSampleX(gx * STRIDE);
        int sx1 = clampSampleX((gx + 1) * STRIDE);
        int sz0 = clampSampleZ(gz * STRIDE);
        int sz1 = clampSampleZ((gz + 1) * STRIDE);
        double fx = (sx1 > sx0) ? Math.clamp((wx - sx0) / (double) (sx1 - sx0), 0.0, 1.0) : 0.0;
        double fz = (sz1 > sz0) ? Math.clamp((wz - sz0) / (double) (sz1 - sz0), 0.0, 1.0) : 0.0;

        int s00 = ensureCorner(gx, gz);
        int s10 = ensureCorner(gx + 1, gz);
        int s01 = ensureCorner(gx, gz + 1);
        int s11 = ensureCorner(gx + 1, gz + 1);

        // Copy primitive fields to stack immediately so slot state is self-contained
        double temp = bilerp(cTemp[s00], cTemp[s10], cTemp[s01], cTemp[s11], fx, fz);
        double moist = bilerp(cMoist[s00], cMoist[s10], cMoist[s01], cMoist[s11], fx, fz);
        double cont = bilerp(cCont[s00], cCont[s10], cCont[s01], cCont[s11], fx, fz);
        double surfY = bilerp(cSurfaceY[s00], cSurfaceY[s10], cSurfaceY[s01], cSurfaceY[s11], fx, fz);
        double warp = bilerp(cBandWarp[s00], cBandWarp[s10], cBandWarp[s01], cBandWarp[s11], fx, fz);
        double pAff = bilerp(cPrecipAff[s00], cPrecipAff[s10], cPrecipAff[s01], cPrecipAff[s11], fx, fz);
        double sAff = bilerp(cStormAff[s00], cStormAff[s10], cStormAff[s01], cStormAff[s11], fx, fz);
        double mistBase = bilerp(cMistBase[s00], cMistBase[s10], cMistBase[s01], cMistBase[s11], fx, fz);
        double windMult = bilerp(cWindMult[s00], cWindMult[s10], cWindMult[s01], cWindMult[s11], fx, fz);
        byte nearestIdx = (fx < 0.5)
            ? ((fz < 0.5) ? cBiomeIdx[s00] : cBiomeIdx[s01])
            : ((fz < 0.5) ? cBiomeIdx[s10] : cBiomeIdx[s11]);

        finalizeEnvironment(totalTicks, wx, wy, wz, chunkManager, tmpWeather,
            temp, moist, cont, surfY, warp, pAff, sAff, mistBase, windMult,
            BiomeWeatherProfile.biomeIdForIndex(nearestIdx), out);
    }

    /**
     * Convenience cached query returning an immutable {@link EnvironmentSnapshot}.
     */
    public EnvironmentSnapshot snapshot(double totalTicks, double wx, double wy, double wz,
                                        ChunkManager chunkManager, WeatherEvalContext evalContext) {
        MutableEnvironment tmp = new MutableEnvironment();
        sample(totalTicks, wx, wy, wz, chunkManager, evalContext, tmp);
        return EnvironmentSnapshot.from(tmp);
    }

    /**
     * Stateless, thread-safe uncached environmental query for background/concurrent callers.
     * Uses a 5-tap {@code +-24}-block smooth cross blend for biome weather modifiers.
     */
    public void sampleUncached(double totalTicks, double wx, double wy, double wz,
                               ChunkManager chunkManager, WeatherEvalContext evalContext,
                               MutableEnvironment out) {
        if (out == null) {
            throw new IllegalArgumentException("out must not be null");
        }
        MutableWeatherSample localWeather = new MutableWeatherSample();
        weatherModel.sample(totalTicks, wx, wz, evalContext, localWeather);

        int bx = clampSampleX((int) Math.floor(wx));
        int bz = clampSampleZ((int) Math.floor(wz));

        double temp = 0.0, moist = 0.0, cont = 0.0, surfY = 64.0, warp = 0.0;
        String biomeId = "plains";
        if (terrainGenerator != null && climateHolder.climateSampler() != null) {
            ClimateParameters cl = climateHolder.climateSampler().sample(bx, bz);
            temp = cl.temperature();
            moist = cl.moisture();
            cont = cl.continentalness();
            surfY = terrainGenerator.computeHeight(bx, bz);
            biomeId = terrainGenerator.resolveBiomeAt(bx, bz).getId();
            if (floraEcologyModel != null) {
                warp = floraEcologyModel.sampleBandWarp(bx, bz);
            }
        }

        // Smooth +-24-block 5-tap cross for biome weather modifiers (eliminates hard biome weather walls)
        BiomeWeatherProfile p0 = BiomeWeatherProfile.forBiomeId(biomeId);
        BiomeWeatherProfile pE = sampleProfileAt(bx + 24, bz);
        BiomeWeatherProfile pW = sampleProfileAt(bx - 24, bz);
        BiomeWeatherProfile pS = sampleProfileAt(bx, bz + 24);
        BiomeWeatherProfile pN = sampleProfileAt(bx, bz - 24);

        double pAff = 0.40 * p0.precipAffinity() + 0.15 * (pE.precipAffinity() + pW.precipAffinity() + pS.precipAffinity() + pN.precipAffinity());
        double sAff = 0.40 * p0.stormAffinity() + 0.15 * (pE.stormAffinity() + pW.stormAffinity() + pS.stormAffinity() + pN.stormAffinity());
        double mistBase = 0.40 * p0.mistBaseline() + 0.15 * (pE.mistBaseline() + pW.mistBaseline() + pS.mistBaseline() + pN.mistBaseline());
        double windMult = 0.40 * p0.windMultiplier() + 0.15 * (pE.windMultiplier() + pW.windMultiplier() + pS.windMultiplier() + pN.windMultiplier());

        finalizeEnvironment(totalTicks, wx, wy, wz, chunkManager, localWeather,
            temp, moist, cont, surfY, warp, pAff, sAff, mistBase, windMult, biomeId, out);
    }

    /**
     * Convenience stateless query returning an immutable {@link EnvironmentSnapshot}.
     */
    public EnvironmentSnapshot snapshotUncached(double totalTicks, double wx, double wy, double wz,
                                                ChunkManager chunkManager, WeatherEvalContext evalContext) {
        MutableEnvironment tmp = new MutableEnvironment();
        sampleUncached(totalTicks, wx, wy, wz, chunkManager, evalContext, tmp);
        return EnvironmentSnapshot.from(tmp);
    }

    private void finalizeEnvironment(double totalTicks, double wx, double wy, double wz,
                                     ChunkManager chunkManager, MutableWeatherSample w,
                                     double temp, double moist, double cont,
                                     double surfY, double warp,
                                     double pAff, double sAff, double mistBase, double windMult,
                                     String biomeId, MutableEnvironment out) {
        int queryY = Math.clamp((int) Math.floor(wy), 0, Chunk.HEIGHT - 1);
        double effTemp = BiomeSampler.computeEffectiveTemperature(new ClimateParameters(temp, moist, cont), queryY);

        boolean hasEcology = (floraEcologyModel != null);
        double snowLine = hasEcology ? floraEcologyModel.computeSnowLine(warp, effTemp) : Double.POSITIVE_INFINITY;

        double precipIntensity = RegionalWeatherModel.clamp01(w.rawPrecipitation * pAff);
        double stormIntensity = RegionalWeatherModel.clamp01(w.rawStorm * sAff);

        double tempSnow = 1.0 - RegionalWeatherModel.smoothstep(config.freezeTempLow(), config.freezeTempHigh(), effTemp);
        double elevSnow = hasEcology
            ? RegionalWeatherModel.smoothstep(snowLine - config.snowLineBlendBelow(), snowLine - config.snowLineSolidBelow(), wy)
            : 0.0;
        double snowWeight = Math.max(tempSnow, elevSnow);

        PrecipitationKind precipKind = classifyPrecipitation(precipIntensity, snowWeight);
        LocalWeatherKind localKind = classifyLocal(w.cloudCover, w.overcast, precipIntensity, stormIntensity, precipKind);

        // Separate sky exposure (gates precipitation) from wind shelter (smoothly attenuates wind)
        int bx = (int) Math.floor(wx);
        int bz = (int) Math.floor(wz);
        boolean skyExposed = true;
        float localSkyVis = 1.0f;
        if (chunkManager != null) {
            skyExposed = isColumnExposedToSky(chunkManager, bx, queryY, bz);
            localSkyVis = SkyVisibilityCalculator.samplePointSkyVisibility(chunkManager, bx, queryY, bz);
        }
        double windExposure = RegionalWeatherModel.lerp(
            config.windCaveFloor(),
            1.0,
            RegionalWeatherModel.smoothstep(config.windSkyVisLow(), config.windSkyVisHigh(), localSkyVis)
        );
        double ridgeBoost = 1.0 + 0.28 * RegionalWeatherModel.smoothstep(95.0, 165.0, wy);
        double outdoorWind = w.windBase * windMult * ridgeBoost;
        double finalWind = outdoorWind * windExposure;

        double diurnalMist = computeDiurnalMistWeight(totalTicks);
        double mistFactor = RegionalWeatherModel.clamp01(
            mistBase * diurnalMist + 0.28 * w.overcast + 0.20 * precipIntensity + w.mistBonus
        );

        out.regionalWeatherKind = w.regionalKind;
        out.localWeatherKind = localKind;
        out.precipitationKind = precipKind;
        out.effectivePrecipitationKind = skyExposed ? precipKind : PrecipitationKind.NONE;
        out.weatherField = w.weatherField;
        out.cloudCover = w.cloudCover;
        out.overcast = w.overcast;
        out.precipitationIntensity = precipIntensity;
        out.stormIntensity = stormIntensity;
        out.mistFactor = mistFactor;
        out.outdoorWindStrength = outdoorWind;
        out.windStrength = finalWind;
        out.windExposureFactor = windExposure;
        out.lightningFlash = w.lightningFlash;
        out.temperature = temp;
        out.effectiveTemperature = effTemp;
        out.moisture = moist;
        out.continentalness = cont;
        out.surfaceY = surfY;
        out.snowLine = snowLine;
        out.biomeId = biomeId;
        out.skyExposed = skyExposed;
        out.localSkyVisibility = localSkyVis;
    }

    private int ensureCorner(int gx, int gz) {
        int sx = Math.floorMod(gx, GRID_DIM);
        int sz = Math.floorMod(gz, GRID_DIM);
        int slot = sz * GRID_DIM + sx;
        if (!valid[slot] || keyGx[slot] != gx || keyGz[slot] != gz) {
            int rawWx = gx * STRIDE;
            int rawWz = gz * STRIDE;
            int sampleWx = clampSampleX(rawWx);
            int sampleWz = clampSampleZ(rawWz);
            populateSlot(slot, gx, gz, sampleWx, sampleWz);
        }
        return slot;
    }

    private void populateSlot(int slot, int gx, int gz, int sampleWx, int sampleWz) {
        double temp = 0.0, moist = 0.0, cont = 0.0, surfY = 64.0, warp = 0.0;
        String biomeId = "plains";
        if (terrainGenerator != null && climateHolder.climateSampler() != null) {
            ClimateParameters cl = climateHolder.climateSampler().sample(sampleWx, sampleWz);
            temp = cl.temperature();
            moist = cl.moisture();
            cont = cl.continentalness();
            surfY = terrainGenerator.computeHeight(sampleWx, sampleWz);
            Biome b = terrainGenerator.resolveBiomeAt(sampleWx, sampleWz);
            if (b != null) biomeId = b.getId();
            if (floraEcologyModel != null) {
                warp = floraEcologyModel.sampleBandWarp(sampleWx, sampleWz);
            }
        }
        BiomeWeatherProfile prof = BiomeWeatherProfile.forBiomeId(biomeId);
        cTemp[slot] = (float) temp;
        cMoist[slot] = (float) moist;
        cCont[slot] = (float) cont;
        cSurfaceY[slot] = (float) surfY;
        cBandWarp[slot] = (float) warp;
        cPrecipAff[slot] = (float) prof.precipAffinity();
        cStormAff[slot] = (float) prof.stormAffinity();
        cMistBase[slot] = (float) prof.mistBaseline();
        cWindMult[slot] = (float) prof.windMultiplier();
        cBiomeIdx[slot] = BiomeWeatherProfile.indexForBiomeId(biomeId);
        keyGx[slot] = gx;
        keyGz[slot] = gz;
        valid[slot] = true;
    }

    private BiomeWeatherProfile sampleProfileAt(int wx, int wz) {
        if (terrainGenerator == null) {
            return BiomeWeatherProfile.NEUTRAL;
        }
        Biome b = terrainGenerator.resolveBiomeAt(clampSampleX(wx), clampSampleZ(wz));
        return BiomeWeatherProfile.forBiomeId((b != null) ? b.getId() : null);
    }

    private int clampSampleX(int wx) {
        if (!bounds.isBounded()) return wx;
        return Math.clamp(wx, 0, Math.max(0, bounds.getWidth() - 1));
    }

    private int clampSampleZ(int wz) {
        if (!bounds.isBounded()) return wz;
        return Math.clamp(wz, 0, Math.max(0, bounds.getDepth() - 1));
    }

    /**
     * Checks strictly loaded chunk column above {@code (bx, by, bz)} without invoking terrain generation.
     */
    public static boolean isColumnExposedToSky(ChunkManager chunkManager, int bx, int by, int bz) {
        int cx = Math.floorDiv(bx, Chunk.SIZE);
        int cz = Math.floorDiv(bz, Chunk.SIZE);
        Chunk chunk = chunkManager.getChunk(cx, cz);
        if (chunk == null) {
            return true;
        }
        int lx = Math.floorMod(bx, Chunk.SIZE);
        int lz = Math.floorMod(bz, Chunk.SIZE);
        for (int y = Math.max(0, by + 1); y < Chunk.HEIGHT; y++) {
            int stateId = chunk.getStateId(lx, y, lz);
            BlockState state = BlockStateRegistry.getStateById(stateId);
            if (state != null && (state.isSolid() || state.isLeaves())) {
                return false;
            }
        }
        return true;
    }

    private static double computeDiurnalMistWeight(double totalTicks) {
        double t = (!Double.isFinite(totalTicks) || totalTicks < 0.0) ? 0.0 : totalTicks;
        double tod = (t % WorldClock.TICKS_PER_DAY) / WorldClock.TICKS_PER_DAY; // 0=dawn, 0.25=noon, 0.5=dusk, 0.75=midnight
        double dawn = Math.exp(-Math.pow(circularDist(tod, 0.02) / 0.10, 2.0));
        double dusk = Math.exp(-Math.pow(circularDist(tod, 0.50) / 0.10, 2.0));
        return 0.45 + 0.55 * Math.max(dawn, dusk);
    }

    private static double circularDist(double a, double b) {
        double d = Math.abs(a - b);
        return Math.min(d, 1.0 - d);
    }

    private static PrecipitationKind classifyPrecipitation(double precipIntensity, double snowWeight) {
        if (precipIntensity < 0.05) return PrecipitationKind.NONE;
        if (snowWeight >= 0.70) return PrecipitationKind.SNOW;
        if (snowWeight >= 0.25) return PrecipitationKind.SLEET;
        return PrecipitationKind.RAIN;
    }

    private static LocalWeatherKind classifyLocal(double cloudCover, double overcast,
                                                  double precipIntensity, double stormIntensity,
                                                  PrecipitationKind precipKind) {
        if (stormIntensity >= 0.40) return LocalWeatherKind.STORM;
        if (precipIntensity >= 0.18) {
            return switch (precipKind) {
                case SNOW -> LocalWeatherKind.SNOW;
                case SLEET -> LocalWeatherKind.SLEET;
                case RAIN -> LocalWeatherKind.RAIN;
                case NONE -> LocalWeatherKind.OVERCAST;
            };
        }
        if (overcast >= 0.30) return LocalWeatherKind.OVERCAST;
        if (cloudCover >= 0.30) return LocalWeatherKind.PARTLY_CLOUDY;
        return LocalWeatherKind.CLEAR;
    }

    private static double bilerp(double v00, double v10, double v01, double v11, double fx, double fz) {
        double top = RegionalWeatherModel.lerp(v00, v10, fx);
        double bot = RegionalWeatherModel.lerp(v01, v11, fx);
        return RegionalWeatherModel.lerp(top, bot, fz);
    }

    /**
     * Exact primitive SoA memory footprint in bytes for the 324-slot ring cache.
     */
    public static int getCacheBytes() {
        return SLOT_COUNT * (2 * Integer.BYTES + 1 + 9 * Float.BYTES + 1); // 324 * 46 = 14,904 bytes
    }
}

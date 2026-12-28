package com.mcjournal.world.environment;

import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;

/**
 * 100% immutable, stateless, lock-free deterministic regional weather model.
 *
 * <p>Evaluates moving, overlapping weather fronts as a pure mathematical function of
 * {@code (worldSeed, totalWorldTicks, wx, wz, evalContext)}. Holds zero mutable state:
 * overrides are supplied strictly by the caller through {@link WeatherEvalContext}.</p>
 *
 * <p>Defaults use co-advected domain warping ({@code vWarp = primarySpeed = 0.012}),
 * calibrated {@code FINAL_3} duty-cycle thresholds (~69.4% clear/partly cloudy, ~5.4% storm),
 * and a spatially & temporally continuous {@code 3x3 x 2}-bucket radial lightning envelope.</p>
 */
public final class RegionalWeatherModel {

    private final long seed;
    private final WeatherConfig config;
    private final double seedPhase;
    private final double primaryDirX;
    private final double primaryDirZ;
    private final double secondaryDirX;
    private final double secondaryDirZ;
    private final double primaryNormWeight;
    private final double secondaryNormWeight;

    private final NoiseGenerator warpX;
    private final NoiseGenerator warpZ;
    private final NoiseGenerator frontA;
    private final NoiseGenerator frontB;

    public RegionalWeatherModel(long seed) {
        this(seed, WeatherConfig.DEFAULT);
    }

    public RegionalWeatherModel(long seed, WeatherConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("config must not be null");
        }
        this.seed = seed;
        this.config = config;
        this.seedPhase = (((seed * 0x9E3779B97F4A7C15L) >>> 40) / (double) (1L << 24)) * Math.PI * 2.0;

        double pLen = Math.hypot(config.primaryDirX(), config.primaryDirZ());
        this.primaryDirX = config.primaryDirX() / pLen;
        this.primaryDirZ = config.primaryDirZ() / pLen;

        double sLen = Math.hypot(config.secondaryDirX(), config.secondaryDirZ());
        this.secondaryDirX = config.secondaryDirX() / sLen;
        this.secondaryDirZ = config.secondaryDirZ() / sLen;

        double wSum = config.primaryWeight() + config.secondaryWeight();
        this.primaryNormWeight = config.primaryWeight() / wSum;
        this.secondaryNormWeight = config.secondaryWeight() / wSum;

        NoiseConfig noiseCfg = NoiseConfig.fastNoiseLite(
            NoiseConfig.NoiseType.OPEN_SIMPLEX_2,
            NoiseConfig.FractalType.NONE,
            1
        );
        this.warpX = noiseCfg.createGenerator(seed + 71001L);
        this.warpZ = noiseCfg.createGenerator(seed + 71002L);
        this.frontA = noiseCfg.createGenerator(seed + 71003L);
        this.frontB = noiseCfg.createGenerator(seed + 71004L);
    }

    public long getSeed() {
        return seed;
    }

    public WeatherConfig getConfig() {
        return config;
    }

    /**
     * Evaluates natural regional weather into a reusable mutable target (zero allocation).
     */
    public void sample(double totalTicks, double wx, double wz, MutableWeatherSample out) {
        sample(totalTicks, wx, wz, WeatherEvalContext.NATURAL, out);
    }

    /**
     * Evaluates regional weather with an explicit caller-supplied context (zero allocation).
     */
    public void sample(double totalTicks, double wx, double wz, WeatherEvalContext context, MutableWeatherSample out) {
        if (out == null) {
            throw new IllegalArgumentException("out must not be null");
        }
        WeatherEvalContext ctx = (context != null) ? context : WeatherEvalContext.NATURAL;
        double t = sanitizeTicks(totalTicks);

        WeatherOverride ov = ctx.override();
        if (ov != null) {
            out.weatherField = ov.weatherField();
            out.cloudCover = ov.cloudCover();
            out.overcast = ov.overcast();
            out.rawPrecipitation = ov.rawPrecipitation();
            out.rawStorm = ov.rawStorm();
            out.windBase = ov.windBase();
            out.lightningFlash = ctx.allowLightning() ? ov.lightningFlash() : 0.0;
            out.mistBonus = ov.mistBonus();
            out.regionalKind = classifyRegional(out.cloudCover, out.overcast, out.rawPrecipitation, out.rawStorm);
            return;
        }

        double field = sampleCombinedField(t, wx, wz);
        double cloudCover = smoothstep(config.cloudLow(), config.cloudHigh(), field);
        double overcast = smoothstep(config.overcastLow(), config.overcastHigh(), field);
        double rawPrecip = smoothstep(config.precipLow(), config.precipHigh(), field);
        double rawStorm = smoothstep(config.stormLow(), config.stormHigh(), field);
        double windBase = lerp(config.windCalm(), config.windStorm(), 0.35 * overcast + 0.65 * rawStorm);

        double lightning = 0.0;
        if (ctx.allowLightning() && rawStorm > config.lightningStormGateLow()) {
            lightning = sampleContinuousLightning(t, wx, wz, rawStorm);
        }

        out.weatherField = field;
        out.cloudCover = cloudCover;
        out.overcast = overcast;
        out.rawPrecipitation = rawPrecip;
        out.rawStorm = rawStorm;
        out.windBase = windBase;
        out.lightningFlash = lightning;
        out.mistBonus = 0.0;
        out.regionalKind = classifyRegional(cloudCover, overcast, rawPrecip, rawStorm);
    }

    /**
     * Convenience method returning an immutable {@link WeatherSample}.
     */
    public WeatherSample sample(double totalTicks, double wx, double wz, WeatherEvalContext context) {
        MutableWeatherSample tmp = new MutableWeatherSample();
        sample(totalTicks, wx, wz, context, tmp);
        return WeatherSample.from(tmp);
    }

    /**
     * Evaluates the combined continuous regional weather scalar {@code F(t, wx, wz)} in {@code [-1, 1]}.
     */
    public double sampleCombinedField(double totalTicks, double wx, double wz) {
        double t = sanitizeTicks(totalTicks);
        double uw = wx - primaryDirX * config.warpSpeed() * t;
        double vw = wz - primaryDirZ * config.warpSpeed() * t;
        double xw = wx + config.warpAmplitude() * clampUnit(warpX.noise2D(uw / config.warpWavelength(), vw / config.warpWavelength()));
        double zw = wz + config.warpAmplitude() * clampUnit(warpZ.noise2D(uw / config.warpWavelength() + 31.7, vw / config.warpWavelength() - 19.3));

        double fA = clampUnit(frontA.noise2D(
            (xw - primaryDirX * config.primarySpeed() * t) / config.primaryWavelength(),
            (zw - primaryDirZ * config.primarySpeed() * t) / config.primaryWavelength()
        ));
        double fB = clampUnit(frontB.noise2D(
            (xw - secondaryDirX * config.secondarySpeed() * t) / config.secondaryWavelength() + 47.1,
            (zw - secondaryDirZ * config.secondarySpeed() * t) / config.secondaryWavelength() - 63.9
        ));

        double period = config.synopticPulsePeriodTicks();
        double phase = (t % period) / period;
        double pulse = Math.sin(2.0 * Math.PI * phase + seedPhase);

        return clampUnit(primaryNormWeight * fA + secondaryNormWeight * fB + config.synopticPulseAmplitude() * pulse);
    }

    /**
     * Evaluates the unwarped primary front component for diagnostic advection tests.
     */
    public double samplePrimaryFrontUnwarped(double totalTicks, double wx, double wz) {
        double t = sanitizeTicks(totalTicks);
        return clampUnit(frontA.noise2D(
            (wx - primaryDirX * config.primarySpeed() * t) / config.primaryWavelength(),
            (wz - primaryDirZ * config.primarySpeed() * t) / config.primaryWavelength()
        ));
    }

    /**
     * Spatially and temporally continuous radial lightning flash envelope in {@code [0, 1]}.
     * Evaluates the full 3x3 lattice neighborhood across both current and previous time buckets
     * so neither 640-block cell borders nor 160-tick bucket edges can create discontinuities.
     */
    public double sampleContinuousLightning(double totalTicks, double wx, double wz, double rawStorm) {
        double gate = smoothstep(config.lightningStormGateLow(), config.lightningStormGateHigh(), rawStorm);
        if (gate <= 0.0) {
            return 0.0;
        }

        double t = sanitizeTicks(totalTicks);
        double cell = config.lightningCellSize();
        double window = config.lightningWindowTicks();
        double innerR = config.lightningInnerRadius();
        double outerR = config.lightningOuterRadius();
        double thresh = config.lightningSpawnThreshold();

        int cx = (int) Math.floor(wx / cell);
        int cz = (int) Math.floor(wz / cell);
        long tb = (long) Math.floor(t / window);

        double maxFlash = 0.0;
        for (int bOff = -1; bOff <= 0; bOff++) {
            long bucket = tb + bOff;
            if (bucket < 0) continue;
            double bucketStart = bucket * window;

            for (int dz = -1; dz <= 1; dz++) {
                int ncz = cz + dz;
                for (int dx = -1; dx <= 1; dx++) {
                    int ncx = cx + dx;
                    double spawnRoll = hashUnit(seed, bucket, ncx, ncz, 1L);
                    if (spawnRoll <= thresh) continue;

                    double startFrac = hashUnit(seed, bucket, ncx, ncz, 2L) * 0.80; // [0..128] ticks in 160-tick window
                    double age = t - (bucketStart + startFrac * window);
                    if (age <= 0.0 || age >= 24.0) continue;

                    double hX = hashUnit(seed, bucket, ncx, ncz, 3L);
                    double hZ = hashUnit(seed, bucket, ncx, ncz, 4L);
                    double ex = (ncx + 0.15 + 0.70 * hX) * cell;
                    double ez = (ncz + 0.15 + 0.70 * hZ) * cell;
                    double dist = Math.hypot(wx - ex, wz - ez);
                    if (dist >= outerR) continue;

                    double falloff = 1.0 - smoothstep(innerR, outerR, dist);
                    double pulse = flashPulse(age);
                    double intensity = pulse * falloff;
                    if (intensity > maxFlash) {
                        maxFlash = intensity;
                    }
                }
            }
        }
        return clamp01(maxFlash * gate);
    }

    private static double flashPulse(double age) {
        double rise = smoothstep(0.0, 2.0, age);
        double mainDecay = Math.exp(-Math.max(0.0, age - 2.0) / 5.5);
        double tail = 1.0 - smoothstep(18.0, 24.0, age);
        double main = rise * mainDecay * tail;
        // Soft secondary shimmer (~10 ticks after peak) for natural distant sheet-lightning feel
        double d2 = (age - 11.5) / 2.6;
        double secondary = 0.35 * Math.exp(-d2 * d2) * tail;
        return Math.min(1.0, main + secondary);
    }

    public static RegionalWeatherKind classifyRegional(double cloudCover, double overcast,
                                                       double rawPrecip, double rawStorm) {
        if (rawStorm >= 0.40) return RegionalWeatherKind.STORM;
        if (rawPrecip >= 0.18) return RegionalWeatherKind.PRECIPITATION;
        if (overcast >= 0.30) return RegionalWeatherKind.OVERCAST;
        if (cloudCover >= 0.30) return RegionalWeatherKind.PARTLY_CLOUDY;
        return RegionalWeatherKind.CLEAR;
    }

    private static double hashUnit(long seed, long bucket, int cx, int cz, long salt) {
        long h = seed;
        h ^= bucket * 0xBF58476D1CE4E5B9L;
        h ^= cx * 0x9E3779B97F4A7C15L;
        h ^= cz * 0x94D049BB133111EBL;
        h ^= salt * 0xD6E8FEB86659FD93L;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h = h ^ (h >>> 31);
        return ((h >>> 40) & 0xFFFFFFL) / (double) (1L << 24);
    }

    private static double sanitizeTicks(double ticks) {
        if (!Double.isFinite(ticks) || ticks < 0.0) {
            return 0.0;
        }
        return ticks;
    }

    static double smoothstep(double edge0, double edge1, double x) {
        double t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0 - 2.0 * t);
    }

    static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    static double clamp01(double v) {
        if (v < 0.0) return 0.0;
        if (v > 1.0) return 1.0;
        return v;
    }

    static double clampUnit(double v) {
        if (v < -1.0) return -1.0;
        if (v > 1.0) return 1.0;
        return v;
    }
}

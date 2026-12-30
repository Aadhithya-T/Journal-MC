package com.mcjournal.world.terrain;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;

/**
 * Deterministic large-scale terrain height model for generation version 3.
 *
 * <p>Produces geographically cohesive landforms across finite worlds:
 * <ul>
 *   <li>Broad regional mountain ranges and massifs (~250-600+ blocks wide)</li>
 *   <li>Multi-scale connected ridgelines with branching spurs and irregular summits</li>
 *   <li>Gradual foothills transitioning smoothly into steeper alpine flanks</li>
 *   <li>Deep glacial valleys, basins, and traversable mountain passes (saddles)</li>
 *   <li>Deterministic interior winding river networks (no fixed western-edge river)</li>
 *   <li>Smooth, unclipped world-boundary elevation shaping</li>
 * </ul>
 *
 * <p>All noise instances are immutable and thread-safe for read-only sampling
 * across concurrent chunk worker threads.</p>
 */
public final class RegionalTerrainV3 {

    private static final double MIN_HEIGHT = 40.0;
    private static final double MAX_HEIGHT = 245.0;
    private static final double SOFT_CEILING_START = 188.0;
    private static final double SOFT_CEILING_SPAN = 44.0; // Asymptote at Y = 232 (never clips to 245)
    public static final double BOUNDARY_TRANSITION_WIDTH = 240.0;

    private final WorldBounds bounds;
    private final NoiseGenerator continentNoise;
    private final NoiseGenerator detailNoise;

    private final NoiseGenerator rangeWarpX;
    private final NoiseGenerator rangeWarpZ;
    private final NoiseGenerator rangeMacroNoise;
    private final NoiseGenerator rangeSpineNoise;
    private final NoiseGenerator ridgePrimaryNoise;
    private final NoiseGenerator ridgeSpurNoise;
    private final NoiseGenerator ridgeCragNoise;
    private final NoiseGenerator peakIrregularityNoise;
    private final NoiseGenerator valleyNoise;
    private final NoiseGenerator passNoise;

    private final NoiseGenerator riverWarpX;
    private final NoiseGenerator riverWarpZ;
    private final NoiseGenerator riverFieldA;
    private final NoiseGenerator riverFieldB;
    private final NoiseGenerator riverWidthNoise;

    private final NoiseGenerator boundaryFbmNoise;
    private final NoiseGenerator boundaryRidgeNoise;

    private final boolean hybridV5;
    private final boolean hydrologyV7;
    private final double macroLow;
    private final double macroHigh;
    private final double oceanMaskLow;
    private final double oceanMaskHigh;
    private final double foothillsAmp;
    private final double massifBulkAmp;
    private final double ridgePrimaryAmp;
    private final double ridgeSpurAmp;
    private final double ridgeCragAmp;
    private final double valleyAmp;
    private final double coastalLiftAmp;
    private final double coastalLiftStartY;
    private final double coastalLiftEndY;

    /**
     * Diagnostic breakdown of terrain elevation components at a single column.
     */
    public record SampleDetail(
        double rawHeight,
        double preRiverRawHeight,
        double regionalMassif,
        double foothillLift,
        double massifBulk,
        double ridgeLift,
        double valleyDepth,
        double passMultiplier,
        double riverChannelDistance,
        double riverStrength,
        boolean insideRiverChannel
    ) {
        public SampleDetail(
            double rawHeight,
            double regionalMassif,
            double foothillLift,
            double massifBulk,
            double ridgeLift,
            double valleyDepth,
            double passMultiplier,
            double riverChannelDistance,
            double riverStrength,
            boolean insideRiverChannel
        ) {
            this(rawHeight, rawHeight, regionalMassif, foothillLift, massifBulk, ridgeLift, valleyDepth,
                passMultiplier, riverChannelDistance, riverStrength, insideRiverChannel);
        }
    }

    public RegionalTerrainV3(long seed, WorldBounds bounds, NoiseConfig surfaceNoiseConfig) {
        this(seed, bounds, surfaceNoiseConfig, null);
    }

    /**
     * Creates a regional terrain model optionally configured with V5 terrain envelope parameters.
     * When {@code v5Terrain} is {@code null}, behavior is bit-identical to frozen V3/V4 generation.
     */
    public RegionalTerrainV3(long seed, WorldBounds bounds, NoiseConfig surfaceNoiseConfig,
                             HybridTerrainV5Config.TerrainEnvelopeConfig v5Terrain) {
        this(seed, bounds, surfaceNoiseConfig, v5Terrain, false);
    }

    /**
     * Creates a regional terrain model optionally enabling the V7 hydrology noise-river bypass.
     * When {@code hydrologyV7} is {@code false}, behavior is bit-identical to frozen V3-V6 generation.
     */
    public RegionalTerrainV3(long seed, WorldBounds bounds, NoiseConfig surfaceNoiseConfig,
                             HybridTerrainV5Config.TerrainEnvelopeConfig v5Terrain,
                             boolean hydrologyV7) {
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.hydrologyV7 = hydrologyV7;
        if (v5Terrain != null) {
            this.hybridV5 = true;
            this.macroLow = v5Terrain.macroEnvelopeLow();
            this.macroHigh = v5Terrain.macroEnvelopeHigh();
            this.oceanMaskLow = v5Terrain.oceanMaskLow();
            this.oceanMaskHigh = v5Terrain.oceanMaskHigh();
            this.foothillsAmp = v5Terrain.foothillsAmplitude();
            this.massifBulkAmp = v5Terrain.massifBulkAmplitude();
            this.ridgePrimaryAmp = v5Terrain.ridgePrimaryAmplitude();
            this.ridgeSpurAmp = v5Terrain.ridgeSpurAmplitude();
            this.ridgeCragAmp = v5Terrain.ridgeCragAmplitude();
            this.valleyAmp = v5Terrain.valleyAmplitude();
            this.coastalLiftAmp = v5Terrain.coastalFloorLiftAmplitude();
            this.coastalLiftStartY = v5Terrain.coastalFloorLiftStartY();
            this.coastalLiftEndY = v5Terrain.coastalFloorLiftEndY();
        } else {
            this.hybridV5 = false;
            this.macroLow = -0.08;
            this.macroHigh = 0.56;
            this.oceanMaskLow = -0.62;
            this.oceanMaskHigh = 0.25;
            this.foothillsAmp = 30.0;
            this.massifBulkAmp = 46.0;
            this.ridgePrimaryAmp = 56.0;
            this.ridgeSpurAmp = 26.0;
            this.ridgeCragAmp = 16.0;
            this.valleyAmp = 36.0;
            this.coastalLiftAmp = 0.0;
            this.coastalLiftStartY = 64.0;
            this.coastalLiftEndY = 54.0;
        }
        NoiseConfig base = (surfaceNoiseConfig != null) ? surfaceNoiseConfig : defaultSurfaceNoiseConfig();
        NoiseConfig fbm4 = deriveLayerConfig(base, NoiseConfig.FractalType.FBM, 4);
        NoiseConfig fbm3 = deriveLayerConfig(base, NoiseConfig.FractalType.FBM, 3);
        NoiseConfig fbm2 = deriveLayerConfig(base, NoiseConfig.FractalType.FBM, 2);
        NoiseConfig single = deriveLayerConfig(base, NoiseConfig.FractalType.NONE, 1);

        this.continentNoise = fbm4.createGenerator(seed + 1103L);
        this.detailNoise = fbm3.createGenerator(seed + 2207L);

        this.rangeWarpX = single.createGenerator(seed + 3301L);
        this.rangeWarpZ = single.createGenerator(seed + 3313L);
        this.rangeMacroNoise = fbm3.createGenerator(seed + 4409L);
        this.rangeSpineNoise = fbm3.createGenerator(seed + 5501L);
        this.ridgePrimaryNoise = fbm3.createGenerator(seed + 6607L);
        this.ridgeSpurNoise = fbm2.createGenerator(seed + 7703L);
        this.ridgeCragNoise = fbm2.createGenerator(seed + 7919L);
        this.peakIrregularityNoise = fbm2.createGenerator(seed + 8803L);
        this.valleyNoise = fbm2.createGenerator(seed + 9901L);
        this.passNoise = single.createGenerator(seed + 10007L);

        this.riverWarpX = single.createGenerator(seed + 11003L);
        this.riverWarpZ = single.createGenerator(seed + 11027L);
        this.riverFieldA = single.createGenerator(seed + 12007L);
        this.riverFieldB = single.createGenerator(seed + 12041L);
        this.riverWidthNoise = single.createGenerator(seed + 13001L);

        this.boundaryFbmNoise = fbm3.createGenerator(seed + 14009L);
        this.boundaryRidgeNoise = fbm2.createGenerator(seed + 15013L);
    }

    public boolean isHydrologyV7() {
        return hydrologyV7;
    }

    /**
     * Default surface noise configuration for V3 terrain generation.
     */
    public static NoiseConfig defaultSurfaceNoiseConfig() {
        return new NoiseConfig(
            NoiseConfig.Backend.FAST_NOISE_LITE,
            NoiseConfig.NoiseType.OPEN_SIMPLEX_2,
            NoiseConfig.FractalType.FBM,
            NoiseConfig.DomainWarpType.NONE,
            1.0f,
            3,
            2.0f,
            0.5f,
            0.0f,
            0.5f
        );
    }

    /**
     * Default underground noise configuration for V3 caves and mineral veins.
     * Independently configurable from the surface noise layer.
     */
    public static NoiseConfig defaultUndergroundNoiseConfig() {
        return new NoiseConfig(
            NoiseConfig.Backend.FAST_NOISE_LITE,
            NoiseConfig.NoiseType.OPEN_SIMPLEX_2,
            NoiseConfig.FractalType.NONE,
            NoiseConfig.DomainWarpType.NONE,
            1.0f,
            1,
            2.0f,
            0.5f,
            0.0f,
            0.5f
        );
    }

    private static NoiseConfig deriveLayerConfig(NoiseConfig base, NoiseConfig.FractalType fractal, int octaves) {
        if (base.isSimplex()) {
            return base;
        }
        return new NoiseConfig(
            base.backend(),
            base.noiseType(),
            fractal,
            base.domainWarpType(),
            base.frequency(),
            octaves,
            base.lacunarity(),
            base.gain(),
            base.domainWarpAmplitude(),
            base.domainWarpFrequency()
        );
    }

    /**
     * Computes raw continuous terrain height before authored TerrainModifierPipeline adjustments.
     */
    public double computeRawHeight(int wx, int wz, BiomeSampler.BlendedTerrainParams params, ClimateParameters climate) {
        // 1. Soft biome base foundation (keeps oceans/plains/deserts/forests grounded without biome-border cliffs)
        double rawBase = params.baseHeight();
        double baseHeight = (rawBase <= 70.0) ? rawBase : 70.0 + (rawBase - 70.0) * 0.45;
        if (hybridV5 && rawBase < coastalLiftStartY) {
            baseHeight += coastalLiftAmp * smoothstep(coastalLiftStartY, coastalLiftEndY, rawBase);
        }
        double cappedVar = Math.min(params.heightVariation(), 14.0);
        double cappedRough = Math.min(params.roughness(), 2.0);

        double continental = continentNoise.noise2D(wx * 0.0022, wz * 0.0022) * (cappedVar * 0.85);
        double detail = detailNoise.noise2D(wx * 0.011, wz * 0.011) * (2.0 + cappedRough * 0.9);
        double height = baseHeight + continental + detail;

        // 2. Deterministic regional uplift & mountain-range envelope (gently domain warped)
        double u = wx + rangeWarpX.noise2D(wx * 0.00075, wz * 0.00075) * 95.0;
        double v = wz + rangeWarpZ.noise2D(wx * 0.00075, wz * 0.00075) * 95.0;

        double macroRaw = rangeMacroNoise.noise2D(u * 0.00080, v * 0.00080);
        double macroEnvelope = smoothstep(macroLow, macroHigh, macroRaw);

        double oceanMask = smoothstep(oceanMaskLow, oceanMaskHigh, climate.continentalness());
        double regionalMassif = 0.0;
        if (macroEnvelope > 0.001 && oceanMask > 0.001) {
            double spineRaw = rangeSpineNoise.noise2D(u * 0.00090 + 17.3, v * 0.00090 - 29.7);
            double spineRidge = smoothstep(0.16, 0.92, 1.0 - smoothAbs(spineRaw, 0.06));
            regionalMassif = macroEnvelope * (0.50 + 0.50 * spineRidge) * oceanMask;

            double biomeAffinity = smoothstep(8.0, 30.0, params.heightVariation());
            regionalMassif = clamp01(regionalMassif + biomeAffinity * 0.22 * oceanMask * macroEnvelope);
        }

        // 3. Gradual foothills, broad massif bulk, connected ridges, peaks, passes, and valleys
        if (regionalMassif > 0.001) {
            double foothills = smoothstep(0.01, 0.50, regionalMassif) * foothillsAmp;
            double massifCore = smoothstep(0.16, 0.90, regionalMassif);
            double massifBulk = Math.pow(massifCore, 1.38) * massifBulkAmp;

            double ridgeLift = 0.0;
            double valleyDepth = 0.0;
            if (massifCore > 0.001) {
                // Mountain passes (cross-range saddles)
                double passRaw = Math.abs(passNoise.noise2D(u * 0.0015 - 83.1, v * 0.0015 + 41.7));
                double passDip = 1.0 - smoothstep(0.0, 0.25, passRaw);
                double passMultiplier = 1.0 - passDip * 0.58;

                // Multi-scale connected ridgelines, branching spurs, and craggy alpine sub-ribs
                double r1 = Math.pow(clamp01(1.0 - smoothAbs(ridgePrimaryNoise.noise2D(u * 0.00155 + 5.7, v * 0.00155 - 11.3), 0.028)), 1.55);
                double r2 = Math.pow(clamp01(1.0 - smoothAbs(ridgeSpurNoise.noise2D((u + 71.0) * 0.0034, (v - 43.0) * 0.0034), 0.036)), 1.45);
                double r3 = Math.pow(clamp01(1.0 - smoothAbs(ridgeCragNoise.noise2D((u - 37.0) * 0.0068, (v + 89.0) * 0.0068), 0.050)), 1.35);
                double peakMod = 0.62 + 0.78 * clamp01(peakIrregularityNoise.noise2D(u * 0.0028, v * 0.0028) * 0.5 + 0.5);
                double cragDetail = detailNoise.noise2D(u * 0.022 + 19.0, v * 0.022 - 31.0) * 5.0;

                ridgeLift = massifCore * (passMultiplier * peakMod * (r1 * ridgePrimaryAmp + r2 * ridgeSpurAmp + r3 * ridgeCragAmp) + cragDetail);

                // U-shaped glacial valleys and interior basins
                double vRaw = Math.abs(valleyNoise.noise2D((u - 113.0) * 0.00145, (v + 67.0) * 0.00145));
                double valleyMask = 1.0 - smoothstep(0.0, 0.30, vRaw);
                valleyDepth = valleyMask * valleyMask * smoothstep(0.18, 0.76, regionalMassif) * valleyAmp;
            }

            height += foothills + massifBulk + ridgeLift - valleyDepth;
        }

        // 4. Deterministic interior winding rivers (bypassed on V7 hydrology worlds)
        double edgeDist = bounds.isBounded() ? bounds.distanceToEdge(wx, wz) : Double.MAX_VALUE;
        if (!hydrologyV7 && height < 110.0 && regionalMassif < 0.36 && edgeDist > 60.0) {
            double riverEdgeMask = bounds.isBounded() ? smoothstep(60.0, 200.0, edgeDist) : 1.0;
            double riverElevMask = 1.0 - smoothstep(72.0, 110.0, height);
            double riverMassifMask = 1.0 - smoothstep(0.08, 0.36, regionalMassif);
            double riverStrength = riverEdgeMask * riverElevMask * riverMassifMask;

            if (riverStrength > 0.001) {
                double ru = wx + riverWarpX.noise2D(wx * 0.00080 + 31.0, wz * 0.00080 - 17.0) * 85.0;
                double rv = wz + riverWarpZ.noise2D(wx * 0.00080 - 23.0, wz * 0.00080 + 41.0) * 85.0;

                double rA = Math.abs(riverFieldA.noise2D(ru * 0.00072, rv * 0.00072));
                double rB = Math.abs(riverFieldB.noise2D(ru * 0.00102 + 57.0, rv * 0.00102 - 39.0));
                double rDist = Math.min(rA, rB * 1.12);

                double widthMod = 0.85 + 0.30 * riverWidthNoise.noise2D(wx * 0.0022, wz * 0.0022);
                double channelThreshold = 0.028 * widthMod;
                double bankThreshold = 0.088 * widthMod;

                if (rDist < bankThreshold) {
                    double bankTarget = TerrainGenerator.SEA_LEVEL + 2.5;
                    if (rDist < channelThreshold) {
                        double bedTarget = TerrainGenerator.SEA_LEVEL - 5.5;
                        double t = 1.0 - (rDist / channelThreshold);
                        double uShape = t * t * (3.0 - 2.0 * t);
                        double targetY = lerp(bankTarget, bedTarget, uShape);
                        height = lerp(height, Math.min(height, targetY), riverStrength);
                    } else {
                        double t = 1.0 - ((rDist - channelThreshold) / (bankThreshold - channelThreshold));
                        double bankSmooth = t * t * (3.0 - 2.0 * t);
                        double targetY = lerp(height, Math.min(height, bankTarget), bankSmooth * 0.88);
                        height = lerp(height, targetY, riverStrength);
                    }
                }
            }
        }

        // 5. Smooth world-boundary elevation shaping (prevents breaches and clipped plateaus)
        if (bounds.isBounded() && edgeDist < BOUNDARY_TRANSITION_WIDTH) {
            double t = smoothstep(BOUNDARY_TRANSITION_WIDTH, 0.0, edgeDist);
            double bFbm = boundaryFbmNoise.noise2D(wx * 0.0024, wz * 0.0024);
            double bRidge = 1.0 - smoothAbs(boundaryRidgeNoise.noise2D(wx * 0.0034 + 19.0, wz * 0.0034 - 27.0), 0.07);
            double edgeTarget = 98.0 + bFbm * 28.0 + Math.pow(clamp01(bRidge), 1.4) * 32.0;
            height = lerp(height, edgeTarget, t * 0.82) + t * 14.0;
        }

        // 6. Smooth asymptotic upper-peak compression (eliminates flat clipped summit plateaus)
        if (height > SOFT_CEILING_START) {
            height = SOFT_CEILING_START + SOFT_CEILING_SPAN * Math.tanh((height - SOFT_CEILING_START) / SOFT_CEILING_SPAN);
        }

        return height;
    }

    /**
     * Samples a detailed breakdown of V3 terrain components at (wx, wz) for verification and captures.
     */
    public SampleDetail sampleDetail(int wx, int wz, BiomeSampler.BlendedTerrainParams params, ClimateParameters climate) {
        double rawBase = params.baseHeight();
        double baseHeight = (rawBase <= 70.0) ? rawBase : 70.0 + (rawBase - 70.0) * 0.45;
        if (hybridV5 && rawBase < coastalLiftStartY) {
            baseHeight += coastalLiftAmp * smoothstep(coastalLiftStartY, coastalLiftEndY, rawBase);
        }
        double cappedVar = Math.min(params.heightVariation(), 14.0);
        double cappedRough = Math.min(params.roughness(), 2.0);
        double height = baseHeight
            + continentNoise.noise2D(wx * 0.0022, wz * 0.0022) * (cappedVar * 0.85)
            + detailNoise.noise2D(wx * 0.011, wz * 0.011) * (2.0 + cappedRough * 0.9);

        double u = wx + rangeWarpX.noise2D(wx * 0.00075, wz * 0.00075) * 95.0;
        double v = wz + rangeWarpZ.noise2D(wx * 0.00075, wz * 0.00075) * 95.0;
        double macroEnvelope = smoothstep(macroLow, macroHigh, rangeMacroNoise.noise2D(u * 0.00080, v * 0.00080));
        double oceanMask = smoothstep(oceanMaskLow, oceanMaskHigh, climate.continentalness());

        double regionalMassif = 0.0;
        if (macroEnvelope > 0.001 && oceanMask > 0.001) {
            double spineRidge = smoothstep(0.16, 0.92, 1.0 - smoothAbs(rangeSpineNoise.noise2D(u * 0.00090 + 17.3, v * 0.00090 - 29.7), 0.06));
            regionalMassif = macroEnvelope * (0.50 + 0.50 * spineRidge) * oceanMask;
            double biomeAffinity = smoothstep(8.0, 30.0, params.heightVariation());
            regionalMassif = clamp01(regionalMassif + biomeAffinity * 0.22 * oceanMask * macroEnvelope);
        }

        double foothills = 0.0;
        double massifBulk = 0.0;
        double ridgeLift = 0.0;
        double valleyDepth = 0.0;
        double passMultiplier = 1.0;

        if (regionalMassif > 0.001) {
            foothills = smoothstep(0.01, 0.50, regionalMassif) * foothillsAmp;
            double massifCore = smoothstep(0.16, 0.90, regionalMassif);
            massifBulk = Math.pow(massifCore, 1.38) * massifBulkAmp;

            if (massifCore > 0.001) {
                double passRaw = Math.abs(passNoise.noise2D(u * 0.0015 - 83.1, v * 0.0015 + 41.7));
                double passDip = 1.0 - smoothstep(0.0, 0.25, passRaw);
                passMultiplier = 1.0 - passDip * 0.58;

                double r1 = Math.pow(clamp01(1.0 - smoothAbs(ridgePrimaryNoise.noise2D(u * 0.00155 + 5.7, v * 0.00155 - 11.3), 0.028)), 1.55);
                double r2 = Math.pow(clamp01(1.0 - smoothAbs(ridgeSpurNoise.noise2D((u + 71.0) * 0.0034, (v - 43.0) * 0.0034), 0.036)), 1.45);
                double r3 = Math.pow(clamp01(1.0 - smoothAbs(ridgeCragNoise.noise2D((u - 37.0) * 0.0068, (v + 89.0) * 0.0068), 0.050)), 1.35);
                double peakMod = 0.62 + 0.78 * clamp01(peakIrregularityNoise.noise2D(u * 0.0028, v * 0.0028) * 0.5 + 0.5);
                double cragDetail = detailNoise.noise2D(u * 0.022 + 19.0, v * 0.022 - 31.0) * 5.0;
                ridgeLift = massifCore * (passMultiplier * peakMod * (r1 * ridgePrimaryAmp + r2 * ridgeSpurAmp + r3 * ridgeCragAmp) + cragDetail);

                double vRaw = Math.abs(valleyNoise.noise2D((u - 113.0) * 0.00145, (v + 67.0) * 0.00145));
                double valleyMask = 1.0 - smoothstep(0.0, 0.30, vRaw);
                valleyDepth = valleyMask * valleyMask * smoothstep(0.18, 0.76, regionalMassif) * valleyAmp;
            }
            height += foothills + massifBulk + ridgeLift - valleyDepth;
        }

        double preRiverRaw = height;
        double edgeDist = bounds.isBounded() ? bounds.distanceToEdge(wx, wz) : Double.MAX_VALUE;
        double riverDist = Double.POSITIVE_INFINITY;
        double riverStrength = 0.0;
        boolean insideRiverChannel = false;

        if (!hydrologyV7 && height < 110.0 && regionalMassif < 0.36 && edgeDist > 60.0) {
            double riverEdgeMask = bounds.isBounded() ? smoothstep(60.0, 200.0, edgeDist) : 1.0;
            double riverElevMask = 1.0 - smoothstep(72.0, 110.0, height);
            double riverMassifMask = 1.0 - smoothstep(0.08, 0.36, regionalMassif);
            riverStrength = riverEdgeMask * riverElevMask * riverMassifMask;

            if (riverStrength > 0.001) {
                double ru = wx + riverWarpX.noise2D(wx * 0.00080 + 31.0, wz * 0.00080 - 17.0) * 85.0;
                double rv = wz + riverWarpZ.noise2D(wx * 0.00080 - 23.0, wz * 0.00080 + 41.0) * 85.0;
                double rA = Math.abs(riverFieldA.noise2D(ru * 0.00072, rv * 0.00072));
                double rB = Math.abs(riverFieldB.noise2D(ru * 0.00102 + 57.0, rv * 0.00102 - 39.0));
                riverDist = Math.min(rA, rB * 1.12);

                double widthMod = 0.85 + 0.30 * riverWidthNoise.noise2D(wx * 0.0022, wz * 0.0022);
                double channelThreshold = 0.028 * widthMod;
                double bankThreshold = 0.088 * widthMod;

                if (riverDist < bankThreshold) {
                    double bankTarget = TerrainGenerator.SEA_LEVEL + 2.5;
                    if (riverDist < channelThreshold) {
                        insideRiverChannel = true;
                        double bedTarget = TerrainGenerator.SEA_LEVEL - 5.5;
                        double t = 1.0 - (riverDist / channelThreshold);
                        double uShape = t * t * (3.0 - 2.0 * t);
                        double targetY = lerp(bankTarget, bedTarget, uShape);
                        height = lerp(height, Math.min(height, targetY), riverStrength);
                    } else {
                        double t = 1.0 - ((riverDist - channelThreshold) / (bankThreshold - channelThreshold));
                        double bankSmooth = t * t * (3.0 - 2.0 * t);
                        double targetY = lerp(height, Math.min(height, bankTarget), bankSmooth * 0.88);
                        height = lerp(height, targetY, riverStrength);
                    }
                }
            }
        }

        if (bounds.isBounded() && edgeDist < BOUNDARY_TRANSITION_WIDTH) {
            double t = smoothstep(BOUNDARY_TRANSITION_WIDTH, 0.0, edgeDist);
            double bFbm = boundaryFbmNoise.noise2D(wx * 0.0024, wz * 0.0024);
            double bRidge = 1.0 - smoothAbs(boundaryRidgeNoise.noise2D(wx * 0.0034 + 19.0, wz * 0.0034 - 27.0), 0.07);
            double edgeTarget = 98.0 + bFbm * 28.0 + Math.pow(clamp01(bRidge), 1.4) * 32.0;
            height = lerp(height, edgeTarget, t * 0.82) + t * 14.0;
            preRiverRaw = lerp(preRiverRaw, edgeTarget, t * 0.82) + t * 14.0;
        }

        if (height > SOFT_CEILING_START) {
            height = SOFT_CEILING_START + SOFT_CEILING_SPAN * Math.tanh((height - SOFT_CEILING_START) / SOFT_CEILING_SPAN);
        }
        if (preRiverRaw > SOFT_CEILING_START) {
            preRiverRaw = SOFT_CEILING_START + SOFT_CEILING_SPAN * Math.tanh((preRiverRaw - SOFT_CEILING_START) / SOFT_CEILING_SPAN);
        }

        return new SampleDetail(
            Math.clamp(height, MIN_HEIGHT, MAX_HEIGHT),
            Math.clamp(preRiverRaw, MIN_HEIGHT, MAX_HEIGHT),
            regionalMassif, foothills, massifBulk, ridgeLift, valleyDepth, passMultiplier,
            riverDist, riverStrength, insideRiverChannel
        );
    }

    /**
     * Clamps a post-modifier height into the engine's vertical terrain bounds.
     */
    public static int clampHeight(double height) {
        return Math.clamp((int) Math.round(height), (int) MIN_HEIGHT, (int) MAX_HEIGHT);
    }

    /**
     * C^1-smooth approximation of |x| so ridgeline crests remain bold without 1-block spikes.
     */
    private static double smoothAbs(double x, double epsilon) {
        return Math.sqrt(x * x + epsilon * epsilon) - epsilon;
    }

    private static double smoothstep(double edge0, double edge1, double x) {
        double t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0 - 2.0 * t);
    }

    private static double clamp01(double v) {
        if (v < 0.0) return 0.0;
        if (v > 1.0) return 1.0;
        return v;
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}

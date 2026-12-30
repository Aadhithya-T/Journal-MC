package com.mcjournal;

import java.util.*;
import com.mcjournal.block.BlockProperties;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.Blocks;
import com.mcjournal.block.property.Axis;
import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.biome.ClimateSampler;
import com.mcjournal.world.structure.StructurePlacementManager;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.terrain.FloraEcologyModel;
import com.mcjournal.world.terrain.GeographyBiomeV6Config;
import com.mcjournal.world.terrain.HybridTerrainV5Config;
import com.mcjournal.world.terrain.RegionalTerrainV3;
import com.mcjournal.world.terrain.TerrainModifierPipeline;
import com.mcjournal.world.terrain.WorldGeographyField;
import com.mcjournal.world.terrain.WorldHydrologyField;

/**
 * Scalable, deterministic procedural terrain generator for the finite 2500x2500x256 world.
 * Incorporates:
 * - Deterministic climate sampling (temperature, moisture, continentalness)
 * - Extensible Biome architecture (<= 10 biomes) with continuous height blending
 * - Natural world boundary terrain shaping (WorldBounds.EdgeZone)
 * - Deterministic modifier pipeline for hybrid procedural/authored terrain
 * - 3D cave carving, mineral ore veins, and foliage placement
 * - Strict partial edge chunk isolation
 */
public class TerrainGenerator {
    public static final int SEA_LEVEL = 62; // Minecraft 1.17 Standard Sea Level
    public static final int BASE_GROUND_LEVEL = 64; // Minecraft 1.17 Plains Ground Level
    /** World-space jittered grid cell size (blocks) for V2 cross-chunk tree anchor scanning. */
    public static final int TREE_CELL_SIZE = 7;
    /** Maximum horizontal reach (blocks) of any V2 tree branch/canopy from its trunk anchor. */
    public static final int MAX_TREE_RADIUS = 6;

    private static final int TREE_PRIORITY_SOIL = 0;
    private static final int TREE_PRIORITY_LEAF = 1;
    private static final int TREE_PRIORITY_LOG = 2;
    private static final int TREE_PRIORITY_SOIL_V4 = 3;
    private static final int HEIGHT_CACHE_PADDING = MAX_TREE_RADIUS + 1;
    private static final int HEIGHT_CACHE_SPAN = Chunk.SIZE + HEIGHT_CACHE_PADDING * 2;
    private static final int UNSET_HEIGHT = Integer.MIN_VALUE;

    /**
     * Per-chunk, zero-contention height cache used during V3 chunk generation.
     * Caches chunk interior heights [0..15, 0..15] and lazily memoizes neighbor halo heights
     * queried by cross-chunk tree slope checks and Dark Oak footprint checks.
     */
    private final class ChunkHeightCache {
        private final int originX;
        private final int originZ;
        private final int[] heights;

        ChunkHeightCache(int cx, int cz) {
            this.originX = cx * Chunk.SIZE - HEIGHT_CACHE_PADDING;
            this.originZ = cz * Chunk.SIZE - HEIGHT_CACHE_PADDING;
            this.heights = new int[HEIGHT_CACHE_SPAN * HEIGHT_CACHE_SPAN];
            Arrays.fill(this.heights, UNSET_HEIGHT);
        }

        void set(int wx, int wz, int height) {
            int ix = wx - originX;
            int iz = wz - originZ;
            if (ix >= 0 && ix < HEIGHT_CACHE_SPAN && iz >= 0 && iz < HEIGHT_CACHE_SPAN) {
                heights[iz * HEIGHT_CACHE_SPAN + ix] = height;
            }
        }

        int get(int wx, int wz) {
            int ix = wx - originX;
            int iz = wz - originZ;
            if (ix >= 0 && ix < HEIGHT_CACHE_SPAN && iz >= 0 && iz < HEIGHT_CACHE_SPAN) {
                int idx = iz * HEIGHT_CACHE_SPAN + ix;
                int cached = heights[idx];
                if (cached != UNSET_HEIGHT) {
                    return cached;
                }
                int computed = computeHeight(wx, wz);
                heights[idx] = computed;
                return computed;
            }
            return computeHeight(wx, wz);
        }
    }

    private final long seed;
    private final int generationVersion;
    private final NoiseConfig noiseConfig;
    private final NoiseConfig surfaceNoiseConfig;
    private final NoiseConfig undergroundNoiseConfig;
    private final WorldBounds bounds;
    private final BiomeRegistry biomeRegistry;
    private final ClimateSampler climateSampler;
    private final BiomeSampler biomeSampler;
    private final TerrainModifierPipeline modifierPipeline;
    private final StructurePlacementManager structureManager;
    private final RegionalTerrainV3 regionalTerrainV3;
    private final boolean ecologyV4;
    private final boolean hybridV5;
    private final boolean geographyV6;
    private final boolean hydrologyV7;
    private final GeographyBiomeV6Config geographyV6Config;
    private final WorldGeographyField geographyField;
    private final WorldHydrologyField hydrologyField;
    private final HybridTerrainV5Config hybridV5Config;
    private final FloraEcologyModel floraEcologyModel;

    // Multi-octave terrain and feature noise generators
    private final NoiseGenerator baseNoise;
    private final NoiseGenerator detailNoise;
    private final NoiseGenerator mountainNoise;
    private final NoiseGenerator boundaryNoise;
    private final NoiseGenerator caveNoise1;
    private final NoiseGenerator caveNoise2;
    private final NoiseGenerator veinNoise1;
    private final NoiseGenerator veinNoise2;

    private static final int ID_AIR = Blocks.AIR.getDefaultState().getStateId();
    private static final int ID_BEDROCK = Blocks.BEDROCK.getDefaultState().getStateId();
    private static final int ID_STONE = Blocks.STONE.getDefaultState().getStateId();
    private static final int ID_DIRT = Blocks.DIRT.getDefaultState().getStateId();
    private static final int ID_GRASS = Blocks.GRASS.getDefaultState().getStateId();
    private static final int ID_SAND = Blocks.SAND.getDefaultState().getStateId();
    private static final int ID_WATER = Blocks.WATER.getDefaultState().getStateId();
    private static final int ID_COBBLESTONE = Blocks.COBBLESTONE.getDefaultState().getStateId();
    private static final int ID_POPPY = Blocks.POPPY.getDefaultState().getStateId();
    private static final int ID_DANDELION = Blocks.DANDELION.getDefaultState().getStateId();
    private static final int ID_TALL_GRASS = Blocks.TALL_GRASS.getDefaultState().getStateId();
    private static final int ID_FERN = Blocks.FERN.getDefaultState().getStateId();
    private static final int ID_CORNFLOWER = Blocks.CORNFLOWER.getDefaultState().getStateId();
    private static final int ID_OXEYE_DAISY = Blocks.OXEYE_DAISY.getDefaultState().getStateId();
    private static final int ID_DEAD_BUSH = Blocks.DEAD_BUSH.getDefaultState().getStateId();
    private static final int ID_GRAVEL = Blocks.GRAVEL.getDefaultState().getStateId();
    private static final int ID_ANDESITE = Blocks.ANDESITE.getDefaultState().getStateId();
    private static final int ID_DIORITE = Blocks.DIORITE.getDefaultState().getStateId();
    private static final int ID_OAK_LOG = Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y).getStateId();
    private static final int ID_OAK_LOG_X = Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.X).getStateId();
    private static final int ID_OAK_LOG_Z = Blocks.OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z).getStateId();
    private static final int ID_OAK_LEAVES = Blocks.OAK_LEAVES.getDefaultState().getStateId();
    private static final int ID_BIRCH_LOG = Blocks.BIRCH_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y).getStateId();
    private static final int ID_BIRCH_LEAVES = Blocks.BIRCH_LEAVES.getDefaultState().getStateId();
    private static final int ID_SPRUCE_LOG = Blocks.SPRUCE_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y).getStateId();
    private static final int ID_SPRUCE_LEAVES = Blocks.SPRUCE_LEAVES.getDefaultState().getStateId();
    private static final int ID_DARK_OAK_LOG = Blocks.DARK_OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Y).getStateId();
    private static final int ID_DARK_OAK_LOG_X = Blocks.DARK_OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.X).getStateId();
    private static final int ID_DARK_OAK_LOG_Z = Blocks.DARK_OAK_LOG.getDefaultState().with(BlockProperties.AXIS, Axis.Z).getStateId();
    private static final int ID_DARK_OAK_LEAVES = Blocks.DARK_OAK_LEAVES.getDefaultState().getStateId();
    private static final int ID_SNOW = Blocks.SNOW.getDefaultState().getStateId();
    private static final int ID_PACKED_ICE = Blocks.PACKED_ICE.getDefaultState().getStateId();
    private static final int ID_MOSS_BLOCK = Blocks.MOSS_BLOCK.getDefaultState().getStateId();
    private static final int ID_COARSE_DIRT = Blocks.COARSE_DIRT.getDefaultState().getStateId();

    public enum TreeType {
        OAK,
        BIRCH,
        DARK_OAK,
        SPRUCE;

        public Biome.TreeSpecies toBiomeSpecies() {
            return switch (this) {
                case OAK -> Biome.TreeSpecies.OAK;
                case BIRCH -> Biome.TreeSpecies.BIRCH;
                case DARK_OAK -> Biome.TreeSpecies.DARK_OAK;
                case SPRUCE -> Biome.TreeSpecies.SPRUCE;
            };
        }

        public static TreeType fromBiomeSpecies(Biome.TreeSpecies species) {
            if (species == null) return null;
            return switch (species) {
                case OAK -> OAK;
                case BIRCH -> BIRCH;
                case DARK_OAK -> DARK_OAK;
                case SPRUCE -> SPRUCE;
            };
        }
    }

    public TerrainGenerator(long seed) {
        this(seed, WorldBounds.DEFAULT, null, TerrainModifierPipeline.empty(), new StructureRegistry());
    }

    public TerrainGenerator(long seed, WorldBounds bounds) {
        this(seed, bounds, null, TerrainModifierPipeline.empty(), new StructureRegistry());
    }

    public TerrainGenerator(long seed, WorldBounds bounds, BiomeRegistry biomeRegistry, TerrainModifierPipeline pipeline) {
        this(seed, bounds, biomeRegistry, pipeline, new StructureRegistry());
    }

    public TerrainGenerator(long seed, WorldBounds bounds, BiomeRegistry biomeRegistry,
                            TerrainModifierPipeline pipeline, StructureRegistry structureRegistry) {
        this(seed, bounds, biomeRegistry, pipeline, structureRegistry, null, null);
    }

    public TerrainGenerator(long seed, WorldBounds bounds, BiomeRegistry biomeRegistry,
                            TerrainModifierPipeline pipeline, StructureRegistry structureRegistry,
                            NoiseConfig noiseConfig) {
        this(seed, bounds, biomeRegistry, pipeline, structureRegistry, noiseConfig, noiseConfig);
    }

    /**
     * Full configuration constructor supporting independent surface and underground noise layers.
     * For V1/V2, null configs default to {@link NoiseConfig#DEFAULT} (frozen Simplex parity).
     * For V3, null configs default to FastNoise Lite surface/underground profiles.
     */
    public TerrainGenerator(long seed, WorldBounds bounds, BiomeRegistry biomeRegistry,
                            TerrainModifierPipeline pipeline, StructureRegistry structureRegistry,
                            NoiseConfig surfaceNoiseConfig, NoiseConfig undergroundNoiseConfig) {
        this.seed = seed;
        this.bounds = (bounds != null) ? bounds : WorldBounds.DEFAULT;
        this.generationVersion = this.bounds.getConfig().generationVersion();
        boolean isV3 = this.generationVersion >= WorldConfiguration.TERRAIN_GENERATION_VERSION;

        this.surfaceNoiseConfig = (surfaceNoiseConfig != null)
            ? surfaceNoiseConfig
            : (isV3 ? RegionalTerrainV3.defaultSurfaceNoiseConfig() : NoiseConfig.DEFAULT);
        this.undergroundNoiseConfig = (undergroundNoiseConfig != null)
            ? undergroundNoiseConfig
            : (isV3 ? RegionalTerrainV3.defaultUndergroundNoiseConfig() : NoiseConfig.DEFAULT);
        this.noiseConfig = this.surfaceNoiseConfig;

        this.biomeRegistry = (biomeRegistry != null)
            ? biomeRegistry
            : (isV3 ? BiomeRegistry.createV3Registry() : BiomeRegistry.createDefaultRegistry());
        this.hybridV5 = this.generationVersion >= WorldConfiguration.HYBRID_TERRAIN_GENERATION_VERSION;
        this.hybridV5Config = this.hybridV5 ? HybridTerrainV5Config.CAL_FINAL_UPL : null;
        this.geographyV6 = this.generationVersion >= WorldConfiguration.GEOGRAPHY_BIOME_GENERATION_VERSION;
        this.hydrologyV7 = this.generationVersion >= WorldConfiguration.HYDROLOGY_GENERATION_VERSION;
        this.geographyV6Config = this.geographyV6 ? GeographyBiomeV6Config.DEFAULT : null;
        this.climateSampler = new ClimateSampler(
            seed, this.surfaceNoiseConfig, this.hybridV5 ? this.hybridV5Config.climate() : null
        );
        this.biomeSampler = new BiomeSampler(
            this.biomeRegistry, this.climateSampler, this.hybridV5Config, this.geographyV6Config
        );
        this.modifierPipeline = (pipeline != null) ? pipeline : TerrainModifierPipeline.empty();
        if (this.geographyV6) {
            this.modifierPipeline.freeze();
        }
        StructureRegistry structReg = (structureRegistry != null) ? structureRegistry : new StructureRegistry();
        this.structureManager = new StructurePlacementManager(seed, this.bounds, this, structReg);
        this.regionalTerrainV3 = isV3
            ? new RegionalTerrainV3(seed, this.bounds, this.surfaceNoiseConfig,
                this.hybridV5 ? this.hybridV5Config.terrain() : null, this.hydrologyV7)
            : null;
        this.ecologyV4 = this.generationVersion >= WorldConfiguration.ECOLOGY_GENERATION_VERSION;
        this.floraEcologyModel = this.ecologyV4
            ? new FloraEcologyModel(seed, this.surfaceNoiseConfig, FloraEcologyModel.EcologyParameters.DEFAULT)
            : null;
        this.geographyField = this.geographyV6
            ? WorldGeographyField.build(this.bounds, this.climateSampler, this.biomeSampler,
                this.regionalTerrainV3, this.modifierPipeline)
            : null;
        this.hydrologyField = this.hydrologyV7
            ? WorldHydrologyField.buildFullV7(
                this.geographyField,
                this.climateSampler,
                this::computeBaseHeightV7,
                this::isStaticMoorForHydrologyV7
            )
            : null;

        this.baseNoise = this.surfaceNoiseConfig.createGenerator(seed);
        this.detailNoise = this.surfaceNoiseConfig.createGenerator(seed + 1337L);
        this.mountainNoise = this.surfaceNoiseConfig.createGenerator(seed + 9999L);
        this.boundaryNoise = this.surfaceNoiseConfig.createGenerator(seed + 5555L);
        this.caveNoise1 = this.undergroundNoiseConfig.createGenerator(seed + 4242L);
        this.caveNoise2 = this.undergroundNoiseConfig.createGenerator(seed + 8484L);
        this.veinNoise1 = this.undergroundNoiseConfig.createGenerator(seed + 1337L);
        this.veinNoise2 = this.undergroundNoiseConfig.createGenerator(seed + 7117L);
    }

    public long getSeed() {
        return seed;
    }

    public int getGenerationVersion() {
        return generationVersion;
    }

    public NoiseConfig getNoiseConfig() {
        return noiseConfig;
    }

    public NoiseConfig getSurfaceNoiseConfig() {
        return surfaceNoiseConfig;
    }

    public NoiseConfig getUndergroundNoiseConfig() {
        return undergroundNoiseConfig;
    }

    public RegionalTerrainV3 getRegionalTerrainV3() {
        return regionalTerrainV3;
    }

    public FloraEcologyModel getFloraEcologyModel() {
        return floraEcologyModel;
    }

    public HybridTerrainV5Config getHybridTerrainV5Config() {
        return hybridV5Config;
    }

    public boolean isGeographyV6() {
        return geographyV6;
    }

    public boolean isHydrologyV7() {
        return hydrologyV7;
    }

    public GeographyBiomeV6Config getGeographyV6Config() {
        return geographyV6Config;
    }

    public WorldGeographyField getGeographyField() {
        return geographyField;
    }

    public WorldHydrologyField getHydrologyField() {
        return hydrologyField;
    }

    /**
     * Authoritative V7 block-level water &amp; final-terrain sample at {@code (wx, wz)}.
     * Throws {@link IllegalStateException} on V1-V6 worlds so frozen paths never query hydrology.
     */
    public WorldHydrologyField.WaterSample sampleWaterAt(int wx, int wz) {
        if (!hydrologyV7) {
            throw new IllegalStateException("sampleWaterAt() is only valid on V7 worlds");
        }
        int baseYInt = computeBaseHeightV7(wx, wz);
        WorldHydrologyField.RawWaterQuery raw = hydrologyField.queryRawWater(wx, wz, baseYInt);
        int finalTerrainY = computeFinalTerrainYV7(baseYInt, raw);
        boolean isWetted = raw.kind() != WorldHydrologyField.WaterBodyKind.NONE
            && raw.waterSurfaceY() != WorldHydrologyField.RawWaterQuery.NO_WATER;
        int depth = isWetted ? (raw.waterSurfaceY() - finalTerrainY) : 0;
        return new WorldHydrologyField.WaterSample(
            raw.kind(), raw.bodyId(), raw.segmentId(), raw.waterSurfaceY(),
            baseYInt, finalTerrainY, depth, raw.bankHeightY(), isWetted
        );
    }

    /**
     * Authoritative V7 local water surface elevation at {@code (wx, wz)}, or
     * {@link WorldHydrologyField.RawWaterQuery#NO_WATER} when dry (even if {@code terrainY <= 62}).
     */
    public int getWaterSurfaceY(int wx, int wz) {
        return sampleWaterAt(wx, wz).waterSurfaceY();
    }

    private int computeBaseHeightV7(int wx, int wz) {
        ClimateParameters climate = climateSampler.sample(wx, wz);
        BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
        double height = regionalTerrainV3.computeRawHeight(wx, wz, params, climate);
        height = modifierPipeline.applyHeightModifiers(wx, wz, height);
        return RegionalTerrainV3.clampHeight(height);
    }

    private static int computeFinalTerrainYV7(int baseYInt, WorldHydrologyField.RawWaterQuery raw) {
        boolean isWetted = raw.kind() != WorldHydrologyField.WaterBodyKind.NONE
            && raw.waterSurfaceY() != WorldHydrologyField.RawWaterQuery.NO_WATER;
        if (isWetted) {
            int maxBed = raw.waterSurfaceY() - 1;
            int target = (raw.kind() == WorldHydrologyField.WaterBodyKind.RIVER
                    || raw.kind() == WorldHydrologyField.WaterBodyKind.WETLAND_POOL)
                ? raw.hydroBedTargetY()
                : baseYInt;
            return Math.clamp(Math.min(target, maxBed), WorldHydrologyField.MIN_TERRAIN_Y, WorldHydrologyField.MAX_TERRAIN_Y);
        }
        return Math.clamp(raw.bankHeightY(), WorldHydrologyField.MIN_TERRAIN_Y, WorldHydrologyField.MAX_TERRAIN_Y);
    }

    private boolean isStaticMoorForHydrologyV7(int wx, int wz) {
        ClimateParameters climate = climateSampler.sample(wx, wz);
        BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
        RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(wx, wz, params, climate);
        int baseIdx = resolveV6BaseIndex(wx, wz, detail, climate);
        return "static_moor".equals(finalizeV6Biome(wx, wz, baseIdx, null).getId());
    }

    /**
     * Computes V6 softmax visual blending weights aligned identically with {@link #resolveBiomeAt(int, int)}
     * (including near-ties and validated {@code TerrainModifier.modifyBiome()} overrides).
     */
    public void sampleBiomeVisualWeights(int wx, int wz, float[] outWeights) {
        if (!geographyV6) {
            throw new IllegalStateException("sampleBiomeVisualWeights() is only valid on V6 worlds");
        }
        ClimateParameters climate = climateSampler.sample(wx, wz);
        BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
        RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(wx, wz, params, climate);
        double preRiverY = Math.clamp(
            modifierPipeline.applyHeightModifiers(wx, wz, detail.preRiverRawHeight()), 40.0, 245.0
        );
        WorldGeographyField.GeographySample geo = geographyField.sample(wx, wz);
        double[] scores = new double[10];
        biomeSampler.evaluateV6Scores(preRiverY, detail.regionalMassif(), climate, geo, scores);
        int baseIdx = BiomeSampler.selectMinScoreIndex(scores);
        BiomeSampler.scoresToSoftmaxWeights(scores, baseIdx, geographyV6Config.tau(), outWeights);
        finalizeV6Biome(wx, wz, baseIdx, outWeights);
    }

    /**
     * Validates biome-modifier output and aligns visual weights on override so
     * {@code argmaxFirst(outWeights) == finalBiome} is guaranteed.
     */
    private Biome finalizeV6Biome(int wx, int wz, int baseIdx, float[] outWeights) {
        Biome baseBiome = biomeSampler.getV6BiomeAt(baseIdx);
        Biome finalBiome = modifierPipeline.applyBiomeModifiers(wx, wz, baseBiome);
        if (finalBiome == null) {
            throw new IllegalStateException("TerrainModifier returned null biome at (" + wx + ", " + wz + ")");
        }
        int finalIdx = biomeSampler.indexOf(finalBiome);
        if (finalIdx < 0 || finalBiome != biomeSampler.getV6BiomeAt(finalIdx)) {
            throw new IllegalStateException(
                "TerrainModifier returned non-registered biome instance '" + finalBiome.getId()
                    + "' at (" + wx + ", " + wz + "); must return a canonical BiomeRegistry instance"
            );
        }
        if (outWeights != null && finalIdx != baseIdx) {
            for (int i = 0; i < outWeights.length; i++) {
                outWeights[i] = outWeights[i] * 0.15f + (i == finalIdx ? 0.85f : 0.0f);
            }
        }
        return finalBiome;
    }

    private int resolveV6BaseIndex(int wx, int wz, RegionalTerrainV3.SampleDetail detail, ClimateParameters climate) {
        double preRiverY = Math.clamp(
            modifierPipeline.applyHeightModifiers(wx, wz, detail.preRiverRawHeight()), 40.0, 245.0
        );
        WorldGeographyField.GeographySample geo = geographyField.sample(wx, wz);
        double[] scores = new double[10];
        biomeSampler.evaluateV6Scores(preRiverY, detail.regionalMassif(), climate, geo, scores);
        return BiomeSampler.selectMinScoreIndex(scores);
    }

    private Biome resolveEcologyBiome(int wx, int wz, RegionalTerrainV3.SampleDetail detail,
                                      int postSurfaceY, ClimateParameters climate) {
        if (geographyV6) {
            return biomeSampler.getV6BiomeAt(resolveV6BaseIndex(wx, wz, detail, climate));
        }
        if (hybridV5) {
            int preRiverY = RegionalTerrainV3.clampHeight(
                modifierPipeline.applyHeightModifiers(wx, wz, detail.preRiverRawHeight())
            );
            return biomeSampler.getBiomeV5(wx, wz, preRiverY, detail.regionalMassif(), climate);
        }
        return biomeSampler.getBiomeV3(wx, wz, postSurfaceY, detail.regionalMassif(), climate);
    }

    /**
     * Returns detailed V3 elevation component breakdown at (wx, wz), or {@code null} for V1/V2 worlds.
     */
    public RegionalTerrainV3.SampleDetail sampleDetailV3(int wx, int wz) {
        if (regionalTerrainV3 == null) {
            return null;
        }
        ClimateParameters climate = climateSampler.sample(wx, wz);
        BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
        return regionalTerrainV3.sampleDetail(wx, wz, params, climate);
    }

    public WorldBounds getWorldBounds() {
        return bounds;
    }

    public BiomeRegistry getBiomeRegistry() {
        return biomeRegistry;
    }

    public ClimateSampler getClimateSampler() {
        return climateSampler;
    }

    public BiomeSampler getBiomeSampler() {
        return biomeSampler;
    }

    public TerrainModifierPipeline getModifierPipeline() {
        return modifierPipeline;
    }

    public StructurePlacementManager getStructureManager() {
        return structureManager;
    }

    /**
     * Computes deterministic, continuous terrain height at world block coordinate (wx, wz).
     * Integrates:
     * 1. Multi-biome parameter blending (base height, variation, roughness)
     * 2. Continental and mountain noise octaves
     * 3. Natural river carving channels
     * 4. Natural world boundary elevation shaping (EdgeZone)
     * 5. Authored terrain modifiers pipeline
     */
    public int computeHeight(int wx, int wz) {
        if (hydrologyV7) {
            int baseYInt = computeBaseHeightV7(wx, wz);
            WorldHydrologyField.RawWaterQuery raw = hydrologyField.queryRawWater(wx, wz, baseYInt);
            return computeFinalTerrainYV7(baseYInt, raw);
        }
        if (regionalTerrainV3 != null) {
            ClimateParameters climate = climateSampler.sample(wx, wz);
            BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
            double height = regionalTerrainV3.computeRawHeight(wx, wz, params, climate);
            height = modifierPipeline.applyHeightModifiers(wx, wz, height);
            return RegionalTerrainV3.clampHeight(height);
        }

        // Frozen V1/V2 terrain height formula
        // 1. Sample blended biome characteristics
        BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(wx, wz);
        double baseHeight = params.baseHeight();
        double variation = params.heightVariation();
        double roughness = params.roughness();

        // 2. Continental & Mountain Octaves
        double continental = baseNoise.noise2D(wx * 0.012, wz * 0.012) * variation;
        double detail = detailNoise.noise2D(wx * 0.035, wz * 0.035) * (variation * 0.40) * roughness;

        double ridge = Math.max(0, mountainNoise.noise2D(wx * 0.008, wz * 0.008));
        double mountain = Math.pow(ridge, 2.2) * (variation * 1.5) * roughness;

        double height = baseHeight + continental + detail + mountain;

        // 3. River Channel Carving
        double riverCurve = Math.sin(wz * 0.025) * 22.0 + Math.cos(wz * 0.012) * 8.0;
        double distToRiver = Math.abs(wx - riverCurve);

        // Damp river depth near world boundaries to prevent boundary breaches
        double riverDamp = 1.0;
        if (bounds.isBounded()) {
            int edgeDist = bounds.distanceToEdge(wx, wz);
            if (edgeDist < 64) {
                riverDamp = Math.clamp(edgeDist / 64.0, 0.0, 1.0);
            }
        }

        if (distToRiver < 7.0) {
            double depth = (1.0 - (distToRiver / 7.0)) * riverDamp;
            height -= depth * 16.0;
        } else if (distToRiver < 11.0) {
            double slope = (1.0 - ((distToRiver - 7.0) / 4.0)) * riverDamp;
            height -= slope * 6.0;
        }

        // 4. Natural World Boundary Shaping (WorldBounds.EdgeZone)
        if (bounds.isBounded()) {
            int edgeDist = bounds.distanceToEdge(wx, wz);
            if (edgeDist <= 200) {
                // Smooth transition towards boundary: 0.0 at edgeDist=200, 1.0 at edgeDist=0
                double t = (200.0 - edgeDist) / 200.0;
                double smoothT = t * t * (3.0 - 2.0 * t); // Hermite smoothstep

                // Natural variation along perimeter edges (mountains, cliffs, crags)
                double boundaryFeatureNoise = boundaryNoise.noise2D(wx * 0.007, wz * 0.007);
                double edgeRise = smoothT * (32.0 + Math.max(0.0, boundaryFeatureNoise) * 38.0);
                height += edgeRise;
            }
        }

        // 5. Authored Terrain Modifier Pipeline
        height = modifierPipeline.applyHeightModifiers(wx, wz, height);

        // Final safety clamp: vertical limits [40, 245]
        return Math.clamp((int) Math.round(height), 40, 245);
    }

    /**
     * Generates all voxels for chunk (cx, cz).
     * Enforces finite bounds and strictly maintains AIR in invalid partial chunk columns.
     */
    public Chunk generateChunk(int cx, int cz) {
        Chunk chunk = new Chunk(cx, cz);
        if (!bounds.isValidChunk(cx, cz)) {
            return chunk; // Out-of-world chunk remains empty air
        }

        int maxLx = bounds.getValidLocalBlockCountX(cx);
        int maxLz = bounds.getValidLocalBlockCountZ(cz);
        if (maxLx <= 0 || maxLz <= 0) {
            return chunk;
        }

        if (hydrologyV7) {
            generateChunkV7(chunk, cx, cz, maxLx, maxLz);
            return chunk;
        }

        if (ecologyV4) {
            generateChunkV4(chunk, cx, cz, maxLx, maxLz);
            return chunk;
        }

        if (regionalTerrainV3 != null) {
            generateChunkV3(chunk, cx, cz, maxLx, maxLz);
            return chunk;
        }

        // Frozen V1/V2 column-level generation
        for (int lz = 0; lz < maxLz; lz++) {
            for (int lx = 0; lx < maxLx; lx++) {
                int wx = cx * 16 + lx;
                int wz = cz * 16 + lz;

                // 1. Column climate, biome, and surface height
                Biome biome = biomeSampler.getBiome(wx, wz);
                biome = modifierPipeline.applyBiomeModifiers(wx, wz, biome);

                int surfaceY = computeHeight(wx, wz);

                // Palette selection
                int surfaceBlockId = biome.getSurfaceBlock().getStateId();
                int subsurfaceBlockId = biome.getSubsurfaceBlock().getStateId();
                int deepBlockId = biome.getDeepBlock().getStateId();
                int underwaterBlockId = biome.getUnderwaterBlock().getStateId();

                // 2. Bedrock Floor (Y = 0 always bedrock; bumps Y = 1..3 deterministic from column hash)
                chunk.setStateId(lx, 0, lz, ID_BEDROCK);
                long colHash = ((long) wx * 341873128712L + (long) wz * 132897987541L) ^ seed;
                for (int by = 1; by <= 3; by++) {
                    float randFloat = (float) (((colHash ^ (by * 0x9E3779B9L)) & 0xFFFF) / 65536.0);
                    if (randFloat < (1.0f - by * 0.28f)) {
                        chunk.setStateId(lx, by, lz, ID_BEDROCK);
                    }
                }

                // 3. Underground Mantle (Caves, Ores, Stone, Subsurface)
                for (int y = 1; y < surfaceY; y++) {
                    if (chunk.getStateId(lx, y, lz) == ID_BEDROCK) continue;

                    if (y < surfaceY - 4) {
                        // 3D Cave & Cavern Carving
                        if (y >= 5) {
                            double c1 = caveNoise1.noise3D(wx * 0.042, y * 0.062, wz * 0.042);
                            double c2 = caveNoise2.noise3D(wx * 0.042, y * 0.062, wz * 0.042);

                            double tunnelMetric = c1 * c1 + c2 * c2;
                            boolean isWormCave = (tunnelMetric < 0.016);
                            boolean isCavern = (c1 > 0.60 && Math.abs(c2) < 0.32);

                            if (isWormCave || isCavern) {
                                if (y <= 11 && y >= 9 && !isWormCave) {
                                    chunk.setStateId(lx, y, lz, ID_WATER);
                                } else {
                                    chunk.setStateId(lx, y, lz, ID_AIR);
                                }
                                continue;
                            }
                        }

                        // Natural Mineral Vein Clusters in Deep Mantle (Y <= 128)
                        // Andesite, Diorite, and Gravel generate in veins embedded within Stone
                        double andesiteNoise = detailNoise.noise2D(wx * 0.07 + 311.0, wz * 0.07 + y * 0.08 + 177.0);
                        double dioriteNoise = baseNoise.noise2D(wx * 0.07 - 723.0, wz * 0.07 + y * 0.08 - 419.0);
                        double gravelNoise = detailNoise.noise2D(wx * 0.06 + 841.0, wz * 0.06 + y * 0.07 + 953.0);
                        double cobbleNoise = detailNoise.noise2D(wx * 0.15, wz * 0.15 + y * 0.1);

                        if (andesiteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_ANDESITE);
                        } else if (dioriteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_DIORITE);
                        } else if (gravelNoise > 0.74) {
                            chunk.setStateId(lx, y, lz, ID_GRAVEL);
                        } else if (cobbleNoise > 0.75) {
                            chunk.setStateId(lx, y, lz, ID_COBBLESTONE);
                        } else {
                            chunk.setStateId(lx, y, lz, deepBlockId);
                        }
                    } else {
                        // Subsurface Layer (3-4 blocks below surface)
                        if (surfaceY <= SEA_LEVEL + 1) {
                            chunk.setStateId(lx, y, lz, underwaterBlockId);
                        } else {
                            chunk.setStateId(lx, y, lz, subsurfaceBlockId);
                        }
                    }
                }

                // 4. Surface & Shoreline Layering
                if (surfaceY <= SEA_LEVEL) {
                    // Underwater Basin / Riverbed (Gravel deposits along riverbeds and ocean floor)
                    double riverGravel = detailNoise.noise2D(wx * 0.15 + 531.0, wz * 0.15 + 619.0);
                    if (riverGravel > 0.68) {
                        chunk.setStateId(lx, surfaceY, lz, ID_GRAVEL);
                    } else {
                        chunk.setStateId(lx, surfaceY, lz, underwaterBlockId);
                    }

                    // Water column filling up to Sea Level (Y = 62)
                    for (int wy = surfaceY + 1; wy <= SEA_LEVEL; wy++) {
                        chunk.setStateId(lx, wy, lz, ID_WATER);
                    }
                } else if (surfaceY <= SEA_LEVEL + 2) {
                    // Beach / Shoreline (Natural sand shores with occasional gravel deposits)
                    double shorelineGravelNoise = detailNoise.noise2D(wx * 0.12 + 109.0, wz * 0.12 + 277.0);
                    if (shorelineGravelNoise > 0.65) {
                        chunk.setStateId(lx, surfaceY, lz, ID_GRAVEL);
                    } else {
                        chunk.setStateId(lx, surfaceY, lz, underwaterBlockId);
                    }
                } else if (surfaceY > 105 && biome.getId().equals("mountains")) {
                    // High Craggy Peaks (Stone peaks with exposed andesite and diorite strata)
                    double peakRockNoise = detailNoise.noise2D(wx * 0.1, wz * 0.1);
                    if (peakRockNoise > 0.65) {
                        chunk.setStateId(lx, surfaceY, lz, ID_ANDESITE);
                    } else if (peakRockNoise < -0.65) {
                        chunk.setStateId(lx, surfaceY, lz, ID_DIORITE);
                    } else {
                        chunk.setStateId(lx, surfaceY, lz, deepBlockId);
                    }
                } else {
                    // Biome Surface Block
                    chunk.setStateId(lx, surfaceY, lz, surfaceBlockId);

                    // Ground Flora & Flower Scatter
                    if (generationVersion < WorldConfiguration.VEGETATION_GENERATION_VERSION) {
                        // Frozen V1 legacy scatter (preserves FastNoiseLiteIntegrationTest SHA-256 baseline & existing worlds)
                        if (!"desert".equals(biome.getId()) && biome.getFoliageDensity() > 0.0 && surfaceY + 1 < Chunk.HEIGHT) {
                            double vegNoise = detailNoise.noise2D(wx * 0.28, wz * 0.28);
                            if (vegNoise > 0.83) {
                                chunk.setStateId(lx, surfaceY + 1, lz, ID_POPPY);
                            } else if (vegNoise > 0.76) {
                                chunk.setStateId(lx, surfaceY + 1, lz, ID_DANDELION);
                            } else if (vegNoise > 0.52) {
                                chunk.setStateId(lx, surfaceY + 1, lz, ID_TALL_GRASS);
                            }
                        }
                    } else {
                        placeGroundFloraV2(chunk, lx, surfaceY, lz, wx, wz, surfaceBlockId, biome);
                    }
                }
            }
        }

        // 5. Forest & Biome Tree Generation (Oak, Birch, Dark Oak, Spruce)
        if (generationVersion < WorldConfiguration.VEGETATION_GENERATION_VERSION) {
            generateTreesLegacyV1(chunk, cx, cz, maxLx, maxLz);
        } else {
            generateTreesCrossChunkV2(chunk, cx, cz, maxLx, maxLz);
        }

        // 6. Deterministic Structure Block Generation (clipping to requested chunk)
        structureManager.generateStructureBlocks(chunk, cx, cz);

        return chunk;
    }

    /**
     * Resolves the biome at (wx, wz) using geography-coupled scoring (validated single-pass)
     * for V6 worlds, E3/V5 elevation-aware ecology for V3–V5 worlds, and climate-only
     * sampling for frozen V1/V2 worlds.
     */
    public Biome resolveBiomeAt(int wx, int wz) {
        if (regionalTerrainV3 == null) {
            return modifierPipeline.applyBiomeModifiers(wx, wz, biomeSampler.getBiome(wx, wz));
        }
        ClimateParameters climate = climateSampler.sample(wx, wz);
        BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
        RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(wx, wz, params, climate);
        if (geographyV6) {
            int baseIdx = resolveV6BaseIndex(wx, wz, detail, climate);
            return finalizeV6Biome(wx, wz, baseIdx, null);
        }
        int surfaceY = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(wx, wz, detail.rawHeight()));
        Biome biome = resolveEcologyBiome(wx, wz, detail, surfaceY, climate);
        return modifierPipeline.applyBiomeModifiers(wx, wz, biome);
    }

    /**
     * V3 chunk generation with per-chunk height caching, single-pass climate sampling,
     * independent underground noise generators, exact cave short-circuiting,
     * and E3 elevation-aware alpine rock/scree/snow/ice surface ecology.
     */
    private void generateChunkV3(Chunk chunk, int cx, int cz, int maxLx, int maxLz) {
        ChunkHeightCache heightCache = new ChunkHeightCache(cx, cz);
        ClimateParameters[] climates = new ClimateParameters[Chunk.SIZE * Chunk.SIZE];
        Biome[] biomes = new Biome[Chunk.SIZE * Chunk.SIZE];
        int[] heights = new int[Chunk.SIZE * Chunk.SIZE];

        // Precompute column heights & elevation-aware biomes once so slope transitions can reuse exact neighbors
        for (int lz = 0; lz < maxLz; lz++) {
            for (int lx = 0; lx < maxLx; lx++) {
                int wx = cx * Chunk.SIZE + lx;
                int wz = cz * Chunk.SIZE + lz;
                int colIdx = lz * Chunk.SIZE + lx;

                ClimateParameters climate = climateSampler.sample(wx, wz);
                BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
                RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(wx, wz, params, climate);
                int surfaceY = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(wx, wz, detail.rawHeight()));

                climates[colIdx] = climate;
                heights[colIdx] = surfaceY;
                biomes[colIdx] = modifierPipeline.applyBiomeModifiers(
                    wx, wz, resolveEcologyBiome(wx, wz, detail, surfaceY, climate));
                heightCache.set(wx, wz, surfaceY);
            }
        }

        for (int lz = 0; lz < maxLz; lz++) {
            for (int lx = 0; lx < maxLx; lx++) {
                int wx = cx * Chunk.SIZE + lx;
                int wz = cz * Chunk.SIZE + lz;
                int colIdx = lz * Chunk.SIZE + lx;

                ClimateParameters climate = climates[colIdx];
                Biome biome = biomes[colIdx];
                int surfaceY = heights[colIdx];
                double effTemp = BiomeSampler.computeEffectiveTemperature(climate, surfaceY);

                // Local neighbor slope via heightCache (zero redundant noise inside chunk)
                int hE = heightCache.get(wx + 1, wz);
                int hW = heightCache.get(wx - 1, wz);
                int hS = heightCache.get(wx, wz + 1);
                int hN = heightCache.get(wx, wz - 1);
                int maxSlope = Math.max(
                    Math.max(Math.abs(surfaceY - hE), Math.abs(surfaceY - hW)),
                    Math.max(Math.abs(surfaceY - hS), Math.abs(surfaceY - hN))
                );

                // Organic elevation- and temperature-driven rockline, scree, and snowline bands
                double bandWarp = detailNoise.noise2D(wx * 0.024 + 131.0, wz * 0.024 - 87.0) * 10.0;
                double strataRoll = detailNoise.noise2D(wx * 0.14 - 47.0, wz * 0.14 + 73.0);
                double rockLine = 114.0 + bandWarp + effTemp * 14.0;
                double screeStart = rockLine - 16.0;
                double snowLine = 158.0 + bandWarp * 1.1 + effTemp * 22.0;

                int surfaceBlockId = biome.getSurfaceBlock().getStateId();
                int subsurfaceBlockId = biome.getSubsurfaceBlock().getStateId();
                int deepBlockId = biome.getDeepBlock().getStateId();
                int underwaterBlockId = biome.getUnderwaterBlock().getStateId();
                String biomeId = biome.getId();

                boolean isMirrorTarn = "mirror_tarn".equals(biomeId);
                boolean isDesert = "desert".equals(biomeId);
                boolean highGlacier = surfaceY >= snowLine + 14.0 && maxSlope <= 1
                    && detailNoise.noise2D(wx * 0.06 + 211.0, wz * 0.06 - 157.0) > 0.36;
                boolean snowCap = surfaceY >= snowLine && maxSlope <= 2;
                boolean snowPatch = !snowCap && surfaceY >= snowLine - 10.0 && maxSlope <= 1
                    && (strataRoll + (surfaceY - (snowLine - 10.0)) / 10.0) > 0.72;
                boolean frozenTarnEdge = isMirrorTarn && surfaceY <= SEA_LEVEL + 2 && effTemp < -0.22 && strataRoll > 0.05;
                boolean isAlpineRock = surfaceY >= rockLine || (maxSlope >= 2 && surfaceY >= 96);

                int effectiveSubsurfaceId = (highGlacier || snowCap || snowPatch || isAlpineRock)
                    ? deepBlockId
                    : subsurfaceBlockId;

                // Resolve scree transition material before underground loop so subsurface matches surface
                int screeChoice = 0; // 0=biome, 1=coarse_dirt, 2=stone
                if (!highGlacier && !snowCap && !snowPatch && !isAlpineRock && !isDesert && surfaceY >= screeStart && surfaceY > SEA_LEVEL + 2) {
                    double t = (surfaceY - screeStart) / Math.max(1.0, rockLine - screeStart);
                    double mix = t + strataRoll * 0.48;
                    if (mix > 0.85) {
                        screeChoice = 2;
                        effectiveSubsurfaceId = deepBlockId;
                    } else if (mix > 0.42) {
                        screeChoice = 1;
                        effectiveSubsurfaceId = ID_COARSE_DIRT;
                    }
                }

                // 2. Bedrock floor (Y=0 guaranteed; bumps Y=1..3 deterministic from column hash)
                chunk.setStateId(lx, 0, lz, ID_BEDROCK);
                long colHash = ((long) wx * 341873128712L + (long) wz * 132897987541L) ^ seed;
                for (int by = 1; by <= 3; by++) {
                    float randFloat = (float) (((colHash ^ (by * 0x9E3779B9L)) & 0xFFFF) / 65536.0);
                    if (randFloat < (1.0f - by * 0.28f)) {
                        chunk.setStateId(lx, by, lz, ID_BEDROCK);
                    }
                }

                // 3. Underground mantle (independent undergroundNoiseConfig + exact cave short-circuit)
                int mantleTop = surfaceY - 4;
                for (int y = 1; y < surfaceY; y++) {
                    if (y <= 3 && chunk.getStateId(lx, y, lz) == ID_BEDROCK) continue;

                    if (y < mantleTop) {
                        if (y >= 5) {
                            double c1 = caveNoise1.noise3D(wx * 0.042, y * 0.062, wz * 0.042);
                            double c1Sq = c1 * c1;
                            if (c1Sq < 0.016 || c1 > 0.60) {
                                double c2 = caveNoise2.noise3D(wx * 0.042, y * 0.062, wz * 0.042);
                                boolean isWormCave = (c1Sq + c2 * c2 < 0.016);
                                boolean isCavern = (c1 > 0.60 && Math.abs(c2) < 0.32);

                                if (isWormCave || isCavern) {
                                    if (y <= 11 && y >= 9 && !isWormCave) {
                                        chunk.setStateId(lx, y, lz, ID_WATER);
                                    } else {
                                        chunk.setStateId(lx, y, lz, ID_AIR);
                                    }
                                    continue;
                                }
                            }
                        }

                        // Mineral veins sampled from independent undergroundNoiseConfig
                        double andesiteNoise = veinNoise1.noise2D(wx * 0.07 + 311.0, wz * 0.07 + y * 0.08 + 177.0);
                        if (andesiteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_ANDESITE);
                            continue;
                        }
                        double dioriteNoise = veinNoise2.noise2D(wx * 0.07 - 723.0, wz * 0.07 + y * 0.08 - 419.0);
                        if (dioriteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_DIORITE);
                            continue;
                        }
                        double gravelNoise = veinNoise1.noise2D(wx * 0.06 + 841.0, wz * 0.06 + y * 0.07 + 953.0);
                        if (gravelNoise > 0.74) {
                            chunk.setStateId(lx, y, lz, ID_GRAVEL);
                            continue;
                        }
                        double cobbleNoise = veinNoise2.noise2D(wx * 0.15, wz * 0.15 + y * 0.1);
                        if (cobbleNoise > 0.75) {
                            chunk.setStateId(lx, y, lz, ID_COBBLESTONE);
                        } else {
                            chunk.setStateId(lx, y, lz, deepBlockId);
                        }
                    } else {
                        if (surfaceY <= SEA_LEVEL + 1) {
                            chunk.setStateId(lx, y, lz, underwaterBlockId);
                        } else if ((snowCap || highGlacier) && y == surfaceY - 1 && maxSlope <= 1) {
                            chunk.setStateId(lx, y, lz, highGlacier ? ID_PACKED_ICE : ID_SNOW);
                        } else {
                            chunk.setStateId(lx, y, lz, effectiveSubsurfaceId);
                        }
                    }
                }

                // 4. Surface & shoreline ecology (snow, ice, scree, alpine rock, moss, sand, grass)
                if (surfaceY <= SEA_LEVEL) {
                    double riverGravel = detailNoise.noise2D(wx * 0.15 + 531.0, wz * 0.15 + 619.0);
                    chunk.setStateId(lx, surfaceY, lz, riverGravel > 0.68 ? ID_GRAVEL : underwaterBlockId);
                    boolean freezeSurface = isMirrorTarn && effTemp < -0.30 && surfaceY >= SEA_LEVEL - 2 && strataRoll > 0.25;
                    for (int wy = surfaceY + 1; wy <= SEA_LEVEL; wy++) {
                        chunk.setStateId(lx, wy, lz, (freezeSurface && wy == SEA_LEVEL) ? ID_PACKED_ICE : ID_WATER);
                    }
                } else if (surfaceY <= SEA_LEVEL + 2) {
                    if (frozenTarnEdge) {
                        chunk.setStateId(lx, surfaceY, lz, ID_PACKED_ICE);
                    } else {
                        double shorelineGravelNoise = detailNoise.noise2D(wx * 0.12 + 109.0, wz * 0.12 + 277.0);
                        chunk.setStateId(lx, surfaceY, lz, shorelineGravelNoise > 0.65 ? ID_GRAVEL : underwaterBlockId);
                    }
                } else if (highGlacier) {
                    chunk.setStateId(lx, surfaceY, lz, ID_PACKED_ICE);
                } else if (snowCap || snowPatch) {
                    chunk.setStateId(lx, surfaceY, lz, ID_SNOW);
                } else if (isAlpineRock) {
                    double peakRockNoise = detailNoise.noise2D(wx * 0.1, wz * 0.1);
                    if (maxSlope <= 1 && strataRoll > 0.48 && surfaceY < rockLine + 16.0) {
                        chunk.setStateId(lx, surfaceY, lz, ID_COARSE_DIRT);
                    } else if (peakRockNoise > 0.65) {
                        chunk.setStateId(lx, surfaceY, lz, ID_ANDESITE);
                    } else if (peakRockNoise < -0.65) {
                        chunk.setStateId(lx, surfaceY, lz, ID_DIORITE);
                    } else {
                        chunk.setStateId(lx, surfaceY, lz, deepBlockId);
                    }
                } else if (screeChoice == 2) {
                    chunk.setStateId(lx, surfaceY, lz, deepBlockId);
                } else if (screeChoice == 1) {
                    chunk.setStateId(lx, surfaceY, lz, ID_COARSE_DIRT);
                } else {
                    chunk.setStateId(lx, surfaceY, lz, surfaceBlockId);
                    placeGroundFloraV2(chunk, lx, surfaceY, lz, wx, wz, surfaceBlockId, biome);
                }
            }
        }

        // 5. Cross-chunk organic trees reusing the per-chunk height cache (no new flora/species)
        generateTreesCrossChunkV2(chunk, cx, cz, maxLx, maxLz, heightCache);

        // 6. Deterministic structure block generation
        structureManager.generateStructureBlocks(chunk, cx, cz);
    }

    /**
     * E5.4 Stage 6 V6 surface material resolver (uses existing Blocks IDs 0..30 only).
     * Separates true qualifying ocean beds, inland submerged beds, true ocean shorelines
     * (dQ <= 14), desert arid variety, Stormwood floor mosaic, Driftcoast back-dune transitions,
     * and smooth alpine timberline transitions — zero inland sand bleed into plains/forest.
     * Returns {@code {surfaceBlockId, subsurfaceBlockId, placeFloraFlag(0/1)}}.
     */
    private int[] resolveV6Surface(
        int wx, int wz, int surfaceY, int maxSlope, String biomeId, boolean isQualOcean, float dQ,
        int surfaceBlockId, int subsurfaceBlockId, int deepBlockId,
        double strataRoll, double rockLine,
        boolean highGlacier, boolean snowCap, boolean snowPatch, boolean frozenTarnEdge,
        boolean isAlpineRock
    ) {
        double patch = detailNoise.noise2D(wx * 0.036 + 419.0, wz * 0.036 - 313.0);
        double grit = detailNoise.noise2D(wx * 0.11 - 191.0, wz * 0.11 + 277.0);

        // 1. Underwater beds: strictly separate qualifying ocean floor from inland submerged bed
        if (surfaceY <= SEA_LEVEL) {
            if (isQualOcean) {
                if (maxSlope >= 2) {
                    int rock = (grit > 0.35) ? ID_ANDESITE : deepBlockId;
                    return new int[]{rock, deepBlockId, 0};
                }
                double gravelThresh = (surfaceY <= 56) ? 0.52 : 0.62;
                if (patch > gravelThresh) return new int[]{ID_GRAVEL, ID_DIRT, 0};
                if (surfaceY <= 56 && patch < -0.52) return new int[]{ID_DIRT, ID_DIRT, 0};
                return new int[]{ID_SAND, ID_SAND, 0};
            } else {
                // Inland submerged freshwater/marsh bed — no dry desert sand or marine shell bed
                if (patch > 0.62) return new int[]{ID_GRAVEL, ID_DIRT, 0};
                if (patch > 0.28) return new int[]{ID_COARSE_DIRT, ID_DIRT, 0};
                return new int[]{ID_DIRT, ID_DIRT, 0};
            }
        }

        // 2. True ocean shoreline only (dQ <= 14.0, Y = 63..66) — eliminates inland sand bleed!
        boolean isTrueOceanShore = !isQualOcean && dQ <= 14.0f && surfaceY <= SEA_LEVEL + 4;
        if (frozenTarnEdge) {
            return new int[]{ID_PACKED_ICE, deepBlockId, 0};
        }
        if (isTrueOceanShore && !"mountains".equals(biomeId) && !"mirror_tarn".equals(biomeId)) {
            double shingle = detailNoise.noise2D(wx * 0.034 + 701.0, wz * 0.034 - 409.0);
            if (shingle > 0.54) {
                return new int[]{ID_GRAVEL, ID_DIRT, 0};
            }
            return new int[]{ID_SAND, ID_SAND, 0};
        }

        // 3. Glacial ice, snow, smooth alpine rock & scree shoulders
        if (highGlacier) return new int[]{ID_PACKED_ICE, ID_PACKED_ICE, 0};
        if (snowCap || snowPatch) return new int[]{ID_SNOW, ID_SNOW, 0};
        if (isAlpineRock) {
            if (maxSlope <= 1 && strataRoll > 0.45 && surfaceY < rockLine + 16.0) {
                return new int[]{ID_COARSE_DIRT, deepBlockId, 0};
            }
            double rockNoise = detailNoise.noise2D(wx * 0.10, wz * 0.10);
            if (rockNoise > 0.62) return new int[]{ID_ANDESITE, deepBlockId, 0};
            if (rockNoise < -0.62) return new int[]{ID_DIORITE, deepBlockId, 0};
            return new int[]{deepBlockId, deepBlockId, 0};
        }

        // 4. Biome-specific land surface & variety (existing Blocks only)
        return switch (biomeId) {
            case "desert" -> {
                if (maxSlope >= 2 || patch > 0.44) {
                    int rock = (grit > 0.35) ? ID_ANDESITE : (grit < -0.35 ? ID_DIORITE : deepBlockId);
                    yield new int[]{rock, deepBlockId, 0};
                }
                if (patch > 0.18) {
                    int mat = (grit > -0.15) ? ID_COARSE_DIRT : ID_GRAVEL;
                    yield new int[]{mat, ID_DIRT, (mat == ID_COARSE_DIRT) ? 1 : 0};
                }
                yield new int[]{ID_SAND, ID_SAND, 1};
            }
            case "stormwood" -> {
                double fPatch = detailNoise.noise2D(wx * 0.048 - 223.0, wz * 0.048 + 547.0);
                double fDet = detailNoise.noise2D(wx * 0.13 + 97.0, wz * 0.13 - 139.0);
                double mix = fPatch * 0.72 + fDet * 0.28;
                if (mix > 0.10) yield new int[]{ID_MOSS_BLOCK, ID_DIRT, 1};
                if (mix > -0.22) yield new int[]{ID_COARSE_DIRT, ID_DIRT, 1};
                if (mix > -0.48) yield new int[]{ID_DIRT, ID_DIRT, 1};
                yield new int[]{ID_GRASS, ID_DIRT, 1};
            }
            case "driftcoast" -> {
                double shingle = detailNoise.noise2D(wx * 0.034 + 701.0, wz * 0.034 - 409.0);
                if (dQ <= 22.0f) {
                    yield (shingle > 0.54) ? new int[]{ID_GRAVEL, ID_DIRT, 0} : new int[]{ID_SAND, ID_SAND, 1};
                }
                double inlandT = BiomeSampler.clamp01((dQ - 22.0) / 48.0) + shingle * 0.30;
                if (inlandT < 0.42) {
                    yield (shingle > 0.52) ? new int[]{ID_GRAVEL, ID_DIRT, 0} : new int[]{ID_SAND, ID_SAND, 1};
                }
                if (inlandT < 0.68) yield new int[]{ID_COARSE_DIRT, ID_DIRT, 1};
                yield new int[]{ID_GRASS, ID_DIRT, 1};
            }
            case "static_moor" -> {
                double mPatch = detailNoise.noise2D(wx * 0.042 - 117.0, wz * 0.042 + 311.0);
                if (mPatch < -0.35) yield new int[]{ID_COARSE_DIRT, ID_COARSE_DIRT, 1};
                yield new int[]{ID_MOSS_BLOCK, ID_COARSE_DIRT, 1};
            }
            default -> {
                // plains, forest, lantern_valley, mountains (below rockline), mirror_tarn — zero inland sand bleed!
                double screeStart = rockLine - 16.0;
                if (!"mirror_tarn".equals(biomeId) && surfaceY >= screeStart && surfaceY > SEA_LEVEL + 2) {
                    double t = (surfaceY - screeStart) / Math.max(1.0, rockLine - screeStart);
                    double mix = t + strataRoll * 0.48;
                    if (mix > 0.85) yield new int[]{deepBlockId, deepBlockId, 0};
                    if (mix > 0.42) yield new int[]{ID_COARSE_DIRT, ID_COARSE_DIRT, 0};
                }
                yield new int[]{surfaceBlockId, subsurfaceBlockId, 1};
            }
        };
    }

    /**
     * V4 chunk generation integrating {@link FloraEcologyModel} for ecological flora,
     * dynamic treeline tapering, forest macro-density, irregular clearings, and slope/substrate safety.
     * Reuses per-chunk column caches so in-chunk tree roots and surface checks avoid redundant sampling.
     */
    private void generateChunkV4(Chunk chunk, int cx, int cz, int maxLx, int maxLz) {
        ChunkHeightCache heightCache = new ChunkHeightCache(cx, cz);
        ClimateParameters[] climates = new ClimateParameters[Chunk.SIZE * Chunk.SIZE];
        Biome[] biomes = new Biome[Chunk.SIZE * Chunk.SIZE];
        int[] heights = new int[Chunk.SIZE * Chunk.SIZE];
        double[] regionalMassifs = new double[Chunk.SIZE * Chunk.SIZE];
        double[] valleyDepths = new double[Chunk.SIZE * Chunk.SIZE];
        double[] riverStrengths = new double[Chunk.SIZE * Chunk.SIZE];
        double[] bandWarps = new double[Chunk.SIZE * Chunk.SIZE];
        int[] slopes = new int[Chunk.SIZE * Chunk.SIZE];
        int[] surfaceIds = new int[Chunk.SIZE * Chunk.SIZE];
        double[] rockLines = new double[Chunk.SIZE * Chunk.SIZE];
        double[] screeStarts = new double[Chunk.SIZE * Chunk.SIZE];
        WorldGeographyField.GeographySample[] geoSamples = geographyV6
            ? new WorldGeographyField.GeographySample[Chunk.SIZE * Chunk.SIZE] : null;

        // Pass 1: single-pass climate, regional terrain detail, height, and elevation-aware biome cache
        for (int lz = 0; lz < maxLz; lz++) {
            for (int lx = 0; lx < maxLx; lx++) {
                int wx = cx * Chunk.SIZE + lx;
                int wz = cz * Chunk.SIZE + lz;
                int colIdx = lz * Chunk.SIZE + lx;

                ClimateParameters climate = climateSampler.sample(wx, wz);
                BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
                RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(wx, wz, params, climate);
                int surfaceY = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(wx, wz, detail.rawHeight()));

                climates[colIdx] = climate;
                heights[colIdx] = surfaceY;
                regionalMassifs[colIdx] = detail.regionalMassif();
                valleyDepths[colIdx] = detail.valleyDepth();
                riverStrengths[colIdx] = detail.riverStrength();
                if (geographyV6) {
                    WorldGeographyField.GeographySample gs = geographyField.sample(wx, wz);
                    geoSamples[colIdx] = gs;
                    double preRiverY = Math.clamp(
                        modifierPipeline.applyHeightModifiers(wx, wz, detail.preRiverRawHeight()), 40.0, 245.0
                    );
                    double[] scores = new double[10];
                    biomeSampler.evaluateV6Scores(preRiverY, detail.regionalMassif(), climate, gs, scores);
                    biomes[colIdx] = finalizeV6Biome(wx, wz, BiomeSampler.selectMinScoreIndex(scores), null);
                } else {
                    biomes[colIdx] = modifierPipeline.applyBiomeModifiers(
                        wx, wz, resolveEcologyBiome(wx, wz, detail, surfaceY, climate));
                }
                heightCache.set(wx, wz, surfaceY);
            }
        }

        // Pass 2: bedrock, underground mantle, E3-aligned surface materials, and ecological ground flora
        for (int lz = 0; lz < maxLz; lz++) {
            for (int lx = 0; lx < maxLx; lx++) {
                int wx = cx * Chunk.SIZE + lx;
                int wz = cz * Chunk.SIZE + lz;
                int colIdx = lz * Chunk.SIZE + lx;

                ClimateParameters climate = climates[colIdx];
                Biome biome = biomes[colIdx];
                int surfaceY = heights[colIdx];
                double effTemp = BiomeSampler.computeEffectiveTemperature(climate, surfaceY);

                int hE = heightCache.get(wx + 1, wz);
                int hW = heightCache.get(wx - 1, wz);
                int hS = heightCache.get(wx, wz + 1);
                int hN = heightCache.get(wx, wz - 1);
                int maxSlope = Math.max(
                    Math.max(Math.abs(surfaceY - hE), Math.abs(surfaceY - hW)),
                    Math.max(Math.abs(surfaceY - hS), Math.abs(surfaceY - hN))
                );
                slopes[colIdx] = maxSlope;

                double bandWarp = detailNoise.noise2D(wx * 0.024 + 131.0, wz * 0.024 - 87.0) * 10.0;
                double strataRoll = detailNoise.noise2D(wx * 0.14 - 47.0, wz * 0.14 + 73.0);
                double rockLine = floraEcologyModel.computeRockLine(bandWarp, effTemp);
                double screeStart = floraEcologyModel.computeScreeStart(rockLine);
                double snowLine = floraEcologyModel.computeSnowLine(bandWarp, effTemp);
                bandWarps[colIdx] = bandWarp;
                rockLines[colIdx] = rockLine;
                screeStarts[colIdx] = screeStart;

                int surfaceBlockId = biome.getSurfaceBlock().getStateId();
                int subsurfaceBlockId = biome.getSubsurfaceBlock().getStateId();
                int deepBlockId = biome.getDeepBlock().getStateId();
                int underwaterBlockId = biome.getUnderwaterBlock().getStateId();
                String biomeId = biome.getId();

                boolean isMirrorTarn = "mirror_tarn".equals(biomeId);
                boolean isDesert = "desert".equals(biomeId);
                boolean isMountains = "mountains".equals(biomeId);
                boolean isForest = "forest".equals(biomeId);
                boolean isStormwood = "stormwood".equals(biomeId);
                boolean isDriftcoast = "driftcoast".equals(biomeId);
                boolean highGlacier = surfaceY >= snowLine + 14.0 && maxSlope <= 1
                    && detailNoise.noise2D(wx * 0.06 + 211.0, wz * 0.06 - 157.0) > 0.36;
                boolean snowCap = surfaceY >= snowLine && maxSlope <= 2;
                boolean snowPatch = !snowCap && surfaceY >= snowLine - 10.0 && maxSlope <= 1
                    && (strataRoll + (surfaceY - (snowLine - 10.0)) / 10.0) > 0.72;
                boolean frozenTarnEdge = isMirrorTarn && surfaceY <= SEA_LEVEL + 2 && effTemp < -0.22 && strataRoll > 0.05;
                boolean isAlpineRock;
                if (geographyV6) {
                    // Smooth V6 timberline/cliff transition (eliminates harsh maxSlope == 2 checkerboard)
                    double rockScore = (surfaceY - rockLine) / 14.0 + Math.max(0, maxSlope - 1) * 0.42 + strataRoll * 0.35;
                    isAlpineRock = !isDesert && (surfaceY >= rockLine
                        || (maxSlope >= 3 && surfaceY >= 88)
                        || (maxSlope == 2 && rockScore > 0.32 && surfaceY >= 92));
                } else {
                    isAlpineRock = surfaceY >= rockLine || (maxSlope >= 2 && surfaceY >= 96);
                }

                // In V4, gentle Skyreach lower flanks below rockLine transition naturally to mossy/grassy timberline soil
                // so conifers root in real soil instead of turning exposed rock cliffs into dirt pedestals.
                boolean mountainTimberlineSoil = isMountains && !highGlacier && !snowCap && !snowPatch
                    && !isAlpineRock && surfaceY > SEA_LEVEL + 2 && surfaceY < screeStart + 4.0 && maxSlope <= 1;
                if (mountainTimberlineSoil) {
                    surfaceBlockId = (strataRoll > 0.05 || climate.moisture() > 0.05) ? ID_MOSS_BLOCK : ID_GRASS;
                    subsurfaceBlockId = ID_DIRT;
                }

                // Natural back-dune grass pockets on sheltered Driftcoast slopes above beach zone
                if (!geographyV6 && isDriftcoast && !isAlpineRock && surfaceY >= SEA_LEVEL + 6 && maxSlope <= 1
                        && detailNoise.noise2D(wx * 0.05 + 313.0, wz * 0.05 - 179.0) > 0.20) {
                    surfaceBlockId = ID_GRASS;
                    subsurfaceBlockId = ID_DIRT;
                }

                int v6SurfaceId = -1;
                int v6SubsurfaceId = -1;
                boolean v6PlaceFlora = false;
                if (geographyV6) {
                    WorldGeographyField.GeographySample gs = geoSamples[colIdx];
                    boolean isQualOcean = gs.hasFlag(WorldGeographyField.QUALIFYING_OCEAN_MASK);
                    float dQ = gs.distQualifyingOcean();
                    int[] v6Res = resolveV6Surface(wx, wz, surfaceY, maxSlope, biomeId, isQualOcean, dQ,
                        surfaceBlockId, subsurfaceBlockId, deepBlockId, strataRoll, rockLine,
                        highGlacier, snowCap, snowPatch, frozenTarnEdge, isAlpineRock);
                    v6SurfaceId = v6Res[0];
                    v6SubsurfaceId = v6Res[1];
                    v6PlaceFlora = (v6Res[2] != 0);
                }

                int effectiveSubsurfaceId = geographyV6
                    ? v6SubsurfaceId
                    : ((highGlacier || snowCap || snowPatch || isAlpineRock) ? deepBlockId : subsurfaceBlockId);

                int screeChoice = 0; // 0=biome, 1=coarse_dirt, 2=stone
                if (!geographyV6 && !highGlacier && !snowCap && !snowPatch && !isAlpineRock && !isDesert && surfaceY >= screeStart && surfaceY > SEA_LEVEL + 2) {
                    double t = (surfaceY - screeStart) / Math.max(1.0, rockLine - screeStart);
                    double mix = t + strataRoll * 0.48;
                    if (mix > 0.85) {
                        screeChoice = 2;
                        effectiveSubsurfaceId = deepBlockId;
                    } else if (mix > 0.42) {
                        screeChoice = 1;
                        effectiveSubsurfaceId = ID_COARSE_DIRT;
                    }
                }

                // Bedrock floor
                chunk.setStateId(lx, 0, lz, ID_BEDROCK);
                long colHash = ((long) wx * 341873128712L + (long) wz * 132897987541L) ^ seed;
                for (int by = 1; by <= 3; by++) {
                    float randFloat = (float) (((colHash ^ (by * 0x9E3779B9L)) & 0xFFFF) / 65536.0);
                    if (randFloat < (1.0f - by * 0.28f)) {
                        chunk.setStateId(lx, by, lz, ID_BEDROCK);
                    }
                }

                // Underground mantle (exact V3 cave/vein generation)
                int mantleTop = surfaceY - 4;
                for (int y = 1; y < surfaceY; y++) {
                    if (y <= 3 && chunk.getStateId(lx, y, lz) == ID_BEDROCK) continue;

                    if (y < mantleTop) {
                        if (y >= 5) {
                            double c1 = caveNoise1.noise3D(wx * 0.042, y * 0.062, wz * 0.042);
                            double c1Sq = c1 * c1;
                            if (c1Sq < 0.016 || c1 > 0.60) {
                                double c2 = caveNoise2.noise3D(wx * 0.042, y * 0.062, wz * 0.042);
                                boolean isWormCave = (c1Sq + c2 * c2 < 0.016);
                                boolean isCavern = (c1 > 0.60 && Math.abs(c2) < 0.32);

                                if (isWormCave || isCavern) {
                                    if (y <= 11 && y >= 9 && !isWormCave) {
                                        chunk.setStateId(lx, y, lz, ID_WATER);
                                    } else {
                                        chunk.setStateId(lx, y, lz, ID_AIR);
                                    }
                                    continue;
                                }
                            }
                        }

                        double andesiteNoise = veinNoise1.noise2D(wx * 0.07 + 311.0, wz * 0.07 + y * 0.08 + 177.0);
                        if (andesiteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_ANDESITE);
                            continue;
                        }
                        double dioriteNoise = veinNoise2.noise2D(wx * 0.07 - 723.0, wz * 0.07 + y * 0.08 - 419.0);
                        if (dioriteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_DIORITE);
                            continue;
                        }
                        double gravelNoise = veinNoise1.noise2D(wx * 0.06 + 841.0, wz * 0.06 + y * 0.07 + 953.0);
                        if (gravelNoise > 0.74) {
                            chunk.setStateId(lx, y, lz, ID_GRAVEL);
                            continue;
                        }
                        double cobbleNoise = veinNoise2.noise2D(wx * 0.15, wz * 0.15 + y * 0.1);
                        if (cobbleNoise > 0.75) {
                            chunk.setStateId(lx, y, lz, ID_COBBLESTONE);
                        } else {
                            chunk.setStateId(lx, y, lz, deepBlockId);
                        }
                    } else {
                        if (geographyV6) {
                            chunk.setStateId(lx, y, lz, effectiveSubsurfaceId);
                        } else if (surfaceY <= SEA_LEVEL + 1) {
                            chunk.setStateId(lx, y, lz, underwaterBlockId);
                        } else if ((snowCap || highGlacier) && y == surfaceY - 1 && maxSlope <= 1) {
                            chunk.setStateId(lx, y, lz, highGlacier ? ID_PACKED_ICE : ID_SNOW);
                        } else {
                            chunk.setStateId(lx, y, lz, effectiveSubsurfaceId);
                        }
                    }
                }

                // Surface & shoreline ecology + moss under wet shaded woodland floors + V4 ground flora
                int placedSurfaceId;
                if (geographyV6) {
                    placedSurfaceId = v6SurfaceId;
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                    if (surfaceY <= SEA_LEVEL) {
                        boolean freezeSurface = isMirrorTarn && effTemp < -0.30 && surfaceY >= SEA_LEVEL - 2 && strataRoll > 0.25;
                        for (int wy = surfaceY + 1; wy <= SEA_LEVEL; wy++) {
                            chunk.setStateId(lx, wy, lz, (freezeSurface && wy == SEA_LEVEL) ? ID_PACKED_ICE : ID_WATER);
                        }
                    } else if (v6PlaceFlora) {
                        placeGroundFloraV4(chunk, lx, surfaceY, lz, wx, wz, placedSurfaceId, biome,
                            climate, maxSlope, screeStart, rockLine, valleyDepths[colIdx]);
                    }
                } else if (surfaceY <= SEA_LEVEL) {
                    double riverGravel = detailNoise.noise2D(wx * 0.15 + 531.0, wz * 0.15 + 619.0);
                    placedSurfaceId = riverGravel > 0.68 ? ID_GRAVEL : underwaterBlockId;
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                    boolean freezeSurface = isMirrorTarn && effTemp < -0.30 && surfaceY >= SEA_LEVEL - 2 && strataRoll > 0.25;
                    for (int wy = surfaceY + 1; wy <= SEA_LEVEL; wy++) {
                        chunk.setStateId(lx, wy, lz, (freezeSurface && wy == SEA_LEVEL) ? ID_PACKED_ICE : ID_WATER);
                    }
                } else if (surfaceY <= SEA_LEVEL + 2) {
                    if (frozenTarnEdge) {
                        placedSurfaceId = ID_PACKED_ICE;
                    } else {
                        double shorelineGravelNoise = detailNoise.noise2D(wx * 0.12 + 109.0, wz * 0.12 + 277.0);
                        placedSurfaceId = shorelineGravelNoise > 0.65 ? ID_GRAVEL : underwaterBlockId;
                    }
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                } else if (highGlacier) {
                    placedSurfaceId = ID_PACKED_ICE;
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                } else if (snowCap || snowPatch) {
                    placedSurfaceId = ID_SNOW;
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                } else if (isAlpineRock) {
                    double peakRockNoise = detailNoise.noise2D(wx * 0.1, wz * 0.1);
                    if (maxSlope <= 1 && strataRoll > 0.48 && surfaceY < rockLine + 16.0) {
                        placedSurfaceId = ID_COARSE_DIRT;
                    } else if (peakRockNoise > 0.65) {
                        placedSurfaceId = ID_ANDESITE;
                    } else if (peakRockNoise < -0.65) {
                        placedSurfaceId = ID_DIORITE;
                    } else {
                        placedSurfaceId = deepBlockId;
                    }
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                } else if (screeChoice == 2) {
                    placedSurfaceId = deepBlockId;
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                } else if (screeChoice == 1) {
                    placedSurfaceId = ID_COARSE_DIRT;
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                    placeGroundFloraV4(chunk, lx, surfaceY, lz, wx, wz, placedSurfaceId, biome,
                        climate, maxSlope, screeStart, rockLine, valleyDepths[colIdx]);
                } else {
                    placedSurfaceId = surfaceBlockId;
                    // Wet shaded woodland interiors develop natural mossy ground patches
                    if ((isForest || isStormwood) && placedSurfaceId == ID_GRASS && maxSlope <= 1
                            && climate.moisture() > 0.20 && surfaceY < rockLine - 8.0) {
                        double clearingField = floraEcologyModel.sampleClearingField(wx, wz);
                        double clearingFactor = floraEcologyModel.computeClearingFactor(clearingField, biomeId);
                        if (clearingFactor > 0.62 && strataRoll > (isStormwood ? -0.18 : 0.22)) {
                            placedSurfaceId = ID_MOSS_BLOCK;
                        }
                    }
                    chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                    placeGroundFloraV4(chunk, lx, surfaceY, lz, wx, wz, placedSurfaceId, biome,
                        climate, maxSlope, screeStart, rockLine, valleyDepths[colIdx]);
                }
                surfaceIds[colIdx] = placedSurfaceId;
            }
        }

        // Pass 3: ecological cross-chunk tree generation reusing all cached in-chunk column arrays
        generateTreesCrossChunkV4(
            chunk, cx, cz, maxLx, maxLz, heightCache,
            climates, biomes, heights, valleyDepths, riverStrengths,
            bandWarps, slopes, surfaceIds, rockLines
        );

        // Pass 4: deterministic structure block generation
        structureManager.generateStructureBlocks(chunk, cx, cz);
    }

    /**
     * E5.5 Stage 5 hydrology-aware V7 chunk generation (strictly isolated from frozen V1-V6 paths).
     * Consumes {@link WorldHydrologyField} for authoritative surface water levels, carved river/spillway
     * beds, Case B earthen levees, inland freshwater bed purity (zero marine sand outside PRIMARY_OCEAN),
     * lapse-adjusted Mirror Tarn ice, and water-aware flora/tree placement while keeping V6 biome labels (U-1).
     */
    private void generateChunkV7(Chunk chunk, int cx, int cz, int maxLx, int maxLz) {
        ChunkHeightCache heightCache = new ChunkHeightCache(cx, cz);
        ClimateParameters[] climates = new ClimateParameters[Chunk.SIZE * Chunk.SIZE];
        Biome[] biomes = new Biome[Chunk.SIZE * Chunk.SIZE];
        int[] heights = new int[Chunk.SIZE * Chunk.SIZE];
        double[] regionalMassifs = new double[Chunk.SIZE * Chunk.SIZE];
        double[] valleyDepths = new double[Chunk.SIZE * Chunk.SIZE];
        double[] riverStrengths = new double[Chunk.SIZE * Chunk.SIZE];
        double[] bandWarps = new double[Chunk.SIZE * Chunk.SIZE];
        int[] slopes = new int[Chunk.SIZE * Chunk.SIZE];
        int[] surfaceIds = new int[Chunk.SIZE * Chunk.SIZE];
        double[] rockLines = new double[Chunk.SIZE * Chunk.SIZE];
        double[] screeStarts = new double[Chunk.SIZE * Chunk.SIZE];
        WorldGeographyField.GeographySample[] geoSamples = new WorldGeographyField.GeographySample[Chunk.SIZE * Chunk.SIZE];
        WorldHydrologyField.WaterSample[] waterSamples = new WorldHydrologyField.WaterSample[Chunk.SIZE * Chunk.SIZE];

        // Pass 1: single-pass climate, detail, V7 hydrology-adjusted terrain height, and V6 biome labels (U-1)
        for (int lz = 0; lz < maxLz; lz++) {
            for (int lx = 0; lx < maxLx; lx++) {
                int wx = cx * Chunk.SIZE + lx;
                int wz = cz * Chunk.SIZE + lz;
                int colIdx = lz * Chunk.SIZE + lx;

                ClimateParameters climate = climateSampler.sample(wx, wz);
                BiomeSampler.BlendedTerrainParams params = biomeSampler.sampleBlendedParams(climate);
                RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(wx, wz, params, climate);
                int baseYInt = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(wx, wz, detail.rawHeight()));
                WorldHydrologyField.RawWaterQuery raw = hydrologyField.queryRawWater(wx, wz, baseYInt);
                int finalY = computeFinalTerrainYV7(baseYInt, raw);
                boolean isWetted = raw.kind() != WorldHydrologyField.WaterBodyKind.NONE
                    && raw.waterSurfaceY() != WorldHydrologyField.RawWaterQuery.NO_WATER;
                int depth = isWetted ? (raw.waterSurfaceY() - finalY) : 0;

                climates[colIdx] = climate;
                heights[colIdx] = finalY;
                regionalMassifs[colIdx] = detail.regionalMassif();
                valleyDepths[colIdx] = detail.valleyDepth();
                riverStrengths[colIdx] = detail.riverStrength();
                waterSamples[colIdx] = new WorldHydrologyField.WaterSample(
                    raw.kind(), raw.bodyId(), raw.segmentId(), raw.waterSurfaceY(),
                    baseYInt, finalY, depth, raw.bankHeightY(), isWetted
                );

                WorldGeographyField.GeographySample gs = geographyField.sample(wx, wz);
                geoSamples[colIdx] = gs;
                double preRiverY = Math.clamp(
                    modifierPipeline.applyHeightModifiers(wx, wz, detail.preRiverRawHeight()), 40.0, 245.0
                );
                double[] scores = new double[10];
                biomeSampler.evaluateV6Scores(preRiverY, detail.regionalMassif(), climate, gs, scores);
                biomes[colIdx] = finalizeV6Biome(wx, wz, BiomeSampler.selectMinScoreIndex(scores), null);
                heightCache.set(wx, wz, finalY);
            }
        }

        // Pass 2: bedrock, unchanged caves & Y=9..11 cavern water, V7 surfaces, water, ice & flora
        for (int lz = 0; lz < maxLz; lz++) {
            for (int lx = 0; lx < maxLx; lx++) {
                int wx = cx * Chunk.SIZE + lx;
                int wz = cz * Chunk.SIZE + lz;
                int colIdx = lz * Chunk.SIZE + lx;

                ClimateParameters climate = climates[colIdx];
                Biome biome = biomes[colIdx];
                int surfaceY = heights[colIdx];
                WorldHydrologyField.WaterSample ws = waterSamples[colIdx];
                WorldGeographyField.GeographySample gs = geoSamples[colIdx];
                double effTemp = BiomeSampler.computeEffectiveTemperature(climate, surfaceY);

                int hE = heightCache.get(wx + 1, wz);
                int hW = heightCache.get(wx - 1, wz);
                int hS = heightCache.get(wx, wz + 1);
                int hN = heightCache.get(wx, wz - 1);
                int maxSlope = Math.max(
                    Math.max(Math.abs(surfaceY - hE), Math.abs(surfaceY - hW)),
                    Math.max(Math.abs(surfaceY - hS), Math.abs(surfaceY - hN))
                );
                slopes[colIdx] = maxSlope;

                double bandWarp = detailNoise.noise2D(wx * 0.024 + 131.0, wz * 0.024 - 87.0) * 10.0;
                double strataRoll = detailNoise.noise2D(wx * 0.14 - 47.0, wz * 0.14 + 73.0);
                double rockLine = floraEcologyModel.computeRockLine(bandWarp, effTemp);
                double screeStart = floraEcologyModel.computeScreeStart(rockLine);
                double snowLine = floraEcologyModel.computeSnowLine(bandWarp, effTemp);
                bandWarps[colIdx] = bandWarp;
                rockLines[colIdx] = rockLine;
                screeStarts[colIdx] = screeStart;

                int surfaceBlockId = biome.getSurfaceBlock().getStateId();
                int subsurfaceBlockId = biome.getSubsurfaceBlock().getStateId();
                int deepBlockId = biome.getDeepBlock().getStateId();
                String biomeId = biome.getId();

                boolean isMirrorTarn = "mirror_tarn".equals(biomeId);
                boolean isDesert = "desert".equals(biomeId);
                boolean highGlacier = !ws.isWetted() && surfaceY >= snowLine + 14.0 && maxSlope <= 1
                    && detailNoise.noise2D(wx * 0.06 + 211.0, wz * 0.06 - 157.0) > 0.36;
                boolean snowCap = !ws.isWetted() && surfaceY >= snowLine && maxSlope <= 2;
                boolean snowPatch = !ws.isWetted() && !snowCap && surfaceY >= snowLine - 10.0 && maxSlope <= 1
                    && (strataRoll + (surfaceY - (snowLine - 10.0)) / 10.0) > 0.72;
                boolean isAlpineRock;
                if (!ws.isWetted()) {
                    double rockScore = (surfaceY - rockLine) / 14.0 + Math.max(0, maxSlope - 1) * 0.42 + strataRoll * 0.35;
                    isAlpineRock = !isDesert && (surfaceY >= rockLine
                        || (maxSlope >= 3 && surfaceY >= 88)
                        || (maxSlope == 2 && rockScore > 0.32 && surfaceY >= 92));
                } else {
                    isAlpineRock = false;
                }

                int placedSurfaceId;
                int effectiveSubsurfaceId;
                boolean placeFlora = false;
                if (ws.isWetted()) {
                    double patch = detailNoise.noise2D(wx * 0.036 + 419.0, wz * 0.036 - 313.0);
                    double grit = detailNoise.noise2D(wx * 0.11 - 191.0, wz * 0.11 + 277.0);
                    if (ws.kind() == WorldHydrologyField.WaterBodyKind.PRIMARY_OCEAN) {
                        if (maxSlope >= 2) {
                            placedSurfaceId = (grit > 0.35) ? ID_ANDESITE : deepBlockId;
                            effectiveSubsurfaceId = deepBlockId;
                        } else {
                            double gravelThresh = (surfaceY <= 56) ? 0.52 : 0.62;
                            if (patch > gravelThresh) {
                                placedSurfaceId = ID_GRAVEL;
                                effectiveSubsurfaceId = ID_DIRT;
                            } else if (surfaceY <= 56 && patch < -0.52) {
                                placedSurfaceId = ID_DIRT;
                                effectiveSubsurfaceId = ID_DIRT;
                            } else {
                                placedSurfaceId = ID_SAND;
                                effectiveSubsurfaceId = ID_SAND;
                            }
                        }
                    } else {
                        // Inland seas, lakes, Mirror Tarn, rivers, carved spillways, and Static Moor pools:
                        // ZERO marine sand on inland wetted beds!
                        if (patch > 0.62) {
                            placedSurfaceId = ID_GRAVEL;
                        } else if (patch > 0.28) {
                            placedSurfaceId = ID_COARSE_DIRT;
                        } else {
                            placedSurfaceId = ID_DIRT;
                        }
                        effectiveSubsurfaceId = ID_DIRT;
                    }
                } else {
                    // Dry land — NEVER infer submerged bed merely because surfaceY <= SEA_LEVEL!
                    int effectiveDryY = Math.max(SEA_LEVEL + 1, surfaceY);
                    int[] v6Res = resolveV6Surface(wx, wz, effectiveDryY, maxSlope, biomeId, false,
                        gs.distQualifyingOcean(), surfaceBlockId, subsurfaceBlockId, deepBlockId,
                        strataRoll, rockLine, highGlacier, snowCap, snowPatch, false, isAlpineRock);
                    placedSurfaceId = v6Res[0];
                    effectiveSubsurfaceId = v6Res[1];
                    placeFlora = (v6Res[2] != 0);
                }

                // Bedrock floor
                chunk.setStateId(lx, 0, lz, ID_BEDROCK);
                long colHash = ((long) wx * 341873128712L + (long) wz * 132897987541L) ^ seed;
                for (int by = 1; by <= 3; by++) {
                    float randFloat = (float) (((colHash ^ (by * 0x9E3779B9L)) & 0xFFFF) / 65536.0);
                    if (randFloat < (1.0f - by * 0.28f)) {
                        chunk.setStateId(lx, by, lz, ID_BEDROCK);
                    }
                }

                // Underground mantle (exact V3-V6 cave/vein/cavern water generation)
                int mantleTop = surfaceY - 4;
                for (int y = 1; y < surfaceY; y++) {
                    if (y <= 3 && chunk.getStateId(lx, y, lz) == ID_BEDROCK) continue;

                    if (y < mantleTop) {
                        if (y >= 5) {
                            double c1 = caveNoise1.noise3D(wx * 0.042, y * 0.062, wz * 0.042);
                            double c1Sq = c1 * c1;
                            if (c1Sq < 0.016 || c1 > 0.60) {
                                double c2 = caveNoise2.noise3D(wx * 0.042, y * 0.062, wz * 0.042);
                                boolean isWormCave = (c1Sq + c2 * c2 < 0.016);
                                boolean isCavern = (c1 > 0.60 && Math.abs(c2) < 0.32);

                                if (isWormCave || isCavern) {
                                    if (y <= 11 && y >= 9 && !isWormCave) {
                                        chunk.setStateId(lx, y, lz, ID_WATER);
                                    } else {
                                        chunk.setStateId(lx, y, lz, ID_AIR);
                                    }
                                    continue;
                                }
                            }
                        }

                        double andesiteNoise = veinNoise1.noise2D(wx * 0.07 + 311.0, wz * 0.07 + y * 0.08 + 177.0);
                        if (andesiteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_ANDESITE);
                            continue;
                        }
                        double dioriteNoise = veinNoise2.noise2D(wx * 0.07 - 723.0, wz * 0.07 + y * 0.08 - 419.0);
                        if (dioriteNoise > 0.72) {
                            chunk.setStateId(lx, y, lz, ID_DIORITE);
                            continue;
                        }
                        double gravelNoise = veinNoise1.noise2D(wx * 0.06 + 841.0, wz * 0.06 + y * 0.07 + 953.0);
                        if (gravelNoise > 0.74) {
                            chunk.setStateId(lx, y, lz, ID_GRAVEL);
                            continue;
                        }
                        double cobbleNoise = veinNoise2.noise2D(wx * 0.15, wz * 0.15 + y * 0.1);
                        if (cobbleNoise > 0.75) {
                            chunk.setStateId(lx, y, lz, ID_COBBLESTONE);
                        } else {
                            chunk.setStateId(lx, y, lz, deepBlockId);
                        }
                    } else {
                        chunk.setStateId(lx, y, lz, effectiveSubsurfaceId);
                    }
                }

                // Surface block + authoritative V7 water/ice placement (NO water on NONE even if <= 62!)
                chunk.setStateId(lx, surfaceY, lz, placedSurfaceId);
                if (ws.isWetted()) {
                    double waterTemp = BiomeSampler.computeEffectiveTemperature(climate, ws.waterSurfaceY());
                    boolean freezeSurface = isMirrorTarn && waterTemp < -0.30 && strataRoll > 0.25;
                    int topW = Math.min(ws.waterSurfaceY(), Chunk.HEIGHT - 1);
                    for (int wy = surfaceY + 1; wy <= topW; wy++) {
                        chunk.setStateId(lx, wy, lz, (freezeSurface && wy == topW) ? ID_PACKED_ICE : ID_WATER);
                    }
                } else if (placeFlora) {
                    placeGroundFloraV7(chunk, lx, surfaceY, lz, wx, wz, placedSurfaceId, biome,
                        climate, maxSlope, screeStart, rockLine, valleyDepths[colIdx]);
                }
                surfaceIds[colIdx] = placedSurfaceId;
            }
        }

        // Pass 3: V7 water-aware cross-chunk trees (reuses placeOrganicTreeV2)
        generateTreesCrossChunkV7(
            chunk, cx, cz, maxLx, maxLz, heightCache,
            climates, biomes, heights, valleyDepths, riverStrengths,
            bandWarps, slopes, surfaceIds, rockLines, waterSamples
        );

        // Pass 4: deterministic structure block generation (uses V7 wetted checks inside StructurePlacementManager)
        structureManager.generateStructureBlocks(chunk, cx, cz);
    }

    private void placeGroundFloraV7(
        Chunk chunk, int lx, int surfaceY, int lz, int wx, int wz,
        int surfaceBlockId, Biome biome, ClimateParameters climate,
        int maxSlope, double screeStart, double rockLine, double valleyDepth
    ) {
        if (biome == null || biome.getFoliageDensity() <= 0.0 || biome.getGroundFloraWeights().isEmpty()) {
            return;
        }
        // Caller already guarantees !ws.isWetted(); dry depressions <= SEA_LEVEL are valid dry ground!
        if (surfaceY + 1 >= Chunk.HEIGHT || surfaceY >= rockLine) {
            return;
        }
        if (maxSlope > floraEcologyModel.getParameters().surfaceSlope().maxFloraSlope()) {
            return;
        }
        FloraEcologyModel.SurfaceMaterial surfMat = classifySurfaceId(surfaceBlockId);
        if (surfMat.isHostileToVegetation()) {
            return;
        }
        String biomeId = biome.getId();
        boolean isDesert = "desert".equals(biomeId);
        double openness = 1.0;
        double shadeFactor = 0.0;
        double densityBoost = 1.0;
        if (!isDesert) {
            double clearingField = floraEcologyModel.sampleClearingField(wx, wz);
            double clearingFactor = floraEcologyModel.computeClearingFactor(clearingField, biomeId);
            double macroDensity = floraEcologyModel.sampleForestMacroDensity(wx, wz);
            openness = 1.0 - clearingFactor;
            double treePotential = Math.min(1.0, biome.getTreeDensity() / 0.55);
            shadeFactor = Math.clamp(clearingFactor * treePotential * (macroDensity / 1.05), 0.0, 1.0);
            double valleyT = Math.clamp((valleyDepth - 2.0) / 16.0, 0.0, 1.0);
            densityBoost = (0.78 + 0.36 * openness + 0.24 * valleyT)
                * (0.85 + 0.25 * Math.clamp(climate.moisture() * 0.5 + 0.5, 0.0, 1.0));
        }

        double patchNoise = baseNoise.noise2D(wx * 0.065 + 401.0, wz * 0.065 - 219.0);
        double microNoise = detailNoise.noise2D(wx * 0.24 - 97.0, wz * 0.24 + 513.0);
        double patchFactor = Math.clamp(patchNoise * 0.72 + microNoise * 0.35 + 0.50, 0.0, 1.0);
        double effectiveDensity = Math.min(0.88, biome.getFoliageDensity() * densityBoost * 1.42);
        if (patchFactor <= 1.0 - effectiveDensity) {
            return;
        }

        int clusterX = Math.floorDiv(wx, 4);
        int clusterZ = Math.floorDiv(wz, 4);
        double clusterRoll = unitFromSeed(mix64(seed ^ (clusterX * 0x7F4A7C159E3779B9L) ^ (clusterZ * 0x2545F4914F6CDD1DL)));
        double localRoll = unitFromSeed(mix64(seed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L) ^ 0x3C6EF372FE94F82AL));
        double blendRoll = unitFromSeed(mix64(seed ^ (wx * 0xA0761D6478BD642FL) ^ (wz * 0xE7037ED1A0B428DBL)));
        double floraRoll = (blendRoll < 0.65) ? clusterRoll : localRoll;

        List<Biome.WeightedFlora> weights = biome.getGroundFloraWeights();
        double moisture01 = Math.clamp(climate.moisture() * 0.5 + 0.5, 0.0, 1.0);
        double totalWeight = 0.0;
        for (int i = 0; i < weights.size(); i++) {
            Biome.WeightedFlora entry = weights.get(i);
            totalWeight += entry.weight() * floraWeightModifierV4(
                entry.state().getStateId(), openness, shadeFactor, moisture01, surfaceY, maxSlope, surfMat, screeStart, rockLine);
        }
        if (totalWeight <= 0.0) return;

        double target = floraRoll * totalWeight;
        double acc = 0.0;
        int chosenId = -1;
        for (int i = 0; i < weights.size(); i++) {
            Biome.WeightedFlora entry = weights.get(i);
            int id = entry.state().getStateId();
            double w = entry.weight() * floraWeightModifierV4(
                id, openness, shadeFactor, moisture01, surfaceY, maxSlope, surfMat, screeStart, rockLine);
            if (w <= 0.0) continue;
            chosenId = id;
            acc += w;
            if (target < acc) break;
        }
        if (chosenId < 0) return;

        boolean isFern = (chosenId == ID_FERN);
        boolean isDeadBush = (chosenId == ID_DEAD_BUSH);
        double elevSuit = floraEcologyModel.computeFloraSurfaceAndSlopeSuitability(
            surfMat, surfaceY, maxSlope, screeStart, rockLine, isFern, isDeadBush);
        if (elevSuit <= 0.0) return;

        double baseKeep;
        if (isDeadBush) baseKeep = 0.28;
        else if (chosenId == ID_TALL_GRASS) baseKeep = 0.44 + 0.24 * openness;
        else if (isFern) baseKeep = 0.36 + 0.34 * Math.max(shadeFactor, moisture01 * 0.55);
        else baseKeep = 0.20 + 0.42 * openness;

        double keepRoll = unitFromSeed(mix64(seed ^ (wx * 0x94D049BB133111EBL) ^ (wz * 0x517CC1B727220A95L) ^ 0x4F1BBCDCL));
        if (keepRoll > baseKeep * elevSuit) return;

        chunk.setStateId(lx, surfaceY + 1, lz, chosenId);
    }

    private void generateTreesCrossChunkV7(
        Chunk chunk, int cx, int cz, int maxLx, int maxLz, ChunkHeightCache heightCache,
        ClimateParameters[] climates, Biome[] biomes, int[] heights, double[] valleyDepths,
        double[] riverStrengths, double[] bandWarps, int[] slopes, int[] surfaceIds, double[] rockLines,
        WorldHydrologyField.WaterSample[] waterSamples
    ) {
        int chunkMinX = cx * Chunk.SIZE;
        int chunkMinZ = cz * Chunk.SIZE;
        int chunkMaxX = chunkMinX + maxLx - 1;
        int chunkMaxZ = chunkMinZ + maxLz - 1;

        int minCellX = Math.floorDiv(chunkMinX - MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int maxCellX = Math.floorDiv(chunkMaxX + MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int minCellZ = Math.floorDiv(chunkMinZ - MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int maxCellZ = Math.floorDiv(chunkMaxZ + MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int jitterSpan = TREE_CELL_SIZE - 2;

        for (int cellZ = minCellZ; cellZ <= maxCellZ; cellZ++) {
            for (int cellX = minCellX; cellX <= maxCellX; cellX++) {
                long cellSeed = mix64(seed ^ (cellX * 0x9E3779B97F4A7C15L) ^ (cellZ * 0xBF58476D1CE4E5B9L) ^ 0x6C8E9CF570932BD5L);
                int rootWx = cellX * TREE_CELL_SIZE + Math.floorMod((int) cellSeed, jitterSpan);
                int rootWz = cellZ * TREE_CELL_SIZE + Math.floorMod((int) (cellSeed >>> 16), jitterSpan);

                if (rootWx + MAX_TREE_RADIUS < chunkMinX || rootWx - MAX_TREE_RADIUS > chunkMaxX
                        || rootWz + MAX_TREE_RADIUS < chunkMinZ || rootWz - MAX_TREE_RADIUS > chunkMaxZ) {
                    continue;
                }
                if (!bounds.isValidHorizontal(rootWx, rootWz)) {
                    continue;
                }

                int localX = rootWx - chunkMinX;
                int localZ = rootWz - chunkMinZ;
                boolean inChunk = localX >= 0 && localX < maxLx && localZ >= 0 && localZ < maxLz;

                ClimateParameters climate;
                Biome rootBiome;
                int rootY;
                int maxSlope;
                double bandWarp;
                double rockLine;
                double valleyDepth;
                double riverStrength;
                FloraEcologyModel.SurfaceMaterial surfMat;
                boolean rootWetted;

                if (inChunk) {
                    int colIdx = localZ * Chunk.SIZE + localX;
                    climate = climates[colIdx];
                    rootBiome = biomes[colIdx];
                    rootY = heights[colIdx];
                    maxSlope = slopes[colIdx];
                    bandWarp = bandWarps[colIdx];
                    rockLine = rockLines[colIdx];
                    valleyDepth = valleyDepths[colIdx];
                    riverStrength = riverStrengths[colIdx];
                    surfMat = classifySurfaceId(surfaceIds[colIdx]);
                    rootWetted = waterSamples[colIdx].isWetted();
                } else {
                    climate = climateSampler.sample(rootWx, rootWz);
                    BiomeSampler.BlendedTerrainParams bParams = biomeSampler.sampleBlendedParams(climate);
                    RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(rootWx, rootWz, bParams, climate);
                    int baseYInt = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(rootWx, rootWz, detail.rawHeight()));
                    WorldHydrologyField.RawWaterQuery raw = hydrologyField.queryRawWater(rootWx, rootWz, baseYInt);
                    rootY = computeFinalTerrainYV7(baseYInt, raw);
                    rootWetted = raw.kind() != WorldHydrologyField.WaterBodyKind.NONE
                        && raw.waterSurfaceY() != WorldHydrologyField.RawWaterQuery.NO_WATER;
                    heightCache.set(rootWx, rootWz, rootY);
                    int baseIdx = resolveV6BaseIndex(rootWx, rootWz, detail, climate);
                    rootBiome = finalizeV6Biome(rootWx, rootWz, baseIdx, null);
                    int hE = heightCache.get(rootWx + 1, rootWz);
                    int hW = heightCache.get(rootWx - 1, rootWz);
                    int hS = heightCache.get(rootWx, rootWz + 1);
                    int hN = heightCache.get(rootWx, rootWz - 1);
                    maxSlope = Math.max(
                        Math.max(Math.abs(rootY - hE), Math.abs(rootY - hW)),
                        Math.max(Math.abs(rootY - hS), Math.abs(rootY - hN))
                    );
                    bandWarp = detailNoise.noise2D(rootWx * 0.024 + 131.0, rootWz * 0.024 - 87.0) * 10.0;
                    double effTempHalo = BiomeSampler.computeEffectiveTemperature(climate, rootY);
                    rockLine = floraEcologyModel.computeRockLine(bandWarp, effTempHalo);
                    valleyDepth = detail.valleyDepth();
                    riverStrength = detail.riverStrength();
                    if (rootWetted) {
                        surfMat = FloraEcologyModel.SurfaceMaterial.SAND;
                    } else {
                        WorldGeographyField.GeographySample gs = geographyField.sample(rootWx, rootWz);
                        double strataRoll = detailNoise.noise2D(rootWx * 0.14 - 47.0, rootWz * 0.14 + 73.0);
                        double snowLine = floraEcologyModel.computeSnowLine(bandWarp, effTempHalo);
                        boolean highGlacier = rootY >= snowLine + 14.0 && maxSlope <= 1
                            && detailNoise.noise2D(rootWx * 0.06 + 211.0, rootWz * 0.06 - 157.0) > 0.36;
                        boolean snowCap = rootY >= snowLine && maxSlope <= 2;
                        boolean snowPatch = !snowCap && rootY >= snowLine - 10.0 && maxSlope <= 1
                            && (strataRoll + (rootY - (snowLine - 10.0)) / 10.0) > 0.72;
                        double rockScore = (rootY - rockLine) / 14.0 + Math.max(0, maxSlope - 1) * 0.42 + strataRoll * 0.35;
                        boolean isAlpineRock = !"desert".equals(rootBiome.getId()) && (rootY >= rockLine
                            || (maxSlope >= 3 && rootY >= 88)
                            || (maxSlope == 2 && rockScore > 0.32 && rootY >= 92));
                        int[] res = resolveV6Surface(rootWx, rootWz, Math.max(SEA_LEVEL + 1, rootY), maxSlope,
                            rootBiome.getId(), false, gs.distQualifyingOcean(),
                            rootBiome.getSurfaceBlock().getStateId(), rootBiome.getSubsurfaceBlock().getStateId(),
                            rootBiome.getDeepBlock().getStateId(), strataRoll, rockLine,
                            highGlacier, snowCap, snowPatch, false, isAlpineRock);
                        surfMat = classifySurfaceId(res[0]);
                    }
                }

                if (rootWetted || rootBiome == null || rootBiome.getTreeDensity() <= 0.0 || rootBiome.getTreeSpeciesWeights().isEmpty()) {
                    continue;
                }
                if (surfMat.isHostileToVegetation() || rootY >= rockLine) {
                    continue;
                }

                double effTemp = BiomeSampler.computeEffectiveTemperature(climate, rootY);
                double treeLine = floraEcologyModel.computeTreeLine(bandWarp, climate.temperature(), climate.moisture(), effTemp);
                if (floraEcologyModel.computeTreeAltitudeSuitability(rootY, treeLine) <= 0.0) {
                    continue;
                }

                String biomeId = rootBiome.getId();
                double clearingField = floraEcologyModel.sampleClearingField(rootWx, rootWz);
                double clearingFactor = floraEcologyModel.computeClearingFactor(clearingField, biomeId);
                if (clearingFactor <= 0.0) {
                    continue;
                }

                int treeSeed = (int) (mix64(cellSeed ^ 0x13198A2E03707344L) & 0x7FFFFFFFL);
                double warpX = detailNoise.noise2D(rootWx * 0.02 + 71.0, rootWz * 0.02 - 43.0) * 18.0;
                double warpZ = detailNoise.noise2D(rootWx * 0.02 - 29.0, rootWz * 0.02 + 91.0) * 18.0;
                int gx = Math.floorDiv((int) Math.floor(rootWx + warpX), 48);
                int gz = Math.floorDiv((int) Math.floor(rootWz + warpZ), 48);
                double groveRoll = unitFromSeed(mix64(seed ^ (gx * 0x517CC1B727220A95L) ^ (gz * 0x94D049BB133111EBL)));
                double localRoll = unitFromSeed(mix64(((long) treeSeed) ^ (rootWx * 0x9E3779B97F4A7C15L) ^ (rootWz * 0xBF58476D1CE4E5B9L)));
                double blendRoll = unitFromSeed(mix64(((long) treeSeed) ^ 0xD6E8FEB86659FD93L ^ (rootWx * 31L + rootWz * 17L)));
                double finalRoll = (blendRoll < 0.62) ? groveRoll : localRoll;

                Biome.TreeSpecies species = floraEcologyModel.selectElevationAdjustedSpecies(rootBiome, rootY, treeLine, finalRoll);
                if (species == null) {
                    continue;
                }

                double envSuit = floraEcologyModel.computeEnvironmentalSuitability(
                    biomeId, surfMat, Math.max(SEA_LEVEL + 3, rootY), maxSlope, rockLine, treeLine, valleyDepth, riverStrength, species);
                if (envSuit <= 0.0) {
                    continue;
                }

                double macroDensity = floraEcologyModel.sampleForestMacroDensity(rootWx, rootWz);
                double effectiveDensity = Math.clamp(
                    rootBiome.getTreeDensity() * envSuit * macroDensity * clearingFactor, 0.0, 1.0);
                double spawnRoll = unitFromSeed(mix64(cellSeed ^ 0x243F6A8885A308D3L));
                if (spawnRoll >= effectiveDensity) {
                    continue;
                }

                TreeType type = TreeType.fromBiomeSpecies(species);
                if (type == TreeType.DARK_OAK && !isValidDarkOakFootprintV7(
                        rootWx, rootWz, rootY, chunkMinX, chunkMinZ, maxLx, maxLz,
                        heightCache, heights, surfaceIds, waterSamples)) {
                    continue;
                }

                boolean stunted = (type == TreeType.SPRUCE) && (
                    "static_moor".equals(biomeId)
                        || "mirror_tarn".equals(biomeId)
                        || surfMat == FloraEcologyModel.SurfaceMaterial.COARSE_DIRT
                        || rootY >= treeLine - 18.0
                );

                placeOrganicTreeV2(chunk, chunkMinX, chunkMinZ, maxLx, maxLz,
                    rootWx, rootY, rootWz, type, treeSeed, true, heightCache, TREE_PRIORITY_SOIL_V4, stunted);
            }
        }
    }

    private boolean isValidDarkOakFootprintV7(
        int rootWx, int rootWz, int rootY, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
        ChunkHeightCache heightCache, int[] heights, int[] surfaceIds, WorldHydrologyField.WaterSample[] waterSamples
    ) {
        int minH = rootY;
        int maxH = rootY;
        int maxCornerDiff = floraEcologyModel.getParameters().surfaceSlope().maxDarkOakSlope();
        for (int oz = 0; oz <= 1; oz++) {
            for (int ox = 0; ox <= 1; ox++) {
                if (ox == 0 && oz == 0) continue;
                int wx = rootWx + ox;
                int wz = rootWz + oz;
                if (!bounds.isValidHorizontal(wx, wz)) return false;
                int lx = wx - chunkMinX;
                int lz = wz - chunkMinZ;
                int h;
                boolean wetted;
                FloraEcologyModel.SurfaceMaterial mat;
                if (lx >= 0 && lx < maxLx && lz >= 0 && lz < maxLz) {
                    int idx = lz * Chunk.SIZE + lx;
                    h = heights[idx];
                    wetted = waterSamples[idx].isWetted();
                    mat = classifySurfaceId(surfaceIds[idx]);
                } else {
                    ClimateParameters c = climateSampler.sample(wx, wz);
                    BiomeSampler.BlendedTerrainParams bp = biomeSampler.sampleBlendedParams(c);
                    RegionalTerrainV3.SampleDetail d = regionalTerrainV3.sampleDetail(wx, wz, bp, c);
                    int baseYInt = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(wx, wz, d.rawHeight()));
                    WorldHydrologyField.RawWaterQuery raw = hydrologyField.queryRawWater(wx, wz, baseYInt);
                    h = computeFinalTerrainYV7(baseYInt, raw);
                    wetted = raw.kind() != WorldHydrologyField.WaterBodyKind.NONE
                        && raw.waterSurfaceY() != WorldHydrologyField.RawWaterQuery.NO_WATER;
                    heightCache.set(wx, wz, h);
                    if (wetted) return false;
                    Biome b = finalizeV6Biome(wx, wz, resolveV6BaseIndex(wx, wz, d, c), null);
                    int s = Math.max(
                        Math.max(Math.abs(h - heightCache.get(wx + 1, wz)), Math.abs(h - heightCache.get(wx - 1, wz))),
                        Math.max(Math.abs(h - heightCache.get(wx, wz + 1)), Math.abs(h - heightCache.get(wx, wz - 1)))
                    );
                    double bw = detailNoise.noise2D(wx * 0.024 + 131.0, wz * 0.024 - 87.0) * 10.0;
                    double et = BiomeSampler.computeEffectiveTemperature(c, h);
                    double rl = floraEcologyModel.computeRockLine(bw, et);
                    double sr = detailNoise.noise2D(wx * 0.14 - 47.0, wz * 0.14 + 73.0);
                    double sl = floraEcologyModel.computeSnowLine(bw, et);
                    boolean hg = h >= sl + 14.0 && s <= 1 && detailNoise.noise2D(wx * 0.06 + 211.0, wz * 0.06 - 157.0) > 0.36;
                    boolean sc = h >= sl && s <= 2;
                    boolean sp = !sc && h >= sl - 10.0 && s <= 1 && (sr + (h - (sl - 10.0)) / 10.0) > 0.72;
                    boolean ar = !"desert".equals(b.getId()) && (h >= rl || (s >= 3 && h >= 88)
                        || (s == 2 && ((h - rl) / 14.0 + Math.max(0, s - 1) * 0.42 + sr * 0.35) > 0.32 && h >= 92));
                    int[] res = resolveV6Surface(wx, wz, Math.max(SEA_LEVEL + 1, h), s, b.getId(), false,
                        geographyField.sample(wx, wz).distQualifyingOcean(),
                        b.getSurfaceBlock().getStateId(), b.getSubsurfaceBlock().getStateId(),
                        b.getDeepBlock().getStateId(), sr, rl, hg, sc, sp, false, ar);
                    mat = classifySurfaceId(res[0]);
                }
                if (wetted || !mat.isRichSoil()) return false;
                minH = Math.min(minH, h);
                maxH = Math.max(maxH, h);
            }
        }
        return (maxH - minH) <= maxCornerDiff;
    }

    /**
     * Zero-allocation surface state ID to {@link FloraEcologyModel.SurfaceMaterial} lookup.
     */
    private static FloraEcologyModel.SurfaceMaterial classifySurfaceId(int stateId) {
        if (stateId == ID_GRASS) return FloraEcologyModel.SurfaceMaterial.GRASS;
        if (stateId == ID_DIRT) return FloraEcologyModel.SurfaceMaterial.DIRT;
        if (stateId == ID_MOSS_BLOCK) return FloraEcologyModel.SurfaceMaterial.MOSS;
        if (stateId == ID_COARSE_DIRT) return FloraEcologyModel.SurfaceMaterial.COARSE_DIRT;
        if (stateId == ID_SAND) return FloraEcologyModel.SurfaceMaterial.SAND;
        if (stateId == ID_GRAVEL) return FloraEcologyModel.SurfaceMaterial.GRAVEL;
        if (stateId == ID_SNOW) return FloraEcologyModel.SurfaceMaterial.SNOW;
        if (stateId == ID_PACKED_ICE) return FloraEcologyModel.SurfaceMaterial.PACKED_ICE;
        if (stateId == ID_WATER) return FloraEcologyModel.SurfaceMaterial.WATER;
        if (stateId == ID_STONE || stateId == ID_ANDESITE || stateId == ID_DIORITE || stateId == ID_COBBLESTONE) {
            return FloraEcologyModel.SurfaceMaterial.ROCK;
        }
        return FloraEcologyModel.SurfaceMaterial.OTHER;
    }

    /**
     * Deterministically resolves the V4 surface material for an out-of-chunk coordinate so
     * neighboring chunks agree bit-for-bit on tree root eligibility (including 2x2 Dark Oak corners).
     */
    private FloraEcologyModel.SurfaceMaterial resolveV4SurfaceMaterial(
        int wx, int wz, int surfaceY, int maxSlope, Biome biome, ClimateParameters climate,
        double bandWarp, double rockLine, double screeStart
    ) {
        double effTemp = BiomeSampler.computeEffectiveTemperature(climate, surfaceY);
        double snowLine = floraEcologyModel.computeSnowLine(bandWarp, effTemp);
        double strataRoll = detailNoise.noise2D(wx * 0.14 - 47.0, wz * 0.14 + 73.0);
        String biomeId = biome.getId();
        boolean isMirrorTarn = "mirror_tarn".equals(biomeId);
        boolean isDesert = "desert".equals(biomeId);
        boolean isMountains = "mountains".equals(biomeId);
        boolean isDriftcoast = "driftcoast".equals(biomeId);

        if (surfaceY <= SEA_LEVEL) return FloraEcologyModel.SurfaceMaterial.WATER;
        if (!geographyV6 && surfaceY <= SEA_LEVEL + 2) {
            boolean frozenEdge = isMirrorTarn && surfaceY <= SEA_LEVEL + 2 && effTemp < -0.22 && strataRoll > 0.05;
            if (frozenEdge) return FloraEcologyModel.SurfaceMaterial.PACKED_ICE;
            double shoreGravel = detailNoise.noise2D(wx * 0.12 + 109.0, wz * 0.12 + 277.0);
            return shoreGravel > 0.65 ? FloraEcologyModel.SurfaceMaterial.GRAVEL : classifySurfaceId(biome.getUnderwaterBlock().getStateId());
        }
        boolean highGlacier = surfaceY >= snowLine + 14.0 && maxSlope <= 1
            && detailNoise.noise2D(wx * 0.06 + 211.0, wz * 0.06 - 157.0) > 0.36;
        if (highGlacier) return FloraEcologyModel.SurfaceMaterial.PACKED_ICE;
        boolean snowCap = surfaceY >= snowLine && maxSlope <= 2;
        boolean snowPatch = !snowCap && surfaceY >= snowLine - 10.0 && maxSlope <= 1
            && (strataRoll + (surfaceY - (snowLine - 10.0)) / 10.0) > 0.72;
        if (snowCap || snowPatch) return FloraEcologyModel.SurfaceMaterial.SNOW;
        boolean isAlpineRock;
        if (geographyV6) {
            double rockScore = (surfaceY - rockLine) / 14.0 + Math.max(0, maxSlope - 1) * 0.42 + strataRoll * 0.35;
            isAlpineRock = !isDesert && (surfaceY >= rockLine
                || (maxSlope >= 3 && surfaceY >= 88)
                || (maxSlope == 2 && rockScore > 0.32 && surfaceY >= 92));
        } else {
            isAlpineRock = surfaceY >= rockLine || (maxSlope >= 2 && surfaceY >= 96);
        }
        if (geographyV6) {
            int surfaceBlockId = biome.getSurfaceBlock().getStateId();
            int subsurfaceBlockId = biome.getSubsurfaceBlock().getStateId();
            int deepBlockId = biome.getDeepBlock().getStateId();
            if (isMountains && !highGlacier && !snowCap && !snowPatch && !isAlpineRock
                    && surfaceY > SEA_LEVEL + 2 && surfaceY < screeStart + 4.0 && maxSlope <= 1) {
                surfaceBlockId = (strataRoll > 0.05 || climate.moisture() > 0.05) ? ID_MOSS_BLOCK : ID_GRASS;
                subsurfaceBlockId = ID_DIRT;
            }
            WorldGeographyField.GeographySample gs = geographyField.sample(wx, wz);
            boolean frozenEdge = isMirrorTarn && surfaceY <= SEA_LEVEL + 2 && effTemp < -0.22 && strataRoll > 0.05;
            int[] v6Res = resolveV6Surface(wx, wz, surfaceY, maxSlope, biomeId,
                gs.hasFlag(WorldGeographyField.QUALIFYING_OCEAN_MASK), gs.distQualifyingOcean(),
                surfaceBlockId, subsurfaceBlockId, deepBlockId, strataRoll, rockLine,
                highGlacier, snowCap, snowPatch, frozenEdge, isAlpineRock);
            return (surfaceY <= SEA_LEVEL) ? FloraEcologyModel.SurfaceMaterial.WATER : classifySurfaceId(v6Res[0]);
        }
        if (isAlpineRock) {
            if (maxSlope <= 1 && strataRoll > 0.48 && surfaceY < rockLine + 16.0) {
                return FloraEcologyModel.SurfaceMaterial.COARSE_DIRT;
            }
            return FloraEcologyModel.SurfaceMaterial.ROCK;
        }
        if (!isDesert && surfaceY >= screeStart && surfaceY > SEA_LEVEL + 2) {
            double t = (surfaceY - screeStart) / Math.max(1.0, rockLine - screeStart);
            double mix = t + strataRoll * 0.48;
            if (mix > 0.85) return FloraEcologyModel.SurfaceMaterial.ROCK;
            if (mix > 0.42) return FloraEcologyModel.SurfaceMaterial.COARSE_DIRT;
        }
        if (isMountains && maxSlope <= 1 && surfaceY < screeStart + 4.0) {
            return (strataRoll > 0.05 || climate.moisture() > 0.05)
                ? FloraEcologyModel.SurfaceMaterial.MOSS
                : FloraEcologyModel.SurfaceMaterial.GRASS;
        }
        if (isDriftcoast && surfaceY >= SEA_LEVEL + 6 && maxSlope <= 1
                && detailNoise.noise2D(wx * 0.05 + 313.0, wz * 0.05 - 179.0) > 0.20) {
            return FloraEcologyModel.SurfaceMaterial.GRASS;
        }
        return classifySurfaceId(biome.getSurfaceBlock().getStateId());
    }

    /**
     * V4 ecological ground flora placement coupled to elevation, slope, moisture,
     * valley shelter, forest macro-density, and irregular clearing openness.
     */
    private void placeGroundFloraV4(
        Chunk chunk, int lx, int surfaceY, int lz, int wx, int wz,
        int surfaceBlockId, Biome biome, ClimateParameters climate,
        int maxSlope, double screeStart, double rockLine, double valleyDepth
    ) {
        if (biome == null || biome.getFoliageDensity() <= 0.0 || biome.getGroundFloraWeights().isEmpty()) {
            return;
        }
        if (surfaceY + 1 >= Chunk.HEIGHT || surfaceY <= SEA_LEVEL || surfaceY >= rockLine) {
            return;
        }
        if (maxSlope > floraEcologyModel.getParameters().surfaceSlope().maxFloraSlope()) {
            return;
        }
        FloraEcologyModel.SurfaceMaterial surfMat = classifySurfaceId(surfaceBlockId);
        if (surfMat.isHostileToVegetation()) {
            return;
        }

        String biomeId = biome.getId();
        boolean isDesert = "desert".equals(biomeId);

        double openness = 1.0;
        double shadeFactor = 0.0;
        double densityBoost = 1.0;
        if (!isDesert) {
            double clearingField = floraEcologyModel.sampleClearingField(wx, wz);
            double clearingFactor = floraEcologyModel.computeClearingFactor(clearingField, biomeId);
            double macroDensity = floraEcologyModel.sampleForestMacroDensity(wx, wz);
            openness = 1.0 - clearingFactor;
            double treePotential = Math.min(1.0, biome.getTreeDensity() / 0.55);
            shadeFactor = Math.clamp(clearingFactor * treePotential * (macroDensity / 1.05), 0.0, 1.0);
            double valleyT = Math.clamp((valleyDepth - 2.0) / 16.0, 0.0, 1.0);
            densityBoost = (0.78 + 0.36 * openness + 0.24 * valleyT) * (0.85 + 0.25 * Math.clamp(climate.moisture() * 0.5 + 0.5, 0.0, 1.0));
        }

        double patchNoise = baseNoise.noise2D(wx * 0.065 + 401.0, wz * 0.065 - 219.0);
        double microNoise = detailNoise.noise2D(wx * 0.24 - 97.0, wz * 0.24 + 513.0);
        double patchFactor = Math.clamp(patchNoise * 0.72 + microNoise * 0.35 + 0.50, 0.0, 1.0);
        double effectiveDensity = Math.min(0.88, biome.getFoliageDensity() * densityBoost * 1.42);
        double patchThreshold = 1.0 - effectiveDensity;
        if (patchFactor <= patchThreshold) {
            return;
        }

        // Drifting 4x4 pockets (65%) blended with per-column variation (35%)
        int clusterX = Math.floorDiv(wx, 4);
        int clusterZ = Math.floorDiv(wz, 4);
        double clusterRoll = unitFromSeed(mix64(seed ^ (clusterX * 0x7F4A7C159E3779B9L) ^ (clusterZ * 0x2545F4914F6CDD1DL)));
        double localRoll = unitFromSeed(mix64(seed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L) ^ 0x3C6EF372FE94F82AL));
        double blendRoll = unitFromSeed(mix64(seed ^ (wx * 0xA0761D6478BD642FL) ^ (wz * 0xE7037ED1A0B428DBL)));
        double floraRoll = (blendRoll < 0.65) ? clusterRoll : localRoll;

        // Zero-allocation ecology-modulated ground flora selection
        List<Biome.WeightedFlora> weights = biome.getGroundFloraWeights();
        double moisture01 = Math.clamp(climate.moisture() * 0.5 + 0.5, 0.0, 1.0);
        double totalWeight = 0.0;
        for (int i = 0; i < weights.size(); i++) {
            Biome.WeightedFlora entry = weights.get(i);
            int id = entry.state().getStateId();
            double mod = floraWeightModifierV4(id, openness, shadeFactor, moisture01, surfaceY, maxSlope, surfMat, screeStart, rockLine);
            totalWeight += entry.weight() * mod;
        }
        if (totalWeight <= 0.0) {
            return;
        }
        double target = floraRoll * totalWeight;
        double acc = 0.0;
        int chosenId = -1;
        for (int i = 0; i < weights.size(); i++) {
            Biome.WeightedFlora entry = weights.get(i);
            int id = entry.state().getStateId();
            double mod = floraWeightModifierV4(id, openness, shadeFactor, moisture01, surfaceY, maxSlope, surfMat, screeStart, rockLine);
            double w = entry.weight() * mod;
            if (w <= 0.0) continue;
            chosenId = id;
            acc += w;
            if (target < acc) break;
        }
        if (chosenId < 0) {
            return;
        }

        boolean isFern = (chosenId == ID_FERN);
        boolean isDeadBush = (chosenId == ID_DEAD_BUSH);
        double elevSuit = floraEcologyModel.computeFloraSurfaceAndSlopeSuitability(
            surfMat, surfaceY, maxSlope, screeStart, rockLine, isFern, isDeadBush);
        if (elevSuit <= 0.0) {
            return;
        }

        double baseKeep;
        if (isDeadBush) {
            baseKeep = 0.28;
        } else if (chosenId == ID_TALL_GRASS) {
            baseKeep = 0.44 + 0.24 * openness;
        } else if (isFern) {
            baseKeep = 0.36 + 0.34 * Math.max(shadeFactor, moisture01 * 0.55);
        } else {
            // Wildflowers concentrate in sunlit meadows, clearings, and woodland edges
            baseKeep = 0.20 + 0.42 * openness;
        }
        double keepChance = baseKeep * elevSuit;
        double keepRoll = unitFromSeed(mix64(seed ^ (wx * 0x94D049BB133111EBL) ^ (wz * 0x517CC1B727220A95L) ^ 0x4F1BBCDCL));
        if (keepRoll > keepChance) {
            return;
        }

        chunk.setStateId(lx, surfaceY + 1, lz, chosenId);
    }

    private double floraWeightModifierV4(
        int floraId, double openness, double shadeFactor, double moisture01,
        int surfaceY, int maxSlope, FloraEcologyModel.SurfaceMaterial surfMat,
        double screeStart, double rockLine
    ) {
        boolean isFern = (floraId == ID_FERN);
        boolean isDeadBush = (floraId == ID_DEAD_BUSH);
        double suit = floraEcologyModel.computeFloraSurfaceAndSlopeSuitability(
            surfMat, surfaceY, maxSlope, screeStart, rockLine, isFern, isDeadBush);
        if (suit <= 0.0) {
            return 0.0;
        }
        double ecoMod;
        if (isDeadBush) {
            ecoMod = 1.0;
        } else if (isFern) {
            // Ferns thrive under moist, sheltered, shaded canopies and persist higher on cool slopes
            ecoMod = 0.35 + 1.15 * shadeFactor + 0.35 * moisture01;
        } else if (floraId == ID_TALL_GRASS) {
            ecoMod = 0.55 + 0.65 * openness;
        } else {
            // Meadow wildflowers strongly favor open clearings, valleys, and woodland edges
            ecoMod = 0.28 + 1.22 * openness;
        }
        return suit * ecoMod;
    }

    /**
     * V4 deterministic cross-chunk tree generation integrated with {@link FloraEcologyModel}.
     * Preserves {@code TREE_CELL_SIZE = 7} and {@code MAX_TREE_RADIUS = 6}, reuses cached
     * in-chunk column arrays, and guarantees bit-for-bit agreement across chunk borders.
     */
    private void generateTreesCrossChunkV4(
        Chunk chunk, int cx, int cz, int maxLx, int maxLz, ChunkHeightCache heightCache,
        ClimateParameters[] climates, Biome[] biomes, int[] heights, double[] valleyDepths,
        double[] riverStrengths, double[] bandWarps, int[] slopes, int[] surfaceIds, double[] rockLines
    ) {
        int chunkMinX = cx * Chunk.SIZE;
        int chunkMinZ = cz * Chunk.SIZE;
        int chunkMaxX = chunkMinX + maxLx - 1;
        int chunkMaxZ = chunkMinZ + maxLz - 1;

        int minCellX = Math.floorDiv(chunkMinX - MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int maxCellX = Math.floorDiv(chunkMaxX + MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int minCellZ = Math.floorDiv(chunkMinZ - MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int maxCellZ = Math.floorDiv(chunkMaxZ + MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int jitterSpan = TREE_CELL_SIZE - 2; // Wider natural jitter while preventing trunk overlaps

        for (int cellZ = minCellZ; cellZ <= maxCellZ; cellZ++) {
            for (int cellX = minCellX; cellX <= maxCellX; cellX++) {
                long cellSeed = mix64(seed ^ (cellX * 0x9E3779B97F4A7C15L) ^ (cellZ * 0xBF58476D1CE4E5B9L) ^ 0x6C8E9CF570932BD5L);
                int rootWx = cellX * TREE_CELL_SIZE + Math.floorMod((int) cellSeed, jitterSpan);
                int rootWz = cellZ * TREE_CELL_SIZE + Math.floorMod((int) (cellSeed >>> 16), jitterSpan);

                if (rootWx + MAX_TREE_RADIUS < chunkMinX || rootWx - MAX_TREE_RADIUS > chunkMaxX
                        || rootWz + MAX_TREE_RADIUS < chunkMinZ || rootWz - MAX_TREE_RADIUS > chunkMaxZ) {
                    continue;
                }
                if (!bounds.isValidHorizontal(rootWx, rootWz)) {
                    continue;
                }

                // Reuse cached in-chunk column data; compute lazily for neighbor halo roots
                int localX = rootWx - chunkMinX;
                int localZ = rootWz - chunkMinZ;
                boolean inChunk = localX >= 0 && localX < maxLx && localZ >= 0 && localZ < maxLz;

                ClimateParameters climate;
                Biome rootBiome;
                int rootY;
                int maxSlope;
                double bandWarp;
                double rockLine;
                double valleyDepth;
                double riverStrength;
                FloraEcologyModel.SurfaceMaterial surfMat;

                if (inChunk) {
                    int colIdx = localZ * Chunk.SIZE + localX;
                    climate = climates[colIdx];
                    rootBiome = biomes[colIdx];
                    rootY = heights[colIdx];
                    maxSlope = slopes[colIdx];
                    bandWarp = bandWarps[colIdx];
                    rockLine = rockLines[colIdx];
                    valleyDepth = valleyDepths[colIdx];
                    riverStrength = riverStrengths[colIdx];
                    surfMat = classifySurfaceId(surfaceIds[colIdx]);
                } else {
                    climate = climateSampler.sample(rootWx, rootWz);
                    BiomeSampler.BlendedTerrainParams bParams = biomeSampler.sampleBlendedParams(climate);
                    RegionalTerrainV3.SampleDetail detail = regionalTerrainV3.sampleDetail(rootWx, rootWz, bParams, climate);
                    rootY = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(rootWx, rootWz, detail.rawHeight()));
                    heightCache.set(rootWx, rootWz, rootY);
                    rootBiome = modifierPipeline.applyBiomeModifiers(
                        rootWx, rootWz, resolveEcologyBiome(rootWx, rootWz, detail, rootY, climate));
                    int hE = heightCache.get(rootWx + 1, rootWz);
                    int hW = heightCache.get(rootWx - 1, rootWz);
                    int hS = heightCache.get(rootWx, rootWz + 1);
                    int hN = heightCache.get(rootWx, rootWz - 1);
                    maxSlope = Math.max(
                        Math.max(Math.abs(rootY - hE), Math.abs(rootY - hW)),
                        Math.max(Math.abs(rootY - hS), Math.abs(rootY - hN))
                    );
                    bandWarp = detailNoise.noise2D(rootWx * 0.024 + 131.0, rootWz * 0.024 - 87.0) * 10.0;
                    double effTempHalo = BiomeSampler.computeEffectiveTemperature(climate, rootY);
                    rockLine = floraEcologyModel.computeRockLine(bandWarp, effTempHalo);
                    valleyDepth = detail.valleyDepth();
                    riverStrength = detail.riverStrength();
                    surfMat = resolveV4SurfaceMaterial(rootWx, rootWz, rootY, maxSlope, rootBiome, climate,
                        bandWarp, rockLine, floraEcologyModel.computeScreeStart(rockLine));
                }

                if (rootBiome == null || rootBiome.getTreeDensity() <= 0.0 || rootBiome.getTreeSpeciesWeights().isEmpty()) {
                    continue;
                }
                if (surfMat.isHostileToVegetation() || rootY < SEA_LEVEL + 3 || rootY >= rockLine) {
                    continue;
                }

                double effTemp = BiomeSampler.computeEffectiveTemperature(climate, rootY);
                double treeLine = floraEcologyModel.computeTreeLine(bandWarp, climate.temperature(), climate.moisture(), effTemp);
                double altFactor = floraEcologyModel.computeTreeAltitudeSuitability(rootY, treeLine);
                if (altFactor <= 0.0) {
                    continue;
                }

                String biomeId = rootBiome.getId();
                double clearingField = floraEcologyModel.sampleClearingField(rootWx, rootWz);
                double clearingFactor = floraEcologyModel.computeClearingFactor(clearingField, biomeId);
                if (clearingFactor <= 0.0) {
                    continue;
                }

                // Deterministic species selection using grove coherence + elevation-adjusted biome weights
                int treeSeed = (int) (mix64(cellSeed ^ 0x13198A2E03707344L) & 0x7FFFFFFFL);
                double warpX = detailNoise.noise2D(rootWx * 0.02 + 71.0, rootWz * 0.02 - 43.0) * 18.0;
                double warpZ = detailNoise.noise2D(rootWx * 0.02 - 29.0, rootWz * 0.02 + 91.0) * 18.0;
                int gx = Math.floorDiv((int) Math.floor(rootWx + warpX), 48);
                int gz = Math.floorDiv((int) Math.floor(rootWz + warpZ), 48);
                double groveRoll = unitFromSeed(mix64(seed ^ (gx * 0x517CC1B727220A95L) ^ (gz * 0x94D049BB133111EBL)));
                double localRoll = unitFromSeed(mix64(((long) treeSeed) ^ (rootWx * 0x9E3779B97F4A7C15L) ^ (rootWz * 0xBF58476D1CE4E5B9L)));
                double blendRoll = unitFromSeed(mix64(((long) treeSeed) ^ 0xD6E8FEB86659FD93L ^ (rootWx * 31L + rootWz * 17L)));
                double finalRoll = (blendRoll < 0.62) ? groveRoll : localRoll;

                Biome.TreeSpecies species = floraEcologyModel.selectElevationAdjustedSpecies(rootBiome, rootY, treeLine, finalRoll);
                if (species == null) {
                    continue;
                }

                double envSuit = floraEcologyModel.computeEnvironmentalSuitability(
                    biomeId, surfMat, rootY, maxSlope, rockLine, treeLine, valleyDepth, riverStrength, species);
                if (envSuit <= 0.0) {
                    continue;
                }

                double macroDensity = floraEcologyModel.sampleForestMacroDensity(rootWx, rootWz);
                double effectiveDensity = Math.clamp(
                    rootBiome.getTreeDensity() * envSuit * macroDensity * clearingFactor, 0.0, 1.0);
                double spawnRoll = unitFromSeed(mix64(cellSeed ^ 0x243F6A8885A308D3L));
                if (spawnRoll >= effectiveDensity) {
                    continue;
                }

                // Strict multi-column soil & slope validation for 2x2 Dark Oak roots
                TreeType type = TreeType.fromBiomeSpecies(species);
                if (type == TreeType.DARK_OAK && !isValidDarkOakFootprintV4(
                        rootWx, rootWz, rootY, chunkMinX, chunkMinZ, maxLx, maxLz,
                        heightCache, climates, biomes, heights, bandWarps, slopes, surfaceIds, rockLines)) {
                    continue;
                }

                // Wind-stunted conifer form on Static Moor, scree, and upper alpine timberline
                boolean stunted = (type == TreeType.SPRUCE) && (
                    "static_moor".equals(biomeId)
                        || "mirror_tarn".equals(biomeId)
                        || surfMat == FloraEcologyModel.SurfaceMaterial.COARSE_DIRT
                        || rootY >= treeLine - 18.0
                );

                placeOrganicTreeV2(chunk, chunkMinX, chunkMinZ, maxLx, maxLz,
                    rootWx, rootY, rootWz, type, treeSeed, true, heightCache, TREE_PRIORITY_SOIL_V4, stunted);
            }
        }
    }

    private boolean isValidDarkOakFootprintV4(
        int rootWx, int rootWz, int rootY, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
        ChunkHeightCache heightCache, ClimateParameters[] climates, Biome[] biomes, int[] heights,
        double[] bandWarps, int[] slopes, int[] surfaceIds, double[] rockLines
    ) {
        int minH = rootY;
        int maxH = rootY;
        int maxCornerDiff = floraEcologyModel.getParameters().surfaceSlope().maxDarkOakSlope();
        for (int oz = 0; oz <= 1; oz++) {
            for (int ox = 0; ox <= 1; ox++) {
                if (ox == 0 && oz == 0) continue;
                int wx = rootWx + ox;
                int wz = rootWz + oz;
                if (!bounds.isValidHorizontal(wx, wz)) {
                    return false;
                }
                int lx = wx - chunkMinX;
                int lz = wz - chunkMinZ;
                int h;
                FloraEcologyModel.SurfaceMaterial mat;
                if (lx >= 0 && lx < maxLx && lz >= 0 && lz < maxLz) {
                    int idx = lz * Chunk.SIZE + lx;
                    h = heights[idx];
                    mat = classifySurfaceId(surfaceIds[idx]);
                } else {
                    ClimateParameters c = climateSampler.sample(wx, wz);
                    BiomeSampler.BlendedTerrainParams bp = biomeSampler.sampleBlendedParams(c);
                    RegionalTerrainV3.SampleDetail d = regionalTerrainV3.sampleDetail(wx, wz, bp, c);
                    h = RegionalTerrainV3.clampHeight(modifierPipeline.applyHeightModifiers(wx, wz, d.rawHeight()));
                    heightCache.set(wx, wz, h);
                    Biome b = modifierPipeline.applyBiomeModifiers(wx, wz, resolveEcologyBiome(wx, wz, d, h, c));
                    int s = Math.max(
                        Math.max(Math.abs(h - heightCache.get(wx + 1, wz)), Math.abs(h - heightCache.get(wx - 1, wz))),
                        Math.max(Math.abs(h - heightCache.get(wx, wz + 1)), Math.abs(h - heightCache.get(wx, wz - 1)))
                    );
                    double bw = detailNoise.noise2D(wx * 0.024 + 131.0, wz * 0.024 - 87.0) * 10.0;
                    double et = BiomeSampler.computeEffectiveTemperature(c, h);
                    double rl = floraEcologyModel.computeRockLine(bw, et);
                    mat = resolveV4SurfaceMaterial(wx, wz, h, s, b, c, bw, rl, floraEcologyModel.computeScreeStart(rl));
                }
                if (h < SEA_LEVEL + 3 || !mat.isRichSoil()) {
                    return false;
                }
                minH = Math.min(minH, h);
                maxH = Math.max(maxH, h);
            }
        }
        return (maxH - minH) <= maxCornerDiff;
    }

    private void generateTreesLegacyV1(Chunk chunk, int cx, int cz, int maxLx, int maxLz) {
        int seedHash = Math.abs((cx * 31 + cz) ^ (int) (seed & 0x7FFFFFFF));
        int sampleWx = cx * 16 + 8;
        int sampleWz = cz * 16 + 8;
        Biome centerBiome = biomeSampler.getBiome(sampleWx, sampleWz);

        if (centerBiome.getTreeDensity() > 0.0 && seedHash % 3 <= 1) {
            int t1x = (seedHash >> 2) % 8 + 4;
            int t1z = (seedHash >> 5) % 8 + 4;
            TreeType type1 = pickLegacyTreeTypeV1(centerBiome, cx * 16 + t1x, cz * 16 + t1z, seedHash);
            plantLegacyTreeV1(chunk, cx, cz, t1x, t1z, type1, seedHash, maxLx, maxLz);

            if (centerBiome.getTreeDensity() >= 0.50 && seedHash % 3 == 0) {
                int t2x = ((seedHash >> 7) % 6) + 2;
                int t2z = ((seedHash >> 9) % 6) + 8;
                TreeType type2 = pickLegacyTreeTypeV1(centerBiome, cx * 16 + t2x, cz * 16 + t2z, seedHash ^ 0x55555555);
                plantLegacyTreeV1(chunk, cx, cz, t2x, t2z, type2, seedHash ^ 0xAAAAAAAA, maxLx, maxLz);
            }
        }
    }

    private TreeType pickLegacyTreeTypeV1(Biome biome, int wx, int wz, int seedHash) {
        if ("mountains".equals(biome.getId())) {
            return TreeType.SPRUCE;
        }
        if ("forest".equals(biome.getId())) {
            double speciesNoise = detailNoise.noise2D(wx * 0.03 + 127.0, wz * 0.03 + 311.0);
            if (speciesNoise > 0.35) {
                return TreeType.SPRUCE;
            } else if (speciesNoise < -0.30) {
                return TreeType.DARK_OAK;
            } else if ((seedHash & 1) == 0) {
                return TreeType.BIRCH;
            } else {
                return TreeType.OAK;
            }
        }
        int pick = Math.abs(seedHash >> 3) % 10;
        if (pick < 5) return TreeType.OAK;
        if (pick < 7) return TreeType.BIRCH;
        if (pick < 9) return TreeType.SPRUCE;
        return TreeType.DARK_OAK;
    }

    /**
     * Data-driven tree species selector backed solely by {@link Biome#getTreeSpeciesWeights()}.
     * Combines domain-warped organic grove coherence (62%) with per-tree deterministic variation (38%)
     * while preserving exact uniform sampling across the biome's configured weight distribution.
     */
    public TreeType pickTreeType(Biome biome, int wx, int wz, int seedHash) {
        if (biome == null || biome.getTreeSpeciesWeights().isEmpty()) {
            return null;
        }
        double warpX = detailNoise.noise2D(wx * 0.02 + 71.0, wz * 0.02 - 43.0) * 18.0;
        double warpZ = detailNoise.noise2D(wx * 0.02 - 29.0, wz * 0.02 + 91.0) * 18.0;
        int gx = Math.floorDiv((int) Math.floor(wx + warpX), 48);
        int gz = Math.floorDiv((int) Math.floor(wz + warpZ), 48);
        double groveRoll = unitFromSeed(mix64(seed ^ (gx * 0x517CC1B727220A95L) ^ (gz * 0x94D049BB133111EBL)));
        double localRoll = unitFromSeed(mix64(((long) seedHash) ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L)));
        double blendRoll = unitFromSeed(mix64(((long) seedHash) ^ 0xD6E8FEB86659FD93L ^ (wx * 31L + wz * 17L)));
        double finalRoll = (blendRoll < 0.62) ? groveRoll : localRoll;
        return TreeType.fromBiomeSpecies(biome.selectTreeSpecies(finalRoll));
    }

    /**
     * V2 clustered, substrate-validated, biome-weighted ground flora placement.
     */
    private void placeGroundFloraV2(Chunk chunk, int lx, int surfaceY, int lz, int wx, int wz,
                                    int surfaceBlockId, Biome biome) {
        if (biome == null || biome.getFoliageDensity() <= 0.0 || biome.getGroundFloraWeights().isEmpty()) {
            return;
        }
        if (surfaceY + 1 >= Chunk.HEIGHT) {
            return;
        }

        double patchNoise = baseNoise.noise2D(wx * 0.065 + 401.0, wz * 0.065 - 219.0);
        double microNoise = detailNoise.noise2D(wx * 0.24 - 97.0, wz * 0.24 + 513.0);
        double patchFactor = Math.clamp(patchNoise * 0.72 + microNoise * 0.35 + 0.50, 0.0, 1.0);
        double patchThreshold = 1.0 - Math.min(0.88, biome.getFoliageDensity() * 1.45);
        if (patchFactor <= patchThreshold) {
            return;
        }

        // Drifting 4x4 flower/fern pockets (65%) blended with per-column scatter (35%) — both uniform [0, 1)
        int clusterX = Math.floorDiv(wx, 4);
        int clusterZ = Math.floorDiv(wz, 4);
        double clusterRoll = unitFromSeed(mix64(seed ^ (clusterX * 0x7F4A7C159E3779B9L) ^ (clusterZ * 0x2545F4914F6CDD1DL)));
        double localRoll = unitFromSeed(mix64(seed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L) ^ 0x3C6EF372FE94F82AL));
        double blendRoll = unitFromSeed(mix64(seed ^ (wx * 0xA0761D6478BD642FL) ^ (wz * 0xE7037ED1A0B428DBL)));
        BlockState flora = biome.selectGroundFlora(blendRoll < 0.65 ? clusterRoll : localRoll);
        if (flora == null || !isValidFloraSubstrate(flora, surfaceBlockId)) {
            return;
        }

        // Thin out patches slightly so flora reads naturally instead of solid carpets
        double keepRoll = unitFromSeed(mix64(seed ^ (wx * 0x94D049BB133111EBL) ^ (wz * 0x517CC1B727220A95L) ^ 0x4F1BBCDCL));
        int floraId = flora.getStateId();
        double keepChance;
        if (floraId == ID_DEAD_BUSH) {
            keepChance = 0.28;
        } else if (floraId == ID_TALL_GRASS || floraId == ID_FERN) {
            keepChance = 0.58;
        } else {
            keepChance = 0.42;
        }
        if (keepRoll > keepChance) {
            return;
        }

        chunk.setStateId(lx, surfaceY + 1, lz, floraId);
    }

    private boolean isValidFloraSubstrate(BlockState flora, int surfaceBlockId) {
        if (flora.is(Blocks.DEAD_BUSH)) {
            return surfaceBlockId == ID_SAND || surfaceBlockId == ID_DIRT || (regionalTerrainV3 != null && surfaceBlockId == ID_COARSE_DIRT);
        }
        return surfaceBlockId == ID_GRASS || surfaceBlockId == ID_DIRT || (regionalTerrainV3 != null && surfaceBlockId == ID_MOSS_BLOCK);
    }

    /**
     * V2 deterministic cross-chunk tree generation.
     * Scans jittered world-space anchor cells overlapping {@code [chunkMin - MAX_TREE_RADIUS, chunkMax + MAX_TREE_RADIUS]}
     * in canonical {@code (cellZ, cellX)} order so every chunk writes only its own voxels while adjacent
     * chunks and corners agree bit-for-bit on complete trunks, branches, and canopies.
     */
    private void generateTreesCrossChunkV2(Chunk chunk, int cx, int cz, int maxLx, int maxLz) {
        generateTreesCrossChunkV2(chunk, cx, cz, maxLx, maxLz, null);
    }

    private void generateTreesCrossChunkV2(Chunk chunk, int cx, int cz, int maxLx, int maxLz, ChunkHeightCache heightCache) {
        int chunkMinX = cx * Chunk.SIZE;
        int chunkMinZ = cz * Chunk.SIZE;
        int chunkMaxX = chunkMinX + maxLx - 1;
        int chunkMaxZ = chunkMinZ + maxLz - 1;

        int minCellX = Math.floorDiv(chunkMinX - MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int maxCellX = Math.floorDiv(chunkMaxX + MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int minCellZ = Math.floorDiv(chunkMinZ - MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int maxCellZ = Math.floorDiv(chunkMaxZ + MAX_TREE_RADIUS, TREE_CELL_SIZE);
        int jitterSpan = TREE_CELL_SIZE - 3; // Leaves >= 3-4 block trunk spacing between adjacent cells

        for (int cellZ = minCellZ; cellZ <= maxCellZ; cellZ++) {
            for (int cellX = minCellX; cellX <= maxCellX; cellX++) {
                long cellSeed = mix64(seed ^ (cellX * 0x9E3779B97F4A7C15L) ^ (cellZ * 0xBF58476D1CE4E5B9L) ^ 0x6C8E9CF570932BD5L);
                int rootWx = cellX * TREE_CELL_SIZE + 1 + Math.floorMod((int) cellSeed, jitterSpan);
                int rootWz = cellZ * TREE_CELL_SIZE + 1 + Math.floorMod((int) (cellSeed >>> 16), jitterSpan);

                if (rootWx + MAX_TREE_RADIUS < chunkMinX || rootWx - MAX_TREE_RADIUS > chunkMaxX
                        || rootWz + MAX_TREE_RADIUS < chunkMinZ || rootWz - MAX_TREE_RADIUS > chunkMaxZ) {
                    continue;
                }
                if (!bounds.isValidHorizontal(rootWx, rootWz)) {
                    continue;
                }

                Biome rootBiome = (regionalTerrainV3 != null)
                    ? resolveBiomeAt(rootWx, rootWz)
                    : modifierPipeline.applyBiomeModifiers(rootWx, rootWz, biomeSampler.getBiome(rootWx, rootWz));
                if (rootBiome == null || rootBiome.getTreeDensity() <= 0.0 || rootBiome.getTreeSpeciesWeights().isEmpty()) {
                    continue;
                }

                double spawnRoll = unitFromSeed(mix64(cellSeed ^ 0x243F6A8885A308D3L));
                if (spawnRoll >= rootBiome.getTreeDensity()) {
                    continue;
                }

                int treeSeed = (int) (mix64(cellSeed ^ 0x13198A2E03707344L) & 0x7FFFFFFFL);
                TreeType type = pickTreeType(rootBiome, rootWx, rootWz, treeSeed);
                if (type == null) {
                    continue;
                }

                int rootY = (heightCache != null) ? heightCache.get(rootWx, rootWz) : computeHeight(rootWx, rootWz);
                if (!isValidTreeSiteV2(rootWx, rootWz, rootY, rootBiome, type, heightCache)) {
                    continue;
                }

                placeOrganicTreeV2(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, type, treeSeed, true, heightCache);
            }
        }
    }

    private boolean isValidTreeSiteV2(int rootWx, int rootWz, int rootY, Biome rootBiome, TreeType type, ChunkHeightCache heightCache) {
        if (rootY < SEA_LEVEL + 3) {
            return false; // Reject underwater and beach sand columns
        }

        BlockState surface = rootBiome.getSurfaceBlock();
        boolean soilSurface = surface.is(Blocks.GRASS) || surface.is(Blocks.DIRT)
            || (regionalTerrainV3 != null && surface.is(Blocks.MOSS_BLOCK));
        if (soilSurface) {
            if (rootY > (regionalTerrainV3 != null ? 108 : 115)) return false;
        } else {
            // Rocky high-elevation biomes support hardy coniferous alpine timberlines below Y=104
            if (type != TreeType.SPRUCE || rootY > 104) {
                return false;
            }
            if (detailNoise.noise2D(rootWx * 0.09 + 19.0, rootWz * 0.09 - 47.0) < -0.15) {
                return false;
            }
        }

        if (type == TreeType.DARK_OAK) {
            if (!bounds.isValidHorizontal(rootWx + 1, rootWz)
                    || !bounds.isValidHorizontal(rootWx, rootWz + 1)
                    || !bounds.isValidHorizontal(rootWx + 1, rootWz + 1)) {
                return false;
            }
            int h00 = rootY;
            int h10 = (heightCache != null) ? heightCache.get(rootWx + 1, rootWz) : computeHeight(rootWx + 1, rootWz);
            int h01 = (heightCache != null) ? heightCache.get(rootWx, rootWz + 1) : computeHeight(rootWx, rootWz + 1);
            int h11 = (heightCache != null) ? heightCache.get(rootWx + 1, rootWz + 1) : computeHeight(rootWx + 1, rootWz + 1);
            int minH = Math.min(Math.min(h00, h10), Math.min(h01, h11));
            int maxH = Math.max(Math.max(h00, h10), Math.max(h01, h11));
            return minH >= SEA_LEVEL + 3 && maxH <= 115 && (maxH - minH) <= 2;
        }

        int hE = (heightCache != null) ? heightCache.get(rootWx + 1, rootWz) : computeHeight(rootWx + 1, rootWz);
        int hW = (heightCache != null) ? heightCache.get(rootWx - 1, rootWz) : computeHeight(rootWx - 1, rootWz);
        int hS = (heightCache != null) ? heightCache.get(rootWx, rootWz + 1) : computeHeight(rootWx, rootWz + 1);
        int hN = (heightCache != null) ? heightCache.get(rootWx, rootWz - 1) : computeHeight(rootWx, rootWz - 1);
        int maxSlope = Math.max(
                Math.max(Math.abs(rootY - hE), Math.abs(rootY - hW)),
                Math.max(Math.abs(rootY - hS), Math.abs(rootY - hN))
        );
        return maxSlope <= 3;
    }

    /**
     * Plants a single organic V2 tree clipped strictly to {@code chunk}.
     * Used directly by tests and single-tree callers; cross-chunk world generation invokes
     * {@link #generateTreesCrossChunkV2} so neighboring chunks agree on complete canopies.
     */
    public void plantTree(Chunk chunk, int cx, int cz, int tx, int tz, TreeType type, int seedHash, int maxLx, int maxLz) {
        if (chunk == null || type == null || tx < 0 || tx >= maxLx || tz < 0 || tz >= maxLz) {
            return;
        }

        int wx = cx * Chunk.SIZE + tx;
        int wz = cz * Chunk.SIZE + tz;
        int ty = computeHeight(wx, wz);
        if (ty < SEA_LEVEL + 2 || ty > 115) {
            return;
        }

        BlockState groundState = chunk.getBlockState(tx, ty, tz);
        if (!groundState.is(Blocks.GRASS) && !groundState.is(Blocks.DIRT)) {
            return;
        }

        int cleanSeed = seedHash & 0x7FFFFFFF;
        placeOrganicTreeV2(chunk, cx * Chunk.SIZE, cz * Chunk.SIZE, maxLx, maxLz, wx, ty, wz, type, cleanSeed, false, null);
    }

    private void placeOrganicTreeV2(Chunk chunk, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
                                    int rootWx, int rootY, int rootWz, TreeType type, int treeSeed,
                                    boolean groundDarkOakCorners, ChunkHeightCache heightCache) {
        placeOrganicTreeV2(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, type, treeSeed,
            groundDarkOakCorners, heightCache, TREE_PRIORITY_SOIL, false);
    }

    private void placeOrganicTreeV2(Chunk chunk, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
                                    int rootWx, int rootY, int rootWz, TreeType type, int treeSeed,
                                    boolean groundDarkOakCorners, ChunkHeightCache heightCache,
                                    int soilPriority, boolean stunted) {
        long rng = mix64(((long) treeSeed) ^ (rootWx * 0x9E3779B97F4A7C15L) ^ (rootWz * 0xBF58476D1CE4E5B9L) ^ (type.ordinal() * 0x94D049BB133111EBL));
        int rot = Math.floorMod((int) rng, 4);

        switch (type) {
            case DARK_OAK -> buildOrganicDarkOak(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, rng, rot, groundDarkOakCorners, heightCache, soilPriority);
            case SPRUCE -> buildOrganicSpruce(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, rng, rot, soilPriority, stunted);
            case BIRCH -> buildOrganicBirch(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, rng, rot, soilPriority);
            case OAK -> buildOrganicOak(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, rng, rot, soilPriority);
        }
    }

    private void buildOrganicOak(Chunk chunk, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
                                 int rootWx, int rootY, int rootWz, long rng, int rot, int soilPriority) {
        // Trunk height 4..6 -> total crown height 6..8 (organic woodland variety)
        int trunkHeight = 4 + Math.floorMod((int) (rng >>> 4), 3);
        placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, ID_DIRT, soilPriority);
        for (int y = 1; y <= trunkHeight; y++) {
            placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY + y, rootWz, ID_OAK_LOG, TREE_PRIORITY_LOG);
        }

        // Irregular branching lobe on ~65% of oaks using properly oriented Axis.X / Axis.Z stub logs
        int topY = rootY + trunkHeight;
        int branchDx = 0;
        int branchDz = 0;
        boolean hasBranch = (trunkHeight >= 5) || (Math.floorMod((int) (rng >>> 8), 10) < 6);
        if (hasBranch) {
            int dir = rot;
            branchDx = (dir == 0) ? 1 : (dir == 1 ? -1 : 0);
            branchDz = (dir == 2) ? 1 : (dir == 3 ? -1 : 0);
            int branchLogId = (branchDx != 0) ? ID_OAK_LOG_X : ID_OAK_LOG_Z;
            int by = topY - 1;
            placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx + branchDx, by, rootWz + branchDz, branchLogId, TREE_PRIORITY_LOG);
        }

        // Organic uneven rounded canopy (asymmetric corner cutouts + directional lobe along branch)
        int lobeShiftX = (branchDx != 0) ? branchDx : (Math.floorMod((int) (rng >>> 12), 3) - 1);
        int lobeShiftZ = (branchDz != 0) ? branchDz : (Math.floorMod((int) (rng >>> 14), 3) - 1);

        for (int dy = -2; dy <= 2; dy++) {
            int y = topY + dy;
            int radius = (dy == 2) ? 1 : (dy == -2 ? 2 : 2);
            for (int dx = -radius - 1; dx <= radius + 1; dx++) {
                for (int dz = -radius - 1; dz <= radius + 1; dz++) {
                    int distSq = dx * dx + dz * dz;
                    boolean inBase;
                    if (dy == -2) {
                        // Sparse uneven lower skirt
                        inBase = distSq <= 4 && (Math.abs(dx) + Math.abs(dz) <= 3);
                        if (inBase && ((hashInt(rootWx + dx, y, rootWz + dz, rng) & 3) == 0)) {
                            continue;
                        }
                    } else if (dy == -1 || dy == 0) {
                        // Wide asymmetric middle crown extending subtly toward the branch lobe
                        int effDx = dx - (dy == 0 ? 0 : lobeShiftX);
                        int effDz = dz - (dy == 0 ? 0 : lobeShiftZ);
                        int maxR = (dx * lobeShiftX > 0 || dz * lobeShiftZ > 0) ? 7 : 5;
                        inBase = (distSq <= maxR) || (effDx * effDx + effDz * effDz <= 4 && dy == -1);
                        if (inBase && Math.abs(dx) == 2 && Math.abs(dz) == 2
                                && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x11L) & 1) == 0)) {
                            continue;
                        }
                        if (inBase && distSq >= 6 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x22L) & 3) == 0)) {
                            continue;
                        }
                    } else if (dy == 1) {
                        // Soft domed upper crown
                        inBase = (Math.abs(dx) <= 1 && Math.abs(dz) <= 1)
                                || (distSq <= 4 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x33L) % 5) < 2));
                    } else {
                        // Irregular top crest (never a flat box)
                        inBase = (Math.abs(dx) + Math.abs(dz) <= 1);
                        if (inBase && (dx != 0 || dz != 0)
                                && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x44L) % 3) == 0)) {
                            continue;
                        }
                    }
                    if (inBase) {
                        placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx + dx, y, rootWz + dz, ID_OAK_LEAVES, TREE_PRIORITY_LEAF);
                    }
                }
            }
        }
    }

    private void buildOrganicBirch(Chunk chunk, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
                                   int rootWx, int rootY, int rootWz, long rng, int rot, int soilPriority) {
        // Tall slender pale trunk (5..7 blocks) -> total crown height 7..9 (distinctly narrower than oak)
        int trunkHeight = 5 + Math.floorMod((int) (rng >>> 4), 3);
        placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, ID_DIRT, soilPriority);
        for (int y = 1; y <= trunkHeight; y++) {
            placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY + y, rootWz, ID_BIRCH_LOG, TREE_PRIORITY_LOG);
        }

        int topY = rootY + trunkHeight;
        int driftX = (rot == 0) ? 1 : (rot == 1 ? -1 : 0);
        int driftZ = (rot == 2) ? 1 : (rot == 3 ? -1 : 0);

        // Airy narrow vertical crown (mostly radius 1..2 with gentle feathery asymmetry)
        for (int dy = -3; dy <= 2; dy++) {
            int y = topY + dy;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    int manhattan = Math.abs(dx) + Math.abs(dz);
                    boolean place;
                    if (dy == -3) {
                        // Sparse lower fringe showing off pale bark below
                        place = (manhattan == 1 && (hashInt(rootWx + dx, y, rootWz + dz, rng) & 1) == 0)
                                || (dx == driftX && dz == driftZ);
                    } else if (dy == -2 || dy == -1) {
                        place = (Math.abs(dx) <= 1 && Math.abs(dz) <= 1)
                                || (manhattan == 2 && (dx * driftX > 0 || dz * driftZ > 0 || (hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x55L) % 4) == 0));
                        if (Math.abs(dx) == 1 && Math.abs(dz) == 1 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x66L) % 5) == 0)) {
                            place = false;
                        }
                    } else if (dy == 0) {
                        place = Math.abs(dx) <= 1 && Math.abs(dz) <= 1;
                        if (Math.abs(dx) == 1 && Math.abs(dz) == 1 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x77L) & 1) == 0)) {
                            place = false;
                        }
                    } else if (dy == 1) {
                        place = manhattan <= 1;
                    } else {
                        place = (dx == 0 && dz == 0);
                    }
                    if (place) {
                        placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx + dx, y, rootWz + dz, ID_BIRCH_LEAVES, TREE_PRIORITY_LEAF);
                    }
                }
            }
        }
    }

    private void buildOrganicSpruce(Chunk chunk, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
                                    int rootWx, int rootY, int rootWz, long rng, int rot, int soilPriority, boolean stunted) {
        // Tallest species: trunk 11..14 blocks + pointed spire (7..9 when wind-stunted on moors/timberline)
        int trunkHeight = stunted
            ? 7 + Math.floorMod((int) (rng >>> 4), 3)
            : 11 + Math.floorMod((int) (rng >>> 4), 4);
        placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY, rootWz, ID_DIRT, soilPriority);
        for (int y = 1; y <= trunkHeight; y++) {
            placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, rootY + y, rootWz, ID_SPRUCE_LOG, TREE_PRIORITY_LOG);
        }

        int topY = rootY + trunkHeight;
        // Varied bare lower trunk height (2..4 clear blocks, 1..2 when stunted)
        int bareHeight = stunted
            ? 1 + Math.floorMod((int) (rng >>> 8), 2)
            : 2 + Math.floorMod((int) (rng >>> 8), 3);
        int foliageStartY = rootY + bareHeight + 1;
        int foliageSpan = Math.max(stunted ? 4 : 5, topY - foliageStartY + 1);

        for (int y = foliageStartY; y <= topY + 2; y++) {
            if (y == topY + 2) {
                placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, y, rootWz, ID_SPRUCE_LEAVES, TREE_PRIORITY_LEAF);
                continue;
            }
            if (y == topY + 1) {
                placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, y, rootWz, ID_SPRUCE_LEAVES, TREE_PRIORITY_LEAF);
                // Optional delicate cardinal needle tuft on 50% of trees
                if ((rng & 0x1000L) != 0) {
                    int nx = (rot == 0) ? 1 : (rot == 1 ? -1 : 0);
                    int nz = (rot == 2) ? 1 : (rot == 3 ? -1 : 0);
                    placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx + nx, y - 1, rootWz + nz, ID_SPRUCE_LEAVES, TREE_PRIORITY_LEAF);
                }
                continue;
            }

            // Layered conical bough rhythm: alternate wide outward whorl and tight inner waist
            int heightFromBottom = y - foliageStartY;
            double progress = (double) heightFromBottom / (double) Math.max(1, foliageSpan);
            int phase = (heightFromBottom + (rot & 1)) % 2;
            int radius;
            if (progress < 0.25) {
                radius = (phase == 0) ? (stunted ? 2 : 3) : 2;
            } else if (progress < 0.55) {
                radius = (phase == 0) ? 2 : 1;
            } else if (progress < 0.85) {
                radius = (phase == 0) ? 2 : 1;
            } else {
                radius = (y == topY) ? 1 : 0;
            }

            // Keep waist narrow while wide tiers reach outward like authentic alpine conifer whorls
            if (radius == 0) {
                placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx, y, rootWz, ID_SPRUCE_LEAVES, TREE_PRIORITY_LEAF);
                continue;
            }

            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    int adx = Math.abs(dx);
                    int adz = Math.abs(dz);
                    boolean keep;
                    if (radius >= 3) {
                        // Broad lower bough tier: clipped outer corners + irregular outer needle tips
                        keep = (adx + adz <= 4) && !(adx == 3 && adz == 3);
                        if (keep && adx + adz == 4 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x88L) % 3) == 0)) {
                            keep = false;
                        }
                        if (keep && adx == 2 && adz == 2 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x99L) & 3) == 0)) {
                            keep = false;
                        }
                    } else if (radius == 2) {
                        keep = (phase == 0) ? (adx + adz <= 3) : (adx + adz <= 2);
                        if (keep && adx == 2 && adz == 1 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0xAAL) & 3) == 0)) {
                            keep = false;
                        }
                        if (keep && adz == 2 && adx == 1 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0xBBL) & 3) == 0)) {
                            keep = false;
                        }
                    } else {
                        // radius == 1
                        keep = (progress > 0.78) ? (adx + adz <= 1) : (adx <= 1 && adz <= 1 && !(adx == 1 && adz == 1 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0xCCL) & 1) == 0)));
                    }
                    if (keep) {
                        placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx + dx, y, rootWz + dz, ID_SPRUCE_LEAVES, TREE_PRIORITY_LEAF);
                    }
                }
            }
        }
    }

    private void buildOrganicDarkOak(Chunk chunk, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
                                     int rootWx, int rootY, int rootWz, long rng, int rot,
                                     boolean groundCorners, ChunkHeightCache heightCache, int soilPriority) {
        // Thick 2x2 Axis.Y trunk (height 6..8) -> total height 8..11 (wide, dense umbrella shorter than spruce)
        int trunkHeight = 6 + Math.floorMod((int) (rng >>> 4), 3);
        int topY = rootY + trunkHeight;

        for (int ox = 0; ox <= 1; ox++) {
            for (int oz = 0; oz <= 1; oz++) {
                int colWx = rootWx + ox;
                int colWz = rootWz + oz;
                int colHeight = groundCorners
                    ? ((heightCache != null) ? heightCache.get(colWx, colWz) : computeHeight(colWx, colWz))
                    : rootY;
                int baseSoilY = groundCorners ? Math.min(rootY, colHeight) : rootY;
                placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, colWx, baseSoilY, colWz, ID_DIRT, soilPriority);
                for (int y = baseSoilY + 1; y <= topY; y++) {
                    placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, colWx, y, colWz, ID_DARK_OAK_LOG, TREE_PRIORITY_LOG);
                }
            }
        }

        // Substantial horizontal branches extending 1-2 blocks outward from the 2x2 trunk:
        // East/West limbs use Axis.X, North/South limbs use Axis.Z — strictly connected to trunk!
        int[][] branchSpecs = {
            // {startOx, startOz, dirX, dirZ, yOffFromTop, length}
            {0, Math.floorMod(rot, 2), -1, 0, -2, 1 + Math.floorMod((int) (rng >>> 10), 2)},
            {1, Math.floorMod(rot + 1, 2), 1, 0, -2, 1 + Math.floorMod((int) (rng >>> 12), 2)},
            {Math.floorMod(rot + 1, 2), 0, 0, -1, -1, 1 + Math.floorMod((int) (rng >>> 14), 2)},
            {Math.floorMod(rot, 2), 1, 0, 1, -1, 1 + Math.floorMod((int) (rng >>> 16), 2)}
        };
        // Track directional overhang so the umbrella canopy billows above extended branches
        int extraWest = 0, extraEast = 0, extraNorth = 0, extraSouth = 0;
        for (int b = 0; b < branchSpecs.length; b++) {
            int[] spec = branchSpecs[b];
            int bx0 = rootWx + spec[0];
            int bz0 = rootWz + spec[1];
            int dirX = spec[2];
            int dirZ = spec[3];
            int by = topY + spec[4];
            int len = spec[5];
            int branchLogId = (dirX != 0) ? ID_DARK_OAK_LOG_X : ID_DARK_OAK_LOG_Z;

            for (int step = 1; step <= len; step++) {
                placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, bx0 + dirX * step, by, bz0 + dirZ * step, branchLogId, TREE_PRIORITY_LOG);
            }
            if (dirX < 0) extraWest = len;
            if (dirX > 0) extraEast = len;
            if (dirZ < 0) extraNorth = len;
            if (dirZ > 0) extraSouth = len;

            // Hanging leafy drape flanking branch tip
            int tipX = bx0 + dirX * len;
            int tipZ = bz0 + dirZ * len;
            placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, tipX + dirX, by, tipZ + dirZ, ID_DARK_OAK_LEAVES, TREE_PRIORITY_LEAF);
            placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, tipX, by - 1, tipZ, ID_DARK_OAK_LEAVES, TREE_PRIORITY_LEAF);
        }

        // Sprawling dense uneven umbrella canopy (8x8 to 10x10 wide)
        for (int dy = -2; dy <= 2; dy++) {
            int y = topY + dy;
            int baseRadius = switch (dy) {
                case -2 -> 2;
                case -1, 0 -> 3;
                case 1 -> 2;
                default -> 1;
            };
            int minDx = -baseRadius - ((dy == -1 || dy == 0) && extraWest >= 2 ? 1 : 0);
            int maxDx = 1 + baseRadius + ((dy == -1 || dy == 0) && extraEast >= 2 ? 1 : 0);
            int minDz = -baseRadius - ((dy == -1 || dy == 0) && extraNorth >= 2 ? 1 : 0);
            int maxDz = 1 + baseRadius + ((dy == -1 || dy == 0) && extraSouth >= 2 ? 1 : 0);

            for (int dx = minDx; dx <= maxDx; dx++) {
                for (int dz = minDz; dz <= maxDz; dz++) {
                    int distX = (dx < 0) ? -dx : (dx > 1 ? dx - 1 : 0);
                    int distZ = (dz < 0) ? -dz : (dz > 1 ? dz - 1 : 0);
                    int rBound = baseRadius + 1;
                    boolean inside;
                    if (dy == -2) {
                        inside = (distX <= 2 && distZ <= 2) && !(distX == 2 && distZ == 2);
                        if (inside && (distX == 2 || distZ == 2) && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x101L) % 3) == 0)) {
                            inside = false;
                        }
                    } else if (dy == -1 || dy == 0) {
                        // Broad asymmetric umbrella with softly rounded corners
                        inside = !(distX >= rBound && distZ >= rBound)
                                && !(distX == baseRadius && distZ == baseRadius && dy == 0)
                                && !(distX + distZ > baseRadius + 2);
                        if (inside && (distX >= baseRadius || distZ >= baseRadius)
                                && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x202L) % 5) == 0)) {
                            inside = false;
                        }
                    } else if (dy == 1) {
                        inside = (distX <= 2 && distZ <= 2) && !(distX == 2 && distZ == 2);
                    } else {
                        // Softly domed crest over 2x2 center
                        inside = (distX <= 1 && distZ <= 1) && !(distX == 1 && distZ == 1 && ((hashInt(rootWx + dx, y, rootWz + dz, rng ^ 0x303L) & 1) == 0));
                    }

                    if (inside) {
                        placeTreeBlock(chunk, chunkMinX, chunkMinZ, maxLx, maxLz, rootWx + dx, y, rootWz + dz, ID_DARK_OAK_LEAVES, TREE_PRIORITY_LEAF);
                    }
                }
            }
        }
    }

    /**
     * Writes a single tree voxel into {@code chunk} if and only if it falls inside both world bounds
     * and the target chunk's valid local footprint, enforcing deterministic priority rules so
     * neighboring chunks always agree on every overlapping voxel.
     */
    private void placeTreeBlock(Chunk chunk, int chunkMinX, int chunkMinZ, int maxLx, int maxLz,
                                int wx, int y, int wz, int stateId, int priority) {
        if (y < 0 || y >= Chunk.HEIGHT || !bounds.isValidHorizontal(wx, wz)) {
            return;
        }
        int lx = wx - chunkMinX;
        int lz = wz - chunkMinZ;
        if (lx < 0 || lx >= maxLx || lz < 0 || lz >= maxLz) {
            return;
        }
        int existingId = chunk.getStateId(lx, y, lz);
        if (priority == TREE_PRIORITY_SOIL) {
            if (existingId == ID_GRASS || existingId == ID_DIRT
                    || existingId == ID_MOSS_BLOCK || existingId == ID_COARSE_DIRT
                    || existingId == ID_STONE || existingId == ID_ANDESITE || existingId == ID_DIORITE) {
                chunk.setStateId(lx, y, lz, stateId);
            }
        } else if (priority == TREE_PRIORITY_SOIL_V4) {
            // Preserve moss, coarse dirt, sand, and exposed rock — only convert grass under trunk to dirt
            if (existingId == ID_GRASS) {
                chunk.setStateId(lx, y, lz, ID_DIRT);
            }
        } else if (priority == TREE_PRIORITY_LOG) {
            if (existingId == ID_AIR || BlockStateRegistry.getStateById(existingId).isPlant()
                    || BlockStateRegistry.getStateById(existingId).isLeaves()) {
                chunk.setStateId(lx, y, lz, stateId);
            }
        } else {
            if (existingId == ID_AIR || BlockStateRegistry.getStateById(existingId).isPlant()) {
                chunk.setStateId(lx, y, lz, stateId);
            }
        }
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static double unitFromSeed(long h) {
        return ((h >>> 11) * (1.0 / (1L << 53)));
    }

    private static int hashInt(int x, int y, int z, long seed) {
        long h = mix64(seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xBF58476D1CE4E5B9L) ^ (z * 0x94D049BB133111EBL));
        return (int) (h & 0x7FFFFFFFL);
    }

    private void plantLegacyTreeV1(Chunk chunk, int cx, int cz, int tx, int tz, TreeType type, int seedHash, int maxLx, int maxLz) {
        if (tx < 0 || tx >= maxLx || tz < 0 || tz >= maxLz) {
            return;
        }

        int wx = cx * 16 + tx;
        int wz = cz * 16 + tz;
        int ty = computeHeight(wx, wz);

        if (ty < SEA_LEVEL + 2 || ty > 115) {
            return;
        }

        // Soil requirement: grass or dirt
        BlockState groundState = chunk.getBlockState(tx, ty, tz);
        if (!groundState.is(Blocks.GRASS) && !groundState.is(Blocks.DIRT)) {
            return;
        }

        int logId;
        int leafId;
        int trunkHeight;

        if (type == TreeType.DARK_OAK) {
            // Dark Oak: strictly generates as a thick 2x2 trunk structure with sprawling 8x8 umbrella canopy
            if (tx + 1 >= maxLx) tx = maxLx - 2;
            if (tz + 1 >= maxLz) tz = maxLz - 2;
            if (tx < 0 || tz < 0) return;

            logId = ID_DARK_OAK_LOG;
            leafId = ID_DARK_OAK_LEAVES;
            trunkHeight = 6 + (Math.abs(seedHash) % 3); // 6, 7, or 8 blocks trunk

            // Convert soil under 2x2 trunk footprint to dirt
            for (int ox = 0; ox <= 1; ox++) {
                for (int oz = 0; oz <= 1; oz++) {
                    chunk.setStateId(tx + ox, ty, tz + oz, Blocks.DIRT.getDefaultState().getStateId());
                }
            }

            // 1. Thick 2x2 Wood Trunk (4 columns)
            for (int ox = 0; ox <= 1; ox++) {
                for (int oz = 0; oz <= 1; oz++) {
                    for (int y = 1; y <= trunkHeight; y++) {
                        if (ty + y < Chunk.HEIGHT) {
                            chunk.setStateId(tx + ox, ty + y, tz + oz, logId);
                        }
                    }
                }
            }

            int topY = ty + trunkHeight;

            // 2. Thick irregular side branch logs extending outward beneath/inside the canopy
            int[][] branches = {
                {tx - 1, topY - 2, tz},
                {tx + 2, topY - 2, tz + 1},
                {tx, topY - 1, tz - 1},
                {tx + 1, topY - 1, tz + 2}
            };
            for (int[] b : branches) {
                int bx = b[0], by = b[1], bz = b[2];
                if (bx >= 0 && bx < maxLx && bz >= 0 && bz < maxLz && by < Chunk.HEIGHT) {
                    chunk.setStateId(bx, by, bz, logId);
                }
            }

            // 3. Sprawling 8x8 to 9x9 multi-layered dense umbrella canopy
            // Layer 1 (bottom skirt): 6x6 disc
            setCanopyDisc2x2(chunk, tx, tz, topY - 2, 2, true, leafId, maxLx, maxLz);
            // Layer 2 (main umbrella spread): 8x8 dense disc
            setCanopyDisc2x2(chunk, tx, tz, topY - 1, 3, true, leafId, maxLx, maxLz);
            // Layer 3 (upper canopy roof): 8x8 dense disc
            setCanopyDisc2x2(chunk, tx, tz, topY, 3, true, leafId, maxLx, maxLz);
            // Layer 4 (roof crown): 6x6 disc
            setCanopyDisc2x2(chunk, tx, tz, topY + 1, 2, true, leafId, maxLx, maxLz);
            // Layer 5 (center crest): 4x4 disc
            setCanopyDisc2x2(chunk, tx, tz, topY + 2, 1, false, leafId, maxLx, maxLz);
            return;
        }

        switch (type) {
            case SPRUCE -> {
                // Spruce: the tallest tree (11 to 14 blocks high!), conifer pagoda/spire structure
                logId = ID_SPRUCE_LOG;
                leafId = ID_SPRUCE_LEAVES;
                trunkHeight = 11 + (Math.abs(seedHash) % 4); // 11, 12, 13, or 14 blocks tall!
            }
            case BIRCH -> {
                // Birch: 5 to 6 blocks tall slender tree
                logId = ID_BIRCH_LOG;
                leafId = ID_BIRCH_LEAVES;
                trunkHeight = 5 + (Math.abs(seedHash) % 2); // 5 or 6 blocks tall
            }
            default -> {
                // Oak: 4 to 5 blocks tall classic rounded tree
                logId = ID_OAK_LOG;
                leafId = ID_OAK_LEAVES;
                trunkHeight = 4 + (Math.abs(seedHash) % 2); // 4 or 5 blocks tall
            }
        }

        // Convert soil under trunk to dirt
        chunk.setStateId(tx, ty, tz, Blocks.DIRT.getDefaultState().getStateId());

        // 1. Wood Trunk
        for (int y = 1; y <= trunkHeight; y++) {
            if (ty + y < Chunk.HEIGHT) {
                chunk.setStateId(tx, ty + y, tz, logId);
            }
        }

        // 2. Canopy Foliage by Tree Type
        if (type == TreeType.SPRUCE) {
            // Coniferous spire: bare lower trunk (first 3-4 blocks), then alternating conical tiers tapering to top
            int topY = ty + trunkHeight;

            // Tier 1 (Lowest wide tier, 5x5 clipped corners)
            setCanopyDisc(chunk, tx, tz, topY - 7, 2, true, leafId, maxLx, maxLz);
            // Tier 2 (3x3 cross)
            setCanopyCross(chunk, tx, tz, topY - 5, 1, leafId, maxLx, maxLz);
            // Tier 3 (5x5 clipped corners)
            setCanopyDisc(chunk, tx, tz, topY - 3, 2, true, leafId, maxLx, maxLz);
            // Tier 4 (3x3 cross)
            setCanopyCross(chunk, tx, tz, topY - 1, 1, leafId, maxLx, maxLz);
            // Tier 5 (3x3 square at top of trunk)
            setCanopyDisc(chunk, tx, tz, topY, 1, false, leafId, maxLx, maxLz);
            // Spire Peak (Pointy needle top)
            if (topY + 1 < Chunk.HEIGHT) chunk.setStateId(tx, topY + 1, tz, leafId);
            if (topY + 2 < Chunk.HEIGHT) chunk.setStateId(tx, topY + 2, tz, leafId);

        } else if (type == TreeType.BIRCH) {
            // Slender column canopy
            int leafBase = ty + trunkHeight - 2;
            setCanopyCross(chunk, tx, tz, leafBase, 2, leafId, maxLx, maxLz);
            setCanopyDisc(chunk, tx, tz, leafBase + 1, 1, false, leafId, maxLx, maxLz);
            setCanopyDisc(chunk, tx, tz, leafBase + 2, 1, false, leafId, maxLx, maxLz);
            setCanopyCross(chunk, tx, tz, leafBase + 3, 1, leafId, maxLx, maxLz);
            if (leafBase + 4 < Chunk.HEIGHT) chunk.setStateId(tx, leafBase + 4, tz, leafId);

        } else {
            // Classic Oak rounded balloon canopy
            int leafBase = ty + trunkHeight - 1;
            setCanopyDisc(chunk, tx, tz, leafBase, 2, true, leafId, maxLx, maxLz);
            setCanopyDisc(chunk, tx, tz, leafBase + 1, 2, true, leafId, maxLx, maxLz);
            setCanopyDisc(chunk, tx, tz, leafBase + 2, 1, false, leafId, maxLx, maxLz);
            setCanopyCross(chunk, tx, tz, leafBase + 3, 1, leafId, maxLx, maxLz);
        }
    }

    private void setCanopyDisc(Chunk chunk, int cx, int cz, int y, int radius, boolean clipCorners, int leafId, int maxLx, int maxLz) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (clipCorners && Math.abs(dx) == radius && Math.abs(dz) == radius) continue;
                int lx = cx + dx;
                int lz = cz + dz;
                if (lx >= 0 && lx < maxLx && lz >= 0 && lz < maxLz) {
                    if (chunk.getStateId(lx, y, lz) == ID_AIR) {
                        chunk.setStateId(lx, y, lz, leafId);
                    }
                }
            }
        }
    }

    private void setCanopyCross(Chunk chunk, int cx, int cz, int y, int radius, int leafId, int maxLx, int maxLz) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (Math.abs(dx) + Math.abs(dz) > radius) continue;
                int lx = cx + dx;
                int lz = cz + dz;
                if (lx >= 0 && lx < maxLx && lz >= 0 && lz < maxLz) {
                    if (chunk.getStateId(lx, y, lz) == ID_AIR) {
                        chunk.setStateId(lx, y, lz, leafId);
                    }
                }
            }
        }
    }
    private void setCanopyDisc2x2(Chunk chunk, int tx, int tz, int y, int radius, boolean clipCorners, int leafId, int maxLx, int maxLz) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        for (int dx = -radius; dx <= 1 + radius; dx++) {
            for (int dz = -radius; dz <= 1 + radius; dz++) {
                int distX = (dx < 0) ? -dx : (dx > 1 ? dx - 1 : 0);
                int distZ = (dz < 0) ? -dz : (dz > 1 ? dz - 1 : 0);
                if (clipCorners && distX == radius && distZ == radius) continue;
                int lx = tx + dx;
                int lz = tz + dz;
                if (lx >= 0 && lx < maxLx && lz >= 0 && lz < maxLz) {
                    if (chunk.getStateId(lx, y, lz) == ID_AIR) {
                        chunk.setStateId(lx, y, lz, leafId);
                    }
                }
            }
        }
    }

}
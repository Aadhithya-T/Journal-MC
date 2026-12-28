package com.mcjournal.world.biome;

import com.mcjournal.block.Blocks;

import java.util.*;

/**
 * Thread-safe biome registry enforcing a non-negotiable maximum of 10 registered biomes.
 * Rejects duplicate IDs and invalid biome definitions, and supplies an authoritative default biome.
 */
public class BiomeRegistry {

    public static final int MAX_BIOMES = 10;

    private final Map<String, Biome> biomes = new LinkedHashMap<>();
    private final Biome defaultBiome;

    /**
     * Constructs a registry with the specified fallback default biome.
     */
    public BiomeRegistry(Biome defaultBiome) {
        if (defaultBiome == null) {
            throw new IllegalArgumentException("Default biome cannot be null");
        }
        this.defaultBiome = defaultBiome;
        register(defaultBiome);
    }

    /**
     * Registers a new biome.
     * Enforces the MAX_BIOMES limit (10) and uniqueness of biome IDs.
     */
    public synchronized void register(Biome biome) {
        if (biome == null) {
            throw new IllegalArgumentException("Cannot register null biome");
        }
        if (biomes.containsKey(biome.getId())) {
            throw new IllegalArgumentException("Duplicate biome ID already registered: " + biome.getId());
        }
        if (biomes.size() >= MAX_BIOMES) {
            throw new IllegalStateException("Biome registry maximum limit (" + MAX_BIOMES + ") reached. Cannot register: " + biome.getId());
        }
        biomes.put(biome.getId(), biome);
    }

    public synchronized Biome get(String id) {
        if (id == null) return defaultBiome;
        return biomes.getOrDefault(id.toLowerCase().trim(), defaultBiome);
    }

    public synchronized boolean hasBiome(String id) {
        if (id == null) return false;
        return biomes.containsKey(id.toLowerCase().trim());
    }

    public Biome getDefaultBiome() {
        return defaultBiome;
    }

    public synchronized int size() {
        return biomes.size();
    }

    public synchronized Collection<Biome> getAll() {
        return Collections.unmodifiableCollection(new ArrayList<>(biomes.values()));
    }

    /**
     * Factory method creating a standard registry populated with initial exploration biomes:
     * Plains (default), Forest, Mountains, Desert, and Ocean (5 out of 10 maximum).
     */
    public static BiomeRegistry createDefaultRegistry() {
        Biome plains = Biome.builder("plains", "Lush Plains")
                .climate(0.2, 0.1, 0.2)
                .terrain(64.0, 6.0, 1.0)
                .surfaceBlock(Blocks.GRASS.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.SAND.getDefaultState())
                .treeDensity(0.12)
                .foliageDensity(0.35)
                .treeSpecies(Biome.TreeSpecies.OAK, 0.72)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 0.28)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.68)
                .groundFlora(Blocks.DANDELION.getDefaultState(), 0.12)
                .groundFlora(Blocks.OXEYE_DAISY.getDefaultState(), 0.09)
                .groundFlora(Blocks.POPPY.getDefaultState(), 0.06)
                .groundFlora(Blocks.CORNFLOWER.getDefaultState(), 0.05)
                .build();

        BiomeRegistry registry = new BiomeRegistry(plains);

        Biome forest = Biome.builder("forest", "Oak & Birch Forest")
                .climate(0.1, 0.6, 0.3)
                .terrain(66.0, 9.0, 1.1)
                .surfaceBlock(Blocks.GRASS.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.DIRT.getDefaultState())
                .treeDensity(0.65)
                .foliageDensity(0.40)
                .treeSpecies(Biome.TreeSpecies.OAK, 0.34)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 0.26)
                .treeSpecies(Biome.TreeSpecies.DARK_OAK, 0.24)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 0.16)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.48)
                .groundFlora(Blocks.FERN.getDefaultState(), 0.34)
                .groundFlora(Blocks.POPPY.getDefaultState(), 0.07)
                .groundFlora(Blocks.OXEYE_DAISY.getDefaultState(), 0.06)
                .groundFlora(Blocks.CORNFLOWER.getDefaultState(), 0.05)
                .build();

        Biome mountains = Biome.builder("mountains", "Craggy Mountains")
                .climate(-0.3, -0.1, 0.7)
                .terrain(82.0, 36.0, 2.2)
                .surfaceBlock(Blocks.STONE.getDefaultState())
                .subsurfaceBlock(Blocks.STONE.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.COBBLESTONE.getDefaultState())
                .treeDensity(0.04)
                .foliageDensity(0.08)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 1.0)
                .groundFlora(Blocks.FERN.getDefaultState(), 0.58)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.42)
                .build();

        Biome desert = Biome.builder("desert", "Arid Dunes")
                .climate(0.8, -0.8, 0.3)
                .terrain(63.0, 5.0, 0.9)
                .surfaceBlock(Blocks.SAND.getDefaultState())
                .subsurfaceBlock(Blocks.SAND.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.SAND.getDefaultState())
                .treeDensity(0.0)
                .foliageDensity(0.07)
                .groundFlora(Blocks.DEAD_BUSH.getDefaultState(), 1.0)
                .build();

        Biome ocean = Biome.builder("ocean", "Coastal Ocean")
                .climate(0.0, 0.4, -0.6)
                .terrain(50.0, 7.0, 0.8)
                .surfaceBlock(Blocks.SAND.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.SAND.getDefaultState())
                .treeDensity(0.0)
                .foliageDensity(0.0)
                .build();

        registry.register(forest);
        registry.register(mountains);
        registry.register(desert);
        registry.register(ocean);

        return registry;
    }

    /**
     * E3 expanded biome registry for generation version 3 (exactly {@value #MAX_BIOMES} biomes).
     *
     * <p>Preserves all 5 legacy biome IDs ({@code plains}, {@code forest}, {@code mountains},
     * {@code desert}, {@code ocean}) and adds 5 elevation- and moisture-aware ecological biomes:
     * <ul>
     *   <li>{@code plains} ("Dawnfield") — warm sunlit open meadows</li>
     *   <li>{@code forest} ("Bloomgrove") — oak &amp; birch woodland groves</li>
     *   <li>{@code mountains} ("Skyreach") — craggy alpine ridges &amp; snow-capped peaks</li>
     *   <li>{@code desert} ("Arid Dunes") — hot dry sandy interior dunes</li>
     *   <li>{@code ocean} ("Coastal Ocean") — deep marine basins</li>
     *   <li>{@code driftcoast} ("Driftcoast") — sandy/gravelly coastal shoreline transition</li>
     *   <li>{@code static_moor} ("Static Moor") — cool damp windswept mossy moorland</li>
     *   <li>{@code stormwood} ("Stormwood") — cool wet spruce &amp; dark-oak mountain woodland</li>
     *   <li>{@code lantern_valley} ("Lantern Valley") — sheltered warm verdant valleys</li>
     *   <li>{@code mirror_tarn} ("Mirror Tarn") — cold high-altitude lake &amp; glacier basins
     *       (also absorbs the Hollow Lake inland basin concept under the MAX_BIOMES=10 cap)</li>
     * </ul>
     *
     * <p>{@link #createDefaultRegistry()} remains untouched for V1/V2 world compatibility.</p>
     */
    public static BiomeRegistry createV3Registry() {
        Biome dawnfield = Biome.builder("plains", "Dawnfield")
                .climate(0.22, -0.02, 0.18)
                .terrain(64.0, 6.0, 1.0)
                .surfaceBlock(Blocks.GRASS.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.SAND.getDefaultState())
                .treeDensity(0.11)
                .foliageDensity(0.38)
                .treeSpecies(Biome.TreeSpecies.OAK, 0.72)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 0.28)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.62)
                .groundFlora(Blocks.DANDELION.getDefaultState(), 0.14)
                .groundFlora(Blocks.OXEYE_DAISY.getDefaultState(), 0.11)
                .groundFlora(Blocks.POPPY.getDefaultState(), 0.07)
                .groundFlora(Blocks.CORNFLOWER.getDefaultState(), 0.06)
                .build();

        BiomeRegistry registry = new BiomeRegistry(dawnfield);

        Biome bloomgrove = Biome.builder("forest", "Bloomgrove")
                .climate(0.10, 0.36, 0.22)
                .terrain(66.0, 9.0, 1.1)
                .surfaceBlock(Blocks.GRASS.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.DIRT.getDefaultState())
                .treeDensity(0.62)
                .foliageDensity(0.42)
                .treeSpecies(Biome.TreeSpecies.OAK, 0.36)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 0.34)
                .treeSpecies(Biome.TreeSpecies.DARK_OAK, 0.18)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 0.12)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.44)
                .groundFlora(Blocks.FERN.getDefaultState(), 0.30)
                .groundFlora(Blocks.POPPY.getDefaultState(), 0.09)
                .groundFlora(Blocks.OXEYE_DAISY.getDefaultState(), 0.09)
                .groundFlora(Blocks.CORNFLOWER.getDefaultState(), 0.08)
                .build();

        Biome skyreach = Biome.builder("mountains", "Skyreach")
                .climate(-0.35, -0.05, 0.62)
                .terrain(74.0, 14.0, 1.5)
                .surfaceBlock(Blocks.STONE.getDefaultState())
                .subsurfaceBlock(Blocks.STONE.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.COBBLESTONE.getDefaultState())
                .treeDensity(0.05)
                .foliageDensity(0.08)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 1.0)
                .groundFlora(Blocks.FERN.getDefaultState(), 0.60)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.40)
                .build();

        Biome desert = Biome.builder("desert", "Arid Dunes")
                .climate(0.48, -0.42, 0.24)
                .terrain(63.0, 5.0, 0.9)
                .surfaceBlock(Blocks.SAND.getDefaultState())
                .subsurfaceBlock(Blocks.SAND.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.SAND.getDefaultState())
                .treeDensity(0.0)
                .foliageDensity(0.07)
                .groundFlora(Blocks.DEAD_BUSH.getDefaultState(), 1.0)
                .build();

        Biome ocean = Biome.builder("ocean", "Coastal Ocean")
                .climate(0.0, 0.28, -0.52)
                .terrain(50.0, 7.0, 0.8)
                .surfaceBlock(Blocks.SAND.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.SAND.getDefaultState())
                .treeDensity(0.0)
                .foliageDensity(0.0)
                .build();

        Biome driftcoast = Biome.builder("driftcoast", "Driftcoast")
                .climate(0.08, 0.22, -0.18)
                .terrain(62.5, 5.0, 0.95)
                .surfaceBlock(Blocks.SAND.getDefaultState())
                .subsurfaceBlock(Blocks.SAND.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.GRAVEL.getDefaultState())
                .treeDensity(0.03)
                .foliageDensity(0.10)
                .treeSpecies(Biome.TreeSpecies.OAK, 0.55)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 0.45)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.55)
                .groundFlora(Blocks.DEAD_BUSH.getDefaultState(), 0.45)
                .build();

        Biome staticMoor = Biome.builder("static_moor", "Static Moor")
                .climate(-0.18, 0.30, 0.34)
                .terrain(70.0, 10.0, 1.25)
                .surfaceBlock(Blocks.MOSS_BLOCK.getDefaultState())
                .subsurfaceBlock(Blocks.COARSE_DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.GRAVEL.getDefaultState())
                .treeDensity(0.09)
                .foliageDensity(0.28)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 0.72)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 0.28)
                .groundFlora(Blocks.FERN.getDefaultState(), 0.55)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.30)
                .groundFlora(Blocks.OXEYE_DAISY.getDefaultState(), 0.15)
                .build();

        Biome stormwood = Biome.builder("stormwood", "Stormwood")
                .climate(-0.20, 0.48, 0.34)
                .terrain(69.0, 11.0, 1.2)
                .surfaceBlock(Blocks.MOSS_BLOCK.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.GRAVEL.getDefaultState())
                .treeDensity(0.68)
                .foliageDensity(0.45)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 0.54)
                .treeSpecies(Biome.TreeSpecies.DARK_OAK, 0.38)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 0.08)
                .groundFlora(Blocks.FERN.getDefaultState(), 0.62)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.30)
                .groundFlora(Blocks.CORNFLOWER.getDefaultState(), 0.08)
                .build();

        Biome lanternValley = Biome.builder("lantern_valley", "Lantern Valley")
                .climate(0.32, 0.36, 0.18)
                .terrain(65.0, 7.0, 1.0)
                .surfaceBlock(Blocks.GRASS.getDefaultState())
                .subsurfaceBlock(Blocks.DIRT.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.SAND.getDefaultState())
                .treeDensity(0.28)
                .foliageDensity(0.48)
                .treeSpecies(Biome.TreeSpecies.OAK, 0.48)
                .treeSpecies(Biome.TreeSpecies.BIRCH, 0.40)
                .treeSpecies(Biome.TreeSpecies.DARK_OAK, 0.12)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.46)
                .groundFlora(Blocks.DANDELION.getDefaultState(), 0.18)
                .groundFlora(Blocks.OXEYE_DAISY.getDefaultState(), 0.14)
                .groundFlora(Blocks.CORNFLOWER.getDefaultState(), 0.12)
                .groundFlora(Blocks.POPPY.getDefaultState(), 0.10)
                .build();

        Biome mirrorTarn = Biome.builder("mirror_tarn", "Mirror Tarn")
                .climate(-0.38, 0.32, 0.46)
                .terrain(72.0, 10.0, 1.2)
                .surfaceBlock(Blocks.COARSE_DIRT.getDefaultState())
                .subsurfaceBlock(Blocks.STONE.getDefaultState())
                .deepBlock(Blocks.STONE.getDefaultState())
                .underwaterBlock(Blocks.GRAVEL.getDefaultState())
                .treeDensity(0.06)
                .foliageDensity(0.10)
                .treeSpecies(Biome.TreeSpecies.SPRUCE, 1.0)
                .groundFlora(Blocks.FERN.getDefaultState(), 0.68)
                .groundFlora(Blocks.TALL_GRASS.getDefaultState(), 0.32)
                .build();

        registry.register(bloomgrove);
        registry.register(skyreach);
        registry.register(desert);
        registry.register(ocean);
        registry.register(driftcoast);
        registry.register(staticMoor);
        registry.register(stormwood);
        registry.register(lanternValley);
        registry.register(mirrorTarn);

        return registry;
    }
}


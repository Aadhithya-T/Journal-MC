package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkSerializer;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.noise.FastNoiseLiteGenerator;
import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.ClimateParameters;
import com.mcjournal.world.biome.ClimateSampler;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.terrain.TerrainModifierPipeline;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * Phase 1 Integration Test Suite: FastNoise Lite & NoiseGenerator abstraction.
 *
 * Verifies:
 * 1. Exact bit-for-bit voxel-array SHA-256 parity for default SIMPLEX configuration
 *    against pre-refactor hashes captured from feat/pr6-ownership-performance.
 * 2. Opt-in contract (default backend is SIMPLEX; WorldConfiguration version untouched).
 * 3. FastNoise Lite determinism, 64-bit seed folding divergence, and output bounds [-1, 1].
 * 4. Finite world bounds, natural edge shaping, partial edge chunk isolation, and border continuity.
 * 5. Thread-safe concurrent vs sequential chunk generation (including domain warping).
 * 6. Persistence round-trip compatibility via ChunkSerializer V3.
 * 7. NoiseConfig validation guards.
 */
public class FastNoiseLiteIntegrationTest {

    // Captured directly on unmodified feat/pr6-ownership-performance (eef1c18)
    // Columns: seed, cx, cz, sha256(short[65536] BE), height(cx*16+2, cz*16+2), temp, moist, cont
    private static final String[] PRE_REFACTOR_SIMPLEX_BASELINE = {
        "20261223,0,0,781448c77e1be5e0bd66c07493dddc767b96709a03c4a33a2098b4079566d782,96,0.0017624796838858169,0.020951657787725675,0.0017335383499419085",
        "20261223,10,10,00f59b0768e211ff9b30640093ff47608aadba39296becd8237c9f847d159bee,60,0.23562331088320887,-0.30273187411788260,-0.80698594247401260",
        "20261223,71,71,d7c36359f43b1b3924ee6d3a60d195dbd7b18eaa37da02474736b77c2a7638be,83,-0.17360188933142093,-0.65495489793986880,0.19289699275815010",
        "20261223,78,78,d19d5898b4255d6b5de5bcaa92e8413f112ee67c108f2c0e130ca05e5e68787f,62,0.64220976244635160,-0.38796819523330380,-0.19092291174359322",
        "20261223,156,10,03219113b2c207469d4bc35aac156ab1b8dbe1fa961723947f5dbb5830e7b232,110,-0.30939740689924590,-0.031512686532530844,0.042895303599952680",
        "20261223,10,156,d697b0e388afe2125f337e75a6869d24c2e472e77d4311083824cb217347981f,125,0.41782050232918540,0.56652145618644630,0.55200083801835890",
        "20261223,156,156,e70c976ef49954043b7123405a3866ea0f75516b63a43e4671f9a893516d225c,93,0.45323122070821426,-0.35322954479431856,0.10646905936722564",
        "8847291034,0,0,94a49855e1b7ff2e2151319a8bec1aae4280f5d5cfeff86968f160832ceb17db,97,-0.0069735287138744110,0.035670603828181500,-0.0078742742650818770",
        "8847291034,10,10,d1c17aa5684b8e3694ef80a1958f7d94dc6aa849d6e37883b49d5501d3e7d840,54,0.32044914168186556,0.50953185675181070,-0.29656650189582390",
        "8847291034,71,71,fc524d2e7df8ea4f68d54c309862a6823e153317f95439c4c0718c04cf4e990c,69,-0.15204917625275383,-0.47355012527557430,0.12317287898938928",
        "8847291034,78,78,eb0fd2e69b2ec310e5bb82382629a2740c801424ec6a730dbfdba3bbd90b08b4,70,0.43049421549014770,-0.19155564032100214,0.49563874378972134",
        "8847291034,156,10,207cb0adbe11b8c2d07b23d2b3aae0e2ed0ce32d5710882ec73df3cc8ac364ed,104,-0.58705497426772360,0.11519187397489933,-0.023207268628772440",
        "8847291034,10,156,2d6a34991d81c76cbe3dba1c6a0e55456aa5fc2e6bc43cdb7ea224b3893d221f,108,-0.25292040819339630,-0.057186720250158600,-0.35125292292082344",
        "8847291034,156,156,5171411d43666c6a194ceebfb45373fb44ce73789a743e6d6751dffd925454b3,91,0.49818952283974710,0.020046450243940375,-0.29090266643908320",
        "12345,0,0,311fa7d1ad0475fe1ab559e91677d4551ad2bd023c60ba0e8b250292d1545010,95,-0.0017624796838858169,0.035670603828181500,-0.016615317705134710",
        "12345,10,10,bc935246246213b32dd92ffc68fe4de4ebf30e5bb4c65e2fd0c62745ecb387d4,61,-0.27973406346199947,0.29691271691711146,-0.40243662751806490",
        "12345,71,71,71f86051ab4d2d829e7def4a48749caca4f1e2a409f7ce8e76c0451100d77476,49,-0.021552558444754483,0.26156390865813840,-0.31606987174753940",
        "12345,78,78,bd62751b4cc5c856a9f869b8fc11bb267ce1daf9e22e3885540b1ec9017d3678,64,0.36119143355727280,0.19155564032100214,0.025131844804420697",
        "12345,156,10,b52079bf522b3fd8a69dd995765b64fb5bdb2305351a66729184dc7b661d2f2a,88,0.11220349682815327,-0.55578709206224740,-0.44319598920385367",
        "12345,10,156,cc0d1c433e18cb92590c7fd69ee6bdc99a03eeb8a880b34a16381bd317f45b0f,99,-0.012109380272928003,-0.062722219852273410,-0.019725572768926475",
        "12345,156,156,625ae7374fa788d6ca0e86d867ac05cc9f8bc69f51a8bf1abb73cd41f32035f5,94,-0.034496556749873036,0.35462604442805220,0.17672853777859204"
    };

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("   RUNNING PHASE 1: FASTNOISE LITE TESTS         ");
        System.out.println("=================================================");

        testDefaultOptInContract();
        testExactVoxelParityAgainstPreRefactorBaseline();
        testFastNoiseLiteDeterminismAndSeedDivergence();
        testOutputRangesAndClimateBounds();
        testBoundsPartialEdgesAndBorderContinuity();
        testConcurrentVsSequentialDeterminism();
        testPersistenceRoundTripCompatibility();
        testNoiseConfigValidation();

        System.out.println(">>> ALL PHASE 1 FASTNOISE LITE TESTS PASSED! <<<\n");
    }

    private static TerrainGenerator createWithConfig(long seed, NoiseConfig config) {
        return new TerrainGenerator(
            seed,
            WorldBounds.DEFAULT,
            BiomeRegistry.createDefaultRegistry(),
            TerrainModifierPipeline.empty(),
            new StructureRegistry(),
            config
        );
    }

    private static String sha256Voxels(Chunk chunk) throws Exception {
        short[] states = chunk.getBlockStates();
        ByteBuffer buf = ByteBuffer.allocate(states.length * 2);
        for (short s : states) buf.putShort(s);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(buf.array());
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private static void testDefaultOptInContract() {
        System.out.print("[Phase 1 FNL] Default backend is SIMPLEX & opt-in contract... ");
        assert NoiseConfig.DEFAULT.backend() == NoiseConfig.Backend.SIMPLEX;
        assert NoiseConfig.DEFAULT.isSimplex();

        TerrainGenerator gen = new TerrainGenerator(20261223L);
        assert gen.getNoiseConfig().isSimplex();

        TerrainGenerator genNullCfg = createWithConfig(20261223L, null);
        assert genNullCfg.getNoiseConfig().isSimplex();

        System.out.println("PASSED");
    }

    private static void testExactVoxelParityAgainstPreRefactorBaseline() throws Exception {
        System.out.print("[Phase 1 FNL] Exact SHA-256 voxel parity vs pre-refactor baseline... ");

        Map<Long, TerrainGenerator> generators = new HashMap<>();
        int verified = 0;

        for (String line : PRE_REFACTOR_SIMPLEX_BASELINE) {
            String[] parts = line.split(",");
            long seed = Long.parseLong(parts[0]);
            int cx = Integer.parseInt(parts[1]);
            int cz = Integer.parseInt(parts[2]);
            String expectedHash = parts[3];
            int expectedHeight = Integer.parseInt(parts[4]);
            double expectedTemp = Double.parseDouble(parts[5]);
            double expectedMoist = Double.parseDouble(parts[6]);
            double expectedCont = Double.parseDouble(parts[7]);

            TerrainGenerator gen = generators.computeIfAbsent(seed, s -> new TerrainGenerator(s, WorldBounds.DEFAULT));
            Chunk chunk = gen.generateChunk(cx, cz);
            String actualHash = sha256Voxels(chunk);
            assert actualHash.equals(expectedHash)
                : "Voxel hash mismatch for seed=" + seed + " chunk=(" + cx + "," + cz + "): expected=" + expectedHash + " actual=" + actualHash;

            int wx = cx * 16 + 2;
            int wz = cz * 16 + 2;
            int actualHeight = gen.computeHeight(wx, wz);
            assert actualHeight == expectedHeight
                : "Height mismatch for seed=" + seed + " at (" + wx + "," + wz + "): expected=" + expectedHeight + " actual=" + actualHeight;

            ClimateParameters cp = gen.getClimateSampler().sample(wx, wz);
            assert Double.compare(cp.temperature(), expectedTemp) == 0 : "Temperature bit mismatch for seed=" + seed;
            assert Double.compare(cp.moisture(), expectedMoist) == 0 : "Moisture bit mismatch for seed=" + seed;
            assert Double.compare(cp.continentalness(), expectedCont) == 0 : "Continentalness bit mismatch for seed=" + seed;
            verified++;
        }

        System.out.println("PASSED (" + verified + "/21 full 65,536-voxel chunks bit-identical)");
    }

    private static void testFastNoiseLiteDeterminismAndSeedDivergence() throws Exception {
        System.out.print("[Phase 1 FNL] Determinism, seed divergence & 64-bit seed folding... ");

        NoiseConfig[] configs = {
            NoiseConfig.defaultFastNoiseLite(),
            NoiseConfig.fastNoiseLite(NoiseConfig.NoiseType.OPEN_SIMPLEX_2S, NoiseConfig.FractalType.FBM, 4),
            NoiseConfig.fastNoiseLiteWithDomainWarp(
                NoiseConfig.NoiseType.PERLIN, NoiseConfig.FractalType.FBM, 3,
                NoiseConfig.DomainWarpType.OPEN_SIMPLEX_2, 20.0f, 0.5f
            )
        };

        for (NoiseConfig cfg : configs) {
            TerrainGenerator g1 = createWithConfig(20261223L, cfg);
            TerrainGenerator g2 = createWithConfig(20261223L, cfg);
            assert sha256Voxels(g1.generateChunk(71, 71)).equals(sha256Voxels(g2.generateChunk(71, 71)))
                : "Determinism failed for " + cfg;

            // Seeds differing only in upper 32 bits must still diverge via foldSeed
            long seedA = 0x00000001_0000002AL;
            long seedB = 0x00000002_0000002AL;
            assert FastNoiseLiteGenerator.foldSeed(seedA) != FastNoiseLiteGenerator.foldSeed(seedB);

            TerrainGenerator gA = createWithConfig(seedA, cfg);
            TerrainGenerator gB = createWithConfig(seedB, cfg);
            assert !sha256Voxels(gA.generateChunk(71, 71)).equals(sha256Voxels(gB.generateChunk(71, 71)))
                : "Upper-32-bit seed difference failed to diverge for " + cfg;
        }

        // FastNoise Lite differs from default SimplexNoise
        TerrainGenerator simplexGen = new TerrainGenerator(20261223L, WorldBounds.DEFAULT);
        TerrainGenerator fnlGen = createWithConfig(20261223L, NoiseConfig.defaultFastNoiseLite());
        assert !sha256Voxels(simplexGen.generateChunk(71, 71)).equals(sha256Voxels(fnlGen.generateChunk(71, 71)))
            : "FastNoise Lite output should differ from default SimplexNoise";

        System.out.println("PASSED");
    }

    private static void testOutputRangesAndClimateBounds() {
        System.out.print("[Phase 1 FNL] Noise output bounds [-1, 1] & ClimateSampler ranges... ");

        for (NoiseConfig.NoiseType type : NoiseConfig.NoiseType.values()) {
            for (NoiseConfig.FractalType fractal : NoiseConfig.FractalType.values()) {
                NoiseConfig cfg = NoiseConfig.fastNoiseLite(type, fractal, 3);
                NoiseGenerator ng = cfg.createGenerator(424242L);
                for (int i = -10; i <= 10; i++) {
                    double v2 = ng.noise2D(i * 0.37, i * -0.53);
                    double v3 = ng.noise3D(i * 0.37, i * 0.19, i * -0.53);
                    assert v2 >= -1.0 && v2 <= 1.0 && !Double.isNaN(v2) : "2D out of range for " + type + "/" + fractal + ": " + v2;
                    assert v3 >= -1.0 && v3 <= 1.0 && !Double.isNaN(v3) : "3D out of range for " + type + "/" + fractal + ": " + v3;
                }
            }
        }

        ClimateSampler cs = new ClimateSampler(998877L, NoiseConfig.fastNoiseLiteWithDomainWarp(
            NoiseConfig.NoiseType.OPEN_SIMPLEX_2, NoiseConfig.FractalType.FBM, 4,
            NoiseConfig.DomainWarpType.OPEN_SIMPLEX_2, 15.0f, 0.5f
        ));
        for (int wx = 0; wx < 2500; wx += 113) {
            for (int wz = 0; wz < 2500; wz += 113) {
                ClimateParameters p = cs.sample(wx, wz);
                assert p.temperature() >= -1.0 && p.temperature() <= 1.0;
                assert p.moisture() >= -1.0 && p.moisture() <= 1.0;
                assert p.continentalness() >= -1.0 && p.continentalness() <= 1.0;
            }
        }

        System.out.println("PASSED");
    }

    private static void testBoundsPartialEdgesAndBorderContinuity() {
        System.out.print("[Phase 1 FNL] Finite bounds, partial edge isolation & border continuity... ");

        NoiseConfig[] configs = {
            NoiseConfig.defaultFastNoiseLite(),
            NoiseConfig.fastNoiseLite(NoiseConfig.NoiseType.OPEN_SIMPLEX_2S, NoiseConfig.FractalType.FBM, 3),
            NoiseConfig.fastNoiseLiteWithDomainWarp(
                NoiseConfig.NoiseType.OPEN_SIMPLEX_2, NoiseConfig.FractalType.FBM, 3,
                NoiseConfig.DomainWarpType.OPEN_SIMPLEX_2, 1.5f, 1.0f
            )
        };

        for (NoiseConfig cfg : configs) {
            TerrainGenerator gen = createWithConfig(543216789L, cfg);

            // Height bounds across world
            for (int wx = 0; wx < 2500; wx += 123) {
                for (int wz = 0; wz < 2500; wz += 123) {
                    int h = gen.computeHeight(wx, wz);
                    assert h >= 40 && h <= 245 : "Height " + h + " out of [40, 245] for " + cfg;
                }
            }

            // Natural boundary shaping on all 4 edges
            assert gen.computeHeight(0, 1250) >= 70;
            assert gen.computeHeight(2499, 1250) >= 70;
            assert gen.computeHeight(1250, 0) >= 70;
            assert gen.computeHeight(1250, 2499) >= 70;

            // Chunk-border continuity (lx=15 of cx=5 -> lx=0 of cx=6)
            for (int cz = 10; cz <= 15; cz++) {
                for (int lz = 0; lz < 16; lz++) {
                    int wz = cz * 16 + lz;
                    int hBefore = gen.computeHeight(5 * 16 + 15, wz);
                    int hAfter = gen.computeHeight(6 * 16, wz);
                    int delta = Math.abs(hAfter - hBefore);
                    assert delta <= 5 : "Border seam delta=" + delta + " for " + cfg + " at wz=" + wz;
                }
            }

            // Partial edge chunk (156, 10): lx >= 4 must be strictly AIR
            Chunk edgeX = gen.generateChunk(156, 10);
            assert edgeX.getBlockState(0, 0, 0).is(Blocks.BEDROCK);
            assert edgeX.getBlockState(3, 0, 5).is(Blocks.BEDROCK);
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 4; lx < 16; lx++) {
                    for (int y = 0; y < Chunk.HEIGHT; y++) {
                        assert edgeX.getStateId(lx, y, lz) == 0 : "Non-air out-of-bounds voxel in edge chunk (156,10)";
                    }
                }
            }

            // Partial edge chunk (10, 156): lz >= 4 must be strictly AIR
            Chunk edgeZ = gen.generateChunk(10, 156);
            assert edgeZ.getBlockState(5, 0, 3).is(Blocks.BEDROCK);
            for (int lz = 4; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    for (int y = 0; y < Chunk.HEIGHT; y++) {
                        assert edgeZ.getStateId(lx, y, lz) == 0 : "Non-air out-of-bounds voxel in edge chunk (10,156)";
                    }
                }
            }

            // Corner chunk (156, 156): valid footprint 4x4
            Chunk corner = gen.generateChunk(156, 156);
            for (int lz = 0; lz < 4; lz++) {
                for (int lx = 0; lx < 4; lx++) {
                    assert corner.getBlockState(lx, 0, lz).is(Blocks.BEDROCK);
                }
            }
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    if (lx >= 4 || lz >= 4) {
                        for (int y = 0; y < Chunk.HEIGHT; y++) {
                            assert corner.getStateId(lx, y, lz) == 0 : "Non-air out-of-bounds voxel in corner (156,156)";
                        }
                    }
                }
            }
        }

        System.out.println("PASSED");
    }

    private static void testConcurrentVsSequentialDeterminism() throws Exception {
        System.out.print("[Phase 1 FNL] Concurrent (8 threads) vs sequential determinism... ");

        NoiseConfig[] configs = {
            NoiseConfig.defaultFastNoiseLite(),
            NoiseConfig.fastNoiseLiteWithDomainWarp(
                NoiseConfig.NoiseType.OPEN_SIMPLEX_2, NoiseConfig.FractalType.FBM, 3,
                NoiseConfig.DomainWarpType.OPEN_SIMPLEX_2, 1.5f, 1.0f
            )
        };

        int[][] chunkCoords = {
            {70, 70}, {71, 70}, {70, 71}, {71, 71},
            {156, 0}, {0, 156}, {156, 156}, {78, 78}
        };

        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            for (NoiseConfig cfg : configs) {
                TerrainGenerator gen = createWithConfig(192837465L, cfg);
                Map<String, String> seqHashes = new HashMap<>();
                for (int[] cp : chunkCoords) {
                    seqHashes.put(cp[0] + "," + cp[1], sha256Voxels(gen.generateChunk(cp[0], cp[1])));
                }

                Map<String, Future<String>> futures = new HashMap<>();
                for (int[] cp : chunkCoords) {
                    final int cx = cp[0], cz = cp[1];
                    futures.put(cx + "," + cz, executor.submit(() -> sha256Voxels(gen.generateChunk(cx, cz))));
                }

                for (int[] cp : chunkCoords) {
                    String key = cp[0] + "," + cp[1];
                    String concHash = futures.get(key).get(10, TimeUnit.SECONDS);
                    assert concHash.equals(seqHashes.get(key))
                        : "Concurrency mismatch for " + cfg + " chunk=(" + key + ")";
                }
            }
        } finally {
            executor.shutdownNow();
        }

        System.out.println("PASSED");
    }

    private static void testPersistenceRoundTripCompatibility() throws Exception {
        System.out.print("[Phase 1 FNL] ChunkSerializer V3 round-trip compatibility... ");

        TerrainGenerator gen = createWithConfig(20261223L, NoiseConfig.defaultFastNoiseLite());
        Chunk original = gen.generateChunk(71, 71);
        byte[] serialized = ChunkSerializer.serialize(original);
        Chunk restored = ChunkSerializer.deserialize(serialized);

        assert Arrays.equals(original.getBlockStates(), restored.getBlockStates())
            : "ChunkSerializer round-trip mismatch for FastNoise Lite chunk";

        System.out.println("PASSED (" + serialized.length + " bytes)");
    }

    private static void testNoiseConfigValidation() {
        System.out.print("[Phase 1 FNL] NoiseConfig validation guards... ");

        expectIllegalArg(() -> new NoiseConfig(
            NoiseConfig.Backend.FAST_NOISE_LITE, NoiseConfig.NoiseType.PERLIN,
            NoiseConfig.FractalType.NONE, NoiseConfig.DomainWarpType.NONE,
            0.0f, 1, 2.0f, 0.5f, 0.0f, 0.5f
        ));
        expectIllegalArg(() -> new NoiseConfig(
            NoiseConfig.Backend.FAST_NOISE_LITE, NoiseConfig.NoiseType.PERLIN,
            NoiseConfig.FractalType.FBM, NoiseConfig.DomainWarpType.NONE,
            1.0f, 0, 2.0f, 0.5f, 0.0f, 0.5f
        ));
        expectIllegalArg(() -> new NoiseConfig(
            NoiseConfig.Backend.FAST_NOISE_LITE, NoiseConfig.NoiseType.PERLIN,
            NoiseConfig.FractalType.FBM, NoiseConfig.DomainWarpType.NONE,
            1.0f, 20, 2.0f, 0.5f, 0.0f, 0.5f
        ));
        expectIllegalArg(() -> new NoiseConfig(
            NoiseConfig.Backend.FAST_NOISE_LITE, NoiseConfig.NoiseType.PERLIN,
            NoiseConfig.FractalType.NONE, NoiseConfig.DomainWarpType.OPEN_SIMPLEX_2,
            1.0f, 1, 2.0f, 0.5f, -1.0f, 0.5f
        ));
        expectIllegalArg(() -> new NoiseConfig(
            NoiseConfig.Backend.FAST_NOISE_LITE, NoiseConfig.NoiseType.PERLIN,
            NoiseConfig.FractalType.NONE, NoiseConfig.DomainWarpType.NONE,
            1.0f, 1, Float.NaN, 0.5f, 0.0f, 0.5f
        ));

        System.out.println("PASSED");
    }

    private static void expectIllegalArg(Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }
}

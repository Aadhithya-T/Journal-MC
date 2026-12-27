package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.noise.NoiseConfig;
import com.mcjournal.noise.NoiseGenerator;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.terrain.TerrainModifierPipeline;

/**
 * Standalone headless benchmark comparing existing SimplexNoise against
 * opt-in FastNoise Lite presets on both:
 * 1. Isolated 2D / 3D sample throughput (ns/sample, MSamples/s)
 * 2. Complete 100-chunk TerrainGenerator.generateChunk() performance (ms/chunk, chunks/s, MVoxels/s)
 *
 * Uses the same seed (20261223) and 100-chunk grid convention as FiniteTerrainGenerationTest.
 */
public class FastNoiseLiteBenchmark {

    private static final long SEED = 20261223L;
    private static final int WARMUP_SAMPLES = 200_000;
    private static final int BENCH_SAMPLES = 2_000_000;
    private static final int CHUNK_WARMUP = 40;
    private static final int CHUNK_SAMPLES = 100;

    private record Entry(String label, NoiseConfig config) {}

    public static void main(String[] args) {
        Entry[] entries = {
            new Entry("SIMPLEX (default v1)", NoiseConfig.DEFAULT),
            new Entry("FNL OpenSimplex2", NoiseConfig.defaultFastNoiseLite()),
            new Entry("FNL OpenSimplex2S", NoiseConfig.fastNoiseLite(
                NoiseConfig.NoiseType.OPEN_SIMPLEX_2S, NoiseConfig.FractalType.NONE, 1)),
            new Entry("FNL Perlin", NoiseConfig.fastNoiseLite(
                NoiseConfig.NoiseType.PERLIN, NoiseConfig.FractalType.NONE, 1)),
            new Entry("FNL OpenSimplex2 FBm(3)", NoiseConfig.fastNoiseLite(
                NoiseConfig.NoiseType.OPEN_SIMPLEX_2, NoiseConfig.FractalType.FBM, 3)),
            new Entry("FNL OpenSimplex2 + Warp", NoiseConfig.fastNoiseLiteWithDomainWarp(
                NoiseConfig.NoiseType.OPEN_SIMPLEX_2, NoiseConfig.FractalType.NONE, 1,
                NoiseConfig.DomainWarpType.OPEN_SIMPLEX_2, 1.5f, 1.0f))
        };

        System.out.println("=========================================================================");
        System.out.println("  PHASE 1 BENCHMARK: SimplexNoise vs FastNoise Lite (Seed " + SEED + ")");
        System.out.println("=========================================================================");
        System.out.println("Java: " + System.getProperty("java.version") + " | OS: " + System.getProperty("os.name"));
        System.out.println();

        System.out.println("--- Isolated Noise Throughput (2M samples after 200K warmup) ---");
        System.out.printf("%-26s | %10s | %11s | %10s | %11s%n",
            "Backend / Preset", "2D ns/smp", "2D MSmp/s", "3D ns/smp", "3D MSmp/s");
        System.out.println("---------------------------+------------+-------------+------------+------------");

        double sink = 0.0;
        for (Entry e : entries) {
            NoiseGenerator ng = e.config.createGenerator(SEED);

            // Warmup 2D & 3D
            for (int i = 0; i < WARMUP_SAMPLES; i++) {
                double x = (i & 1023) * 0.037;
                double y = ((i >> 10) & 255) * 0.051;
                double z = (i & 511) * 0.043;
                sink += ng.noise2D(x, z);
                sink += ng.noise3D(x, y, z);
            }

            long t2Start = System.nanoTime();
            for (int i = 0; i < BENCH_SAMPLES; i++) {
                double x = (i & 1023) * 0.037;
                double z = ((i >> 10) & 1023) * 0.043;
                sink += ng.noise2D(x, z);
            }
            long t2Nanos = System.nanoTime() - t2Start;

            long t3Start = System.nanoTime();
            for (int i = 0; i < BENCH_SAMPLES; i++) {
                double x = (i & 1023) * 0.037;
                double y = ((i >> 10) & 255) * 0.051;
                double z = ((i >> 6) & 1023) * 0.043;
                sink += ng.noise3D(x, y, z);
            }
            long t3Nanos = System.nanoTime() - t3Start;

            double ns2 = (double) t2Nanos / BENCH_SAMPLES;
            double msps2 = (BENCH_SAMPLES / 1_000_000.0) / (t2Nanos / 1_000_000_000.0);
            double ns3 = (double) t3Nanos / BENCH_SAMPLES;
            double msps3 = (BENCH_SAMPLES / 1_000_000.0) / (t3Nanos / 1_000_000_000.0);

            System.out.printf("%-26s | %10.2f | %11.2f | %10.2f | %11.2f%n",
                e.label, ns2, msps2, ns3, msps3);
        }

        System.out.println();
        System.out.println("--- Complete Chunk Generation (100 full chunks after 40 warmup) ---");
        System.out.printf("%-26s | %11s | %10s | %11s%n",
            "Backend / Preset", "Avg ms/chk", "chunks/s", "MVoxels/s");
        System.out.println("---------------------------+-------------+------------+------------");

        long voxelSink = 0;
        for (Entry e : entries) {
            TerrainGenerator gen = new TerrainGenerator(
                SEED,
                WorldBounds.DEFAULT,
                BiomeRegistry.createDefaultRegistry(),
                TerrainModifierPipeline.empty(),
                new StructureRegistry(),
                e.config
            );

            for (int i = 0; i < CHUNK_WARMUP; i++) {
                Chunk c = gen.generateChunk(10 + (i % 5), 10 + (i / 5));
                voxelSink += c.getStateId(0, 64, 0);
            }

            long start = System.nanoTime();
            for (int i = 0; i < CHUNK_SAMPLES; i++) {
                int cx = 20 + (i % 10);
                int cz = 20 + (i / 10);
                Chunk c = gen.generateChunk(cx, cz);
                voxelSink += c.getStateId(8, 64, 8);
            }
            long elapsedNanos = System.nanoTime() - start;

            double secs = elapsedNanos / 1_000_000_000.0;
            double avgMs = (elapsedNanos / 1_000_000.0) / CHUNK_SAMPLES;
            double cps = CHUNK_SAMPLES / secs;
            double mvps = (CHUNK_SAMPLES * (double) Chunk.TOTAL_VOXELS / 1_000_000.0) / secs;

            System.out.printf("%-26s | %11.2f | %10.1f | %11.2f%n",
                e.label, avgMs, cps, mvps);
        }

        if (sink == Double.NaN || voxelSink == Long.MIN_VALUE) {
            System.out.println(sink + voxelSink);
        }
    }
}

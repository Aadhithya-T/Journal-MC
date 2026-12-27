package com.mcjournal.test;

import com.mcjournal.*;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.BiomeVisualPalette;
import com.mcjournal.client.RenderingConfig;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateSampler;

import java.util.Set;

/**
 * Headless automated tests for Phase 2.5 M7:
 * 1. Biome tint selection & fallback behavior for unknown/null biomes.
 * 2. Smooth biome transition blending across neighboring biomes.
 * 3. Sky-visibility byte encoding precision and greedy packKey round-trip.
 * 4. Sky-visibility calculations: exposed terrain, overhangs, deep caves, leaves & water.
 * 5. Chunk-boundary sky-visibility invariance (zero seam between adjacent chunks).
 * 6. Sky-visibility dirty propagation after block mutations within PAD=8.
 * 7. Foliage species+skyVis float packing safety margins.
 * 8. RenderingConfig M7 toggle behavior.
 */
public class BiomeAndSkyVisibilityTest {

    public static void main(String[] args) {
        System.out.println("=== Running Phase 2.5 M7 Biome & Sky-Visibility Tests ===");

        testBiomeTintSelectionAndFallback();
        testBiomeTransitionSmoothness();
        testTintByteEncodingPrecision();
        testGreedyPackKeyAndFoliagePacking();
        testSkyVisibilityExposedOverhangCave();
        testSkyVisibilityLeavesAndWater();
        testChunkBoundarySymmetry();
        testSkyVisibilityUpdateOnBlockChange();
        testM7ConfigToggles();

        System.out.println("All BiomeAndSkyVisibilityTest assertions passed successfully!");
    }

    private static void testBiomeTintSelectionAndFallback() {
        System.out.print("[M7] Biome tint selection & fallback... ");

        BiomeVisualPalette.TintSet plains = BiomeVisualPalette.getForBiomeId("plains");
        BiomeVisualPalette.TintSet forest = BiomeVisualPalette.getForBiomeId("forest");
        BiomeVisualPalette.TintSet mountains = BiomeVisualPalette.getForBiomeId("mountains");
        BiomeVisualPalette.TintSet desert = BiomeVisualPalette.getForBiomeId("desert");
        BiomeVisualPalette.TintSet ocean = BiomeVisualPalette.getForBiomeId("ocean");

        // Each biome has a distinct subtle identity (not all identical, not overly saturated)
        assertTrue(desert.grassR() > forest.grassR() + 0.2f, "Desert grass tint must be warmer than forest");
        assertTrue(forest.grassR() < plains.grassR(), "Forest grass tint must be cooler than plains");
        assertTrue(ocean.waterB() > desert.waterB() + 0.1f, "Ocean water tint must be bluer than desert oasis");
        assertTrue(mountains.fogB() > desert.fogB() + 0.1f, "Mountain fog tint must be cooler than desert fog");

        // Case-insensitive lookup
        assertTrue(BiomeVisualPalette.getForBiomeId("FOREST").equals(forest), "Lookup must be case-insensitive");

        // Unknown / null / blank fall back safely to NEUTRAL (1,1,1)
        assertTrue(BiomeVisualPalette.getForBiomeId(null).equals(BiomeVisualPalette.TintSet.NEUTRAL), "Null ID -> NEUTRAL");
        assertTrue(BiomeVisualPalette.getForBiomeId("").equals(BiomeVisualPalette.TintSet.NEUTRAL), "Blank ID -> NEUTRAL");
        assertTrue(BiomeVisualPalette.getForBiomeId("volcanic_wastes").equals(BiomeVisualPalette.TintSet.NEUTRAL), "Unknown ID -> NEUTRAL");
        assertTrue(BiomeVisualPalette.getForBiome((Biome) null).equals(BiomeVisualPalette.TintSet.NEUTRAL), "Null Biome -> NEUTRAL");

        // Sanity bound: no extreme oversaturation outside [0.65..1.35]
        for (BiomeVisualPalette.TintSet t : new BiomeVisualPalette.TintSet[]{plains, forest, mountains, desert, ocean}) {
            assertInRange(t.grassR(), 0.65f, 1.35f, "grassR");
            assertInRange(t.grassG(), 0.65f, 1.35f, "grassG");
            assertInRange(t.grassB(), 0.65f, 1.35f, "grassB");
            assertInRange(t.foliageR(), 0.65f, 1.35f, "foliageR");
            assertInRange(t.waterB(), 0.65f, 1.35f, "waterB");
            assertInRange(t.fogR(), 0.65f, 1.35f, "fogR");
        }

        // Null sampler fallback
        BiomeVisualPalette.BlendedTints fallback = BiomeVisualPalette.sampleBlended(null, 100, 100);
        assertNear(fallback.grassR, 1.0f, 1e-6f, "Null sampler grassR fallback");
        assertNear(fallback.waterB, 1.0f, 1e-6f, "Null sampler waterB fallback");

        System.out.println("PASSED");
    }

    private static void testBiomeTransitionSmoothness() {
        System.out.print("[M7] Smooth biome transition blending... ");

        long seed = 20261223L;
        BiomeSampler sampler = new BiomeSampler(BiomeRegistry.createDefaultRegistry(), new ClimateSampler(seed));

        BiomeVisualPalette.BlendedTints prev = new BiomeVisualPalette.BlendedTints();
        BiomeVisualPalette.BlendedTints cur = new BiomeVisualPalette.BlendedTints();

        float maxStepGrass = 0.0f;
        float maxStepWater = 0.0f;
        float maxStepFog = 0.0f;
        boolean sawVariation = false;

        // Sweep across 800 blocks to cross multiple biome boundaries
        BiomeVisualPalette.sampleBlended(sampler, 600, 1200, prev);
        float firstGrassR = prev.grassR;

        for (int wx = 602; wx <= 1400; wx += 2) {
            BiomeVisualPalette.sampleBlended(sampler, wx, 1200, cur);
            float dg = Math.max(Math.abs(cur.grassR - prev.grassR),
                       Math.max(Math.abs(cur.grassG - prev.grassG), Math.abs(cur.grassB - prev.grassB)));
            float dw = Math.max(Math.abs(cur.waterR - prev.waterR),
                       Math.max(Math.abs(cur.waterG - prev.waterG), Math.abs(cur.waterB - prev.waterB)));
            float df = Math.max(Math.abs(cur.fogR - prev.fogR),
                       Math.max(Math.abs(cur.fogG - prev.fogG), Math.abs(cur.fogB - prev.fogB)));
            maxStepGrass = Math.max(maxStepGrass, dg);
            maxStepWater = Math.max(maxStepWater, dw);
            maxStepFog = Math.max(maxStepFog, df);
            if (Math.abs(cur.grassR - firstGrassR) > 0.05f) sawVariation = true;

            BiomeVisualPalette.BlendedTints swap = prev;
            prev = cur;
            cur = swap;
        }

        assertTrue(sawVariation, "Sweep must traverse visibly distinct biomes");
        assertTrue(maxStepGrass < 0.03f, "Grass tint transition jumped too abruptly: " + maxStepGrass);
        assertTrue(maxStepWater < 0.03f, "Water tint transition jumped too abruptly: " + maxStepWater);
        assertTrue(maxStepFog < 0.03f, "Fog tint transition jumped too abruptly: " + maxStepFog);

        System.out.printf("PASSED (maxStep: grass=%.4f water=%.4f fog=%.4f)%n", maxStepGrass, maxStepWater, maxStepFog);
    }

    private static void testTintByteEncodingPrecision() {
        System.out.print("[M7] Biome tint byte encoding round-trip... ");

        for (float v = 0.5f; v <= 1.5f; v += 0.05f) {
            byte enc = BiomeVisualPalette.encodeTintByte(v);
            float dec = BiomeVisualPalette.decodeTintByte(enc);
            assertNear(dec, v, 0.005f, "Tint round-trip drift for " + v);
        }
        // Out-of-range clamp
        assertNear(BiomeVisualPalette.decodeTintByte(BiomeVisualPalette.encodeTintByte(0.1f)), 0.5f, 1e-4f, "Low clamp");
        assertNear(BiomeVisualPalette.decodeTintByte(BiomeVisualPalette.encodeTintByte(2.2f)), 1.5f, 1e-4f, "High clamp");

        System.out.println("PASSED");
    }

    private static void testGreedyPackKeyAndFoliagePacking() {
        System.out.print("[M7] GreedySliceMesher packKey & foliage species+skyVis packing... ");

        int stateId = 42;
        long key = GreedySliceMesher.packKey(stateId, 2, 1, 2, 3, 0, 0, 1, 2, 3);
        assertTrue(GreedySliceMesher.unpackStateId(key) == stateId, "stateId mismatch");
        assertTrue(GreedySliceMesher.unpackRot(key) == 2, "rot mismatch");
        assertTrue(GreedySliceMesher.unpackAO(key, 0) == 1, "ao0 mismatch");
        assertTrue(GreedySliceMesher.unpackAO(key, 1) == 2, "ao1 mismatch");
        assertTrue(GreedySliceMesher.unpackAO(key, 2) == 3, "ao2 mismatch");
        assertTrue(GreedySliceMesher.unpackAO(key, 3) == 0, "ao3 mismatch");
        assertTrue(GreedySliceMesher.unpackSkyVis(key, 0) == 0, "sv0 mismatch");
        assertTrue(GreedySliceMesher.unpackSkyVis(key, 1) == 1, "sv1 mismatch");
        assertTrue(GreedySliceMesher.unpackSkyVis(key, 2) == 2, "sv2 mismatch");
        assertTrue(GreedySliceMesher.unpackSkyVis(key, 3) == 3, "sv3 mismatch");

        // Legacy 6-arg overload defaults all skyVis buckets to 3 (full sky)
        long legacyKey = GreedySliceMesher.packKey(stateId, 1, 0, 1, 2, 3);
        for (int c = 0; c < 4; c++) {
            assertTrue(GreedySliceMesher.unpackSkyVis(legacyKey, c) == 3, "Legacy packKey corner " + c + " must default to 3");
        }

        // Verify foliage encoding matches GLSL decode across all 6 species and endpoints
        for (int sp = 0; sp <= 5; sp++) {
            for (float sv : new float[]{0.0f, 0.25f, 0.5f, 0.75f, 1.0f}) {
                float packed = ChunkMeshBuilder.packFoliageChannel(sp, sv);
                int decodedSp = (int) Math.floor(packed * 0.5f + 0.001f);
                float decodedSv = Math.clamp(packed - decodedSp * 2.0f, 0.0f, 1.0f);
                assertTrue(decodedSp == sp, "Species mismatch for sp=" + sp + " sv=" + sv + " got " + decodedSp);
                assertNear(decodedSv, sv, 1e-5f, "SkyVis mismatch for sp=" + sp + " sv=" + sv);
            }
        }

        System.out.println("PASSED");
    }

    private static void testSkyVisibilityExposedOverhangCave() {
        System.out.print("[M7] Sky visibility for exposed terrain, overhang & deep cave... ");

        ChunkManager mgr = new ChunkManager(2, 42L, null, WorldBounds.UNBOUNDED);
        Chunk chunk = new Chunk(0, 0);
        // Solid stone floor at y=50, sealed stone cavern at y=10..13 (solid roof y=14..49)
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                for (int y = 0; y <= 50; y++) {
                    if (y >= 10 && y <= 13 && x >= 4 && x <= 11 && z >= 4 && z <= 11) {
                        continue; // Sealed deep cave chamber
                    }
                    chunk.setBlockState(x, y, z, Blocks.STONE.getDefaultState());
                }
            }
        }
        // Overhang roof at y=55 covering x in [0..7], z in [0..15] with closed back wall at x=0 and side walls
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x <= 7; x++) {
                chunk.setBlockState(x, 55, z, Blocks.STONE.getDefaultState());
            }
            for (int y = 51; y <= 54; y++) {
                chunk.setBlockState(0, y, z, Blocks.STONE.getDefaultState());
            }
        }
        for (int x = 0; x <= 7; x++) {
            for (int y = 51; y <= 54; y++) {
                chunk.setBlockState(x, y, 0, Blocks.STONE.getDefaultState());
                chunk.setBlockState(x, y, 15, Blocks.STONE.getDefaultState());
            }
        }
        mgr.setChunk(new ChunkPos(0, 0), chunk);

        SkyVisibilityCalculator.SkyVolume vol = SkyVisibilityCalculator.computeStandalone(ChunkNeighborhood.of(chunk, mgr));

        // 1. Exposed terrain receives full sky visibility (15)
        assertTrue(vol.getSkyLight(12, 51, 8) == 15, "Exposed air must be 15, got " + vol.getSkyLight(12, 51, 8));
        assertTrue(vol.getSkyLight(10, 56, 8) == 15, "High sky above overhang must be 15");

        // 2. Under overhang gradually dims as distance from open sky (x=8) increases
        int edge = vol.getSkyLight(7, 51, 8);
        int mid = vol.getSkyLight(4, 51, 8);
        int deep = vol.getSkyLight(1, 51, 8);
        assertTrue(edge > mid && mid > deep, "Overhang must darken monotonically inward: edge=" + edge + " mid=" + mid + " deep=" + deep);
        assertTrue(edge >= 11 && edge <= 14, "Overhang mouth should be softly shaded: " + edge);
        assertTrue(deep <= 3, "Deep overhang (7 blocks inside) must be strongly shaded: " + deep);

        // 3. Sealed deep cave receives 0 sky visibility (both volume and point sampler)
        assertTrue(vol.getSkyLight(8, 11, 8) == 0, "Sealed deep cave must have 0 sky visibility, got " + vol.getSkyLight(8, 11, 8));
        assertNear(SkyVisibilityCalculator.samplePointSkyVisibility(mgr, 12, 51, 8), 1.0f, 1e-5f, "Point sampler exposed surface");
        assertNear(SkyVisibilityCalculator.samplePointSkyVisibility(mgr, 8, 11, 8), 0.0f, 1e-5f, "Point sampler sealed deep cave");
        float ptEdge = SkyVisibilityCalculator.samplePointSkyVisibility(mgr, 7, 51, 8);
        float ptMid = SkyVisibilityCalculator.samplePointSkyVisibility(mgr, 4, 51, 8);
        assertTrue(ptEdge > ptMid && ptMid > 0.0f, "Point sampler overhang gradient: edge=" + ptEdge + " mid=" + ptMid);

        // 4. Verify GreedySliceMesher emits skyVis in aColor.g while preserving AO in aColor.r
        boolean prevM7Sky = RenderingConfig.m7SkyVisibilityEnabled;
        try {
            RenderingConfig.m7SkyVisibilityEnabled = true;
            ChunkMeshBuilder.MeshData mesh = ChunkMeshBuilder.buildMesh(ChunkNeighborhood.of(chunk, mgr));
            boolean foundFullSky = false;
            boolean foundZeroSkyCave = false;
            boolean foundPartialOverhang = false;
            for (int i = 0; i < mesh.solidVertices.length; i += 13) {
                float y = mesh.solidVertices[i + 1];
                float skyG = mesh.solidVertices[i + 8];
                if (y > 50.5f && skyG > 0.99f) foundFullSky = true;
                if (y >= 9.5f && y <= 14.5f && skyG < 0.01f) foundZeroSkyCave = true;
                if (y >= 50.5f && y <= 55.5f && skyG > 0.1f && skyG < 0.9f) foundPartialOverhang = true;
            }
            assertTrue(foundFullSky, "Solid mesh must emit skyVis=1.0 on exposed surface");
            assertTrue(foundZeroSkyCave, "Solid mesh must emit skyVis=0.0 in sealed deep cave");
            assertTrue(foundPartialOverhang, "Solid mesh must emit intermediate skyVis beneath overhang");
        } finally {
            RenderingConfig.m7SkyVisibilityEnabled = prevM7Sky;
        }

        System.out.printf("PASSED (edge=%d mid=%d deep=%d cave=0)%n", edge, mid, deep);
    }

    private static void testSkyVisibilityLeavesAndWater() {
        System.out.print("[M7] Sky visibility attenuation through leaves and water... ");

        ChunkManager mgr = new ChunkManager(2, 42L, null, WorldBounds.UNBOUNDED);
        Chunk chunk = new Chunk(0, 0);
        // Column (4, 4): 3 stacked oak leaf layers at y=65..67
        chunk.setBlockState(4, 65, 4, Blocks.OAK_LEAVES.getDefaultState());
        chunk.setBlockState(4, 66, 4, Blocks.OAK_LEAVES.getDefaultState());
        chunk.setBlockState(4, 67, 4, Blocks.OAK_LEAVES.getDefaultState());
        // Make a 3x3 canopy cap at y=67 so lateral air doesn't bypass leaf drop at (4,64,4)
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                chunk.setBlockState(4 + dx, 67, 4 + dz, Blocks.OAK_LEAVES.getDefaultState());
            }
        }
        // Column (12, 12): 5-block-deep water column surrounded by stone walls
        for (int y = 55; y <= 60; y++) {
            chunk.setBlockState(12, y, 12, Blocks.WATER.getDefaultState());
            chunk.setBlockState(11, y, 12, Blocks.STONE.getDefaultState());
            chunk.setBlockState(13, y, 12, Blocks.STONE.getDefaultState());
            chunk.setBlockState(12, y, 11, Blocks.STONE.getDefaultState());
            chunk.setBlockState(12, y, 13, Blocks.STONE.getDefaultState());
        }
        mgr.setChunk(new ChunkPos(0, 0), chunk);

        SkyVisibilityCalculator.SkyVolume vol = SkyVisibilityCalculator.computeStandalone(ChunkNeighborhood.of(chunk, mgr));

        int underCanopy = vol.getSkyLight(4, 64, 4);
        assertTrue(underCanopy < 15 && underCanopy >= 7, "Under leaf canopy should be gently shaded: " + underCanopy);

        int waterTop = vol.getSkyLight(12, 60, 12);
        int waterDeep = vol.getSkyLight(12, 55, 12);
        assertTrue(waterTop > waterDeep, "Deeper water must receive less vertical skylight: top=" + waterTop + " deep=" + waterDeep);

        System.out.printf("PASSED (underCanopy=%d waterTop=%d waterDeep=%d)%n", underCanopy, waterTop, waterDeep);
    }

    private static void testChunkBoundarySymmetry() {
        System.out.print("[M7] Chunk-boundary sky-visibility symmetry (zero seam)... ");

        ChunkManager mgr = new ChunkManager(3, 42L, null, WorldBounds.UNBOUNDED);
        Chunk cW = new Chunk(0, 0);
        Chunk cE = new Chunk(1, 0);

        // Floor across both chunks at y=60, overhang roof spanning across boundary x=11..20 (local 11..15 in cW, 0..4 in cE)
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                cW.setBlockState(x, 60, z, Blocks.STONE.getDefaultState());
                cE.setBlockState(x, 60, z, Blocks.STONE.getDefaultState());
                if (x >= 10) cW.setBlockState(x, 65, z, Blocks.STONE.getDefaultState());
                if (x <= 5) cE.setBlockState(x, 65, z, Blocks.STONE.getDefaultState());
            }
        }
        // Extra stone pillar inside cE at x=3, z=8 (3 blocks past boundary) to test cross-chunk BFS
        for (int y = 61; y <= 64; y++) {
            cE.setBlockState(3, y, 8, Blocks.STONE.getDefaultState());
        }
        mgr.setChunk(new ChunkPos(0, 0), cW);
        mgr.setChunk(new ChunkPos(1, 0), cE);

        SkyVisibilityCalculator.SkyVolume volW = SkyVisibilityCalculator.computeStandalone(ChunkNeighborhood.of(cW, mgr));
        SkyVisibilityCalculator.SkyVolume volE = SkyVisibilityCalculator.computeStandalone(ChunkNeighborhood.of(cE, mgr));

        // Every shared voxel at world X=15 (cW lx=15, cE lx=-1) and X=16 (cW lx=16, cE lx=0) MUST match bit-for-bit
        for (int z = 0; z < 16; z++) {
            for (int y = 61; y <= 65; y++) {
                int wAt15 = volW.getSkyLight(15, y, z);
                int eAt15 = volE.getSkyLight(-1, y, z);
                assertTrue(wAt15 == eAt15, "Boundary mismatch at x=15,y=" + y + ",z=" + z + " (" + wAt15 + " vs " + eAt15 + ")");

                int wAt16 = volW.getSkyLight(16, y, z);
                int eAt16 = volE.getSkyLight(0, y, z);
                assertTrue(wAt16 == eAt16, "Boundary mismatch at x=16,y=" + y + ",z=" + z + " (" + wAt16 + " vs " + eAt16 + ")");
            }
        }

        System.out.println("PASSED");
    }

    private static void testSkyVisibilityUpdateOnBlockChange() {
        System.out.print("[M7] Sky-visibility updates after block mutations... ");

        ChunkManager mgr = new ChunkManager(2, 42L, null, WorldBounds.UNBOUNDED);
        Chunk c0 = new Chunk(0, 0);
        Chunk c1 = new Chunk(1, 0);
        mgr.setChunk(new ChunkPos(0, 0), c0);
        mgr.setChunk(new ChunkPos(1, 0), c1);

        // Build roof spanning world X=12..19 at y=65 over floor y=60
        for (int wx = 12; wx <= 19; wx++) {
            for (int wz = 4; wz <= 12; wz++) {
                mgr.setBlockStateAt(wx, 65, wz, Blocks.STONE.getDefaultState());
            }
        }
        mgr.getDirtyChunks().drainDirtyChunks();

        SkyVisibilityCalculator.SkyVolume before = SkyVisibilityCalculator.computeStandalone(ChunkNeighborhood.of(c1, mgr));
        int beforeLight = before.getSkyLight(0, 62, 8); // world (16, 62, 8) sheltered

        // Break skylight hole near chunk border inside chunk 0 at world (12, 65, 8) (lx=12 >= 8 -> PAD=8 reaches c1!)
        mgr.setBlockStateAt(12, 65, 8, Blocks.AIR.getDefaultState());
        Set<ChunkPos> dirty = mgr.getDirtyChunks().drainDirtyChunks();
        assertTrue(dirty.contains(new ChunkPos(0, 0)), "Center chunk (0,0) must be marked dirty");
        assertTrue(dirty.contains(new ChunkPos(1, 0)), "Neighbor chunk (1,0) within PAD=8 must be marked dirty on opacity change");

        // Replacing stone with dirt (same opaque class) should NOT mark neighbor dirty
        mgr.setBlockStateAt(13, 65, 8, Blocks.DIRT.getDefaultState());
        Set<ChunkPos> dirtyOpaqueSwap = mgr.getDirtyChunks().drainDirtyChunks();
        assertTrue(dirtyOpaqueSwap.size() == 1 && dirtyOpaqueSwap.contains(new ChunkPos(0, 0)),
                "Opaque-to-opaque swap must only mark center chunk dirty, got: " + dirtyOpaqueSwap);

        // Break a second block directly over (16, 65, 8) and verify sky light climbs to 15
        mgr.setBlockStateAt(16, 65, 8, Blocks.AIR.getDefaultState());
        SkyVisibilityCalculator.SkyVolume after = SkyVisibilityCalculator.computeStandalone(ChunkNeighborhood.of(c1, mgr));
        int afterLight = after.getSkyLight(0, 62, 8);
        assertTrue(afterLight == 15 && afterLight > beforeLight,
                "Sky light must jump to 15 when overhead roof is removed: before=" + beforeLight + " after=" + afterLight);

        System.out.printf("PASSED (before=%d after=%d)%n", beforeLight, afterLight);
    }

    private static void testM7ConfigToggles() {
        System.out.print("[M7] RenderingConfig M7 toggle compatibility... ");

        boolean prevBiome = RenderingConfig.m7BiomeAtmosphereEnabled;
        boolean prevSky = RenderingConfig.m7SkyVisibilityEnabled;
        try {
            assertTrue(RenderingConfig.m7BiomeAtmosphereEnabled, "M7 biome atmosphere should default enabled");
            assertTrue(RenderingConfig.m7SkyVisibilityEnabled, "M7 sky visibility should default enabled");

            // Disabling M7 sky visibility must emit uniform skyVis = 1.0 in solid vertices (matching M6)
            ChunkManager mgr = new ChunkManager(2, 42L, null, WorldBounds.UNBOUNDED);
            Chunk c = new Chunk(0, 0);
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    c.setBlockState(x, 40, z, Blocks.STONE.getDefaultState());
                    c.setBlockState(x, 50, z, Blocks.STONE.getDefaultState());
                }
            }
            mgr.setChunk(new ChunkPos(0, 0), c);

            RenderingConfig.m7SkyVisibilityEnabled = false;
            ChunkMeshBuilder.MeshData meshOff = ChunkMeshBuilder.buildMesh(ChunkNeighborhood.of(c, mgr));
            for (int i = 0; i < meshOff.solidVertices.length; i += 13) {
                assertNear(meshOff.solidVertices[i + 8], 1.0f, 1e-6f,
                        "With m7SkyVisibilityEnabled=false, solid aColor.g must stay 1.0");
            }
        } finally {
            RenderingConfig.m7BiomeAtmosphereEnabled = prevBiome;
            RenderingConfig.m7SkyVisibilityEnabled = prevSky;
        }

        System.out.println("PASSED");
    }

    private static void assertInRange(float val, float min, float max, String label) {
        if (val < min || val > max) {
            throw new AssertionError(label + " out of range [" + min + ".." + max + "]: " + val);
        }
    }

    private static void assertNear(float actual, float expected, float eps, String msg) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError(msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }
}

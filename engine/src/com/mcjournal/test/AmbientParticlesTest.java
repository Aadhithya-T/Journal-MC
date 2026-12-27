package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPos;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.ParticleManager;
import com.mcjournal.client.ParticleManager.AmbientKind;
import com.mcjournal.client.RenderingConfig;
import com.mcjournal.world.WorldBounds;
import org.joml.Vector3f;

/**
 * Headless automated tests for Phase 2.5 M8 Environmental Particles & Ambient Effects:
 * 1. Context-aware selection rules across biomes, sky visibility, time of day, leaves, and water.
 * 2. Strict biome restrictions (no forest leaves/pollen/fireflies in desert; no fireflies at midday).
 * 3. Sky-visibility restrictions (cave dust strictly sheltered; pollen/mist exposed).
 * 4. Bounded particle caps across density levels + splash particle cap.
 * 5. Deterministic spawning reproducibility (identical positions & kinds across runs).
 * 6. Particle lifetime aging, solid-block avoidance, and cleanup.
 * 7. World/chunk unload culling (zero orphaned particles).
 * 8. RenderingConfig master toggle and density=0 disabling behavior.
 * 9. Headless resource lifecycle safety (clear & cleanup with no GL context).
 */
public class AmbientParticlesTest {

    public static void main(String[] args) {
        System.out.println("=== Running Phase 2.5 M8 Ambient Particles Tests ===");

        testSelectionRulesAndBiomeRestrictions();
        testDensityCapsAndToggles();
        testDeterministicSpawningAndBounds();
        testLifetimeAgingAndChunkUnloadCulling();
        testSplashCapAndHeadlessCleanup();

        System.out.println("All AmbientParticlesTest assertions passed successfully!");
    }

    private static void testSelectionRulesAndBiomeRestrictions() {
        System.out.print("[M8] Selection rules, biome & sky-visibility restrictions... ");

        // Cave dust strictly when sheltered (skyVis <= 0.35), any biome, day or night
        assertEq(ParticleManager.selectAmbientKind("desert", 0.0f, 0.9f, false, false, 0.1), AmbientKind.CAVE_DUST, "Desert deep cave -> CAVE_DUST");
        assertEq(ParticleManager.selectAmbientKind("forest", 0.25f, -0.5f, true, false, 0.5), AmbientKind.CAVE_DUST, "Forest night cave -> CAVE_DUST");
        assertEq(ParticleManager.selectAmbientKind("mountains", 0.35f, 0.8f, false, false, 0.9), AmbientKind.CAVE_DUST, "Mountain overhang -> CAVE_DUST");

        // Desert: strictly DESERT_DUST during day (no pollen, no leaves, no fireflies, no mist)
        assertEq(ParticleManager.selectAmbientKind("desert", 1.0f, 0.9f, false, false, 0.1), AmbientKind.DESERT_DUST, "Desert day -> DESERT_DUST");
        assertEq(ParticleManager.selectAmbientKind("desert", 1.0f, 0.9f, true, true, 0.1), AmbientKind.DESERT_DUST, "Desert near leaves/water still -> DESERT_DUST");
        assertEq(ParticleManager.selectAmbientKind("desert", 1.0f, -0.5f, false, false, 0.1), null, "Desert night -> no fireflies");
        assertEq(ParticleManager.selectAmbientKind("desert", 0.40f, 0.9f, false, false, 0.1), null, "Desert partial sky < 0.50 -> null");

        // Forest: leaves near canopy, pollen outdoors, fireflies at dusk/night
        assertEq(ParticleManager.selectAmbientKind("forest", 0.8f, 0.9f, true, false, 0.1), AmbientKind.FOREST_LEAF, "Forest near leaves -> FOREST_LEAF");
        assertEq(ParticleManager.selectAmbientKind("forest", 0.8f, 0.9f, false, false, 0.1), AmbientKind.POLLEN, "Forest open air -> POLLEN");
        assertEq(ParticleManager.selectAmbientKind("forest", 0.9f, -0.4f, true, false, 0.2), AmbientKind.FIREFLY, "Forest night -> FIREFLY");

        // Plains: pollen daytime, shore mist near water, fireflies at night
        assertEq(ParticleManager.selectAmbientKind("plains", 1.0f, 0.9f, false, false, 0.5), AmbientKind.POLLEN, "Plains day -> POLLEN");
        assertEq(ParticleManager.selectAmbientKind("plains", 1.0f, 0.9f, false, true, 0.1), AmbientKind.SHORE_MIST, "Plains near water -> SHORE_MIST");
        assertEq(ParticleManager.selectAmbientKind("plains", 1.0f, -0.3f, false, false, 0.5), AmbientKind.FIREFLY, "Plains night -> FIREFLY");

        // Ocean & mountains & unknown biome
        assertEq(ParticleManager.selectAmbientKind("ocean", 1.0f, 0.9f, false, true, 0.2), AmbientKind.SHORE_MIST, "Ocean exposed water -> SHORE_MIST");
        assertEq(ParticleManager.selectAmbientKind("ocean", 1.0f, 0.9f, false, false, 0.2), null, "Ocean away from water -> null");
        assertEq(ParticleManager.selectAmbientKind("ocean", 1.0f, -0.5f, false, true, 0.2), null, "Ocean night -> null");
        assertEq(ParticleManager.selectAmbientKind("mountains", 1.0f, 0.9f, false, false, 0.2), null, "Exposed mountains stay clear");
        assertEq(ParticleManager.selectAmbientKind("custom_unknown", 1.0f, 0.9f, false, false, 0.2), null, "Unknown biome fallback -> null");

        System.out.println("PASSED");
    }

    private static void testDensityCapsAndToggles() {
        System.out.print("[M8] Density caps & RenderingConfig toggle compatibility... ");

        assertTrue(RenderingConfig.m8AmbientParticlesEnabled, "M8 should default enabled");
        assertTrue(RenderingConfig.m8ParticleDensity == 2, "M8 default density should be Medium (2)");
        assertTrue(ParticleManager.getDensityCap(0) == 0, "Density 0 cap must be 0");
        assertTrue(ParticleManager.getDensityCap(1) == 64, "Density 1 cap must be 64");
        assertTrue(ParticleManager.getDensityCap(2) == 144, "Density 2 cap must be 144");
        assertTrue(ParticleManager.getDensityCap(3) == ParticleManager.MAX_AMBIENT_PARTICLES, "Density 3 cap must match MAX");

        ChunkManager mgr = new ChunkManager(2, 20261223L, null, WorldBounds.UNBOUNDED);
        Chunk c = new Chunk(0, 0);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                c.setBlockState(x, 60, z, Blocks.GRASS.getDefaultState());
            }
        }
        mgr.setChunk(new ChunkPos(0, 0), c);

        ParticleManager pm = new ParticleManager();
        boolean prevEn = RenderingConfig.m8AmbientParticlesEnabled;
        int prevDen = RenderingConfig.m8ParticleDensity;
        try {
            RenderingConfig.m8AmbientParticlesEnabled = false;
            pm.populateDeterministic(42L, mgr, new Vector3f(8, 64, 8), new Vector3f(0, 0, -1), 0.9f, 0.0f);
            assertTrue(pm.getAmbientCount() == 0, "Disabled M8 must spawn 0 ambient particles");

            RenderingConfig.m8AmbientParticlesEnabled = true;
            RenderingConfig.m8ParticleDensity = 0;
            pm.populateDeterministic(42L, mgr, new Vector3f(8, 64, 8), new Vector3f(0, 0, -1), 0.9f, 0.0f);
            assertTrue(pm.getAmbientCount() == 0, "Density 0 must spawn 0 ambient particles");

            RenderingConfig.m8ParticleDensity = 1;
            pm.populateDeterministic(42L, mgr, new Vector3f(8, 64, 8), new Vector3f(0, 0, -1), 0.9f, 0.0f);
            assertTrue(pm.getAmbientCount() <= 64, "Density 1 must respect 64 cap, got " + pm.getAmbientCount());

            RenderingConfig.m8AmbientParticlesEnabled = false;
            pm.updateAmbient(0.05, mgr, 8, 64, 8, 0.9f);
            assertTrue(pm.getAmbientCount() == 0, "Disabling M8 at runtime must immediately clear pool");
        } finally {
            RenderingConfig.m8AmbientParticlesEnabled = prevEn;
            RenderingConfig.m8ParticleDensity = prevDen;
            pm.cleanup();
        }

        System.out.println("PASSED");
    }

    private static void testDeterministicSpawningAndBounds() {
        System.out.print("[M8] Deterministic spawning & non-solid air check... ");

        ChunkManager mgr = new ChunkManager(3, 20261223L, null, WorldBounds.DEFAULT);
        mgr.waitForInitialChunks(78, 78, 1);

        Vector3f cam = new Vector3f(78 * 16 + 8.5f, 70.0f, 78 * 16 + 8.5f);
        Vector3f look = new Vector3f(0.6f, 0.0f, -0.8f).normalize();

        ParticleManager pmA = new ParticleManager();
        ParticleManager pmB = new ParticleManager();
        boolean prevEn = RenderingConfig.m8AmbientParticlesEnabled;
        int prevDen = RenderingConfig.m8ParticleDensity;
        try {
            RenderingConfig.m8AmbientParticlesEnabled = true;
            RenderingConfig.m8ParticleDensity = 2;

            pmA.populateDeterministic(20261223L, mgr, cam, look, 0.94f, 0.0f);
            pmB.populateDeterministic(20261223L, mgr, cam, look, 0.94f, 0.0f);

            int count = pmA.getAmbientCount();
            assertTrue(count > 0 && count <= 144, "Expected bounded non-empty spawn count, got " + count);
            assertTrue(count == pmB.getAmbientCount(), "Deterministic count mismatch");

            for (int i = 0; i < count; i++) {
                assertEq(pmA.getAmbientKindAt(i), pmB.getAmbientKindAt(i), "Deterministic kind mismatch at " + i);
                assertNear(pmA.getAmbientX(i), pmB.getAmbientX(i), 1e-6f, "Deterministic X mismatch");
                assertNear(pmA.getAmbientY(i), pmB.getAmbientY(i), 1e-6f, "Deterministic Y mismatch");
                assertNear(pmA.getAmbientZ(i), pmB.getAmbientZ(i), 1e-6f, "Deterministic Z mismatch");

                int bx = (int) Math.floor(pmA.getAmbientX(i));
                int by = (int) Math.floor(pmA.getAmbientY(i));
                int bz = (int) Math.floor(pmA.getAmbientZ(i));
                assertTrue(!mgr.getBlockStateAt(bx, by, bz).isSolid(),
                        "Ambient particle spawned inside solid block at (" + bx + "," + by + "," + bz + ")");
                assertTrue(!mgr.getBlockStateAt(bx, by, bz).isWater(),
                        "Ambient particle spawned underwater at (" + bx + "," + by + "," + bz + ")");
            }
        } finally {
            RenderingConfig.m8AmbientParticlesEnabled = prevEn;
            RenderingConfig.m8ParticleDensity = prevDen;
            pmA.cleanup();
            pmB.cleanup();
            mgr.shutdown();
        }

        System.out.println("PASSED");
    }

    private static void testLifetimeAgingAndChunkUnloadCulling() {
        System.out.print("[M8] Lifetime expiry & chunk-unload culling... ");

        ChunkManager mgr = new ChunkManager(2, 42L, null, WorldBounds.UNBOUNDED);
        Chunk c = new Chunk(0, 0);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                c.setBlockState(x, 60, z, Blocks.GRASS.getDefaultState());
            }
        }
        mgr.setChunk(new ChunkPos(0, 0), c);

        ParticleManager pm = new ParticleManager();
        boolean prevEn = RenderingConfig.m8AmbientParticlesEnabled;
        int prevDen = RenderingConfig.m8ParticleDensity;
        try {
            RenderingConfig.m8AmbientParticlesEnabled = true;
            RenderingConfig.m8ParticleDensity = 2;
            pm.populateDeterministic(99L, mgr, new Vector3f(8, 65, 8), new Vector3f(0, 0, -1), 0.9f, 0.0f);
            assertTrue(pm.getAmbientCount() > 0, "Pool should be populated before unload");

            // Unload owning chunk -> next updateAmbient must cull every orphaned particle immediately
            mgr.setChunk(new ChunkPos(0, 0), null);
            pm.updateAmbient(0.05, mgr, 8, 65, 8, 0.9f);
            assertTrue(pm.getAmbientCount() == 0, "Chunk unload must leave 0 orphaned ambient particles, got " + pm.getAmbientCount());

            // Re-load chunk, populate, advance far past max lifetime -> particles expire safely
            mgr.setChunk(new ChunkPos(0, 0), c);
            pm.populateDeterministic(99L, mgr, new Vector3f(8, 65, 8), new Vector3f(0, 0, -1), 0.9f, 0.0f);
            int startCount = pm.getAmbientCount();
            assertTrue(startCount > 0, "Pool should repopulate");
            // Disable density temporarily? No: check aging with world=null clears, or step large dt
            pm.updateAmbient(20.0, mgr, 8, 65, 8, 0.9f);
            // Old generation expired (maxAge <= 12s); only at most spawn-cap-clamped fresh batch remains
            assertTrue(pm.getAmbientCount() <= 4, "Expired particles must be purged on dt=20s, got " + pm.getAmbientCount());
        } finally {
            RenderingConfig.m8AmbientParticlesEnabled = prevEn;
            RenderingConfig.m8ParticleDensity = prevDen;
            pm.cleanup();
        }

        System.out.println("PASSED");
    }

    private static void testSplashCapAndHeadlessCleanup() {
        System.out.print("[M8] Splash particle cap & headless clear/cleanup safety... ");

        ParticleManager pm = new ParticleManager();
        for (int i = 0; i < 60; i++) {
            pm.spawnWaterSplashParticles(0, 62, 0, Blocks.WATER.getDefaultState());
        }
        assertTrue(pm.getSplashCount() == ParticleManager.MAX_SPLASH_PARTICLES,
                "Splash pool must stay bounded at " + ParticleManager.MAX_SPLASH_PARTICLES + ", got " + pm.getSplashCount());

        pm.clear();
        assertTrue(pm.getSplashCount() == 0 && pm.getAmbientCount() == 0, "clear() must empty both pools");
        pm.cleanup();
        assertTrue(pm.getSplashCount() == 0 && pm.getAmbientCount() == 0, "cleanup() must succeed cleanly headlessly");

        System.out.println("PASSED");
    }

    private static void assertEq(Object actual, Object expected, String msg) {
        if (actual != expected && (actual == null || !actual.equals(expected))) {
            throw new AssertionError(msg + " (expected=" + expected + ", actual=" + actual + ")");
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

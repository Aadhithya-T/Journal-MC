package com.mcjournal.test;

/**
 * MasterTestSuite orchestrates execution of all automated test suites across
 * all engine systems (P1 through P11) with timing and unified status reporting.
 */
public class MasterTestSuite {

    @FunctionalInterface
    interface TestRunner {
        void run() throws Exception;
    }

    private static int passedSuites = 0;
    private static int totalSuites = 0;

    public static void main(String[] args) {
        boolean headless = false;
        if (args != null) {
            for (String arg : args) {
                if ("--headless".equalsIgnoreCase(arg)) {
                    headless = true;
                    break;
                }
            }
        }

        System.out.println("===============================================================================");
        System.out.println("            MINECRAFT JOURNAL - ENGINE MASTER AUTOMATED TEST SUITE             ");
        if (headless) {
            System.out.println("                (MODE: HEADLESS - skipping GLFW/OpenGL suites)                 ");
        }
        System.out.println("===============================================================================\n");

        long suiteStartTime = System.currentTimeMillis();

        // Phase 1: Finite World Configuration & Bounds
        runSuite("Phase 1: Finite World Configuration & Bounds", () -> FiniteWorldBoundsTest.main(new String[0]));

        // Phase 2: Finite Chunk System, Streaming & Partial Edge Chunks
        runSuite("Phase 2: Finite Chunk System, Streaming & Partial Edge Chunks", () -> FiniteChunkSystemTest.main(new String[0]));

        // Chunk Concurrency Regression: Lifecycle Cancellation & Revision-Aware Meshing (Findings A & B)
        runSuite("Chunk Concurrency Regression: Lifecycle & Mesh Revision (A & B)", () -> ChunkConcurrencyRegressionTest.main(new String[0]));

        // PR 1: Synchronized Chunk Snapshots & Persistence Dirty-Flag Race
        runSuite("PR 1: Chunk Snapshot & Persistence Dirty-Flag Race", () -> ChunkSnapshotAndPersistenceRaceTest.main(new String[0]));

        // PR 4: Lifecycle & Interrupted-Persistence Stress / Overlap Integration Tests
        runSuite("PR 4: Chunk Lifecycle & Persistence Stress / Overlap", () -> ChunkLifecycleAndPersistenceStressTest.main(new String[0]));

        // Phase 3: Physical World Containment, Raycasting & Boundary Systems
        runSuite("Phase 3: Physical World Containment, Raycasting & Boundary Systems", () -> FiniteBoundaryPhysicsTest.main(new String[0]));

        // Phase 4: World Metadata V4, Persistence & Legacy Save Compatibility
        runSuite("Phase 4: World Metadata V4, Persistence & Legacy Save Compatibility", () -> FiniteWorldPersistenceTest.main(new String[0]));

        // Region File Robustness: Envelope V2, CRC32, Header Validation & COW Allocation (Finding C)
        runSuite("Region File Robustness & Crash-Safety (C)", () -> RegionFileRobustnessTest.main(new String[0]));

        // PR 5: Region Metadata Journal Crash Recovery
        runSuite("PR 5: Region Metadata Journal Crash Recovery", () -> RegionJournalRecoveryTest.main(new String[0]));

        // World Identity & Persistence Integrity (UUID isolation, rejection rollback, shutdown drain, failure propagation, sync lifecycle)
        runSuite("World Identity & Persistence Integrity", () -> WorldIdentityAndPersistenceIntegrityTest.main(new String[0]));

        // Phase 5: Terrain & Biome Architecture
        runSuite("Phase 5: Terrain & Biome Architecture", () -> FiniteTerrainGenerationTest.main(new String[0]));

        // Phase 1 (Open-Source Integration): FastNoise Lite & NoiseGenerator Abstraction
        runSuite("Integration Phase 1: FastNoise Lite & Noise Abstraction", () -> FastNoiseLiteIntegrationTest.main(new String[0]));

        // E2: Large-Scale Terrain & Mountain Generation (Generation Version 3)
        runSuite("E2: Large-Scale Terrain & Mountain Generation (V3)", () -> LargeScaleTerrainV3Test.main(new String[0]));

        // E3: Biome Diversity & Natural Elevation Ecology
        runSuite("E3: Biome Diversity & Natural Elevation Ecology", () -> BiomeEcologyV3Test.main(new String[0]));

        // E4 Phase 1: Pure Ecological Flora Model & Generation Version Gate
        runSuite("E4 Phase 1: FloraEcologyModel & V4 Version Gate", () -> FloraEcologyModelTest.main(new String[0]));

        // E4 Phase 2: Ecological Flora & Altitude-Aware Vegetation Integration (V4)
        runSuite("E4 Phase 2: Ecological Flora V4 Integration", () -> EcologicalFloraV4Test.main(new String[0]));

        // V5 Phase 1: Hybrid Generation Version Gate & CAL_FINAL_UPL Config Foundation
        runSuite("V5 Phase 1: Hybrid V5 Config & Version Gate", () -> HybridTerrainV5ConfigTest.main(new String[0]));

        // V5 Phase 2: Hybrid Terrain & Biome Integration
        runSuite("V5 Phase 2: Hybrid V5 Integration", () -> HybridTerrainV5IntegrationTest.main(new String[0]));

        // E5.4 Stage 2: V2-V5 Golden Compatibility, Modifier Lifecycle & V6 Config Validation
        runSuite("E5.4 Stage 2: V2-V5 Golden Compatibility Baseline", () -> V2ToV5CompatibilityGoldenTest.main(new String[0]));
        runSuite("E5.4 Stage 2: TerrainModifierPipeline Freeze & Lifecycle", () -> TerrainModifierPipelineLifecycleTest.main(new String[0]));
        runSuite("E5.4 Stage 2: GeographyBiomeV6Config Validation", () -> GeographyBiomeV6ConfigTest.main(new String[0]));

        // E5.4 Stage 3: Deterministic WorldGeographyField & Minimax Priority-Flood
        runSuite("E5.4 Stage 3: WorldGeographyField & Priority-Flood", () -> WorldGeographyFieldTest.main(new String[0]));

        // E5.4 Stage 4: Authoritative V6 Biome Resolver & Zero-Mismatch Consistency
        runSuite("E5.4 Stage 4: Authoritative V6 Biome Resolver", () -> Stage4BiomeResolverTest.main(new String[0]));

        // E5.4 Stage 6: V6 Surface Material Purity & Transitions
        runSuite("E5.4 Stage 6: V6 Surface Material Purity", () -> Stage6SurfaceMaterialsTest.main(new String[0]));

        // E5.4 Stage 7: Comprehensive Geography & Biome V6 Acceptance Suite
        runSuite("E5.4 Stage 7: Geography & Biome V6 Acceptance", () -> GeographyBiomeV6Test.main(new String[0]));

        // E5.5 Stage 1-7: Hydrology V7 Compatibility, Routing, Lakes, Rivers, Consumers & Acceptance
        runSuite("E5.5 Stage 1: V6 Golden & V7 Gate", () -> V6CompatibilityGoldenTest.main(new String[0]));
        runSuite("E5.5 Stage 2: Hydrology Routing Core", () -> HydrologyRoutingStage2Test.main(new String[0]));
        runSuite("E5.5 Stage 3: Lakes, Outlets & Buckets", () -> HydrologyLakesStage3Test.main(new String[0]));
        runSuite("E5.5 Stage 3b: Perf Cleanup & Spillway 16v32", () -> HydrologyStage3bVerificationTest.main(new String[0]));
        runSuite("E5.5 Stage 4: Rivers, Spillways & Validator", () -> HydrologyStage4Test.main(new String[0]));
        runSuite("E5.5 Stage 5: V7 Consumer Integration", () -> HydrologyStage5ConsumerTest.main(new String[0]));
        runSuite("E5.5 Stage 6b: Primitives, Geometry & V7 Foam", () -> HydrologyStage6bTest.main(new String[0]));
        runSuite("E5.5 Stage 6: 6-Seed Validation & 7-Metric Benchmark", () -> HydrologyStage6BenchmarkAndValidation.main(new String[0]));

        // E5.1: Shared Environment & Regional Weather Model
        runSuite("E5.1: Shared Environment & Regional Weather Model", () -> E5WeatherModelTest.main(new String[0]));

        // E5.2a: Atmosphere State & Deterministic Cloud Offset CPU Gate
        runSuite("E5.2a: Atmosphere State CPU Gate", () -> E5AtmosphereStateTest.main(new String[0]));

        // E5.3a: Precipitation System Pure CPU Gate
        runSuite("E5.3a: Precipitation System CPU Gate", () -> E5PrecipitationTest.main(new String[0]));

        // Biome Fauna Ecology, Models, Pose Evaluator, Simulation & Persistence (Headless)
        runSuite("Biome Fauna: Ecology, Models & Simulation (Headless)", () -> FaunaEcologyTest.main(new String[0]));

        // Phase 6: Structure Generation & POI Framework
        runSuite("Phase 6: Structure Generation & POI Framework", () -> FiniteStructureGenerationTest.main(new String[0]));

        // Phase 7: Finite World Final Integration & Stability
        runSuite("Phase 7: Finite World Final Integration & Stability", () -> FiniteWorldIntegrationAndStabilityTest.main(new String[0]));

        if (!headless) {
            // GUI Overhaul Phase 0: GuiRenderer Verification & Stability
            runSuite("GUI Overhaul Phase 0: GuiRenderer Verification & Stability", () -> GuiRendererVerificationTest.main(new String[0]));

            // GUI Overhaul Phase 1: Virtual Resolution & Foundation
            runSuite("GUI Overhaul Phase 1: Virtual Resolution & Foundation", () -> GuiPhase1VerificationTest.main(new String[0]));

            // GUI Overhaul Phase 2: Widget Toolkit & Screen Management
            runSuite("GUI Overhaul Phase 2: Widget Toolkit & Screen Management", () -> GuiPhase2VerificationTest.main(new String[0]));
        }

        // GUI Overhaul Phase 3: Screen Redesign & Branding
        runSuite("GUI Overhaul Phase 3: Screen Redesign & Branding", () -> GuiPhase3VerificationTest.main(new String[0]));

        if (!headless) {
            // GUI Overhaul Phase 4: Gameplay HUD
            runSuite("GUI Overhaul Phase 4: Gameplay HUD", () -> GuiPhase4VerificationTest.main(new String[0]));
        }

        // GUI Typography and Layout Overhaul: Phase 4 Overlap Diagnostics
        runSuite("GUI Overhaul: Phase 4 Layout and Overlap Diagnostics", () -> GuiPhase4OverlapDiagnosticTest.main(new String[0]));

        if (!headless) {
            // GUI Deep Review: Texture Binding, HiDPI/Scaling, Resize State, Focus, Unicode & Atomic Editing
            runSuite("GUI Deep Review: Reliability, Focus, HiDPI & Unicode Regression Suite", () -> GuiDeepReviewRegressionTest.main(new String[0]));

            // E5 Resource Infrastructure: Shader cleanup, 3x idempotent disposal, modal stack & 5-cycle leak check
            runSuite("E5: Resource Infrastructure & Lifecycle Suite", () -> ResourceInfrastructureTest.main(new String[0]));

            // Biome Fauna OpenGL 3.3 Integration: All 20 species, shadows, GL state restore, culling & 3x cleanup
            runSuite("Biome Fauna: OpenGL 3.3 Renderer Integration", () -> FaunaGlIntegrationTest.main(new String[0]));
        }

        // Non-Mining & Exploration: Block Protection, Pickup & Item Invariants
        runSuite("Non-Mining & Exploration: Block Protection, Pickup & Item Invariants", () -> NonMiningExplorationTest.main(new String[0]));

        // Journal Engine Readiness: World Metadata, Clock, Events, Storage, Landmarks & Context
        runSuite("Journal Engine Readiness: Metadata, Clock, Events, Storage & Context", () -> JournalEngineReadinessTest.main(new String[0]));

        // World Generation: Gravel, Andesite, Diorite & Stone
        runSuite("World Generation: Gravel, Andesite, Diorite & Stone", () -> NewBlocksWorldGenTest.main(new String[0]));

        // Tree Types & Foliage: Spruce, Dark Oak, Birch & Oak
        runSuite("Tree Types & Foliage: Spruce, Dark Oak, Birch & Oak", () -> TreeFoliageAndNewTreesTest.main(new String[0]));

        // Phase 2.5 M6: Directional Shadow Mapping Math & Day/Night Stability
        runSuite("Phase 2.5 M6: Directional Shadow Mapping Math & Stability", () -> ShadowMappingTest.main(new String[0]));

        // Phase 2.5 M7: Biome Visual Tinting & Sky-Visibility Lighting
        runSuite("Phase 2.5 M7: Biome Visual Tinting & Sky-Visibility Lighting", () -> BiomeAndSkyVisibilityTest.main(new String[0]));

        // Phase 2.5 M8: Environmental Particles & Ambient Effects
        runSuite("Phase 2.5 M8: Environmental Particles & Ambient Effects", () -> AmbientParticlesTest.main(new String[0]));

        // Texture Redesign: Authentic Stone & Cobblestone
        runSuite("Texture Redesign: Authentic Stone & Cobblestone", () -> StoneAndCobblestoneRedesignTest.main(new String[0]));

        // V2 Block Identity: Cohesive Atlas, Birch Cap & Explicit Face/Override Mappings
        runSuite("V2 Block Identity: Texture Atlas & Mapping Validation", () -> BlockTextureIdentityTest.main(new String[0]));

        // Phase 2 (Open-Source Integration): Material Maker Albedo Override Loader
        runSuite("Integration Phase 2: Material Atlas Loader (STBImage)", () -> MaterialAtlasLoaderTest.main(new String[0]));

        // P12 & P13 Performance Instrumentation & Constants
        runSuite("P12 & P13: Engine Instrumentation & Constants", () -> EngineInstrumentationTest.main(new String[0]));

        // P11 New Dedicated Test Suites
        runSuite("P11: Block System (BlockState, Registry, Properties, Transitions)", () -> BlockSystemTest.main(new String[0]));

        runSuite("P11: World Coordinates & Chunk Boundaries", () -> WorldCoordinatesTest.main(new String[0]));

        runSuite("P11: Terrain Determinism & Divergence", () -> TerrainGenerationTest.main(new String[0]));

        runSuite("P11: Raycast DDA Edge Cases", () -> RaycastEdgeCasesTest.main(new String[0]));

        runSuite("P11: Physics, Collision, Gravity & Fall Damage", () -> PhysicsSimulationTest.main(new String[0]));

        runSuite("P11: Persistence Save -> Load Bit-for-Bit Fidelity", () -> PersistenceRoundTripTest.main(new String[0]));

        // Engine Integration Suites
        runSuite("P10: MCJournalApp Modular Subsystems", () -> MCJournalAppSubsystemsTest.main(new String[0]));

        runSuite("P9: Persistence Migration & Async Saving", () -> PersistenceMigrationAndAsyncTest.main(new String[0]));

        runSuite("P8: Comprehensive Raycast DDA", () -> RaycastDDATest.main(new String[0]));

        runSuite("P6 & P7: Physics & Fluid Simulation", () -> PhysicsAndFluidTest.main(new String[0]));

        runSuite("P4 & P5: Mutation & GPU Upload Pipeline", () -> MutationAndGpuPipelineTest.main(new String[0]));

        runSuite("P3: Greedy Chunk Meshing & Neighborhoods", () -> ChunkMeshingTest.main(new String[0]));

        runSuite("P2: BlockState Registry & Round-Trip", () -> BlockStateRoundTripTest.main(new String[0]));

        runSuite("P2: ChunkSerializer Binary Round-Trip", () -> ChunkSerializerRoundTripTest.main(new String[0]));

        runSuite("P1: Chunk Streaming & Lifecycle", () -> ChunkStreamingTest.main(new String[0]));

        long totalTime = System.currentTimeMillis() - suiteStartTime;

        System.out.println("===============================================================================");
        System.out.println(String.format("TEST RESULTS: %d/%d SUITES PASSED (Total Time: %d ms)", passedSuites, totalSuites, totalTime));
        System.out.println("===============================================================================");

        if (passedSuites == totalSuites) {
            System.out.println("? ALL AUTOMATED TESTS COMPLETED WITH ZERO ERRORS!");
        } else {
            System.err.println("❌ SOME TESTS FAILED!");
            System.exit(1);
        }
    }

    private static void runSuite(String suiteName, TestRunner runner) {
        totalSuites++;
        long start = System.currentTimeMillis();
        try {
            runner.run();
            long elapsed = System.currentTimeMillis() - start;
            System.out.println("✔ [" + suiteName + "] PASSED in " + elapsed + " ms\n");
            passedSuites++;
        } catch (Throwable t) {
            long elapsed = System.currentTimeMillis() - start;
            System.err.println("❌ [" + suiteName + "] FAILED in " + elapsed + " ms");
            t.printStackTrace();
            System.err.println();
        }
    }
}

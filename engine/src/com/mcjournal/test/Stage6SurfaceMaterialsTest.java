package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.terrain.WorldGeographyField;

import java.util.HashMap;
import java.util.Map;

/**
 * E5.4 Stage 6 Test Suite: Measures real generated V6 chunk surface-material purity
 * across all 6 canonical seeds (ocean vs inland bed, zero inland sand bleed in plains/forest,
 * Driftcoast gravel & back-dune transition, Desert arid variety, Stormwood floor mosaic).
 */
public class Stage6SurfaceMaterialsTest {

    private static final long[] SEEDS = {
        20261223L, 8847291034L, 12345L, 987654321L, 424242L, 777888999L
    };

    private static final int ID_SAND = Blocks.SAND.getDefaultState().getStateId();
    private static final int ID_GRAVEL = Blocks.GRAVEL.getDefaultState().getStateId();
    private static final int ID_MOSS = Blocks.MOSS_BLOCK.getDefaultState().getStateId();
    private static final int ID_DIRT = Blocks.DIRT.getDefaultState().getStateId();
    private static final int ID_COARSE = Blocks.COARSE_DIRT.getDefaultState().getStateId();

    public static void main(String[] args) {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.4 STAGE 6: V6 SURFACE MATERIAL PURITY       ");
        System.out.println("=========================================================");

        int coastTot = 0, coastGravel = 0;
        int plainsInland = 0, plainsInlandSand = 0;
        int forestInland = 0, forestInlandSand = 0;
        int stormTot = 0, stormMoss = 0;
        int desertTot = 0, desertNonSand = 0;
        int inlandSubTot = 0, inlandSubSand = 0;
        Map<Integer, Integer> stormBlocks = new HashMap<>();
        Map<Integer, Integer> desertBlocks = new HashMap<>();

        // Sample representative interior chunks across all 6 seeds (stride chunks for broad biome coverage)
        int[][] chunkGrid = {
            {20, 20}, {40, 60}, {60, 40}, {78, 78}, {90, 50}, {50, 100},
            {110, 80}, {70, 120}, {120, 120}, {35, 110}, {105, 35}, {80, 85},
            {65, 70}, {95, 95}, {45, 45}, {125, 65}, {55, 85}, {85, 55}
        };

        for (long seed : SEEDS) {
            WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
            TerrainGenerator gen = new TerrainGenerator(seed, b6);
            WorldGeographyField gf = gen.getGeographyField();

            for (int[] cc : chunkGrid) {
                int cx = cc[0], cz = cc[1];
                Chunk chunk = gen.generateChunk(cx, cz);
                for (int lz = 0; lz < Chunk.SIZE; lz += 2) {
                    for (int lx = 0; lx < Chunk.SIZE; lx += 2) {
                        int wx = cx * Chunk.SIZE + lx;
                        int wz = cz * Chunk.SIZE + lz;
                        int sy = gen.computeHeight(wx, wz);
                        int id = chunk.getStateId(lx, sy, lz);
                        String biomeId = gen.resolveBiomeAt(wx, wz).getId();
                        WorldGeographyField.GeographySample gs = gf.sample(wx, wz);

                        if (sy <= TerrainGenerator.SEA_LEVEL && !gs.hasFlag(WorldGeographyField.QUALIFYING_OCEAN_MASK)) {
                            inlandSubTot++;
                            if (id == ID_SAND) inlandSubSand++;
                        }
                        if ("driftcoast".equals(biomeId) && sy > TerrainGenerator.SEA_LEVEL) {
                            coastTot++;
                            if (id == ID_GRAVEL) coastGravel++;
                        }
                        if ("plains".equals(biomeId) && sy > TerrainGenerator.SEA_LEVEL && gs.distQualifyingOcean() > 14.0f) {
                            plainsInland++;
                            if (id == ID_SAND) plainsInlandSand++;
                        }
                        if ("forest".equals(biomeId) && sy > TerrainGenerator.SEA_LEVEL && gs.distQualifyingOcean() > 14.0f) {
                            forestInland++;
                            if (id == ID_SAND) forestInlandSand++;
                        }
                        if ("stormwood".equals(biomeId) && sy > TerrainGenerator.SEA_LEVEL && sy < 116) {
                            stormTot++;
                            if (id == ID_MOSS) stormMoss++;
                            stormBlocks.merge(id, 1, Integer::sum);
                        }
                        if ("desert".equals(biomeId) && sy > TerrainGenerator.SEA_LEVEL) {
                            desertTot++;
                            if (id != ID_SAND) desertNonSand++;
                            desertBlocks.merge(id, 1, Integer::sum);
                        }
                    }
                }
            }
        }

        double coastGravelPct = pct(coastGravel, coastTot);
        double plainsSandPct = pct(plainsInlandSand, plainsInland);
        double forestSandPct = pct(forestInlandSand, forestInland);
        double stormMossPct = pct(stormMoss, stormTot);
        double desertVarPct = pct(desertNonSand, desertTot);
        double inlandSubSandPct = pct(inlandSubSand, inlandSubTot);

        System.out.printf("  driftcoast gravel   : %5.2f%% (%d/%d) [target <= 25%%]%n", coastGravelPct, coastGravel, coastTot);
        System.out.printf("  plains inland sand  : %5.2f%% (%d/%d) [target <= 10%%]%n", plainsSandPct, plainsInlandSand, plainsInland);
        System.out.printf("  forest inland sand  : %5.2f%% (%d/%d) [target <= 10%%]%n", forestSandPct, forestInlandSand, forestInland);
        System.out.printf("  stormwood moss      : %5.2f%% (%d/%d) [target <= 60%%] (distinct=%d)%n", stormMossPct, stormMoss, stormTot, stormBlocks.size());
        System.out.printf("  desert non-sand var : %5.2f%% (%d/%d) [target >= 15%%] (distinct=%d)%n", desertVarPct, desertNonSand, desertTot, desertBlocks.size());
        System.out.printf("  inland bed sand     : %5.2f%% (%d/%d) [target == 0%%]%n", inlandSubSandPct, inlandSubSand, inlandSubTot);

        assert coastTot > 0 && coastGravelPct <= 25.0 : "driftcoast gravel exceeded 25%: " + coastGravelPct;
        assert plainsInland > 0 && plainsSandPct <= 10.0 : "plains inland sand exceeded 10%: " + plainsSandPct;
        assert forestInland > 0 && forestSandPct <= 10.0 : "forest inland sand exceeded 10%: " + forestSandPct;
        assert stormTot > 0 && stormMossPct <= 60.0 : "stormwood moss exceeded 60%: " + stormMossPct;
        assert desertTot > 0 && desertVarPct >= 15.0 : "desert non-sand variety below 15%: " + desertVarPct;
        assert inlandSubSand == 0 : "inland submerged bed must not use dry desert sand: " + inlandSubSand;
        assert stormBlocks.size() >= 3 : "stormwood floor should show >= 3 distinct block types";
        assert desertBlocks.size() >= 3 : "desert surface should show >= 3 distinct block types";
        assert (ID_DIRT != ID_COARSE);

        System.out.println(">>> ALL STAGE 6 SURFACE MATERIAL PURITY TESTS PASSED! <<<\n");
    }

    private static double pct(int a, int b) {
        return b > 0 ? 100.0 * a / b : 0.0;
    }
}

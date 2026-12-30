package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkMeshBuilder;
import com.mcjournal.ChunkNeighborhood;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.terrain.WorldHydrologyField;
import com.mcjournal.world.terrain.WorldHydrologyField.WaterBodyKind;

import java.lang.reflect.Method;

/**
 * E5.5 Stage 6b verification suite covering:
 *  - Task A: collision-heavy, negative/positive, and zero-sentinel primitive SplitMix64 collections.
 *  - Task B: elimination of 1-block hourglass pinches on wide diagonal river trunks.
 *  - Task C: V7-gated narrow-spillway foam attenuation leaving V1-V6 and 2+ block shorelines untouched.
 */
public class HydrologyStage6bTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================================");
        System.out.println("  RUNNING E5.5 STAGE 6B: PRIMITIVES, GEOMETRY & V7 FOAM TESTS    ");
        System.out.println("=================================================================");

        testPrimitiveCollections();
        testNarrowSpillwayFoamV7Only();
        testWideRiverPinchElimination();

        System.out.println(">>> ALL STAGE 6B TESTS PASSED! <<<\n");
    }

    private static void testPrimitiveCollections() throws Exception {
        System.out.print("[E5.5-S6b-01] Primitive SplitMix64 LongSet/LongIntMap/LongObjMap (20k diagonal collisions)... ");
        Class<?> cls = Class.forName("com.mcjournal.world.terrain.HydrologyPass4Builder");
        Method m = cls.getDeclaredMethod("verifyPrimitiveCollections");
        m.setAccessible(true);
        m.invoke(null);
        System.out.println("PASSED");
    }

    private static void testNarrowSpillwayFoamV7Only() {
        System.out.print("[E5.5-S6b-02] V7-gated narrow-spillway foam attenuation (V6 untouched)... ");
        int stone = Blocks.STONE.getDefaultState().getStateId();
        int water = Blocks.WATER.getDefaultState().getStateId();

        Chunk c = new Chunk(0, 0);
        // Build a 1-block-wide pinched spillway at (x=4, z=3..8, y=70) surrounded by solid stone banks
        for (int z = 2; z <= 9; z++) {
            for (int x = 2; x <= 6; x++) {
                c.setStateId(x, 69, z, stone);
                if (z >= 3 && z <= 8 && x == 4) {
                    c.setStateId(x, 70, z, water);
                } else {
                    c.setStateId(x, 70, z, stone);
                }
            }
        }
        // Build a 4-block-wide river pool at (x=8..11, z=3..8, y=70)
        for (int z = 2; z <= 9; z++) {
            for (int x = 7; x <= 12; x++) {
                c.setStateId(x, 69, z, stone);
                if (z >= 3 && z <= 8 && x >= 8 && x <= 11) {
                    c.setStateId(x, 70, z, water);
                } else {
                    c.setStateId(x, 70, z, stone);
                }
            }
        }

        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 6));
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 7));

        ChunkNeighborhood n6 = new ChunkNeighborhood(c, null, b6);
        ChunkNeighborhood n7 = new ChunkNeighborhood(c, null, b7);
        assert !n6.isHydrologyV7() && n7.isHydrologyV7();
        assert n7.isNarrowChannelBlock(4, 70, 5) : "1-block spillway voxel must register as narrow!";
        assert !n7.isNarrowChannelBlock(8, 70, 5) : "4-block river edge must NOT register as narrow!";
        assert !n7.isNarrowChannelBlock(9, 70, 5) : "4-block river interior must NOT register as narrow!";

        ChunkMeshBuilder.MeshData m6 = ChunkMeshBuilder.buildMesh(n6);
        ChunkMeshBuilder.MeshData m7 = ChunkMeshBuilder.buildMesh(n7);
        assert m6.waterVertices.length == m7.waterVertices.length;

        int v6SpillSat = 0, v7SpillSat = 0, v7SpillAtten = 0, v7WideShoreFull = 0;
        for (int i = 0; i < m6.waterVertices.length; i += 13) {
            float vx = m6.waterVertices[i], vy = m6.waterVertices[i + 1], ny = m6.waterVertices[i + 11];
            if (ny < 0.5f || vy < 70.5f) continue;
            float g6 = m6.waterVertices[i + 8];
            float g7 = m7.waterVertices[i + 8];
            if (vx >= 4.0f && vx <= 5.0f) {
                if (g6 >= 0.99f) v6SpillSat++;
                if (g7 >= 0.99f) v7SpillSat++;
                if (g7 > 0.55f && g7 < 0.70f) v7SpillAtten++;
            } else if (vx >= 8.0f && vx <= 12.0f) {
                assert Math.abs(g6 - g7) < 1e-6f : "V7 must NOT alter 4-block river shoreline foam!";
                if (g7 >= 0.99f) v7WideShoreFull++;
            }
        }
        assert v6SpillSat > 0 : "V6 spillway must remain saturated (untouched legacy behavior)";
        assert v7SpillSat == 0 && v7SpillAtten > 0 : "V7 spillway must attenuate saturated foam to 0.62f";
        assert v7WideShoreFull > 0 : "V7 4-block river bank must retain full 1.0f shoreline foam";
        System.out.println("PASSED (v6SpillSat=" + v6SpillSat + ", v7SpillAtten=" + v7SpillAtten
            + ", v7WideShoreFull=" + v7WideShoreFull + ")");
    }

    private static void testWideRiverPinchElimination() {
        System.out.print("[E5.5-S6b-03] Wide diagonal river trunk hourglass-pinch check (seed 20261223 seg=50 & 987654321)... ");
        long[] seeds = {20261223L, 987654321L};
        int[][] boxes = {
            {2130, 1140, 2210, 1220}, // Case 2b wide trunk
            {1504, 288, 1584, 368}    // Case 6 diagonal reach
        };
        for (int sIdx = 0; sIdx < seeds.length; sIdx++) {
            long seed = seeds[sIdx];
            TerrainGenerator g7 = new TerrainGenerator(seed, new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 7)));
            WorldHydrologyField hf = g7.getHydrologyField();
            assert hf.getValidationDiagnostics().isEmpty() : "Validator diagnostics on seed " + seed;
            int[] box = boxes[sIdx];
            int pinchCount = 0, riverBlocks = 0;
            for (int z = box[1]; z <= box[3]; z++) {
                for (int x = box[0]; x <= box[2]; x++) {
                    var q = hf.queryRawWater(x, z, 70);
                    if (q.kind() != WaterBodyKind.RIVER) continue;
                    riverBlocks++;
                    boolean wE = hf.queryRawWater(x + 1, z, 70).kind() == WaterBodyKind.RIVER;
                    boolean wW = hf.queryRawWater(x - 1, z, 70).kind() == WaterBodyKind.RIVER;
                    boolean wS = hf.queryRawWater(x, z + 1, 70).kind() == WaterBodyKind.RIVER;
                    boolean wN = hf.queryRawWater(x, z - 1, 70).kind() == WaterBodyKind.RIVER;
                    if ((!wE && !wW) || (!wS && !wN)) pinchCount++;
                }
            }
            System.out.printf(" [seed=%d river=%d pinch=%d]", seed, riverBlocks, pinchCount);
            assert riverBlocks > 0;
            assert pinchCount < riverBlocks / 10 : "Excessive 1-block pinches remained: " + pinchCount + "/" + riverBlocks;
        }
        System.out.println(" PASSED");
    }
}

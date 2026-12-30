package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.BiomeVisualPalette;
import com.mcjournal.client.WorldSaveManager;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.structure.PlacementConstraints;
import com.mcjournal.world.structure.StructureDefinition;
import com.mcjournal.world.structure.StructurePlacement;
import com.mcjournal.world.structure.StructurePlacementManager;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.structure.StructureTemplate;
import com.mcjournal.world.terrain.TerrainModifierPipeline;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * E5.4 Stage 2 Regression Baseline: Verifies defined-coverage parity for V2-V5 against
 * golden fixtures captured directly on unmodified HEAD (a679655) BEFORE adding V6 infrastructure.
 *
 * <p>Always selects generation versions explicitly via
 * {@link WorldConfiguration#createWithGenerationVersion(long, int)} — never via
 * {@code CURRENT_GENERATION_VERSION}. Note: defined-coverage regression baseline only,
 * not mathematical proof of parity at every un-sampled coordinate.</p>
 */
public class V2ToV5CompatibilityGoldenTest {

    // Columns: ver, seed, cx, cz, chunkSha256(short[65536] BE), oobNonAir, height, biomeId, tintSha256(18 floats BE)
    private static final String[] CHUNK_FIXTURES = {
        "2,20261223,78,78,d2518d2a553fa3c4cc3beafbc201cee336ddfc4d73f8f2462e84355b86024d55,0,62,desert,077d90fe9138f6b2c527f657bdbbaf4348f93854305841e0b0bf4bdea0d7835b",
        "2,20261223,156,156,eaf17b9220691647e39f046b28d3ac93a11eb061d72e4a3d895419bcb59b0ed3,0,93,plains,4ce59371ad1d4b6fdb0fb1efa309d5deb43e13825c485d8d8f1a0477b903883b",
        "2,8847291034,78,78,31cf5a8cba0b489c3420f8e1a94eaaa68118b7c6d053846fb6e11df1ae4343e7,0,70,plains,2c6c1f43baec42f4392c3c410e8fb638af0b89adf9f97db492850300ed2eaaa8",
        "2,8847291034,156,156,299f2e89ceb1c5afa2bb3ae27c0afe49dd5cdf7195c4256d2a636969892e01f9,0,91,plains,2ccb42e218c3349298b2e44fdcbd3d84ef8e95f520ec6b4c5162076fbb47202b",
        "2,12345,78,78,d397563150cf63f5527f6d719a836e94e072bcaf4cbd754a4927196601e9e791,0,64,plains,672fe707bd8dca30e348c3d228bec02b94dde1623d2158eb269a281e5ff7a4bd",
        "2,12345,156,156,32690dce312b301b34b82120c6eac4140ca80230689b855a2ba119b2609e72ca,0,94,forest,a6ff85eee78f10642452cd7c079875ab5efcb6d503e112c0944d1945bf495d20",
        "3,20261223,78,78,733c82a38ea6ae167567033606c2ab38c5005a2cbc6d5cca9c8e9ba52f802922,0,59,driftcoast,f39cbc4b09a80b1e356f8ab255ed2c2da106df2c68a609f0a3bb5caa8564f283",
        "3,20261223,156,156,b7697ad200a74c9b8a7971c5d5f57759dd3c20ffe99b4dc6cf6fbe3d992d4c87,0,141,desert,f46ca5359c0c7ddd31c2c4a411c8438b3cc06db06949556a6fd9fea4ab17e509",
        "3,8847291034,78,78,3afa1ad3b5d51a472f208db2c7d50b1df35c49e076b194eb28a15002303a613e,0,117,forest,667206cdb79a181fd317cd5f6d743981047257bb0973ce9c14b52e8f9389af50",
        "3,8847291034,156,156,cb51541dfed3d25c37e5b7be6ebb818f885f0c0f5393728ddd17db8fdf483ee4,0,147,driftcoast,f178a9a624767665752cebae51de4596d9eb2866a6d6c7df57480027a01c7523",
        "3,12345,78,78,0e67c343c42114ca2c3855e245494edf2e9597748e1222ed4a9bfe32f6869939,0,63,driftcoast,ca4d2e3eb16395fab099b0521d6aa028cec0c0530d76124eca7a4605542328e6",
        "3,12345,156,156,f40006c6c82071324bc9df5f9fac37a0f97c7daee17c49c5245f57bd7f2da619,0,119,plains,47a0087fdb13eb878ab1ff9040526c7746c042c8e43ea468ba755ea4e12249e3",
        "4,20261223,78,78,733c82a38ea6ae167567033606c2ab38c5005a2cbc6d5cca9c8e9ba52f802922,0,59,driftcoast,f39cbc4b09a80b1e356f8ab255ed2c2da106df2c68a609f0a3bb5caa8564f283",
        "4,20261223,156,156,b7697ad200a74c9b8a7971c5d5f57759dd3c20ffe99b4dc6cf6fbe3d992d4c87,0,141,desert,f46ca5359c0c7ddd31c2c4a411c8438b3cc06db06949556a6fd9fea4ab17e509",
        "4,8847291034,78,78,fa2f99f18acdbb83f94e5cfa0b907d2b4b23c4ef4217ab9499d785fa1935eb2d,0,117,forest,667206cdb79a181fd317cd5f6d743981047257bb0973ce9c14b52e8f9389af50",
        "4,8847291034,156,156,cb51541dfed3d25c37e5b7be6ebb818f885f0c0f5393728ddd17db8fdf483ee4,0,147,driftcoast,f178a9a624767665752cebae51de4596d9eb2866a6d6c7df57480027a01c7523",
        "4,12345,78,78,0e67c343c42114ca2c3855e245494edf2e9597748e1222ed4a9bfe32f6869939,0,63,driftcoast,ca4d2e3eb16395fab099b0521d6aa028cec0c0530d76124eca7a4605542328e6",
        "4,12345,156,156,f40006c6c82071324bc9df5f9fac37a0f97c7daee17c49c5245f57bd7f2da619,0,119,plains,47a0087fdb13eb878ab1ff9040526c7746c042c8e43ea468ba755ea4e12249e3",
        "5,20261223,78,78,c451dceb162bcd9c061eed2f4df1492f96f46a2ff194276e237e5de69c59a3dc,0,54,ocean,418072329d5fa5c377a78cde753640573c9526fd5638436436f85cd974bb1b37",
        "5,20261223,156,156,ccd7a8234776523079f8dd16b674bc778338d954c5abb35e0051f24a66fb13a3,0,141,lantern_valley,9b68cf9f6fb94c1b22f63d52e270f5640df4335a3f2e7763897623a1c179459a",
        "5,8847291034,78,78,231a56f6985c34292c454e1422dfd191b5e7eb5599356664ed203e886db93338,0,71,static_moor,dacd63fa88c5ab8bb26d552d2c82b33ade78ca83578b89b39b83fcd3deb0de76",
        "5,8847291034,156,156,9fb15d5938d679bc10f2f5f020a02875da4c0c159a77d00df2ebb4a2f8279b11,0,137,ocean,5c1af7f3309db00e864cab959e912383fd335160abe7c6f85623af4ab9a73120",
        "5,12345,78,78,05ad7ebced32813168d98ac51f49ba7eae87fdf5d6711be227b1a20d668a59c3,0,55,ocean,63d7123cc87f6e0fcc7d3a7551d1be5638f21199af327c931b66fe4db93dad39",
        "5,12345,156,156,ea5e82addc3fd0318983ecf167df325a01f5b468a4e32f12f65351dba4539761,0,119,static_moor,575b5f1351ab14841e256c8136f48854950cea22419668d7972652474aa06f7d"
    };

    // Columns: ver, seed, 4 structure probe cells (4,4; 7,9; 10,6; 12,12)
    private static final String[] STRUCT_FIXTURES = {
        "2,20261223,598@72@582@1;970@74@1199@0;1322@74@850@3;null",
        "2,8847291034,604@66@529@1;1002@64@1196@2;null;1559@56@1640@3",
        "2,12345,585@71@552@1;997@52@1191@1;1397@63@854@0;1561@72@1576@0",
        "3,20261223,598@61@582@1;970@64@1199@0;1322@139@850@3;1642@67@1649@0",
        "3,8847291034,604@73@529@1;1002@72@1196@2;1361@62@858@2;1559@64@1640@3",
        "3,12345,585@103@552@1;997@66@1191@1;1397@57@854@0;1561@67@1576@0",
        "4,20261223,598@61@582@1;970@64@1199@0;1322@139@850@3;1642@67@1649@0",
        "4,8847291034,604@73@529@1;1002@72@1196@2;1361@62@858@2;1559@64@1640@3",
        "4,12345,585@103@552@1;997@66@1191@1;1397@57@854@0;1561@67@1576@0",
        "5,20261223,598@66@582@1;970@61@1199@0;1322@67@850@3;1642@66@1649@0",
        "5,8847291034,604@64@529@1;1002@73@1196@2;1361@64@858@2;1559@68@1640@3",
        "5,12345,585@91@552@1;997@59@1191@1;1397@60@854@0;1561@68@1576@0"
    };

    public static void main(String[] args) throws Exception {
        System.out.println("=========================================================");
        System.out.println("  RUNNING V2-V5 GOLDEN COMPATIBILITY BASELINE TESTS      ");
        System.out.println("=========================================================");

        testV6InactiveAndVersionGateRouting();
        testChunkBiomeTintGoldenParity();
        testStructureGoldenParity();
        testSaveMetadataRoundTripV1ToV6();

        System.out.println(">>> ALL V2-V5 GOLDEN COMPATIBILITY TESTS PASSED! <<<\n");
    }

    private static void testV6InactiveAndVersionGateRouting() {
        System.out.print("[E5.4-S2-01] V6 active via CURRENT while V1-V5 stay frozen... ");
        assert WorldConfiguration.GEOGRAPHY_BIOME_GENERATION_VERSION == 6;
        assert WorldConfiguration.HYDROLOGY_GENERATION_VERSION == 7;
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 7
            : "CURRENT_GENERATION_VERSION must be 7 after E5.5 Stage 7 activation";
        assert WorldConfiguration.createCurrent(20261223L).generationVersion() == 7;

        for (int ver : new int[]{1, 2, 3, 4, 5}) {
            WorldBounds b = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, ver));
            TerrainGenerator g = new TerrainGenerator(20261223L, b);
            assert !g.isGeographyV6() : "V" + ver + " must not set geographyV6";
            assert !g.getModifierPipeline().isFrozen() : "V" + ver + " must not freeze modifier pipeline";
        }
        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 6));
        TerrainGenerator g6 = new TerrainGenerator(20261223L, b6);
        assert g6.isGeographyV6() : "Explicit V6 must set geographyV6";
        assert g6.getModifierPipeline().isFrozen() : "Explicit V6 must freeze modifier pipeline";
        System.out.println("PASSED");
    }

    private static void testChunkBiomeTintGoldenParity() throws Exception {
        System.out.print("[E5.4-S2-02] V2-V5 chunk SHA-256, edge air, biome & tint parity... ");
        BiomeVisualPalette.BlendedTints tints = new BiomeVisualPalette.BlendedTints();

        for (String row : CHUNK_FIXTURES) {
            String[] p = row.split(",");
            int ver = Integer.parseInt(p[0]);
            long seed = Long.parseLong(p[1]);
            int cx = Integer.parseInt(p[2]);
            int cz = Integer.parseInt(p[3]);
            String expectedSha = p[4];
            int expectedOob = Integer.parseInt(p[5]);
            int expectedH = Integer.parseInt(p[6]);
            String expectedBiome = p[7];
            String expectedTintSha = p[8];

            WorldBounds bounds = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, ver));
            TerrainGenerator gen = new TerrainGenerator(seed, bounds, null, TerrainModifierPipeline.empty(), new StructureRegistry());
            BiomeSampler bs = gen.getBiomeSampler();
            int wx = cx * 16 + 2, wz = cz * 16 + 2;

            Chunk chunk = gen.generateChunk(cx, cz);
            String actualSha = sha256Voxels(chunk);
            int actualOob = countOutOfBoundsNonAir(chunk, bounds, cx, cz);
            int actualH = gen.computeHeight(wx, wz);
            String actualBiome = bs.getBiome(wx, wz).getId();
            BiomeVisualPalette.sampleBlended(bs, wx, wz, tints);
            String actualTintSha = tintHash(tints);

            assert actualSha.equals(expectedSha)
                : "Chunk SHA mismatch for V" + ver + " seed=" + seed + " (" + cx + "," + cz + "): "
                  + actualSha + " != " + expectedSha;
            assert actualOob == expectedOob
                : "Edge air isolation mismatch for V" + ver + " seed=" + seed + " (" + cx + "," + cz + "): " + actualOob;
            assert actualH == expectedH
                : "Height mismatch for V" + ver + " seed=" + seed + ": " + actualH + " != " + expectedH;
            assert actualBiome.equals(expectedBiome)
                : "Biome mismatch for V" + ver + " seed=" + seed + ": " + actualBiome + " != " + expectedBiome;
            assert actualTintSha.equals(expectedTintSha)
                : "Tint hash mismatch for V" + ver + " seed=" + seed + ": " + actualTintSha + " != " + expectedTintSha;
        }
        System.out.println("PASSED (24/24 fixtures)");
    }

    private static void testStructureGoldenParity() {
        System.out.print("[E5.4-S2-03] V2-V5 deterministic structure placement parity... ");
        StructureDefinition def = createProbeDefinition();
        int[][] cells = {{4, 4}, {7, 9}, {10, 6}, {12, 12}};

        for (String row : STRUCT_FIXTURES) {
            String[] p = row.split(",");
            int ver = Integer.parseInt(p[0]);
            long seed = Long.parseLong(p[1]);
            String expected = p[2];

            WorldBounds bounds = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, ver));
            StructureRegistry reg = new StructureRegistry();
            reg.register(def);
            TerrainGenerator gen = new TerrainGenerator(seed, bounds, null, TerrainModifierPipeline.empty(), reg);
            StructurePlacementManager spm = gen.getStructureManager();

            StringBuilder actual = new StringBuilder();
            for (int i = 0; i < cells.length; i++) {
                StructurePlacement sp = spm.evaluateCell(def, cells[i][0], cells[i][1]);
                if (i > 0) actual.append(';');
                if (sp == null) {
                    actual.append("null");
                } else {
                    actual.append(sp.getOriginX()).append('@').append(sp.getOriginY()).append('@')
                          .append(sp.getOriginZ()).append('@').append(sp.getRotation().ordinal());
                }
            }
            assert actual.toString().equals(expected)
                : "Structure probe mismatch for V" + ver + " seed=" + seed + ": " + actual + " != " + expected;
        }
        System.out.println("PASSED (12/12 fixtures)");
    }

    private static void testSaveMetadataRoundTripV1ToV6() throws Exception {
        System.out.print("[E5.4-S2-04] WorldSaveManager metadata round-trip (V1..V6)... ");
        File tempDir = Files.createTempDirectory("mcj_e54_s2_meta_").toFile();
        try {
            for (int ver = 1; ver <= 6; ver++) {
                File f = new File(tempDir, "world_v" + ver + ".jmc");
                WorldSaveManager.SavedWorld sw = new WorldSaveManager.SavedWorld();
                sw.formatVersion = WorldSaveManager.FORMAT_VERSION;
                sw.worldId = UUID.randomUUID().toString();
                sw.name = "Stage2MetaV" + ver;
                sw.seed = 20261223L;
                sw.generationVersion = ver;
                WorldSaveManager.saveBinaryDirect(sw, f);

                WorldSaveManager.SavedWorld loaded = WorldSaveManager.loadWorld(f);
                assert loaded != null && loaded.generationVersion == ver;
                assert loaded.toWorldConfiguration().generationVersion() == ver;
                assert !loaded.isLegacy();
            }
        } finally {
            deleteRecursive(tempDir);
        }
        System.out.println("PASSED");
    }

    private static StructureDefinition createProbeDefinition() {
        StructureTemplate tpl = new StructureTemplate.Builder(3, 3, 3)
            .fill(0, 0, 0, 2, 2, 2, Blocks.COBBLESTONE.getDefaultState())
            .build();
        PlacementConstraints constraints = PlacementConstraints.builder()
            .elevation(50, 180)
            .maxSlope(4)
            .minBoundaryDistance(16)
            .spawnExclusionRadius(0)
            .allowWater(true)
            .build();
        return new StructureDefinition("golden_probe", "Golden Probe", tpl, constraints, 128, 1.0);
    }

    private static String sha256Voxels(Chunk chunk) throws Exception {
        short[] states = chunk.getBlockStates();
        ByteBuffer buf = ByteBuffer.allocate(states.length * 2);
        for (short s : states) buf.putShort(s);
        return hex(MessageDigest.getInstance("SHA-256").digest(buf.array()));
    }

    private static String tintHash(BiomeVisualPalette.BlendedTints t) throws Exception {
        ByteBuffer buf = ByteBuffer.allocate(18 * 4);
        buf.putFloat(t.grassR).putFloat(t.grassG).putFloat(t.grassB);
        buf.putFloat(t.foliageR).putFloat(t.foliageG).putFloat(t.foliageB);
        buf.putFloat(t.waterR).putFloat(t.waterG).putFloat(t.waterB);
        buf.putFloat(t.fogR).putFloat(t.fogG).putFloat(t.fogB);
        buf.putFloat(t.skyR).putFloat(t.skyG).putFloat(t.skyB);
        buf.putFloat(t.warmR).putFloat(t.warmG).putFloat(t.warmB);
        return hex(MessageDigest.getInstance("SHA-256").digest(buf.array()));
    }

    private static int countOutOfBoundsNonAir(Chunk chunk, WorldBounds bounds, int cx, int cz) {
        int bad = 0;
        int air = Blocks.AIR.getDefaultState().getStateId();
        for (int lz = 0; lz < Chunk.SIZE; lz++) {
            for (int lx = 0; lx < Chunk.SIZE; lx++) {
                if (bounds.isValidHorizontal(cx * Chunk.SIZE + lx, cz * Chunk.SIZE + lz)) continue;
                for (int y = 0; y < Chunk.HEIGHT; y++) {
                    if (chunk.getBlockState(lx, y, lz).getStateId() != air) bad++;
                }
            }
        }
        return bad;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}

package com.mcjournal.test;

import com.mcjournal.Chunk;
import com.mcjournal.ChunkSerializer;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.BiomeVisualPalette;
import com.mcjournal.client.WorldSaveManager;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.structure.PlacementConstraints;
import com.mcjournal.world.structure.StructureDefinition;
import com.mcjournal.world.structure.StructurePlacement;
import com.mcjournal.world.structure.StructurePlacementManager;
import com.mcjournal.world.structure.StructureRegistry;
import com.mcjournal.world.structure.StructureTemplate;
import com.mcjournal.world.terrain.TerrainModifierPipeline;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;

/**
 * E5.5 Stage 1a Regression Baseline: Locks V6 golden hashes captured directly on
 * unmodified HEAD ({@code c3eb772}) BEFORE any V7 source edits.
 *
 * <p>Covers 3 canonical seeds across interior, mid, and partial-edge chunks ({@code 156,156}),
 * {@code WorldGeographyField.computeSha256()}, 251x251 resolved biome grids, V6 softmax tint
 * weights, {@link BiomeVisualPalette} blended tints, deterministic structure placements,
 * {@link ChunkSerializer} V3 round-trip, and {@link WorldSaveManager} V6 metadata persistence.</p>
 */
public class V6CompatibilityGoldenTest {

    private static final int[][] STRUCT_CELLS = {{4, 4}, {7, 9}, {10, 6}, {12, 12}};

    // seed,geoSha,biomeGridSha,structs
    private static final String[] SEED_FIXTURES = {
        "20261223,ebc5ffac124923738e7fd1c7299b4fbbf50cafc0667d2054a27c24004e376280,ceb5bdb06934dac1ded2bc8b699090d5686c729672b4c0746b9cd2a02663fdcb,628@73@625@3;910@58@1171@1;1376@69@843@1;1582@65@1564@2",
        "8847291034,ed99f2b84cdee9500120e48f6129d04b1d6911f57660810a3e9fe34b2edce626,cb35eeacc5ae3d9b76320163e7a66273b8b160ac2264d78329297776ce7bdea7,558@63@601@1;936@66@1241@0;1375@69@775@0;1579@69@1566@3",
        "12345,90dea48e76b504e0a360fe52de011f7a2f2ce9818e2a854ec84dd3775476f9a5,3e85b9668f1c647e71aba1a279a9acb2ee557f74c2a385f66feef24dba67c9bc,609@65@597@2;996@59@1186@2;1340@63@799@1;1584@77@1644@0"
    };

    // seed,cx,cz,chunkSha,oob,height,biomeId,weightsSha,tintSha,serSha
    private static final String[] CHUNK_FIXTURES = {
        "20261223,40,60,5bd55688317f96c394ed899e5be5117ddbcab9e1564eff2177d5790aa963b050,0,67,driftcoast,55885b28a7fbdac2d7ae0d06271ab95cfb37ee1226fcf79505925cb004e44fcf,a3a6f5c052660a9a7c8befacc05ad1486858267bfd3c5f1790ce7bd0c964abc1,9c4a11e34f13c703006ffa2afd70ae3b7faac18390e63e10174d940ca4d913d0",
        "20261223,78,78,c30748a48c7f315d264d2ec73c1a9998121f21653ec146a9a659029a21a30aa0,0,54,ocean,d674645bea8ee665ad10282863f97ab5d2661225dd771eedcb1d5c7d42cfb065,418072329d5fa5c377a78cde753640573c9526fd5638436436f85cd974bb1b37,3fc423a9b21093e1ce35e5d60e64abc8fc1f86e975e74e203db4d63963854494",
        "20261223,156,156,ccd7a8234776523079f8dd16b674bc778338d954c5abb35e0051f24a66fb13a3,0,141,mountains,18907c9e2adea6a58af2deef761b832cc45ab408ba1a525d1d3701f62bb4ae39,9b68cf9f6fb94c1b22f63d52e270f5640df4335a3f2e7763897623a1c179459a,13829c53852c17201368c86501e379a4f560d1c615064ee7a5971aef580cba64",
        "8847291034,40,60,8d894fa0be2e97dc7dd5370d3e9ec8eff1ccbab14cc52570e7e5da5b4dd280d2,0,58,ocean,d674645bea8ee665ad10282863f97ab5d2661225dd771eedcb1d5c7d42cfb065,35069b4b848b57e6fc5af720159916eea433b6210ca34149197739532086c9bf,5f3001ae86aa80e295a04203bfa9443fc2bf097af8759c7866d4be1271379eca",
        "8847291034,78,78,893a058d3bcb9eef75a549e2b0e46660aa8262de63cfc35d930cc82781c54dee,0,71,plains,12ea99eb5515c4f9494c1253d04bca4c5b4a5c8f768f8d7cf50450b035829889,dacd63fa88c5ab8bb26d552d2c82b33ade78ca83578b89b39b83fcd3deb0de76,7f759ccb7e28952d5c4fa5df259e6df1c9dcbae41e95a2ce18214f11b0c21f08",
        "8847291034,156,156,9fb15d5938d679bc10f2f5f020a02875da4c0c159a77d00df2ebb4a2f8279b11,0,137,mountains,18907c9e2adea6a58af2deef761b832cc45ab408ba1a525d1d3701f62bb4ae39,5c1af7f3309db00e864cab959e912383fd335160abe7c6f85623af4ab9a73120,8716bdd997202b18e7e7dd46cf2ebe08b98d88e01eaf6be6db7fc17aed20584c",
        "12345,40,60,aeedc5f36bcf993e32ee5f4c5a6f1df4f02c097d3150ca10a4595e576ffb8392,0,63,plains,b8968f57a1e2939e44ad1cec33c43f46ef0bc98840bccb7a8634af512b31f2d7,52d4f96d3b80cc68e25f483c9525f5d6a25e6dcb1f20a3e5d0ffed975cc2eac8,a566d0bee857a13668d09c667226c4046678e4d5a73b7712cdff4c9826e7267e",
        "12345,78,78,ce9ab132ae2fa0523c87091eec927680622a55fceda49bde140faf60546fb03d,0,55,ocean,d674645bea8ee665ad10282863f97ab5d2661225dd771eedcb1d5c7d42cfb065,63d7123cc87f6e0fcc7d3a7551d1be5638f21199af327c931b66fe4db93dad39,0da91fb1a071f2920e795bd5843738f4734d2a46a0e761106958e36271cb1122",
        "12345,156,156,ea5e82addc3fd0318983ecf167df325a01f5b468a4e32f12f65351dba4539761,0,119,mountains,c67da9697aba968bdc689c48417cf5839b057a3152a558ba6f7f0fdb87af3301,575b5f1351ab14841e256c8136f48854950cea22419668d7972652474aa06f7d,dd7d54f4f2e9fc73398122d638f72f42151ab87a42ce31eb4eb3e0a7d48bc976"
    };

    public static void main(String[] args) throws Exception {
        System.out.println("=========================================================");
        System.out.println("  RUNNING E5.5 STAGE 1: V6 GOLDEN & V7 INACTIVE GATE     ");
        System.out.println("=========================================================");

        testV7GateInactiveAndV1ToV6Isolation();
        testV6GoldenParity();
        testV6SaveMetadataRoundTrip();
        testV7RiverBypassDiffersFromV6OnlyInsideRiverChannels();

        System.out.println(">>> ALL STAGE 1 V6 GOLDEN & V7 GATE TESTS PASSED! <<<\n");
    }

    private static void testV7GateInactiveAndV1ToV6Isolation() {
        System.out.print("[E5.5-S1-01] V7 gate inactive (CURRENT==6) & V1-V6 flags isolated... ");
        assert WorldConfiguration.HYDROLOGY_GENERATION_VERSION == 7;
        assert WorldConfiguration.GEOGRAPHY_BIOME_GENERATION_VERSION == 6;
        assert WorldConfiguration.CURRENT_GENERATION_VERSION == 6
            : "CURRENT_GENERATION_VERSION must stay 6 until Stage 7 approval";
        assert WorldConfiguration.createCurrent(20261223L).generationVersion() == 6;

        for (int ver = 1; ver <= 6; ver++) {
            WorldBounds b = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, ver));
            TerrainGenerator g = new TerrainGenerator(20261223L, b);
            assert !g.isHydrologyV7() : "V" + ver + " must not set hydrologyV7";
            if (g.getRegionalTerrainV3() != null) {
                assert !g.getRegionalTerrainV3().isHydrologyV7()
                    : "V" + ver + " RegionalTerrainV3 must keep hydrologyV7=false";
            }
        }
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 7));
        TerrainGenerator g7 = new TerrainGenerator(20261223L, b7);
        assert g7.isHydrologyV7() : "Explicit V7 must set hydrologyV7=true";
        assert g7.getRegionalTerrainV3().isHydrologyV7() : "Explicit V7 must bypass noise river carving";
        assert g7.isGeographyV6() : "V7 retains read-only E5.4 geography field";
        System.out.println("PASSED");
    }

    private static void testV6GoldenParity() throws Exception {
        System.out.print("[E5.5-S1-02] V6 golden parity (geo, biome grid, chunks, tints, structs, V3 ser)... ");
        StructureDefinition def = createProbeDefinition();
        float[] weights = new float[10];
        BiomeVisualPalette.BlendedTints tints = new BiomeVisualPalette.BlendedTints();

        for (String row : SEED_FIXTURES) {
            String[] p = row.split(",");
            long seed = Long.parseLong(p[0]);
            String expGeo = p[1];
            String expGrid = p[2];
            String expStructs = p[3];

            WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
            StructureRegistry reg = new StructureRegistry();
            reg.register(def);
            TerrainGenerator gen = new TerrainGenerator(seed, b6, null, TerrainModifierPipeline.empty(), reg);

            assert gen.getGeographyField().computeSha256().equals(expGeo)
                : "V6 geography SHA mismatch for seed=" + seed;
            assert hashBiomeGrid(gen).equals(expGrid)
                : "V6 251x251 biome grid SHA mismatch for seed=" + seed;

            StructurePlacementManager spm = gen.getStructureManager();
            StringBuilder structs = new StringBuilder();
            for (int i = 0; i < STRUCT_CELLS.length; i++) {
                StructurePlacement sp = spm.evaluateCell(def, STRUCT_CELLS[i][0], STRUCT_CELLS[i][1]);
                if (i > 0) structs.append(';');
                if (sp == null) structs.append("null");
                else structs.append(sp.getOriginX()).append('@').append(sp.getOriginY()).append('@')
                    .append(sp.getOriginZ()).append('@').append(sp.getRotation().ordinal());
            }
            assert structs.toString().equals(expStructs)
                : "V6 structure probe mismatch for seed=" + seed + ": " + structs + " != " + expStructs;
        }

        for (String row : CHUNK_FIXTURES) {
            String[] p = row.split(",");
            long seed = Long.parseLong(p[0]);
            int cx = Integer.parseInt(p[1]);
            int cz = Integer.parseInt(p[2]);
            String expChunk = p[3];
            int expOob = Integer.parseInt(p[4]);
            int expH = Integer.parseInt(p[5]);
            String expBiome = p[6];
            String expWeights = p[7];
            String expTint = p[8];
            String expSer = p[9];

            WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(seed, 6));
            TerrainGenerator gen = new TerrainGenerator(seed, b6);
            int wx = cx * 16 + 2, wz = cz * 16 + 2;

            Chunk chunk = gen.generateChunk(cx, cz);
            assert sha256Voxels(chunk).equals(expChunk)
                : "V6 chunk SHA mismatch seed=" + seed + " (" + cx + "," + cz + ")";
            assert countOobNonAir(chunk, b6, cx, cz) == expOob
                : "V6 edge air mismatch seed=" + seed + " (" + cx + "," + cz + ")";
            assert gen.computeHeight(wx, wz) == expH
                : "V6 height mismatch seed=" + seed + " (" + cx + "," + cz + ")";
            assert gen.resolveBiomeAt(wx, wz).getId().equals(expBiome)
                : "V6 biome mismatch seed=" + seed + " (" + cx + "," + cz + ")";

            gen.sampleBiomeVisualWeights(wx, wz, weights);
            assert floatHash(weights).equals(expWeights)
                : "V6 softmax weights mismatch seed=" + seed + " (" + cx + "," + cz + ")";
            BiomeVisualPalette.sampleBlended(gen.getBiomeSampler(), wx, wz, tints);
            assert tintHash(tints).equals(expTint)
                : "V6 blended tint mismatch seed=" + seed + " (" + cx + "," + cz + ")";

            byte[] ser = ChunkSerializer.serialize(chunk, ChunkSerializer.FORMAT_VERSION_V3);
            assert sha256Bytes(ser).equals(expSer)
                : "V6 ChunkSerializer V3 bytes mismatch seed=" + seed + " (" + cx + "," + cz + ")";
            Chunk deser = ChunkSerializer.deserialize(ser);
            assert Arrays.equals(chunk.getBlockStates(), deser.getBlockStates())
                : "V6 ChunkSerializer V3 roundtrip mismatch seed=" + seed + " (" + cx + "," + cz + ")";
        }
        System.out.println("PASSED (3 seeds, 9 chunks, 9 V3 round-trips)");
    }

    private static void testV6SaveMetadataRoundTrip() throws Exception {
        System.out.print("[E5.5-S1-03] WorldSaveManager V6 metadata round-trip... ");
        File tempDir = Files.createTempDirectory("mcj_e55_s1_meta_").toFile();
        try {
            File f = new File(tempDir, "world_v6.jmc");
            WorldSaveManager.SavedWorld sw = new WorldSaveManager.SavedWorld();
            sw.formatVersion = WorldSaveManager.FORMAT_VERSION;
            sw.worldId = UUID.randomUUID().toString();
            sw.name = "Stage1V6Golden";
            sw.seed = 20261223L;
            sw.generationVersion = 6;
            WorldSaveManager.saveBinaryDirect(sw, f);

            WorldSaveManager.SavedWorld loaded = WorldSaveManager.loadWorld(f);
            assert loaded != null && loaded.generationVersion == 6;
            assert loaded.toWorldConfiguration().generationVersion() == 6;
        } finally {
            deleteRecursive(tempDir);
        }
        System.out.println("PASSED");
    }

    private static void testV7RiverBypassDiffersFromV6OnlyInsideRiverChannels() {
        System.out.print("[E5.5-S1-04] V7 noise-river bypass matches preRiverY exactly... ");
        WorldBounds b6 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 6));
        WorldBounds b7 = new WorldBounds(WorldConfiguration.createWithGenerationVersion(20261223L, 7));
        TerrainGenerator g6 = new TerrainGenerator(20261223L, b6);
        TerrainGenerator g7 = new TerrainGenerator(20261223L, b7);

        int bypassedCount = 0;
        for (int iz = 0; iz < 251; iz += 5) {
            int wz = Math.min(iz * 10, 2499);
            for (int ix = 0; ix < 251; ix += 5) {
                int wx = Math.min(ix * 10, 2499);
                var cl = g6.getClimateSampler().sample(wx, wz);
                var params = g6.getBiomeSampler().sampleBlendedParams(cl);
                var d6 = g6.getRegionalTerrainV3().sampleDetail(wx, wz, params, cl);
                var d7 = g7.getRegionalTerrainV3().sampleDetail(wx, wz, params, cl);
                assert !d7.insideRiverChannel() : "V7 must never carve noise river channels";
                assert d7.riverStrength() == 0.0 : "V7 noise riverStrength must be 0.0";
                assert Math.abs(d7.rawHeight() - d6.preRiverRawHeight()) < 1e-12
                    : "V7 rawHeight must equal V6 preRiverRawHeight at (" + wx + "," + wz + ")";
                if (d6.insideRiverChannel()) bypassedCount++;
            }
        }
        assert bypassedCount > 0 : "Expected test grid to sample at least one V6 noise river channel";
        System.out.printf("PASSED (bypassed=%d river cols)%n", bypassedCount);
    }

    private static String hashBiomeGrid(TerrainGenerator gen) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (int iz = 0; iz < 251; iz++) {
            int wz = Math.min(iz * 10, 2499);
            for (int ix = 0; ix < 251; ix++) {
                int wx = Math.min(ix * 10, 2499);
                md.update(gen.resolveBiomeAt(wx, wz).getId().getBytes(StandardCharsets.UTF_8));
                md.update((byte) '|');
            }
        }
        return hex(md.digest());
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
        return new StructureDefinition("golden_probe_v6", "Golden Probe V6", tpl, constraints, 128, 1.0);
    }

    private static String sha256Voxels(Chunk chunk) throws Exception {
        short[] states = chunk.getBlockStates();
        ByteBuffer buf = ByteBuffer.allocate(states.length * 2);
        for (short s : states) buf.putShort(s);
        return sha256Bytes(buf.array());
    }

    private static String floatHash(float[] arr) throws Exception {
        ByteBuffer buf = ByteBuffer.allocate(arr.length * 4);
        for (float f : arr) buf.putFloat(f);
        return sha256Bytes(buf.array());
    }

    private static String tintHash(BiomeVisualPalette.BlendedTints t) throws Exception {
        ByteBuffer buf = ByteBuffer.allocate(18 * 4);
        buf.putFloat(t.grassR).putFloat(t.grassG).putFloat(t.grassB);
        buf.putFloat(t.foliageR).putFloat(t.foliageG).putFloat(t.foliageB);
        buf.putFloat(t.waterR).putFloat(t.waterG).putFloat(t.waterB);
        buf.putFloat(t.fogR).putFloat(t.fogG).putFloat(t.fogB);
        buf.putFloat(t.skyR).putFloat(t.skyG).putFloat(t.skyB);
        buf.putFloat(t.warmR).putFloat(t.warmG).putFloat(t.warmB);
        return sha256Bytes(buf.array());
    }

    private static int countOobNonAir(Chunk chunk, WorldBounds bounds, int cx, int cz) {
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

    private static String sha256Bytes(byte[] bytes) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(bytes));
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

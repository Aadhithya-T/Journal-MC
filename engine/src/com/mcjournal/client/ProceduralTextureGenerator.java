package com.mcjournal.client;

import com.mcjournal.block.BlockTextureSlots;

import java.nio.ByteBuffer;

/**
 * Deterministic procedural pixel-art atlas generator for Journal-MC (V2 — Block Identity).
 *
 * <p>Art direction — <em>Organic Voxel Adventure</em>:</p>
 * <ul>
 *   <li>Unified {@code 32x32} art-texel grid scaled {@code 2x} onto {@code 64x64} atlas tiles
 *       for all solid terrain, stone, wood, and canopy blocks (eliminates the old 16x16 vs 64x64
 *       density clash and sub-pixel random noise).</li>
 *   <li>Toroidally wrapped coordinate hashes and Voronoi stone/pebble fields guarantee seamless
 *       edges across repeated and greedy-merged faces.</li>
 *   <li>Consistent top-left directional bevel lighting ({@code -x, +y} in OpenGL bottom-left UV space).</li>
 *   <li>Calibrated sRGB palettes tuned for {@code GL_SRGB8_ALPHA8}, M3 variation, M7 biome tinting
 *       (greens strictly inside the shader green mask; earth/stone/wood/flowers neutral outside it),
 *       and Reinhard tone mapping ({@code W = 1.8}).</li>
 *   <li>All slot numbers come exclusively from {@link BlockTextureSlots}.</li>
 * </ul>
 */
public class ProceduralTextureGenerator {
    public static final int TILE_SIZE = 64;
    private static final int ART_RES = 32;
    private static final int ART_SCALE = TILE_SIZE / ART_RES; // 2x crisp pixel-art scaling

    public static void generateAtlas(ByteBuffer atlasBuffer, int atlasGrid) {
        int atlasSize = atlasGrid * TILE_SIZE;
        int totalSlots = atlasGrid * atlasGrid;

        for (int slot = 0; slot < totalSlots; slot++) {
            int col = slot % atlasGrid;
            int row = slot / atlasGrid;

            int slotX = col * TILE_SIZE;
            int slotY = ((atlasGrid - 1) - row) * TILE_SIZE;

            byte[] tileData = generateTile(slot);

            for (int y = 0; y < TILE_SIZE; y++) {
                for (int x = 0; x < TILE_SIZE; x++) {
                    int srcIdx = (y * TILE_SIZE + x) * 4;
                    int dstIdx = ((slotY + y) * atlasSize + (slotX + x)) * 4;

                    atlasBuffer.put(dstIdx, tileData[srcIdx]);         // R
                    atlasBuffer.put(dstIdx + 1, tileData[srcIdx + 1]); // G
                    atlasBuffer.put(dstIdx + 2, tileData[srcIdx + 2]); // B
                    atlasBuffer.put(dstIdx + 3, tileData[srcIdx + 3]); // A
                }
            }
        }
    }

    private static byte[] generateTile(int slot) {
        byte[] tile = new byte[TILE_SIZE * TILE_SIZE * 4];

        switch (slot) {
            case BlockTextureSlots.GRASS_TOP -> generateGrassTop(tile);
            case BlockTextureSlots.GRASS_SIDE -> generateGrassSide(tile);
            case BlockTextureSlots.DIRT -> generateDirt(tile);
            case BlockTextureSlots.STONE -> generateStone(tile);
            case BlockTextureSlots.COBBLESTONE -> generateCobblestone(tile);
            case BlockTextureSlots.SAND -> generateSand(tile);
            case BlockTextureSlots.BEDROCK -> generateBedrock(tile);
            case BlockTextureSlots.OAK_LOG_SIDE -> generateOakLogSide(tile);
            case BlockTextureSlots.OAK_LOG_TOP -> generateOakLogTop(tile);
            case BlockTextureSlots.OAK_LEAVES -> generateOakLeaves(tile);
            case BlockTextureSlots.WATER -> generateWater(tile);
            case BlockTextureSlots.TALL_GRASS -> generateTallGrass(tile);
            case BlockTextureSlots.POPPY -> generatePoppy(tile);
            case BlockTextureSlots.DANDELION -> generateDandelion(tile);
            case BlockTextureSlots.BIRCH_LOG_SIDE -> generateBirchLogSide(tile);
            case BlockTextureSlots.BIRCH_LOG_TOP -> generateBirchLogTop(tile);
            case BlockTextureSlots.GRAVEL -> generateGravel(tile);
            case BlockTextureSlots.ANDESITE -> generateAndesite(tile);
            case BlockTextureSlots.DIORITE -> generateDiorite(tile);
            case BlockTextureSlots.BIRCH_LEAVES -> generateBirchLeaves(tile);
            case BlockTextureSlots.SPRUCE_LOG_SIDE -> generateSpruceLogSide(tile);
            case BlockTextureSlots.SPRUCE_LOG_TOP -> generateSpruceLogTop(tile);
            case BlockTextureSlots.SPRUCE_LEAVES -> generateSpruceLeaves(tile);
            case BlockTextureSlots.DARK_OAK_LOG_SIDE -> generateDarkOakLogSide(tile);
            case BlockTextureSlots.DARK_OAK_LOG_TOP -> generateDarkOakLogTop(tile);
            case BlockTextureSlots.DARK_OAK_LEAVES -> generateDarkOakLeaves(tile);
            case BlockTextureSlots.FERN -> generateFern(tile);
            case BlockTextureSlots.CORNFLOWER -> generateCornflower(tile);
            case BlockTextureSlots.OXEYE_DAISY -> generateOxeyeDaisy(tile);
            case BlockTextureSlots.DEAD_BUSH -> generateDeadBush(tile);
            case BlockTextureSlots.SNOW -> generateSnow(tile);
            case BlockTextureSlots.PACKED_ICE -> generatePackedIce(tile);
            case BlockTextureSlots.MOSS_BLOCK -> generateMossBlock(tile);
            case BlockTextureSlots.COARSE_DIRT -> generateCoarseDirt(tile);
            default -> fillSolid(tile, 0, 0, 0, 0);
        }

        return tile;
    }

    // -------------------------------------------------------------------------
    // Deterministic toroidal hashing & unified 32x32 art-texel drawing helpers
    // -------------------------------------------------------------------------

    private static int hash(int x, int y, int seed) {
        int h = (x & 0x3F) * 374761393 + (y & 0x3F) * 668265263 + seed;
        h = (h ^ (h >> 13)) * 1274126177;
        return (h ^ (h >> 16)) & 0x7FFFFFFF;
    }

    private static int wrap(int coord, int period) {
        int r = coord % period;
        return r < 0 ? r + period : r;
    }

    private static int hashWrap(int x, int y, int period, int seed) {
        return hash(wrap(x, period), wrap(y, period), seed);
    }

    /**
     * Smooth 3x3 weighted average over a toroidally wrapped integer lattice.
     * Returns value in [0..99] without sharp checker edges or visible tiling seams.
     */
    private static int smoothField(int x, int y, int period, int seed) {
        int c  = hashWrap(x, y, period, seed) % 100;
        int n  = hashWrap(x, y + 1, period, seed) % 100;
        int s  = hashWrap(x, y - 1, period, seed) % 100;
        int e  = hashWrap(x + 1, y, period, seed) % 100;
        int w  = hashWrap(x - 1, y, period, seed) % 100;
        int ne = hashWrap(x + 1, y + 1, period, seed) % 100;
        int nw = hashWrap(x - 1, y + 1, period, seed) % 100;
        int se = hashWrap(x + 1, y - 1, period, seed) % 100;
        int sw = hashWrap(x - 1, y - 1, period, seed) % 100;
        return (c * 4 + (n + s + e + w) * 2 + (ne + nw + se + sw)) / 16;
    }

    private static float toroidalDelta(float a, float b, float period) {
        float d = Math.abs(a - b);
        return Math.min(d, period - d);
    }

    private static void setArtTexel(byte[] tile, int ax, int ay, int r, int g, int b, int a) {
        int wx = wrap(ax, ART_RES);
        int wy = wrap(ay, ART_RES);
        int px0 = wx * ART_SCALE;
        int py0 = wy * ART_SCALE;
        for (int dy = 0; dy < ART_SCALE; dy++) {
            for (int dx = 0; dx < ART_SCALE; dx++) {
                setPixel(tile, px0 + dx, py0 + dy, r, g, b, a);
            }
        }
    }

    private static void setArtTexelClamped(byte[] tile, int ax, int ay, int r, int g, int b, int a) {
        if (ay < 0 || ay >= ART_RES) return;
        setArtTexel(tile, ax, ay, r, g, b, a);
    }

    private static void fillSolid(byte[] tile, int r, int g, int b, int a) {
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                setPixel(tile, x, y, r, g, b, a);
            }
        }
    }

    private static void setPixel(byte[] tile, int x, int y, int r, int g, int b, int a) {
        if (x < 0 || x >= TILE_SIZE || y < 0 || y >= TILE_SIZE) return;
        int idx = (y * TILE_SIZE + x) * 4;
        tile[idx] = (byte) r;
        tile[idx + 1] = (byte) g;
        tile[idx + 2] = (byte) b;
        tile[idx + 3] = (byte) a;
    }

    // Shared meadow turf palette so Grass Top and Grass Side form one connected material system
    private static final int[][] GRASS_PALETTE = {
        {60, 108, 36},  // 0: Deep tuft root shadow
        {74, 126, 42},  // 1: Shaded turf green
        {88, 144, 50},  // 2: Base meadow sage-emerald
        {102, 160, 58}, // 3: Fresh sunlit blade
        {118, 176, 68}  // 4: Soft leaf-tip highlight
    };

    // Shared warm earthen soil palette so Dirt and Grass Side lower face transition seamlessly
    private static final int[][] DIRT_PALETTE = {
        {78, 52, 34},   // 0: Deep humus / crevice shadow
        {98, 68, 44},   // 1: Dark moist loam
        {122, 86, 56},  // 2: Base warm cocoa soil
        {142, 104, 70}, // 3: Light ochre soil clod
        {162, 126, 88}  // 4: Embedded pebble / sand grain highlight
    };

    // -------------------------------------------------------------------------
    // 0: Grass Top (Seamless 32x32 lush meadow turf with soft directional blade tufts)
    // -------------------------------------------------------------------------
    private static void generateGrassTop(byte[] tile) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                // Broad organic meadow swell (4x4 art-texel macro scale, toroidally smooth)
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 1103);
                int medium = smoothField(ax, ay, ART_RES, 1217);
                int combined = (macro * 3 + medium * 2) / 5;

                int tone = 2;
                if (combined < 34) tone = 0;
                else if (combined < 45) tone = 1;
                else if (combined > 64) tone = 4;
                else if (combined > 55) tone = 3;

                // Subtle organic diagonal turf variation (breaks grid regularity)
                int sway = hashWrap(ax, ay, ART_RES, 1301) % 100;
                if (sway < 12) tone = Math.max(0, tone - 1);
                else if (sway > 89) tone = Math.min(4, tone + 1);

                int[] rgb = GRASS_PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Toroidally wrapped 2-3 texel grass blade tufts (reads clearly as turf, never noise)
        for (int i = 0; i < 26; i++) {
            int cx = hash(i, 17, 1409) % ART_RES;
            int cy = hash(i, 31, 1511) % ART_RES;
            int kind = hash(i, 43, 1607) % 3;

            if (kind == 0) {
                // Lit curved blade cluster
                setArtTexel(tile, cx, cy, GRASS_PALETTE[3][0], GRASS_PALETTE[3][1], GRASS_PALETTE[3][2], 255);
                setArtTexel(tile, cx, cy + 1, GRASS_PALETTE[4][0], GRASS_PALETTE[4][1], GRASS_PALETTE[4][2], 255);
                setArtTexel(tile, cx + 1, cy + 1, GRASS_PALETTE[3][0], GRASS_PALETTE[3][1], GRASS_PALETTE[3][2], 255);
                setArtTexel(tile, cx - 1, cy, GRASS_PALETTE[1][0], GRASS_PALETTE[1][1], GRASS_PALETTE[1][2], 255);
            } else if (kind == 1) {
                // Deep turf nest shadow
                setArtTexel(tile, cx, cy, GRASS_PALETTE[0][0], GRASS_PALETTE[0][1], GRASS_PALETTE[0][2], 255);
                setArtTexel(tile, cx + 1, cy, GRASS_PALETTE[1][0], GRASS_PALETTE[1][1], GRASS_PALETTE[1][2], 255);
                setArtTexel(tile, cx, cy - 1, GRASS_PALETTE[1][0], GRASS_PALETTE[1][1], GRASS_PALETTE[1][2], 255);
            } else {
                // Fresh two-blade crown highlight
                setArtTexel(tile, cx, cy, GRASS_PALETTE[4][0], GRASS_PALETTE[4][1], GRASS_PALETTE[4][2], 255);
                setArtTexel(tile, cx + 1, cy, GRASS_PALETTE[2][0], GRASS_PALETTE[2][1], GRASS_PALETTE[2][2], 255);
                setArtTexel(tile, cx, cy - 1, GRASS_PALETTE[0][0], GRASS_PALETTE[0][1], GRASS_PALETTE[0][2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 1: Grass Side (Exact Dirt lower body + organic drooping turf cap with contact shadow)
    // -------------------------------------------------------------------------
    private static void generateGrassSide(byte[] tile) {
        // 1. Exact shared soil foundation so bottom edge and lower sides match Dirt seamlessly
        generateDirt(tile);

        // 2. Smooth, toroidally wrapped drooping turf overhang height profile (in 32x32 art texels)
        // Depth is measured downward from top edge (ay = ART_RES - 1): 4..10 art texels (8..20 px)
        int[] depth = new int[ART_RES];
        for (int ax = 0; ax < ART_RES; ax++) {
            double ang = (2.0 * Math.PI * ax) / ART_RES;
            double wave = Math.sin(ang * 2.0 + 0.6) * 1.4
                        + Math.sin(ang * 5.0 - 1.1) * 1.1
                        + Math.cos(ang * 7.0 + 2.0) * 0.7;
            int localBump = (hashWrap(ax, 3, ART_RES, 1721) % 3) - 1;
            int d = 6 + (int) Math.round(wave) + (localBump > 0 ? 1 : 0);

            // Occasional rounded blade tongues extending slightly lower
            int tongue = hashWrap(ax / 2, 11, ART_RES / 2, 1811) % 10;
            if (tongue == 0) d += 2;
            else if (tongue == 9) d = Math.max(4, d - 1);

            depth[ax] = Math.clamp(d, 4, 10);
        }

        // Smooth single-texel spikes so the fringe reads as lush rounded turf tufts, not raw comb teeth
        int[] smoothed = new int[ART_RES];
        for (int ax = 0; ax < ART_RES; ax++) {
            int l = depth[wrap(ax - 1, ART_RES)];
            int c = depth[ax];
            int r = depth[wrap(ax + 1, ART_RES)];
            int avg = (l + c * 2 + r + 2) / 4;
            smoothed[ax] = Math.clamp(Math.max(avg, c - 1), 4, 10);
        }

        // 3. Paint cohesive turf cap and warm-brown soil contact shadow underneath
        for (int ax = 0; ax < ART_RES; ax++) {
            int dMax = smoothed[ax];

            for (int d = 0; d < dMax; d++) {
                int ay = ART_RES - 1 - d;
                int tone;
                if (d == 0) {
                    // Upper rim matches Grass Top edge directly so top-to-side corners blend smoothly
                    int rimNoise = smoothField(ax, 0, ART_RES, 1907);
                    tone = (rimNoise < 42) ? 2 : (rimNoise > 58 ? 4 : 3);
                } else if (d == 1) {
                    int n = hashWrap(ax, ay, ART_RES, 1931) % 100;
                    tone = (n < 28) ? 2 : (n > 72 ? 4 : 3);
                } else if (d == dMax - 1) {
                    // Root lip / overhang shadow edge (stays cleanly green for M7 biome tint)
                    tone = 0;
                } else if (d == dMax - 2) {
                    tone = (hashWrap(ax, ay, ART_RES, 1951) % 10 < 4) ? 0 : 1;
                } else {
                    int n = smoothField(ax, ay, ART_RES, 1979);
                    tone = (n < 40) ? 1 : (n > 62 ? 3 : 2);
                }
                int[] rgb = GRASS_PALETTE[tone];
                setArtTexelClamped(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }

            // Soft 2-texel contact shadow cast onto the underlying brown dirt (preserves soil hue!)
            for (int s = 0; s < 2; s++) {
                int underAy = ART_RES - 1 - dMax - s;
                if (underAy < 0) continue;
                float mult = (s == 0) ? 0.68f : 0.86f;
                int px = ax * ART_SCALE;
                int py = underAy * ART_SCALE;
                int idx = (py * TILE_SIZE + px) * 4;
                int curR = tile[idx] & 0xFF;
                int curG = tile[idx + 1] & 0xFF;
                int curB = tile[idx + 2] & 0xFF;
                setArtTexelClamped(tile, ax, underAy,
                    Math.round(curR * mult), Math.round(curG * mult), Math.round(curB * mult), 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2: Dirt (Seamless 32x32 warm loam soil with organic clods, humus pits & rounded pebbles)
    // -------------------------------------------------------------------------
    private static void generateDirt(byte[] tile) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 2111);
                int medium = smoothField(ax, ay, ART_RES, 2207);
                int combined = (macro * 3 + medium * 2) / 5;

                int tone = 2;
                if (combined < 37) tone = 0;
                else if (combined < 46) tone = 1;
                else if (combined > 57) tone = 3;

                // Subtle soil granulation (restrained so dirt reads as earthy loam, not static)
                int grain = hashWrap(ax, ay, ART_RES, 2297) % 100;
                if (grain < 10) tone = Math.max(0, tone - 1);
                else if (grain > 91) tone = Math.min(3, tone + 1);

                // Very faint horizontal compaction strata
                if ((ay % 8 == 3 || ay % 8 == 4) && hashWrap(ax / 2, ay, ART_RES / 2, 2341) % 10 < 3) {
                    tone = Math.max(0, tone - 1);
                }

                int[] rgb = DIRT_PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Structured soil clods, embedded pebbles (top-left lit), and dark humus pockets
        int[][] pebbles = {
            {3, 5, 0}, {11, 8, 1}, {21, 4, 2}, {27, 9, 0},
            {6, 15, 1}, {16, 14, 0}, {24, 17, 2}, {29, 21, 1},
            {2, 23, 2}, {10, 26, 0}, {19, 24, 1}, {26, 28, 0},
            {14, 20, 2}, {7, 2, 2}, {15, 6, 1}, {23, 12, 0}
        };
        for (int[] p : pebbles) {
            int px = p[0];
            int py = p[1];
            int kind = p[2];
            if (kind == 0) {
                // 2x2 rounded pebble (top-left highlight, bottom-right shadow)
                setArtTexel(tile, px, py + 1, DIRT_PALETTE[4][0], DIRT_PALETTE[4][1], DIRT_PALETTE[4][2], 255);
                setArtTexel(tile, px + 1, py + 1, DIRT_PALETTE[3][0], DIRT_PALETTE[3][1], DIRT_PALETTE[3][2], 255);
                setArtTexel(tile, px, py, DIRT_PALETTE[2][0], DIRT_PALETTE[2][1], DIRT_PALETTE[2][2], 255);
                setArtTexel(tile, px + 1, py, DIRT_PALETTE[0][0], DIRT_PALETTE[0][1], DIRT_PALETTE[0][2], 255);
            } else if (kind == 1) {
                // 3x2 flat embedded grit stone
                setArtTexel(tile, px, py + 1, DIRT_PALETTE[3][0], DIRT_PALETTE[3][1], DIRT_PALETTE[3][2], 255);
                setArtTexel(tile, px + 1, py + 1, DIRT_PALETTE[4][0], DIRT_PALETTE[4][1], DIRT_PALETTE[4][2], 255);
                setArtTexel(tile, px + 2, py + 1, DIRT_PALETTE[3][0], DIRT_PALETTE[3][1], DIRT_PALETTE[3][2], 255);
                setArtTexel(tile, px, py, DIRT_PALETTE[1][0], DIRT_PALETTE[1][1], DIRT_PALETTE[1][2], 255);
                setArtTexel(tile, px + 1, py, DIRT_PALETTE[0][0], DIRT_PALETTE[0][1], DIRT_PALETTE[0][2], 255);
                setArtTexel(tile, px + 2, py, DIRT_PALETTE[1][0], DIRT_PALETTE[1][1], DIRT_PALETTE[1][2], 255);
            } else {
                // Organic dark humus / root pocket
                setArtTexel(tile, px, py, DIRT_PALETTE[0][0], DIRT_PALETTE[0][1], DIRT_PALETTE[0][2], 255);
                setArtTexel(tile, px + 1, py, 72, 48, 30, 255);
                setArtTexel(tile, px, py + 1, DIRT_PALETTE[1][0], DIRT_PALETTE[1][1], DIRT_PALETTE[1][2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3: Stone (Calm monolithic neutral limestone/granite rock, subtle horizontal bedding)
    // Preserves StoneAndCobblestoneRedesignTest: neutral gray, avg ~[124..128], min<=110, max>=140
    // -------------------------------------------------------------------------
    private static void generateStone(byte[] tile) {
        final int[][] PALETTE = {
            {106, 106, 109}, // 0: Subtle fissure shadow
            {116, 116, 119}, // 1: Shaded rock plane
            {125, 125, 128}, // 2: Neutral stone body
            {134, 134, 137}, // 3: Light mineral plane
            {144, 144, 147}  // 4: Quiet quartz highlight
        };

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                // Calm monolithic rock planes with gentle organic variation (zero repetitive wave stripes)
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 3109);
                int broad = smoothField(ax / 4, ay / 4, ART_RES / 4, 3163);
                int mid = smoothField(ax, ay, ART_RES, 3203);
                int combined = (broad * 2 + macro * 2 + mid) / 5;

                int tone = 2;
                if (combined < 38) tone = 1;
                else if (combined > 61) tone = 3;

                // Subtle broken bedding hairline (interrupted horizontally so it never reads as stripes)
                if ((hashWrap(ax / 3, ay, ART_RES, 3259) % 100) < 9) {
                    tone = Math.max(0, tone - 1);
                } else if ((hashWrap(ax / 3, ay, ART_RES, 3299) % 100) > 92) {
                    tone = Math.min(4, tone + 1);
                }

                // Rare quiet mineral pockets for natural rock depth
                int fleck = hashWrap(ax / 2, ay, ART_RES / 2, 3313) % 100;
                if (fleck < 4) tone = 0;
                else if (fleck > 95) tone = 4;

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4: Cobblestone (Seamless 32x32 interlocking rounded/polygonal stones — zero diagonal stripes)
    // Uses toroidal Voronoi cells with relaxed sites, crisp mortar seams & top-left bevel lighting.
    // Preserves StoneAndCobblestoneRedesignTest: crevice(<75)>=500px, highlight(>=150)>=300px
    // -------------------------------------------------------------------------
    private static void generateCobblestone(byte[] tile) {
        final int[][] PALETTE = {
            {64, 64, 66},    // 0: Deep mortar crevice seam
            {82, 82, 85},    // 1: Shaded bottom-right bevel
            {102, 102, 105}, // 2: Dark cobble body
            {118, 118, 121}, // 3: Mid cobble body
            {134, 134, 137}, // 4: Light cobble face
            {154, 154, 157}, // 5: Sunlit top-left rim bevel
            {162, 162, 165}  // 6: Peak sunlit corner bevel
        };

        // 11 relaxed toroidal stone centers (x, y, baseToneOffset) — irregular natural masonry
        final float[][] SITES = {
            {4.5f,  4.0f,  0},  {15.5f, 3.0f,  1},  {26.5f, 5.5f, -1},
            {9.5f,  11.5f, 1},  {21.5f, 11.0f, 0},  {1.0f,  15.5f, -1},
            {14.0f, 19.5f, 0},  {26.0f, 19.0f, 1},  {6.0f,  25.5f, 1},
            {18.5f, 27.5f, -1}, {29.5f, 28.0f, 0}
        };

        int[] cellId = new int[ART_RES * ART_RES];
        boolean[] isMortar = new boolean[ART_RES * ART_RES];
        float[] edgeDist = new float[ART_RES * ART_RES];

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                // Subtle organic coordinate jitter so stone boundaries curve naturally
                float jx = ax + ((hashWrap(ax, ay, ART_RES, 4001) % 5) - 2) * 0.08f;
                float jy = ay + ((hashWrap(ax, ay, ART_RES, 4007) % 5) - 2) * 0.08f;

                float d1 = Float.MAX_VALUE;
                float d2 = Float.MAX_VALUE;
                int best = 0;
                for (int s = 0; s < SITES.length; s++) {
                    float dx = toroidalDelta(jx, SITES[s][0], ART_RES);
                    float dy = toroidalDelta(jy, SITES[s][1], ART_RES);
                    // Slightly flatter horizontal stone aspect (masonry sits wider than tall)
                    float dist = (float) Math.sqrt(dx * dx * 0.90f + dy * dy * 1.12f);
                    if (dist < d1) {
                        d2 = d1;
                        d1 = dist;
                        best = s;
                    } else if (dist < d2) {
                        d2 = dist;
                    }
                }
                int idx = ay * ART_RES + ax;
                cellId[idx] = best;
                float e = d2 - d1;
                edgeDist[idx] = e;
                isMortar[idx] = e < 0.95f;
            }
        }

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int idx = ay * ART_RES + ax;
                if (isMortar[idx]) {
                    setArtTexel(tile, ax, ay, PALETTE[0][0], PALETTE[0][1], PALETTE[0][2], 255);
                    continue;
                }

                // Sun comes from top-left in OpenGL UV space (-x, +y)
                boolean mLeft  = isMortar[ay * ART_RES + wrap(ax - 1, ART_RES)];
                boolean mUp    = isMortar[wrap(ay + 1, ART_RES) * ART_RES + ax];
                boolean mRight = isMortar[ay * ART_RES + wrap(ax + 1, ART_RES)];
                boolean mDown  = isMortar[wrap(ay - 1, ART_RES) * ART_RES + ax];

                int stoneBias = (int) SITES[cellId[idx]][2];
                int tone;
                if (mUp && mLeft) {
                    tone = 6; // Crisp top-left corner highlight
                } else if (mUp || mLeft) {
                    tone = 5; // Clean 1-texel sunlit upper/left rim bevel
                } else if (mDown || mRight) {
                    tone = 1; // Lower-right shaded bevel
                } else {
                    // Gently domed interior with subtle per-stone value identity
                    tone = 3 + stoneBias;
                    if (edgeDist[idx] > 2.4f) {
                        tone = Math.min(4, tone + 1);
                    }
                    int surf = smoothField(ax, ay, ART_RES, 4129);
                    if (surf < 34) tone = Math.max(2, tone - 1);
                    else if (surf > 66) tone = Math.min(4, tone + 1);
                }

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 5: Sand (Seamless 32x32 sunlit coastal buff sand with gentle wind-blown ripples)
    // -------------------------------------------------------------------------
    private static void generateSand(byte[] tile) {
        final int[][] PALETTE = {
            {198, 176, 128}, // 0: Warm sandstone grain / soft hollow
            {212, 191, 143}, // 1: Golden tan sand
            {225, 205, 158}, // 2: Base sunlit coastal buff
            {235, 217, 171}, // 3: Light sunlit sand
            {244, 228, 185}  // 4: Soft silica crest highlight
        };

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                // Silky organic dune swells without obvious repeating horizontal stripes
                int broad = smoothField(ax / 4, ay / 2, ART_RES / 4, 5087);
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 5101);
                int mid = smoothField(ax, ay, ART_RES, 5153);
                int combined = (broad * 2 + macro * 2 + mid) / 5;

                int tone = 2;
                if (combined < 35) tone = 0;
                else if (combined < 45) tone = 1;
                else if (combined > 65) tone = 4;
                else if (combined > 55) tone = 3;

                // Subtle broken wind-grain whisper (sparse, never striped across wide dunes)
                int speck = hashWrap(ax, ay, ART_RES, 5209) % 100;
                if (speck < 6) tone = Math.max(0, tone - 1);
                else if (speck > 94) tone = Math.min(4, tone + 1);

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6: Bedrock (Seamless 32x32 dense volcanic basalt plates — zero diagonal stripe noise)
    // -------------------------------------------------------------------------
    private static void generateBedrock(byte[] tile) {
        final int[][] PALETTE = {
            {28, 28, 32},   // 0: Deep basalt fissure
            {44, 44, 50},   // 1: Dark charcoal mantle
            {62, 62, 69},   // 2: Basalt body
            {80, 80, 89},   // 3: Weathered slate facet
            {102, 102, 112} // 4: Crystalline ridge highlight
        };

        // Layered jagged volcanic basalt strata (visually distinct from rounded cobblestone cells)
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 6113);
                int fine = smoothField(ax, ay, ART_RES, 6163);
                int hBand = smoothField(ax / 4, ay, ART_RES, 6199);

                int combined = (macro * 2 + fine + hBand * 2) / 5;
                int tone = 2;
                if (combined < 34) tone = 0;
                else if (combined < 44) tone = 1;
                else if (combined > 64) tone = 4;
                else if (combined > 56) tone = 3;

                // Irregular jagged tectonic crevices (zero cobblestone Voronoi polygons)
                int ridge = Math.abs(smoothField(ax + 5, ay - 3, ART_RES, 6247) - 50);
                if (ridge < 3 && hashWrap(ax, ay, ART_RES, 6271) % 3 != 0) {
                    tone = 0;
                } else if (ridge == 3 || ridge == 4) {
                    tone = Math.min(4, tone + 1);
                }

                // Chunky embedded dark obsidian chips
                int chip = hashWrap(ax / 2, ay / 2, ART_RES / 2, 6311) % 100;
                if (chip < 10) tone = 0;
                else if (chip > 93) tone = 4;

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 7: Oak Log Side (Warm cedar-oak furrowed vertical bark plates, readable in shade)
    // -------------------------------------------------------------------------
    private static void generateOakLogSide(byte[] tile) {
        final int[][] PALETTE = {
            {56, 38, 22},   // 0: Bark furrow shadow
            {76, 54, 32},   // 1: Shaded bark edge
            {96, 70, 42},   // 2: Base warm oak bark
            {114, 86, 52},  // 3: Lit bark plate
            {130, 100, 62}  // 4: Sunlit ridge highlight
        };

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                // Organic staggered vertical bark fissures (period 8 with vertical plate breaks)
                int plateRow = ay / 6;
                int wander = (hashWrap(ax / 8, plateRow, 4, 7103) % 3) - 1;
                int col = wrap(ax + wander, 8);

                int tone = 2;
                if (col == 0) {
                    // Occasional vertical bridge breaks rigid stripe cadence
                    tone = (hashWrap(ax, ay / 4, ART_RES, 7121) % 5 == 0) ? 1 : 0;
                } else if (col == 1) {
                    tone = (hashWrap(ax, ay, ART_RES, 7129) % 4 == 0) ? 4 : 3;
                } else if (col == 7) {
                    tone = 1;
                } else {
                    int n = smoothField(ax, ay, ART_RES, 7151);
                    if (n < 38) tone = 1;
                    else if (n > 62) tone = 3;
                }

                // Subtle horizontal bark plate cross-seam
                if ((ay % 12 == 0) && col >= 2 && col <= 5 && hashWrap(ax / 8, ay / 12, 4, 7177) % 3 == 0) {
                    tone = Math.max(0, tone - 1);
                }

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // One subtle organic bark knot dimple (avoids repeating bright dots)
        setArtTexel(tile, 12, 18, PALETTE[0][0], PALETTE[0][1], PALETTE[0][2], 255);
        setArtTexel(tile, 13, 18, PALETTE[1][0], PALETTE[1][1], PALETTE[1][2], 255);
        setArtTexel(tile, 12, 19, PALETTE[1][0], PALETTE[1][1], PALETTE[1][2], 255);
        setArtTexel(tile, 13, 19, PALETTE[3][0], PALETTE[3][1], PALETTE[3][2], 255);
    }

    // -------------------------------------------------------------------------
    // 8: Oak Log Top (32x32 concentric golden oak growth rings with warm dark bark rim)
    // -------------------------------------------------------------------------
    private static void generateOakLogTop(byte[] tile) {
        final int[][] BARK = { {56, 38, 22}, {76, 54, 32}, {98, 72, 44} };
        final int[][] WOOD = {
            {138, 108, 66}, // 0: Annual growth ring
            {162, 130, 82}, // 1: Heartwood shadow
            {182, 148, 96}, // 2: Base oak sapwood
            {198, 166, 112},// 3: Light wood grain
            {214, 182, 128} // 4: Bright ring edge
        };
        generateLogEndCap(tile, BARK, WOOD, 4, 8101);
    }

    // Shared 32x32 concentric end-cap renderer ensuring uniform pixel scale across all 4 log species
    private static void generateLogEndCap(byte[] tile, int[][] barkPalette, int[][] woodPalette, int ringStep, int seed) {
        float cx = (ART_RES - 1) * 0.5f;
        float cy = (ART_RES - 1) * 0.5f;

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                float dx = ax - cx;
                float dy = ay - cy;
                // Slightly squarish superellipse fits voxel cube silhouettes cleanly like crafted timber
                float cheb = Math.max(Math.abs(dx), Math.abs(dy));
                float eucl = (float) Math.hypot(dx, dy);
                float dist = eucl * 0.72f + cheb * 0.28f;

                if (cheb >= 13.5f) {
                    int bNoise = smoothField(ax, ay, ART_RES, seed);
                    int bIdx = (bNoise < 38) ? 0 : (bNoise > 62 ? 2 : 1);
                    int[] rgb = barkPalette[bIdx];
                    setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
                } else if (cheb >= 12.4f) {
                    // Thin cambium ring separating bark from heartwood
                    int[] rgb = barkPalette[0];
                    setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
                } else {
                    float wobble = (smoothField(ax, ay, ART_RES, seed + 17) - 50) * 0.018f;
                    int ringVal = Math.round(dist + wobble);
                    int tone = 2;
                    if (dist < 1.8f) {
                        tone = 0; // Pith core
                    } else if (ringVal % ringStep == 0) {
                        tone = 0; // Dark annual ring
                    } else if (ringVal % ringStep == 1) {
                        tone = 4; // Light spring-wood highlight
                    } else {
                        int grain = hashWrap(ax, ay, ART_RES, seed + 37) % 100;
                        if (grain < 18) tone = 1;
                        else if (grain > 82) tone = 3;
                    }

                    // Gentle radial check rays
                    double angle = Math.atan2(dy, dx);
                    if (Math.abs(Math.sin(angle * 8.0)) > 0.96 && dist > 3.0f
                            && hashWrap(ax, ay, ART_RES, seed + 53) % 10 < 5) {
                        tone = Math.max(0, tone - 1);
                    }

                    int[] rgb = woodPalette[tone];
                    setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 15: Birch Log Side (Iconic pale cream paper bark with tapered charcoal lenticels)
    // -------------------------------------------------------------------------
    private static void generateBirchLogSide(byte[] tile) {
        final int[][] PAPER = {
            {200, 194, 182}, // 0: Warm paper crease shadow
            {214, 208, 196}, // 1: Soft ivory mid-shadow
            {226, 221, 210}, // 2: Base pale birch bark
            {234, 230, 220}, // 3: Soft sunlit cream bark
            {240, 236, 228}  // 4: Pale highlight band
        };

        // 1. Subtle horizontal paper-bark banding (authentic birch peels horizontally, not vertically)
        for (int ay = 0; ay < ART_RES; ay++) {
            int band = smoothField(ay / 2, ay, ART_RES, 9103);
            for (int ax = 0; ax < ART_RES; ax++) {
                int streak = smoothField(ax / 3, ay, ART_RES, 9127);
                int combined = (band * 2 + streak * 3) / 5;
                int tone = 2;
                if (combined < 34) tone = 0;
                else if (combined < 44) tone = 1;
                else if (combined > 64) tone = 4;
                else if (combined > 56) tone = 3;

                int[] rgb = PAPER[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // 2. Varied, tapered horizontal charcoal-brown lenticels wrapped seamlessly across X
        // Format: {startAx, baseAy, width, thickRows (1 or 2), hasWarmNotch}
        int[][] lenticels = {
            {2,  4,  7, 1, 0},
            {18, 3,  9, 2, 1},
            {9,  9,  6, 1, 0},
            {25, 11, 8, 2, 0},
            {3,  15, 10, 2, 1},
            {19, 17, 5, 1, 0},
            {12, 21, 7, 1, 0},
            {27, 23, 8, 2, 0},
            {6,  27, 9, 2, 1},
            {21, 29, 6, 1, 0}
        };

        for (int[] m : lenticels) {
            int x0 = m[0];
            int y0 = m[1];
            int w = m[2];
            int h = m[3];
            boolean notch = m[4] == 1;

            for (int dx = 0; dx < w; dx++) {
                int ax = wrap(x0 + dx, ART_RES);
                boolean isEnd = (dx == 0 || dx == w - 1);
                boolean isNearEnd = (dx == 1 || dx == w - 2);

                if (h == 1) {
                    int[] rgb = isEnd ? new int[]{118, 112, 104}
                              : isNearEnd ? new int[]{70, 64, 58}
                              : new int[]{46, 42, 38};
                    setArtTexel(tile, ax, y0, rgb[0], rgb[1], rgb[2], 255);
                    if (!isEnd && hashWrap(ax, y0, ART_RES, 9199) % 3 == 0) {
                        // Delicate upper shadow kiss on cream paper
                        setArtTexel(tile, ax, y0 + 1, 184, 176, 162, 255);
                    }
                } else {
                    if (isEnd) {
                        // Tapered point instead of flat rectangle corner
                        setArtTexel(tile, ax, y0, 126, 118, 108, 255);
                    } else if (isNearEnd) {
                        setArtTexel(tile, ax, y0, 56, 50, 46, 255);
                        setArtTexel(tile, ax, y0 + 1, 104, 98, 90, 255);
                    } else {
                        setArtTexel(tile, ax, y0, 40, 36, 33, 255);
                        setArtTexel(tile, ax, y0 + 1, 66, 60, 54, 255);
                        if (notch && dx == w / 2) {
                            // Subtle warm amber-brown inner bark knot hint
                            setArtTexel(tile, ax, y0, 94, 72, 52, 255);
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 16: Birch Log Top (NEW dedicated slot — ivory bark rim + pale honey-cream wood rings)
    // -------------------------------------------------------------------------
    private static void generateBirchLogTop(byte[] tile) {
        final int[][] BARK = {
            {52, 48, 44},    // 0: Thin charcoal cambium & bark fleck
            {196, 190, 178}, // 1: Soft ivory birch rim shadow
            {230, 225, 214}  // 2: Pale cream paper bark rim
        };
        final int[][] WOOD = {
            {168, 148, 110}, // 0: Soft annual birch growth ring
            {188, 168, 128}, // 1: Pale heartwood shadow
            {204, 186, 146}, // 2: Base creamy birch sapwood
            {218, 202, 164}, // 3: Bright pale wood grain
            {228, 214, 178}  // 4: Luminous cream ring edge
        };
        generateLogEndCap(tile, BARK, WOOD, 4, 9613);

        // Reinforce delicate pale birch paper bark speckles around the outer rim
        int[][] flecks = { {1, 5}, {1, 19}, {30, 10}, {30, 25}, {8, 1}, {22, 1}, {11, 30}, {26, 30} };
        for (int[] f : flecks) {
            setArtTexel(tile, f[0], f[1], 56, 52, 48, 255);
            setArtTexel(tile, f[0] + 1, f[1], 116, 110, 102, 255);
        }
    }

    // -------------------------------------------------------------------------
    // 19: Gravel (Seamless 32x32 rounded river pebbles — eliminates old x % 8 grid lines)
    // -------------------------------------------------------------------------
    private static void generateGravel(byte[] tile) {
        final int[][] PALETTE = {
            {82, 78, 75},    // 0: Silt crevice shadow
            {102, 97, 93},   // 1: Dark warm taupe pebble
            {124, 118, 114}, // 2: Base taupe-gray gravel
            {144, 138, 132}, // 3: Warm limestone pebble facet
            {164, 158, 152}  // 4: Pale flint highlight
        };

        // Loose packed irregular gravel bed (distinct from structured Cobblestone masonry)
        // 1. Damp taupe silt & micro-grit matrix
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 10007);
                int medium = smoothField(ax, ay, ART_RES, 10037);
                int combined = (macro * 2 + medium * 3) / 5;
                int tone = 1;
                if (combined < 38) tone = 0;
                else if (combined > 58) tone = 2;
                else if (combined > 68) tone = 3;
                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // 2. Scatter varied rounded pebbles (2x2 to 4x3) wrapped seamlessly across edges
        int[][] stones = {
            {2, 2, 3, 2, 3},   {9, 1, 2, 2, 4},   {15, 3, 4, 2, 2},  {24, 1, 3, 3, 3},  {29, 4, 2, 2, 2},
            {5, 7, 3, 3, 2},   {12, 8, 3, 2, 4},  {20, 7, 2, 2, 3},  {26, 9, 3, 2, 1},
            {1, 13, 3, 2, 4},  {8, 12, 2, 2, 1},  {15, 13, 4, 3, 3}, {22, 14, 3, 2, 2}, {29, 13, 2, 3, 4},
            {4, 19, 3, 2, 2},  {11, 18, 3, 3, 4}, {18, 19, 2, 2, 1}, {25, 19, 4, 2, 3},
            {1, 24, 2, 3, 3},  {7, 24, 4, 2, 1},  {14, 25, 3, 2, 2}, {21, 24, 3, 3, 4}, {28, 25, 3, 2, 2},
            {4, 29, 3, 2, 4},  {12, 29, 2, 2, 2}, {19, 30, 3, 2, 1}, {26, 29, 2, 2, 3}
        };
        for (int[] s : stones) {
            int sx = s[0], sy = s[1], sw = s[2], sh = s[3], body = s[4];
            int hi = Math.min(4, body + 1);
            int lo = Math.max(0, body - 1);
            for (int dy = 0; dy < sh; dy++) {
                for (int dx = 0; dx < sw; dx++) {
                    // Clip outer corners on larger pebbles so they stay softly rounded
                    if (sw >= 4 && sh >= 3 && (dx == 0 || dx == sw - 1) && (dy == 0 || dy == sh - 1)) continue;
                    int t = body;
                    if (dy == sh - 1 && dx < sw - 1) t = hi;      // Sunlit top-left edge
                    else if (dy == 0 || dx == sw - 1) t = lo;     // Shaded lower-right edge
                    int[] rgb = PALETTE[t];
                    setArtTexel(tile, sx + dx, sy + dy, rgb[0], rgb[1], rgb[2], 255);
                }
            }
            // Tiny silt contact drop under pebble
            setArtTexel(tile, sx + 1, sy - 1, PALETTE[0][0], PALETTE[0][1], PALETTE[0][2], 255);
        }
    }

    // -------------------------------------------------------------------------
    // 20: Andesite (Seamless 32x32 cool slate-gray igneous rock — calm, mottled, non-noisy)
    // -------------------------------------------------------------------------
    private static void generateAndesite(byte[] tile) {
        final int[][] PALETTE = {
            {96, 100, 105},  // 0: Dark slate pocket
            {112, 116, 121}, // 1: Cool gray body shadow
            {126, 130, 136}, // 2: Neutral-cool andesite base
            {141, 145, 151}, // 3: Pale mineral cloud
            {158, 162, 168}  // 4: Quiet feldspar highlight
        };

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 10103);
                int medium = smoothField(ax, ay, ART_RES, 10211);
                int combined = (macro * 2 + medium * 3) / 5;

                int tone = 2;
                if (combined < 37) tone = 0;
                else if (combined < 46) tone = 1;
                else if (combined > 63) tone = 4;
                else if (combined > 54) tone = 3;

                // Subtle fine plagioclase crystals (paired 2-texel grains, calmer than random speckles)
                int grain = hashWrap(ax / 2, ay / 2, ART_RES / 2, 10313) % 100;
                if (grain < 5) tone = 0;
                else if (grain > 95) tone = 4;

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 21: Diorite (Seamless 32x32 soft warm alabaster rock with balanced mineral flecks)
    // -------------------------------------------------------------------------
    private static void generateDiorite(byte[] tile) {
        final int[][] PALETTE = {
            {106, 104, 106}, // 0: Softened hornblende inclusion
            {134, 132, 132}, // 1: Medium gray transition halo
            {158, 156, 154}, // 2: Warm light gray matrix
            {180, 178, 174}, // 3: Soft alabaster feldspar
            {198, 196, 191}  // 4: Muted quartz highlight
        };

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, 11113);
                int medium = smoothField(ax, ay, ART_RES, 11213);
                int combined = (macro * 3 + medium * 2) / 5;

                int tone = 3;
                if (combined < 42) tone = 2;
                else if (combined > 60) tone = 4;

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Balanced angular hornblende mineral flecks with soft gray transition halos
        int[][] flecks = {
            {4, 6}, {14, 4}, {25, 8}, {9, 15}, {20, 13},
            {29, 19}, {5, 24}, {16, 22}, {25, 28}, {11, 29}
        };
        for (int[] f : flecks) {
            int fx = f[0];
            int fy = f[1];
            setArtTexel(tile, fx, fy, PALETTE[0][0], PALETTE[0][1], PALETTE[0][2], 255);
            setArtTexel(tile, fx + 1, fy, PALETTE[1][0], PALETTE[1][1], PALETTE[1][2], 255);
            setArtTexel(tile, fx, fy + 1, PALETTE[1][0], PALETTE[1][1], PALETTE[1][2], 255);
            setArtTexel(tile, fx - 1, fy, PALETTE[2][0], PALETTE[2][1], PALETTE[2][2], 255);
        }
    }

    // -------------------------------------------------------------------------
    // 23: Spruce Log Side (Rich reddish-umber scaly conifer bark plates)
    // -------------------------------------------------------------------------
    private static void generateSpruceLogSide(byte[] tile) {
        final int[][] PALETTE = {
            {48, 32, 20},   // 0: Deep conifer bark fissure
            {66, 44, 28},   // 1: Dark pine bark shadow
            {86, 58, 36},   // 2: Base reddish-umber spruce bark
            {106, 74, 46},  // 3: Warm amber scale ridge
            {126, 90, 58}   // 4: Sunlit bark highlight
        };

        // Elongated vertical conifer bark strips with irregular overlapping scales (never bricks!)
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int colBand = ax / 4;
                int shift = hashWrap(colBand, 7, 8, 12071) % 6;
                int wander = (hashWrap(ax / 4, (ay + shift) / 8, 8, 12097) % 3) - 1;
                int grooveX = wrap(ax + wander, 6);

                int tone = 2;
                if (grooveX == 0) {
                    // Long organic vertical fissure occasionally pinched closed by bark ridge
                    tone = (hashWrap(ax, ay / 5, ART_RES, 12107) % 6 == 0) ? 1 : 0;
                } else if (grooveX == 1) {
                    int lit = hashWrap(ax, ay / 3, ART_RES, 12119) % 10;
                    tone = (lit < 3) ? 4 : (lit < 8 ? 3 : 2);
                } else if (grooveX == 5) {
                    tone = 1;
                } else {
                    int n = smoothField(ax, ay, ART_RES, 12143);
                    if (n < 38) tone = 1;
                    else if (n > 62) tone = 3;
                }

                // Irregular scaly plate terminations scattered vertically per strip
                int plateHash = hashWrap(colBand, (ay + shift) / 7, 8, 12161) % 10;
                if ((ay + shift) % 7 == 0 && grooveX >= 2 && grooveX <= 4 && plateHash < 4) {
                    tone = Math.max(0, tone - 1);
                }

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 24: Spruce Log Top (32x32 amber-caramel conifer growth rings)
    // -------------------------------------------------------------------------
    private static void generateSpruceLogTop(byte[] tile) {
        final int[][] BARK = { {48, 32, 20}, {68, 46, 28}, {90, 62, 38} };
        final int[][] WOOD = {
            {116, 78, 42},  // 0: Dark conifer ring
            {138, 96, 54},  // 1: Caramel shadow
            {158, 112, 66}, // 2: Base amber spruce heartwood
            {180, 130, 80}, // 3: Light sapwood grain
            {196, 148, 96}  // 4: Warm amber ring edge
        };
        generateLogEndCap(tile, BARK, WOOD, 3, 12511);
    }

    // -------------------------------------------------------------------------
    // 26: Dark Oak Log Side (Broad rugged espresso-umber furrowed bark, readable in shade)
    // -------------------------------------------------------------------------
    private static void generateDarkOakLogSide(byte[] tile) {
        final int[][] PALETTE = {
            {38, 26, 18},   // 0: Deep furrow groove (lifted from near-black)
            {54, 38, 26},   // 1: Dark umber shadow
            {70, 50, 34},   // 2: Base rich espresso bark
            {86, 62, 44},   // 3: Weathered heavy ridge
            {102, 76, 54}   // 4: Soft ridge edge highlight
        };

        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int band = ay / 8;
                int wander = (hashWrap(ax / 8, band, 4, 13109) % 3) - 1;
                int col = wrap(ax + wander, 8);

                int tone = 2;
                if (col == 0 || (col == 7 && hashWrap(ax, ay / 3, ART_RES, 13127) % 3 != 0)) {
                    tone = 0; // Broad deep furrow
                } else if (col == 1) {
                    tone = 4; // Thick rounded furrow rim
                } else if (col == 2) {
                    tone = 3;
                } else if (col == 6) {
                    tone = 1;
                } else {
                    int n = smoothField(ax, ay, ART_RES, 13171);
                    if (n < 38) tone = 1;
                    else if (n > 62) tone = 3;
                }

                int[] rgb = PALETTE[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 27: Dark Oak Log Top (32x32 deep chestnut heartwood with espresso bark rim)
    // -------------------------------------------------------------------------
    private static void generateDarkOakLogTop(byte[] tile) {
        final int[][] BARK = { {38, 26, 18}, {54, 38, 26}, {72, 52, 36} };
        final int[][] WOOD = {
            {84, 56, 36},   // 0: Deep annual ring
            {104, 72, 46},  // 1: Umber heartwood shadow
            {124, 88, 56},  // 2: Base chestnut heartwood
            {142, 104, 68}, // 3: Muted sapwood grain
            {160, 120, 82}  // 4: Highlight ring edge
        };
        generateLogEndCap(tile, BARK, WOOD, 4, 13513);
    }

    // -------------------------------------------------------------------------
    // Leaf Canopy Generators (Unified 32x32 organic clusters — STRICT binary alpha 0 or 255)
    // -------------------------------------------------------------------------
    private static void generateLeafClusters(byte[] tile, int[][] palette, int cutoutThreshold, int seed, boolean diagonalNeedles) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int macro = smoothField(ax / 2, ay / 2, ART_RES / 2, seed);
                int medium = smoothField(ax, ay, ART_RES, seed + 19);
                int combined = (macro * 3 + medium * 2) / 5;

                int tone = 2;
                if (combined < 35) tone = 0;
                else if (combined < 45) tone = 1;
                else if (combined > 64) tone = 4;
                else if (combined > 55) tone = 3;

                if (diagonalNeedles) {
                    int needle = (ax + ay * 2) % 4;
                    if (needle == 0) tone = Math.min(4, tone + 1);
                    else if (needle == 2) tone = Math.max(0, tone - 1);
                } else {
                    // Rounded leaf-clump top-lit shading
                    if (ay % 4 == 3 && hashWrap(ax, ay, ART_RES, seed + 37) % 10 < 6) {
                        tone = Math.min(4, tone + 1);
                    } else if (ay % 4 == 0 && hashWrap(ax, ay, ART_RES, seed + 41) % 10 < 6) {
                        tone = Math.max(0, tone - 1);
                    }
                }

                int[] rgb = palette[tone];
                setArtTexel(tile, ax, ay, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Irregular jittered organic cutout apertures (no regular grid pattern)
        int targetHoles = Math.max(8, cutoutThreshold / 2);
        for (int i = 0; i < targetHoles; i++) {
            int cx = hash(i, 17, seed + 79) % ART_RES;
            int cy = hash(i, 43, seed + 97) % ART_RES;
            int shape = hash(i, 71, seed + 131) % 4;

            setArtTexel(tile, cx, cy, 0, 0, 0, 0);
            if (shape == 0) {
                setArtTexel(tile, cx + 1, cy, 0, 0, 0, 0);
                setArtTexel(tile, cx, cy + 1, 0, 0, 0, 0);
            } else if (shape == 1) {
                setArtTexel(tile, cx + 1, cy, 0, 0, 0, 0);
            } else if (shape == 2) {
                setArtTexel(tile, cx, cy + 1, 0, 0, 0, 0);
                setArtTexel(tile, cx + 1, cy + 1, 0, 0, 0, 0);
            } else {
                setArtTexel(tile, cx - 1, cy, 0, 0, 0, 0);
                setArtTexel(tile, cx, cy - 1, 0, 0, 0, 0);
            }
        }
    }

    // 9: Oak Leaves (Balanced woodland broadleaf foliage)
    private static void generateOakLeaves(byte[] tile) {
        final int[][] PALETTE = {
            {40, 84, 26},   // 0: Deep foliage shadow
            {54, 106, 34},  // 1: Dark leaf body
            {68, 128, 42},  // 2: Base woodland green
            {84, 150, 52},  // 3: Light leaf highlight
            {104, 170, 64}  // 4: Sunlit leaf tip
        };
        generateLeafClusters(tile, PALETTE, 56, 14107, false);
    }

    // 22: Birch Leaves (Airy luminous yellow-green fluttering broadleaf canopy)
    private static void generateBirchLeaves(byte[] tile) {
        final int[][] PALETTE = {
            {60, 94, 32},    // 0: Soft olive shadow
            {78, 126, 44},   // 1: Dark birch leaf
            {104, 160, 58},  // 2: Base warm birch green
            {130, 186, 74},  // 3: Sunlit yellow-green leaf
            {152, 208, 92}   // 4: Warm golden-green tip
        };
        generateLeafClusters(tile, PALETTE, 62, 14503, false);
    }

    // 25: Spruce Leaves (Cool blue-green coniferous evergreen needle sprays)
    private static void generateSpruceLeaves(byte[] tile) {
        final int[][] PALETTE = {
            {32, 60, 44},   // 0: Boreal pine shadow
            {42, 78, 56},   // 1: Dark needle cluster
            {56, 100, 72},  // 2: Base cool spruce blue-green
            {74, 124, 90},  // 3: Blue-green needle highlight
            {94, 146, 110}  // 4: Soft frosty needle tip
        };
        generateLeafClusters(tile, PALETTE, 44, 14923, true);
    }

    // 28: Dark Oak Leaves (Dense rich emerald understory canopy, shadows lifted for readability)
    private static void generateDarkOakLeaves(byte[] tile) {
        final int[][] PALETTE = {
            {28, 54, 22},   // 0: Deep forest canopy shadow
            {38, 72, 30},   // 1: Heavy dark foliage
            {52, 94, 40},   // 2: Rich dark emerald base
            {68, 116, 50},  // 3: Canopy midtone
            {84, 136, 62}   // 4: Canopy sunlit rim
        };
        generateLeafClusters(tile, PALETTE, 34, 15307, false);
    }

    // -------------------------------------------------------------------------
    // 11: Water (Cohesive 32x32 stylized azure water icon tile; world water uses optical shader)
    // -------------------------------------------------------------------------
    private static void generateWater(byte[] tile) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                double angX = (2.0 * Math.PI * ax) / ART_RES;
                double angY = (2.0 * Math.PI * ay) / ART_RES;
                double wave = Math.sin(angX * 2.0 + Math.cos(angY) * 0.8) * Math.cos(angY * 2.0);
                int r = Math.clamp((int) Math.round(36 + wave * 12), 0, 255);
                int g = Math.clamp((int) Math.round(112 + wave * 18), 0, 255);
                int b = Math.clamp((int) Math.round(202 + wave * 18), 0, 255);
                setArtTexel(tile, ax, ay, r, g, b, 212);
            }
        }
    }

    // -------------------------------------------------------------------------
    // V1 Ground Flora (Silhouettes preserved verbatim; greens harmonized with V2 Grass Top)
    // STRICT binary alpha 0 or 255
    // -------------------------------------------------------------------------

    // 12: Tall Grass
    private static void generateTallGrass(byte[] tile) {
        fillSolid(tile, 0, 0, 0, 0);

        int[] blades = {10, 18, 26, 34, 42, 50, 56};
        for (int bx : blades) {
            int h = 34 + (hash(bx, 19, 4848) % 22);
            int curve = (hash(bx, 23, 4949) % 3) - 1;

            for (int y = 0; y < h; y++) {
                int cx = bx + (int) (Math.sin(y * 0.08) * curve * 4.0);
                int r = 82, g = 140, b = 46;
                if (y > h - 5) {
                    r = 114; g = 174; b = 64;
                } else if (y < 9) {
                    r = 56; g = 104; b = 34;
                }

                setPixel(tile, cx, y, r, g, b, 255);
                setPixel(tile, cx + 1, y, (int) (r * 0.86), (int) (g * 0.86), (int) (b * 0.86), 255);
            }
        }
    }

    // 13: Poppy
    private static void generatePoppy(byte[] tile) {
        fillSolid(tile, 0, 0, 0, 0);

        for (int y = 0; y < 42; y++) {
            setPixel(tile, 31, y, 58, 120, 34, 255);
            setPixel(tile, 32, y, 76, 144, 44, 255);
        }

        int cx = 32, cy = 46;
        for (int dy = -9; dy <= 9; dy++) {
            for (int dx = -9; dx <= 9; dx++) {
                int distSq = dx * dx + dy * dy;
                if (distSq <= 64) {
                    int r, g, b;
                    if (distSq <= 8) {
                        r = 44; g = 28; b = 22;
                    } else if (dy > 2 && dx < 0) {
                        r = 230; g = 56; b = 50;
                    } else if (distSq >= 48) {
                        r = 174; g = 28; b = 26;
                    } else {
                        r = 208; g = 40; b = 38;
                    }
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 14: Dandelion
    private static void generateDandelion(byte[] tile) {
        fillSolid(tile, 0, 0, 0, 0);

        for (int y = 0; y < 36; y++) {
            setPixel(tile, 31, y, 58, 120, 34, 255);
            setPixel(tile, 32, y, 76, 144, 44, 255);
        }

        int cx = 32, cy = 40;
        for (int dy = -8; dy <= 8; dy++) {
            for (int dx = -8; dx <= 8; dx++) {
                int distSq = dx * dx + dy * dy;
                if (distSq <= 50) {
                    int r, g, b;
                    if (distSq <= 6) {
                        r = 238; g = 166; b = 26;
                    } else if (dy > 1) {
                        r = 248; g = 226; b = 54;
                    } else if (distSq >= 36) {
                        r = 210; g = 178; b = 24;
                    } else {
                        r = 238; g = 206; b = 36;
                    }
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 29: Fern
    private static void generateFern(byte[] tile) {
        fillSolid(tile, 0, 0, 0, 0);

        int[] baseOffsets = {24, 28, 32, 36, 40};
        int[] heights = {34, 46, 54, 44, 32};
        float[] lean = {-1.15f, -0.58f, 0.04f, 0.62f, 1.18f};

        for (int f = 0; f < baseOffsets.length; f++) {
            int bx = baseOffsets[f];
            int fh = heights[f];
            for (int y = 0; y < fh; y++) {
                float t = (float) y / (float) fh;
                int sx = bx + Math.round(lean[f] * t * t * 18.0f);
                int r = (y < 10) ? 48 : (y > fh - 6 ? 106 : 70);
                int g = (y < 10) ? 94 : (y > fh - 6 ? 168 : 132);
                int b = (y < 10) ? 32 : (y > fh - 6 ? 58 : 44);
                setPixel(tile, sx, y, r, g, b, 255);
                if (y < fh - 8) {
                    setPixel(tile, sx + 1, y, (int) (r * 0.86), (int) (g * 0.86), (int) (b * 0.86), 255);
                }

                if (y >= 6 && y < fh - 3 && (y % 4 == 0)) {
                    int span = Math.max(2, Math.round((1.0f - t * 0.82f) * 9.0f));
                    for (int side = -1; side <= 1; side += 2) {
                        for (int d = 1; d <= span; d++) {
                            int px = sx + side * d;
                            int py = y + d / 3;
                            boolean tip = (d >= span - 1);
                            int lr = tip ? 110 : (d <= 2 ? 58 : 80);
                            int lg = tip ? 172 : (d <= 2 ? 110 : 146);
                            int lb = tip ? 60 : (d <= 2 ? 36 : 48);
                            setPixel(tile, px, py, lr, lg, lb, 255);
                            if (d < span - 1) {
                                setPixel(tile, px, py - 1, (int) (lr * 0.80), (int) (lg * 0.82), (int) (lb * 0.80), 255);
                            }
                        }
                    }
                }
            }
        }
    }

    // 30: Cornflower
    private static void generateCornflower(byte[] tile) {
        fillSolid(tile, 0, 0, 0, 0);

        drawFlowerStem(tile, 27, 42, -0.14f, 58, 122, 34);
        drawFlowerStem(tile, 36, 34, 0.16f, 64, 130, 38);
        drawBasalLeaf(tile, 26, 4, -1, 12);
        drawBasalLeaf(tile, 37, 5, 1, 11);

        drawCornflowerHead(tile, 22, 43, 8);
        drawCornflowerHead(tile, 41, 35, 7);
    }

    private static void drawCornflowerHead(byte[] tile, int cx, int cy, int radius) {
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                double dist = Math.hypot(dx, dy);
                double angle = Math.atan2(dy, dx);
                double petalWave = Math.cos(angle * 7.0);
                double maxR = radius * (0.68 + 0.30 * petalWave);
                if (dist <= maxR) {
                    int r, g, b;
                    if (dist <= radius * 0.28) {
                        r = 28; g = 38; b = 112;
                    } else if (dist >= maxR - 1.5) {
                        r = 46; g = 78; b = 192;
                    } else if (dy > 0 && dx < 2) {
                        r = 118; g = 152; b = 242;
                    } else {
                        r = 74; g = 112; b = 224;
                    }
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 31: Oxeye Daisy
    private static void generateOxeyeDaisy(byte[] tile) {
        fillSolid(tile, 0, 0, 0, 0);

        drawFlowerStem(tile, 32, 40, -0.05f, 58, 124, 34);
        drawFlowerStem(tile, 24, 28, -0.22f, 64, 132, 38);
        drawBasalLeaf(tile, 33, 5, 1, 13);
        drawBasalLeaf(tile, 23, 3, -1, 10);

        drawDaisyHead(tile, 31, 43, 10);
        drawDaisyHead(tile, 19, 30, 6);
    }

    private static void drawDaisyHead(byte[] tile, int cx, int cy, int radius) {
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                double dist = Math.hypot(dx, dy);
                double angle = Math.atan2(dy, dx);
                double maxR = radius * (0.64 + 0.34 * Math.abs(Math.cos(angle * 4.5)));
                if (dist <= radius * 0.34) {
                    int r = (dy > 0) ? 242 : 214;
                    int g = (dy > 0) ? 192 : 154;
                    int b = (dy > 0) ? 46 : 26;
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                } else if (dist <= maxR) {
                    boolean edge = dist >= maxR - 1.2 || dy < -1;
                    int r = edge ? 210 : 238;
                    int g = edge ? 212 : 238;
                    int b = edge ? 204 : 230;
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 32: Dead Bush
    private static void generateDeadBush(byte[] tile) {
        fillSolid(tile, 0, 0, 0, 0);

        int[][] branches = {
            {31, 0, 14, 34, 2},
            {32, 0, 22, 48, 2},
            {31, 0, 34, 52, 2},
            {33, 0, 48, 40, 2},
            {33, 0, 54, 24, 2},
            {23, 24, 10, 40, 1},
            {28, 30, 18, 46, 1},
            {38, 22, 52, 34, 1},
            {35, 34, 46, 52, 1},
            {30, 18, 20, 30, 1}
        };

        for (int[] br : branches) {
            int x0 = br[0], y0 = br[1], x1 = br[2], y1 = br[3], thick = br[4];
            int steps = Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0));
            for (int s = 0; s <= steps; s++) {
                float t = (steps == 0) ? 0.0f : (float) s / (float) steps;
                int wob = (int) Math.round(Math.sin(t * Math.PI * 2.0 + x1) * 1.4);
                int px = Math.round(x0 + (x1 - x0) * t) + wob;
                int py = Math.round(y0 + (y1 - y0) * t);
                int shade = hash(px, py, 9191) % 3;
                int r = (shade == 0) ? 114 : (shade == 1 ? 136 : 156);
                int g = (shade == 0) ? 76 : (shade == 1 ? 94 : 112);
                int b = (shade == 0) ? 44 : (shade == 1 ? 54 : 66);
                setPixel(tile, px, py, r, g, b, 255);
                if (thick > 1 && t < 0.72f) {
                    setPixel(tile, px + 1, py, (int) (r * 0.80), (int) (g * 0.80), (int) (b * 0.80), 255);
                }
            }
        }
    }

    private static void drawFlowerStem(byte[] tile, int baseX, int height, float curve, int r0, int g0, int b0) {
        for (int y = 0; y <= height; y++) {
            float t = (float) y / Math.max(1, height);
            int sx = baseX + Math.round(curve * t * t * height);
            int r = (y < 6) ? (int) (r0 * 0.82) : r0;
            int g = (y < 6) ? (int) (g0 * 0.82) : g0;
            int b = (y < 6) ? (int) (b0 * 0.82) : b0;
            setPixel(tile, sx, y, r, g, b, 255);
            setPixel(tile, sx + 1, y, Math.min(255, r + 14), Math.min(255, g + 18), Math.min(255, b + 8), 255);
        }
    }

    private static void drawBasalLeaf(byte[] tile, int baseX, int baseY, int dir, int length) {
        for (int i = 0; i < length; i++) {
            int px = baseX + dir * i;
            int py = baseY + i + (i > length / 2 ? -1 : 0);
            int r = (i > length - 3) ? 98 : 66;
            int g = (i > length - 3) ? 162 : 130;
            int b = (i > length - 3) ? 50 : 38;
            setPixel(tile, px, py, r, g, b, 255);
            setPixel(tile, px, py + 1, Math.min(255, r + 10), Math.min(255, g + 14), Math.min(255, b + 6), 255);
        }
    }

    // -------------------------------------------------------------------------
    // E3 Ecological Terrain Blocks (slots 33..36, unified 32x32 seamless art)
    // -------------------------------------------------------------------------

    /**
     * Slot 33 — Crisp powdery alpine snow (cool off-white, B >= G >= R so green-mask == 0).
     */
    private static void generateSnow(byte[] tile) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int drift = smoothField(ax, ay, ART_RES, 13001);
                int grain = hashWrap(ax, ay, ART_RES, 13007) % 100;
                int sparkle = (grain > 95) ? 6 : 0;
                int wave = (int) Math.round(Math.sin((ax + ay * 0.4) * (Math.PI * 2.0 / ART_RES)) * 3.0);
                int shade = (drift - 50) / 7 + wave + sparkle;
                int r = Math.clamp(234 + shade, 214, 248);
                int g = Math.clamp(240 + shade, 222, 252);
                int b = Math.clamp(247 + shade, 232, 255);
                setArtTexel(tile, ax, ay, r, g, b, 255);
            }
        }
    }

    /**
     * Slot 34 — Solid glacial packed ice (faceted frost planes, B > G > R so green-mask == 0).
     */
    private static void generatePackedIce(byte[] tile) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int facet = smoothField(ax, ay, ART_RES, 14009);
                int broad = smoothField(ax / 2, ay / 2, ART_RES / 2, 14011);
                int vein = Math.abs(wrap(ax + ay * 2, ART_RES) - ART_RES / 2);
                int streak = (vein <= 1 && (hashWrap(ax, ay, ART_RES, 14029) % 5) < 3) ? 16 : 0;
                int fracture = (Math.abs((ax * 3 - ay * 2) % ART_RES - 12) == 0 && (facet > 52)) ? -14 : 0;
                int delta = (facet - 50) / 4 + (broad - 50) / 5 + streak + fracture;
                int r = Math.clamp(138 + delta, 108, 196);
                int g = Math.clamp(186 + delta, 152, 228);
                int b = Math.clamp(224 + delta, 192, 250);
                setArtTexel(tile, ax, ay, r, g, b, 255);
            }
        }
    }

    /**
     * Slot 35 — Damp highland moss & peat ground cover (organic soft tufts, harmonizes with biome tint).
     */
    private static void generateMossBlock(byte[] tile) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int tuft = smoothField(ax, ay, ART_RES, 15013);
                int clump = smoothField(ax / 2, ay / 2, ART_RES / 2, 15017);
                int fine = hashWrap(ax, ay, ART_RES, 15031) % 100;
                int shade = (tuft - 50) / 4 + (clump - 50) / 4 + ((fine > 82) ? 8 : (fine < 14 ? -8 : 0));
                int r = Math.clamp(92 + shade, 64, 128);
                int g = Math.clamp(126 + (int) (shade * 1.15), 90, 166);
                int b = Math.clamp(68 + (int) (shade * 0.7), 44, 100);
                setArtTexel(tile, ax, ay, r, g, b, 255);
            }
        }
    }

    /**
     * Slot 36 — Rocky coarse dirt scree/talus soil (dry earth + grey pebbles, R > G > B so green-mask == 0).
     */
    private static void generateCoarseDirt(byte[] tile) {
        for (int ay = 0; ay < ART_RES; ay++) {
            for (int ax = 0; ax < ART_RES; ax++) {
                int base = smoothField(ax, ay, ART_RES, 16001);
                int h = hashWrap(ax, ay, ART_RES, 16007) % 100;
                int shade = (base - 50) / 4;
                if (h > 84) {
                    // Embedded pale-neutral stone grit/pebble
                    int p = 112 + (h - 84) * 2 + shade / 2;
                    setArtTexel(tile, ax, ay, p, p - 2, p - 4, 255);
                } else if (h < 12) {
                    // Darker dry clod recess
                    setArtTexel(tile, ax, ay, Math.clamp(86 + shade, 64, 110),
                        Math.clamp(64 + shade, 48, 86), Math.clamp(46 + shade, 32, 68), 255);
                } else {
                    setArtTexel(tile, ax, ay, Math.clamp(124 + shade, 96, 152),
                        Math.clamp(94 + shade, 70, 122), Math.clamp(68 + shade, 48, 96), 255);
                }
            }
        }
    }
}

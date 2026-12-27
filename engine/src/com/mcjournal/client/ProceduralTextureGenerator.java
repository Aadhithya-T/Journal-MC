package com.mcjournal.client;

import java.nio.ByteBuffer;
import java.util.Random;

public class ProceduralTextureGenerator {
    public static final int TILE_SIZE = 64;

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
        Random rand = new Random(slot * 31337L + 42L);

        switch (slot) {
            case 0 -> generateGrassTop(tile, rand);
            case 1 -> generateGrassSide(tile, rand);
            case 2 -> generateDirt(tile, rand);
            case 3 -> generateStone(tile, rand);
            case 4 -> generateCobblestone(tile, rand);
            case 5 -> generateSand(tile, rand);
            case 6 -> generateBedrock(tile, rand);
            case 7 -> generateOakLogSide(tile, rand);
            case 8 -> generateOakLogTop(tile, rand);
            case 9 -> generateOakLeaves(tile, rand);
            case 11 -> generateWater(tile, rand);
            case 12 -> generateTallGrass(tile, rand);
            case 13 -> generatePoppy(tile, rand);
            case 14 -> generateDandelion(tile, rand);
            case 15 -> generateBirchLogSide(tile, rand);
            case 19 -> generateGravel(tile, rand);
            case 20 -> generateAndesite(tile, rand);
            case 21 -> generateDiorite(tile, rand);
            case 22 -> generateBirchLeaves(tile, rand);
            case 23 -> generateSpruceLogSide(tile, rand);
            case 24 -> generateSpruceLogTop(tile, rand);
            case 25 -> generateSpruceLeaves(tile, rand);
            case 26 -> generateDarkOakLogSide(tile, rand);
            case 27 -> generateDarkOakLogTop(tile, rand);
            case 28 -> generateDarkOakLeaves(tile, rand);
            case 29 -> generateFern(tile, rand);
            case 30 -> generateCornflower(tile, rand);
            case 31 -> generateOxeyeDaisy(tile, rand);
            case 32 -> generateDeadBush(tile, rand);
            default -> fillSolid(tile, 0, 0, 0, 0);
        }

        return tile;
    }

    // Deterministic bit-permutation hash function (integer pixel coordinates)
    private static int hash(int x, int y, int seed) {
        int h = (x & 0x3F) * 374761393 + (y & 0x3F) * 668265263 + seed;
        h = (h ^ (h >> 13)) * 1274126177;
        return (h ^ (h >> 16)) & 0x7FFFFFFF;
    }

    // 0: Grass Top (Authentic Minecraft-style lush meadow green with clustered micro-blades)
    private static void generateGrassTop(byte[] tile, Random rand) {
        // Base 5-color calibrated meadow pixel-art palette (sRGB) — softened sage-emerald harmony
        final int[][] PALETTE = {
            {58, 108, 34},  // 0: Deep blade shadow
            {70, 126, 40},  // 1: Dark green
            {84, 142, 46},  // 2: Base meadow green
            {98, 158, 54},  // 3: Fresh green highlight
            {112, 174, 64}  // 4: Bright leaf tip highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Macro-level tone cluster (4x4 block scale)
                int macro = (hash(bx, by, 101) % 100);
                int baseTone = 2;
                if (macro < 22) baseTone = 1;
                else if (macro > 78) baseTone = 3;

                // Micro-level pixel variation (1x1 & 2x2 texels)
                int micro = (hash(x, y, 202) % 100);
                int tone = baseTone;
                if (micro < 18) {
                    tone = Math.max(0, baseTone - 1);
                } else if (micro > 82) {
                    tone = Math.min(4, baseTone + 1);
                }

                // Fine blade highlights
                if ((x % 4 == 1 || x % 4 == 2) && (y % 4 == 1) && ((hash(x, y, 303) % 10) < 4)) {
                    tone = Math.min(4, tone + 1);
                }
                // Fine blade shadows
                if ((x % 4 == 0 || x % 4 == 3) && (y % 4 == 3) && ((hash(x, y, 404) % 10) < 3)) {
                    tone = Math.max(0, tone - 1);
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Scatter organic micro-blade clusters (2x2 to 2x3 blade tufts)
        for (int i = 0; i < 48; i++) {
            int cx = (hash(i, 17, 505) % (TILE_SIZE - 3));
            int cy = (hash(i, 31, 606) % (TILE_SIZE - 3));
            int type = hash(i, 43, 707) % 3;

            if (type == 0) {
                // Light blade tuft
                setPixel(tile, cx, cy, 98, 158, 54, 255);
                setPixel(tile, cx + 1, cy, 112, 174, 64, 255);
                setPixel(tile, cx, cy + 1, 84, 142, 46, 255);
                setPixel(tile, cx, cy - 1, 58, 108, 34, 255);
            } else if (type == 1) {
                // Dark shadow tuft
                setPixel(tile, cx, cy, 70, 126, 40, 255);
                setPixel(tile, cx + 1, cy, 58, 108, 34, 255);
                setPixel(tile, cx, cy + 1, 58, 108, 34, 255);
            }
        }
    }

    // 1: Grass Side (Rich earthen soil with organic, irregular drooping grass fringe)
    private static void generateGrassSide(byte[] tile, Random rand) {
        // 1. Fill entire block with calibrated dirt
        generateDirt(tile, rand);

        // 2. Overlay authentic pixel-art grass fringe along the top (y increases upward in texture)
        // Upper 4 pixels are solid grass top
        for (int y = TILE_SIZE - 4; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int tone = 2 + ((hash(x, y, 808) % 100) > 65 ? 1 : 0) - ((hash(x, y, 809) % 100) > 75 ? 1 : 0);
                tone = Math.clamp(tone, 0, 4);
                final int[][] GRASS_PALETTE = {
                    {58, 108, 34}, {70, 126, 40}, {84, 142, 46}, {98, 158, 54}, {112, 174, 64}
                };
                int[] rgb = GRASS_PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Jagged, organic hanging grass roots & blade drips
        for (int x = 0; x < TILE_SIZE; x++) {
            // Irregular hanging blade depth (4 to 22 pixels down from top)
            int bx = x / 4;
            int macroHang = 8 + (hash(bx, 7, 909) % 10);
            int microHang = (hash(x, 13, 1010) % 5) - 2;
            int hangDepth = Math.clamp(macroHang + microHang, 5, 20);

            // Periodic longer blade tips
            if ((x % 8 == 2 || x % 8 == 6) && ((hash(x, 29, 1111) % 10) < 7)) {
                hangDepth += 4;
            }

            for (int d = 4; d <= hangDepth; d++) {
                int py = TILE_SIZE - 1 - d;
                if (py < 0) continue;

                // Color grading down the blade: brighter top, darker tip/shadow
                int r = 84, g = 142, b = 46;
                if (d == hangDepth) {
                    // Blade root tip / shadow
                    r = 52; g = 96; b = 30;
                } else if (d == hangDepth - 1) {
                    r = 70; g = 126; b = 40;
                } else if (d < 8 && (x % 2 == 0)) {
                    r = 98; g = 158; b = 54;
                }

                setPixel(tile, x, py, r, g, b, 255);

                // Subtle contact shadow underneath the grass blade onto the dirt below
                if (d == hangDepth && py > 0) {
                    int underY = py - 1;
                    int curR = tile[(underY * TILE_SIZE + x) * 4] & 0xFF;
                    int curG = tile[(underY * TILE_SIZE + x) * 4 + 1] & 0xFF;
                    int curB = tile[(underY * TILE_SIZE + x) * 4 + 2] & 0xFF;
                    setPixel(tile, x, underY, (int)(curR * 0.72), (int)(curG * 0.72), (int)(curB * 0.72), 255);
                }
            }
        }
    }

    // 2: Dirt (Rich warm earthen soil with clustered loam patches and embedded pebbles)
    private static void generateDirt(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {82, 56, 36},   // 0: Deep loam shadow
            {104, 72, 46},  // 1: Dark brown
            {126, 90, 58},  // 2: Base warm cocoa soil
            {146, 108, 72}, // 3: Light ochre soil grain
            {164, 126, 88}  // 4: Embedded pebble highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Macro soil variation (4x4 texels)
                int macro = hash(bx, by, 1212) % 100;
                int baseTone = 2;
                if (macro < 25) baseTone = 1;
                else if (macro > 75) baseTone = 3;

                // Micro soil granularity
                int micro = hash(x, y, 1313) % 100;
                int tone = baseTone;
                if (micro < 20) tone = Math.max(0, baseTone - 1);
                else if (micro > 80) tone = Math.min(3, baseTone + 1);

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Scatter structured pebble and stone clusters (2x2 and 3x2 pebble shapes)
        for (int p = 0; p < 28; p++) {
            int px = hash(p, 19, 1414) % (TILE_SIZE - 4);
            int py = hash(p, 41, 1515) % (TILE_SIZE - 4);
            int pType = hash(p, 59, 1616) % 3;

            if (pType == 0) {
                // 2x2 rounded pebble
                setPixel(tile, px, py + 1, 164, 126, 88, 255);     // Top-left highlight
                setPixel(tile, px + 1, py + 1, 146, 108, 72, 255); // Top-right
                setPixel(tile, px, py, 126, 90, 58, 255);          // Bottom-left
                setPixel(tile, px + 1, py, 82, 56, 36, 255);       // Bottom-right shadow
            } else if (pType == 1) {
                // 3x2 small flat stone
                setPixel(tile, px, py + 1, 146, 108, 72, 255);
                setPixel(tile, px + 1, py + 1, 164, 126, 88, 255);
                setPixel(tile, px + 2, py + 1, 146, 108, 72, 255);
                setPixel(tile, px, py, 104, 72, 46, 255);
                setPixel(tile, px + 1, py, 82, 56, 36, 255);
                setPixel(tile, px + 2, py, 82, 56, 36, 255);
            } else {
                // Dark humus pit
                setPixel(tile, px, py, 82, 56, 36, 255);
                setPixel(tile, px + 1, py, 82, 56, 36, 255);
                setPixel(tile, px, py + 1, 104, 72, 46, 255);
            }
        }
    }

    // 3: Stone (Authentic monolithic rock mantle: 16x16 pixel-art macro texels, uniform 4x4 clusters, no sub-pixel noise)
    private static void generateStone(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {106, 106, 106}, // 0: Deep fissure shadow (#6a6a6a)
            {116, 116, 116}, // 1: Dark rock body (#747474)
            {125, 125, 125}, // 2: Standard neutral stone base (#7d7d7d)
            {135, 135, 135}, // 3: Light rock facet (#878787)
            {146, 146, 146}  // 4: Subtle quartz highlight (#929292)
        };

        for (int by = 0; by < 16; by++) {
            for (int bx = 0; bx < 16; bx++) {
                // 1. Toroidally-wrapped smooth clustering (16x16 macro texels)
                long hCenter = (long) hash(bx, by, 5151);
                long hLeft   = (long) hash((bx + 15) % 16, by, 5151);
                long hRight  = (long) hash((bx + 1) % 16, by, 5151);
                long hDown   = (long) hash(bx, (by + 15) % 16, 5151);
                long hUp     = (long) hash(bx, (by + 1) % 16, 5151);
                int smooth   = (int) (((hCenter * 2 + hLeft + hRight + hDown + hUp) / 6) % 100);

                int tone = 2; // Standard neutral stone base
                if (smooth < 26) {
                    tone = 1;
                } else if (smooth > 74) {
                    tone = 3;
                }

                // 2. Subtle horizontal strata bedding (toroidally continuous)
                int strata = hash((bx / 2) * 2, by, 6262) % 100;
                if (strata < 16) {
                    tone = Math.max(0, tone - 1);
                } else if (strata > 84) {
                    tone = Math.min(4, tone + 1);
                }

                // 3. Rare organic mineral flecks
                int fleck = hash(bx, by, 7373) % 100;
                if (fleck < 4) {
                    tone = 0;
                } else if (fleck > 95) {
                    tone = 4;
                }

                // 4. Fill uniform 4x4 texel footprint (NO sub-pixel noise to prevent gravel effect)
                int[] rgb = PALETTE[tone];
                for (int dy = 0; dy < 4; dy++) {
                    for (int dx = 0; dx < 4; dx++) {
                        setPixel(tile, bx * 4 + dx, by * 4 + dy, rgb[0], rgb[1], rgb[2], 255);
                    }
                }
            }
        }
    }

    // 4: Cobblestone (Authentic chunky interlocking cobblestones with 3D directional bevels and 1-texel crevice seams)
    private static final String[] COBBLESTONE_PIXEL_ART = {
        "M M S D # H L M M S D # H L M S", // 0
        "S D D D # H L L M S D # H L L M", // 1
        "D D # # # H L M S D D # # M S D", // 2
        "# # H L M M S D # # H L M M S #", // 3
        "S D # H L M M S D # H L M M S D", // 4
        "D # H L L M S D D # H L L M S D", // 5
        "# # H L M S D D # # H L M S D D", // 6
        "H L M S D # # # H L M S D D # #", // 7
        "L M M S D # H L M M S S D # H L", // 8
        "M M S D D # H L L M M S D # H L", // 9
        "S D D # # # H L M S D D D # M S", // 10
        "# # # H L M M S D # # # H L M M", // 11
        "M S D # H L M M S D # H L M S D", // 12
        "S D D # H L L M S D # H L L M S", // 13
        "D # # # H L M S D D # # M S D D", // 14
        "# H L M M S D # # H L M M S D #"  // 15
    };

    private static void generateCobblestone(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {66, 66, 66},   // '#': Mortar crevice seam
            {82, 82, 82},   // 'D': Shaded stone rim / bevel
            {100, 100, 100}, // 'S': Lower stone face
            {118, 118, 118}, // 'M': Midtone stone body
            {136, 136, 136}, // 'L': Upper stone face
            {154, 154, 154}  // 'H': Top-left sunlit highlight rim
        };

        int scale = TILE_SIZE / 16; // 64 / 16 = 4x pixel scaling
        for (int by = 0; by < 16; by++) {
            String row = COBBLESTONE_PIXEL_ART[by].replace(" ", "");
            for (int bx = 0; bx < 16; bx++) {
                char c = row.charAt(bx);
                int[] rgb = switch (c) {
                    case '#' -> PALETTE[0];
                    case 'D' -> PALETTE[1];
                    case 'S' -> PALETTE[2];
                    case 'M' -> PALETTE[3];
                    case 'L' -> PALETTE[4];
                    case 'H' -> PALETTE[5];
                    default  -> PALETTE[3];
                };

                for (int dy = 0; dy < scale; dy++) {
                    for (int dx = 0; dx < scale; dx++) {
                        setPixel(tile, bx * scale + dx, by * scale + dy, rgb[0], rgb[1], rgb[2], 255);
                    }
                }
            }
        }
    }

    // 5: Sand (Pale warm beige sand with interlocking grains and sandstone specks)
    private static void generateSand(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {198, 176, 126}, // 0: Warm sandstone grain / dune shadow
            {214, 192, 140}, // 1: Golden tan sand
            {228, 208, 154}, // 2: Base warm coastal buff sand
            {240, 222, 170}, // 3: Light sunlit cream sand
            {249, 235, 188}  // 4: Silica highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Macro dune drift variation (4x4 texels)
                int macro = hash(bx, by, 2424) % 100;
                int baseTone = 2;
                if (macro < 22) baseTone = 1;
                else if (macro > 78) baseTone = 3;

                // Micro sand grain granularity (interlocking 1x1 & 2x1 grains)
                int micro = hash(x, y, 2525) % 100;
                int tone = baseTone;
                if (micro < 22) tone = Math.max(0, baseTone - 1);
                else if (micro > 78) tone = Math.min(4, baseTone + 1);

                // Subtle wind-drift banding (soft diagonal ripples)
                if ((x * 2 + y) % 12 == 0 && (hash(x, y, 2626) % 10 < 6)) {
                    tone = Math.min(4, tone + 1);
                } else if ((x * 2 + y) % 12 == 1 && (hash(x, y, 2727) % 10 < 5)) {
                    tone = Math.max(0, tone - 1);
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Scatter sparse dark sandstone specks & bright silica grains
        for (int s = 0; s < 32; s++) {
            int sx = hash(s, 11, 2828) % (TILE_SIZE - 2);
            int sy = hash(s, 29, 2929) % (TILE_SIZE - 2);
            int sType = hash(s, 37, 3030) % 2;

            if (sType == 0) {
                // Bright silica fleck
                setPixel(tile, sx, sy, 249, 235, 188, 255);
                setPixel(tile, sx + 1, sy, 240, 222, 170, 255);
            } else {
                // Dark sandstone grain
                setPixel(tile, sx, sy, 198, 176, 126, 255);
                setPixel(tile, sx, sy + 1, 214, 192, 140, 255);
            }
        }
    }

    // 6: Bedrock (Dense volcanic basalt fractures and dark crystalline obsidian)
    private static void generateBedrock(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {16, 16, 18},   // 0: Void black crevice
            {32, 32, 36},   // 1: Deep charcoal
            {52, 52, 58},   // 2: Dark basalt
            {74, 74, 82},   // 3: Obsidian gray
            {102, 102, 114} // 4: Ash highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Multi-frequency macro volcanic structure
                int macro = hash(bx, by, 3333) % 100;
                int baseTone = 1;
                if (macro < 28) baseTone = 0;
                else if (macro > 72) baseTone = 2;

                // Micro basalt texture
                int micro = hash(x, y, 3434) % 100;
                int tone = baseTone;
                if (micro < 18) tone = Math.max(0, baseTone - 1);
                else if (micro > 80) tone = Math.min(4, baseTone + 1);

                // Jagged obsidian fracture fissures
                if ((x * 3 + y * 2) % 14 == 0 && (hash(x, y, 3535) % 10 < 8)) {
                    tone = 0; // Void crack
                } else if ((x * 3 + y * 2) % 14 == 1 && (hash(x, y, 3636) % 10 < 7)) {
                    tone = Math.min(4, tone + 2); // Bright fracture rim
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // 7: Oak Log Side (Vertical fibrous tree bark with crevice lines and natural ridges)
    private static void generateOakLogSide(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {52, 36, 20},   // 0: Deep bark fissure
            {68, 49, 28},   // 1: Dark bark shadow
            {88, 65, 38},   // 2: Base warm oak bark
            {108, 82, 48},  // 3: Light bark ridge
            {124, 96, 58}   // 4: Soft sunlit bark highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                // Organic vertical bark plates with subtle staggered wander (reduces rigid stripe cadence)
                int wander = (hash(y / 5, x / 16, 3737) % 3) - 1;
                int barkCol = (x + wander + TILE_SIZE) % 16;

                int tone = 2; // Base bark

                if (barkCol == 0 || (barkCol == 8 && (hash(x / 8, y / 12, 3741) % 10 < 8))) {
                    tone = 0; // Bark fissure groove
                } else if (barkCol == 1 || barkCol == 9) {
                    tone = (hash(x, y / 4, 3742) % 10 < 7) ? 3 : 4; // Softer illuminated ridge
                } else if (barkCol == 2 || barkCol == 10) {
                    tone = 3; // Light bark
                } else if (barkCol == 7 || barkCol == 15) {
                    tone = 1; // Shaded side of bark strip
                } else {
                    int grain = hash(x, y, 3838) % 100;
                    if (grain < 24) tone = 1;
                    else if (grain > 76) tone = 3;
                }

                // Subtle organic bark knot dimple (avoids repeating bright dot artifacts)
                if ((y >= 20 && y <= 23 && x >= 22 && x <= 25) || (y >= 46 && y <= 49 && x >= 44 && x <= 47)) {
                    boolean core = (y == 21 || y == 22) && (x == 23 || x == 24)
                                || (y == 47 || y == 48) && (x == 45 || x == 46);
                    tone = core ? 0 : 1;
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // 8: Oak Log Top (Concentric annual growth rings with bark rim & heartwood core)
    private static void generateOakLogTop(byte[] tile, Random rand) {
        int cx = TILE_SIZE / 2;
        int cy = TILE_SIZE / 2;

        final int[][] WOOD_PALETTE = {
            {138, 108, 64}, // 0: Dark growth ring
            {162, 130, 80}, // 1: Heartwood shadow
            {182, 148, 94}, // 2: Base sapwood
            {200, 166, 110},// 3: Light wood grain
            {216, 182, 124} // 4: Cream ring highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int dx = x - cx;
                int dy = y - cy;
                double dist = Math.sqrt(dx * dx + dy * dy);

                if (dist >= 27.5) {
                    // Outer bark ring
                    int bTone = (hash(x, y, 3939) % 100 < 35) ? 0 : 2;
                    int[] bRgb = (bTone == 0) ? new int[]{54, 38, 20} : new int[]{96, 72, 40};
                    setPixel(tile, x, y, bRgb[0], bRgb[1], bRgb[2], 255);
                } else if (dist >= 25.5) {
                    // Bark/wood inner boundary shadow
                    setPixel(tile, x, y, 74, 54, 28, 255);
                } else {
                    // Concentric growth rings
                    int ringVal = (int)(dist + (hash(dx / 4, dy / 4, 4040) % 3) * 0.5);
                    int tone = 2; // Base sapwood

                    if (ringVal % 5 == 0) {
                        tone = 0; // Dark annual ring
                    } else if (ringVal % 5 == 1) {
                        tone = 4; // Bright annual ring edge
                    } else if (dist < 4.0) {
                        tone = 1; // Pith heartwood core
                    } else {
                        int grain = hash(x, y, 4141) % 100;
                        if (grain < 20) tone = 1;
                        else if (grain > 80) tone = 3;
                    }

                    // Radial wood grain rays
                    double angle = Math.atan2(dy, dx);
                    if (Math.abs(Math.sin(angle * 12.0)) > 0.92 && hash(x, y, 4242) % 10 < 6) {
                        tone = Math.max(0, tone - 1);
                    }

                    int[] rgb = WOOD_PALETTE[tone];
                    setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
                }
            }
        }
    }

    // 9: Oak Leaves (Volumetric clustered foliage with organic leaf cutouts - STRICT alpha 0 or 255)
    private static void generateOakLeaves(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {36, 78, 24},   // 0: Deep foliage shadow
            {48, 100, 30},  // 1: Dark leaf
            {62, 124, 38},  // 2: Base woodland green
            {80, 148, 48},  // 3: Light leaf highlight
            {100, 170, 60}  // 4: Sunlit leaf tip
        };

        // 1. Base solid lush leaf clusters (NO 4x4 rectangular grid banding)
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Clustered leaf clump tone
                int clump = hash(bx, by, 4343) % 100;
                int baseTone = 2;
                if (clump < 25) baseTone = 1;
                else if (clump > 75) baseTone = 3;

                // Micro leaf blade structure
                int micro = hash(x, y, 4444) % 100;
                int tone = baseTone;
                if (micro < 20) tone = Math.max(0, baseTone - 1);
                else if (micro > 80) tone = Math.min(4, baseTone + 1);

                // Leaf clump 3D shading: top of clump gets highlight, bottom gets shadow
                if (y % 4 == 3 && (hash(x, y, 4545) % 10 < 7)) {
                    tone = Math.min(4, tone + 1);
                } else if (y % 4 == 0 && (hash(x, y, 4646) % 10 < 6)) {
                    tone = Math.max(0, tone - 1);
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // 2. Carve organic, scattered leaf cutouts (approx 12% transparent holes with STRICT alpha 0)
        for (int by = 0; by < 16; by++) {
            for (int bx = 0; bx < 16; bx++) {
                int holeHash = hash(bx, by, 4747) % 100;
                if (holeHash < 16) {
                    int holeW = 2 + (holeHash % 2);
                    int holeH = 2 + ((holeHash / 2) % 2);
                    for (int dy = 0; dy < holeH; dy++) {
                        for (int dx = 0; dx < holeW; dx++) {
                            int px = (bx * 4 + dx) % TILE_SIZE;
                            int py = (by * 4 + dy) % TILE_SIZE;
                            setPixel(tile, px, py, 0, 0, 0, 0); // Strict binary alpha 0
                        }
                    }
                }
            }
        }
    }

    // 11: Water (Vibrant crystalline animated base)
    private static void generateWater(byte[] tile, Random rand) {
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int wave = (int) (Math.sin(x * 0.25) * Math.cos(y * 0.25) * 8.0);
                int r = Math.clamp(32 + wave / 2, 0, 255);
                int g = Math.clamp(102 + wave, 0, 255);
                int b = Math.clamp(204 + wave, 0, 255);
                setPixel(tile, x, y, r, g, b, 210);
            }
        }
    }

    // 12: Tall Grass (Authentic pixel-art wild grass stems - STRICT alpha 0 or 255)
    private static void generateTallGrass(byte[] tile, Random rand) {
        fillSolid(tile, 0, 0, 0, 0);

        int[] blades = {10, 18, 26, 34, 42, 50, 56};
        for (int bx : blades) {
            int h = 34 + (hash(bx, 19, 4848) % 22);
            int curve = (hash(bx, 23, 4949) % 3) - 1;

            for (int y = 0; y < h; y++) {
                int cx = bx + (int)(Math.sin(y * 0.08) * curve * 4.0);
                int r = 78, g = 144, b = 46;
                if (y > h - 4) {
                    // Bright tip
                    r = 108; g = 176; b = 62;
                } else if (y < 8) {
                    // Dark base
                    r = 54; g = 108; b = 32;
                }

                setPixel(tile, cx, y, r, g, b, 255);
                setPixel(tile, cx + 1, y, (int)(r * 0.85), (int)(g * 0.85), (int)(b * 0.85), 255);
            }
        }
    }

    // 13: Poppy (Authentic Minecraft red flower - STRICT alpha 0 or 255)
    private static void generatePoppy(byte[] tile, Random rand) {
        fillSolid(tile, 0, 0, 0, 0);

        // Green stem
        for (int y = 0; y < 42; y++) {
            setPixel(tile, 31, y, 58, 124, 32, 255);
            setPixel(tile, 32, y, 76, 148, 42, 255);
        }

        // Red poppy flower head
        int cx = 32, cy = 46;
        for (int dy = -9; dy <= 9; dy++) {
            for (int dx = -9; dx <= 9; dx++) {
                int distSq = dx * dx + dy * dy;
                if (distSq <= 64) {
                    int r, g, b;
                    if (distSq <= 8) {
                        // Dark flower center
                        r = 44; g = 28; b = 22;
                    } else if (dy > 2 && dx < 0) {
                        // Lit top petal
                        r = 236; g = 48; b = 48;
                    } else if (distSq >= 48) {
                        // Dark petal rim
                        r = 178; g = 24; b = 24;
                    } else {
                        // Base red petal
                        r = 214; g = 36; b = 36;
                    }
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 14: Dandelion (Authentic Minecraft yellow flower - STRICT alpha 0 or 255)
    private static void generateDandelion(byte[] tile, Random rand) {
        fillSolid(tile, 0, 0, 0, 0);

        // Green stem
        for (int y = 0; y < 36; y++) {
            setPixel(tile, 31, y, 58, 124, 32, 255);
            setPixel(tile, 32, y, 76, 148, 42, 255);
        }

        // Yellow flower head
        int cx = 32, cy = 40;
        for (int dy = -8; dy <= 8; dy++) {
            for (int dx = -8; dx <= 8; dx++) {
                int distSq = dx * dx + dy * dy;
                if (distSq <= 50) {
                    int r, g, b;
                    if (distSq <= 6) {
                        // Orange-gold core
                        r = 248; g = 172; b = 18;
                    } else if (dy > 1) {
                        // Bright sunlit petal
                        r = 255; g = 234; b = 42;
                    } else if (distSq >= 36) {
                        // Shaded outer petal
                        r = 216; g = 184; b = 18;
                    } else {
                        // Base golden yellow
                        r = 244; g = 212; b = 28;
                    }
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 15: Birch Log Side (Smooth pale birch bark with authentic horizontal black dash lenticels)
    private static void generateBirchLogSide(byte[] tile, Random rand) {
        // 1. Base pale white-cream paper bark with subtle vertical texture
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int grain = hash(x, y, 5050) % 100;
                int r = 226, g = 222, b = 212;
                if (grain < 20) {
                    r = 210; g = 206; b = 194; // Warm shadow streak
                } else if (grain > 80) {
                    r = 238; g = 234; b = 224; // Soft cream highlight
                }
                setPixel(tile, x, y, r, g, b, 255);
            }
        }

        // 2. Authentic horizontal black lenticel markings (horizontal dashes with dark centers & shaded rims)
        int[][] markings = {
            {8, 12, 14, 3},
            {34, 8, 18, 4},
            {16, 26, 12, 3},
            {42, 22, 16, 3},
            {6, 40, 20, 4},
            {36, 42, 14, 3},
            {18, 54, 16, 3},
            {46, 56, 10, 3}
        };

        for (int[] m : markings) {
            int mx0 = m[0], my0 = m[1], mw = m[2], mh = m[3];
            for (int dy = 0; dy < mh; dy++) {
                for (int dx = 0; dx < mw; dx++) {
                    int px = (mx0 + dx) % TILE_SIZE;
                    int py = (my0 + dy) % TILE_SIZE;

                    int r, g, b;
                    if (dy == 0 || dy == mh - 1 || dx == 0 || dx == mw - 1) {
                        // Soft warm gray rim
                        r = 86; g = 82; b = 78;
                    } else {
                        // Soft charcoal-brown core
                        r = 40; g = 37; b = 35;
                    }
                    setPixel(tile, px, py, r, g, b, 255);
                }
            }
        }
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

    // 19: Gravel (Warm taupe-gray granular composite of interlocking micro-pebbles and silt crevices)
    private static void generateGravel(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {82, 78, 76},    // 0: Deep pebble crevice shadow
            {102, 98, 95},   // 1: Dark taupe-gray grain
            {126, 122, 120}, // 2: Base warm taupe gravel body
            {148, 142, 138}, // 3: Highlight pebble facet
            {170, 164, 160}  // 4: Bright flint/limestone pebble highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Macro pebble cluster variation (4x4 texels)
                int macro = hash(bx, by, 3131) % 100;
                int baseTone = 2;
                if (macro < 26) baseTone = 1;
                else if (macro > 74) baseTone = 3;

                // Micro pebble granularity (individual 1x1 & 2x2 stones)
                int micro = hash(x, y, 3232) % 100;
                int tone = baseTone;
                if (micro < 22) tone = Math.max(0, baseTone - 1);
                else if (micro > 78) tone = Math.min(4, baseTone + 1);

                // Irregular pebble boundaries & rounded silt crevices
                boolean isCrevice = (hash(x / 2, y / 2, 3333) % 15 == 0) ||
                                    ((x % 8 == 0 || y % 8 == 0) && (hash(x, y, 3434) % 10 < 4));
                if (isCrevice) {
                    tone = Math.max(0, tone - 2);
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Scatter distinctive rounded pebble highlights and flint chips
        for (int p = 0; p < 36; p++) {
            int px = hash(p, 19, 3535) % (TILE_SIZE - 4);
            int py = hash(p, 53, 3636) % (TILE_SIZE - 4);
            int pw = 2 + (hash(p, 71, 3737) % 3);
            int ph = 2 + (hash(p, 89, 3838) % 2);

            for (int dy = 0; dy < ph; dy++) {
                for (int dx = 0; dx < pw; dx++) {
                    int x = px + dx;
                    int y = py + dy;
                    if (dx == 0 && dy == 0) {
                        setPixel(tile, x, y, PALETTE[4][0], PALETTE[4][1], PALETTE[4][2], 255);
                    } else if (dx == pw - 1 || dy == ph - 1) {
                        setPixel(tile, x, y, PALETTE[0][0], PALETTE[0][1], PALETTE[0][2], 255);
                    } else {
                        setPixel(tile, x, y, PALETTE[3][0], PALETTE[3][1], PALETTE[3][2], 255);
                    }
                }
            }
        }
    }

    // 20: Andesite (Cool volcanic gray igneous rock with mottled slate texture and fine mineral flecks)
    private static void generateAndesite(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {94, 96, 98},    // 0: Deep volcanic fissure
            {112, 114, 116}, // 1: Dark slate-gray matrix
            {130, 132, 134}, // 2: Neutral andesite body
            {148, 150, 154}, // 3: Pale mineral grain
            {170, 172, 176}  // 4: Cool feldspar/quartz grain highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Macro volcanic flow patches
                int macro = hash(bx, by, 4141) % 100;
                int baseTone = 2;
                if (macro < 28) baseTone = 1;
                else if (macro > 72) baseTone = 3;

                // Micro basaltic grain
                int micro = hash(x, y, 4242) % 100;
                int tone = baseTone;
                if (micro < 20) tone = Math.max(0, baseTone - 1);
                else if (micro > 80) tone = Math.min(4, baseTone + 1);

                // Distinctive mottled volcanic noise (rougher and more speckled than smooth stone)
                int mottle = hash(x / 3, y / 3, 4343) % 10;
                if (mottle < 2) {
                    tone = Math.max(0, tone - 1);
                } else if (mottle > 7) {
                    tone = Math.min(4, tone + 1);
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Scatter fine feldspar and pyroxene crystals
        for (int m = 0; m < 48; m++) {
            int mx = hash(m, 17, 4444) % TILE_SIZE;
            int my = hash(m, 31, 4545) % TILE_SIZE;
            if (m % 2 == 0) {
                setPixel(tile, mx, my, PALETTE[4][0], PALETTE[4][1], PALETTE[4][2], 255); // Pale speckle
            } else {
                setPixel(tile, mx, my, PALETTE[0][0], PALETTE[0][1], PALETTE[0][2], 255); // Dark crystal
            }
        }
    }

    // 21: Diorite (High-contrast coarse intrusive rock with stark white/pale feldspar and dark hornblende chunks)
    private static void generateDiorite(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {70, 69, 70},    // 0: Hornblende / pyroxene spot (softened contrast)
            {106, 105, 106}, // 1: Medium gray shadow ring
            {154, 152, 152}, // 2: Warm light gray transition
            {186, 184, 182}, // 3: Soft alabaster feldspar
            {214, 212, 208}  // 4: Muted quartz highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // High-contrast feldspar field (predominantly bright tone 3 and 4)
                int macro = hash(bx, by, 5151) % 100;
                int baseTone = 3;
                if (macro < 20) baseTone = 2;
                else if (macro > 65) baseTone = 4;

                int micro = hash(x, y, 5252) % 100;
                int tone = baseTone;
                if (micro < 15) tone = Math.max(2, baseTone - 1);
                else if (micro > 80) tone = Math.min(4, baseTone + 1);

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Prominent dark hornblende mineral clusters (2x2 to 3x3 black/dark gray flecks)
        for (int c = 0; c < 32; c++) {
            int cx = hash(c, 13, 5353) % (TILE_SIZE - 3);
            int cy = hash(c, 29, 5454) % (TILE_SIZE - 3);
            int size = 1 + (hash(c, 41, 5555) % 3);

            for (int dy = 0; dy < size; dy++) {
                for (int dx = 0; dx < size; dx++) {
                    int x = cx + dx;
                    int y = cy + dy;
                    if (dx == 0 && dy == 0 && size > 1) {
                        setPixel(tile, x, y, PALETTE[1][0], PALETTE[1][1], PALETTE[1][2], 255);
                    } else {
                        setPixel(tile, x, y, PALETTE[0][0], PALETTE[0][1], PALETTE[0][2], 255);
                    }
                }
            }
        }
    }

    // 22: Birch Leaves (Luminous, delicate, light yellowish-green fluttering broadleaf foliage)
    private static void generateBirchLeaves(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {56, 88, 30},    // 0: Deep olive shadow
            {76, 122, 42},   // 1: Dark leaf body
            {102, 160, 56},  // 2: Base warm birch green
            {128, 188, 72},  // 3: Sunlit yellow-green fleck
            {154, 212, 92}   // 4: Warm golden-green highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                // Fine, fluttery leaf clump structure
                int clump = hash(bx, by, 6161) % 100;
                int baseTone = 2;
                if (clump < 22) baseTone = 1;
                else if (clump > 70) baseTone = 3;

                int micro = hash(x, y, 6262) % 100;
                int tone = baseTone;
                if (micro < 18) tone = Math.max(0, baseTone - 1);
                else if (micro > 78) tone = Math.min(4, baseTone + 1);

                // Sunlit leaf fluttering variation
                if ((x + y) % 3 == 0 && (hash(x, y, 6363) % 10 < 6)) {
                    tone = Math.min(4, tone + 1);
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Delicate, fluttery canopy cutouts (~14% transparent holes)
        for (int by = 0; by < 16; by++) {
            for (int bx = 0; bx < 16; bx++) {
                int holeHash = hash(bx, by, 6464) % 100;
                if (holeHash < 17) {
                    int holeW = 2 + (holeHash % 2);
                    int holeH = 2 + ((holeHash / 2) % 2);
                    for (int dy = 0; dy < holeH; dy++) {
                        for (int dx = 0; dx < holeW; dx++) {
                            int px = (bx * 4 + dx) % TILE_SIZE;
                            int py = (by * 4 + dy) % TILE_SIZE;
                            setPixel(tile, px, py, 0, 0, 0, 0);
                        }
                    }
                }
            }
        }
    }

    // 23: Spruce Log Side (Coarse, reddish-brown fibrous conifer bark with deep charcoal fissures)
    private static void generateSpruceLogSide(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {38, 24, 14},   // 0: Deep bark fissure
            {54, 34, 20},   // 1: Dark pine bark shadow
            {74, 48, 28},   // 2: Base reddish-brown spruce bark
            {96, 64, 38},   // 3: Warm amber pine ridge
            {118, 82, 50}   // 4: Sunlit bark highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int wander = (hash(y / 5, 13, 6565) % 3) - 1;
                int col = (x + wander + TILE_SIZE) % 8;

                int tone = 2;
                if (col == 0) tone = 0; // Deep vertical crack
                else if (col == 1) tone = 4; // Sharp illuminated ridge
                else if (col == 7) tone = 1; // Crevice shadow
                else {
                    int scaly = hash(x / 2, y / 3, 6666) % 100;
                    if (scaly < 25) tone = 1;
                    else if (scaly > 75) tone = 3;
                }

                int micro = hash(x, y, 6767) % 100;
                if (micro < 12) tone = Math.max(0, tone - 1);
                else if (micro > 88) tone = Math.min(4, tone + 1);

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // 24: Spruce Log Top (Concentric conifer growth rings with rich amber heartwood & dark bark rim)
    private static void generateSpruceLogTop(byte[] tile, Random rand) {
        int cx = TILE_SIZE / 2;
        int cy = TILE_SIZE / 2;

        final int[][] WOOD_PALETTE = {
            {108, 70, 36},  // 0: Dark annual ring
            {132, 88, 48},  // 1: Caramel heartwood shadow
            {154, 106, 60}, // 2: Base amber spruce wood
            {178, 126, 74}, // 3: Light sapwood grain
            {198, 146, 92}  // 4: Amber ring highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int dx = x - cx;
                int dy = y - cy;
                double dist = Math.sqrt(dx * dx + dy * dy);

                if (dist >= 27.5) {
                    // Outer dark conifer bark rim
                    int bTone = (hash(x, y, 6868) % 100 < 40) ? 0 : 2;
                    int[] bRgb = (bTone == 0) ? new int[]{38, 24, 14} : new int[]{74, 48, 28};
                    setPixel(tile, x, y, bRgb[0], bRgb[1], bRgb[2], 255);
                } else if (dist >= 25.5) {
                    setPixel(tile, x, y, 54, 34, 20, 255);
                } else {
                    int ringVal = (int)(dist + (hash(dx / 4, dy / 4, 6969) % 3) * 0.5);
                    int tone = 2;

                    if (ringVal % 4 == 0) {
                        tone = 0;
                    } else if (ringVal % 4 == 1) {
                        tone = 4;
                    } else if (dist < 4.0) {
                        tone = 1;
                    } else {
                        int grain = hash(x, y, 7070) % 100;
                        if (grain < 20) tone = 1;
                        else if (grain > 80) tone = 3;
                    }

                    int[] rgb = WOOD_PALETTE[tone];
                    setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
                }
            }
        }
    }

    // 25: Spruce Leaves (Coniferous evergreen pine needles with cool blue-green hue & needle hatching)
    private static void generateSpruceLeaves(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {28, 54, 38},   // 0: Deep boreal pine shadow (lifted slightly for readability)
            {38, 74, 52},   // 1: Dark needle body
            {52, 96, 68},   // 2: Base cool evergreen spruce green
            {72, 122, 88},  // 3: Blue-green needle highlight
            {94, 148, 110}  // 4: Soft frosty needle tip
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                int clump = hash(bx, by, 7171) % 100;
                int baseTone = 2;
                if (clump < 30) baseTone = 1;
                else if (clump > 70) baseTone = 3;

                // Conifer needle texture: diagonal linear strokes (needle clusters)
                int needleHatch = (x * 2 + y) % 5;
                int tone = baseTone;
                if (needleHatch == 0) tone = Math.min(4, baseTone + 1);
                else if (needleHatch == 3) tone = Math.max(0, baseTone - 1);

                int micro = hash(x, y, 7272) % 100;
                if (micro < 15) tone = Math.max(0, tone - 1);
                else if (micro > 85) tone = Math.min(4, tone + 1);

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Needle cluster cutouts (~10% transparent gaps)
        for (int by = 0; by < 16; by++) {
            for (int bx = 0; bx < 16; bx++) {
                int holeHash = hash(bx, by, 7373) % 100;
                if (holeHash < 12) {
                    int holeW = 2;
                    int holeH = 2 + (holeHash % 2);
                    for (int dy = 0; dy < holeH; dy++) {
                        for (int dx = 0; dx < holeW; dx++) {
                            int px = (bx * 4 + dx) % TILE_SIZE;
                            int py = (by * 4 + dy) % TILE_SIZE;
                            setPixel(tile, px, py, 0, 0, 0, 0);
                        }
                    }
                }
            }
        }
    }

    // 26: Dark Oak Log Side (Massive, rugged charcoal-brown bark with deep furrowed grooves)
    private static void generateDarkOakLogSide(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {22, 14, 10},   // 0: Deep void fissure
            {34, 22, 14},   // 1: Charcoal shadow
            {48, 32, 22},   // 2: Base dark umber bark
            {66, 46, 32},   // 3: Weathered dark oak ridge
            {84, 60, 42}    // 4: Subtle brown highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int wander = (hash(y / 6, 19, 7474) % 3) - 1;
                int col = (x + wander + TILE_SIZE) % 10;

                int tone = 2;
                if (col <= 1) tone = 0; // Wide deep fissure
                else if (col == 2) tone = 4; // Rugged furrow rim
                else if (col >= 8) tone = 1; // Shadow zone
                else {
                    int rug = hash(x / 3, y / 3, 7575) % 100;
                    if (rug < 30) tone = 1;
                    else if (rug > 65) tone = 3;
                }

                int micro = hash(x, y, 7676) % 100;
                if (micro < 15) tone = Math.max(0, tone - 1);
                else if (micro > 85) tone = Math.min(4, tone + 1);

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }
    }

    // 27: Dark Oak Log Top (Dark charcoal bark rim with deep rich chestnut heartwood)
    private static void generateDarkOakLogTop(byte[] tile, Random rand) {
        int cx = TILE_SIZE / 2;
        int cy = TILE_SIZE / 2;

        final int[][] WOOD_PALETTE = {
            {76, 50, 32},   // 0: Dark annual ring
            {96, 66, 42},   // 1: Umber shadow
            {116, 82, 52},  // 2: Deep chestnut heartwood
            {138, 100, 64}, // 3: Muted sapwood grain
            {158, 118, 78}  // 4: Wood highlight
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int dx = x - cx;
                int dy = y - cy;
                double dist = Math.sqrt(dx * dx + dy * dy);

                if (dist >= 27.5) {
                    int bTone = (hash(x, y, 7777) % 100 < 45) ? 0 : 2;
                    int[] bRgb = (bTone == 0) ? new int[]{22, 14, 10} : new int[]{48, 32, 22};
                    setPixel(tile, x, y, bRgb[0], bRgb[1], bRgb[2], 255);
                } else if (dist >= 25.5) {
                    setPixel(tile, x, y, 34, 22, 14, 255);
                } else {
                    int ringVal = (int)(dist + (hash(dx / 4, dy / 4, 7878) % 3) * 0.5);
                    int tone = 2;

                    if (ringVal % 5 == 0) {
                        tone = 0;
                    } else if (ringVal % 5 == 1) {
                        tone = 4;
                    } else if (dist < 5.0) {
                        tone = 1;
                    } else {
                        int grain = hash(x, y, 7979) % 100;
                        if (grain < 22) tone = 1;
                        else if (grain > 78) tone = 3;
                    }

                    int[] rgb = WOOD_PALETTE[tone];
                    setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
                }
            }
        }
    }

    // 28: Dark Oak Leaves (Deep, shadowy emerald-forest green canopy with high density & thick shade)
    private static void generateDarkOakLeaves(byte[] tile, Random rand) {
        final int[][] PALETTE = {
            {22, 44, 18},   // 0: Deep forest canopy shadow (lifted slightly)
            {32, 62, 26},   // 1: Heavy dark foliage
            {44, 84, 36},   // 2: Rich dark emerald base
            {60, 108, 46},  // 3: Dense canopy midtone
            {76, 128, 58}   // 4: Canopy sunlit rim
        };

        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int bx = x / 4;
                int by = y / 4;

                int clump = hash(bx, by, 8080) % 100;
                int baseTone = 2;
                if (clump < 35) baseTone = 1; // Skewed darker for deep canopy
                else if (clump > 75) baseTone = 3;

                int micro = hash(x, y, 8181) % 100;
                int tone = baseTone;
                if (micro < 22) tone = Math.max(0, baseTone - 1);
                else if (micro > 82) tone = Math.min(4, baseTone + 1);

                // Heavy understory shadowing
                if (y % 4 == 0 && (hash(x, y, 8282) % 10 < 7)) {
                    tone = Math.max(0, tone - 1);
                }

                int[] rgb = PALETTE[tone];
                setPixel(tile, x, y, rgb[0], rgb[1], rgb[2], 255);
            }
        }

        // Dense canopy with small, sparse cutouts (~6% transparent gaps)
        for (int by = 0; by < 16; by++) {
            for (int bx = 0; bx < 16; bx++) {
                int holeHash = hash(bx, by, 8383) % 100;
                if (holeHash < 12) {
                    int holeW = 2;
                    int holeH = 2;
                    for (int dy = 0; dy < holeH; dy++) {
                        for (int dx = 0; dx < holeW; dx++) {
                            int px = (bx * 4 + dx) % TILE_SIZE;
                            int py = (by * 4 + dy) % TILE_SIZE;
                            setPixel(tile, px, py, 0, 0, 0, 0);
                        }
                    }
                }
            }
        }
    }

    // 29: Fern (Fanning woodland & alpine frond silhouette - STRICT binary alpha 0 or 255)
    private static void generateFern(byte[] tile, Random rand) {
        fillSolid(tile, 0, 0, 0, 0);

        // 5 gracefully arching frond stalks radiating from root tuft
        int[] baseOffsets = {24, 28, 32, 36, 40};
        int[] heights = {34, 46, 54, 44, 32};
        float[] lean = {-1.15f, -0.58f, 0.04f, 0.62f, 1.18f};

        for (int f = 0; f < baseOffsets.length; f++) {
            int bx = baseOffsets[f];
            int fh = heights[f];
            for (int y = 0; y < fh; y++) {
                float t = (float) y / (float) fh;
                int sx = bx + Math.round(lean[f] * t * t * 18.0f);
                int r = (y < 10) ? 46 : (y > fh - 6 ? 104 : 68);
                int g = (y < 10) ? 94 : (y > fh - 6 ? 172 : 132);
                int b = (y < 10) ? 30 : (y > fh - 6 ? 58 : 42);
                setPixel(tile, sx, y, r, g, b, 255);
                if (y < fh - 8) {
                    setPixel(tile, sx + 1, y, (int) (r * 0.86), (int) (g * 0.86), (int) (b * 0.86), 255);
                }

                // Serrated paired pinnae (leaflets) fanning outward and tapering toward tip
                if (y >= 6 && y < fh - 3 && (y % 4 == 0)) {
                    int span = Math.max(2, Math.round((1.0f - t * 0.82f) * 9.0f));
                    for (int side = -1; side <= 1; side += 2) {
                        for (int d = 1; d <= span; d++) {
                            int px = sx + side * d;
                            int py = y + d / 3;
                            boolean tip = (d >= span - 1);
                            int lr = tip ? 108 : (d <= 2 ? 56 : 78);
                            int lg = tip ? 176 : (d <= 2 ? 110 : 148);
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

    // 30: Cornflower (Clustered vivid cornflower-blue meadow blossoms - STRICT binary alpha 0 or 255)
    private static void generateCornflower(byte[] tile, Random rand) {
        fillSolid(tile, 0, 0, 0, 0);

        // Two slender meadow stems with crisp basal leaf blades
        drawFlowerStem(tile, 27, 42, -0.14f, 58, 124, 34);
        drawFlowerStem(tile, 36, 34, 0.16f, 64, 132, 38);
        drawBasalLeaf(tile, 26, 4, -1, 12);
        drawBasalLeaf(tile, 37, 5, 1, 11);

        // Star-like cornflower heads (deep royal indigo core + notched periwinkle petals)
        drawCornflowerHead(tile, 22, 43, 8);
        drawCornflowerHead(tile, 41, 35, 7);
    }

    private static void drawCornflowerHead(byte[] tile, int cx, int cy, int radius) {
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                double dist = Math.hypot(dx, dy);
                double angle = Math.atan2(dy, dx);
                // 7 softly notched radial petals
                double petalWave = Math.cos(angle * 7.0);
                double maxR = radius * (0.68 + 0.30 * petalWave);
                if (dist <= maxR) {
                    int r, g, b;
                    if (dist <= radius * 0.28) {
                        r = 28; g = 38; b = 112; // Deep indigo core
                    } else if (dist >= maxR - 1.5) {
                        r = 46; g = 78; b = 196; // Outer petal shade
                    } else if (dy > 0 && dx < 2) {
                        r = 118; g = 152; b = 248; // Sunlit periwinkle highlight
                    } else {
                        r = 74; g = 112; b = 228; // Vibrant cornflower blue
                    }
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 31: Oxeye Daisy (Crisp ivory-white radial petals with warm amber center - STRICT binary alpha 0 or 255)
    private static void generateOxeyeDaisy(byte[] tile, Random rand) {
        fillSolid(tile, 0, 0, 0, 0);

        drawFlowerStem(tile, 32, 40, -0.05f, 58, 126, 34);
        drawFlowerStem(tile, 24, 28, -0.22f, 64, 134, 38);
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
                    // Warm golden-amber pollen disk
                    int r = (dy > 0) ? 248 : 220;
                    int g = (dy > 0) ? 196 : 158;
                    int b = (dy > 0) ? 46 : 24;
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                } else if (dist <= maxR) {
                    boolean edge = dist >= maxR - 1.2 || dy < -1;
                    int r = edge ? 214 : 246;
                    int g = edge ? 216 : 246;
                    int b = edge ? 208 : 238;
                    setPixel(tile, cx + dx, cy + dy, r, g, b, 255);
                }
            }
        }
    }

    // 32: Dead Bush (Gnarled dry amber-brown desert scrub twigs - STRICT binary alpha 0 or 255)
    private static void generateDeadBush(byte[] tile, Random rand) {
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
                int r = (shade == 0) ? 114 : (shade == 1 ? 138 : 158);
                int g = (shade == 0) ? 76 : (shade == 1 ? 94 : 112);
                int b = (shade == 0) ? 42 : (shade == 1 ? 52 : 64);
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
            int g = (i > length - 3) ? 164 : 132;
            int b = (i > length - 3) ? 50 : 38;
            setPixel(tile, px, py, r, g, b, 255);
            setPixel(tile, px, py + 1, Math.min(255, r + 10), Math.min(255, g + 14), Math.min(255, b + 6), 255);
        }
    }
}

package com.mcjournal.block;

import com.mcjournal.block.property.Axis;

import java.util.*;

/**
 * Single authoritative registry of texture atlas slot assignments, override filenames,
 * and per-block face mappings for Journal-MC.
 *
 * <p>Pure domain class with zero LWJGL/OpenGL dependencies so both {@link BlockType}
 * face resolution and client atlas generation/override loading share one source of truth.</p>
 *
 * <p>Preserves the 8x8 atlas layout (64 slots) and all pre-V2 slot indices verbatim,
 * assigning unused slot {@value #BIRCH_LOG_TOP} to the dedicated birch log end-ring texture.</p>
 */
public final class BlockTextureSlots {
    public static final int ATLAS_GRID = 8;
    public static final int TOTAL_SLOTS = ATLAS_GRID * ATLAS_GRID; // 64 slots

    // Terrain & natural materials (slots 0..6, 19..21)
    public static final int GRASS_TOP = 0;
    public static final int GRASS_SIDE = 1;
    public static final int DIRT = 2;
    public static final int STONE = 3;
    public static final int COBBLESTONE = 4;
    public static final int SAND = 5;
    public static final int BEDROCK = 6;
    public static final int GRAVEL = 19;
    public static final int ANDESITE = 20;
    public static final int DIORITE = 21;

    // Wood logs & canopies (existing slots preserved + dedicated birch end-ring slot 16)
    public static final int OAK_LOG_SIDE = 7;
    public static final int OAK_LOG_TOP = 8;
    public static final int OAK_LEAVES = 9;
    public static final int BIRCH_LOG_SIDE = 15;
    public static final int BIRCH_LOG_TOP = 16;
    public static final int BIRCH_LEAVES = 22;
    public static final int SPRUCE_LOG_SIDE = 23;
    public static final int SPRUCE_LOG_TOP = 24;
    public static final int SPRUCE_LEAVES = 25;
    public static final int DARK_OAK_LOG_SIDE = 26;
    public static final int DARK_OAK_LOG_TOP = 27;
    public static final int DARK_OAK_LEAVES = 28;

    // Fluids & flora (slots 11..14, 29..32)
    public static final int WATER = 11;
    public static final int TALL_GRASS = 12;
    public static final int POPPY = 13;
    public static final int DANDELION = 14;
    public static final int FERN = 29;
    public static final int CORNFLOWER = 30;
    public static final int OXEYE_DAISY = 31;
    public static final int DEAD_BUSH = 32;

    // E3 Ecological terrain & alpine materials (slots >= 33; 0..32 strictly preserved)
    public static final int SNOW = 33;
    public static final int PACKED_ICE = 34;
    public static final int MOSS_BLOCK = 35;
    public static final int COARSE_DIRT = 36;

    /**
     * Explicit per-block face-to-slot descriptor.
     *
     * <p>For non-axis blocks, {@code topSlot}, {@code bottomSlot}, and {@code sideSlot}
     * resolve faces 2 (+Y), 3 (-Y), and 0/1/4/5 respectively.
     * For axis-oriented logs, {@code sideSlot} is bark and {@code topSlot}/{@code bottomSlot}
     * hold the end-ring cap slot.</p>
     */
    public record FaceMapping(int topSlot, int bottomSlot, int sideSlot, int displayTile, boolean axisOriented) {
        public static FaceMapping all(int slot) {
            return new FaceMapping(slot, slot, slot, slot, false);
        }

        public static FaceMapping grassLike(int top, int side, int bottom) {
            return new FaceMapping(top, bottom, side, side, false);
        }

        public static FaceMapping log(int barkSlot, int endCapSlot) {
            return new FaceMapping(endCapSlot, endCapSlot, barkSlot, barkSlot, true);
        }

        public int resolve(BlockState state, int faceIndex) {
            if (axisOriented && state != null && state.contains(BlockProperties.AXIS)) {
                Axis axis = state.get(BlockProperties.AXIS);
                boolean isEndCap = switch (axis) {
                    case Y -> faceIndex == 2 || faceIndex == 3;
                    case X -> faceIndex == 0 || faceIndex == 1;
                    case Z -> faceIndex == 4 || faceIndex == 5;
                };
                return isEndCap ? topSlot : sideSlot;
            }
            if (axisOriented) {
                // Default fallback for un-oriented log queries: bark sides
                return sideSlot;
            }
            return switch (faceIndex) {
                case 2 -> topSlot;
                case 3 -> bottomSlot;
                default -> sideSlot;
            };
        }
    }

    /**
     * Explicit slot-index to PNG override filename mapping for all active atlas tiles.
     * Preserves all 6 Phase-2 filenames verbatim.
     */
    public static final Map<Integer, String> SLOT_FILENAMES;

    /**
     * Unmodifiable mapping from legacy block ID (as int) to explicit {@link FaceMapping}.
     */
    public static final Map<Integer, FaceMapping> BLOCK_FACE_MAPPINGS;

    // O(1) lookup table indexed by (legacyId & 0xFF) for zero-allocation meshing queries
    private static final FaceMapping[] FACE_MAPPING_TABLE = new FaceMapping[256];

    static {
        Map<Integer, String> files = new LinkedHashMap<>();
        files.put(GRASS_TOP, "grass_top.png");
        files.put(GRASS_SIDE, "grass_side.png");
        files.put(DIRT, "dirt.png");
        files.put(STONE, "stone.png");
        files.put(COBBLESTONE, "cobblestone.png");
        files.put(SAND, "sand.png");
        files.put(BEDROCK, "bedrock.png");
        files.put(OAK_LOG_SIDE, "oak_log_side.png");
        files.put(OAK_LOG_TOP, "oak_log_top.png");
        files.put(OAK_LEAVES, "oak_leaves.png");
        files.put(WATER, "water.png");
        files.put(TALL_GRASS, "tall_grass.png");
        files.put(POPPY, "poppy.png");
        files.put(DANDELION, "dandelion.png");
        files.put(BIRCH_LOG_SIDE, "birch_log_side.png");
        files.put(BIRCH_LOG_TOP, "birch_log_top.png");
        files.put(GRAVEL, "gravel.png");
        files.put(ANDESITE, "andesite.png");
        files.put(DIORITE, "diorite.png");
        files.put(BIRCH_LEAVES, "birch_leaves.png");
        files.put(SPRUCE_LOG_SIDE, "spruce_log_side.png");
        files.put(SPRUCE_LOG_TOP, "spruce_log_top.png");
        files.put(SPRUCE_LEAVES, "spruce_leaves.png");
        files.put(DARK_OAK_LOG_SIDE, "dark_oak_log_side.png");
        files.put(DARK_OAK_LOG_TOP, "dark_oak_log_top.png");
        files.put(DARK_OAK_LEAVES, "dark_oak_leaves.png");
        files.put(FERN, "fern.png");
        files.put(CORNFLOWER, "cornflower.png");
        files.put(OXEYE_DAISY, "oxeye_daisy.png");
        files.put(DEAD_BUSH, "dead_bush.png");
        files.put(SNOW, "snow.png");
        files.put(PACKED_ICE, "packed_ice.png");
        files.put(MOSS_BLOCK, "moss_block.png");
        files.put(COARSE_DIRT, "coarse_dirt.png");
        SLOT_FILENAMES = Collections.unmodifiableMap(files);

        Map<Integer, FaceMapping> mappings = new LinkedHashMap<>();
        registerMapping(mappings, 1, FaceMapping.grassLike(GRASS_TOP, GRASS_SIDE, DIRT));       // Grass Block
        registerMapping(mappings, 2, FaceMapping.all(DIRT));                                     // Dirt
        registerMapping(mappings, 3, FaceMapping.all(STONE));                                    // Stone
        registerMapping(mappings, 4, FaceMapping.all(COBBLESTONE));                              // Cobblestone
        registerMapping(mappings, 5, FaceMapping.all(SAND));                                     // Sand
        registerMapping(mappings, 6, FaceMapping.all(BEDROCK));                                  // Bedrock
        registerMapping(mappings, 7, FaceMapping.log(OAK_LOG_SIDE, OAK_LOG_TOP));                // Oak Log
        registerMapping(mappings, 8, FaceMapping.all(OAK_LEAVES));                               // Oak Leaves
        registerMapping(mappings, 10, FaceMapping.all(WATER));                                   // Water
        registerMapping(mappings, 11, FaceMapping.log(BIRCH_LOG_SIDE, BIRCH_LOG_TOP));           // Birch Log
        registerMapping(mappings, 12, FaceMapping.all(BIRCH_LEAVES));                            // Birch Leaves
        registerMapping(mappings, 13, FaceMapping.all(TALL_GRASS));                              // Tall Grass
        registerMapping(mappings, 14, FaceMapping.all(POPPY));                                   // Poppy
        registerMapping(mappings, 15, FaceMapping.all(DANDELION));                               // Dandelion
        registerMapping(mappings, 16, FaceMapping.all(GRAVEL));                                  // Gravel
        registerMapping(mappings, 17, FaceMapping.all(ANDESITE));                                // Andesite
        registerMapping(mappings, 18, FaceMapping.all(DIORITE));                                 // Diorite
        registerMapping(mappings, 19, FaceMapping.log(SPRUCE_LOG_SIDE, SPRUCE_LOG_TOP));         // Spruce Log
        registerMapping(mappings, 20, FaceMapping.all(SPRUCE_LEAVES));                           // Spruce Leaves
        registerMapping(mappings, 21, FaceMapping.log(DARK_OAK_LOG_SIDE, DARK_OAK_LOG_TOP));     // Dark Oak Log
        registerMapping(mappings, 22, FaceMapping.all(DARK_OAK_LEAVES));                         // Dark Oak Leaves
        registerMapping(mappings, 23, FaceMapping.all(FERN));                                    // Fern
        registerMapping(mappings, 24, FaceMapping.all(CORNFLOWER));                              // Cornflower
        registerMapping(mappings, 25, FaceMapping.all(OXEYE_DAISY));                             // Oxeye Daisy
        registerMapping(mappings, 26, FaceMapping.all(DEAD_BUSH));                               // Dead Bush
        registerMapping(mappings, 27, FaceMapping.all(SNOW));                                      // Snow
        registerMapping(mappings, 28, FaceMapping.all(PACKED_ICE));                                // Packed Ice
        registerMapping(mappings, 29, FaceMapping.all(MOSS_BLOCK));                                // Moss Block
        registerMapping(mappings, 30, FaceMapping.all(COARSE_DIRT));                               // Coarse Dirt
        BLOCK_FACE_MAPPINGS = Collections.unmodifiableMap(mappings);
    }

    private static void registerMapping(Map<Integer, FaceMapping> map, int legacyId, FaceMapping mapping) {
        map.put(legacyId, mapping);
        FACE_MAPPING_TABLE[legacyId & 0xFF] = mapping;
    }

    private BlockTextureSlots() {}

    public static FaceMapping getMapping(byte legacyId) {
        return FACE_MAPPING_TABLE[legacyId & 0xFF];
    }

    public static int resolveFaceSlot(byte legacyId, BlockState state, int faceIndex) {
        FaceMapping mapping = FACE_MAPPING_TABLE[legacyId & 0xFF];
        if (mapping == null) {
            return DIRT;
        }
        return mapping.resolve(state, faceIndex);
    }

    public static int getDisplayTile(byte legacyId) {
        FaceMapping mapping = FACE_MAPPING_TABLE[legacyId & 0xFF];
        return mapping != null ? mapping.displayTile() : 0;
    }

    public static String getFilename(int slot) {
        return SLOT_FILENAMES.get(slot);
    }

    /**
     * Validates all slot assignments, override filenames, and block-face mappings.
     * Returns an empty list when valid, or human-readable error strings describing every defect.
     */
    public static List<String> validateMappings(Collection<BlockType> blocks) {
        List<String> errors = new ArrayList<>();

        // 1. Validate override filename map integrity
        Set<String> seenFilenames = new HashSet<>();
        for (Map.Entry<Integer, String> entry : SLOT_FILENAMES.entrySet()) {
            int slot = entry.getKey();
            String fileName = entry.getValue();
            if (slot < 0 || slot >= TOTAL_SLOTS) {
                errors.add("Slot out of range [0.." + (TOTAL_SLOTS - 1) + "]: " + slot);
            }
            if (fileName == null || fileName.isBlank()) {
                errors.add("Blank override filename for slot " + slot);
                continue;
            }
            if (fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
                errors.add("Unsafe override filename for slot " + slot + ": " + fileName);
            }
            if (!fileName.toLowerCase(Locale.ROOT).endsWith(".png")) {
                errors.add("Override filename must end with .png for slot " + slot + ": " + fileName);
            }
            if (!seenFilenames.add(fileName.toLowerCase(Locale.ROOT))) {
                errors.add("Duplicate override filename '" + fileName + "' at slot " + slot);
            }
        }

        // 2. Validate every non-air block has an explicit mapping and every face resolves validly
        Set<Integer> referencedSlots = new HashSet<>();
        Map<Integer, String> logBarkOwners = new HashMap<>();
        Map<Integer, String> logCapOwners = new HashMap<>();

        if (blocks != null) {
            for (BlockType block : blocks) {
                if (block == null || block.getLegacyId() == 0) continue;
                FaceMapping mapping = getMapping(block.getLegacyId());
                if (mapping == null) {
                    errors.add("Missing explicit FaceMapping for block '" + block.getId()
                        + "' (legacyId=" + block.getLegacyId() + ")");
                    continue;
                }

                // Display tile must resolve to a registered active slot
                int display = mapping.displayTile();
                if (!SLOT_FILENAMES.containsKey(display)) {
                    errors.add("Display tile slot " + display + " for '" + block.getId()
                        + "' has no registered override filename");
                }
                referencedSlots.add(display);

                // Logs must have distinct bark and end-cap slots (never accidentally sharing another species' cap)
                if (block.isLog()) {
                    if (!mapping.axisOriented()) {
                        errors.add("Log block '" + block.getId() + "' must be axis-oriented");
                    }
                    String prevBark = logBarkOwners.putIfAbsent(mapping.sideSlot(), block.getId());
                    if (prevBark != null) {
                        errors.add("Log bark slot " + mapping.sideSlot() + " shared between '"
                            + prevBark + "' and '" + block.getId() + "'");
                    }
                    String prevCap = logCapOwners.putIfAbsent(mapping.topSlot(), block.getId());
                    if (prevCap != null) {
                        errors.add("Log end-cap slot " + mapping.topSlot() + " shared between '"
                            + prevCap + "' and '" + block.getId() + "'");
                    }
                    if (mapping.sideSlot() == mapping.topSlot()) {
                        errors.add("Log block '" + block.getId() + "' uses identical bark and end-cap slot "
                            + mapping.sideSlot());
                    }
                }

                // Validate every possible axis orientation & face index 0..5
                List<BlockState> statesToCheck = new ArrayList<>();
                BlockState def = block.getDefaultState();
                statesToCheck.add(def);
                if (def.contains(BlockProperties.AXIS)) {
                    for (Axis axis : Axis.values()) {
                        statesToCheck.add(def.with(BlockProperties.AXIS, axis));
                    }
                }

                for (BlockState state : statesToCheck) {
                    for (int face = 0; face < 6; face++) {
                        int slot = block.getTextureSlot(state, face);
                        if (slot < 0 || slot >= TOTAL_SLOTS) {
                            errors.add("Out-of-range slot " + slot + " for " + state + " face " + face);
                        } else if (!SLOT_FILENAMES.containsKey(slot)) {
                            errors.add("Unmapped slot " + slot + " (missing filename) for " + state + " face " + face);
                        }
                        referencedSlots.add(slot);
                    }
                }
            }
        }

        // 3. Ensure no orphaned filenames linger unregistered to any block
        for (int slot : SLOT_FILENAMES.keySet()) {
            if (!referencedSlots.contains(slot)) {
                errors.add("Orphaned atlas slot " + slot + " (" + SLOT_FILENAMES.get(slot)
                    + ") is not referenced by any registered block");
            }
        }

        return errors;
    }
}

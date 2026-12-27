package com.mcjournal.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkPersistence;
import com.mcjournal.block.BlockState;
import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.storage.WorldStorageDirectory;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.context.WorldMetadata;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/**
 * Per-world persistence manager (.jmc) using stable UUID world identity.
 *
 * <p>Every world lives inside its own isolated {@link WorldStorageDirectory}
 * ({@code saves/<worldId>/}) containing {@code world.jmc}, {@code world_metadata.json},
 * {@code landmarks.json}, {@code regions/}, {@code journal/}, and {@code backups/}.
 * Display names are never used as storage paths or primary identity keys.</p>
 *
 * <p>Failure contract:
 * <ul>
 *   <li>Async methods complete normally only when data is durably committed, and complete
 *       exceptionally on I/O errors, metadata errors, or executor rejections.</li>
 *   <li>Synchronous save methods throw {@link ChunkPersistence.PersistenceException} on failure.</li>
 * </ul>
 * </p>
 */
public class WorldSaveManager {
    public static final int MAGIC = 0x4A4D4357; // "JMCW" (Journal-MC World)
    public static final int FORMAT_VERSION = 4;
    public static final File DEFAULT_SAVES_DIR = new File("saves");
    public static final long DEFAULT_SAVE_TIMEOUT_SECONDS = 30L;

    private static final String WORLD_BINARY_FILENAME = "world.jmc";
    private static final String WORLD_METADATA_FILENAME = "world_metadata.json";
    private static final String LEGACY_JSON_FILENAME = "hardcore_world.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final ExecutorService SAVE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WorldSave-Worker");
        t.setDaemon(true);
        return t;
    });

    public static class SavedWorld {
        public int formatVersion = FORMAT_VERSION;
        public String worldId = "";
        public String name = "World";
        public String biome = "Plains";
        public long seed = 12345L;
        public String createdAt = "";
        public String savedAt = "";

        // Authoritative directory on disk (not serialized into binary save)
        public transient File worldDir = null;

        // Player State
        public float playerX = 8.0f;
        public float playerY = 66.0f;
        public float playerZ = 8.0f;
        public float playerYaw = 0.0f;
        public float playerPitch = 0.0f;
        public int selectedSlot = 0;
        public byte[] hotbarBlocks = new byte[9];
        public int[] hotbarCounts = new int[9];

        // Continuous World Time (24,000 tick solar cycle: 6000 = Day Mid-Morning/Noon)
        public double worldTime = 6000.0;

        // Phase 4: World Configuration V4 Fields
        public int worldWidth = WorldConfiguration.DEFAULT_WIDTH;
        public int worldDepth = WorldConfiguration.DEFAULT_DEPTH;
        public int worldHeight = WorldConfiguration.DEFAULT_HEIGHT;
        public int generationVersion = WorldConfiguration.DEFAULT_GENERATION_VERSION;
        public String boundaryType = WorldConfiguration.BoundaryType.NATURAL.name();
        public int spawnX = WorldConfiguration.DEFAULT_SPAWN_X;
        public int spawnY = WorldConfiguration.DEFAULT_SPAWN_Y;
        public int spawnZ = WorldConfiguration.DEFAULT_SPAWN_Z;
        public boolean isLegacy = false;

        // Legacy delta map for migrating pre-v3 worlds (populated only during migration)
        public Map<String, String> modifiedBlockStates = new HashMap<>();

        public SavedWorld() {}

        public boolean isLegacy() {
            return isLegacy || formatVersion < FORMAT_VERSION;
        }

        public WorldConfiguration toWorldConfiguration() {
            WorldConfiguration.BoundaryType bType = WorldConfiguration.BoundaryType.NATURAL;
            try {
                if (boundaryType != null) {
                    bType = WorldConfiguration.BoundaryType.valueOf(boundaryType.toUpperCase());
                }
            } catch (IllegalArgumentException ignored) {}

            int w = (worldWidth > 0) ? worldWidth : WorldConfiguration.DEFAULT_WIDTH;
            int d = (worldDepth > 0) ? worldDepth : WorldConfiguration.DEFAULT_DEPTH;
            int h = (worldHeight > 0) ? worldHeight : WorldConfiguration.DEFAULT_HEIGHT;
            int gv = (generationVersion > 0) ? generationVersion : WorldConfiguration.DEFAULT_GENERATION_VERSION;
            int sx = (spawnX != 0 || spawnZ != 0) ? spawnX : WorldConfiguration.DEFAULT_SPAWN_X;
            int sy = (spawnY > 0) ? spawnY : WorldConfiguration.DEFAULT_SPAWN_Y;
            int sz = (spawnX != 0 || spawnZ != 0) ? spawnZ : WorldConfiguration.DEFAULT_SPAWN_Z;

            return new WorldConfiguration(w, d, h, seed, gv, bType, sx, sy, sz);
        }

        public Map<String, BlockState> getBlockStateDeltas() {
            Map<String, BlockState> result = new HashMap<>();
            if (modifiedBlockStates != null && !modifiedBlockStates.isEmpty()) {
                for (Map.Entry<String, String> entry : modifiedBlockStates.entrySet()) {
                    result.put(entry.getKey(), BlockStateRegistry.parse(entry.getValue()));
                }
            }
            return result;
        }
    }

    // =========================================================================
    // Identity & Storage Directory Resolution
    // =========================================================================

    public static String createNewWorldId() {
        return UUID.randomUUID().toString();
    }

    /**
     * Resolves an isolated {@link WorldStorageDirectory} for the given stable world UUID.
     * Throws {@link IllegalArgumentException} if {@code worldId} is null or blank.
     */
    public static WorldStorageDirectory resolveWorldDirectory(File savesDir, String worldId) {
        if (worldId == null || worldId.isBlank()) {
            throw new IllegalArgumentException("World ID cannot be null or blank");
        }
        File base = (savesDir != null) ? savesDir : DEFAULT_SAVES_DIR;
        return new WorldStorageDirectory(base, worldId);
    }

    public static WorldStorageDirectory resolveWorldDirectory(String worldId) {
        return resolveWorldDirectory(DEFAULT_SAVES_DIR, worldId);
    }

    /**
     * Lists all valid UUID-isolated worlds under {@code saves/}, ordered most recently modified first.
     */
    public static List<SavedWorld> listWorlds() {
        return listWorlds(DEFAULT_SAVES_DIR);
    }

    /**
     * Lists all valid isolated worlds inside {@code savesDir}, ordered most recently saved first.
     * Does not silently mutate disk state.
     */
    public static List<SavedWorld> listWorlds(File savesDir) {
        File base = (savesDir != null) ? savesDir : DEFAULT_SAVES_DIR;
        if (!base.exists() || !base.isDirectory()) {
            return List.of();
        }
        File[] children = base.listFiles(File::isDirectory);
        if (children == null || children.length == 0) {
            return List.of();
        }

        List<SavedWorld> worlds = new ArrayList<>();
        Set<String> seenWorldIds = new HashSet<>();

        for (File dir : children) {
            SavedWorld world = loadWorldFromDir(dir);
            if (world != null) {
                world.worldDir = dir;
                if (world.worldId != null && !world.worldId.isBlank() && seenWorldIds.add(world.worldId)) {
                    worlds.add(world);
                }
            }
        }

        worlds.sort((a, b) -> {
            long ta = (a.worldDir != null) ? new File(a.worldDir, WORLD_BINARY_FILENAME).lastModified() : 0L;
            long tb = (b.worldDir != null) ? new File(b.worldDir, WORLD_BINARY_FILENAME).lastModified() : 0L;
            int cmp = Long.compare(tb, ta);
            if (cmp != 0) return cmp;
            String sa = a.savedAt != null ? a.savedAt : "";
            String sb = b.savedAt != null ? b.savedAt : "";
            return sb.compareTo(sa);
        });
        return worlds;
    }

    public static boolean hasWorld() {
        return hasWorld(DEFAULT_SAVES_DIR);
    }

    public static boolean hasWorld(File savesDir) {
        if (!listWorlds(savesDir).isEmpty()) {
            return true;
        }
        return hasLegacyGlobalSave(savesDir);
    }

    public static boolean hasLegacyGlobalSave(File savesDir) {
        File base = (savesDir != null) ? savesDir : DEFAULT_SAVES_DIR;
        File legacyBin = new File(base, WORLD_BINARY_FILENAME);
        File legacyJson = new File(base, LEGACY_JSON_FILENAME);
        return (legacyBin.exists() && legacyBin.length() > 0)
                || (legacyJson.exists() && legacyJson.length() > 0);
    }

    // =========================================================================
    // Loading & Legacy Migration
    // =========================================================================

    /**
     * Loads a specific world by its stable UUID.
     */
    public static SavedWorld loadWorldById(String worldId) {
        return loadWorldById(DEFAULT_SAVES_DIR, worldId);
    }

    private static Path resolveDirectChildWorldPath(File base, String worldId, String action) {
        String trimmed = worldId.trim();
        if (trimmed.isEmpty() || trimmed.equals(".") || trimmed.equals("..")
                || trimmed.indexOf('/') >= 0 || trimmed.indexOf('\\') >= 0
                || trimmed.indexOf('\0') >= 0) {
            throw new SecurityException("Invalid world ID for " + action + ": " + worldId);
        }
        Path basePath = base.toPath().toAbsolutePath().normalize();
        Path resolved = basePath.resolve(trimmed).normalize();
        if (!resolved.startsWith(basePath) || resolved.equals(basePath)
                || !basePath.equals(resolved.getParent())) {
            throw new SecurityException("Invalid world ID path for " + action + ": " + worldId);
        }
        return resolved;
    }

    public static SavedWorld loadWorldById(File savesDir, String worldId) {
        if (worldId == null || worldId.isBlank()) return null;
        File base = (savesDir != null) ? savesDir : DEFAULT_SAVES_DIR;
        Path resolved = resolveDirectChildWorldPath(base, worldId, "load");
        File dir = resolved.toFile();
        if (dir.exists() && dir.isDirectory()) {
            return loadWorldFromDir(dir);
        }
        // Fallback: scan directories in case a migrated/legacy directory name differs from metadata worldId
        for (SavedWorld w : listWorlds(base)) {
            if (worldId.trim().equals(w.worldId)) {
                return w;
            }
        }
        return null;
    }

    /**
     * Loads a world strictly from its own directory ({@code <worldDir>/world.jmc}).
     */
    public static SavedWorld loadWorldFromDir(File worldDir) {
        if (worldDir == null || !worldDir.exists() || !worldDir.isDirectory()) return null;
        File binaryFile = new File(worldDir, WORLD_BINARY_FILENAME);
        if (binaryFile.exists() && binaryFile.length() > 0) {
            SavedWorld world = loadWorld(binaryFile);
            if (world != null) {
                world.worldDir = worldDir;
            }
            return world;
        }
        return null;
    }

    /**
     * Explicitly migrates a legacy global save ({@code saves/world.jmc} or {@code saves/hardcore_world.json})
     * into its own isolated UUID world directory ({@code saves/<worldId>/}) and archives the old global files.
     *
     * @return the migrated {@link SavedWorld}, or {@code null} if no legacy global save exists.
     */
    public static SavedWorld migrateLegacyGlobalSave(File savesDir) {
        File base = (savesDir != null) ? savesDir : DEFAULT_SAVES_DIR;
        File legacyBin = new File(base, WORLD_BINARY_FILENAME);
        File legacyMeta = new File(base, WORLD_METADATA_FILENAME);
        File legacyJson = new File(base, LEGACY_JSON_FILENAME);

        SavedWorld legacy = null;
        File sourceFile = null;

        if (legacyBin.exists() && legacyBin.length() > 0) {
            try {
                legacy = loadBinarySave(legacyBin);
                sourceFile = legacyBin;
            } catch (Exception e) {
                System.err.println("[WorldSaveManager] Failed to load legacy global world.jmc: " + e.getMessage());
            }
        }
        if (legacy == null && legacyJson.exists() && legacyJson.length() > 0) {
            legacy = loadLegacyJsonSave(legacyJson);
            sourceFile = legacyJson;
        }
        if (legacy == null || sourceFile == null) {
            return null;
        }

        String worldId = (legacy.worldId != null && !legacy.worldId.isBlank())
                ? legacy.worldId
                : UUID.nameUUIDFromBytes(((legacy.name != null ? legacy.name : "World") + ":" + legacy.seed)
                        .getBytes(StandardCharsets.UTF_8)).toString();
        legacy.worldId = worldId;
        if (legacy.formatVersion < 3) {
            legacy.formatVersion = 3;
        }

        WorldStorageDirectory storage = resolveWorldDirectory(base, worldId);
        File targetBinary = storage.getBinarySaveFile();

        // Non-destructive guard: never overwrite an already-existing migrated world with a legacy save.
        if (targetBinary.exists() && targetBinary.length() > 0) {
            System.err.println("[WorldSaveManager] Skipping legacy global migration for worldId=" + worldId
                    + ": target world already exists at " + storage.getRootDir().getPath()
                    + ". Leaving both existing world and legacy source untouched.");
            return loadWorldFromDir(storage.getRootDir());
        }

        try {
            saveBinaryDirect(legacy, targetBinary);
            legacy.worldDir = storage.getRootDir();

            // Copy legacy global landmarks/regions only if the target doesn't already have them
            File legacyLandmarks = new File(base, "landmarks.json");
            if (legacyLandmarks.exists() && !storage.getLandmarksFile().exists()) {
                Files.copy(legacyLandmarks.toPath(), storage.getLandmarksFile().toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            File legacyRegions = new File(base, "regions");
            if (legacyRegions.exists() && legacyRegions.isDirectory()) {
                copyDirectoryIfAbsent(legacyRegions, storage.getRegionsDir());
            }

            // Archive ONLY the legacy source file that was actually migrated (never rename an unparseable/corrupt file)
            archiveFile(sourceFile);
            if (sourceFile.equals(legacyBin)) {
                archiveFile(legacyMeta);
            }
            archiveFile(legacyLandmarks);
            System.out.println("[WorldSaveManager] Migrated legacy global save into isolated world directory: "
                    + storage.getRootDir().getPath() + " (worldId=" + worldId + ")");
            return legacy;
        } catch (IOException e) {
            throw new ChunkPersistence.PersistenceException(
                    "Failed to migrate legacy global save into " + storage.getRootDir().getPath(), e);
        }
    }

    private static void archiveFile(File file) throws IOException {
        if (file == null || !file.exists()) return;
        File backup = new File(file.getParentFile(), file.getName() + ".migrated");
        Files.move(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void copyDirectoryIfAbsent(File srcDir, File dstDir) throws IOException {
        if (!srcDir.exists()) return;
        dstDir.mkdirs();
        File[] files = srcDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            File target = new File(dstDir, f.getName());
            if (f.isDirectory()) {
                copyDirectoryIfAbsent(f, target);
            } else if (!target.exists()) {
                Files.copy(f.toPath(), target.toPath());
            }
        }
    }

    public static SavedWorld loadWorld(File file) {
        if (file == null || !file.exists() || file.length() == 0) return null;
        try {
            return loadBinarySave(file);
        } catch (Exception e) {
            System.err.println("[WorldSaveManager] Failed to load binary file " + file.getName() + ": " + e.getMessage());
            return null;
        }
    }

    public static SavedWorld loadBinarySave(File file) throws IOException {
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            int magic = dis.readInt();
            if (magic != MAGIC) {
                throw new IOException("Invalid world.jmc magic header: " + Integer.toHexString(magic));
            }

            int version = dis.readInt();
            if (version > FORMAT_VERSION) {
                throw new IOException("Unsupported world save version: " + version + " (max supported: " + FORMAT_VERSION + ")");
            }
            if (version < 3) {
                throw new IOException("Unsupported ancient world save version: " + version + " (min supported: 3)");
            }

            SavedWorld world = new SavedWorld();
            world.formatVersion = version;
            world.name = dis.readUTF();
            world.biome = dis.readUTF();
            world.seed = dis.readLong();
            world.worldTime = dis.readDouble();

            world.playerX = dis.readFloat();
            world.playerY = dis.readFloat();
            world.playerZ = dis.readFloat();
            world.playerYaw = dis.readFloat();
            world.playerPitch = dis.readFloat();

            // Backward compatibility: read and discard obsolete health and hunger ints from v3 and v4 saves
            dis.readInt();
            dis.readInt();

            world.selectedSlot = dis.readInt();

            world.hotbarBlocks = new byte[9];
            for (int i = 0; i < 9; i++) {
                world.hotbarBlocks[i] = dis.readByte();
            }

            world.hotbarCounts = new int[9];
            for (int i = 0; i < 9; i++) {
                world.hotbarCounts[i] = dis.readInt();
            }

            world.createdAt = dis.readUTF();
            world.savedAt = dis.readUTF();

            if (version >= 4) {
                world.worldWidth = dis.readInt();
                world.worldDepth = dis.readInt();
                world.worldHeight = dis.readInt();
                world.generationVersion = dis.readInt();
                world.boundaryType = dis.readUTF();
                world.spawnX = dis.readInt();
                world.spawnY = dis.readInt();
                world.spawnZ = dis.readInt();

                // Validate V4 constraints
                if (world.worldWidth <= 0 || world.worldDepth <= 0 || world.worldHeight <= 0) {
                    throw new IOException("Invalid world dimensions in metadata: " + world.worldWidth + "x" + world.worldDepth + "x" + world.worldHeight);
                }
                if (world.worldHeight != 256) {
                    throw new IOException("Unsupported world vertical height: " + world.worldHeight + " (engine requires 256)");
                }
                if (world.generationVersion < 1) {
                    throw new IOException("Invalid generation version: " + world.generationVersion);
                }
                try {
                    WorldConfiguration.BoundaryType.valueOf(world.boundaryType.toUpperCase());
                } catch (Exception e) {
                    throw new IOException("Invalid boundary type: " + world.boundaryType);
                }
            } else {
                // V3 Legacy Save - unconfigured dimensions
                world.isLegacy = true;
                world.worldWidth = -1;
                world.worldDepth = -1;
                world.worldHeight = 256;
                world.generationVersion = 0;
                world.boundaryType = "UNBOUNDED";
                world.spawnX = (int) world.playerX;
                world.spawnY = (int) world.playerY;
                world.spawnZ = (int) world.playerZ;
            }

            File parentDir = file.getParentFile();
            world.worldDir = parentDir;

            // Load authoritative worldId from sibling world_metadata.json
            File metaFile = new File(parentDir, WORLD_METADATA_FILENAME);
            if (metaFile.exists()) {
                WorldMetadata meta = WorldMetadata.fromJson(WorldStorageDirectory.readStringSafe(metaFile));
                if (meta != null && meta.getWorldId() != null && !meta.getWorldId().isBlank()) {
                    world.worldId = meta.getWorldId();
                }
            }
            if (world.worldId == null || world.worldId.isBlank()) {
                world.worldId = UUID.nameUUIDFromBytes(
                        ((world.name != null ? world.name : "World") + ":" + world.seed)
                                .getBytes(StandardCharsets.UTF_8)).toString();
            }

            return world;
        }
    }

    private static SavedWorld loadLegacyJsonSave(File file) {
        try (FileReader reader = new FileReader(file, StandardCharsets.UTF_8)) {
            SavedWorld world = GSON.fromJson(reader, SavedWorld.class);
            if (world != null) {
                if (world.modifiedBlockStates == null) world.modifiedBlockStates = new HashMap<>();
                if (world.hotbarBlocks == null) world.hotbarBlocks = new byte[9];
                if (world.hotbarCounts == null) world.hotbarCounts = new int[9];
                if (world.worldTime <= 0.0 && world.createdAt == null) world.worldTime = 6000.0;
                world.formatVersion = 3; // Legacy JSON maps to format version 3
                world.isLegacy = true;
                world.worldId = UUID.nameUUIDFromBytes(
                        ((world.name != null ? world.name : "World") + ":" + world.seed)
                                .getBytes(StandardCharsets.UTF_8)).toString();
            }
            return world;
        } catch (Exception e) {
            System.err.println("[WorldSaveManager] Failed to read legacy json save: " + e.getMessage());
            return null;
        }
    }

    // =========================================================================
    // Saving (Atomic, Per-World Scoped, Consistent Failure Contract)
    // =========================================================================

    public static void saveBinaryDirect(SavedWorld world, File targetFile) throws IOException {
        if (world == null) throw new IOException("Cannot save null SavedWorld");
        if (targetFile == null) throw new IOException("Target save file cannot be null");

        File parent = targetFile.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        File tempFile = new File(parent, targetFile.getName() + ".tmp");

        int version = (world.formatVersion != 0) ? world.formatVersion : FORMAT_VERSION;
        String nowStr = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        String createdStr = (world.createdAt != null && !world.createdAt.isEmpty()) ? world.createdAt : nowStr;

        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
            try (DataOutputStream dos = new DataOutputStream(baos)) {
                dos.writeInt(MAGIC);
                dos.writeInt(version);

                dos.writeUTF(world.name != null ? world.name : "World");
                dos.writeUTF(world.biome != null ? world.biome : "Plains");
                dos.writeLong(world.seed);
                dos.writeDouble(world.worldTime);

                dos.writeFloat(world.playerX);
                dos.writeFloat(world.playerY);
                dos.writeFloat(world.playerZ);
                dos.writeFloat(world.playerYaw);
                dos.writeFloat(world.playerPitch);

                // Backward-compatible padding for legacy health and hunger fields
                dos.writeInt(20);
                dos.writeInt(20);

                dos.writeInt(world.selectedSlot);

                for (int i = 0; i < 9; i++) {
                    dos.writeByte(world.hotbarBlocks != null && i < world.hotbarBlocks.length ? world.hotbarBlocks[i] : 0);
                }
                for (int i = 0; i < 9; i++) {
                    dos.writeInt(world.hotbarCounts != null && i < world.hotbarCounts.length ? world.hotbarCounts[i] : 0);
                }

                dos.writeUTF(createdStr);
                dos.writeUTF(nowStr);

                if (version >= 4) {
                    dos.writeInt(world.worldWidth);
                    dos.writeInt(world.worldDepth);
                    dos.writeInt(world.worldHeight);
                    dos.writeInt(world.generationVersion);
                    dos.writeUTF(world.boundaryType != null ? world.boundaryType : WorldConfiguration.BoundaryType.NATURAL.name());
                    dos.writeInt(world.spawnX);
                    dos.writeInt(world.spawnY);
                    dos.writeInt(world.spawnZ);
                }
                dos.flush();
            }

            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                fos.write(baos.toByteArray());
                fos.flush();
                fos.getFD().sync();
            }

            try {
                Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            if (tempFile.exists()) {
                tempFile.delete();
            }
            throw e;
        }

        // Write sibling world_metadata.json atomically, preserving authoritative worldId
        File metaFile = new File(parent, WORLD_METADATA_FILENAME);
        WorldMetadata meta = null;
        if (metaFile.exists()) {
            meta = WorldMetadata.fromJson(WorldStorageDirectory.readStringSafe(metaFile));
            if (meta != null) {
                meta.setWorldName(world.name);
            }
        }
        if (meta == null) {
            String authoritativeId = (world.worldId != null && !world.worldId.isBlank())
                    ? world.worldId
                    : UUID.randomUUID().toString();
            world.worldId = authoritativeId;
            meta = WorldMetadata.createWithId(authoritativeId, world.name, world.seed, world.toWorldConfiguration());
        } else if (world.worldId == null || world.worldId.isBlank()) {
            world.worldId = meta.getWorldId();
        }
        meta.updateTime((long) Math.floor(Math.max(0.0, world.worldTime) / 24000.0) + 1, world.worldTime);
        WorldStorageDirectory.writeStringAtomic(metaFile, meta.toJson());
    }

    /**
     * Builds a point-in-time {@link SavedWorld} snapshot bound to an explicit {@code worldId}.
     */
    public static SavedWorld createSnapshot(String worldId, String name, String biome, long seed,
                                            Player player, double worldTime, ChunkManager chunkManager,
                                            String createdAt) {
        SavedWorld snapshot = new SavedWorld();
        snapshot.formatVersion = FORMAT_VERSION;
        snapshot.worldId = (worldId != null && !worldId.isBlank()) ? worldId.trim() : createNewWorldId();
        snapshot.name = (name != null && !name.isBlank()) ? name.trim() : "World";
        snapshot.biome = (biome != null && !biome.isBlank()) ? biome : "Plains";
        snapshot.seed = seed;
        snapshot.worldTime = worldTime;
        snapshot.createdAt = (createdAt != null) ? createdAt : "";
        if (player != null) {
            snapshot.playerX = player.pos.x;
            snapshot.playerY = player.pos.y;
            snapshot.playerZ = player.pos.z;
            snapshot.playerYaw = player.yaw;
            snapshot.playerPitch = player.pitch;
            snapshot.selectedSlot = player.selectedSlot;
            snapshot.hotbarBlocks = player.hotbarBlocks.clone();
            snapshot.hotbarCounts = player.hotbarCounts.clone();
        }

        if (chunkManager != null && chunkManager.getWorldBounds() != null) {
            WorldConfiguration cfg = chunkManager.getWorldBounds().getConfig();
            snapshot.worldWidth = cfg.width();
            snapshot.worldDepth = cfg.depth();
            snapshot.worldHeight = cfg.height();
            snapshot.generationVersion = cfg.generationVersion();
            snapshot.boundaryType = cfg.boundaryType().name();
            snapshot.spawnX = cfg.spawnX();
            snapshot.spawnY = cfg.spawnY();
            snapshot.spawnZ = cfg.spawnZ();
        } else {
            snapshot.worldWidth = WorldConfiguration.DEFAULT_WIDTH;
            snapshot.worldDepth = WorldConfiguration.DEFAULT_DEPTH;
            snapshot.worldHeight = WorldConfiguration.DEFAULT_HEIGHT;
            snapshot.generationVersion = WorldConfiguration.DEFAULT_GENERATION_VERSION;
            snapshot.boundaryType = WorldConfiguration.BoundaryType.NATURAL.name();
            snapshot.spawnX = WorldConfiguration.DEFAULT_SPAWN_X;
            snapshot.spawnY = WorldConfiguration.DEFAULT_SPAWN_Y;
            snapshot.spawnZ = WorldConfiguration.DEFAULT_SPAWN_Z;
        }
        return snapshot;
    }

    /**
     * Asynchronously saves world metadata, player state, and dirty chunks strictly inside
     * the given world directory. Completes exceptionally if any save operation fails or is rejected.
     */
    public static CompletableFuture<Void> saveWorldAsync(File worldDir, SavedWorld snapshot, ChunkManager chunkManager) {
        if (worldDir == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("World directory cannot be null"));
        }
        if (snapshot == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("SavedWorld snapshot cannot be null"));
        }

        File targetBinary = new File(worldDir, WORLD_BINARY_FILENAME);

        // 1. Snapshot and trigger asynchronous chunk save
        CompletableFuture<Void> chunkSaveFuture = (chunkManager != null)
                ? chunkManager.saveAllModifiedChunksAsync()
                : CompletableFuture.completedFuture(null);

        // 2. Write per-world binary metadata file asynchronously, propagating failures
        CompletableFuture<Void> metaSaveFuture = new CompletableFuture<>();
        try {
            SAVE_EXECUTOR.execute(() -> {
                try {
                    saveBinaryDirect(snapshot, targetBinary);
                    snapshot.worldDir = worldDir;
                    metaSaveFuture.complete(null);
                } catch (IOException | RuntimeException e) {
                    metaSaveFuture.completeExceptionally(
                            new ChunkPersistence.PersistenceException(
                                    "Failed to write world save to " + targetBinary.getPath() + ": " + e.getMessage(), e));
                } catch (Error err) {
                    metaSaveFuture.completeExceptionally(err);
                    throw err;
                }
            });
        } catch (RejectedExecutionException e) {
            metaSaveFuture.completeExceptionally(e);
        }

        return CompletableFuture.allOf(chunkSaveFuture, metaSaveFuture);
    }

    public static CompletableFuture<Void> saveWorldAsync(File savesDir, String worldId, String name, String biome,
                                                         long seed, Player player, double worldTime,
                                                         ChunkManager chunkManager) {
        WorldStorageDirectory storage = resolveWorldDirectory(savesDir, worldId);
        SavedWorld snapshot = createSnapshot(storage.getWorldId(), name, biome, seed, player, worldTime, chunkManager, null);
        return saveWorldAsync(storage.getRootDir(), snapshot, chunkManager);
    }

    public static CompletableFuture<Void> saveWorldAsync(String worldId, String name, String biome, long seed,
                                                         Player player, double worldTime, ChunkManager chunkManager) {
        return saveWorldAsync(DEFAULT_SAVES_DIR, worldId, name, biome, seed, player, worldTime, chunkManager);
    }

    /**
     * Synchronously saves world metadata, player state, and dirty chunks strictly inside
     * the given world directory. Throws {@link ChunkPersistence.PersistenceException} on failure.
     */
    public static void saveWorld(File worldDir, SavedWorld snapshot, ChunkManager chunkManager) {
        try {
            saveWorldAsync(worldDir, snapshot, chunkManager).get(DEFAULT_SAVE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ChunkPersistence.PersistenceException pe) {
                throw pe;
            }
            throw new ChunkPersistence.PersistenceException(
                    "World save failed for " + (worldDir != null ? worldDir.getPath() : "null"), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChunkPersistence.PersistenceException("World save interrupted", e);
        } catch (TimeoutException e) {
            throw new ChunkPersistence.PersistenceException(
                    "World save timed out after " + DEFAULT_SAVE_TIMEOUT_SECONDS + "s", e);
        }
    }

    public static void saveWorld(File savesDir, String worldId, String name, String biome, long seed,
                                 Player player, double worldTime, ChunkManager chunkManager) {
        WorldStorageDirectory storage = resolveWorldDirectory(savesDir, worldId);
        SavedWorld snapshot = createSnapshot(storage.getWorldId(), name, biome, seed, player, worldTime, chunkManager, null);
        saveWorld(storage.getRootDir(), snapshot, chunkManager);
    }

    public static void saveWorld(String worldId, String name, String biome, long seed,
                                 Player player, double worldTime, ChunkManager chunkManager) {
        saveWorld(DEFAULT_SAVES_DIR, worldId, name, biome, seed, player, worldTime, chunkManager);
    }

    /**
     * Saves only the binary/metadata state for a world (used during controlled shutdown when
     * {@link ChunkManager#shutdown()} drains and flushes chunk persistence separately).
     */
    public static void saveWorldMetadataOnly(File worldDir, SavedWorld snapshot) throws IOException {
        if (worldDir == null) throw new IOException("World directory cannot be null");
        if (snapshot == null) throw new IOException("SavedWorld snapshot cannot be null");
        saveBinaryDirect(snapshot, new File(worldDir, WORLD_BINARY_FILENAME));
        snapshot.worldDir = worldDir;
    }

    // =========================================================================
    // Rename & Delete (Strictly Scoped to Single World UUID)
    // =========================================================================

    /**
     * Renames a world's display name WITHOUT changing its UUID or directory path.
     *
     * @return {@code true} if the world existed and was renamed; {@code false} if not found.
     * @throws ChunkPersistence.PersistenceException if the rename write fails.
     */
    public static boolean renameWorld(String worldId, String newName) {
        return renameWorld(DEFAULT_SAVES_DIR, worldId, newName);
    }

    public static boolean renameWorld(File savesDir, String worldId, String newName) {
        if (worldId == null || worldId.isBlank() || newName == null || newName.trim().isEmpty()) {
            return false;
        }
        SavedWorld world = loadWorldById(savesDir, worldId);
        if (world == null || world.worldDir == null) {
            return false;
        }
        world.name = newName.trim();
        File targetBinary = new File(world.worldDir, WORLD_BINARY_FILENAME);
        try {
            saveBinaryDirect(world, targetBinary);
            System.out.println("[WorldSaveManager] Renamed world " + world.worldId + " display name to: " + world.name);
            return true;
        } catch (IOException e) {
            throw new ChunkPersistence.PersistenceException(
                    "Failed to rename world " + world.worldId + ": " + e.getMessage(), e);
        }
    }

    /**
     * Permanently deletes ONLY the world identified by {@code worldId}.
     * Never modifies or removes other worlds in the saves directory.
     *
     * @return {@code true} if the world directory existed and was deleted; {@code false} otherwise.
     */
    public static boolean deleteWorld(String worldId) {
        return deleteWorld(DEFAULT_SAVES_DIR, worldId);
    }

    public static boolean deleteWorld(File savesDir, String worldId) {
        if (worldId == null || worldId.isBlank()) {
            return false;
        }
        File base = (savesDir != null) ? savesDir : DEFAULT_SAVES_DIR;
        Path basePath = base.toPath().toAbsolutePath().normalize();
        Path resolved = resolveDirectChildWorldPath(base, worldId, "deletion");
        File dir = resolved.toFile();
        if (!dir.exists()) {
            // Check if a directory with matching metadata worldId exists (e.g., migrated legacy folder)
            SavedWorld located = loadWorldById(base, worldId);
            if (located == null || located.worldDir == null || !located.worldDir.exists()) {
                return false;
            }
            dir = located.worldDir;
            Path locatedPath = dir.toPath().toAbsolutePath().normalize();
            if (!locatedPath.startsWith(basePath) || locatedPath.equals(basePath)
                    || !basePath.equals(locatedPath.getParent())) {
                throw new SecurityException("Refusing to delete directory outside saves root: " + dir);
            }
        }
        if (Files.isSymbolicLink(dir.toPath())) {
            throw new SecurityException("Refusing to recursively delete symbolic link world directory: " + dir);
        }
        boolean deleted = deleteDirectoryContents(dir);
        if (deleted) {
            System.out.println("[WorldSaveManager] Deleted world " + worldId + " (" + dir.getName() + ").");
        }
        return deleted;
    }

    private static boolean deleteDirectoryContents(File dir) {
        if (dir == null || !dir.exists()) return false;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    deleteDirectoryContents(f);
                }
                f.delete();
            }
        }
        return dir.delete();
    }
}

package com.mcjournal.client;

import com.mcjournal.ChunkManager;
import com.mcjournal.ChunkMeshBuilder;
import com.mcjournal.ChunkPersistence;
import com.mcjournal.ChunkPos;
import com.mcjournal.FluidPhysicsManager;
import com.mcjournal.Item;
import org.joml.Vector3f;

import com.mcjournal.event.*;
import com.mcjournal.storage.WorldStorageDirectory;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.context.*;
import com.mcjournal.world.fauna.FaunaRegistry;
import com.mcjournal.world.fauna.FaunaSystem;
import com.mcjournal.world.landmark.LandmarkRegistry;
import com.mcjournal.world.landmark.WorldLandmark;
import com.mcjournal.world.time.WorldClock;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.lwjgl.glfw.GLFW.*;

/**
 * WorldSession encapsulates the active voxel world lifecycle:
 * chunk streaming, terrain generation, block mutation, physics, fluid dynamics,
 * dropped entities, particle simulation, and persistence.
 */
public class WorldSession implements WorldContextProvider {
    private static final double TICK_DURATION = 0.050; // 50ms = 20 TPS

    private ChunkManager chunkManager;
    private final BlockPlacementManager blockPlacementManager;
    private final FluidPhysicsManager fluidPhysicsManager;
    private final ItemEntityManager itemEntityManager;
    private final ParticleManager particleManager;

    private String currentBiome = "Plains";
    private String currentWorldName = "Journal World";
    private long currentSeed = 4242;
    private boolean inWorld = false;

    /**
     * Structured result for a single world save operation.
     */
    public record WorldSaveResult(boolean success, List<String> errors) {
        public WorldSaveResult {
            errors = (errors != null) ? List.copyOf(errors) : List.of();
        }
    }

    /**
     * Structured result for shutting down a world session cleanly or reporting failures.
     */
    public record WorldShutdownReport(boolean clean, WorldSaveResult saveResult,
                                      ChunkPersistence.ShutdownReport chunkShutdownReport) {
        public String summary() {
            if (clean) return "World shut down cleanly.";
            StringBuilder sb = new StringBuilder("World did NOT shut down cleanly:");
            if (saveResult != null && !saveResult.success()) {
                sb.append(" saveErrors=").append(saveResult.errors());
            }
            if (chunkShutdownReport != null && !chunkShutdownReport.clean()) {
                sb.append(" ").append(chunkShutdownReport.summary());
            }
            return sb.toString();
        }
    }

    // Readiness Subsystems: Metadata, Storage, Clock & Landmarks
    private WorldMetadata metadata;
    private WorldStorageDirectory storageDirectory;
    private LandmarkRegistry landmarkRegistry;
    private WorldClock worldClock = new WorldClock(6000.0);
    private com.mcjournal.world.environment.RegionalWeatherModel weatherModel;
    private com.mcjournal.world.environment.EnvironmentSampler environmentSampler;
    private FaunaSystem faunaSystem;
    private boolean faunaSaveBlocked = false;
    private final com.mcjournal.world.environment.MutableEnvironment faunaScratchEnv =
            new com.mcjournal.world.environment.MutableEnvironment();
    private Player currentPlayer;
    private WorldShutdownReport lastShutdownReport;
    private String worldCreatedAt = "";
    private int prevBlockX = Integer.MIN_VALUE;
    private int prevBlockY = Integer.MIN_VALUE;
    private int prevBlockZ = Integer.MIN_VALUE;
    private String currentBiomeId = "plains";

    public WorldSession() {
        this.blockPlacementManager = new BlockPlacementManager();
        this.fluidPhysicsManager = new FluidPhysicsManager();
        this.itemEntityManager = new ItemEntityManager();
        this.particleManager = new ParticleManager();
    }

    public void init() {
        itemEntityManager.init();
        particleManager.init();
    }

    public boolean isInWorld() {
        return inWorld;
    }

    public ChunkManager getChunkManager() {
        return chunkManager;
    }

    public BlockPlacementManager getBlockPlacementManager() {
        return blockPlacementManager;
    }

    public FluidPhysicsManager getFluidPhysicsManager() {
        return fluidPhysicsManager;
    }

    public ItemEntityManager getItemEntityManager() {
        return itemEntityManager;
    }

    public ParticleManager getParticleManager() {
        return particleManager;
    }

    public WorldMetadata getMetadata() {
        return metadata;
    }

    public WorldStorageDirectory getStorageDirectory() {
        return storageDirectory;
    }

    public LandmarkRegistry getLandmarkRegistry() {
        return landmarkRegistry;
    }

    public WorldClock getWorldClock() {
        return worldClock;
    }

    public com.mcjournal.world.environment.RegionalWeatherModel getWeatherModel() {
        return weatherModel;
    }

    public com.mcjournal.world.environment.EnvironmentSampler getEnvironmentSampler() {
        return environmentSampler;
    }

    public FaunaSystem getFaunaSystem() {
        return faunaSystem;
    }

    public boolean isFaunaSaveBlocked() {
        return faunaSaveBlocked;
    }

    public String getWorldId() {
        return (metadata != null) ? metadata.getWorldId() : null;
    }

    public WorldShutdownReport getLastShutdownReport() {
        return lastShutdownReport;
    }

    @Override
    public WorldContext getCurrentContext() {
        if (!inWorld || chunkManager == null || currentPlayer == null) {
            return WorldContext.UNAVAILABLE;
        }
        WorldLocation loc = getPlayerLocation();
        WorldLandmark nearestLm = (landmarkRegistry != null)
            ? landmarkRegistry.getNearestDiscoveredLandmark(loc.x(), loc.y(), loc.z(), 64.0).orElse(null)
            : null;

        return new WorldContext(
            getWorldId(),
            currentWorldName,
            loc,
            (worldClock != null) ? worldClock.getDay() : 1,
            (worldClock != null) ? worldClock.getTimeOfDayTicks() : 6000.0,
            (worldClock != null) ? worldClock.getFormattedTime() : "Day 1 — 12:00",
            currentBiome,
            nearestLm,
            true
        );
    }

    @Override
    public WorldLocation getPlayerLocation() {
        if (!inWorld || currentPlayer == null) return WorldLocation.empty();
        return WorldLocation.of(
            getWorldId(),
            currentPlayer.pos.x,
            currentPlayer.pos.y,
            currentPlayer.pos.z,
            currentBiomeId,
            currentBiome
        );
    }

    @Override
    public boolean isContextAvailable() {
        return inWorld && chunkManager != null;
    }

    public String getCurrentBiome() {
        return currentBiome;
    }

    public String getCurrentWorldName() {
        return currentWorldName;
    }

    public long getCurrentSeed() {
        return currentSeed;
    }

    public void setRenderDistance(int renderDistance) {
        if (chunkManager != null) {
            chunkManager.setRenderDistance(renderDistance);
        }
    }

    public void enterWorld(long seed, String worldName, String biome, WorldSaveManager.SavedWorld existingSave,
                           Player player, Camera camera, ChunkRenderer chunkRenderer,
                           GameSettings settings, AtmosphericTimeSystem atmosphericSystem) {
        enterWorld(WorldSaveManager.DEFAULT_SAVES_DIR, seed, worldName, biome, existingSave,
                player, camera, chunkRenderer, settings, atmosphericSystem);
    }

    public void enterWorld(long seed, String worldName, String biome, WorldSaveManager.SavedWorld existingSave,
                           Player player, Camera camera, ChunkRenderer chunkRenderer,
                           GameSettings settings, AtmosphericTimeSystem atmosphericSystem,
                           int worldSize, com.mcjournal.world.WorldConfiguration.BoundaryType boundaryType) {
        enterWorld(WorldSaveManager.DEFAULT_SAVES_DIR, seed, worldName, biome, existingSave,
                player, camera, chunkRenderer, settings, atmosphericSystem, worldSize, boundaryType);
    }

    /**
     * Enters a world session, initializing chunks, weather, and environment sampling.
     *
     * <p><strong>Precondition:</strong> Callers switching away from an already-active world on this
     * {@code WorldSession} must invoke {@link #saveAndQuit(Player, double)} first; direct world
     * switching without {@code saveAndQuit()} is a pre-existing unsafe path.</p>
     *
     * <p>If initialization fails after creating the new {@link ChunkManager},
     * {@link com.mcjournal.world.environment.RegionalWeatherModel}, or
     * {@link com.mcjournal.world.environment.EnvironmentSampler}, those newly created resources
     * are shut down and discarded without attaching them to this session or disturbing any
     * previously held session references.</p>
     */
    public void enterWorld(File savesDir, long seed, String worldName, String biome, WorldSaveManager.SavedWorld existingSave,
                           Player player, Camera camera, ChunkRenderer chunkRenderer,
                           GameSettings settings, AtmosphericTimeSystem atmosphericSystem) {
        enterWorld(savesDir, seed, worldName, biome, existingSave, player, camera, chunkRenderer,
                settings, atmosphericSystem,
                com.mcjournal.world.WorldConfiguration.DEFAULT_WIDTH,
                com.mcjournal.world.WorldConfiguration.BoundaryType.NATURAL);
    }

    public void enterWorld(File savesDir, long seed, String worldName, String biome, WorldSaveManager.SavedWorld existingSave,
                           Player player, Camera camera, ChunkRenderer chunkRenderer,
                           GameSettings settings, AtmosphericTimeSystem atmosphericSystem,
                           int worldSize, com.mcjournal.world.WorldConfiguration.BoundaryType boundaryType) {
        this.currentBiome = biome;
        this.currentWorldName = worldName;
        this.currentSeed = seed;
        this.worldCreatedAt = (existingSave != null && existingSave.createdAt != null) ? existingSave.createdAt : "";

        com.mcjournal.world.WorldConfiguration worldConfig;
        if (existingSave == null) {
            int safeSize = (worldSize > 0) ? worldSize : com.mcjournal.world.WorldConfiguration.DEFAULT_WIDTH;
            com.mcjournal.world.WorldConfiguration.BoundaryType safeBoundary =
                    (boundaryType != null) ? boundaryType : com.mcjournal.world.WorldConfiguration.BoundaryType.NATURAL;
            // Newly created worlds opt into CURRENT_GENERATION_VERSION (V7 as of E5.5 Stage 7).
            worldConfig = new com.mcjournal.world.WorldConfiguration(
                    safeSize, safeSize, com.mcjournal.world.WorldConfiguration.DEFAULT_HEIGHT,
                    seed, com.mcjournal.world.WorldConfiguration.CURRENT_GENERATION_VERSION,
                    safeBoundary, safeSize / 2,
                    com.mcjournal.world.WorldConfiguration.DEFAULT_SPAWN_Y, safeSize / 2
            );
        } else if (!existingSave.isLegacy()) {
            // Existing V4+ format saves strictly preserve their persisted generationVersion (e.g. 1..6).
            worldConfig = existingSave.toWorldConfiguration();
        } else {
            // Pre-V4 legacy worlds remain pinned to V1 generation parity.
            worldConfig = com.mcjournal.world.WorldConfiguration.createDefault(seed);
        }
        com.mcjournal.world.WorldBounds worldBounds = new com.mcjournal.world.WorldBounds(worldConfig);

        this.currentPlayer = player;

        // Authoritative stable UUID identity: never derive storage path from display name!
        String resolvedWorldId = (existingSave != null && existingSave.worldId != null && !existingSave.worldId.isBlank())
                ? existingSave.worldId.trim()
                : WorldSaveManager.createNewWorldId();

        if (existingSave != null && existingSave.worldDir != null) {
            this.storageDirectory = new WorldStorageDirectory(existingSave.worldDir);
        } else {
            this.storageDirectory = WorldSaveManager.resolveWorldDirectory(savesDir, resolvedWorldId);
        }
        File worldDir = storageDirectory.getRootDir();

        System.out.println("[WorldSession] Initializing finite world: '" + worldName + "' [id=" + resolvedWorldId
                + "] (" + worldConfig.width() + "x" + worldConfig.depth() + "x" + worldConfig.height() + ", Seed: " + seed + ")...");

        // Initialize or resolve decoupled WorldMetadata using the authoritative worldId
        if (storageDirectory.getMetadataFile().exists()) {
            this.metadata = WorldMetadata.fromJson(WorldStorageDirectory.readStringSafe(storageDirectory.getMetadataFile()));
            if (this.metadata == null) {
                this.metadata = WorldMetadata.createWithId(resolvedWorldId, worldName, seed, worldConfig);
            }
        } else if (existingSave != null) {
            this.metadata = WorldMetadata.createWithId(resolvedWorldId, worldName, seed, worldConfig);
            this.metadata.updateTime((long) Math.floor(Math.max(0.0, existingSave.worldTime) / 24000.0) + 1, existingSave.worldTime);
        } else {
            this.metadata = WorldMetadata.createWithId(resolvedWorldId, worldName, seed, worldConfig);
        }
        if (this.metadata.getWorldName() != null && !this.metadata.getWorldName().isBlank() && existingSave != null) {
            this.metadata.setWorldName(worldName);
        }

        // Initialize decoupled WorldClock & sync with atmospheric system
        this.worldClock = (atmosphericSystem != null) ? atmosphericSystem.getClock() : new WorldClock();
        this.worldClock.setWorldId(metadata.getWorldId());
        if (existingSave != null) {
            this.worldClock.setTotalTicks(existingSave.worldTime);
        }

        // Initialize Landmark Registry
        this.landmarkRegistry = new LandmarkRegistry(metadata.getWorldId());
        if (storageDirectory.getLandmarksFile().exists()) {
            this.landmarkRegistry.loadFromJson(WorldStorageDirectory.readStringSafe(storageDirectory.getLandmarksFile()));
        }

        // Propagate worldId to managers
        this.blockPlacementManager.setWorldId(metadata.getWorldId());
        this.itemEntityManager.setWorldId(metadata.getWorldId());

        ChunkManager newChunkManager = null;
        com.mcjournal.world.environment.RegionalWeatherModel newWeatherModel = null;
        com.mcjournal.world.environment.EnvironmentSampler newEnvironmentSampler = null;
        boolean committed = false;
        try {
            newChunkManager = new ChunkManager(settings.renderDistance, seed, worldDir, worldBounds);
            newWeatherModel = new com.mcjournal.world.environment.RegionalWeatherModel(seed);
            newEnvironmentSampler = new com.mcjournal.world.environment.EnvironmentSampler(
                newWeatherModel, newChunkManager.getGenerator(), worldBounds
            );

            // 1. If loading an existing save, apply all persisted voxel block changes
            if (existingSave != null) {
                Map<String, com.mcjournal.block.BlockState> deltas = existingSave.getBlockStateDeltas();
                if (deltas != null && !deltas.isEmpty()) {
                    System.out.println("[WorldSession] Restoring " + deltas.size() + " modified world block states from save file...");
                    newChunkManager.applyModifiedBlockStates(deltas);
                }
            }

            // 2. Clear previous GPU meshes and synchronously load initial spawn chunk neighborhood
            if (chunkRenderer != null) {
                chunkRenderer.cleanup();
            }
            int defaultSpawnX = worldConfig.spawnX();
            int defaultSpawnY = worldConfig.spawnY();
            int defaultSpawnZ = worldConfig.spawnZ();

            // Terrain-aware safe spawn resolution for fresh world initialization
            if (existingSave == null) {
                com.mcjournal.world.terrain.SpawnLocator.SpawnPosition safeSpawn =
                    com.mcjournal.world.terrain.SpawnLocator.findSafeSpawn(newChunkManager.getGenerator(), worldBounds);
                defaultSpawnX = safeSpawn.x();
                defaultSpawnY = safeSpawn.y();
                defaultSpawnZ = safeSpawn.z();
            }

            float targetPlayerX = (existingSave != null ? existingSave.playerX : defaultSpawnX + 0.5f);
            float targetPlayerY = (existingSave != null ? existingSave.playerY : (float) defaultSpawnY);
            float targetPlayerZ = (existingSave != null ? existingSave.playerZ : defaultSpawnZ + 0.5f);

            // Validate spawn coordinates against world bounds using complete player AABB
            if (!worldBounds.isPlayerAABBInsideWorld(targetPlayerX, targetPlayerY, targetPlayerZ)) {
                targetPlayerX = defaultSpawnX;
                targetPlayerY = defaultSpawnY;
                targetPlayerZ = defaultSpawnZ;
            }

            int spawnCx = Math.floorDiv((int) targetPlayerX, 16);
            int spawnCz = Math.floorDiv((int) targetPlayerZ, 16);
            newChunkManager.waitForInitialChunks(spawnCx, spawnCz, 3); // 7x7 core chunks generated & meshed

            // Upload initial spawn meshes to GPU
            if (chunkRenderer != null) {
                ChunkPos uploadPos;
                while ((uploadPos = newChunkManager.pollPendingMeshUpload()) != null) {
                    ChunkMeshBuilder.MeshData mesh = newChunkManager.getChunkMesh(uploadPos);
                    if (mesh != null) {
                        chunkRenderer.uploadChunkMesh(uploadPos, mesh);
                        newChunkManager.markGpuLoaded(uploadPos);
                    }
                }
            }

            // 3. Restore or compute player spawn position, stats & time of day
            if (existingSave != null) {
                if (atmosphericSystem != null) {
                    atmosphericSystem.setWorldTimeTicks(existingSave.worldTime);
                }
                float px = existingSave.playerX;
                float py = existingSave.playerY;
                float pz = existingSave.playerZ;

                // Validate complete player AABB against loaded world configuration
                if (!worldBounds.isPlayerAABBInsideWorld(px, py, pz)) {
                    System.out.println("[WorldSession] Saved player AABB at (" + px + ", " + py + ", " + pz + ") extends outside world bounds! Relocating to spawn (" + defaultSpawnX + ", " + defaultSpawnY + ", " + defaultSpawnZ + ")...");
                    px = defaultSpawnX;
                    py = (float) defaultSpawnY;
                    pz = defaultSpawnZ;
                }

                player.pos.set(px, py, pz);
                player.prevPos.set(px, py, pz);
                player.yaw = existingSave.playerYaw;
                player.pitch = existingSave.playerPitch;
                player.selectedSlot = Math.clamp(existingSave.selectedSlot, 0, 8);
                if (existingSave.hotbarBlocks != null && existingSave.hotbarCounts != null) {
                    System.arraycopy(existingSave.hotbarBlocks, 0, player.hotbarBlocks, 0, 9);
                    System.arraycopy(existingSave.hotbarCounts, 0, player.hotbarCounts, 0, 9);
                    for (int i = 0; i < 9; i++) {
                        if (Item.isLegacyTool(player.hotbarBlocks[i])) {
                            // Safely sanitize legacy tool items from older save files
                            player.hotbarBlocks[i] = 0;
                            player.hotbarCounts[i] = 0;
                        }
                    }
                } else {
                    Arrays.fill(player.hotbarBlocks, (byte) 0);
                    Arrays.fill(player.hotbarCounts, 0);
                }

                player.velocity.set(0, 0, 0);

                camera.setYaw(player.yaw);
                camera.setPitch(player.pitch);
                System.out.println("[WorldSession] 🚀 Restored player state at (" +
                        String.format("%.1f, %.1f, %.1f", player.pos.x, player.pos.y, player.pos.z) + ", Time: " +
                        String.format("%.0f", atmosphericSystem != null ? atmosphericSystem.getWorldTimeTicks() : 6000.0) + " ticks)!");
            } else {
                if (atmosphericSystem != null) {
                    atmosphericSystem.setWorldTimeTicks(6000.0); // Day 1 baseline
                }

                // Terrain-aware safe surface spawn for new world
                float spawnX = defaultSpawnX + 0.5f;
                float spawnY = (float) defaultSpawnY;
                float spawnZ = defaultSpawnZ + 0.5f;

                player.pos.set(spawnX, spawnY, spawnZ);
                player.prevPos.set(spawnX, spawnY, spawnZ);
                player.yaw = 0;
                player.pitch = 0;
                player.velocity.set(0, 0, 0);
                player.selectedSlot = 0;
                Arrays.fill(player.hotbarBlocks, (byte) 0);
                Arrays.fill(player.hotbarCounts, 0);

                camera.setYaw(0);
                camera.setPitch(0);

                // Immediately save initial state (preserves pre-existing inWorld==false timing)
                save(player, atmosphericSystem != null ? atmosphericSystem.getWorldTimeTicks() : 6000.0);
                System.out.println("[WorldSession] 🚀 Spawned into fresh World at Y=" + spawnY + "!");
            }

            this.particleManager.clear();
            boolean newFaunaSaveBlocked = false;
            FaunaSystem newFaunaSystem = new FaunaSystem(
                seed,
                FaunaRegistry.createDefaultRegistry(),
                RenderingConfig.faunaMaxEntities,
                RenderingConfig.faunaMinSpawnRadius,
                RenderingConfig.faunaMaxSpawnRadius,
                RenderingConfig.faunaDespawnRadius
            );
            File faunaFile = storageDirectory.getFaunaFile();
            if (faunaFile.exists()) {
                String faunaJson = WorldStorageDirectory.readStringSafe(faunaFile);
                boolean loadedOk = faunaJson != null && newFaunaSystem.loadFromJson(
                    faunaJson,
                    metadata.getWorldId(),
                    newChunkManager.getWorldBounds()
                );
                if (!loadedOk) {
                    newFaunaSaveBlocked = true;
                    String reason = (faunaJson == null)
                            ? "Could not read fauna.json"
                            : String.valueOf(newFaunaSystem.getLastLoadError());
                    System.err.println("[WorldSession] ERROR: Rejected fauna.json for world '" + currentWorldName
                            + "' [" + metadata.getWorldId() + "]: " + reason
                            + ". Original file preserved; fauna autosave blocked for this session.");
                    backupRejectedFaunaFile(faunaFile);
                }
            }
            this.faunaSaveBlocked = newFaunaSaveBlocked;
            this.faunaSystem = newFaunaSystem;
            this.chunkManager = newChunkManager;
            this.weatherModel = newWeatherModel;
            this.environmentSampler = newEnvironmentSampler;
            this.inWorld = true;
            committed = true;
        } finally {
            if (!committed) {
                newEnvironmentSampler = null;
                newWeatherModel = null;
                if (newChunkManager != null) {
                    try {
                        newChunkManager.shutdown();
                    } catch (Throwable cleanupErr) {
                        System.err.println("[WorldSession] ERROR: Failed to clean up partial ChunkManager: " + cleanupErr.getMessage());
                    }
                }
            }
        }
        EventBus.getInstance().post(new WorldLoadedEvent(
            metadata != null ? metadata.getWorldId() : "default-world-id",
            currentWorldName,
            seed,
            worldClock != null ? worldClock.getTotalTicks() : 6000.0
        ));
    }

    public void tick(Player player, Camera camera, InputHandler input,
                     FirstPersonHandRenderer handRenderer, ChunkRenderer chunkRenderer,
                     GameInputSystem inputSystem) {
        if (!inWorld || chunkManager == null || player == null) return;

        boolean forward = input.isKeyDown(GLFW_KEY_W);
        boolean backward = input.isKeyDown(GLFW_KEY_S);
        boolean left = input.isKeyDown(GLFW_KEY_A);
        boolean right = input.isKeyDown(GLFW_KEY_D);
        boolean jump = input.isKeyDown(GLFW_KEY_SPACE);
        boolean sprint = input.isKeyDown(GLFW_KEY_LEFT_CONTROL);
        boolean sneak = input.isKeyDown(GLFW_KEY_LEFT_SHIFT);

        player.updateTick(chunkManager, forward, backward, left, right, jump, sprint, sneak);

        // 1. Spatial Movement & Biome Transition Tracking
        int curBx = (int) Math.floor(player.pos.x);
        int curBy = (int) Math.floor(player.pos.y);
        int curBz = (int) Math.floor(player.pos.z);
        if (curBx != prevBlockX || curBy != prevBlockY || curBz != prevBlockZ) {
            EventBus.getInstance().post(new PlayerMovedEvent(
                getWorldId(),
                prevBlockX != Integer.MIN_VALUE ? prevBlockX : curBx,
                prevBlockY != Integer.MIN_VALUE ? prevBlockY : curBy,
                prevBlockZ != Integer.MIN_VALUE ? prevBlockZ : curBz,
                player.pos.x, player.pos.y, player.pos.z
            ));

            // Discrete Biome Transition Resolution (V6 uses authoritative resolver; V1-V5 frozen)
            if (chunkManager != null && chunkManager.getGenerator() != null) {
                com.mcjournal.TerrainGenerator gen = chunkManager.getGenerator();
                Biome sampled = gen.isGeographyV6()
                    ? gen.resolveBiomeAt(curBx, curBz)
                    : gen.getBiomeSampler().getBiome(curBx, curBz);
                if (sampled != null && !sampled.getId().equals(currentBiomeId)) {
                    String prevBiome = currentBiomeId;
                    this.currentBiomeId = sampled.getId();
                    this.currentBiome = sampled.getDisplayName();
                    EventBus.getInstance().post(new BiomeEnteredEvent(
                        getWorldId(),
                        prevBiome,
                        currentBiomeId,
                        currentBiome
                    ));
                }
            }

            // Proximity Landmark Discovery
            if (landmarkRegistry != null) {
                landmarkRegistry.checkDiscoveryProximity(player.pos.x, player.pos.y, player.pos.z, 32.0);
            }

            this.prevBlockX = curBx;
            this.prevBlockY = curBy;
            this.prevBlockZ = curBz;
        }

        // Stream chunks dynamically based on player position & look direction
        int playerCx = Math.floorDiv((int) Math.floor(player.pos.x), 16);
        int playerCz = Math.floorDiv((int) Math.floor(player.pos.z), 16);
        Vector3f look = camera.getLookDirection();
        chunkManager.updatePlayerPosition(playerCx, playerCz, look.x, look.z);

        // Place blocks (RMB) from inventory with fluid physics
        boolean rmb = input.isMouseButtonDown(GLFW_MOUSE_BUTTON_2);
        blockPlacementManager.update(chunkManager, chunkRenderer, particleManager, fluidPhysicsManager, handRenderer, player, camera, rmb);

        // Update Fluid Physics Simulation (Water flows, cascades, and fills cavities)
        fluidPhysicsManager.updateTicks(chunkManager, chunkRenderer, particleManager);

        // Update Dropped Item Entities simulation & player magnet
        itemEntityManager.update(TICK_DURATION, chunkManager, player);

        // Update Particle simulation (splash debris + M8 bounded ambient environmental particles)
        particleManager.update(TICK_DURATION, chunkManager);
        particleManager.updateAmbient(TICK_DURATION, chunkManager,
                player.pos.x, player.pos.y + Player.EYE_HEIGHT, player.pos.z,
                particleManager.getLastSunDirY());

        // Update Biome Fauna simulation (20 TPS pure-CPU ecology, AI, weather/time reactions)
        if (RenderingConfig.faunaEnabled && faunaSystem != null) {
            float stormIntensity = 0.0f;
            float windStrength = RenderingConfig.m5WindStrength;
            double todTicks = (worldClock != null) ? worldClock.getTimeOfDayTicks() : 6000.0;
            int currentDay = (worldClock != null) ? (int) worldClock.getDay() : 1;
            if (environmentSampler != null && worldClock != null) {
                environmentSampler.sample(worldClock.getTotalTicks(),
                        player.pos.x, player.pos.y + Player.EYE_HEIGHT, player.pos.z,
                        chunkManager, com.mcjournal.world.environment.WeatherEvalContext.NATURAL, faunaScratchEnv);
                stormIntensity = (float) faunaScratchEnv.stormIntensity;
                windStrength = (float) faunaScratchEnv.outdoorWindStrength;
            }
            faunaSystem.update(TICK_DURATION, chunkManager,
                    player.pos.x, player.pos.y, player.pos.z,
                    sneak, sprint, todTicks, currentDay, stormIntensity, windStrength);
        }
    }

    public void prepareRender(ChunkRenderer chunkRenderer) {
        if (!inWorld || chunkManager == null || chunkRenderer == null) return;

        // 1. Asynchronously process dirty chunks from block mutations & fluid updates
        chunkManager.processDirtyChunks();

        // 2. Drain pending GPU unloads and budgeted GPU uploads
        chunkManager.processGpuUnloads(chunkRenderer);
        chunkManager.processGpuUploads(chunkRenderer);
    }

    public WorldSaveResult save(Player player, double worldTimeTicks) {
        return saveInternal(player, worldTimeTicks, true);
    }

    private WorldSaveResult saveInternal(Player player, double worldTimeTicks, boolean saveChunksNow) {
        List<String> errors = new ArrayList<>();
        if (!inWorld || chunkManager == null || storageDirectory == null) {
            return new WorldSaveResult(true, errors);
        }

        String wid = getWorldId();
        if (metadata != null && worldClock != null) {
            metadata.updateTime(worldClock.getDay(), worldTimeTicks);
            try {
                WorldStorageDirectory.writeStringAtomic(storageDirectory.getMetadataFile(), metadata.toJson());
            } catch (Exception e) {
                String msg = "Failed to write world_metadata.json: " + e.getMessage();
                errors.add(msg);
                System.err.println("[WorldSession] ERROR: " + msg);
            }
        }
        if (landmarkRegistry != null) {
            try {
                WorldStorageDirectory.writeStringAtomic(storageDirectory.getLandmarksFile(), landmarkRegistry.toJson());
            } catch (Exception e) {
                String msg = "Failed to write landmarks.json: " + e.getMessage();
                errors.add(msg);
                System.err.println("[WorldSession] ERROR: " + msg);
            }
        }
        if (faunaSystem != null) {
            if (faunaSaveBlocked) {
                System.err.println("[WorldSession] WARNING: Skipping fauna.json write because the original file failed to load.");
            } else {
                try {
                    WorldStorageDirectory.writeStringAtomic(storageDirectory.getFaunaFile(), faunaSystem.toJson(wid));
                } catch (Exception e) {
                    String msg = "Failed to write fauna.json: " + e.getMessage();
                    errors.add(msg);
                    System.err.println("[WorldSession] ERROR: " + msg);
                }
            }
        }

        WorldSaveManager.SavedWorld snapshot = WorldSaveManager.createSnapshot(
                wid,
                currentWorldName,
                currentBiome,
                currentSeed,
                player,
                worldTimeTicks,
                chunkManager,
                worldCreatedAt
        );

        try {
            if (saveChunksNow) {
                WorldSaveManager.saveWorld(storageDirectory.getRootDir(), snapshot, chunkManager);
            } else {
                WorldSaveManager.saveWorldMetadataOnly(storageDirectory.getRootDir(), snapshot);
            }
        } catch (Exception e) {
            String msg = "Failed to save world state for '" + currentWorldName + "' [" + wid + "]: " + e.getMessage();
            errors.add(msg);
            System.err.println("[WorldSession] ERROR: " + msg);
        }

        if (errors.isEmpty()) {
            EventBus.getInstance().post(new WorldSavedEvent(
                    wid,
                    currentWorldName,
                    storageDirectory.getRootDir().getAbsolutePath()
            ));
        }

        return new WorldSaveResult(errors.isEmpty(), errors);
    }

    public WorldShutdownReport saveAndQuit(Player player, double worldTimeTicks) {
        WorldSaveResult saveResult = new WorldSaveResult(true, List.of());
        ChunkPersistence.ShutdownReport chunkReport = null;

        if (inWorld) {
            // Save metadata/landmarks/world.jmc first, then run controlled chunk shutdown
            // which stops accepting new saves, captures remaining dirty chunks, drains, verifies, syncs, and closes.
            saveResult = saveInternal(player, worldTimeTicks, false);
            String wid = getWorldId();
            inWorld = false;
            particleManager.clear();
            EventBus.getInstance().post(new WorldUnloadedEvent(wid));
        }
        if (chunkManager != null) {
            chunkReport = chunkManager.shutdown();
            chunkManager = null;
        }
        environmentSampler = null;
        weatherModel = null;
        if (faunaSystem != null) {
            faunaSystem.clear();
            faunaSystem = null;
        }
        faunaSaveBlocked = false;
        currentPlayer = null;
        prevBlockX = Integer.MIN_VALUE;
        prevBlockY = Integer.MIN_VALUE;
        prevBlockZ = Integer.MIN_VALUE;

        boolean clean = saveResult.success() && (chunkReport == null || chunkReport.clean());
        lastShutdownReport = new WorldShutdownReport(clean, saveResult, chunkReport);
        if (!clean) {
            System.err.println("[WorldSession] ERROR: " + lastShutdownReport.summary());
        }
        return lastShutdownReport;
    }

    private void backupRejectedFaunaFile(File faunaFile) {
        try {
            File backupFile = new File(faunaFile.getParentFile(),
                    faunaFile.getName() + ".corrupt." + System.currentTimeMillis() + ".bak");
            java.nio.file.Files.copy(faunaFile.toPath(), backupFile.toPath());
            System.err.println("[WorldSession] Backed up rejected fauna.json to " + backupFile.getAbsolutePath());
        } catch (Exception backupErr) {
            System.err.println("[WorldSession] ERROR: Failed to back up rejected fauna.json: " + backupErr.getMessage());
        }
    }

    public WorldShutdownReport shutdown(Player player, double worldTimeTicks) {
        WorldShutdownReport report = saveAndQuit(player, worldTimeTicks);
        itemEntityManager.cleanup();
        particleManager.cleanup();
        return report;
    }
}

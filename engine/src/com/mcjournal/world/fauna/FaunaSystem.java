package com.mcjournal.world.fauna;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcjournal.ChunkManager;
import com.mcjournal.SkyVisibilityCalculator;
import com.mcjournal.TerrainGenerator;
import com.mcjournal.block.BlockState;
import com.mcjournal.world.WorldBounds;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.terrain.WorldHydrologyField;

import java.util.*;

/**
 * Authoritative pure-CPU biome fauna simulation designed for 20 TPS fixed-step ticking.
 *
 * <p>Zero LWJGL/GL dependencies and zero per-tick heap allocations in steady-state updates.
 * Respects {@link WorldBounds}, checks loaded chunks only, and classifies water and leaves
 * before solid voxels.</p>
 */
public final class FaunaSystem {

    public static final int FORMAT_VERSION = 2;
    public static final int DEFAULT_MAX_ENTITIES = 64;
    public static final double DEFAULT_MIN_SPAWN_RADIUS = 16.0;
    public static final double DEFAULT_MAX_SPAWN_RADIUS = 68.0;
    public static final double DEFAULT_DESPAWN_RADIUS = 96.0;
    public static final double DEFAULT_SIGHTING_RADIUS = 24.0;

    private static final float GRAVITY = 18.0f;
    private static final float FADE_IN_SPEED = 1.4f;
    private static final float FADE_OUT_SPEED = 1.2f;
    private static final float UNLOADED_GRACE_SECONDS = 4.0f;
    private static final float SPAWN_CHECK_INTERVAL = 0.50f;
    private static final int SPAWN_ATTEMPTS_PER_CYCLE = 6;
    private static final float HERD_COHESION_RADIUS = 18.0f;
    private static final float MIN_SPAWN_SEPARATION_SQ = 10.0f * 10.0f;
    private static final float HALF_PI = (float) (Math.PI * 0.5);
    private static final float TWO_PI = (float) (Math.PI * 2.0);
    private static final Gson GSON = new Gson();

    private final FaunaRegistry registry;
    private final List<FaunaEntity> entities = new ArrayList<>();
    private final List<FaunaEntity> entitiesView = Collections.unmodifiableList(entities);
    private final Map<String, FaunaSighting> sightings = new LinkedHashMap<>();
    private final Map<String, FaunaSighting> sightingsView = Collections.unmodifiableMap(sightings);

    // Pre-allocated scratch buffers to avoid hot-path allocations.
    private final int[] colScratch = new int[4];       // [0]=groundTopY, [1]=waterSurfaceY, [2]=waterDepth, [3]=hasWater(0/1)
    private final int[] neighborColScratch = new int[4];
    private final double[] sepScratch = new double[2]; // [0]=sepX, [1]=sepZ
    private float[] weightScratch = new float[16];
    private FaunaSpecies[] speciesScratch = new FaunaSpecies[16];

    private long rngState;
    private long nextEntityId = 1L;
    private long tickCounter;
    private float spawnTimer;

    private int maxEntities;
    private double minSpawnRadius;
    private double maxSpawnRadius;
    private double despawnRadius;
    private double sightingRadius = DEFAULT_SIGHTING_RADIUS;
    private boolean autoSpawnEnabled = true;
    private String lastLoadError = null;

    public FaunaSystem(long seed) {
        this(seed, FaunaRegistry.createDefaultRegistry());
    }

    public FaunaSystem(long seed, FaunaRegistry registry) {
        this(seed, registry, DEFAULT_MAX_ENTITIES,
                DEFAULT_MIN_SPAWN_RADIUS, DEFAULT_MAX_SPAWN_RADIUS, DEFAULT_DESPAWN_RADIUS);
    }

    public FaunaSystem(
            long seed,
            FaunaRegistry registry,
            int maxEntities,
            double minSpawnRadius,
            double maxSpawnRadius,
            double despawnRadius
    ) {
        this.rngState = seed ^ 0x9E3779B97F4A7C15L;
        if (this.rngState == 0L) this.rngState = 0x6A09E667F3BCC909L;
        this.registry = (registry != null) ? registry : FaunaRegistry.createDefaultRegistry();
        this.maxEntities = Math.max(1, maxEntities);
        this.minSpawnRadius = Math.max(2.0, minSpawnRadius);
        this.maxSpawnRadius = Math.max(this.minSpawnRadius + 4.0, maxSpawnRadius);
        this.despawnRadius = Math.max(this.maxSpawnRadius + 8.0, despawnRadius);
    }

    /**
     * Advances the entire fauna simulation by {@code dtSeconds}.
     */
    public void update(
            double dtSeconds,
            ChunkManager chunkManager,
            double playerX,
            double playerY,
            double playerZ,
            boolean playerSneaking,
            boolean playerSprinting,
            double timeOfDayTicks,
            int currentDay,
            float stormIntensity,
            float windStrength
    ) {
        if (chunkManager == null || dtSeconds <= 0.0) {
            return;
        }
        float dt = (float) Math.min(dtSeconds, 0.1);
        float storm = Math.clamp(stormIntensity, 0.0f, 1.0f);
        float wind = Math.clamp(windStrength, 0.0f, 1.0f);
        tickCounter++;

        // 1. Capture previous transforms for smooth render interpolation.
        for (int i = 0, n = entities.size(); i < n; i++) {
            entities.get(i).capturePrevious();
        }

        // 2. Periodic biome-aware spawning around the player.
        if (autoSpawnEnabled && entities.size() < maxEntities) {
            spawnTimer += dt;
            if (spawnTimer >= SPAWN_CHECK_INTERVAL) {
                spawnTimer -= SPAWN_CHECK_INTERVAL;
                attemptSpawns(chunkManager, playerX, playerY, playerZ, timeOfDayTicks, storm);
            }
        }

        double despawnSq = despawnRadius * despawnRadius;
        double sightSq = sightingRadius * sightingRadius;
        double sightResetSq = (sightingRadius + 12.0) * (sightingRadius + 12.0);
        WorldBounds bounds = chunkManager.getWorldBounds();

        // 3. Step AI, visibility sampling, fade alpha, despawning, and sightings.
        for (int i = entities.size() - 1; i >= 0; i--) {
            FaunaEntity e = entities.get(i);
            e.setAgeSeconds(e.getAgeSeconds() + dt);

            double dxP = e.getX() - playerX;
            double dyP = e.getY() - playerY;
            double dzP = e.getZ() - playerZ;
            double distSqP = dxP * dxP + dzP * dzP;

            int bx = (int) Math.floor(e.getX());
            int bz = (int) Math.floor(e.getZ());
            boolean loaded = bounds.isValidHorizontal(bx, bz)
                    && chunkManager.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz));

            if (!loaded) {
                e.unloadedSeconds += dt;
                if (e.unloadedSeconds >= UNLOADED_GRACE_SECONDS) {
                    e.setDespawning(true);
                }
            } else {
                e.unloadedSeconds = 0.0f;
            }

            if (distSqP > despawnSq) {
                e.setDespawning(true);
            }

            // Smooth spawn/despawn fade.
            if (e.isDespawning()) {
                float nextAlpha = e.getFadeAlpha() - FADE_OUT_SPEED * dt;
                e.setFadeAlpha(nextAlpha);
                if (nextAlpha <= 0.001f) {
                    entities.remove(i);
                    continue;
                }
            } else if (e.getFadeAlpha() < 1.0f) {
                e.setFadeAlpha(e.getFadeAlpha() + FADE_IN_SPEED * dt);
            }

            if (loaded) {
                stepEntityAI(e, dt, chunkManager, playerX, playerY, playerZ,
                        playerSneaking, playerSprinting, timeOfDayTicks, storm, wind);

                // Staggered sky-visibility and actual-biome refresh (~every 10 ticks per entity).
                if ((tickCounter + e.getEntityId()) % 10L == 0L) {
                    int sbx = (int) Math.floor(e.getX());
                    int sby = Math.clamp((int) Math.floor(e.getY() + e.getSpecies().height() * 0.5f),
                            0, bounds.getHeight() - 1);
                    int sbz = (int) Math.floor(e.getZ());
                    e.setSkyVisibility(SkyVisibilityCalculator.samplePointSkyVisibility(chunkManager, sbx, sby, sbz));
                    e.setCurrentBiomeId(resolveBiomeId(chunkManager.getGenerator(), sbx, sbz, e.getCurrentBiomeId()));
                }
            }

            // Sighting discovery tracking (uses 3D distance within sightingRadius).
            double dist3Sq = distSqP + dyP * dyP;
            if (!e.isDespawning() && dist3Sq <= sightSq) {
                if (!e.sightingActive) {
                    e.sightingActive = true;
                    String observedBiome = resolveBiomeId(chunkManager.getGenerator(), bx, bz, e.getCurrentBiomeId());
                    e.setCurrentBiomeId(observedBiome);
                    recordSighting(e, currentDay, observedBiome);
                }
            } else if (dist3Sq > sightResetSq) {
                e.sightingActive = false;
            }
        }
    }

    /**
     * Spawns a single entity directly (useful for deterministic tests and showcase captures).
     */
    public FaunaEntity spawnEntity(FaunaSpecies species, double x, double y, double z, float yaw) {
        if (species == null) {
            throw new IllegalArgumentException("FaunaSpecies cannot be null");
        }
        long id = nextEntityId++;
        float scale = lerp(species.minScale(), species.maxScale(), nextFloat());
        int variantSeed = (int) (nextLong() & 0x7FFFFFFF);
        FaunaEntity e = new FaunaEntity(id, species, x, y, z, yaw, scale, variantSeed);
        e.setHome(x, z);
        e.setTarget(x, y, z);
        e.setGroundY((float) y);
        e.strafeSign = (nextFloat() < 0.5f) ? -1.0f : 1.0f;
        e.orbitDir = (nextFloat() < 0.5f) ? -1.0f : 1.0f;
        e.orbitAngle = nextFloat() * TWO_PI;
        e.orbitRadius = switch (species.locomotion()) {
            case FLYER -> 18.0f + nextFloat() * 14.0f;
            case GLIDER -> 11.0f + nextFloat() * 9.0f;
            case FLUTTERER -> 4.0f + nextFloat() * 5.0f;
            case AMPHIBIOUS_FLYER -> 12.0f + nextFloat() * 8.0f;
            default -> 10.0f;
        };
        if (species.flightMaxAlt() > species.flightMinAlt()) {
            e.preferredAlt = lerp(species.flightMinAlt(), species.flightMaxAlt(), 0.25f + nextFloat() * 0.5f);
        } else {
            e.preferredAlt = species.flightMinAlt();
        }
        e.leapCooldown = 4.0f + nextFloat() * 8.0f;
        e.howlCooldown = 6.0f + nextFloat() * 10.0f;
        e.soarCooldown = 10.0f + nextFloat() * 14.0f;
        e.hopCooldown = 0.25f + nextFloat() * 0.55f;

        FaunaState initialState = switch (species.locomotion()) {
            case FLYER, GLIDER, FLUTTERER -> FaunaState.SOAR;
            case SWIMMER -> FaunaState.SWIM;
            default -> FaunaState.IDLE;
        };
        e.setState(initialState);
        e.setStateDuration(2.0f + nextFloat() * 4.0f);
        e.setFadeAlpha(0.0f);
        e.snapPrevious();

        if (species.isAquatic()) {
            e.setInWater(true);
            e.setOnGround(false);
        } else if (species.isAirborne()) {
            e.setOnGround(false);
            e.setInWater(false);
        } else {
            e.setOnGround(true);
        }

        entities.add(e);
        return e;
    }

    /**
     * Steps AI, steering, and terrain interaction for a single entity without triggering auto-spawning.
     */
    public void stepEntityAI(
            FaunaEntity e,
            float dt,
            ChunkManager cm,
            double playerX,
            double playerY,
            double playerZ,
            boolean playerSneaking,
            boolean playerSprinting,
            double timeOfDayTicks,
            float stormIntensity,
            float windStrength
    ) {
        if (e == null || cm == null || dt <= 0.0f) return;

        FaunaSpecies sp = e.getSpecies();
        WorldBounds bounds = cm.getWorldBounds();
        float stealthMul = playerSneaking ? 0.5f : (playerSprinting ? 1.35f : 1.0f);
        float alertR = sp.alertRadius() * stealthMul;
        float fleeR = sp.fleeRadius() * stealthMul;

        double toPx = playerX - e.getX();
        double toPy = playerY - e.getY();
        double toPz = playerZ - e.getZ();
        double horizDistSq = toPx * toPx + toPz * toPz;
        double distToPlayer = Math.sqrt(horizDistSq);

        e.setStateTimer(e.getStateTimer() + dt);
        e.hopCooldown -= dt;
        e.howlCooldown -= dt;
        e.leapCooldown -= dt;
        e.soarCooldown -= dt;

        // Head look-at when player is close enough to notice.
        if (distToPlayer <= alertR && distToPlayer > 0.05) {
            float desiredLookYaw = (float) Math.atan2(toPx, toPz);
            float relYaw = FaunaEntity.wrapAngle(desiredLookYaw - e.getYaw());
            float clampedLookYaw = Math.clamp(relYaw, -1.0f, 1.0f);
            float desiredLookPitch = (float) Math.atan2(toPy + 1.0 - sp.height() * 0.7, distToPlayer);
            e.setAlertLookYaw(lerp(e.getAlertLookYaw(), clampedLookYaw, Math.min(1.0f, dt * 6.0f)));
            e.setAlertLookPitch(lerp(e.getAlertLookPitch(), Math.clamp(desiredLookPitch, -0.55f, 0.55f), Math.min(1.0f, dt * 6.0f)));
        } else {
            e.setAlertLookYaw(lerp(e.getAlertLookYaw(), 0.0f, Math.min(1.0f, dt * 3.5f)));
            e.setAlertLookPitch(lerp(e.getAlertLookPitch(), 0.0f, Math.min(1.0f, dt * 3.5f)));
        }

        switch (sp.locomotion()) {
            case TERRESTRIAL -> stepTerrestrial(e, dt, cm, bounds, toPx, toPz, distToPlayer, alertR, fleeR, timeOfDayTicks, stormIntensity);
            case HOPPER -> stepHopper(e, dt, cm, bounds, toPx, toPz, distToPlayer, alertR, fleeR, timeOfDayTicks, stormIntensity);
            case CRAB_SCUTTLER -> stepCrab(e, dt, cm, bounds, toPx, toPz, distToPlayer, alertR, fleeR, timeOfDayTicks, stormIntensity);
            case FLYER -> stepFlyer(e, dt, cm, bounds, toPx, toPy, toPz, fleeR, timeOfDayTicks, stormIntensity, windStrength);
            case GLIDER -> stepGlider(e, dt, cm, bounds, toPx, toPy, toPz, fleeR, timeOfDayTicks, stormIntensity, windStrength);
            case FLUTTERER -> stepFlutterer(e, dt, cm, bounds, toPx, toPy, toPz, fleeR, timeOfDayTicks);
            case SWIMMER -> stepSwimmer(e, dt, cm, bounds, toPx, toPz, distToPlayer, alertR, fleeR);
            case AMPHIBIOUS_FLYER -> stepAmphibiousFlyer(e, dt, cm, bounds, toPx, toPz, distToPlayer, alertR, fleeR, timeOfDayTicks, stormIntensity, windStrength);
        }

        // Enforce finite world horizontal clamping so entities never leave WorldBounds.
        if (bounds.isBounded()) {
            float margin = Math.max(0.5f, sp.width() * 0.5f + 0.1f);
            double cx = bounds.clampEntityX((float) e.getX(), margin);
            double cz = bounds.clampEntityZ((float) e.getZ(), margin);
            e.setX(cx);
            e.setZ(cz);
        }
        double cy = Math.clamp(e.getY(), 0.5, bounds.getHeight() - 1.0);
        e.setY(cy);

        // Advance animation cycle proportional to current movement intensity.
        float phaseRate = switch (e.getState()) {
            case FLEE -> 12.0f;
            case LEAP -> 8.0f;
            case SOAR -> sp.locomotion() == FaunaLocomotion.FLUTTERER ? 18.0f : 5.0f;
            case SWIM -> 5.5f;
            case WANDER -> 6.5f;
            case GRAZE -> 2.4f;
            case HOWL -> 1.8f;
            default -> 1.4f;
        };
        e.setAnimPhase(e.getAnimPhase() + dt * phaseRate * (0.35f + 0.65f * e.getAnimSpeed()));
    }

    // --- Locomotion Steppers ---

    private void stepTerrestrial(
            FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
            double toPx, double toPz, double distP, float alertR, float fleeR,
            double timeOfDayTicks, float stormIntensity
    ) {
        FaunaSpecies sp = e.getSpecies();
        FaunaState state = e.getState();
        float activity = sp.getActivityMultiplier(timeOfDayTicks, stormIntensity);
        float activeNorm = Math.clamp((activity - 0.15f) / 1.15f, 0.15f, 0.95f);

        // Player threat transitions.
        if (distP < fleeR) {
            if (state != FaunaState.FLEE) {
                e.setState(FaunaState.FLEE);
                e.setStateTimer(0.0f);
                e.setStateDuration(2.2f + nextFloat() * 1.8f);
            }
        } else if (distP < alertR && state != FaunaState.FLEE && state != FaunaState.HOWL) {
            if (state != FaunaState.ALERT) {
                e.setState(FaunaState.ALERT);
                e.setStateTimer(0.0f);
                e.setStateDuration(1.8f + nextFloat() * 1.2f);
            }
        } else if (state == FaunaState.FLEE && e.getStateTimer() >= e.getStateDuration() && distP > fleeR * 1.35) {
            enterIdleOrWander(e, cm, bounds, activity);
        } else if (state == FaunaState.ALERT && distP > alertR * 1.2) {
            enterIdleOrWander(e, cm, bounds, activity);
        } else if (e.getStateTimer() >= e.getStateDuration()) {
            // Storm wolf howling ritual when storms intensify.
            if (sp.id().equals("storm_wolf") && stormIntensity > 0.30f && e.howlCooldown <= 0.0f && nextFloat() < 0.45f) {
                e.setState(FaunaState.HOWL);
                e.setStateTimer(0.0f);
                e.setStateDuration(2.8f + nextFloat() * 1.6f);
                e.howlCooldown = 14.0f + nextFloat() * 12.0f;
            } else {
                // Activity-driven state selection: off-peak favors REST/IDLE, peak favors WANDER/GRAZE.
                float r = nextFloat();
                float wanderCut = 0.20f + 0.38f * activeNorm;
                float grazeCut = wanderCut + (0.14f + 0.16f * activeNorm);
                float idleCut = grazeCut + 0.14f;
                if (r < wanderCut) {
                    pickGroundWanderTarget(e, cm, bounds, 6.0f, 16.0f);
                    e.setState(FaunaState.WANDER);
                    e.setStateTimer(0.0f);
                    e.setStateDuration(3.5f + nextFloat() * (3.0f + 3.0f * activeNorm));
                } else if (r < grazeCut) {
                    e.setState(FaunaState.GRAZE);
                    e.setStateTimer(0.0f);
                    e.setStateDuration(2.5f + nextFloat() * 3.5f);
                } else if (r < idleCut) {
                    e.setState(FaunaState.IDLE);
                    e.setStateTimer(0.0f);
                    e.setStateDuration(1.8f + nextFloat() * 2.8f);
                } else {
                    e.setState(FaunaState.REST);
                    e.setStateTimer(0.0f);
                    e.setStateDuration(4.5f + nextFloat() * (7.0f - 3.5f * activeNorm));
                }
            }
        }

        state = e.getState();
        float desiredYaw = e.getYaw();
        float speed = 0.0f;
        float desiredPitch = 0.0f;

        if (state == FaunaState.FLEE) {
            desiredYaw = (float) Math.atan2(-toPx, -toPz);
            speed = sp.fleeSpeed();
        } else if (state == FaunaState.ALERT) {
            desiredYaw = (float) Math.atan2(toPx, toPz);
        } else if (state == FaunaState.HOWL) {
            desiredPitch = -0.58f; // Snout raised toward the storm sky
        } else if (state == FaunaState.GRAZE) {
            desiredPitch = 0.38f + 0.08f * (float) Math.sin(e.getAnimPhase() * 1.4f);
        } else if (state == FaunaState.WANDER) {
            double dx = e.getTargetX() - e.getX();
            double dz = e.getTargetZ() - e.getZ();
            if (dx * dx + dz * dz < 2.25) {
                enterIdleOrWander(e, cm, bounds, activity);
            } else {
                // Blend mild herd cohesion bias + stronger separation force so groups stay cohesive without overlapping.
                double cohX = 0.0, cohZ = 0.0;
                int neighbors = 0;
                float cohSq = HERD_COHESION_RADIUS * HERD_COHESION_RADIUS;
                for (int i = 0, n = entities.size(); i < n; i++) {
                    FaunaEntity other = entities.get(i);
                    if (other == e || other.getSpecies() != sp || other.isDespawning()) continue;
                    double ox = other.getX() - e.getX();
                    double oz = other.getZ() - e.getZ();
                    double d2 = ox * ox + oz * oz;
                    if (d2 > 4.0 && d2 < cohSq) {
                        cohX += ox;
                        cohZ += oz;
                        neighbors++;
                    }
                }
                double len = Math.sqrt(dx * dx + dz * dz);
                double steerX = dx / len;
                double steerZ = dz / len;
                if (neighbors > 0) {
                    steerX += (cohX / (neighbors * HERD_COHESION_RADIUS)) * 0.45;
                    steerZ += (cohZ / (neighbors * HERD_COHESION_RADIUS)) * 0.45;
                }
                float sepRadius = Math.max(2.0f, sp.width() * 1.9f);
                computeSeparation(e, sepRadius, sepScratch);
                steerX += sepScratch[0] * 1.35;
                steerZ += sepScratch[1] * 1.35;
                desiredYaw = (float) Math.atan2(steerX, steerZ);
                speed = sp.moveSpeed();
            }
        }

        float turnRate = (state == FaunaState.FLEE) ? 6.5f : 2.6f;
        float nextYaw = steerYaw(e.getYaw(), desiredYaw, turnRate * dt);
        e.setYaw(nextYaw);
        e.setPitch(lerp(e.getPitch(), desiredPitch, Math.min(1.0f, dt * 5.0f)));
        e.setRoll(lerp(e.getRoll(), 0.0f, Math.min(1.0f, dt * 6.0f)));

        if (speed > 0.0f) {
            boolean moved = tryMoveGround(e, (float) Math.sin(nextYaw) * speed, (float) Math.cos(nextYaw) * speed,
                    dt, cm, bounds, 1, 3, false);
            if (!moved) {
                float avoidedYaw = pickAvoidanceYaw(e, nextYaw, speed, dt, cm, bounds, 1, 3, false);
                if (avoidedYaw != nextYaw) {
                    nextYaw = avoidedYaw;
                    e.setYaw(nextYaw);
                    moved = tryMoveGround(e, (float) Math.sin(nextYaw) * speed, (float) Math.cos(nextYaw) * speed,
                            dt, cm, bounds, 1, 3, false);
                }
                if (!moved && state != FaunaState.FLEE) {
                    pickGroundWanderTarget(e, cm, bounds, 6.0f, 14.0f);
                    e.setYaw(FaunaEntity.wrapAngle(nextYaw + HALF_PI * (nextFloat() < 0.5f ? 1.0f : -1.0f)));
                }
            }
            e.setAnimSpeed(moved ? Math.clamp(speed / Math.max(0.1f, sp.fleeSpeed()), 0.25f, 1.0f) : 0.0f);
        } else {
            e.setVelocity(0.0f, 0.0f, 0.0f);
            e.setAnimSpeed(0.0f);
            settleOnGround(e, dt, cm, bounds);
        }
    }

    private void stepHopper(
            FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
            double toPx, double toPz, double distP, float alertR, float fleeR,
            double timeOfDayTicks, float stormIntensity
    ) {
        FaunaSpecies sp = e.getSpecies();
        FaunaState state = e.getState();
        float activity = sp.getActivityMultiplier(timeOfDayTicks, stormIntensity);
        float activeNorm = Math.clamp((activity - 0.15f) / 1.15f, 0.15f, 0.95f);

        if (distP < fleeR) {
            e.setState(FaunaState.FLEE);
            e.setStateTimer(0.0f);
            e.setStateDuration(2.0f + nextFloat() * 1.4f);
        } else if (distP < alertR && state != FaunaState.FLEE && e.isOnGround()) {
            e.setState(FaunaState.ALERT);
            e.setStateTimer(0.0f);
            e.setStateDuration(1.4f + nextFloat());
        } else if (state == FaunaState.FLEE && e.getStateTimer() >= e.getStateDuration() && distP > fleeR * 1.3) {
            enterIdleOrWander(e, cm, bounds, activity);
        } else if (e.getStateTimer() >= e.getStateDuration()) {
            if (nextFloat() < (0.25f + 0.45f * activeNorm)) {
                pickGroundWanderTarget(e, cm, bounds, 5.0f, 14.0f);
                e.setState(FaunaState.WANDER);
                e.setStateTimer(0.0f);
                e.setStateDuration(3.0f + nextFloat() * 3.5f);
            } else {
                e.setState(FaunaState.IDLE);
                e.setStateTimer(0.0f);
                e.setStateDuration(2.0f + nextFloat() * (4.5f - 2.0f * activeNorm));
            }
        }

        state = e.getState();
        float desiredYaw = e.getYaw();
        boolean wantsMove = false;
        float hopSpeed = sp.moveSpeed();

        if (state == FaunaState.FLEE) {
            desiredYaw = (float) Math.atan2(-toPx, -toPz);
            wantsMove = true;
            hopSpeed = sp.fleeSpeed();
        } else if (state == FaunaState.ALERT) {
            desiredYaw = (float) Math.atan2(toPx, toPz);
        } else if (state == FaunaState.WANDER) {
            double dx = e.getTargetX() - e.getX();
            double dz = e.getTargetZ() - e.getZ();
            if (dx * dx + dz * dz < 1.5) {
                enterIdleOrWander(e, cm, bounds, activity);
            } else {
                double len = Math.sqrt(dx * dx + dz * dz);
                computeSeparation(e, Math.max(1.6f, sp.width() * 1.8f), sepScratch);
                desiredYaw = (float) Math.atan2(dx / len + sepScratch[0] * 1.1, dz / len + sepScratch[1] * 1.1);
                wantsMove = true;
            }
        }

        float nextYaw = steerYaw(e.getYaw(), desiredYaw, (state == FaunaState.FLEE ? 8.0f : 4.0f) * dt);
        e.setYaw(nextYaw);

        if (e.isOnGround()) {
            e.setVx(0.0f);
            e.setVz(0.0f);
            boolean launched = false;
            if (wantsMove && e.hopCooldown <= 0.0f) {
                float fwdX = (float) Math.sin(nextYaw);
                float fwdZ = (float) Math.cos(nextYaw);
                e.setVelocity(fwdX * hopSpeed, state == FaunaState.FLEE ? 5.6f : 4.2f, fwdZ * hopSpeed);
                e.setOnGround(false);
                e.hopCooldown = state == FaunaState.FLEE ? 0.12f : (0.38f + nextFloat() * 0.42f);
                launched = true;
            }
            e.setPitch(lerp(e.getPitch(), 0.0f, Math.min(1.0f, dt * 8.0f)));
            e.setAnimSpeed(wantsMove ? 0.4f : 0.0f);
            if (!launched) {
                settleOnGround(e, dt, cm, bounds);
            }
        } else {
            // Airborne hop arc.
            float vy = e.getVy() - GRAVITY * dt;
            e.setVy(vy);
            double nextX = e.getX() + e.getVx() * dt;
            double nextZ = e.getZ() + e.getVz() * dt;
            double nextY = e.getY() + vy * dt;

            int bx = (int) Math.floor(nextX);
            int bz = (int) Math.floor(nextZ);
            if (bounds.isValidHorizontal(bx, bz) && cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
                inspectColumn(cm, bounds, bx, bz, (int) Math.floor(e.getY()) + 8, colScratch);
                float groundTop = colScratch[0];
                e.setGroundY(groundTop);
                if (groundTop <= e.getY() + 1.15 && !(colScratch[3] == 1 && colScratch[2] >= 2)) {
                    e.setX(nextX);
                    e.setZ(nextZ);
                } else {
                    e.setVx(0.0f);
                    e.setVz(0.0f);
                }
                if (nextY <= groundTop) {
                    e.setY(groundTop);
                    e.setVy(0.0f);
                    e.setOnGround(true);
                } else {
                    e.setY(nextY);
                }
            }
            e.setPitch(Math.clamp(-vy * 0.08f, -0.45f, 0.45f));
            e.setAnimSpeed(1.0f);
        }
        e.setRoll(0.0f);
    }

    private void stepCrab(
            FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
            double toPx, double toPz, double distP, float alertR, float fleeR,
            double timeOfDayTicks, float stormIntensity
    ) {
        FaunaSpecies sp = e.getSpecies();
        float activity = sp.getActivityMultiplier(timeOfDayTicks, stormIntensity);
        float activeNorm = Math.clamp((activity - 0.15f) / 1.15f, 0.15f, 0.95f);
        if (distP < fleeR) {
            e.setState(FaunaState.FLEE);
            e.setStateTimer(0.0f);
            e.setStateDuration(1.8f + nextFloat() * 1.2f);
        } else if (distP < alertR && e.getState() != FaunaState.FLEE) {
            e.setState(FaunaState.ALERT);
            e.setStateTimer(0.0f);
            e.setStateDuration(1.4f + nextFloat());
        } else if (e.getStateTimer() >= e.getStateDuration()) {
            e.strafeSign = (nextFloat() < 0.5f) ? -1.0f : 1.0f;
            if (nextFloat() < (0.25f + 0.45f * activeNorm)) {
                pickGroundWanderTarget(e, cm, bounds, 3.5f, 9.0f);
                e.setState(FaunaState.WANDER);
                e.setStateTimer(0.0f);
                e.setStateDuration(2.2f + nextFloat() * 3.0f);
            } else {
                e.setState(FaunaState.IDLE);
                e.setStateTimer(0.0f);
                e.setStateDuration(1.8f + nextFloat() * (4.0f - 1.5f * activeNorm));
            }
        }

        FaunaState state = e.getState();
        float speed = 0.0f;
        float moveAngle = e.getYaw() + HALF_PI * e.strafeSign;

        if (state == FaunaState.FLEE) {
            // Face the threat while scuttling sharply sideways away from it.
            float facePlayer = (float) Math.atan2(toPx, toPz);
            e.setYaw(steerYaw(e.getYaw(), facePlayer, 6.0f * dt));
            moveAngle = (float) Math.atan2(-toPx, -toPz);
            speed = sp.fleeSpeed();
        } else if (state == FaunaState.ALERT) {
            float facePlayer = (float) Math.atan2(toPx, toPz);
            e.setYaw(steerYaw(e.getYaw(), facePlayer, 5.0f * dt));
        } else if (state == FaunaState.WANDER) {
            double dx = e.getTargetX() - e.getX();
            double dz = e.getTargetZ() - e.getZ();
            if (dx * dx + dz * dz < 1.0) {
                e.setState(FaunaState.IDLE);
                e.setStateTimer(0.0f);
                e.setStateDuration(1.5f);
            } else {
                double len = Math.sqrt(dx * dx + dz * dz);
                computeSeparation(e, Math.max(1.4f, sp.width() * 1.8f), sepScratch);
                moveAngle = (float) Math.atan2(dx / len + sepScratch[0] * 1.1, dz / len + sepScratch[1] * 1.1);
                // Keep facing perpendicular to the scuttling direction!
                float facingYaw = FaunaEntity.wrapAngle(moveAngle - HALF_PI * e.strafeSign);
                e.setYaw(steerYaw(e.getYaw(), facingYaw, 4.0f * dt));
                speed = sp.moveSpeed();
            }
        }

        e.setPitch(0.0f);
        e.setRoll(0.0f);
        if (speed > 0.0f) {
            float mx = (float) Math.sin(moveAngle) * speed;
            float mz = (float) Math.cos(moveAngle) * speed;
            boolean moved = tryMoveGround(e, mx, mz, dt, cm, bounds, 1, 2, false);
            if (!moved) {
                e.strafeSign = -e.strafeSign;
            }
            e.setAnimSpeed(moved ? Math.clamp(speed / Math.max(0.1f, sp.fleeSpeed()), 0.3f, 1.0f) : 0.0f);
        } else {
            e.setVelocity(0.0f, 0.0f, 0.0f);
            e.setAnimSpeed(0.0f);
            settleOnGround(e, dt, cm, bounds);
        }
    }

    private void stepFlyer(FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
                           double toPx, double toPy, double toPz, float fleeR,
                           double timeOfDayTicks, float stormIntensity, float windStrength) {
        FaunaSpecies sp = e.getSpecies();
        e.setState(FaunaState.SOAR);
        e.setOnGround(false);
        e.setInWater(false);

        // F-11: 3D player threat reaction — climb and bank gently away if player comes too close.
        double dist3Sq = toPx * toPx + toPy * toPy + toPz * toPz;
        boolean startled = dist3Sq < (double) (fleeR * fleeR);
        float activity = sp.getActivityMultiplier(timeOfDayTicks, stormIntensity);
        float speed = sp.moveSpeed() * (0.75f + 0.25f * activity) * (1.0f + windStrength * 0.22f)
                * (startled ? 1.35f : 1.0f);
        float angularRate = (speed / Math.max(8.0f, e.orbitRadius)) * e.orbitDir;
        e.orbitAngle = FaunaEntity.wrapAngle(e.orbitAngle + angularRate * dt);

        // Slow gentle drift of the thermal center around home.
        double targetX = e.getHomeX() + Math.cos(e.orbitAngle) * e.orbitRadius;
        double targetZ = e.getHomeZ() + Math.sin(e.orbitAngle) * e.orbitRadius;

        double dx = startled ? -toPx : (targetX - e.getX());
        double dz = startled ? -toPz : (targetZ - e.getZ());
        float desiredYaw = (float) Math.atan2(dx, dz);
        float prevYaw = e.getYaw();
        float nextYaw = steerYaw(prevYaw, desiredYaw, (startled ? 3.4f : 2.2f) * dt);
        float yawRate = FaunaEntity.wrapAngle(nextYaw - prevYaw) / Math.max(dt, 0.001f);
        e.setYaw(nextYaw);

        double nextX = e.getX() + Math.sin(nextYaw) * speed * dt;
        double nextZ = e.getZ() + Math.cos(nextYaw) * speed * dt;

        int bx = (int) Math.floor(nextX);
        int bz = (int) Math.floor(nextZ);
        float refSurface = e.getGroundY();
        if (bounds.isValidHorizontal(bx, bz) && cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, (int) Math.floor(e.getY()) + 32), colScratch);
            refSurface = colScratch[3] == 1 ? Math.max(colScratch[0], colScratch[1]) : colScratch[0];
            if (refSurface >= 0.0f) e.setGroundY(refSurface);
        }

        float windBoost = windStrength > 0.4f ? (windStrength - 0.4f) * 8.0f : 0.0f;
        float startleBoost = startled ? 4.0f : 0.0f;
        float desiredAlt = Math.clamp(e.preferredAlt + windBoost + startleBoost + (float) Math.sin(e.getAgeSeconds() * 0.4f) * 1.8f,
                sp.flightMinAlt(), sp.flightMaxAlt() + 8.0f);
        float targetY = refSurface + desiredAlt;
        double minSafeY = refSurface + Math.max(3.5f, sp.flightMinAlt() * 0.65f);
        double nextY = lerp((float) e.getY(), targetY, Math.min(1.0f, dt * 1.5f));
        if (nextY < minSafeY) nextY = minSafeY;

        float vy = (float) ((nextY - e.getY()) / dt);
        e.setPosition(nextX, nextY, nextZ);
        e.setVelocity((float) Math.sin(nextYaw) * speed, vy, (float) Math.cos(nextYaw) * speed);
        e.setRoll(lerp(e.getRoll(), Math.clamp(-yawRate * 0.48f, -0.58f, 0.58f), Math.min(1.0f, dt * 4.5f)));
        e.setPitch(lerp(e.getPitch(), Math.clamp(-vy * 0.09f, -0.35f, 0.35f), Math.min(1.0f, dt * 4.0f)));
        e.setAnimSpeed(0.65f);
    }

    private void stepGlider(FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
                            double toPx, double toPy, double toPz, float fleeR,
                            double timeOfDayTicks, float stormIntensity, float windStrength) {
        FaunaSpecies sp = e.getSpecies();
        e.setState(FaunaState.SOAR);
        e.setOnGround(false);
        e.setInWater(false);

        double dist3Sq = toPx * toPx + toPy * toPy + toPz * toPz;
        boolean startled = dist3Sq < (double) (fleeR * fleeR);
        float activity = sp.getActivityMultiplier(timeOfDayTicks, stormIntensity);
        float speed = sp.moveSpeed() * (0.75f + 0.25f * activity) * (1.0f + windStrength * 0.15f)
                * (startled ? 1.35f : 1.0f);
        e.orbitAngle = FaunaEntity.wrapAngle(e.orbitAngle + (speed / Math.max(7.0f, e.orbitRadius)) * 0.85f * dt);

        // Figure-8 (lemniscate) glide path around home.
        double s = Math.sin(e.orbitAngle);
        double c = Math.cos(e.orbitAngle);
        double targetX = e.getHomeX() + s * e.orbitRadius;
        double targetZ = e.getHomeZ() + s * c * e.orbitRadius * 0.95;

        double dx = startled ? -toPx : (targetX - e.getX());
        double dz = startled ? -toPz : (targetZ - e.getZ());
        float desiredYaw = (float) Math.atan2(dx, dz);
        float prevYaw = e.getYaw();
        float nextYaw = steerYaw(prevYaw, desiredYaw, (startled ? 3.8f : 2.8f) * dt);
        float yawRate = FaunaEntity.wrapAngle(nextYaw - prevYaw) / Math.max(dt, 0.001f);
        e.setYaw(nextYaw);

        double nextX = e.getX() + Math.sin(nextYaw) * speed * dt;
        double nextZ = e.getZ() + Math.cos(nextYaw) * speed * dt;

        int bx = (int) Math.floor(nextX);
        int bz = (int) Math.floor(nextZ);
        float refSurface = e.getGroundY();
        if (bounds.isValidHorizontal(bx, bz) && cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, (int) Math.floor(e.getY()) + 24), colScratch);
            refSurface = colScratch[3] == 1 ? Math.max(colScratch[0], colScratch[1]) : colScratch[0];
            if (refSurface >= 0.0f) e.setGroundY(refSurface);
        }

        float swoopWave = (float) Math.sin(e.orbitAngle * 2.0) * 1.8f;
        float desiredAlt = Math.clamp(e.preferredAlt + swoopWave + (startled ? 3.5f : 0.0f),
                sp.flightMinAlt(), sp.flightMaxAlt() + (startled ? 4.0f : 0.0f));
        double nextY = lerp((float) e.getY(), refSurface + desiredAlt, Math.min(1.0f, dt * 1.8f));
        double minSafeY = refSurface + Math.max(2.5f, sp.flightMinAlt() * 0.7f);
        if (nextY < minSafeY) nextY = minSafeY;

        float vy = (float) ((nextY - e.getY()) / dt);
        e.setPosition(nextX, nextY, nextZ);
        e.setVelocity((float) Math.sin(nextYaw) * speed, vy, (float) Math.cos(nextYaw) * speed);
        e.setRoll(lerp(e.getRoll(), Math.clamp(-yawRate * 0.42f, -0.48f, 0.48f), Math.min(1.0f, dt * 4.5f)));
        e.setPitch(lerp(e.getPitch(), Math.clamp(-vy * 0.11f, -0.35f, 0.35f), Math.min(1.0f, dt * 4.0f)));
        e.setAnimSpeed(0.75f);
    }

    private void stepFlutterer(FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
                               double toPx, double toPy, double toPz, float fleeR, double timeOfDayTicks) {
        FaunaSpecies sp = e.getSpecies();
        e.setOnGround(false);
        e.setInWater(false);

        double dist3Sq = toPx * toPx + toPy * toPy + toPz * toPz;
        boolean fleeing = dist3Sq < (double) (fleeR * fleeR);
        if (fleeing) {
            e.setState(FaunaState.FLEE);
            e.setStateTimer(0.0f);
            e.setStateDuration(1.4f + nextFloat() * 0.8f);
        } else if (e.getState() != FaunaState.FLEE || (e.getStateTimer() >= e.getStateDuration() && dist3Sq > (double) (fleeR * fleeR * 1.8f))) {
            e.setState(FaunaState.SOAR);
            if (e.getStateTimer() >= e.getStateDuration()) {
                float angle = nextFloat() * TWO_PI;
                float dist = 2.0f + nextFloat() * 7.0f;
                e.setTarget(e.getHomeX() + Math.cos(angle) * dist, e.getY(), e.getHomeZ() + Math.sin(angle) * dist);
                e.setStateTimer(0.0f);
                e.setStateDuration(1.8f + nextFloat() * 2.8f);
            }
        }

        boolean evading = e.getState() == FaunaState.FLEE;
        double dx = evading ? -toPx : (e.getTargetX() - e.getX());
        double dz = evading ? -toPz : (e.getTargetZ() - e.getZ());
        float flutterWobble = (float) Math.sin(e.getAgeSeconds() * 3.1f + e.getVariantSeed()) * 0.55f;
        float desiredYaw = (float) Math.atan2(dx, dz) + flutterWobble;
        float nextYaw = steerYaw(e.getYaw(), desiredYaw, (evading ? 6.0f : 3.6f) * dt);
        e.setYaw(nextYaw);

        float speed = evading
                ? sp.fleeSpeed()
                : sp.moveSpeed() * (0.65f + 0.35f * sp.getActivityMultiplier(timeOfDayTicks, 0.0f));
        double nextX = e.getX() + Math.sin(nextYaw) * speed * dt;
        double nextZ = e.getZ() + Math.cos(nextYaw) * speed * dt;

        int bx = (int) Math.floor(nextX);
        int bz = (int) Math.floor(nextZ);
        float refSurface = e.getGroundY();
        if (bounds.isValidHorizontal(bx, bz) && cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, (int) Math.floor(e.getY()) + 12), colScratch);
            refSurface = colScratch[3] == 1 ? Math.max(colScratch[0], colScratch[1]) : colScratch[0];
            if (refSurface >= 0.0f) e.setGroundY(refSurface);
        }

        float bob = (float) Math.sin(e.getAgeSeconds() * 2.7f + (e.getVariantSeed() & 15)) * 0.75f;
        float targetY = refSurface + Math.clamp(e.preferredAlt + bob + (evading ? 2.0f : 0.0f),
                sp.flightMinAlt(), sp.flightMaxAlt() + (evading ? 2.0f : 0.0f));
        double nextY = lerp((float) e.getY(), targetY, Math.min(1.0f, dt * 2.4f));

        float vy = (float) ((nextY - e.getY()) / dt);
        e.setPosition(nextX, nextY, nextZ);
        e.setVelocity((float) Math.sin(nextYaw) * speed, vy, (float) Math.cos(nextYaw) * speed);
        e.setRoll((float) Math.sin(e.getAgeSeconds() * 4.2f) * 0.16f);
        e.setPitch(Math.clamp(-vy * 0.15f, -0.3f, 0.3f));
        e.setAnimSpeed(0.95f);
    }

    private void stepSwimmer(
            FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
            double toPx, double toPz, double distP, float alertR, float fleeR
    ) {
        FaunaSpecies sp = e.getSpecies();
        e.setOnGround(false);

        int curBx = (int) Math.floor(e.getX());
        int curBz = (int) Math.floor(e.getZ());
        // Entity-anchored fallback instead of hardcoded world heights (58 / 63).
        int bedTopY = (int) Math.floor(Math.max(0.0f, e.getGroundY()));
        int waterSurfaceY = (int) Math.ceil(Math.max(e.getY() + 0.5, bedTopY + 1.5));
        boolean curHasWater = false;
        if (bounds.isValidHorizontal(curBx, curBz) && cm.isChunkLoaded(WorldBounds.toChunkX(curBx), WorldBounds.toChunkZ(curBz))) {
            inspectColumn(cm, bounds, curBx, curBz, Math.min(bounds.getHeight() - 1, (int) Math.floor(e.getY()) + 16), colScratch);
            if (colScratch[0] >= 0) {
                bedTopY = colScratch[0];
                e.setGroundY(bedTopY);
            }
            if (colScratch[3] == 1) {
                waterSurfaceY = colScratch[1];
                curHasWater = true;
            }
        }

        // Dolphin breach arc with horizontal bounds, loaded-chunk & solid collision guards.
        if (e.getState() == FaunaState.LEAP) {
            float vy = e.getVy() - 15.0f * dt;
            e.setVy(vy);
            double nextX = e.getX() + e.getVx() * dt;
            double nextY = e.getY() + vy * dt;
            double nextZ = e.getZ() + e.getVz() * dt;
            int nbx = (int) Math.floor(nextX);
            int nbz = (int) Math.floor(nextZ);
            int nby = Math.clamp((int) Math.floor(nextY), 0, bounds.getHeight() - 1);
            boolean canMoveHoriz = bounds.isValidHorizontal(nbx, nbz)
                    && cm.isChunkLoaded(WorldBounds.toChunkX(nbx), WorldBounds.toChunkZ(nbz));
            if (canMoveHoriz) {
                BlockState hit = cm.getBlockStateAt(nbx, nby, nbz);
                if (hit != null && hit.isSolid() && !hit.isWater()) {
                    canMoveHoriz = false;
                }
            }
            if (canMoveHoriz) {
                e.setX(nextX);
                e.setZ(nextZ);
            } else {
                e.setVx(0.0f);
                e.setVz(0.0f);
            }
            e.setY(Math.max(bedTopY + 0.4, nextY));
            e.setInWater(e.getY() <= waterSurfaceY - 0.15);
            e.setPitch(Math.clamp(-vy * 0.085f, -0.78f, 0.78f));
            e.setRoll(lerp(e.getRoll(), 0.0f, Math.min(1.0f, dt * 4.0f)));
            e.setAnimSpeed(1.0f);

            if (vy < 0.0f && e.getY() <= waterSurfaceY - 0.65) {
                e.setState(FaunaState.SWIM);
                e.setInWater(true);
                e.setVy(0.0f);
                e.setStateTimer(0.0f);
                e.setStateDuration(4.0f + nextFloat() * 4.0f);
                e.leapCooldown = 9.0f + nextFloat() * 14.0f;
            }
            return;
        }

        // Underwater steering, ALERT/FLEE reactions (F-11), and occasional dolphin breach trigger.
        boolean fleeing = distP < fleeR;
        boolean alerted = !fleeing && distP < alertR;
        e.setState(fleeing ? FaunaState.FLEE : (alerted ? FaunaState.ALERT : FaunaState.SWIM));
        e.setInWater(curHasWater && e.getY() <= waterSurfaceY);

        if (sp.id().equals("tide_dolphin") && curHasWater && !fleeing
                && e.leapCooldown <= 0.0f && (waterSurfaceY - bedTopY) >= 3 && nextFloat() < 0.02f) {
            float spd = sp.fleeSpeed() * 0.85f;
            e.setState(FaunaState.LEAP);
            e.setVelocity((float) Math.sin(e.getYaw()) * spd, 7.6f, (float) Math.cos(e.getYaw()) * spd);
            e.setInWater(false);
            e.setStateTimer(0.0f);
            e.setStateDuration(2.0f);
            return;
        }

        if (e.getStateTimer() >= e.getStateDuration()) {
            float ang = nextFloat() * TWO_PI;
            float dist = 8.0f + nextFloat() * 18.0f;
            e.setTarget(e.getHomeX() + Math.cos(ang) * dist, waterSurfaceY - 1.25, e.getHomeZ() + Math.sin(ang) * dist);
            e.setStateTimer(0.0f);
            e.setStateDuration(3.5f + nextFloat() * 4.5f);
        }

        float desiredYaw;
        float speed;
        if (fleeing) {
            desiredYaw = (float) Math.atan2(-toPx, -toPz);
            speed = sp.fleeSpeed();
        } else if (alerted) {
            // Orient cautiously toward/tangent to player at reduced cruising speed.
            desiredYaw = (float) Math.atan2(toPx, toPz);
            speed = sp.moveSpeed() * 0.55f;
        } else {
            double dx = e.getTargetX() - e.getX();
            double dz = e.getTargetZ() - e.getZ();
            if (dx * dx + dz * dz < 4.0) {
                desiredYaw = e.getYaw() + 0.6f;
            } else {
                double len = Math.sqrt(dx * dx + dz * dz);
                computeSeparation(e, Math.max(2.2f, sp.width() * 1.8f), sepScratch);
                desiredYaw = (float) Math.atan2(dx / len + sepScratch[0] * 1.25, dz / len + sepScratch[1] * 1.25);
            }
            speed = sp.moveSpeed();
        }

        // F-12/F-13: Authoritative V7 hydrology river current drift when swimming in a RIVER.
        float flowX = 0.0f;
        float flowZ = 0.0f;
        TerrainGenerator gen = cm.getGenerator();
        if (curHasWater && gen != null && gen.isHydrologyV7()) {
            WorldHydrologyField.WaterSample ws = gen.sampleWaterAt(curBx, curBz);
            if (ws.isWetted() && ws.kind() == WorldHydrologyField.WaterBodyKind.RIVER) {
                int wE = sampleRiverSurface(gen, curBx + 3, curBz, ws.waterSurfaceY());
                int wW = sampleRiverSurface(gen, curBx - 3, curBz, ws.waterSurfaceY());
                int wS = sampleRiverSurface(gen, curBx, curBz + 3, ws.waterSurfaceY());
                int wN = sampleRiverSurface(gen, curBx, curBz - 3, ws.waterSurfaceY());
                float gx = wW - wE; // downstream points toward lower waterSurfaceY
                float gz = wN - wS;
                float gLen = (float) Math.hypot(gx, gz);
                if (gLen > 0.01f) {
                    float currentStrength = Math.min(0.9f, 0.35f + 0.15f * gLen);
                    flowX = (gx / gLen) * currentStrength;
                    flowZ = (gz / gLen) * currentStrength;
                }
            }
        }

        float prevYaw = e.getYaw();
        float nextYaw = steerYaw(prevYaw, desiredYaw, (fleeing ? 4.8f : 2.1f) * dt);
        float lookAhead = 3.0f;
        int lx = (int) Math.floor(e.getX() + Math.sin(nextYaw) * lookAhead);
        int lz = (int) Math.floor(e.getZ() + Math.cos(nextYaw) * lookAhead);

        boolean aheadWet = false;
        if (bounds.isValidHorizontal(lx, lz) && cm.isChunkLoaded(WorldBounds.toChunkX(lx), WorldBounds.toChunkZ(lz))) {
            inspectColumn(cm, bounds, lx, lz, Math.min(bounds.getHeight() - 1, waterSurfaceY + 8), colScratch);
            aheadWet = colScratch[3] == 1 && colScratch[2] >= 2;
        }

        if (!aheadWet) {
            // Turn away from dry land / shallows to avoid beaching.
            nextYaw = FaunaEntity.wrapAngle(prevYaw + e.orbitDir * 2.6f * dt);
            e.setYaw(nextYaw);
            double newAng = nextYaw + (e.orbitDir * 0.6f);
            e.setTarget(e.getX() + Math.sin(newAng) * 14.0, waterSurfaceY - 1.25, e.getZ() + Math.cos(newAng) * 14.0);
        } else {
            e.setYaw(nextYaw);
            double nextX = e.getX() + (Math.sin(nextYaw) * speed + flowX) * dt;
            double nextZ = e.getZ() + (Math.cos(nextYaw) * speed + flowZ) * dt;
            int nbx = (int) Math.floor(nextX);
            int nbz = (int) Math.floor(nextZ);
            if (bounds.isValidHorizontal(nbx, nbz) && cm.isChunkLoaded(WorldBounds.toChunkX(nbx), WorldBounds.toChunkZ(nbz))) {
                inspectColumn(cm, bounds, nbx, nbz, Math.min(bounds.getHeight() - 1, waterSurfaceY + 8), colScratch);
                if (colScratch[3] == 1 && colScratch[2] >= 1) {
                    e.setX(nextX);
                    e.setZ(nextZ);
                }
            }
        }

        // Clamp cleanly inside water column depth.
        double maxY = Math.max(bedTopY + 0.55, waterSurfaceY - 0.50);
        double minY = Math.min(maxY, bedTopY + 0.55);
        double cruiseOffset = sp.id().equals("reef_ray") ? 1.0 : 1.35;
        double targetY = Math.clamp(waterSurfaceY - cruiseOffset, minY, maxY);
        double nextY = Math.clamp(lerp((float) e.getY(), (float) targetY, Math.min(1.0f, dt * 2.2f)), minY, maxY);
        float vy = (float) ((nextY - e.getY()) / dt);
        e.setY(nextY);
        e.setVelocity((float) Math.sin(nextYaw) * speed, vy, (float) Math.cos(nextYaw) * speed);

        float yawRate = FaunaEntity.wrapAngle(nextYaw - prevYaw) / Math.max(dt, 0.001f);
        e.setRoll(lerp(e.getRoll(), Math.clamp(-yawRate * 0.36f, -0.45f, 0.45f), Math.min(1.0f, dt * 4.0f)));
        e.setPitch(lerp(e.getPitch(), Math.clamp(-vy * 0.14f, -0.35f, 0.35f), Math.min(1.0f, dt * 4.0f)));
        e.setAnimSpeed(Math.clamp(speed / Math.max(0.1f, sp.fleeSpeed()), 0.35f, 1.0f));
    }

    private void stepAmphibiousFlyer(
            FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds,
            double toPx, double toPz, double distP, float alertR, float fleeR,
            double timeOfDayTicks, float stormIntensity, float windStrength
    ) {
        FaunaSpecies sp = e.getSpecies();
        float activity = sp.getActivityMultiplier(timeOfDayTicks, stormIntensity);
        float activeNorm = Math.clamp((activity - 0.15f) / 1.15f, 0.15f, 0.95f);

        // In flight: serene low circles for 8–15s, then descend smoothly back down.
        if (e.getState() == FaunaState.SOAR) {
            e.setOnGround(false);
            e.setInWater(false);
            float speed = sp.moveSpeed() * 2.4f * (1.0f + windStrength * 0.12f);
            e.orbitAngle = FaunaEntity.wrapAngle(e.orbitAngle + (speed / Math.max(9.0f, e.orbitRadius)) * e.orbitDir * dt);

            double targetX = e.getHomeX() + Math.cos(e.orbitAngle) * e.orbitRadius;
            double targetZ = e.getHomeZ() + Math.sin(e.orbitAngle) * e.orbitRadius;
            float desiredYaw = (float) Math.atan2(targetX - e.getX(), targetZ - e.getZ());
            float prevYaw = e.getYaw();
            float nextYaw = steerYaw(prevYaw, desiredYaw, 2.5f * dt);
            float yawRate = FaunaEntity.wrapAngle(nextYaw - prevYaw) / Math.max(dt, 0.001f);
            e.setYaw(nextYaw);

            double nextX = e.getX() + Math.sin(nextYaw) * speed * dt;
            double nextZ = e.getZ() + Math.cos(nextYaw) * speed * dt;

            int bx = (int) Math.floor(nextX);
            int bz = (int) Math.floor(nextZ);
            float refSurface = e.getGroundY();
            boolean hasWaterHere = false;
            float waterTop = refSurface;
            if (bounds.isValidHorizontal(bx, bz) && cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
                inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, (int) Math.floor(e.getY()) + 20), colScratch);
                hasWaterHere = colScratch[3] == 1;
                waterTop = colScratch[1];
                refSurface = hasWaterHere ? Math.max(colScratch[0], waterTop) : colScratch[0];
                e.setGroundY(colScratch[0]);
            }

            boolean descending = e.getStateTimer() >= e.getStateDuration();
            float desiredY = descending
                    ? (hasWaterHere ? waterTop + 0.04f : refSurface)
                    : refSurface + Math.clamp(e.preferredAlt, sp.flightMinAlt(), sp.flightMaxAlt());

            double nextY = lerp((float) e.getY(), desiredY, Math.min(1.0f, dt * (descending ? 1.8f : 1.6f)));
            float vy = (float) ((nextY - e.getY()) / dt);
            e.setPosition(nextX, nextY, nextZ);
            e.setVelocity((float) Math.sin(nextYaw) * speed, vy, (float) Math.cos(nextYaw) * speed);
            e.setRoll(lerp(e.getRoll(), Math.clamp(-yawRate * 0.38f, -0.45f, 0.45f), Math.min(1.0f, dt * 4.5f)));
            e.setPitch(lerp(e.getPitch(), Math.clamp(-vy * 0.10f, -0.30f, 0.30f), Math.min(1.0f, dt * 4.0f)));
            e.setAnimSpeed(0.85f);

            if (descending && nextY <= (hasWaterHere ? waterTop + 0.25f : refSurface + 0.25f)) {
                e.setY(hasWaterHere ? waterTop + 0.04 : refSurface);
                e.setInWater(hasWaterHere);
                e.setOnGround(!hasWaterHere);
                e.setRoll(0.0f);
                e.setPitch(0.0f);
                e.setState(hasWaterHere ? FaunaState.SWIM : FaunaState.IDLE);
                e.setStateTimer(0.0f);
                e.setStateDuration(3.0f + nextFloat() * 4.0f);
                e.soarCooldown = 12.0f + nextFloat() * 14.0f;
            }
            return;
        }

        // Startled takeoff into flight if player rushes very close.
        if (distP < fleeR) {
            e.setState(FaunaState.SOAR);
            e.setStateTimer(0.0f);
            e.setStateDuration(8.0f + nextFloat() * 6.0f);
            e.setHome(e.getX(), e.getZ());
            e.setInWater(false);
            e.setOnGround(false);
            return;
        }

        // Check current column surface (water vs dry bank).
        int bx = (int) Math.floor(e.getX());
        int bz = (int) Math.floor(e.getZ());
        boolean hasWater = false;
        float waterTop = e.getGroundY();
        float groundTop = e.getGroundY();
        if (bounds.isValidHorizontal(bx, bz) && cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, (int) Math.floor(e.getY()) + 12), colScratch);
            groundTop = colScratch[0];
            waterTop = colScratch[1];
            hasWater = colScratch[3] == 1;
            e.setGroundY(groundTop);
        }

        if (e.soarCooldown <= 0.0f && nextFloat() < (0.015f * activeNorm)) {
            e.setState(FaunaState.SOAR);
            e.setStateTimer(0.0f);
            e.setStateDuration(8.0f + nextFloat() * 7.0f);
            e.setHome(e.getX(), e.getZ());
            e.setInWater(false);
            e.setOnGround(false);
            return;
        }

        if (e.getStateTimer() >= e.getStateDuration()) {
            pickGroundWanderTarget(e, cm, bounds, 5.0f, 12.0f);
            e.setState(hasWater ? FaunaState.SWIM : (nextFloat() < (0.25f + 0.45f * activeNorm) ? FaunaState.WANDER : FaunaState.IDLE));
            e.setStateTimer(0.0f);
            e.setStateDuration(3.0f + nextFloat() * 4.5f);
        }

        if (hasWater) {
            // Drift gracefully across the water surface.
            e.setInWater(true);
            e.setOnGround(false);
            double dx = e.getTargetX() - e.getX();
            double dz = e.getTargetZ() - e.getZ();
            float desiredYaw = (dx * dx + dz * dz < 2.0) ? e.getYaw() + 0.5f : (float) Math.atan2(dx, dz);
            float nextYaw = steerYaw(e.getYaw(), desiredYaw, 1.8f * dt);
            e.setYaw(nextYaw);
            float spd = sp.moveSpeed() * 0.72f;
            double nextX = e.getX() + Math.sin(nextYaw) * spd * dt;
            double nextZ = e.getZ() + Math.cos(nextYaw) * spd * dt;
            int nbx = (int) Math.floor(nextX);
            int nbz = (int) Math.floor(nextZ);
            if (bounds.isValidHorizontal(nbx, nbz) && cm.isChunkLoaded(WorldBounds.toChunkX(nbx), WorldBounds.toChunkZ(nbz))) {
                inspectColumn(cm, bounds, nbx, nbz, Math.min(bounds.getHeight() - 1, (int) Math.floor(waterTop) + 6), colScratch);
                if (colScratch[3] == 1) {
                    e.setX(nextX);
                    e.setZ(nextZ);
                    e.setY(colScratch[1] + 0.04);
                } else {
                    pickGroundWanderTarget(e, cm, bounds, 4.0f, 10.0f);
                    e.setY(waterTop + 0.04);
                }
            }
            e.setPitch(0.0f);
            e.setRoll(0.0f);
            e.setAnimSpeed(0.35f);
        } else {
            // Calm wading / walking ashore.
            e.setInWater(false);
            if (distP < alertR) {
                e.setYaw(steerYaw(e.getYaw(), (float) Math.atan2(toPx, toPz), 3.0f * dt));
                e.setAnimSpeed(0.0f);
                settleOnGround(e, dt, cm, bounds);
            } else if (e.getState() == FaunaState.WANDER) {
                double dx = e.getTargetX() - e.getX();
                double dz = e.getTargetZ() - e.getZ();
                double len = Math.max(0.001, Math.sqrt(dx * dx + dz * dz));
                computeSeparation(e, Math.max(1.8f, sp.width() * 1.8f), sepScratch);
                float desiredYaw = (float) Math.atan2(dx / len + sepScratch[0] * 1.15, dz / len + sepScratch[1] * 1.15);
                float nextYaw = steerYaw(e.getYaw(), desiredYaw, 2.4f * dt);
                e.setYaw(nextYaw);
                float spd = sp.moveSpeed();
                boolean moved = tryMoveGround(e, (float) Math.sin(nextYaw) * spd, (float) Math.cos(nextYaw) * spd,
                        dt, cm, bounds, 1, 2, true);
                if (!moved) pickGroundWanderTarget(e, cm, bounds, 4.0f, 10.0f);
                e.setAnimSpeed(moved ? 0.55f : 0.0f);
            } else {
                e.setAnimSpeed(0.0f);
                settleOnGround(e, dt, cm, bounds);
            }
            e.setPitch(0.0f);
            e.setRoll(0.0f);
        }
    }

    // --- Ground & Terrain Helpers ---

    private boolean tryMoveGround(
            FaunaEntity e, float vx, float vz, float dt, ChunkManager cm, WorldBounds bounds,
            int maxStepUp, int maxDrop, boolean allowWater
    ) {
        double nextX = e.getX() + vx * dt;
        double nextZ = e.getZ() + vz * dt;
        int bx = (int) Math.floor(nextX);
        int bz = (int) Math.floor(nextZ);
        if (!bounds.isValidHorizontal(bx, bz) || !cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            return false;
        }
        int curFloor = (int) Math.floor(e.getY() + 0.01);
        inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, curFloor + 6), colScratch);
        int groundTop = colScratch[0];
        boolean hasWater = colScratch[3] == 1;
        int waterDepth = colScratch[2];

        if (groundTop < 0) return false;
        if (!allowWater && hasWater && waterDepth >= 2) return false;

        int dy = groundTop - curFloor;
        if (dy > maxStepUp || dy < -maxDrop) {
            return false;
        }
        int headroom = Math.max(2, (int) Math.ceil(e.getSpecies().height()));
        if (!hasHeadroom(cm, bounds, bx, groundTop, bz, headroom)) {
            return false;
        }

        e.setX(nextX);
        e.setZ(nextZ);
        if (allowWater && hasWater) {
            e.setY(Math.max(groundTop, colScratch[1] + 0.04));
            e.setInWater(true);
            e.setOnGround(false);
        } else {
            e.setY(groundTop);
            e.setInWater(hasWater && waterDepth == 1);
            e.setOnGround(true);
        }
        e.setGroundY(groundTop);
        e.setVelocity(vx, 0.0f, vz);
        return true;
    }

    private void settleOnGround(FaunaEntity e, float dt, ChunkManager cm, WorldBounds bounds) {
        int bx = (int) Math.floor(e.getX());
        int bz = (int) Math.floor(e.getZ());
        if (!bounds.isValidHorizontal(bx, bz) || !cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            return;
        }
        inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, (int) Math.floor(e.getY()) + 4), colScratch);
        int groundTop = colScratch[0];
        if (groundTop < 0) return;
        e.setGroundY(groundTop);
        if (Math.abs(e.getY() - groundTop) <= 0.05) {
            e.setY(groundTop);
            e.setOnGround(true);
            e.setVy(0.0f);
        } else if (e.getY() > groundTop) {
            float vy = e.getVy() - GRAVITY * dt;
            double nextY = e.getY() + vy * dt;
            if (nextY <= groundTop) {
                e.setY(groundTop);
                e.setVy(0.0f);
                e.setOnGround(true);
            } else {
                e.setY(nextY);
                e.setVy(vy);
                e.setOnGround(false);
            }
        } else if (groundTop - e.getY() <= 1.2) {
            e.setY(groundTop);
            e.setVy(0.0f);
            e.setOnGround(true);
        }
    }

    /**
     * Scans a column downward checking {@code isWater()} and {@code isLeaves()} before {@code isSolid()}.
     * Writes: {@code out[0] = groundTopY} (top face of solid surface, -1 if none),
     * {@code out[1] = waterSurfaceY} (top face of highest water block),
     * {@code out[2] = waterDepth}, {@code out[3] = hasWater (1 or 0)}.
     */
    private void inspectColumn(ChunkManager cm, WorldBounds bounds, int bx, int bz, int startY, int[] out) {
        out[0] = -1;
        out[1] = -1;
        out[2] = 0;
        out[3] = 0;

        int maxY = Math.min(bounds.getHeight() - 1, startY);
        int highestWaterBlockY = -1;

        for (int y = maxY; y >= 0; y--) {
            BlockState s = cm.getBlockStateAt(bx, y, bz);
            if (s == null || s.isAir() || s.isPlant()) continue;
            if (s.isWater()) {
                if (highestWaterBlockY < 0) {
                    highestWaterBlockY = y;
                }
                continue;
            }
            if (s.isLeaves()) {
                continue;
            }
            if (s.isSolid()) {
                out[0] = y + 1;
                if (highestWaterBlockY >= 0) {
                    out[1] = highestWaterBlockY + 1;
                    out[2] = Math.max(0, highestWaterBlockY - y);
                    out[3] = 1;
                }
                return;
            }
        }
        if (highestWaterBlockY >= 0) {
            out[0] = -1; // Do not fabricate a fake solid floor at Y=0.
            out[1] = highestWaterBlockY + 1;
            out[2] = highestWaterBlockY + 1;
            out[3] = 1;
        }
    }

    private static int sampleRiverSurface(TerrainGenerator gen, int wx, int wz, int fallbackY) {
        WorldHydrologyField.WaterSample s = gen.sampleWaterAt(wx, wz);
        if (s.isWetted() && s.waterSurfaceY() != WorldHydrologyField.RawWaterQuery.NO_WATER) {
            return s.waterSurfaceY();
        }
        return fallbackY;
    }

    /**
     * Authoritative V7 hydrology water-body classification at {@code (bx, bz)}.
     * Returns {@link WorldHydrologyField.WaterBodyKind#NONE} on V1-V6 worlds or dry columns.
     */
    public WorldHydrologyField.WaterBodyKind getWaterBodyKindAt(ChunkManager cm, int bx, int bz) {
        if (cm == null) return WorldHydrologyField.WaterBodyKind.NONE;
        TerrainGenerator gen = cm.getGenerator();
        if (gen == null || !gen.isHydrologyV7()) return WorldHydrologyField.WaterBodyKind.NONE;
        WorldHydrologyField.WaterSample ws = gen.sampleWaterAt(bx, bz);
        return (ws != null && ws.isWetted()) ? ws.kind() : WorldHydrologyField.WaterBodyKind.NONE;
    }

    private boolean hasHeadroom(ChunkManager cm, WorldBounds bounds, int bx, int baseY, int bz, int blocks) {
        for (int dy = 0; dy < blocks; dy++) {
            int y = baseY + dy;
            if (y >= bounds.getHeight()) return false;
            BlockState s = cm.getBlockStateAt(bx, y, bz);
            if (s == null || s.isAir() || s.isPlant() || s.isWater() || s.isLeaves()) continue;
            if (s.isSolid()) return false;
        }
        return true;
    }

    // --- Spawning ---

    private void attemptSpawns(
            ChunkManager cm, double playerX, double playerY, double playerZ,
            double timeOfDayTicks, float stormIntensity
    ) {
        WorldBounds bounds = cm.getWorldBounds();
        TerrainGenerator gen = cm.getGenerator();
        if (gen == null) return;

        // Population-dependent spawn pacing (responsive when sparse, gentle near capacity).
        float loadRatio = (float) entities.size() / Math.max(1, maxEntities);
        int attempts = Math.max(1, Math.round(SPAWN_ATTEMPTS_PER_CYCLE * (1.0f - 0.65f * loadRatio)));
        double rMinSq = minSpawnRadius * minSpawnRadius;
        double rMaxSq = maxSpawnRadius * maxSpawnRadius;
        int biomeCap = Math.max(8, (int) Math.ceil(maxEntities * 0.40));

        for (int attempt = 0; attempt < attempts; attempt++) {
            if (entities.size() >= maxEntities) return;

            // Area-uniform radial sampling over the spawn annulus [minSpawnRadius, maxSpawnRadius].
            double angle = nextFloat() * TWO_PI;
            double radius = Math.sqrt(rMinSq + (rMaxSq - rMinSq) * nextFloat());
            int bx = (int) Math.floor(playerX + Math.cos(angle) * radius);
            int bz = (int) Math.floor(playerZ + Math.sin(angle) * radius);
            if (!bounds.isValidHorizontal(bx, bz)) continue;
            if (!cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) continue;

            // Avoid cramming groups too close to existing entities.
            if (isTooCrowded(bx + 0.5, bz + 0.5)) continue;

            Biome biome = gen.resolveBiomeAt(bx, bz);
            String biomeId = (biome != null && biome.getId() != null) ? biome.getId() : "plains";
            if (countEntitiesInBiome(biomeId) >= biomeCap) continue;

            List<FaunaSpecies> candidates = registry.getSpeciesForBiome(biomeId);
            if (candidates.isEmpty()) continue;

            FaunaSpecies chosen = pickWeightedSpecies(candidates, timeOfDayTicks, stormIntensity);
            if (chosen == null) continue;

            int speciesCap = Math.max(Math.max(4, chosen.herdMax() * 2), (int) Math.ceil(maxEntities * 0.20));
            int remainingSpeciesBudget = speciesCap - countEntitiesOfSpecies(chosen);
            if (remainingSpeciesBudget <= 0) continue;

            int herdSize = chosen.herdMin()
                    + (chosen.herdMax() > chosen.herdMin()
                    ? nextInt(chosen.herdMax() - chosen.herdMin() + 1) : 0);
            herdSize = Math.min(herdSize, Math.min(maxEntities - entities.size(), remainingSpeciesBudget));

            int searchTop = Math.min(bounds.getHeight() - 1, Math.max(160, (int) Math.floor(playerY) + 64));
            int existingCountBeforeHerd = entities.size();
            double intraHerdMinDist = Math.max(1.5, chosen.width() * 1.4);
            double interGroupMinDist = 4.0;

            for (int m = 0; m < herdSize; m++) {
                int ox = (m == 0) ? bx : bx + nextInt(9) - 4;
                int oz = (m == 0) ? bz : bz + nextInt(9) - 4;
                if (!bounds.isValidHorizontal(ox, oz)) continue;
                if (!cm.isChunkLoaded(WorldBounds.toChunkX(ox), WorldBounds.toChunkZ(oz))) continue;

                // Validate EVERY member's actual biome matches the anchor biome (F-06).
                String memberBiomeId = resolveBiomeId(gen, ox, oz, biomeId);
                if (!memberBiomeId.equals(biomeId)) continue;

                double sx = ox + 0.5;
                double sz = oz + 0.5;
                if (m > 0 && isHerdMemberCrowded(sx, sz, existingCountBeforeHerd, intraHerdMinDist, interGroupMinDist)) {
                    continue;
                }

                inspectColumn(cm, bounds, ox, oz, searchTop, colScratch);
                int groundTop = colScratch[0];
                int waterTop = colScratch[1];
                int waterDepth = colScratch[2];
                boolean hasWater = colScratch[3] == 1;
                if (groundTop < 0) continue;

                // Deterministic environmental suitability scoring (F-07).
                float suit = evaluateHabitatSuitability(cm, gen, bounds, chosen, memberBiomeId, ox, oz,
                        groundTop, waterTop, waterDepth, hasWater);
                if (suit < 0.35f || nextFloat() > suit) continue;

                double sy;
                if (chosen.isAquatic()) {
                    int minDepth = Math.max(2, (int) Math.ceil(chosen.swimMinDepth()));
                    if (!hasWater || waterDepth < minDepth) continue;
                    sy = Math.max(groundTop + 0.6, waterTop - 1.25);
                    FaunaEntity ent = spawnEntity(chosen, sx, sy, sz, nextFloat() * TWO_PI);
                    ent.setGroundY(groundTop);
                    ent.setInWater(true);
                    ent.setOnGround(false);
                    ent.setCurrentBiomeId(memberBiomeId);
                } else if (chosen.isAirborne()) {
                    float refSurface = hasWater ? Math.max(groundTop, waterTop) : groundTop;
                    float alt = lerp(chosen.flightMinAlt(), chosen.flightMaxAlt(), 0.25f + nextFloat() * 0.55f);
                    sy = Math.min(bounds.getHeight() - 2.0, refSurface + alt);
                    FaunaEntity ent = spawnEntity(chosen, sx, sy, sz, nextFloat() * TWO_PI);
                    ent.setGroundY(refSurface);
                    ent.preferredAlt = alt;
                    ent.setCurrentBiomeId(memberBiomeId);
                } else if (chosen.isAmphibious()) {
                    if (hasWater) {
                        sy = waterTop + 0.04;
                        FaunaEntity ent = spawnEntity(chosen, sx, sy, sz, nextFloat() * TWO_PI);
                        ent.setGroundY(groundTop);
                        ent.setInWater(true);
                        ent.setOnGround(false);
                        ent.setState(FaunaState.SWIM);
                        ent.setCurrentBiomeId(memberBiomeId);
                    } else {
                        int headroom = Math.max(2, (int) Math.ceil(chosen.height()));
                        if (!hasHeadroom(cm, bounds, ox, groundTop, oz, headroom)) continue;
                        FaunaEntity ent = spawnEntity(chosen, sx, groundTop, sz, nextFloat() * TWO_PI);
                        ent.setGroundY(groundTop);
                        ent.setOnGround(true);
                        ent.setCurrentBiomeId(memberBiomeId);
                    }
                } else {
                    // TERRESTRIAL, HOPPER, CRAB_SCUTTLER: require dry solid surface + 2+ blocks headroom.
                    if (hasWater && waterDepth >= 1) continue;
                    int headroom = Math.max(2, (int) Math.ceil(chosen.height()));
                    if (!hasHeadroom(cm, bounds, ox, groundTop, oz, headroom)) continue;
                    FaunaEntity ent = spawnEntity(chosen, sx, groundTop, sz, nextFloat() * TWO_PI);
                    ent.setGroundY(groundTop);
                    ent.setOnGround(true);
                    ent.setCurrentBiomeId(memberBiomeId);
                }
            }
        }
    }

    /**
     * Public deterministic habitat-suitability query in {@code [0.0, 1.0]} for tests and inspection.
     */
    public float evaluateHabitatSuitability(ChunkManager cm, FaunaSpecies sp, int bx, int bz) {
        if (cm == null || sp == null) return 0.0f;
        WorldBounds bounds = cm.getWorldBounds();
        if (!bounds.isValidHorizontal(bx, bz) || !cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            return 0.0f;
        }
        TerrainGenerator gen = cm.getGenerator();
        String biomeId = resolveBiomeId(gen, bx, bz, sp.homeBiomeId());
        inspectColumn(cm, bounds, bx, bz, bounds.getHeight() - 1, colScratch);
        if (colScratch[0] < 0) return 0.0f;
        return evaluateHabitatSuitability(cm, gen, bounds, sp, biomeId, bx, bz,
                colScratch[0], colScratch[1], colScratch[2], colScratch[3] == 1);
    }

    private float evaluateHabitatSuitability(
            ChunkManager cm, TerrainGenerator gen, WorldBounds bounds, FaunaSpecies sp,
            String biomeId, int bx, int bz, int groundTop, int waterTop, int waterDepth, boolean hasWater
    ) {
        if (sp.isAquatic()) {
            int minDepth = Math.max(2, (int) Math.ceil(sp.swimMinDepth()));
            if (!hasWater || waterDepth < minDepth) return 0.0f;
            float depthScore = Math.clamp(waterDepth / Math.max(3.0f, minDepth + 3.0f), 0.45f, 1.0f);
            // F-12: Distinguish ocean vs freshwater lake/river/wetland on V7 hydrology worlds.
            if (gen != null && gen.isHydrologyV7()) {
                WorldHydrologyField.WaterBodyKind kind = getWaterBodyKindAt(cm, bx, bz);
                boolean marineSpecies = sp.id().equals("tide_dolphin") || sp.id().equals("reef_ray");
                if (marineSpecies) {
                    if (kind == WorldHydrologyField.WaterBodyKind.PRIMARY_OCEAN
                            || kind == WorldHydrologyField.WaterBodyKind.INLAND_SEA) {
                        depthScore = Math.min(1.0f, depthScore * 1.15f);
                    } else if (kind == WorldHydrologyField.WaterBodyKind.INLAND_LAKE) {
                        depthScore *= 0.65f;
                    } else if (kind == WorldHydrologyField.WaterBodyKind.WETLAND_POOL
                            || kind == WorldHydrologyField.WaterBodyKind.RIVER) {
                        depthScore *= 0.30f;
                    }
                }
            }
            return depthScore;
        }
        if (sp.isAirborne()) {
            return 0.85f;
        }

        // Grounded & amphibious slope check against loaded cardinal neighbors.
        int maxSlope = 0;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int refTop = Math.max(groundTop, hasWater ? waterTop : groundTop);
        for (int i = 0; i < 4; i++) {
            int nx = bx + dirs[i][0];
            int nz = bz + dirs[i][1];
            if (!bounds.isValidHorizontal(nx, nz) || !cm.isChunkLoaded(WorldBounds.toChunkX(nx), WorldBounds.toChunkZ(nz))) {
                continue;
            }
            inspectColumn(cm, bounds, nx, nz, Math.min(bounds.getHeight() - 1, refTop + 8), neighborColScratch);
            if (neighborColScratch[0] >= 0) {
                int dy = Math.abs(neighborColScratch[0] - groundTop);
                if (dy > maxSlope) maxSlope = dy;
            }
        }
        boolean mountainClimber = sp.id().equals("crag_ibex");
        if (!mountainClimber && maxSlope >= 5) {
            return 0.0f;
        }
        float slopeScore = mountainClimber
                ? Math.clamp(1.0f - Math.max(0, maxSlope - 3) * 0.14f, 0.45f, 1.0f)
                : Math.clamp(1.0f - Math.max(0, maxSlope - 1) * 0.22f, 0.25f, 1.0f);

        // Local forage / canopy shelter scan in immediate 3x3 patch.
        int plantHits = 0;
        int leafHits = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int sx = bx + dx;
                int sz = bz + dz;
                if (!bounds.isValidHorizontal(sx, sz) || !cm.isChunkLoaded(WorldBounds.toChunkX(sx), WorldBounds.toChunkZ(sz))) {
                    continue;
                }
                for (int dy = 0; dy <= 3; dy++) {
                    int sy = groundTop + dy;
                    if (sy >= bounds.getHeight()) break;
                    BlockState s = cm.getBlockStateAt(sx, sy, sz);
                    if (s == null) continue;
                    if (s.isPlant()) plantHits++;
                    else if (s.isLeaves()) leafHits++;
                }
            }
        }

        float score = 0.72f * slopeScore;
        if (plantHits > 0) {
            score += Math.min(0.18f, plantHits * 0.045f);
        }
        boolean woodland = "forest".equals(biomeId) || "stormwood".equals(biomeId) || "lantern_valley".equals(biomeId);
        if (woodland && leafHits > 0) {
            score += Math.min(0.15f, leafHits * 0.04f);
        }

        // Surface appropriateness (avoid spawning lowland grazers on ice/bare rock).
        if (!sp.isAmphibious() && groundTop > 0) {
            BlockState surf = cm.getBlockStateAt(bx, groundTop - 1, bz);
            if (surf != null && "plains".equals(biomeId)) {
                String blockId = surf.getBlock().getId();
                if (blockId != null && (blockId.contains("ice") || blockId.contains("snow"))) {
                    score *= 0.45f;
                }
            }
        }

        if (sp.isAmphibious() && hasWater && gen != null && gen.isHydrologyV7()) {
            WorldHydrologyField.WaterBodyKind kind = getWaterBodyKindAt(cm, bx, bz);
            if (kind == WorldHydrologyField.WaterBodyKind.INLAND_LAKE
                    || kind == WorldHydrologyField.WaterBodyKind.WETLAND_POOL
                    || kind == WorldHydrologyField.WaterBodyKind.RIVER) {
                score = Math.min(1.0f, score + 0.15f);
            }
        }

        // Integrate V4+ FloraEcologyModel density / clearing signal when available.
        if (gen != null && gen.getFloraEcologyModel() != null) {
            var eco = gen.getFloraEcologyModel();
            double clearing = eco.computeClearingFactor(bx, bz, biomeId);
            double macro = eco.sampleForestMacroDensity(bx, bz);
            if (woodland) {
                score *= (float) (0.78 + 0.30 * Math.clamp(macro, 0.0, 1.0));
            } else if ("plains".equals(biomeId) || "desert".equals(biomeId) || "static_moor".equals(biomeId)) {
                score *= (float) (0.80 + 0.25 * Math.clamp(clearing, 0.0, 1.0));
            }
        }

        return Math.clamp(score, 0.0f, 1.0f);
    }

    private int countEntitiesInBiome(String biomeId) {
        int count = 0;
        for (int i = 0, n = entities.size(); i < n; i++) {
            if (biomeId.equals(entities.get(i).getCurrentBiomeId())) {
                count++;
            }
        }
        return count;
    }

    private int countEntitiesOfSpecies(FaunaSpecies sp) {
        int count = 0;
        for (int i = 0, n = entities.size(); i < n; i++) {
            if (entities.get(i).getSpecies() == sp) {
                count++;
            }
        }
        return count;
    }

    private boolean isHerdMemberCrowded(double x, double z, int existingCountBeforeHerd,
                                        double intraHerdMinDist, double interGroupMinDist) {
        double intraSq = intraHerdMinDist * intraHerdMinDist;
        double interSq = interGroupMinDist * interGroupMinDist;
        for (int i = 0, n = entities.size(); i < n; i++) {
            FaunaEntity other = entities.get(i);
            double dx = other.getX() - x;
            double dz = other.getZ() - z;
            double d2 = dx * dx + dz * dz;
            double minSq = (i < existingCountBeforeHerd) ? interSq : intraSq;
            if (d2 < minSq) {
                return true;
            }
        }
        return false;
    }

    private void computeSeparation(FaunaEntity e, float sepRadius, double[] outXZ) {
        outXZ[0] = 0.0;
        outXZ[1] = 0.0;
        float sepSq = sepRadius * sepRadius;
        for (int i = 0, n = entities.size(); i < n; i++) {
            FaunaEntity other = entities.get(i);
            if (other == e || other.isDespawning()) continue;
            double dx = e.getX() - other.getX();
            double dz = e.getZ() - other.getZ();
            double d2 = dx * dx + dz * dz;
            if (d2 > 1e-4 && d2 < sepSq) {
                double d = Math.sqrt(d2);
                double weight = (sepRadius - d) / sepRadius;
                outXZ[0] += (dx / d) * weight;
                outXZ[1] += (dz / d) * weight;
            }
        }
    }

    private boolean canStepGround(FaunaEntity e, float vx, float vz, float dt, ChunkManager cm, WorldBounds bounds,
                                  int maxStepUp, int maxDrop, boolean allowWater) {
        double nextX = e.getX() + vx * dt;
        double nextZ = e.getZ() + vz * dt;
        int bx = (int) Math.floor(nextX);
        int bz = (int) Math.floor(nextZ);
        if (!bounds.isValidHorizontal(bx, bz) || !cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) {
            return false;
        }
        int curFloor = (int) Math.floor(e.getY() + 0.01);
        inspectColumn(cm, bounds, bx, bz, Math.min(bounds.getHeight() - 1, curFloor + 6), neighborColScratch);
        int groundTop = neighborColScratch[0];
        if (groundTop < 0) return false;
        if (!allowWater && neighborColScratch[3] == 1 && neighborColScratch[2] >= 2) return false;
        int dy = groundTop - curFloor;
        if (dy > maxStepUp || dy < -maxDrop) return false;
        int headroom = Math.max(2, (int) Math.ceil(e.getSpecies().height()));
        return hasHeadroom(cm, bounds, bx, groundTop, bz, headroom);
    }

    private float pickAvoidanceYaw(FaunaEntity e, float blockedYaw, float speed, float dt,
                                   ChunkManager cm, WorldBounds bounds, int maxStepUp, int maxDrop, boolean allowWater) {
        float offset = 0.7853982f; // 45 degrees
        float leftYaw = FaunaEntity.wrapAngle(blockedYaw + offset);
        float rightYaw = FaunaEntity.wrapAngle(blockedYaw - offset);
        boolean leftOk = canStepGround(e, (float) Math.sin(leftYaw) * speed, (float) Math.cos(leftYaw) * speed,
                dt, cm, bounds, maxStepUp, maxDrop, allowWater);
        boolean rightOk = canStepGround(e, (float) Math.sin(rightYaw) * speed, (float) Math.cos(rightYaw) * speed,
                dt, cm, bounds, maxStepUp, maxDrop, allowWater);
        if (leftOk && !rightOk) return leftYaw;
        if (rightOk && !leftOk) return rightYaw;
        if (leftOk) return nextFloat() < 0.5f ? leftYaw : rightYaw;
        return blockedYaw;
    }

    private FaunaSpecies pickWeightedSpecies(List<FaunaSpecies> candidates, double tod, float storm) {
        int count = candidates.size();
        if (count > weightScratch.length) {
            int newCap = Math.max(count, weightScratch.length * 2);
            weightScratch = new float[newCap];
            speciesScratch = new FaunaSpecies[newCap];
        }
        float total = 0.0f;
        for (int i = 0; i < count; i++) {
            FaunaSpecies sp = candidates.get(i);
            int speciesCap = Math.max(Math.max(4, sp.herdMax() * 2), (int) Math.ceil(maxEntities * 0.20));
            if (countEntitiesOfSpecies(sp) >= speciesCap) {
                speciesScratch[i] = sp;
                weightScratch[i] = 0.0f;
                continue;
            }
            float w = sp.spawnWeight() * sp.getActivityMultiplier(tod, storm);
            speciesScratch[i] = sp;
            weightScratch[i] = w;
            total += w;
        }
        if (total <= 0.0f) return null;
        float roll = nextFloat() * total;
        float acc = 0.0f;
        for (int i = 0; i < count; i++) {
            acc += weightScratch[i];
            if (weightScratch[i] > 0.0f && roll <= acc) return speciesScratch[i];
        }
        for (int i = count - 1; i >= 0; i--) {
            if (weightScratch[i] > 0.0f) return speciesScratch[i];
        }
        return null;
    }

    private boolean isTooCrowded(double x, double z) {
        for (int i = 0, n = entities.size(); i < n; i++) {
            FaunaEntity e = entities.get(i);
            double dx = e.getX() - x;
            double dz = e.getZ() - z;
            if (dx * dx + dz * dz < MIN_SPAWN_SEPARATION_SQ) {
                return true;
            }
        }
        return false;
    }

    private void enterIdleOrWander(FaunaEntity e, ChunkManager cm, WorldBounds bounds, float activity) {
        float activeNorm = Math.clamp((activity - 0.15f) / 1.15f, 0.15f, 0.95f);
        if (nextFloat() < (0.25f + 0.45f * activeNorm)) {
            pickGroundWanderTarget(e, cm, bounds, 5.0f, 14.0f);
            e.setState(FaunaState.WANDER);
            e.setStateDuration(3.5f + nextFloat() * (3.0f + 2.5f * activeNorm));
        } else {
            e.setState(FaunaState.IDLE);
            e.setStateDuration(2.0f + nextFloat() * (4.0f - 1.5f * activeNorm));
        }
        e.setStateTimer(0.0f);
    }

    private void pickGroundWanderTarget(FaunaEntity e, ChunkManager cm, WorldBounds bounds, float minDist, float maxDist) {
        TerrainGenerator gen = (cm != null) ? cm.getGenerator() : null;
        String homeBiome = e.getSpecies().homeBiomeId();
        double cx = lerp((float) e.getX(), (float) e.getHomeX(), 0.25f);
        double cz = lerp((float) e.getZ(), (float) e.getHomeZ(), 0.25f);
        double fallbackTx = e.getX();
        double fallbackTz = e.getZ();

        for (int attempt = 0; attempt < 4; attempt++) {
            float angle = nextFloat() * TWO_PI;
            float dist = lerp(minDist, maxDist, nextFloat());
            double tx = cx + Math.cos(angle) * dist;
            double tz = cz + Math.sin(angle) * dist;
            int bx = (int) Math.floor(tx);
            int bz = (int) Math.floor(tz);
            if (attempt == 0) {
                fallbackTx = tx;
                fallbackTz = tz;
            }
            if (bounds != null && !bounds.isValidHorizontal(bx, bz)) continue;
            if (cm != null && !cm.isChunkLoaded(WorldBounds.toChunkX(bx), WorldBounds.toChunkZ(bz))) continue;
            if (gen != null) {
                String targetBiome = resolveBiomeId(gen, bx, bz, homeBiome);
                if (!targetBiome.equals(e.getCurrentBiomeId())) continue;
            }
            e.setTarget(tx, e.getY(), tz);
            return;
        }
        e.setTarget(fallbackTx, e.getY(), fallbackTz);
    }

    private static String resolveBiomeId(TerrainGenerator gen, int bx, int bz, String fallback) {
        if (gen == null) return fallback;
        Biome biome = gen.resolveBiomeAt(bx, bz);
        return (biome != null && biome.getId() != null && !biome.getId().isBlank()) ? biome.getId() : fallback;
    }

    private void recordSighting(FaunaEntity e, int currentDay, String observedBiomeId) {
        FaunaSpecies sp = e.getSpecies();
        String id = sp.id();
        String biomeToStore = (observedBiomeId != null && !observedBiomeId.isBlank()) ? observedBiomeId : sp.homeBiomeId();
        FaunaSighting existing = sightings.get(id);
        if (existing == null) {
            sightings.put(id, new FaunaSighting(id, currentDay, biomeToStore, 1, e.getX(), e.getZ()));
        } else {
            sightings.put(id, new FaunaSighting(
                    id,
                    existing.firstSeenDay(),
                    existing.biomeId(),
                    existing.sightingCount() + 1,
                    e.getX(),
                    e.getZ()
            ));
        }
    }

    // --- Persistence ---

    public String getLastLoadError() {
        return lastLoadError;
    }

    public String toJson(String worldId) {
        JsonObject root = new JsonObject();
        root.addProperty("formatVersion", FORMAT_VERSION);
        root.addProperty("worldId", worldId != null ? worldId : "");

        JsonArray sightArr = new JsonArray();
        for (FaunaSighting s : sightings.values()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("speciesId", s.speciesId());
            obj.addProperty("firstSeenDay", s.firstSeenDay());
            obj.addProperty("biomeId", s.biomeId());
            obj.addProperty("sightingCount", s.sightingCount());
            obj.addProperty("lastSeenX", s.lastSeenX());
            obj.addProperty("lastSeenZ", s.lastSeenZ());
            sightArr.add(obj);
        }
        root.add("sightings", sightArr);

        JsonArray entArr = new JsonArray();
        for (int i = 0, n = entities.size(); i < n; i++) {
            FaunaEntity e = entities.get(i);
            if (e.isDespawning()) continue;
            JsonObject obj = new JsonObject();
            obj.addProperty("entityId", e.getEntityId());
            obj.addProperty("speciesId", e.getSpecies().id());
            obj.addProperty("x", e.getX());
            obj.addProperty("y", e.getY());
            obj.addProperty("z", e.getZ());
            obj.addProperty("prevX", e.getPrevX());
            obj.addProperty("prevY", e.getPrevY());
            obj.addProperty("prevZ", e.getPrevZ());
            obj.addProperty("vx", e.getVx());
            obj.addProperty("vy", e.getVy());
            obj.addProperty("vz", e.getVz());
            obj.addProperty("yaw", e.getYaw());
            obj.addProperty("prevYaw", e.getPrevYaw());
            obj.addProperty("pitch", e.getPitch());
            obj.addProperty("prevPitch", e.getPrevPitch());
            obj.addProperty("roll", e.getRoll());
            obj.addProperty("prevRoll", e.getPrevRoll());
            obj.addProperty("scale", e.getScale());
            obj.addProperty("variantSeed", e.getVariantSeed());
            obj.addProperty("homeX", e.getHomeX());
            obj.addProperty("homeZ", e.getHomeZ());
            obj.addProperty("targetX", e.getTargetX());
            obj.addProperty("targetY", e.getTargetY());
            obj.addProperty("targetZ", e.getTargetZ());
            obj.addProperty("state", e.getState().name());
            obj.addProperty("stateTimer", e.getStateTimer());
            obj.addProperty("stateDuration", e.getStateDuration());
            obj.addProperty("animPhase", e.getAnimPhase());
            obj.addProperty("prevAnimPhase", e.getPrevAnimPhase());
            obj.addProperty("animSpeed", e.getAnimSpeed());
            obj.addProperty("inWater", e.isInWater());
            obj.addProperty("onGround", e.isOnGround());
            obj.addProperty("groundY", e.getGroundY());
            obj.addProperty("skyVisibility", e.getSkyVisibility());
            obj.addProperty("fadeAlpha", e.getFadeAlpha());
            obj.addProperty("prevFadeAlpha", e.getPrevFadeAlpha());
            obj.addProperty("ageSeconds", e.getAgeSeconds());
            obj.addProperty("unloadedSeconds", e.unloadedSeconds);
            obj.addProperty("strafeSign", e.strafeSign);
            obj.addProperty("orbitRadius", e.orbitRadius);
            obj.addProperty("orbitAngle", e.orbitAngle);
            obj.addProperty("orbitDir", e.orbitDir);
            obj.addProperty("preferredAlt", e.preferredAlt);
            obj.addProperty("hopCooldown", e.hopCooldown);
            obj.addProperty("howlCooldown", e.howlCooldown);
            obj.addProperty("leapCooldown", e.leapCooldown);
            obj.addProperty("soarCooldown", e.soarCooldown);
            obj.addProperty("sightingActive", e.sightingActive);
            obj.addProperty("currentBiomeId", e.getCurrentBiomeId());
            entArr.add(obj);
        }
        root.add("entities", entArr);
        return GSON.toJson(root);
    }

    public boolean loadFromJson(String json, String expectedWorldId) {
        return loadFromJson(json, expectedWorldId, null);
    }

    public boolean loadFromJson(String json, String expectedWorldId, WorldBounds worldBounds) {
        lastLoadError = null;
        if (json == null || json.isBlank()) {
            lastLoadError = "fauna JSON is null or blank";
            return false;
        }
        if (expectedWorldId == null) {
            lastLoadError = "expectedWorldId is null";
            return false;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                lastLoadError = "fauna JSON root is not an object";
                return false;
            }
            JsonObject root = parsed.getAsJsonObject();

            int version = root.has("formatVersion") ? root.get("formatVersion").getAsInt() : -1;
            if (version != 1 && version != FORMAT_VERSION) {
                lastLoadError = "unsupported fauna formatVersion: " + version;
                return false;
            }

            String savedWorldId = root.has("worldId") ? root.get("worldId").getAsString() : "";
            if (!expectedWorldId.equals(savedWorldId)) {
                lastLoadError = "worldId mismatch (saved='" + savedWorldId + "', expected='" + expectedWorldId + "')";
                return false;
            }

            Map<String, FaunaSighting> loadedSightings = new LinkedHashMap<>();
            if (root.has("sightings") && root.get("sightings").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("sightings")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject obj = el.getAsJsonObject();
                    String sid = optString(obj, "speciesId", "");
                    if (!registry.hasSpecies(sid)) continue;
                    double lx = optDouble(obj, "lastSeenX", 0.0);
                    double lz = optDouble(obj, "lastSeenZ", 0.0);
                    if (!Double.isFinite(lx) || !Double.isFinite(lz)) continue;
                    int day = Math.max(0, optInt(obj, "firstSeenDay", 0));
                    int count = Math.max(1, optInt(obj, "sightingCount", 1));
                    String biomeId = optString(obj, "biomeId", registry.getSpecies(sid).homeBiomeId());
                    loadedSightings.put(sid, new FaunaSighting(sid, day, biomeId, count, lx, lz));
                }
            }

            List<FaunaEntity> loadedEntities = new ArrayList<>();
            Set<Long> usedIds = new HashSet<>();
            long idSeq = nextEntityId;
            if (root.has("entities") && root.get("entities").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("entities")) {
                    if (loadedEntities.size() >= maxEntities) break;
                    if (!el.isJsonObject()) continue;
                    JsonObject obj = el.getAsJsonObject();
                    String sid = optString(obj, "speciesId", "");
                    FaunaSpecies sp = registry.getSpecies(sid);
                    if (sp == null) continue;

                    double x = optDouble(obj, "x", Double.NaN);
                    double y = optDouble(obj, "y", Double.NaN);
                    double z = optDouble(obj, "z", Double.NaN);
                    float yaw = optFloat(obj, "yaw", 0.0f);
                    float scale = optFloat(obj, "scale", 1.0f);
                    if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                            || !Float.isFinite(yaw) || !Float.isFinite(scale) || scale <= 0.0f) {
                        continue;
                    }
                    if (worldBounds != null) {
                        int bx = (int) Math.floor(x);
                        int bz = (int) Math.floor(z);
                        if (!worldBounds.isValidHorizontal(bx, bz) || y < 0.0 || y >= worldBounds.getHeight()) {
                            continue;
                        }
                    }

                    long savedId = optLong(obj, "entityId", -1L);
                    long assignedId;
                    if (savedId > 0L && usedIds.add(savedId)) {
                        assignedId = savedId;
                        idSeq = Math.max(idSeq, savedId + 1L);
                    } else {
                        while (!usedIds.add(idSeq)) {
                            idSeq++;
                        }
                        assignedId = idSeq++;
                    }

                    int variantSeed = optInt(obj, "variantSeed", 0);
                    FaunaEntity e = new FaunaEntity(assignedId, sp, x, y, z, yaw, scale, variantSeed);
                    double hx = optDouble(obj, "homeX", x);
                    double hz = optDouble(obj, "homeZ", z);
                    if (Double.isFinite(hx) && Double.isFinite(hz)) {
                        e.setHome(hx, hz);
                    }
                    double tx = optDouble(obj, "targetX", x);
                    double ty = optDouble(obj, "targetY", y);
                    double tz = optDouble(obj, "targetZ", z);
                    if (Double.isFinite(tx) && Double.isFinite(ty) && Double.isFinite(tz)) {
                        e.setTarget(tx, ty, tz);
                    }
                    float vx = optFloat(obj, "vx", 0.0f);
                    float vy = optFloat(obj, "vy", 0.0f);
                    float vz = optFloat(obj, "vz", 0.0f);
                    if (Float.isFinite(vx) && Float.isFinite(vy) && Float.isFinite(vz)) {
                        e.setVelocity(vx, vy, vz);
                    }
                    float pitch = optFloat(obj, "pitch", 0.0f);
                    float roll = optFloat(obj, "roll", 0.0f);
                    if (Float.isFinite(pitch)) e.setPitch(pitch);
                    if (Float.isFinite(roll)) e.setRoll(roll);

                    String stateName = optString(obj, "state", FaunaState.IDLE.name());
                    try {
                        e.setState(FaunaState.valueOf(stateName));
                    } catch (IllegalArgumentException ignored) {
                        e.setState(FaunaState.IDLE);
                    }
                    float stateTimer = optFloat(obj, "stateTimer", 0.0f);
                    float stateDuration = optFloat(obj, "stateDuration", 3.0f);
                    if (Float.isFinite(stateTimer) && stateTimer >= 0.0f) e.setStateTimer(stateTimer);
                    if (Float.isFinite(stateDuration) && stateDuration >= 0.0f) e.setStateDuration(stateDuration);

                    float animPhase = optFloat(obj, "animPhase", 0.0f);
                    float animSpeed = optFloat(obj, "animSpeed", 0.0f);
                    if (Float.isFinite(animPhase)) e.setAnimPhase(animPhase);
                    if (Float.isFinite(animSpeed)) e.setAnimSpeed(animSpeed);

                    e.setInWater(optBoolean(obj, "inWater", sp.isAquatic()));
                    e.setOnGround(optBoolean(obj, "onGround", !sp.isAirborne() && !sp.isAquatic()));
                    float groundY = optFloat(obj, "groundY", (float) y);
                    if (Float.isFinite(groundY)) e.setGroundY(groundY);
                    float skyVis = optFloat(obj, "skyVisibility", 1.0f);
                    if (Float.isFinite(skyVis)) e.setSkyVisibility(skyVis);
                    float fadeAlpha = optFloat(obj, "fadeAlpha", 1.0f);
                    if (Float.isFinite(fadeAlpha)) e.setFadeAlpha(fadeAlpha);
                    float ageSeconds = optFloat(obj, "ageSeconds", 0.0f);
                    if (Float.isFinite(ageSeconds) && ageSeconds >= 0.0f) e.setAgeSeconds(ageSeconds);
                    float unloadedSeconds = optFloat(obj, "unloadedSeconds", 0.0f);
                    if (Float.isFinite(unloadedSeconds) && unloadedSeconds >= 0.0f) e.unloadedSeconds = unloadedSeconds;

                    float strafeSign = optFloat(obj, "strafeSign", 1.0f);
                    if (Float.isFinite(strafeSign) && strafeSign != 0.0f) e.strafeSign = Math.copySign(1.0f, strafeSign);
                    float orbitRadius = optFloat(obj, "orbitRadius", 12.0f);
                    if (Float.isFinite(orbitRadius) && orbitRadius > 0.0f) e.orbitRadius = orbitRadius;
                    float orbitAngle = optFloat(obj, "orbitAngle", 0.0f);
                    if (Float.isFinite(orbitAngle)) e.orbitAngle = FaunaEntity.wrapAngle(orbitAngle);
                    float orbitDir = optFloat(obj, "orbitDir", 1.0f);
                    if (Float.isFinite(orbitDir) && orbitDir != 0.0f) e.orbitDir = Math.copySign(1.0f, orbitDir);
                    float preferredAlt = optFloat(obj, "preferredAlt", sp.flightMinAlt());
                    if (Float.isFinite(preferredAlt)) e.preferredAlt = preferredAlt;

                    float hopCd = optFloat(obj, "hopCooldown", 0.0f);
                    float howlCd = optFloat(obj, "howlCooldown", 0.0f);
                    float leapCd = optFloat(obj, "leapCooldown", 0.0f);
                    float soarCd = optFloat(obj, "soarCooldown", 0.0f);
                    if (Float.isFinite(hopCd)) e.hopCooldown = Math.max(0.0f, hopCd);
                    if (Float.isFinite(howlCd)) e.howlCooldown = Math.max(0.0f, howlCd);
                    if (Float.isFinite(leapCd)) e.leapCooldown = Math.max(0.0f, leapCd);
                    if (Float.isFinite(soarCd)) e.soarCooldown = Math.max(0.0f, soarCd);
                    e.sightingActive = optBoolean(obj, "sightingActive", false);

                    String currentBiome = optString(obj, "currentBiomeId", sp.homeBiomeId());
                    e.setCurrentBiomeId(currentBiome);

                    double px = optDouble(obj, "prevX", x);
                    double py = optDouble(obj, "prevY", y);
                    double pz = optDouble(obj, "prevZ", z);
                    float pYaw = optFloat(obj, "prevYaw", yaw);
                    float pPitch = optFloat(obj, "prevPitch", e.getPitch());
                    float pRoll = optFloat(obj, "prevRoll", e.getRoll());
                    float pAnim = optFloat(obj, "prevAnimPhase", e.getAnimPhase());
                    float pFade = optFloat(obj, "prevFadeAlpha", e.getFadeAlpha());
                    if (Double.isFinite(px) && Double.isFinite(py) && Double.isFinite(pz)
                            && Float.isFinite(pYaw) && Float.isFinite(pPitch) && Float.isFinite(pRoll)
                            && Float.isFinite(pAnim) && Float.isFinite(pFade)) {
                        e.restorePrevious(px, py, pz, pYaw, pPitch, pRoll, pAnim, pFade);
                    } else {
                        e.snapPrevious();
                    }
                    loadedEntities.add(e);
                }
            }

            sightings.clear();
            sightings.putAll(loadedSightings);
            entities.clear();
            entities.addAll(loadedEntities);
            nextEntityId = idSeq;
            return true;
        } catch (RuntimeException ex) {
            lastLoadError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            return false;
        }
    }

    // --- Read APIs & Configuration ---

    public List<FaunaEntity> getEntities() { return entitiesView; }
    public int getEntityCount() { return entities.size(); }
    public Map<String, FaunaSighting> getSightings() { return sightingsView; }
    public int getDiscoveredSpeciesCount() { return sightings.size(); }
    public FaunaRegistry getRegistry() { return registry; }

    public void clear() {
        entities.clear();
        sightings.clear();
        spawnTimer = 0.0f;
    }

    public Map<String, Integer> getCountsBySpecies() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0, n = entities.size(); i < n; i++) {
            String id = entities.get(i).getSpecies().id();
            counts.put(id, counts.getOrDefault(id, 0) + 1);
        }
        return counts;
    }

    public Map<String, Integer> getCountsByBiome() {
        return getCountsByBiome(null);
    }

    public Map<String, Integer> getCountsByBiome(ChunkManager chunkManager) {
        TerrainGenerator gen = (chunkManager != null) ? chunkManager.getGenerator() : null;
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0, n = entities.size(); i < n; i++) {
            FaunaEntity e = entities.get(i);
            String biome = (gen != null)
                    ? resolveBiomeId(gen, (int) Math.floor(e.getX()), (int) Math.floor(e.getZ()), e.getCurrentBiomeId())
                    : e.getCurrentBiomeId();
            counts.put(biome, counts.getOrDefault(biome, 0) + 1);
        }
        return counts;
    }

    public boolean isAutoSpawnEnabled() { return autoSpawnEnabled; }
    public void setAutoSpawnEnabled(boolean enabled) { this.autoSpawnEnabled = enabled; }

    public int getMaxEntities() { return maxEntities; }
    public void setMaxEntities(int maxEntities) { this.maxEntities = Math.max(1, maxEntities); }

    public double getMinSpawnRadius() { return minSpawnRadius; }
    public double getMaxSpawnRadius() { return maxSpawnRadius; }
    public double getDespawnRadius() { return despawnRadius; }
    public double getSightingRadius() { return sightingRadius; }
    public void setSightingRadius(double sightingRadius) { this.sightingRadius = Math.max(1.0, sightingRadius); }

    // --- Allocation-free math & deterministic SplitMix64 RNG ---

    private long nextLong() {
        long z = (rngState += 0x9E3779B97F4A7C15L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private float nextFloat() {
        return (nextLong() >>> 40) * (1.0f / (1L << 24));
    }

    private int nextInt(int bound) {
        if (bound <= 1) return 0;
        long r = nextLong() & 0x7FFFFFFFFFFFFFFFL;
        return (int) (r % bound);
    }

    private static float steerYaw(float current, float target, float maxStep) {
        float diff = FaunaEntity.wrapAngle(target - current);
        if (Math.abs(diff) <= maxStep) return FaunaEntity.wrapAngle(target);
        return FaunaEntity.wrapAngle(current + Math.copySign(maxStep, diff));
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static String optString(JsonObject obj, String key, String fallback) {
        return (obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsString() : fallback;
    }

    private static double optDouble(JsonObject obj, String key, double fallback) {
        return (obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsDouble() : fallback;
    }

    private static float optFloat(JsonObject obj, String key, float fallback) {
        return (obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsFloat() : fallback;
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        return (obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsInt() : fallback;
    }

    private static long optLong(JsonObject obj, String key, long fallback) {
        return (obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsLong() : fallback;
    }

    private static boolean optBoolean(JsonObject obj, String key, boolean fallback) {
        return (obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsBoolean() : fallback;
    }
}

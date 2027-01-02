package com.mcjournal.world.fauna;

/**
 * Runtime state for a single simulated fauna entity.
 *
 * <p><b>Orientation convention:</b> yaw is in radians where {@code 0} faces {@code +Z},
 * matching standard Minecraft/Three.js rigs:
 * {@code forwardX = sin(yaw)}, {@code forwardZ = cos(yaw)}.</p>
 */
public final class FaunaEntity {

    private final long entityId;
    private final FaunaSpecies species;
    private final int variantSeed;
    private final float scale;

    private double x, y, z;
    private double prevX, prevY, prevZ;
    private float vx, vy, vz;

    private float yaw, prevYaw;
    private float pitch, prevPitch;
    private float roll, prevRoll;

    private FaunaState state = FaunaState.IDLE;
    private float stateTimer;
    private float stateDuration = 3.0f;

    private float animPhase, prevAnimPhase;
    private float animSpeed;

    private double homeX, homeZ;
    private double targetX, targetY, targetZ;

    private boolean onGround;
    private boolean inWater;
    private float groundY;
    private float skyVisibility = 1.0f;

    private float fadeAlpha = 0.0f;
    private float prevFadeAlpha = 0.0f;

    private float alertLookYaw;
    private float alertLookPitch;

    private boolean despawning;
    private float ageSeconds;
    private String currentBiomeId;

    // Package-internal tracking fields to keep hot simulation loops allocation-free.
    float unloadedSeconds;
    float strafeSign = 1.0f;
    float orbitRadius = 12.0f;
    float orbitAngle;
    float orbitDir = 1.0f;
    float preferredAlt = 6.0f;
    float hopCooldown;
    float howlCooldown;
    float leapCooldown;
    float soarCooldown;
    boolean sightingActive;

    public FaunaEntity(
            long entityId,
            FaunaSpecies species,
            double x,
            double y,
            double z,
            float yaw,
            float scale,
            int variantSeed
    ) {
        if (species == null) {
            throw new IllegalArgumentException("FaunaSpecies cannot be null");
        }
        this.entityId = entityId;
        this.species = species;
        this.variantSeed = variantSeed;
        this.scale = Math.clamp(scale, species.minScale(), species.maxScale());
        this.x = x;
        this.y = y;
        this.z = z;
        this.prevX = x;
        this.prevY = y;
        this.prevZ = z;
        this.yaw = wrapAngle(yaw);
        this.prevYaw = this.yaw;
        this.homeX = x;
        this.homeZ = z;
        this.targetX = x;
        this.targetY = y;
        this.targetZ = z;
        this.groundY = (float) y;
        this.currentBiomeId = species.homeBiomeId();
    }

    /** Captures the current transform, animation phase, and fade alpha before advancing a tick. */
    public void capturePrevious() {
        prevX = x;
        prevY = y;
        prevZ = z;
        prevYaw = yaw;
        prevPitch = pitch;
        prevRoll = roll;
        prevAnimPhase = animPhase;
        prevFadeAlpha = fadeAlpha;
    }

    /** Snapshots previous values equal to current values (used after teleport/spawn/load). */
    public void snapPrevious() {
        capturePrevious();
    }

    /** Restores previous interpolation transform values explicitly (used during persistence load). */
    public void restorePrevious(
            double prevX, double prevY, double prevZ,
            float prevYaw, float prevPitch, float prevRoll,
            float prevAnimPhase, float prevFadeAlpha
    ) {
        this.prevX = prevX;
        this.prevY = prevY;
        this.prevZ = prevZ;
        this.prevYaw = wrapAngle(prevYaw);
        this.prevPitch = prevPitch;
        this.prevRoll = prevRoll;
        this.prevAnimPhase = prevAnimPhase;
        this.prevFadeAlpha = Math.clamp(prevFadeAlpha, 0.0f, 1.0f);
    }

    public double lerpX(float partialTick) {
        return prevX + (x - prevX) * partialTick;
    }

    public double lerpY(float partialTick) {
        return prevY + (y - prevY) * partialTick;
    }

    public double lerpZ(float partialTick) {
        return prevZ + (z - prevZ) * partialTick;
    }

    public float lerpYaw(float partialTick) {
        return lerpAngle(prevYaw, yaw, partialTick);
    }

    public float lerpPitch(float partialTick) {
        return prevPitch + (pitch - prevPitch) * partialTick;
    }

    public float lerpRoll(float partialTick) {
        return prevRoll + (roll - prevRoll) * partialTick;
    }

    public float lerpAnimPhase(float partialTick) {
        return prevAnimPhase + (animPhase - prevAnimPhase) * partialTick;
    }

    public float lerpFadeAlpha(float partialTick) {
        return prevFadeAlpha + (fadeAlpha - prevFadeAlpha) * partialTick;
    }

    /** Forward unit X component matching {@code 0 = +Z} yaw convention. */
    public float forwardX() {
        return (float) Math.sin(yaw);
    }

    /** Forward unit Z component matching {@code 0 = +Z} yaw convention. */
    public float forwardZ() {
        return (float) Math.cos(yaw);
    }

    public static float wrapAngle(float angle) {
        float twoPi = (float) (Math.PI * 2.0);
        float pi = (float) Math.PI;
        float a = angle % twoPi;
        if (a > pi) a -= twoPi;
        if (a < -pi) a += twoPi;
        return a;
    }

    public static float lerpAngle(float from, float to, float t) {
        return wrapAngle(from + wrapAngle(to - from) * t);
    }

    // --- Getters & Setters ---

    public long getEntityId() { return entityId; }
    public FaunaSpecies getSpecies() { return species; }
    public int getVariantSeed() { return variantSeed; }
    public float getScale() { return scale; }

    public double getX() { return x; }
    public double getY() { return y; }
    public double getZ() { return z; }
    public void setPosition(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }
    public void setX(double x) { this.x = x; }
    public void setY(double y) { this.y = y; }
    public void setZ(double z) { this.z = z; }

    public double getPrevX() { return prevX; }
    public double getPrevY() { return prevY; }
    public double getPrevZ() { return prevZ; }

    public float getVx() { return vx; }
    public float getVy() { return vy; }
    public float getVz() { return vz; }
    public void setVelocity(float vx, float vy, float vz) {
        this.vx = vx;
        this.vy = vy;
        this.vz = vz;
    }
    public void setVx(float vx) { this.vx = vx; }
    public void setVy(float vy) { this.vy = vy; }
    public void setVz(float vz) { this.vz = vz; }

    public float getYaw() { return yaw; }
    public void setYaw(float yaw) { this.yaw = wrapAngle(yaw); }
    public float getPrevYaw() { return prevYaw; }

    public float getPitch() { return pitch; }
    public void setPitch(float pitch) { this.pitch = pitch; }
    public float getPrevPitch() { return prevPitch; }

    public float getRoll() { return roll; }
    public void setRoll(float roll) { this.roll = roll; }
    public float getPrevRoll() { return prevRoll; }

    public FaunaState getState() { return state; }
    public void setState(FaunaState state) {
        if (state != null) {
            this.state = state;
        }
    }

    public float getStateTimer() { return stateTimer; }
    public void setStateTimer(float stateTimer) { this.stateTimer = stateTimer; }
    public float getStateDuration() { return stateDuration; }
    public void setStateDuration(float stateDuration) { this.stateDuration = stateDuration; }

    public float getAnimPhase() { return animPhase; }
    public void setAnimPhase(float animPhase) { this.animPhase = animPhase; }
    public float getPrevAnimPhase() { return prevAnimPhase; }

    public float getAnimSpeed() { return animSpeed; }
    public void setAnimSpeed(float animSpeed) { this.animSpeed = Math.clamp(animSpeed, 0.0f, 1.0f); }

    public double getHomeX() { return homeX; }
    public double getHomeZ() { return homeZ; }
    public void setHome(double homeX, double homeZ) {
        this.homeX = homeX;
        this.homeZ = homeZ;
    }

    public double getTargetX() { return targetX; }
    public double getTargetY() { return targetY; }
    public double getTargetZ() { return targetZ; }
    public void setTarget(double targetX, double targetY, double targetZ) {
        this.targetX = targetX;
        this.targetY = targetY;
        this.targetZ = targetZ;
    }

    public boolean isOnGround() { return onGround; }
    public void setOnGround(boolean onGround) { this.onGround = onGround; }

    public boolean isInWater() { return inWater; }
    public void setInWater(boolean inWater) { this.inWater = inWater; }

    public float getGroundY() { return groundY; }
    public void setGroundY(float groundY) { this.groundY = groundY; }

    public float getSkyVisibility() { return skyVisibility; }
    public void setSkyVisibility(float skyVisibility) {
        this.skyVisibility = Math.clamp(skyVisibility, 0.0f, 1.0f);
    }

    public float getFadeAlpha() { return fadeAlpha; }
    public void setFadeAlpha(float fadeAlpha) {
        this.fadeAlpha = Math.clamp(fadeAlpha, 0.0f, 1.0f);
    }
    public float getPrevFadeAlpha() { return prevFadeAlpha; }

    public float getAlertLookYaw() { return alertLookYaw; }
    public void setAlertLookYaw(float alertLookYaw) { this.alertLookYaw = alertLookYaw; }
    public float getAlertLookPitch() { return alertLookPitch; }
    public void setAlertLookPitch(float alertLookPitch) { this.alertLookPitch = alertLookPitch; }

    public boolean isDespawning() { return despawning; }
    public void setDespawning(boolean despawning) { this.despawning = despawning; }

    public float getAgeSeconds() { return ageSeconds; }
    public void setAgeSeconds(float ageSeconds) { this.ageSeconds = ageSeconds; }

    public String getCurrentBiomeId() { return currentBiomeId; }
    public void setCurrentBiomeId(String currentBiomeId) {
        if (currentBiomeId != null && !currentBiomeId.isBlank()) {
            this.currentBiomeId = currentBiomeId;
        }
    }
}

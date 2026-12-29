package com.mcjournal.world.fauna;

import com.mcjournal.world.time.WorldClock;

/**
 * Immutable ecological and physical specification for a single fauna species.
 */
public record FaunaSpecies(
        String id,
        String displayName,
        String homeBiomeId,
        FaunaLocomotion locomotion,
        FaunaActivityCycle activityCycle,
        int herdMin,
        int herdMax,
        float spawnWeight,
        float width,
        float height,
        float minScale,
        float maxScale,
        float moveSpeed,
        float fleeSpeed,
        float alertRadius,
        float fleeRadius,
        float flightMinAlt,
        float flightMaxAlt,
        float swimMinDepth,
        float emissiveStrength,
        float stormAffinity,
        float shadowRadius,
        FaunaPalette palette,
        String journalNote
) {
    private static final double TWO_PI = Math.PI * 2.0;

    public FaunaSpecies {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("FaunaSpecies id cannot be null or blank");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("FaunaSpecies displayName cannot be null or blank");
        }
        if (homeBiomeId == null || homeBiomeId.isBlank()) {
            throw new IllegalArgumentException("FaunaSpecies homeBiomeId cannot be null or blank");
        }
        if (locomotion == null || activityCycle == null || palette == null) {
            throw new IllegalArgumentException("locomotion, activityCycle, and palette cannot be null for " + id);
        }
        if (herdMin < 1 || herdMax < herdMin) {
            throw new IllegalArgumentException("Invalid herd range [" + herdMin + ", " + herdMax + "] for " + id);
        }
        if (spawnWeight <= 0.0f) {
            throw new IllegalArgumentException("spawnWeight must be positive for " + id);
        }
        if (width <= 0.0f || height <= 0.0f) {
            throw new IllegalArgumentException("width and height must be positive for " + id);
        }
        if (minScale <= 0.0f || maxScale < minScale) {
            throw new IllegalArgumentException("Invalid scale range [" + minScale + ", " + maxScale + "] for " + id);
        }
        if (journalNote == null) {
            journalNote = "";
        }
        stormAffinity = Math.clamp(stormAffinity, 0.0f, 1.0f);
        emissiveStrength = Math.max(0.0f, emissiveStrength);
        shadowRadius = Math.max(0.0f, shadowRadius);
    }

    /**
     * Smooth activity multiplier in {@code [0.20, 1.50]} for spawn weighting and circadian pacing.
     * Never reaches zero so every biome's creatures remain discoverable at any hour.
     *
     * <p>Follows {@link WorldClock}: 0 = Dawn, 6000 = Noon, 12000 = Dusk, 18000 = Midnight.</p>
     */
    public float getActivityMultiplier(double timeOfDayTicks, float stormIntensity) {
        double wrapped = wrapDayTicks(timeOfDayTicks);
        double phase = (wrapped / WorldClock.TICKS_PER_DAY) * TWO_PI; // 0=dawn, PI/2=noon, PI=dusk, 3PI/2=midnight
        float storm = Math.clamp(stormIntensity, 0.0f, 1.0f);

        // +1 at noon, -1 at midnight
        float sunHeight = (float) Math.sin(phase);
        // +1 at dawn & dusk, -1 at noon & midnight
        float twilightPeak = (float) Math.cos(phase * 2.0);

        float base = switch (activityCycle) {
            case DIURNAL -> 0.72f + 0.50f * sunHeight;              // [0.22..1.22]
            case NOCTURNAL -> 0.75f - 0.52f * sunHeight;            // [0.23..1.27]
            case CREPUSCULAR -> 0.78f + 0.48f * twilightPeak;       // [0.30..1.26]
            case CATHEMERAL -> 0.96f + 0.14f * twilightPeak;        // [0.82..1.10]
        };

        float stormAdjust = storm * (stormAffinity * 0.36f - (1.0f - stormAffinity) * 0.24f);
        return Math.clamp(base + stormAdjust, 0.20f, 1.50f);
    }

    /**
     * Effective emissive intensity driven by time of day, canopy/cave darkness ({@code skyVis}),
     * and storm strength. Returns {@code 0.0f} for non-emissive species.
     */
    public float getEffectiveEmissive(double timeOfDayTicks, float stormIntensity, float skyVis) {
        if (emissiveStrength <= 0.0f) {
            return 0.0f;
        }
        double wrapped = wrapDayTicks(timeOfDayTicks);
        double phase = (wrapped / WorldClock.TICKS_PER_DAY) * TWO_PI;
        float storm = Math.clamp(stormIntensity, 0.0f, 1.0f);
        float shade = 1.0f - Math.clamp(skyVis, 0.0f, 1.0f);

        // Smooth 0 (noon) -> 1 (dusk/night/dawn) factor.
        float sinPhase = (float) Math.sin(phase);
        float nightFactor = Math.clamp((-sinPhase + 0.15f) / 0.85f, 0.0f, 1.0f);
        float darkness = Math.max(nightFactor, shade * 0.78f);

        return switch (id) {
            case "lantern_moth" -> emissiveStrength * (0.28f + 0.82f * darkness + 0.14f * storm);
            case "storm_wolf" -> emissiveStrength * (0.12f + 0.62f * nightFactor + 0.55f * storm * stormAffinity);
            case "canopy_owl" -> emissiveStrength * (0.10f + 0.78f * darkness + 0.12f * storm);
            default -> emissiveStrength * (0.20f + 0.80f * darkness);
        };
    }

    public boolean isAirborne() {
        return locomotion == FaunaLocomotion.FLYER
                || locomotion == FaunaLocomotion.GLIDER
                || locomotion == FaunaLocomotion.FLUTTERER;
    }

    public boolean isAquatic() {
        return locomotion == FaunaLocomotion.SWIMMER;
    }

    public boolean isAmphibious() {
        return locomotion == FaunaLocomotion.AMPHIBIOUS_FLYER;
    }

    private static double wrapDayTicks(double ticks) {
        double wrapped = ticks % WorldClock.TICKS_PER_DAY;
        return wrapped < 0.0 ? wrapped + WorldClock.TICKS_PER_DAY : wrapped;
    }
}

package com.mcjournal.world.fauna;

/**
 * Circadian activity rhythm controlling smooth spawn weighting and behavior over the 24,000-tick day.
 * Matches {@link com.mcjournal.world.time.WorldClock}: 0 = Dawn, 6000 = Noon, 12000 = Dusk, 18000 = Midnight.
 */
public enum FaunaActivityCycle {
    /** Most active during sunlit daytime hours. */
    DIURNAL,
    /** Most active through dusk and night. */
    NOCTURNAL,
    /** Most active around dawn and dusk twilight windows. */
    CREPUSCULAR,
    /** Active across both day and night with only mild modulation. */
    CATHEMERAL
}

package com.mcjournal.world.fauna;

/**
 * Immutable field-journal discovery record for a single fauna species.
 */
public record FaunaSighting(
        String speciesId,
        int firstSeenDay,
        String biomeId,
        int sightingCount,
        double lastSeenX,
        double lastSeenZ
) {}

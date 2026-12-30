package com.mcjournal.world.fauna;

/**
 * Primary movement archetype driving pure-CPU steering, terrain queries, and pose animation.
 */
public enum FaunaLocomotion {
    /** Four-legged or sturdy ground walkers with 1-block ledge stepping and cliff avoidance. */
    TERRESTRIAL,
    /** Small agile ground creatures moving in rhythmic parabolic hop bursts. */
    HOPPER,
    /** Shoreline creatures that scuttle sideways perpendicular to their facing vector. */
    CRAB_SCUTTLER,
    /** High-altitude soaring birds that circle thermal columns and bank into turns. */
    FLYER,
    /** Swooping woodland or coastal gliders following gentle figure-8 arcs. */
    GLIDER,
    /** Light hovering insects that bob organically near meadows and low canopies. */
    FLUTTERER,
    /** Fully aquatic swimmers confined to loaded water columns (dolphins may breach). */
    SWIMMER,
    /** Waterfowl that drift on water surfaces, wade ashore, and occasionally take serene flights. */
    AMPHIBIOUS_FLYER
}

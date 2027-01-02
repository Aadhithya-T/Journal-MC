package com.mcjournal.world.fauna;

import java.util.*;

/**
 * Thread-safe registry of canonical biome fauna species.
 * The default registry defines 20 unique species — exactly 2 per canonical V3–V6 biome
 * (all 5 V1/V2 biome IDs are a subset, so every generation version has &ge; 2 species per biome).
 */
public final class FaunaRegistry {

    private final Map<String, FaunaSpecies> byId = new LinkedHashMap<>();
    private final Map<String, List<FaunaSpecies>> byBiome = new LinkedHashMap<>();
    private final Map<String, List<FaunaSpecies>> unmodifiableByBiome = new LinkedHashMap<>();
    private volatile List<FaunaSpecies> allSnapshot = List.of();
    private volatile Set<String> biomeIdsSnapshot = Set.of();

    public FaunaRegistry() {}

    public synchronized void register(FaunaSpecies species) {
        if (species == null) {
            throw new IllegalArgumentException("Cannot register null FaunaSpecies");
        }
        String key = normalize(species.id());
        if (byId.containsKey(key)) {
            throw new IllegalArgumentException("Duplicate fauna species ID: " + species.id());
        }
        byId.put(key, species);

        String biomeKey = normalize(species.homeBiomeId());
        List<FaunaSpecies> list = byBiome.computeIfAbsent(biomeKey, k -> new ArrayList<>());
        list.add(species);
        unmodifiableByBiome.put(biomeKey, Collections.unmodifiableList(new ArrayList<>(list)));
        allSnapshot = Collections.unmodifiableList(new ArrayList<>(byId.values()));
        biomeIdsSnapshot = Collections.unmodifiableSet(new LinkedHashSet<>(byBiome.keySet()));
    }

    public FaunaSpecies getSpecies(String id) {
        if (id == null) return null;
        synchronized (this) {
            return byId.get(normalize(id));
        }
    }

    public boolean hasSpecies(String id) {
        return getSpecies(id) != null;
    }

    public List<FaunaSpecies> getAllSpecies() {
        return allSnapshot;
    }

    public List<FaunaSpecies> getSpeciesForBiome(String biomeId) {
        if (biomeId == null) return List.of();
        synchronized (this) {
            List<FaunaSpecies> list = unmodifiableByBiome.get(normalize(biomeId));
            return list != null ? list : List.of();
        }
    }

    public Set<String> getBiomeIds() {
        return biomeIdsSnapshot;
    }

    public synchronized int size() {
        return byId.size();
    }

    private static String normalize(String s) {
        return s.toLowerCase(Locale.ROOT).trim();
    }

    /**
     * Builds the canonical 20-species registry covering all 10 V3–V6 biomes (and all 5 V1/V2 biomes).
     */
    public static FaunaRegistry createDefaultRegistry() {
        FaunaRegistry r = new FaunaRegistry();

        // 1–2. plains (Dawnfield)
        r.register(new FaunaSpecies(
                "meadow_hare", "Meadow Hare", "plains",
                FaunaLocomotion.HOPPER, FaunaActivityCycle.DIURNAL,
                1, 3, 1.35f,
                0.55f, 0.52f, 0.88f, 1.14f,
                3.2f, 6.8f, 11.0f, 6.5f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.15f, 0.30f,
                FaunaPalette.fromSrgb(0xC99E76, 0x9C724E, 0xF3EBDD, 0xEFE4D1, 0x5E4735, 0x261B15, 0x000000),
                "A nimble russet-and-cream hare that pauses nose-high among wildflowers before bounding away in zigzag arcs."
        ));
        r.register(new FaunaSpecies(
                "amber_stag", "Amber Stag", "plains",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.CREPUSCULAR,
                2, 4, 0.95f,
                0.95f, 1.65f, 0.90f, 1.18f,
                2.2f, 6.4f, 16.0f, 9.5f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.25f, 0.65f,
                FaunaPalette.fromSrgb(0xC48A4E, 0x7A4B2A, 0xE6D7B8, 0xEDE0C9, 0x3D2B1F, 0x1E1612, 0x000000),
                "A poised Dawnfield stag whose wide pale antlers catch the low honey light of morning and dusk."
        ));

        // 3–4. forest (Bloomgrove)
        r.register(new FaunaSpecies(
                "rust_fox", "Rust Fox", "forest",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.CREPUSCULAR,
                1, 2, 1.10f,
                0.65f, 0.68f, 0.90f, 1.12f,
                2.8f, 6.6f, 14.0f, 8.0f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.30f, 0.42f,
                FaunaPalette.fromSrgb(0xC85C28, 0x8F3A1A, 0xF5EFE6, 0xEFE2CE, 0x2A2220, 0x3B2314, 0x000000),
                "An ember-coated woodland fox recognized by its charcoal socks and a flash of snow-white tail tip between trunks."
        ));
        r.register(new FaunaSpecies(
                "canopy_owl", "Canopy Owl", "forest",
                FaunaLocomotion.GLIDER, FaunaActivityCycle.NOCTURNAL,
                1, 2, 0.90f,
                0.60f, 0.72f, 0.90f, 1.15f,
                3.6f, 5.8f, 13.0f, 6.0f,
                6.0f, 15.0f, 0.0f, 0.85f, 0.40f, 0.35f,
                FaunaPalette.fromSrgb(0x735840, 0x4A3829, 0xE6D8C0, 0xD9C8AD, 0x3B3027, 0xFFB83B, 0xFFB02E),
                "A silent umber owl that threads effortlessly beneath Bloomgrove boughs, its amber eyes glinting through twilight."
        ));

        // 5–6. mountains (Skyreach)
        r.register(new FaunaSpecies(
                "crag_ibex", "Crag Ibex", "mountains",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.DIURNAL,
                2, 3, 1.05f,
                0.82f, 1.15f, 0.90f, 1.14f,
                2.0f, 5.6f, 14.0f, 8.0f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.50f, 0.50f,
                FaunaPalette.fromSrgb(0x8E867B, 0x625B52, 0x3C3530, 0xCBC2B5, 0x2F2A26, 0x4A3C22, 0x000000),
                "A sure-footed alpine goat framed by sweeping dark horns, grazing calmly along wind-scoured stone ledges."
        ));
        r.register(new FaunaSpecies(
                "ridge_eagle", "Ridge Eagle", "mountains",
                FaunaLocomotion.FLYER, FaunaActivityCycle.DIURNAL,
                1, 2, 0.85f,
                1.10f, 0.65f, 0.92f, 1.22f,
                6.2f, 8.8f, 18.0f, 8.0f,
                12.0f, 28.0f, 0.0f, 0.0f, 0.45f, 0.60f,
                FaunaPalette.fromSrgb(0x5A3F2A, 0x38271B, 0xF0EADF, 0xB89B7A, 0xD9A438, 0xE8C458, 0x000000),
                "A broad-winged bronze eagle crowned with ivory plumage, riding mountain updrafts in patient wide circles."
        ));

        // 7–8. desert (Arid Dunes)
        r.register(new FaunaSpecies(
                "dune_fennec", "Dune Fennec", "desert",
                FaunaLocomotion.HOPPER, FaunaActivityCycle.NOCTURNAL,
                1, 3, 1.20f,
                0.52f, 0.50f, 0.88f, 1.12f,
                3.0f, 6.5f, 12.0f, 7.0f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.10f, 0.30f,
                FaunaPalette.fromSrgb(0xE2C79A, 0xC49F6E, 0xF6EAD4, 0xF7EFE0, 0x4E3929, 0x1F1814, 0x000000),
                "A desert fox with oversized listening ears and pale sand fur that springs lightly across cool evening dunes."
        ));
        r.register(new FaunaSpecies(
                "sand_strider", "Sand Strider", "desert",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.DIURNAL,
                2, 3, 0.90f,
                1.10f, 1.95f, 0.92f, 1.16f,
                1.8f, 4.4f, 12.0f, 6.0f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.25f, 0.78f,
                FaunaPalette.fromSrgb(0xC89B5E, 0x8F5632, 0xDFC496, 0xE6D3B3, 0x6E4E34, 0x241B14, 0x000000),
                "A tall ochre dromedary with a russet saddle-hump that crosses blistering ridge lines with unhurried dignity."
        ));

        // 9–10. ocean (Coastal Ocean)
        r.register(new FaunaSpecies(
                "tide_dolphin", "Tide Dolphin", "ocean",
                FaunaLocomotion.SWIMMER, FaunaActivityCycle.DIURNAL,
                2, 4, 1.15f,
                0.85f, 0.70f, 0.88f, 1.16f,
                4.8f, 8.2f, 13.0f, 5.5f,
                0.0f, 0.0f, 2.5f, 0.0f, 0.45f, 0.50f,
                FaunaPalette.fromSrgb(0x4E7C99, 0x355873, 0x7DA7BF, 0xC9D8E2, 0x2A4154, 0x18222C, 0x000000),
                "A sleek cerulean dolphin traveling in buoyant pods that occasionally vault cleanly through sunlit swells."
        ));
        r.register(new FaunaSpecies(
                "reef_ray", "Reef Ray", "ocean",
                FaunaLocomotion.SWIMMER, FaunaActivityCycle.CATHEMERAL,
                1, 2, 0.90f,
                1.45f, 0.35f, 0.85f, 1.25f,
                2.6f, 5.2f, 10.0f, 5.0f,
                0.0f, 0.0f, 2.5f, 0.0f, 0.35f, 0.68f,
                FaunaPalette.fromSrgb(0x2B5E78, 0x1D4054, 0x5FB0B8, 0xDDEAEF, 0x19313F, 0x121A20, 0x000000),
                "A broad sapphire-teal ray that banks like a kite beneath clear coastal water, pale underside flashing briefly."
        ));

        // 11–12. driftcoast (Driftcoast)
        r.register(new FaunaSpecies(
                "salt_gull", "Salt Gull", "driftcoast",
                FaunaLocomotion.GLIDER, FaunaActivityCycle.DIURNAL,
                2, 4, 1.25f,
                0.70f, 0.45f, 0.88f, 1.15f,
                4.8f, 7.6f, 12.0f, 6.0f,
                5.0f, 16.0f, 0.0f, 0.0f, 0.60f, 0.32f,
                FaunaPalette.fromSrgb(0xEDF0F2, 0x8A98A4, 0x272D33, 0xF7F8F9, 0xE6AD32, 0x26292D, 0x000000),
                "A crisp sea-white gull tipped in charcoal that wheels over breaking foam and leans smoothly into salt gusts."
        ));
        r.register(new FaunaSpecies(
                "pebble_crab", "Pebble Crab", "driftcoast",
                FaunaLocomotion.CRAB_SCUTTLER, FaunaActivityCycle.CATHEMERAL,
                2, 4, 1.20f,
                0.62f, 0.32f, 0.82f, 1.18f,
                1.6f, 3.8f, 8.5f, 5.0f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.50f, 0.34f,
                FaunaPalette.fromSrgb(0xC66341, 0x5C666E, 0xF0DFC8, 0xE3C3A3, 0x8F4028, 0x1A1B1D, 0x000000),
                "A slate-carapaced terracotta shore crab that sidesteps sharply across wet shingle whenever footsteps approach."
        ));

        // 13–14. static_moor (Static Moor)
        r.register(new FaunaSpecies(
                "heather_ox", "Heather Ox", "static_moor",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.CATHEMERAL,
                2, 3, 1.00f,
                1.25f, 1.50f, 0.90f, 1.16f,
                1.5f, 3.9f, 10.0f, 5.0f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.78f, 0.82f,
                FaunaPalette.fromSrgb(0x7D4F3B, 0x593933, 0xE8DFCC, 0x9B7058, 0x362823, 0x1F1816, 0x000000),
                "A shaggy heather-russet highland ox carrying wide ivory horns, unbothered by the moorland gale."
        ));
        r.register(new FaunaSpecies(
                "moor_raven", "Moor Raven", "static_moor",
                FaunaLocomotion.FLYER, FaunaActivityCycle.CATHEMERAL,
                1, 3, 1.05f,
                0.78f, 0.52f, 0.88f, 1.18f,
                5.4f, 8.0f, 14.0f, 6.5f,
                9.0f, 22.0f, 0.0f, 0.0f, 0.88f, 0.36f,
                FaunaPalette.fromSrgb(0x232533, 0x323750, 0x4E577A, 0x1B1C26, 0x171820, 0x2B2F42, 0x000000),
                "A glossy obsidian-indigo raven that rides Static Moor crosswinds in watchful, tilted arcs."
        ));

        // 15–16. stormwood (Stormwood)
        r.register(new FaunaSpecies(
                "moss_boar", "Moss Boar", "stormwood",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.CATHEMERAL,
                1, 3, 1.05f,
                0.88f, 0.88f, 0.88f, 1.18f,
                2.0f, 5.2f, 11.0f, 6.0f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.72f, 0.55f,
                FaunaPalette.fromSrgb(0x4D3B2E, 0x56693E, 0xE6DDCF, 0x6E5A47, 0x2D241E, 0x2A1A14, 0x000000),
                "A bark-umber boar draped in mossy olive bristles that roots silently among soaked fern hollows."
        ));
        r.register(new FaunaSpecies(
                "storm_wolf", "Storm Wolf", "stormwood",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.NOCTURNAL,
                2, 3, 0.92f,
                0.78f, 0.92f, 0.92f, 1.16f,
                2.9f, 6.8f, 16.0f, 8.5f,
                0.0f, 0.0f, 0.0f, 1.10f, 1.00f, 0.52f,
                FaunaPalette.fromSrgb(0x525761, 0x8B919C, 0xC6CBD4, 0xA9AEB8, 0x2C2F36, 0xF5D66B, 0xF7CC45),
                "A charcoal-and-silver pack wolf whose pale gold eyes kindle brighter as thunder rolls through Stormwood."
        ));

        // 17–18. lantern_valley (Lantern Valley)
        r.register(new FaunaSpecies(
                "lantern_moth", "Lantern Moth", "lantern_valley",
                FaunaLocomotion.FLUTTERER, FaunaActivityCycle.NOCTURNAL,
                2, 4, 1.35f,
                0.55f, 0.42f, 0.80f, 1.28f,
                1.9f, 3.6f, 8.0f, 4.0f,
                1.2f, 5.0f, 0.0f, 1.80f, 0.20f, 0.16f,
                FaunaPalette.fromSrgb(0x3B8F8E, 0xECE5D3, 0xF7B73B, 0xE6DFC9, 0x2A4F50, 0xFFE391, 0xFFAE2B),
                "A silk-winged teal-and-ivory moth bearing radiant amber spots that drift like living lanterns over dusk meadows."
        ));
        r.register(new FaunaSpecies(
                "sunbill_crane", "Sunbill Crane", "lantern_valley",
                FaunaLocomotion.AMPHIBIOUS_FLYER, FaunaActivityCycle.DIURNAL,
                1, 3, 1.00f,
                0.76f, 1.60f, 0.90f, 1.15f,
                1.9f, 5.6f, 13.0f, 7.5f,
                5.0f, 14.0f, 0.0f, 0.0f, 0.22f, 0.46f,
                FaunaPalette.fromSrgb(0xF0ECE4, 0xDAD5CA, 0xD13E2C, 0xF7F4EE, 0xE5B135, 0x26211E, 0x000000),
                "A pearl-ivory crane crowned in vermilion with a golden bill, wading serene shallows before lifting into slow circles."
        ));

        // 19–20. mirror_tarn (Mirror Tarn)
        r.register(new FaunaSpecies(
                "frost_leopard", "Frost Leopard", "mirror_tarn",
                FaunaLocomotion.TERRESTRIAL, FaunaActivityCycle.CREPUSCULAR,
                1, 2, 0.85f,
                0.85f, 0.92f, 0.92f, 1.16f,
                2.8f, 7.0f, 16.0f, 8.5f,
                0.0f, 0.0f, 0.0f, 0.0f, 0.55f, 0.56f,
                FaunaPalette.fromSrgb(0xDCE1E6, 0x626E7B, 0xAEB9C6, 0xF0F4F7, 0x454E59, 0x7BC6E8, 0x000000),
                "A pale silver leopard dappled in slate rosettes whose icy eyes watch quietly from frost-rimmed tarn ridges."
        ));
        r.register(new FaunaSpecies(
                "tarn_swan", "Tarn Swan", "mirror_tarn",
                FaunaLocomotion.AMPHIBIOUS_FLYER, FaunaActivityCycle.DIURNAL,
                1, 2, 1.10f,
                0.86f, 0.95f, 0.92f, 1.15f,
                1.7f, 5.2f, 12.0f, 6.5f,
                4.5f, 13.0f, 0.0f, 0.0f, 0.35f, 0.50f,
                FaunaPalette.fromSrgb(0xF2F4F7, 0xDCE3EB, 0xD89B35, 0xFAFBFC, 0x394048, 0x20252C, 0x000000),
                "A luminous alpine swan gliding across glassy Mirror Tarn basins, trailing silent chevrons beneath snow peaks."
        ));

        return r;
    }
}

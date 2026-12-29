package com.mcjournal.client;

import com.mcjournal.TerrainGenerator;
import com.mcjournal.world.biome.Biome;
import com.mcjournal.world.biome.BiomeRegistry;
import com.mcjournal.world.biome.BiomeSampler;
import com.mcjournal.world.biome.ClimateParameters;
import org.joml.Vector3f;

import java.util.Collection;
import java.util.Map;

/**
 * Rendering-side visual atmosphere and environmental tint palette for biomes (Phase 2.5 M7).
 * Kept decoupled from {@link Biome} so world generation remains rendering-independent.
 *
 * All RGB values are gentle multiplicative linear adjustments around neutral (1, 1, 1)
 * calibrated to harmonize with the existing M3 palette and extended Reinhard tone mapping.
 */
public final class BiomeVisualPalette {

    /** Soft climate-space blending epsilon for smooth visual transitions across biome borders. */
    public static final double VISUAL_BLEND_EPSILON = 0.045;

    public record TintSet(
        float grassR, float grassG, float grassB,
        float foliageR, float foliageG, float foliageB,
        float waterR, float waterG, float waterB,
        float fogR, float fogG, float fogB,
        float skyR, float skyG, float skyB,
        float warmR, float warmG, float warmB
    ) {
        public static final TintSet NEUTRAL = new TintSet(
            1.0f, 1.0f, 1.0f,
            1.0f, 1.0f, 1.0f,
            1.0f, 1.0f, 1.0f,
            1.0f, 1.0f, 1.0f,
            1.0f, 1.0f, 1.0f,
            1.0f, 1.0f, 1.0f
        );
    }

    /** Reusable mutable target for zero-allocation blending in render loops and map updates. */
    public static final class BlendedTints {
        public float grassR = 1.0f, grassG = 1.0f, grassB = 1.0f;
        public float foliageR = 1.0f, foliageG = 1.0f, foliageB = 1.0f;
        public float waterR = 1.0f, waterG = 1.0f, waterB = 1.0f;
        public float fogR = 1.0f, fogG = 1.0f, fogB = 1.0f;
        public float skyR = 1.0f, skyG = 1.0f, skyB = 1.0f;
        public float warmR = 1.0f, warmG = 1.0f, warmB = 1.0f;

        public void setNeutral() {
            grassR = grassG = grassB = 1.0f;
            foliageR = foliageG = foliageB = 1.0f;
            waterR = waterG = waterB = 1.0f;
            fogR = fogG = fogB = 1.0f;
            skyR = skyG = skyB = 1.0f;
            warmR = warmG = warmB = 1.0f;
        }

        public void applyToSky(Vector3f color, float strength) {
            color.x *= 1.0f + (skyR - 1.0f) * strength;
            color.y *= 1.0f + (skyG - 1.0f) * strength;
            color.z *= 1.0f + (skyB - 1.0f) * strength;
        }

        public void applyToFog(Vector3f color, float strength) {
            color.x *= 1.0f + (fogR - 1.0f) * strength;
            color.y *= 1.0f + (fogG - 1.0f) * strength;
            color.z *= 1.0f + (fogB - 1.0f) * strength;
        }

        public void applyToWarm(Vector3f color, float strength) {
            color.x *= 1.0f + (warmR - 1.0f) * strength;
            color.y *= 1.0f + (warmG - 1.0f) * strength;
            color.z *= 1.0f + (warmB - 1.0f) * strength;
        }
    }

    private static final Map<String, TintSet> PALETTES = Map.ofEntries(
        // Warm sunlit meadow green, crisp airy horizon, clear turquoise-azure rivers (Dawnfield / plains)
        Map.entry("plains", new TintSet(
            1.05f, 1.02f, 0.91f,
            1.03f, 1.02f, 0.93f,
            0.95f, 1.04f, 1.05f,
            1.01f, 1.01f, 0.98f,
            1.00f, 1.01f, 1.02f,
            1.02f, 1.00f, 0.98f
        )),
        // Deeper cool woodland moss & shaded emerald canopies, serene jade-blue streams (Bloomgrove / forest)
        Map.entry("forest", new TintSet(
            0.84f, 1.04f, 0.89f,
            0.83f, 1.03f, 0.91f,
            0.79f, 0.98f, 0.96f,
            0.91f, 0.98f, 0.96f,
            0.94f, 0.98f, 1.00f,
            0.96f, 0.97f, 0.98f
        )),
        // Crisp alpine sage grass, cool frosted spruce, brisk slate-blue highland water & haze (Skyreach / mountains)
        Map.entry("mountains", new TintSet(
            0.88f, 0.96f, 0.98f,
            0.81f, 0.95f, 1.04f,
            0.85f, 0.96f, 1.13f,
            0.93f, 0.97f, 1.08f,
            0.90f, 0.96f, 1.08f,
            0.95f, 0.97f, 1.04f
        )),
        // Sun-baked arid golden-olive dry grass/sage, sunlit oasis water, warm dusty-gold haze
        Map.entry("desert", new TintSet(
            1.21f, 1.04f, 0.72f,
            1.16f, 1.02f, 0.74f,
            0.92f, 1.13f, 0.94f,
            1.12f, 1.02f, 0.86f,
            1.06f, 1.00f, 0.90f,
            1.10f, 1.02f, 0.90f
        )),
        // Fresh coastal seagrass & deeper marine sapphire-cobalt water with sea-mist horizon
        Map.entry("ocean", new TintSet(
            0.90f, 1.04f, 1.00f,
            0.92f, 1.03f, 1.00f,
            0.81f, 0.94f, 1.15f,
            0.94f, 1.00f, 1.08f,
            0.96f, 1.00f, 1.06f,
            0.98f, 1.00f, 1.04f
        )),
        // E3: Driftcoast — cool salty sea-oats tint, pale teal coastal water, misty marine horizon
        Map.entry("driftcoast", new TintSet(
            0.96f, 1.00f, 0.94f,
            0.94f, 1.01f, 0.95f,
            0.86f, 1.02f, 1.10f,
            0.96f, 1.00f, 1.04f,
            0.96f, 1.00f, 1.04f,
            0.99f, 1.00f, 1.02f
        )),
        // E3: Static Moor — muted heather-olive upland grass, moody slate-peat water, cool damp haze
        Map.entry("static_moor", new TintSet(
            0.91f, 0.96f, 0.88f,
            0.86f, 0.94f, 0.92f,
            0.82f, 0.93f, 1.04f,
            0.92f, 0.95f, 1.03f,
            0.91f, 0.95f, 1.03f,
            0.94f, 0.96f, 1.01f
        )),
        // E3: Stormwood — deep cool rain-soaked spruce & emerald foliage, slate-jade streams, brooding mist
        Map.entry("stormwood", new TintSet(
            0.78f, 0.98f, 0.90f,
            0.76f, 0.96f, 0.93f,
            0.76f, 0.93f, 1.03f,
            0.88f, 0.94f, 1.01f,
            0.88f, 0.93f, 1.02f,
            0.91f, 0.94f, 1.00f
        )),
        // E3: Lantern Valley — lush warm golden-emerald meadows, clear turquoise rivers, soft sunlit haze
        Map.entry("lantern_valley", new TintSet(
            1.02f, 1.08f, 0.88f,
            1.00f, 1.07f, 0.90f,
            0.88f, 1.06f, 1.04f,
            1.03f, 1.02f, 0.94f,
            1.02f, 1.01f, 0.97f,
            1.05f, 1.02f, 0.95f
        )),
        // E3: Mirror Tarn — crisp alpine silver-sage, icy cerulean tarn water, bright frosty high-altitude sky
        Map.entry("mirror_tarn", new TintSet(
            0.86f, 0.97f, 1.02f,
            0.82f, 0.96f, 1.06f,
            0.82f, 1.00f, 1.18f,
            0.93f, 0.98f, 1.10f,
            0.92f, 0.98f, 1.11f,
            0.95f, 0.98f, 1.06f
        ))
    );

    private BiomeVisualPalette() {}

    /**
     * Returns the visual tint set for a biome ID, falling back to {@link TintSet#NEUTRAL}
     * for null or unknown custom biome IDs.
     */
    public static TintSet getForBiomeId(String biomeId) {
        if (biomeId == null || biomeId.isBlank()) {
            return TintSet.NEUTRAL;
        }
        return PALETTES.getOrDefault(biomeId.toLowerCase().trim(), TintSet.NEUTRAL);
    }

    /**
     * Returns the visual tint set for a {@link Biome}, falling back to {@link TintSet#NEUTRAL}.
     */
    public static TintSet getForBiome(Biome biome) {
        return (biome != null) ? getForBiomeId(biome.getId()) : TintSet.NEUTRAL;
    }

    /**
     * Samples smoothly blended biome visual tints at world coordinates (wx, wz)
     * using inverse-distance squared weighting in climate space with softer falloff
     * than terrain height blending to prevent abrupt color boundaries.
     */
    public static void sampleBlended(BiomeSampler sampler, int wx, int wz, BlendedTints out) {
        if (out == null) return;
        if (sampler == null || sampler.getClimateSampler() == null) {
            out.setNeutral();
            return;
        }
        ClimateParameters climate = sampler.getClimateSampler().sample(wx, wz);
        BiomeRegistry registry = sampler.getRegistry();
        if (registry == null) {
            out.setNeutral();
            return;
        }
        Collection<Biome> biomes = registry.getAll();
        if (biomes.isEmpty()) {
            out.setNeutral();
            return;
        }

        double totalW = 0.0;
        double gR = 0, gG = 0, gB = 0;
        double fR = 0, fG = 0, fB = 0;
        double wR = 0, wG = 0, wB = 0;
        double fgR = 0, fgG = 0, fgB = 0;
        double sR = 0, sG = 0, sB = 0;
        double hmR = 0, hmG = 0, hmB = 0;

        for (Biome biome : biomes) {
            double distSq = climate.distanceSquared(
                biome.getTargetTemperature(),
                biome.getTargetMoisture(),
                biome.getTargetContinentalness()
            );
            double denom = distSq + VISUAL_BLEND_EPSILON;
            double weight = 1.0 / (denom * denom);
            TintSet t = getForBiome(biome);

            totalW += weight;
            gR += t.grassR() * weight;   gG += t.grassG() * weight;   gB += t.grassB() * weight;
            fR += t.foliageR() * weight; fG += t.foliageG() * weight; fB += t.foliageB() * weight;
            wR += t.waterR() * weight;   wG += t.waterG() * weight;   wB += t.waterB() * weight;
            fgR += t.fogR() * weight;    fgG += t.fogG() * weight;    fgB += t.fogB() * weight;
            sR += t.skyR() * weight;     sG += t.skyG() * weight;     sB += t.skyB() * weight;
            hmR += t.warmR() * weight;   hmG += t.warmG() * weight;   hmB += t.warmB() * weight;
        }

        if (totalW <= 0.0) {
            out.setNeutral();
            return;
        }
        double inv = 1.0 / totalW;
        out.grassR = (float) (gR * inv);   out.grassG = (float) (gG * inv);   out.grassB = (float) (gB * inv);
        out.foliageR = (float) (fR * inv); out.foliageG = (float) (fG * inv); out.foliageB = (float) (fB * inv);
        out.waterR = (float) (wR * inv);   out.waterG = (float) (wG * inv);   out.waterB = (float) (wB * inv);
        out.fogR = (float) (fgR * inv);    out.fogG = (float) (fgG * inv);    out.fogB = (float) (fgB * inv);
        out.skyR = (float) (sR * inv);     out.skyG = (float) (sG * inv);     out.skyB = (float) (sB * inv);
        out.warmR = (float) (hmR * inv);   out.warmG = (float) (hmG * inv);   out.warmB = (float) (hmB * inv);
    }

    /**
     * Authoritative tint sampler supporting V6 softmax weights aligned with
     * {@link TerrainGenerator#resolveBiomeAt(int, int)}. For V1–V5 generators,
     * delegates unchanged to {@link #sampleBlended(BiomeSampler, int, int, BlendedTints)}.
     */
    public static void sampleBlended(TerrainGenerator generator, int wx, int wz, BlendedTints out) {
        if (out == null) return;
        if (generator == null) {
            out.setNeutral();
            return;
        }
        if (!generator.isGeographyV6()) {
            sampleBlended(generator.getBiomeSampler(), wx, wz, out);
            return;
        }
        BiomeSampler sampler = generator.getBiomeSampler();
        float[] weights = new float[10];
        generator.sampleBiomeVisualWeights(wx, wz, weights);

        double totalW = 0.0;
        double gR = 0, gG = 0, gB = 0;
        double fR = 0, fG = 0, fB = 0;
        double wR = 0, wG = 0, wB = 0;
        double fgR = 0, fgG = 0, fgB = 0;
        double sR = 0, sG = 0, sB = 0;
        double hmR = 0, hmG = 0, hmB = 0;

        for (int i = 0; i < weights.length; i++) {
            double weight = weights[i];
            if (weight <= 0.0) continue;
            TintSet t = getForBiome(sampler.getV6BiomeAt(i));
            totalW += weight;
            gR += t.grassR() * weight;   gG += t.grassG() * weight;   gB += t.grassB() * weight;
            fR += t.foliageR() * weight; fG += t.foliageG() * weight; fB += t.foliageB() * weight;
            wR += t.waterR() * weight;   wG += t.waterG() * weight;   wB += t.waterB() * weight;
            fgR += t.fogR() * weight;    fgG += t.fogG() * weight;    fgB += t.fogB() * weight;
            sR += t.skyR() * weight;     sG += t.skyG() * weight;     sB += t.skyB() * weight;
            hmR += t.warmR() * weight;   hmG += t.warmG() * weight;   hmB += t.warmB() * weight;
        }
        if (totalW <= 0.0) {
            out.setNeutral();
            return;
        }
        double inv = 1.0 / totalW;
        out.grassR = (float) (gR * inv);   out.grassG = (float) (gG * inv);   out.grassB = (float) (gB * inv);
        out.foliageR = (float) (fR * inv); out.foliageG = (float) (fG * inv); out.foliageB = (float) (fB * inv);
        out.waterR = (float) (wR * inv);   out.waterG = (float) (wG * inv);   out.waterB = (float) (wB * inv);
        out.fogR = (float) (fgR * inv);    out.fogG = (float) (fgG * inv);    out.fogB = (float) (fgB * inv);
        out.skyR = (float) (sR * inv);     out.skyG = (float) (sG * inv);     out.skyB = (float) (sB * inv);
        out.warmR = (float) (hmR * inv);   out.warmG = (float) (hmG * inv);   out.warmB = (float) (hmB * inv);
    }

    /**
     * Convenience helper returning a fresh {@link BlendedTints} instance.
     */
    public static BlendedTints sampleBlended(BiomeSampler sampler, int wx, int wz) {
        BlendedTints out = new BlendedTints();
        sampleBlended(sampler, wx, wz, out);
        return out;
    }

    /**
     * Encodes a linear biome tint channel in [0.5..1.5] into an unsigned byte [0..255]
     * for GL_RGBA8 hardware bilinear lookup maps (precision ~0.0039).
     */
    public static byte encodeTintByte(float linearTint) {
        int q = Math.round(Math.clamp(linearTint - 0.5f, 0.0f, 1.0f) * 255.0f);
        return (byte) q;
    }

    public static float decodeTintByte(byte encoded) {
        return ((encoded & 0xFF) / 255.0f) + 0.5f;
    }
}

package com.mcjournal.world.fauna;

/**
 * Immutable <b>linear RGB</b> color role palette for a fauna species.
 *
 * <ul>
 *   <li>{@code p} — primary coat/body</li>
 *   <li>{@code s} — secondary pattern/back/wings</li>
 *   <li>{@code a} — accent (crest, horn, crown, wingtips, tail tip)</li>
 *   <li>{@code b} — belly / underside (lighter)</li>
 *   <li>{@code d} — detail (hooves, socks, beak, claws, snout)</li>
 *   <li>{@code e} — eye color</li>
 *   <li>{@code m} — emissive tint (applied when {@link FaunaSpecies#emissiveStrength()} &gt; 0)</li>
 * </ul>
 */
public record FaunaPalette(
        float pr, float pg, float pb,
        float sr, float sg, float sb,
        float ar, float ag, float ab,
        float br, float bg, float bb,
        float dr, float dg, float db,
        float er, float eg, float eb,
        float mr, float mg, float mb
) {
    public FaunaPalette {
        requireChannel("pr", pr); requireChannel("pg", pg); requireChannel("pb", pb);
        requireChannel("sr", sr); requireChannel("sg", sg); requireChannel("sb", sb);
        requireChannel("ar", ar); requireChannel("ag", ag); requireChannel("ab", ab);
        requireChannel("br", br); requireChannel("bg", bg); requireChannel("bb", bb);
        requireChannel("dr", dr); requireChannel("dg", dg); requireChannel("db", db);
        requireChannel("er", er); requireChannel("eg", eg); requireChannel("eb", eb);
        requireChannel("mr", mr); requireChannel("mg", mg); requireChannel("mb", mb);
    }

    private static void requireChannel(String name, float value) {
        if (!Float.isFinite(value) || value < 0.0f || value > 1.0f) {
            throw new IllegalArgumentException("FaunaPalette channel '" + name + "' must be finite in [0, 1], got " + value);
        }
    }

    /**
     * Converts seven sRGB {@code 0xRRGGBB} hex colors into a linear RGB {@link FaunaPalette}
     * using {@code pow(c / 255.0, 2.2)}.
     */
    public static FaunaPalette fromSrgb(
            int primaryHex,
            int secondaryHex,
            int accentHex,
            int bellyHex,
            int detailHex,
            int eyeHex,
            int emissiveHex
    ) {
        return new FaunaPalette(
                srgbToLinear(primaryHex, 16), srgbToLinear(primaryHex, 8), srgbToLinear(primaryHex, 0),
                srgbToLinear(secondaryHex, 16), srgbToLinear(secondaryHex, 8), srgbToLinear(secondaryHex, 0),
                srgbToLinear(accentHex, 16), srgbToLinear(accentHex, 8), srgbToLinear(accentHex, 0),
                srgbToLinear(bellyHex, 16), srgbToLinear(bellyHex, 8), srgbToLinear(bellyHex, 0),
                srgbToLinear(detailHex, 16), srgbToLinear(detailHex, 8), srgbToLinear(detailHex, 0),
                srgbToLinear(eyeHex, 16), srgbToLinear(eyeHex, 8), srgbToLinear(eyeHex, 0),
                srgbToLinear(emissiveHex, 16), srgbToLinear(emissiveHex, 8), srgbToLinear(emissiveHex, 0)
        );
    }

    /**
     * Converts a single sRGB channel packed inside a {@code 0xRRGGBB} integer to linear RGB [0..1].
     */
    public static float srgbToLinear(int rgbHex, int bitShift) {
        int c = (rgbHex >>> bitShift) & 0xFF;
        return srgbToLinear(c / 255.0f);
    }

    /**
     * Converts a normalized sRGB component [0..1] to linear RGB using gamma 2.2.
     */
    public static float srgbToLinear(float srgb) {
        float clamped = Math.clamp(srgb, 0.0f, 1.0f);
        return (float) Math.pow(clamped, 2.2);
    }

    /** Convenience helper returning a linear RGB triplet for the given sRGB {@code 0xRRGGBB} hex. */
    public static float[] rgb(int hex) {
        return new float[] {
                srgbToLinear(hex, 16),
                srgbToLinear(hex, 8),
                srgbToLinear(hex, 0)
        };
    }

    public float[] primary() { return new float[] {pr, pg, pb}; }
    public float[] secondary() { return new float[] {sr, sg, sb}; }
    public float[] accent() { return new float[] {ar, ag, ab}; }
    public float[] belly() { return new float[] {br, bg, bb}; }
    public float[] detail() { return new float[] {dr, dg, db}; }
    public float[] eye() { return new float[] {er, eg, eb}; }
    public float[] emissive() { return new float[] {mr, mg, mb}; }
}

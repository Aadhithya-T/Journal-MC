package com.mcjournal.client.fauna;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Registry of all 20 articulated 3D fauna models for Journal-MC.
 *
 * <p>Every grounded species has its feet/hooves/paws flush at {@code y = 0.0} in local rest pose.
 * Pure Java with zero LWJGL/OpenGL dependencies.
 */
public final class FaunaModelLibrary {
    private static final float DEG = (float) (Math.PI / 180.0);

    private static final Map<String, FaunaModelDef> MODELS = buildRegistry();

    private FaunaModelLibrary() {}

    public static FaunaModelDef getModel(String speciesId) {
        Objects.requireNonNull(speciesId, "speciesId");
        FaunaModelDef model = MODELS.get(speciesId);
        if (model == null) {
            throw new IllegalArgumentException("Unknown fauna speciesId: " + speciesId);
        }
        return model;
    }

    /**
     * Non-throwing model lookup for runtime rendering fallback.
     * Returns {@code null} when {@code speciesId} is null or has no registered model.
     */
    public static FaunaModelDef findModel(String speciesId) {
        if (speciesId == null) {
            return null;
        }
        return MODELS.get(speciesId);
    }

    public static Map<String, FaunaModelDef> getAllModels() {
        return MODELS;
    }

    private static Map<String, FaunaModelDef> buildRegistry() {
        Map<String, FaunaModelDef> map = new LinkedHashMap<>(24);
        register(map, buildMeadowHare());
        register(map, buildAmberStag());
        register(map, buildRustFox());
        register(map, buildCanopyOwl());
        register(map, buildCragIbex());
        register(map, buildRidgeEagle());
        register(map, buildDuneFennec());
        register(map, buildSandStrider());
        register(map, buildTideDolphin());
        register(map, buildReefRay());
        register(map, buildSaltGull());
        register(map, buildPebbleCrab());
        register(map, buildHeatherOx());
        register(map, buildMoorRaven());
        register(map, buildMossBoar());
        register(map, buildStormWolf());
        register(map, buildLanternMoth());
        register(map, buildSunbillCrane());
        register(map, buildFrostLeopard());
        register(map, buildTarnSwan());
        return Collections.unmodifiableMap(map);
    }

    private static void register(Map<String, FaunaModelDef> map, FaunaModelDef model) {
        map.put(model.speciesId(), model);
    }

    // -------------------------------------------------------------------------
    // 1. meadow_hare — plump compact hopper, oversized thighs, tall twitchy ears
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildMeadowHare() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("meadow_hare")
            .boundingRadius(0.55f)
            .shadowRadius(0.28f);

        int body = b.addRoot("body", 0, 0.26f, 0,
            0, 0.04f, -0.02f, 0.28f, 0.24f, 0.44f,
            -8 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.07f, 0.0f,
            0, 0, 0, 0.22f, 0.08f, 0.36f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.04f, 0f, FaunaAnimChannel.NONE);

        // Cotton puff tail
        b.addChild(body, "tail", 0, 0.04f, -0.24f,
            0, 0.02f, -0.04f, 0.12f, 0.12f, 0.12f,
            12 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.08f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Alert head + cute nose + eyes
        int head = b.addChild(body, "head", 0, 0.15f, 0.20f,
            0, 0.04f, 0.06f, 0.21f, 0.19f, 0.24f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.04f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "nose", 0, 0.01f, 0.19f,
            0, 0, 0, 0.06f, 0.045f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 1.0f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.092f, 0.05f, 0.10f,
            0, 0, 0, 0.03f, 0.04f, 0.04f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Two tall expressive upright ears
        int[] ears = b.addSymmetricPair(head, "ear",
            0.065f, 0.13f, 0.01f,
            0, 0.17f, 0, 0.065f, 0.34f, 0.09f,
            -10 * DEG, 0, 8 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.SECONDARY, 0.96f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        b.addSymmetricChildren(ears, "ear_inner",
            0, 0.15f, 0.036f,
            0, 0, 0, 0.035f, 0.24f, 0.025f,
            0, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.05f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Slender front paws touching y = 0.0
        b.addSymmetricPair(body, "leg_f",
            0.085f, -0.04f, 0.13f,
            0, -0.10f, 0.02f, 0.07f, 0.20f, 0.08f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.92f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);

        // Arched muscular back thighs + long hind feet flush at y = 0.0
        int[] backLeg = b.addSymmetricPair(body, "thigh_b",
            0.135f, -0.02f, -0.12f,
            0, -0.09f, -0.02f, 0.11f, 0.21f, 0.20f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.90f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        b.addSymmetricChildren(backLeg, "foot_b",
            0, -0.18f, 0.02f,
            0, -0.02f, 0.04f, 0.085f, 0.04f, 0.20f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 0.95f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 2. amber_stag — tall graceful deer with multi-tined branching antlers
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildAmberStag() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("amber_stag")
            .boundingRadius(1.45f)
            .shadowRadius(0.62f);

        int body = b.addRoot("body", 0, 0.92f, 0,
            0, 0.18f, 0, 0.56f, 0.52f, 1.18f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.07f, 0.0f,
            0, 0, 0, 0.46f, 0.10f, 1.04f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.04f, 0f, FaunaAnimChannel.NONE);

        b.addChild(body, "chest_ruff", 0, 0.16f, 0.56f,
            0, 0, 0, 0.48f, 0.42f, 0.16f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.0f, 0f, FaunaAnimChannel.NONE);

        // Short white-tipped tail
        b.addChild(body, "tail", 0, 0.34f, -0.58f,
            0, -0.08f, -0.08f, 0.14f, 0.12f, 0.24f,
            -25 * DEG, 0, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Tall angled graceful neck
        int neck = b.addChild(body, "neck", 0, 0.34f, 0.48f,
            0, 0.32f, 0.04f, 0.28f, 0.68f, 0.30f,
            20 * DEG, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.PRIMARY, 1.03f, 0f, FaunaAnimChannel.NECK);

        // Refined head + tapered snout + eyes + ears
        int head = b.addChild(neck, "head", 0, 0.62f, 0.04f,
            0, 0.08f, 0.14f, 0.26f, 0.24f, 0.36f,
            -18 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.05f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "snout", 0, 0.04f, 0.33f,
            0, 0, 0.07f, 0.16f, 0.15f, 0.20f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.SECONDARY, 0.94f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "nose", 0, 0.04f, 0.48f,
            0, 0, 0, 0.10f, 0.07f, 0.06f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.85f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.125f, 0.10f, 0.18f,
            0, 0, 0, 0.04f, 0.05f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear",
            0.13f, 0.18f, -0.02f,
            0.09f, 0.06f, 0, 0.07f, 0.22f, 0.12f,
            -16 * DEG, -14 * DEG, -42 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.SECONDARY, 0.98f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // Grand multi-tined branching antlers
        int[] antlerBase = b.addSymmetricPair(head, "antler_beam",
            0.09f, 0.19f, 0.03f,
            0.09f, 0.17f, -0.04f, 0.06f, 0.36f, 0.06f,
            -22 * DEG, 0, -28 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.0f, 0f,
            FaunaAnimChannel.ANTLER, FaunaAnimChannel.ANTLER);

        int[] antlerMid = b.addSymmetricChildren(antlerBase, "antler_crown",
            0.09f, 0.33f, -0.04f,
            0.04f, 0.17f, 0.0f, 0.05f, 0.36f, 0.05f,
            14 * DEG, 0, -16 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.06f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Forward brow tine & upper branch tine (anchored in parent's unrotated local frame)
        b.addSymmetricChildren(antlerBase, "antler_tine_fwd",
            0.09f, 0.17f, -0.04f,
            0.0f, 0.11f, 0.04f, 0.04f, 0.24f, 0.04f,
            56 * DEG, 0, -8 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.08f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricChildren(antlerMid, "antler_tine_top",
            0.04f, 0.19f, 0.0f,
            0.02f, 0.11f, -0.02f, 0.035f, 0.22f, 0.035f,
            -38 * DEG, 0, -24 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.10f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Slender legs + dark hooves flush at y = 0.0 (total leg length = 0.92)
        int[] frontLegs = b.addSymmetricPair(body, "leg_f",
            0.19f, 0.0f, 0.42f,
            0, -0.40f, 0, 0.11f, 0.80f, 0.12f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.93f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);
        b.addSymmetricChildren(frontLegs, "hoof_f",
            0, -0.80f, 0,
            0, -0.06f, 0.01f, 0.115f, 0.12f, 0.135f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.82f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        int[] backLegs = b.addSymmetricPair(body, "leg_b",
            0.20f, 0.0f, -0.42f,
            0, -0.40f, 0, 0.13f, 0.80f, 0.16f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.91f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);
        b.addSymmetricChildren(backLegs, "hoof_b",
            0, -0.80f, 0,
            0, -0.06f, 0.01f, 0.12f, 0.12f, 0.14f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.82f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 3. rust_fox — sleek low-slung body, dark socks, plush white-tipped tail
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildRustFox() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("rust_fox")
            .boundingRadius(0.92f)
            .shadowRadius(0.42f);

        int body = b.addRoot("body", 0, 0.36f, 0,
            0, 0.11f, 0, 0.34f, 0.28f, 0.72f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "chest_ruff", 0, 0.10f, 0.34f,
            0, 0, 0, 0.30f, 0.24f, 0.14f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.NONE);

        b.addChild(body, "belly", 0, -0.03f, 0,
            0, 0, 0, 0.28f, 0.07f, 0.60f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.02f, 0f, FaunaAnimChannel.NONE);

        // Pointed narrow head + cream cheeks + dark snout + alert dark-backed ears
        int head = b.addChild(body, "head", 0, 0.21f, 0.36f,
            0, 0.04f, 0.12f, 0.28f, 0.24f, 0.28f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.04f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "snout", 0, -0.02f, 0.28f,
            0, 0, 0.07f, 0.13f, 0.11f, 0.20f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 1.0f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "nose", 0, -0.01f, 0.42f,
            0, 0, 0, 0.06f, 0.05f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.80f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.125f, 0.07f, 0.16f,
            0, 0, 0, 0.035f, 0.04f, 0.045f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear",
            0.095f, 0.15f, 0.05f,
            0, 0.10f, 0, 0.095f, 0.20f, 0.08f,
            -8 * DEG, 0, -10 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.DETAIL, 0.90f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // Plush sweeping bushy tail with crisp white tip
        int tailBase = b.addChild(body, "tail_base", 0, 0.15f, -0.35f,
            0, 0, -0.20f, 0.21f, 0.20f, 0.42f,
            -12 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.98f, 0f, FaunaAnimChannel.TAIL_BASE);

        b.addChild(tailBase, "tail_tip", 0, 0, -0.39f,
            0, 0, 0.13f, 0.18f, 0.17f, 0.28f,
            0, 180 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 1.08f, 0f, FaunaAnimChannel.TAIL_TIP);

        // 4 slender dark-socked legs touching y = 0.0 (height = 0.36)
        b.addSymmetricPair(body, "leg_f",
            0.11f, 0.0f, 0.25f,
            0, -0.18f, 0, 0.09f, 0.36f, 0.095f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.88f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);

        b.addSymmetricPair(body, "leg_b",
            0.115f, 0.0f, -0.25f,
            0, -0.18f, 0, 0.10f, 0.36f, 0.115f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.86f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 4. canopy_owl — plump upright raptor, facial disc, glowing amber eyes
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildCanopyOwl() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("canopy_owl")
            .boundingRadius(0.95f)
            .shadowRadius(0.36f);

        int body = b.addRoot("body", 0, 0.357f, 0,
            0, 0.04f, 0, 0.38f, 0.48f, 0.34f,
            10 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, 0.0f, 0.14f,
            0, 0, 0, 0.30f, 0.38f, 0.10f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.05f, 0f, FaunaAnimChannel.NONE);

        // Broad facial disc head + ear tufts + glowing amber eyes + hooked beak
        int head = b.addChild(body, "head", 0, 0.28f, 0.04f,
            0, 0.11f, 0.02f, 0.40f, 0.28f, 0.30f,
            -8 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 1.02f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "face_disc", 0, 0.10f, 0.15f,
            0, 0, 0, 0.34f, 0.20f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.095f, 0.12f, 0.18f,
            0, 0, 0, 0.075f, 0.075f, 0.04f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EMISSIVE, 1.0f, 1.0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addChild(head, "beak", 0, 0.07f, 0.19f,
            0, -0.02f, 0.04f, 0.07f, 0.08f, 0.09f,
            24 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.ACCENT, 1.0f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear_tuft",
            0.16f, 0.24f, 0.02f,
            0.03f, 0.06f, -0.02f, 0.07f, 0.14f, 0.09f,
            -18 * DEG, 0, -24 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.DETAIL, 0.90f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // Two sweeping layered broad wings (inner + outer tip segments)
        int[] wingIn = b.addSymmetricPair(body, "wing_in",
            0.19f, 0.18f, 0.0f,
            0.25f, 0, -0.02f, 0.50f, 0.08f, 0.36f,
            0, 0, 6 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 0.96f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(wingIn, "wing_tip",
            0.49f, 0, -0.02f,
            0.22f, 0, -0.04f, 0.44f, 0.06f, 0.30f,
            0, -10 * DEG, -4 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.SECONDARY, 0.88f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        // Short barred wedge tail
        b.addChild(body, "tail", 0, -0.14f, -0.16f,
            0, -0.04f, -0.14f, 0.28f, 0.07f, 0.28f,
            -26 * DEG, 0, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.SECONDARY, 0.90f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Tucked talon feet resting at y = 0.0 when perched (total leg drop = 0.34)
        b.addSymmetricPair(body, "talon",
            0.10f, -0.18f, 0.04f,
            0, -0.08f, 0.03f, 0.09f, 0.16f, 0.12f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 0.92f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 5. crag_ibex — stocky alpine goat with 3-segment sweeping curved horns
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildCragIbex() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("crag_ibex")
            .boundingRadius(1.10f)
            .shadowRadius(0.50f);

        int body = b.addRoot("body", 0, 0.54f, 0,
            0, 0.20f, 0, 0.52f, 0.44f, 0.96f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.02f, 0,
            0, 0, 0, 0.44f, 0.08f, 0.84f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.04f, 0f, FaunaAnimChannel.NONE);

        b.addChild(body, "tail", 0, 0.34f, -0.49f,
            0, 0.05f, -0.06f, 0.11f, 0.14f, 0.12f,
            28 * DEG, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.DETAIL, 0.90f, 0f, FaunaAnimChannel.TAIL_BASE);

        int neck = b.addChild(body, "neck", 0, 0.30f, 0.40f,
            0, 0.18f, 0.04f, 0.30f, 0.38f, 0.30f,
            22 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.96f, 0f, FaunaAnimChannel.NECK);

        int head = b.addChild(neck, "head", 0, 0.34f, 0.04f,
            0, 0.06f, 0.14f, 0.28f, 0.26f, 0.38f,
            -20 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.03f, 0f, FaunaAnimChannel.HEAD);

        // Rugged beard tuft
        b.addChild(head, "beard", 0, -0.08f, 0.24f,
            0, -0.08f, 0, 0.09f, 0.18f, 0.10f,
            10 * DEG, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.DETAIL, 0.85f, 0f, FaunaAnimChannel.JAW);

        b.addSymmetricPair(head, "eye",
            0.125f, 0.08f, 0.17f,
            0, 0, 0, 0.04f, 0.045f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear",
            0.14f, 0.11f, -0.02f,
            0.07f, 0, 0, 0.16f, 0.07f, 0.07f,
            0, 0, -18 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.95f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // Dramatic thick backward-sweeping 3-segment curved horns!
        int[] horn1 = b.addSymmetricPair(head, "horn_1",
            0.09f, 0.19f, 0.05f,
            0.02f, 0.14f, -0.04f, 0.095f, 0.28f, 0.105f,
            -26 * DEG, 0, -12 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 0.96f, 0f,
            FaunaAnimChannel.ANTLER, FaunaAnimChannel.ANTLER);

        int[] horn2 = b.addSymmetricChildren(horn1, "horn_2",
            0.03f, 0.26f, -0.08f,
            0.02f, 0.13f, -0.06f, 0.08f, 0.28f, 0.09f,
            -42 * DEG, 0, -10 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 1.02f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricChildren(horn2, "horn_3",
            0.03f, 0.22f, -0.10f,
            0.01f, 0.12f, -0.05f, 0.06f, 0.24f, 0.07f,
            -48 * DEG, 0, -6 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.08f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Sturdy dark-hoofed alpine legs flush at y = 0.0 (total height = 0.54)
        int[] front = b.addSymmetricPair(body, "leg_f",
            0.18f, 0.0f, 0.34f,
            0, -0.22f, 0, 0.13f, 0.44f, 0.14f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.92f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);
        b.addSymmetricChildren(front, "hoof_f",
            0, -0.44f, 0,
            0, -0.05f, 0.01f, 0.135f, 0.10f, 0.155f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.80f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        int[] back = b.addSymmetricPair(body, "leg_b",
            0.185f, 0.0f, -0.34f,
            0, -0.22f, 0, 0.14f, 0.44f, 0.16f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.90f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);
        b.addSymmetricChildren(back, "hoof_b",
            0, -0.44f, 0,
            0, -0.05f, 0.01f, 0.14f, 0.10f, 0.16f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.80f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 6. ridge_eagle — grand glider, ~2.4-block wingspan, ivory head & tail
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildRidgeEagle() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("ridge_eagle")
            .boundingRadius(1.45f)
            .shadowRadius(0.65f);

        int body = b.addRoot("body", 0, 0.34f, 0,
            0, 0, 0, 0.34f, 0.28f, 0.72f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        // Gleaming ivory white head + golden hooked beak
        int head = b.addChild(body, "head", 0, 0.08f, 0.36f,
            0, 0.02f, 0.12f, 0.24f, 0.22f, 0.28f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 1.08f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "beak", 0, 0.0f, 0.26f,
            0, -0.01f, 0.08f, 0.09f, 0.09f, 0.18f,
            18 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.ACCENT, 1.05f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.105f, 0.05f, 0.14f,
            0, 0, 0, 0.035f, 0.035f, 0.045f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Ivory wedge tail fan
        b.addChild(body, "tail", 0, 0.02f, -0.36f,
            0, 0, -0.22f, 0.44f, 0.06f, 0.44f,
            0, 0, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.TAIL_BASE);

        // HUGE 2-segment broad soaring wings (~2.4 blocks tip-to-tip: 0.34 + 2*(0.52 + 0.54) = 2.46)
        int[] wingIn = b.addSymmetricPair(body, "wing_in",
            0.17f, 0.07f, 0.06f,
            0.26f, 0, -0.04f, 0.52f, 0.085f, 0.46f,
            0, 0, 6 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 0.96f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(wingIn, "wing_tip",
            0.52f, 0, -0.04f,
            0.27f, 0, -0.06f, 0.54f, 0.065f, 0.38f,
            0, -8 * DEG, 4 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.SECONDARY, 0.88f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        // Tucked yellow talons
        b.addSymmetricPair(body, "talon",
            0.10f, -0.14f, -0.08f,
            0, -0.06f, -0.08f, 0.08f, 0.14f, 0.16f,
            55 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 1.0f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 7. dune_fennec — miniature desert fox with iconic oversized ears
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildDuneFennec() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("dune_fennec")
            .boundingRadius(0.62f)
            .shadowRadius(0.28f);

        int body = b.addRoot("body", 0, 0.24f, 0,
            0, 0.08f, 0, 0.24f, 0.20f, 0.48f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.02f, 0,
            0, 0, 0, 0.20f, 0.06f, 0.40f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.NONE);

        int head = b.addChild(body, "head", 0, 0.16f, 0.24f,
            0, 0.03f, 0.08f, 0.22f, 0.18f, 0.22f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.04f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "snout", 0, -0.01f, 0.20f,
            0, 0, 0.05f, 0.095f, 0.085f, 0.14f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "nose", 0, 0.0f, 0.31f,
            0, 0, 0, 0.045f, 0.038f, 0.038f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.80f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.095f, 0.05f, 0.12f,
            0, 0, 0, 0.036f, 0.04f, 0.04f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // ICONIC oversized bat-like triangular ears!
        int[] ears = b.addSymmetricPair(head, "ear",
            0.09f, 0.11f, 0.02f,
            0.05f, 0.18f, 0, 0.14f, 0.36f, 0.07f,
            -8 * DEG, -14 * DEG, -24 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.PRIMARY, 1.02f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        b.addSymmetricChildren(ears, "ear_inner",
            0.05f, 0.16f, 0.032f,
            0, 0, 0, 0.09f, 0.27f, 0.02f,
            0, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.08f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Fluffy dark-tipped tail
        int tailBase = b.addChild(body, "tail_base", 0, 0.10f, -0.24f,
            0, 0, -0.15f, 0.14f, 0.13f, 0.30f,
            -14 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.98f, 0f, FaunaAnimChannel.TAIL_BASE);

        b.addChild(tailBase, "tail_tip", 0, 0, -0.28f,
            0, 0, 0.09f, 0.12f, 0.11f, 0.18f,
            0, 180 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.DETAIL, 0.86f, 0f, FaunaAnimChannel.TAIL_TIP);

        // Tiny slender legs touching y = 0.0 (height = 0.24)
        b.addSymmetricPair(body, "leg_f",
            0.08f, 0.0f, 0.17f,
            0, -0.12f, 0, 0.06f, 0.24f, 0.065f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.96f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);

        b.addSymmetricPair(body, "leg_b",
            0.085f, 0.0f, -0.17f,
            0, -0.12f, 0, 0.07f, 0.24f, 0.08f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.94f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 8. sand_strider — tall dromedary camel w/ single rounded hump & S-neck
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildSandStrider() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("sand_strider")
            .boundingRadius(1.75f)
            .shadowRadius(0.75f);

        int body = b.addRoot("body", 0, 1.08f, 0,
            0, 0.28f, 0, 0.68f, 0.60f, 1.28f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.02f, 0,
            0, 0, 0, 0.56f, 0.10f, 1.08f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.04f, 0f, FaunaAnimChannel.NONE);

        // Pronounced single rounded dromedary hump
        int hump = b.addChild(body, "hump", 0, 0.56f, -0.04f,
            0, 0.18f, 0, 0.50f, 0.42f, 0.64f,
            0, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.SECONDARY, 0.96f, 0f, FaunaAnimChannel.HUMP_OR_CREST);
        b.addChild(hump, "hump_cap", 0, 0.36f, 0,
            0, 0.05f, 0, 0.28f, 0.12f, 0.34f,
            0, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 0.92f, 0f, FaunaAnimChannel.NONE);

        // Sweeping S-curved neck holding head high
        int neck1 = b.addChild(body, "neck_base", 0, 0.26f, 0.60f,
            0, 0.16f, 0.26f, 0.28f, 0.34f, 0.56f,
            24 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.02f, 0f, FaunaAnimChannel.NECK);

        int neck2 = b.addChild(neck1, "neck_upper", 0, 0.28f, 0.48f,
            0, 0.34f, 0.02f, 0.24f, 0.68f, 0.26f,
            -16 * DEG, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.PRIMARY, 1.04f, 0f, FaunaAnimChannel.NONE);

        int head = b.addChild(neck2, "head", 0, 0.64f, 0.02f,
            0, 0.06f, 0.14f, 0.26f, 0.24f, 0.34f,
            -6 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.06f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "snout", 0, 0.0f, 0.30f,
            0, -0.02f, 0.08f, 0.18f, 0.17f, 0.24f,
            8 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 0.96f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.12f, 0.08f, 0.16f,
            0, 0, 0, 0.04f, 0.045f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear",
            0.12f, 0.16f, 0.02f,
            0.03f, 0.04f, 0, 0.07f, 0.10f, 0.06f,
            -10 * DEG, 0, -20 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.94f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // Tufted swaying tail
        int tail = b.addChild(body, "tail", 0, 0.36f, -0.64f,
            0, -0.24f, -0.05f, 0.08f, 0.48f, 0.08f,
            -12 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.92f, 0f, FaunaAnimChannel.TAIL_BASE);
        b.addChild(tail, "tail_tuft", 0, -0.46f, -0.06f,
            0, -0.06f, 0, 0.13f, 0.16f, 0.13f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.84f, 0f, FaunaAnimChannel.TAIL_TIP);

        // Tall long desert legs with broad cushioned feet flush at y = 0.0 (total length = 1.08)
        int[] front = b.addSymmetricPair(body, "leg_f",
            0.24f, 0.0f, 0.46f,
            0, -0.49f, 0, 0.13f, 0.98f, 0.14f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.95f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);
        b.addSymmetricChildren(front, "pad_f",
            0, -0.98f, 0,
            0, -0.05f, 0.02f, 0.18f, 0.10f, 0.21f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.86f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        int[] back = b.addSymmetricPair(body, "leg_b",
            0.24f, 0.0f, -0.46f,
            0, -0.49f, 0, 0.14f, 0.98f, 0.16f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.93f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);
        b.addSymmetricChildren(back, "pad_b",
            0, -0.98f, 0,
            0, -0.05f, 0.02f, 0.18f, 0.10f, 0.21f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.86f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 9. tide_dolphin — streamlined swimmer, melon, rostrum, dorsal & flukes
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildTideDolphin() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("tide_dolphin")
            .boundingRadius(1.35f)
            .shadowRadius(0.55f);

        int body = b.addRoot("body", 0, 0.36f, 0,
            0, 0, 0, 0.48f, 0.44f, 1.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.18f, 0.02f,
            0, 0, 0, 0.40f, 0.12f, 0.92f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.NONE);

        // Distinct rounded melon forehead + slender tapered rostrum
        int head = b.addChild(body, "melon", 0, 0.01f, 0.52f,
            0, 0, 0.16f, 0.40f, 0.36f, 0.36f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.03f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "rostrum", 0, -0.07f, 0.34f,
            0, 0, 0.16f, 0.16f, 0.11f, 0.34f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.SECONDARY, 0.98f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.175f, 0.02f, 0.18f,
            0, 0, 0, 0.035f, 0.035f, 0.045f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Swept-back dorsal fin
        b.addChild(body, "dorsal_fin", 0, 0.22f, -0.06f,
            0, 0.18f, -0.05f, 0.07f, 0.38f, 0.28f,
            -28 * DEG, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.SECONDARY, 0.90f, 0f, FaunaAnimChannel.FIN_DORSAL);

        // Graceful pectoral side fins
        b.addSymmetricPair(body, "pectoral_fin",
            0.23f, -0.10f, 0.22f,
            0.18f, -0.04f, -0.08f, 0.38f, 0.055f, 0.24f,
            0, -28 * DEG, -22 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.SECONDARY, 0.92f, 0f,
            FaunaAnimChannel.FIN_L, FaunaAnimChannel.FIN_R);

        // Tail stock ending in wide horizontal flukes (note 180° Y reverses +Z to backward -Z)
        int tailBase = b.addChild(body, "tail_stock", 0, 0.0f, -0.50f,
            0, 0, 0.30f, 0.26f, 0.24f, 0.64f,
            0, 180 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 0.96f, 0f, FaunaAnimChannel.TAIL_BASE);

        b.addChild(tailBase, "tail_flukes", 0, 0, 0.58f,
            0, 0, -0.12f, 0.74f, 0.06f, 0.30f,
            0, 180 * DEG, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.SECONDARY, 0.90f, 0f, FaunaAnimChannel.TAIL_TIP);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 10. reef_ray — wide diamond manta disc, ~2.6-block wing-fins, whip tail
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildReefRay() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("reef_ray")
            .boundingRadius(1.55f)
            .shadowRadius(0.75f);

        int body = b.addRoot("body", 0, 0.32f, 0,
            0, 0, 0, 0.72f, 0.18f, 0.92f,
            0, 0, 0,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.075f, 0,
            0, 0, 0, 0.62f, 0.055f, 0.78f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.NONE);

        // Subtle cephalic horn-lobes flanking mouth at front
        b.addSymmetricPair(body, "cephalic_lobe",
            0.24f, 0.0f, 0.44f,
            0.03f, 0, 0.16f, 0.12f, 0.07f, 0.32f,
            0, 12 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.SECONDARY, 0.94f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(body, "eye",
            0.28f, 0.06f, 0.34f,
            0, 0, 0, 0.045f, 0.04f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // HUGE graceful 2-segment sweeping pectoral wing-fins (~2.6m span: 0.72 + 2*(0.52 + 0.44) = 2.64)
        int[] wingIn = b.addSymmetricPair(body, "wing_fin_in",
            0.34f, 0.01f, 0.04f,
            0.26f, 0, -0.04f, 0.52f, 0.11f, 0.68f,
            0, -10 * DEG, 0,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 0.98f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(wingIn, "wing_fin_tip",
            0.50f, 0, -0.06f,
            0.22f, 0, -0.08f, 0.44f, 0.06f, 0.42f,
            0, -18 * DEG, 0,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.ACCENT, 1.04f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        // Long slender trailing whip tail (180° Y reverses +Z to backward -Z)
        int tailBase = b.addChild(body, "tail_base", 0, 0.0f, -0.44f,
            0, 0, 0.32f, 0.11f, 0.065f, 0.68f,
            0, 180 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.SECONDARY, 0.90f, 0f, FaunaAnimChannel.TAIL_BASE);

        b.addChild(tailBase, "tail_whip", 0, 0, 0.64f,
            0, 0, 0.26f, 0.045f, 0.035f, 0.56f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.DETAIL, 0.84f, 0f, FaunaAnimChannel.TAIL_TIP);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 11. salt_gull — sleek coastal seabird, angled gull wings, charcoal tips
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildSaltGull() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("salt_gull")
            .boundingRadius(0.88f)
            .shadowRadius(0.32f);

        int body = b.addRoot("body", 0, 0.28f, 0,
            0, 0, 0, 0.24f, 0.22f, 0.54f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.BODY);

        int head = b.addChild(body, "head", 0, 0.08f, 0.27f,
            0, 0.02f, 0.09f, 0.18f, 0.17f, 0.22f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 1.08f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "beak", 0, -0.01f, 0.20f,
            0, 0, 0.08f, 0.06f, 0.055f, 0.16f,
            6 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.ACCENT, 1.04f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "beak_tip", 0, -0.015f, 0.34f,
            0, 0, 0, 0.045f, 0.045f, 0.05f,
            10 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 1.0f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.082f, 0.04f, 0.11f,
            0, 0, 0, 0.028f, 0.03f, 0.035f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addChild(body, "tail", 0, 0.01f, -0.27f,
            0, 0, -0.15f, 0.24f, 0.05f, 0.30f,
            0, 0, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.BELLY, 1.04f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Graceful gull-cranked wings: inner angled up, outer swept down-back with charcoal tips
        int[] wingIn = b.addSymmetricPair(body, "wing_in",
            0.12f, 0.06f, 0.04f,
            0.22f, 0, -0.02f, 0.44f, 0.055f, 0.24f,
            0, 8 * DEG, 18 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 1.0f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(wingIn, "wing_tip",
            0.42f, 0, -0.04f,
            0.21f, 0, -0.06f, 0.42f, 0.045f, 0.18f,
            0, -18 * DEG, -26 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.SECONDARY, 0.85f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        b.addSymmetricPair(body, "foot",
            0.065f, -0.11f, -0.04f,
            0, -0.06f, -0.03f, 0.045f, 0.14f, 0.07f,
            40 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 1.0f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 12. pebble_crab — wide low carapace, 6 scuttling legs, chunky pincer claws
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildPebbleCrab() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("pebble_crab")
            .boundingRadius(0.62f)
            .shadowRadius(0.36f);

        int body = b.addRoot("carapace", 0, 0.234f, 0,
            0, 0.04f, 0, 0.50f, 0.18f, 0.36f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "shell_top", 0, 0.14f, -0.01f,
            0, 0, 0, 0.38f, 0.06f, 0.28f,
            0, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.SECONDARY, 0.96f, 0f, FaunaAnimChannel.NONE);

        // Stalked tiny eyes at front
        int[] stalks = b.addSymmetricPair(body, "eye_stalk",
            0.12f, 0.12f, 0.16f,
            0, 0.055f, 0.02f, 0.035f, 0.11f, 0.035f,
            12 * DEG, 0, -6 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.95f, 0f,
            FaunaAnimChannel.HEAD, FaunaAnimChannel.HEAD);

        b.addSymmetricChildren(stalks, "eye",
            0, 0.11f, 0.02f,
            0, 0.02f, 0.01f, 0.045f, 0.045f, 0.045f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // 3 articulated legs per side (6 total) splayed sideways, feet flush at y = 0.0
        b.addSymmetricPair(body, "leg_f",
            0.24f, 0.0f, 0.10f,
            0.12f, -0.08f, 0.02f, 0.22f, 0.055f, 0.055f,
            0, 14 * DEG, -38 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.92f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);

        b.addSymmetricPair(body, "leg_m",
            0.25f, 0.0f, -0.01f,
            0.13f, -0.08f, 0, 0.24f, 0.055f, 0.055f,
            0, 0, -36 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.90f, 0f,
            FaunaAnimChannel.LEG_ML, FaunaAnimChannel.LEG_MR);

        b.addSymmetricPair(body, "leg_b",
            0.24f, 0.0f, -0.12f,
            0.12f, -0.08f, -0.02f, 0.22f, 0.055f, 0.055f,
            0, -16 * DEG, -38 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.88f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        // Bold front arms ending in big chunky articulated pincer claws! (welded in local space)
        int[] arms = b.addSymmetricPair(body, "claw_arm",
            0.20f, 0.03f, 0.13f,
            0.05f, 0, 0.09f, 0.11f, 0.09f, 0.20f,
            0, 22 * DEG, 0,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 0.96f, 0f,
            FaunaAnimChannel.CLAW_L, FaunaAnimChannel.CLAW_R);

        b.addSymmetricChildren(arms, "pincer",
            0.05f, 0.0f, 0.18f,
            -0.01f, 0.01f, 0.09f, 0.17f, 0.15f, 0.21f,
            0, -24 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.ACCENT, 1.06f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 13. heather_ox — heavy shaggy highland cattle, coat skirts & wide horns
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildHeatherOx() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("heather_ox")
            .boundingRadius(1.55f)
            .shadowRadius(0.80f);

        int body = b.addRoot("body", 0, 0.62f, 0,
            0, 0.34f, 0, 0.88f, 0.72f, 1.44f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        // Flowing shaggy highland coat skirts draped over flanks
        b.addSymmetricPair(body, "fringe_skirt",
            0.44f, 0.02f, 0,
            0.02f, -0.06f, 0, 0.08f, 0.28f, 1.32f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.90f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addChild(body, "tail", 0, 0.50f, -0.73f,
            0, -0.26f, -0.04f, 0.09f, 0.52f, 0.09f,
            -10 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.88f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Big shaggy head + brow hair fringe + dark snout + wide sweeping ivory horns
        int head = b.addChild(body, "head", 0, 0.42f, 0.72f,
            0, 0.02f, 0.22f, 0.54f, 0.48f, 0.48f,
            8 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.02f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "brow_fringe", 0, 0.22f, 0.42f,
            0, -0.06f, 0.02f, 0.50f, 0.20f, 0.14f,
            10 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.92f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "snout", 0, -0.08f, 0.46f,
            0, 0, 0.07f, 0.34f, 0.24f, 0.18f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.84f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.25f, 0.06f, 0.24f,
            0, 0, 0, 0.04f, 0.045f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Huge wide sweeping pale ivory highland horns
        int[] hornBase = b.addSymmetricPair(head, "horn_out",
            0.26f, 0.20f, 0.18f,
            0.24f, 0.03f, 0.04f, 0.48f, 0.095f, 0.095f,
            0, -14 * DEG, 10 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 1.02f, 0f,
            FaunaAnimChannel.ANTLER, FaunaAnimChannel.ANTLER);

        b.addSymmetricChildren(hornBase, "horn_tip",
            0.46f, 0.03f, 0.04f,
            0.02f, 0.15f, 0.04f, 0.075f, 0.32f, 0.075f,
            24 * DEG, 0, -16 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.08f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Thick sturdy shaggy legs flush at y = 0.0 (height = 0.62)
        int[] front = b.addSymmetricPair(body, "leg_f",
            0.28f, 0.0f, 0.48f,
            0, -0.26f, 0, 0.21f, 0.52f, 0.22f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.90f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);
        b.addSymmetricChildren(front, "hoof_f",
            0, -0.52f, 0,
            0, -0.05f, 0.01f, 0.20f, 0.10f, 0.22f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.78f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        int[] back = b.addSymmetricPair(body, "leg_b",
            0.28f, 0.0f, -0.48f,
            0, -0.26f, 0, 0.22f, 0.52f, 0.24f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.88f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);
        b.addSymmetricChildren(back, "hoof_b",
            0, -0.52f, 0,
            0, -0.05f, 0.01f, 0.21f, 0.10f, 0.23f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.78f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 14. moor_raven — sleek glossy obsidian-indigo corvid, heavy dark beak
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildMoorRaven() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("moor_raven")
            .boundingRadius(0.95f)
            .shadowRadius(0.36f);

        int body = b.addRoot("body", 0, 0.30f, 0,
            0, 0, 0, 0.28f, 0.24f, 0.58f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        int head = b.addChild(body, "head", 0, 0.09f, 0.28f,
            0, 0.02f, 0.10f, 0.20f, 0.19f, 0.24f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.08f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "beak", 0, -0.01f, 0.22f,
            0, 0, 0.10f, 0.08f, 0.075f, 0.22f,
            8 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.DETAIL, 0.90f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.09f, 0.045f, 0.12f,
            0, 0, 0, 0.03f, 0.032f, 0.036f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.05f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Iconic fanned wedge-shaped raven tail
        b.addChild(body, "tail", 0, 0.02f, -0.29f,
            0, 0, -0.20f, 0.34f, 0.05f, 0.40f,
            0, 0, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.SECONDARY, 0.96f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Broad expressive dark wings
        int[] wingIn = b.addSymmetricPair(body, "wing_in",
            0.14f, 0.06f, 0.04f,
            0.23f, 0, -0.02f, 0.46f, 0.065f, 0.34f,
            0, 0, 6 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 1.04f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(wingIn, "wing_tip",
            0.44f, 0, -0.03f,
            0.22f, 0, -0.05f, 0.44f, 0.05f, 0.26f,
            0, -12 * DEG, 2 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.SECONDARY, 1.08f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        b.addSymmetricPair(body, "talon",
            0.08f, -0.13f, -0.04f,
            0, -0.07f, -0.02f, 0.05f, 0.14f, 0.08f,
            45 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.85f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 15. moss_boar — stout barrel boar, olive dorsal crest, curved ivory tusks
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildMossBoar() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("moss_boar")
            .boundingRadius(1.12f)
            .shadowRadius(0.58f);

        int body = b.addRoot("body", 0, 0.38f, 0,
            0, 0.24f, 0, 0.68f, 0.56f, 1.06f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        // Mossy olive-tinted dorsal bristle crest along spine
        b.addChild(body, "dorsal_crest", 0, 0.54f, 0.04f,
            0, 0.08f, 0, 0.18f, 0.18f, 0.96f,
            0, 0, 0,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.SECONDARY, 1.06f, 0f, FaunaAnimChannel.HUMP_OR_CREST);

        b.addChild(body, "tail", 0, 0.32f, -0.54f,
            0, -0.06f, -0.08f, 0.08f, 0.08f, 0.18f,
            -28 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.DETAIL, 0.88f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Hefty low head + blunt snout + two upward-jutting curved pale ivory tusks
        int head = b.addChild(body, "head", 0, 0.24f, 0.52f,
            0, 0, 0.18f, 0.50f, 0.42f, 0.42f,
            10 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 0.96f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "snout", 0, -0.05f, 0.39f,
            0, 0, 0.08f, 0.26f, 0.20f, 0.18f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.90f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "tusk",
            0.13f, -0.08f, 0.38f,
            0.06f, 0.09f, 0.04f, 0.065f, 0.24f, 0.065f,
            24 * DEG, 0, -28 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.ACCENT, 1.08f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.22f, 0.09f, 0.20f,
            0, 0, 0, 0.04f, 0.04f, 0.045f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear",
            0.21f, 0.19f, 0.06f,
            0.04f, 0.06f, 0, 0.09f, 0.14f, 0.08f,
            -12 * DEG, 0, -26 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.SECONDARY, 0.95f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // Sturdy short legs flush at y = 0.0 (height = 0.38)
        b.addSymmetricPair(body, "leg_f",
            0.23f, 0.0f, 0.35f,
            0, -0.19f, 0, 0.16f, 0.38f, 0.17f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.86f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);

        b.addSymmetricPair(body, "leg_b",
            0.235f, 0.0f, -0.35f,
            0, -0.19f, 0, 0.17f, 0.38f, 0.18f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.84f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 16. storm_wolf — lean agile wolf, shoulder ruff, pale-gold emissive eyes
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildStormWolf() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("storm_wolf")
            .boundingRadius(1.22f)
            .shadowRadius(0.54f);

        int body = b.addRoot("body", 0, 0.56f, 0,
            0, 0.14f, -0.02f, 0.42f, 0.36f, 0.96f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        // Slightly raised athletic shoulder ruff
        b.addChild(body, "shoulder_ruff", 0, 0.22f, 0.32f,
            0, 0, 0, 0.50f, 0.42f, 0.38f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 1.04f, 0f, FaunaAnimChannel.NONE);

        b.addChild(body, "belly", 0, -0.03f, 0.0f,
            0, 0, 0, 0.34f, 0.08f, 0.80f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.02f, 0f, FaunaAnimChannel.NONE);

        // Sleek head + narrow muzzle + jaw + pointed forward ears + gleaming pale-gold emissive eyes
        int head = b.addChild(body, "head", 0, 0.26f, 0.50f,
            0, 0.05f, 0.14f, 0.34f, 0.30f, 0.32f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.05f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "muzzle", 0, 0.01f, 0.30f,
            0, 0, 0.10f, 0.16f, 0.12f, 0.24f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 0.98f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "jaw", 0, -0.06f, 0.28f,
            0, -0.01f, 0.10f, 0.14f, 0.06f, 0.22f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.SECONDARY, 0.90f, 0f, FaunaAnimChannel.JAW);

        b.addChild(head, "nose", 0, 0.02f, 0.48f,
            0, 0, 0, 0.075f, 0.055f, 0.05f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.78f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.145f, 0.09f, 0.18f,
            0, 0, 0, 0.045f, 0.038f, 0.045f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EMISSIVE, 1.0f, 1.0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear",
            0.12f, 0.20f, 0.06f,
            0, 0.10f, 0, 0.10f, 0.20f, 0.085f,
            10 * DEG, 0, -8 * DEG,
            FaunaPartShape.TAPER_Y_UP, FaunaColorRole.DETAIL, 0.94f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // Long low-carriage bushy tail
        int tailBase = b.addChild(body, "tail_base", 0, 0.18f, -0.50f,
            0, -0.04f, -0.22f, 0.17f, 0.16f, 0.46f,
            -26 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.96f, 0f, FaunaAnimChannel.TAIL_BASE);

        b.addChild(tailBase, "tail_tip", 0, -0.02f, -0.43f,
            0, 0, 0.14f, 0.14f, 0.13f, 0.30f,
            0, 180 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.DETAIL, 0.88f, 0f, FaunaAnimChannel.TAIL_TIP);

        // 4 long agile dark-tipped legs flush at y = 0.0 (height = 0.56)
        int[] front = b.addSymmetricPair(body, "leg_f",
            0.155f, 0.0f, 0.35f,
            0, -0.24f, 0, 0.115f, 0.48f, 0.12f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.95f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);
        b.addSymmetricChildren(front, "paw_f",
            0, -0.48f, 0,
            0, -0.04f, 0.02f, 0.12f, 0.08f, 0.14f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.82f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        int[] back = b.addSymmetricPair(body, "leg_b",
            0.155f, 0.0f, -0.35f,
            0, -0.24f, 0, 0.125f, 0.48f, 0.145f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.92f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);
        b.addSymmetricChildren(back, "paw_b",
            0, -0.48f, 0,
            0, -0.04f, 0.02f, 0.125f, 0.08f, 0.145f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.82f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 17. lantern_moth — glowing bioluminescent eyespots & swallowtail hindwings
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildLanternMoth() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("lantern_moth")
            .boundingRadius(0.92f)
            .shadowRadius(0.28f);

        int body = b.addRoot("body", 0, 0.28f, 0,
            0, 0, 0, 0.16f, 0.14f, 0.42f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 1.0f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "thorax_fluff", 0, 0.02f, 0.16f,
            0, 0, 0, 0.20f, 0.18f, 0.16f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.05f, 0f, FaunaAnimChannel.NONE);

        // Feathery curved antennae
        b.addSymmetricPair(body, "antenna",
            0.055f, 0.08f, 0.22f,
            0.04f, 0.04f, 0.11f, 0.04f, 0.02f, 0.22f,
            -18 * DEG, 22 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.ACCENT, 1.04f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // HUGE ornate 2-segment layered forewings with bioluminescent eyespots (emissive = 1.2)
        int[] fore = b.addSymmetricPair(body, "forewing_in",
            0.08f, 0.03f, 0.08f,
            0.22f, 0, 0.02f, 0.44f, 0.035f, 0.42f,
            0, 12 * DEG, 4 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 1.0f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(fore, "forewing_spot",
            0.28f, 0.0f, 0.02f,
            0, 0.016f, 0, 0.15f, 0.024f, 0.15f,
            0, 0, 0,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.EMISSIVE, 1.0f, 1.2f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricChildren(fore, "forewing_tip",
            0.41f, 0, 0.02f,
            0.13f, 0, -0.02f, 0.28f, 0.026f, 0.28f,
            0, -18 * DEG, -4 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.SECONDARY, 1.06f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        // Sweeping hindwings with glowing spots & trailing swallowtails
        int[] hind = b.addSymmetricPair(body, "hindwing",
            0.07f, 0.01f, -0.10f,
            0.18f, 0, -0.10f, 0.36f, 0.03f, 0.34f,
            0, -24 * DEG, -4 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 0.96f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        b.addSymmetricChildren(hind, "hindwing_spot",
            0.20f, 0, -0.10f,
            0, 0.014f, 0, 0.11f, 0.022f, 0.11f,
            0, 0, 0,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.EMISSIVE, 1.0f, 1.2f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricChildren(hind, "swallowtail",
            0.22f, 0, -0.25f,
            -0.01f, 0, 0.14f, 0.06f, 0.022f, 0.30f,
            0, 180 * DEG, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.ACCENT, 1.04f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 18. sunbill_crane — stilt legs, upright pearl body, S-neck, red crown
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildSunbillCrane() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("sunbill_crane")
            .boundingRadius(1.55f)
            .shadowRadius(0.50f);

        int body = b.addRoot("body", 0, 0.871f, 0,
            0, 0.16f, 0, 0.36f, 0.34f, 0.68f,
            -12 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.04f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "tail", 0, 0.18f, -0.34f,
            0, -0.05f, -0.16f, 0.28f, 0.08f, 0.30f,
            -26 * DEG, 0, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.SECONDARY, 0.88f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Sweeping slender vertical S-neck
        int neck1 = b.addChild(body, "neck_lower", 0, 0.24f, 0.30f,
            0, 0.24f, 0.04f, 0.13f, 0.48f, 0.13f,
            16 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.05f, 0f, FaunaAnimChannel.NECK);

        int neck2 = b.addChild(neck1, "neck_upper", 0, 0.46f, 0.06f,
            0, 0.22f, -0.02f, 0.11f, 0.44f, 0.11f,
            -14 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.06f, 0f, FaunaAnimChannel.NONE);

        int head = b.addChild(neck2, "head", 0, 0.42f, 0.0f,
            0, 0.05f, 0.06f, 0.17f, 0.16f, 0.22f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.06f, 0f, FaunaAnimChannel.HEAD);

        // Vermilion red crown patch & long golden tapered bill
        b.addChild(head, "crown", 0, 0.13f, 0.05f,
            0, 0.015f, 0, 0.13f, 0.04f, 0.14f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 1.08f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "bill", 0, 0.03f, 0.17f,
            0, 0, 0.18f, 0.055f, 0.05f, 0.36f,
            4 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.EMISSIVE, 1.0f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.078f, 0.06f, 0.10f,
            0, 0, 0, 0.028f, 0.03f, 0.034f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Broad two-segment dark-tipped wings
        int[] wingIn = b.addSymmetricPair(body, "wing_in",
            0.18f, 0.22f, 0.04f,
            0.28f, 0, -0.04f, 0.56f, 0.065f, 0.40f,
            0, 0, 6 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 1.02f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(wingIn, "wing_tip",
            0.54f, 0, -0.04f,
            0.24f, 0, -0.05f, 0.48f, 0.05f, 0.30f,
            0, -10 * DEG, 2 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.SECONDARY, 0.85f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        // Long graceful stilt legs flush at y = 0.0 (total length = 0.88)
        int[] legs = b.addSymmetricPair(body, "leg",
            0.11f, 0.0f, -0.02f,
            0, -0.42f, 0, 0.06f, 0.84f, 0.065f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.88f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);
        b.addSymmetricChildren(legs, "foot",
            0, -0.84f, 0,
            0, -0.02f, 0.05f, 0.09f, 0.04f, 0.16f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.DETAIL, 0.84f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 19. frost_leopard — sleek snow leopard, rosette plates, 3-segment tail
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildFrostLeopard() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("frost_leopard")
            .boundingRadius(1.38f)
            .shadowRadius(0.56f);

        int body = b.addRoot("body", 0, 0.48f, 0,
            0, 0.15f, 0, 0.44f, 0.34f, 1.02f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.02f, 0f, FaunaAnimChannel.BODY);

        b.addChild(body, "belly", 0, -0.02f, 0,
            0, 0, 0, 0.36f, 0.08f, 0.88f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.06f, 0f, FaunaAnimChannel.NONE);

        // Subtle darker rosette back plates
        b.addSymmetricPair(body, "rosette_f",
            0.13f, 0.32f, 0.22f,
            0, 0, 0, 0.14f, 0.03f, 0.18f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.88f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);
        b.addSymmetricPair(body, "rosette_b",
            0.14f, 0.32f, -0.22f,
            0, 0, 0, 0.15f, 0.03f, 0.20f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.86f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Refined round-eared feline head + short muzzle + icy blue eyes
        int head = b.addChild(body, "head", 0, 0.22f, 0.52f,
            0, 0.04f, 0.12f, 0.32f, 0.27f, 0.30f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.04f, 0f, FaunaAnimChannel.HEAD);

        b.addChild(head, "muzzle", 0, -0.02f, 0.26f,
            0, 0, 0.05f, 0.16f, 0.12f, 0.14f,
            0, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.BELLY, 1.04f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "nose", 0, 0.01f, 0.36f,
            0, 0, 0, 0.07f, 0.05f, 0.04f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.88f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.135f, 0.075f, 0.17f,
            0, 0, 0, 0.045f, 0.038f, 0.04f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.ACCENT, 1.08f, 0.35f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "ear",
            0.125f, 0.16f, 0.04f,
            0, 0.05f, 0, 0.095f, 0.10f, 0.075f,
            -6 * DEG, 0, -14 * DEG,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.92f, 0f,
            FaunaAnimChannel.EAR_L, FaunaAnimChannel.EAR_R);

        // ICONICALLY extra-long thick curling balance tail (3 articulated segments!)
        int t1 = b.addChild(body, "tail_1", 0, 0.17f, -0.51f,
            0, -0.02f, -0.22f, 0.16f, 0.15f, 0.44f,
            -22 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.98f, 0f, FaunaAnimChannel.TAIL_BASE);

        int t2 = b.addChild(t1, "tail_2", 0, -0.02f, -0.43f,
            0, 0, -0.20f, 0.155f, 0.145f, 0.40f,
            18 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.SECONDARY, 0.94f, 0f, FaunaAnimChannel.TAIL_TIP);

        b.addChild(t2, "tail_3", 0, 0, -0.39f,
            0, 0.02f, -0.17f, 0.145f, 0.135f, 0.34f,
            26 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.88f, 0f, FaunaAnimChannel.NONE);

        // Thick plush paws & agile legs flush at y = 0.0 (height = 0.48)
        int[] front = b.addSymmetricPair(body, "leg_f",
            0.165f, 0.0f, 0.36f,
            0, -0.19f, 0, 0.14f, 0.38f, 0.145f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.98f, 0f,
            FaunaAnimChannel.LEG_FL, FaunaAnimChannel.LEG_FR);
        b.addSymmetricChildren(front, "paw_f",
            0, -0.38f, 0,
            0, -0.05f, 0.02f, 0.16f, 0.10f, 0.17f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.02f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        int[] back = b.addSymmetricPair(body, "leg_b",
            0.165f, 0.0f, -0.36f,
            0, -0.19f, 0, 0.15f, 0.38f, 0.165f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 0.95f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);
        b.addSymmetricChildren(back, "paw_b",
            0, -0.38f, 0,
            0, -0.05f, 0.02f, 0.16f, 0.10f, 0.175f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.BELLY, 1.02f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        return b.build();
    }

    // -------------------------------------------------------------------------
    // 20. tarn_swan — pearlescent boat-shaped body, 3-segment S-neck, arched wings
    // -------------------------------------------------------------------------
    private static FaunaModelDef buildTarnSwan() {
        FaunaModelDef.Builder b = FaunaModelDef.builder("tarn_swan")
            .boundingRadius(1.28f)
            .shadowRadius(0.52f);

        int body = b.addRoot("body", 0, 0.20f, 0,
            0, 0.08f, 0, 0.44f, 0.28f, 0.84f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.05f, 0f, FaunaAnimChannel.BODY);

        // Pointed upright tail tuft
        b.addChild(body, "tail", 0, 0.20f, -0.42f,
            0, 0.06f, -0.10f, 0.22f, 0.14f, 0.24f,
            34 * DEG, 0, 0,
            FaunaPartShape.WEDGE_TAIL, FaunaColorRole.PRIMARY, 1.03f, 0f, FaunaAnimChannel.TAIL_BASE);

        // Long graceful 3-segment S-curved swan neck!
        int n1 = b.addChild(body, "neck_1", 0, 0.16f, 0.40f,
            0, 0.16f, 0.06f, 0.13f, 0.34f, 0.14f,
            18 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.06f, 0f, FaunaAnimChannel.NECK);

        int n2 = b.addChild(n1, "neck_2", 0, 0.32f, 0.08f,
            0, 0.16f, -0.04f, 0.115f, 0.34f, 0.12f,
            -28 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.08f, 0f, FaunaAnimChannel.NONE);

        int n3 = b.addChild(n2, "neck_3", 0, 0.30f, -0.06f,
            0, 0.10f, 0.04f, 0.11f, 0.22f, 0.115f,
            24 * DEG, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.PRIMARY, 1.08f, 0f, FaunaAnimChannel.NONE);

        int head = b.addChild(n3, "head", 0, 0.20f, 0.04f,
            0, 0.04f, 0.07f, 0.16f, 0.15f, 0.20f,
            -14 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.PRIMARY, 1.08f, 0f, FaunaAnimChannel.HEAD);

        // Dark face mask + slate-gold beak
        b.addChild(head, "face_mask", 0, 0.04f, 0.14f,
            0, 0, 0.02f, 0.13f, 0.08f, 0.06f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.80f, 0f, FaunaAnimChannel.NONE);

        b.addChild(head, "beak", 0, 0.02f, 0.18f,
            0, -0.01f, 0.09f, 0.075f, 0.06f, 0.18f,
            10 * DEG, 0, 0,
            FaunaPartShape.TAPER_Z_FWD, FaunaColorRole.ACCENT, 1.05f, 0f, FaunaAnimChannel.NONE);

        b.addSymmetricPair(head, "eye",
            0.074f, 0.055f, 0.11f,
            0, 0, 0, 0.026f, 0.028f, 0.032f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.EYE, 1.0f, 0f,
            FaunaAnimChannel.NONE, FaunaAnimChannel.NONE);

        // Softly arched layered inner/outer wings
        int[] wingIn = b.addSymmetricPair(body, "wing_in",
            0.22f, 0.18f, 0.04f,
            0.25f, 0, -0.06f, 0.50f, 0.08f, 0.44f,
            0, 0, 12 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.PRIMARY, 1.02f, 0f,
            FaunaAnimChannel.WING_L, FaunaAnimChannel.WING_R);

        b.addSymmetricChildren(wingIn, "wing_tip",
            0.48f, 0, -0.06f,
            0.22f, 0, -0.06f, 0.44f, 0.055f, 0.34f,
            0, -10 * DEG, 4 * DEG,
            FaunaPartShape.DIAMOND_WING, FaunaColorRole.BELLY, 1.05f, 0f,
            FaunaAnimChannel.WING_TIP_L, FaunaAnimChannel.WING_TIP_R);

        // Dark webbed feet resting flush at y = 0.0 when ashore (leg length = 0.24)
        b.addSymmetricPair(body, "foot",
            0.13f, 0.0f, -0.06f,
            0, -0.10f, 0.04f, 0.11f, 0.20f, 0.18f,
            0, 0, 0,
            FaunaPartShape.BOX, FaunaColorRole.DETAIL, 0.80f, 0f,
            FaunaAnimChannel.LEG_BL, FaunaAnimChannel.LEG_BR);

        return b.build();
    }
}

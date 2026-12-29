package com.mcjournal.client.fauna;

import java.util.Locale;

/**
 * Zero-allocation hierarchical forward-kinematics pose evaluator for articulated fauna models.
 *
 * <p>Outputs column-major 4x4 matrices ({@code 16 floats} per part, matching OpenGL / JOML layout)
 * in world space for every part in a {@link FaunaModelDef}. Pure Java with zero LWJGL/OpenGL
 * dependencies so headless tests can validate all models and animations in CI.
 *
 * <p>Euler order is intrinsic <b>YXZ</b> ({@code Ry(yaw) * Rx(pitch) * Rz(roll)}) in radians:
 * <ul>
 *   <li>Positive {@code Rx} pitches {@code +Z} downward and swings hanging legs ({@code -Y}) backward.</li>
 *   <li>Positive {@code Ry} yaws {@code +Z} toward {@code +X} (animal's left).</li>
 *   <li>Positive {@code Rz} lifts {@code +X} (left wing/arm) upward toward {@code +Y}.</li>
 * </ul>
 */
public final class FaunaPoseEvaluator {
    public static final int MAX_PARTS = 64;
    public static final int MATRIX_FLOATS = 16;

    // Reusable per-evaluator scratch buffers (zero heap allocation during evaluate)
    private final float[] localMat = new float[MATRIX_FLOATS];
    private final float[] rootMat = new float[MATRIX_FLOATS];
    private final float[] animDelta = new float[6]; // tx, ty, tz, rx, ry, rz

    /**
     * Evaluates all part world matrices for {@code model} into {@code outMatrices}
     * (length must be {@code >= model.partCount() * 16}).
     *
     * @param stateName      enum name of fauna behavior state (e.g. {@code "IDLE"}, {@code "GRAZE"},
     *                       {@code "REST"}, {@code "ALERT"}, {@code "FLEE"}, {@code "HOWL"},
     *                       {@code "LEAP"}, {@code "SWIM"}, {@code "SOAR"})
     * @param locomotionName enum name of fauna locomotion class (e.g. {@code "TERRESTRIAL"},
     *                       {@code "HOPPER"}, {@code "CRAB_SCUTTLER"}, {@code "FLYER"},
     *                       {@code "GLIDER"}, {@code "FLUTTERER"}, {@code "SWIMMER"},
     *                       {@code "AMPHIBIOUS_FLYER"})
     */
    public void evaluate(
        FaunaModelDef model,
        float x, float y, float z,
        float yaw, float pitch, float roll,
        float scale,
        String stateName,
        String locomotionName,
        float animPhase,
        float animSpeed,
        float ageSeconds,
        float alertLookYaw,
        float alertLookPitch,
        float stormIntensity,
        float[] outMatrices
    ) {
        int count = model.partCount();
        if (count > MAX_PARTS) {
            throw new IllegalArgumentException("Model " + model.speciesId() + " exceeds MAX_PARTS=" + MAX_PARTS);
        }
        if (outMatrices.length < count * MATRIX_FLOATS) {
            throw new IllegalArgumentException("outMatrices length " + outMatrices.length + " < " + (count * MATRIX_FLOATS));
        }

        float safeScale = (Float.isFinite(scale) && scale > 0.001f) ? scale : 1.0f;
        float safeSpeed = clampFinite(animSpeed, 0.0f, 4.0f, 0.0f);
        float safePhase = Float.isFinite(animPhase) ? animPhase : 0.0f;
        float safeAge = Float.isFinite(ageSeconds) ? ageSeconds : 0.0f;
        float safeLookYaw = clampFinite(alertLookYaw, -1.2f, 1.2f, 0.0f);
        float safeLookPitch = clampFinite(alertLookPitch, -0.8f, 0.8f, 0.0f);
        float safeStorm = clampFinite(stormIntensity, 0.0f, 1.0f, 0.0f);

        String state = normalizeToken(stateName, "IDLE");
        String loco = normalizeToken(locomotionName, "TERRESTRIAL");
        String species = model.speciesId();

        // Build entity root transform: T(x, y, z) * Ry(yaw) * Rx(pitch) * Rz(roll) * S(scale)
        setTransformYXZ(
            rootMat, 0,
            finiteOrZero(x), finiteOrZero(y), finiteOrZero(z),
            finiteOrZero(rxOrZero(pitch)), finiteOrZero(yaw), finiteOrZero(roll),
            safeScale
        );

        boolean isRest = state.equals("REST") || state.equals("SLEEP") || state.equals("PERCH");
        boolean isGraze = state.equals("GRAZE") || state.equals("FORAGE") || state.equals("DRINK");
        boolean isAlert = state.equals("ALERT") || state.equals("CURIOUS");
        boolean isFlee = state.equals("FLEE") || state.equals("CHASE") || state.equals("SPRINT");
        boolean isHowl = state.equals("HOWL") || state.equals("CALL") || state.equals("SING");
        boolean isLeap = state.equals("LEAP") || state.equals("JUMP") || state.equals("POUNCE");
        boolean isSwim = state.equals("SWIM") || state.equals("DIVE");
        boolean isSoar = state.equals("SOAR") || state.equals("GLIDE") || state.equals("FLY") || state.equals("FLUTTER");

        boolean isCamel = species.equals("sand_strider");
        boolean isRay = species.equals("reef_ray");
        boolean isDolphin = species.equals("tide_dolphin");
        boolean isSwan = species.equals("tarn_swan");
        boolean isCrane = species.equals("sunbill_crane");
        boolean isLeopard = species.equals("frost_leopard");
        boolean isOxOrBoar = species.equals("heather_ox") || species.equals("moss_boar");

        float moveAmt = isRest ? 0.0f : clamp(safeSpeed, 0.0f, 1.8f);
        float breath = (float) Math.sin(safeAge * 1.9f);
        float slowSway = (float) Math.sin(safeAge * 1.15f);
        float earFlick = (float) Math.pow(Math.max(0.0, Math.sin(safeAge * (1.7f + safeStorm * 1.9f))), 10.0);

        for (int i = 0; i < count; i++) {
            FaunaPartDef part = model.part(i);
            animDelta[0] = 0.0f;
            animDelta[1] = 0.0f;
            animDelta[2] = 0.0f;
            animDelta[3] = 0.0f;
            animDelta[4] = 0.0f;
            animDelta[5] = 0.0f;

            computeChannelDelta(
                part.animChannel(),
                loco, state,
                isRest, isGraze, isAlert, isFlee, isHowl, isLeap, isSwim, isSoar,
                isCamel, isRay, isDolphin, isSwan, isCrane, isLeopard, isOxOrBoar,
                safePhase, moveAmt, safeAge, breath, slowSway, earFlick,
                safeLookYaw, safeLookPitch, safeStorm,
                animDelta
            );

            setTransformYXZ(
                localMat, 0,
                part.pivotX() + animDelta[0],
                part.pivotY() + animDelta[1],
                part.pivotZ() + animDelta[2],
                part.baseRotX() + animDelta[3],
                part.baseRotY() + animDelta[4],
                part.baseRotZ() + animDelta[5],
                1.0f
            );

            int outOff = i * MATRIX_FLOATS;
            int parent = part.parentIndex();
            if (parent < 0) {
                multiply(rootMat, 0, localMat, 0, outMatrices, outOff);
            } else {
                multiply(outMatrices, parent * MATRIX_FLOATS, localMat, 0, outMatrices, outOff);
            }

            // Guarantee strictly finite output matrices
            for (int k = 0; k < MATRIX_FLOATS; k++) {
                if (!Float.isFinite(outMatrices[outOff + k])) {
                    setIdentity(outMatrices, outOff);
                    break;
                }
            }
        }
    }

    private void computeChannelDelta(
        FaunaAnimChannel channel,
        String loco, String state,
        boolean isRest, boolean isGraze, boolean isAlert, boolean isFlee,
        boolean isHowl, boolean isLeap, boolean isSwim, boolean isSoar,
        boolean isCamel, boolean isRay, boolean isDolphin, boolean isSwan, boolean isCrane,
        boolean isLeopard, boolean isOxOrBoar,
        float phase, float moveAmt, float age, float breath, float slowSway, float earFlick,
        float lookYaw, float lookPitch, float storm,
        float[] out
    ) {
        if (channel == FaunaAnimChannel.NONE) {
            return;
        }

        // Dispatch locomotion families cleanly
        if (loco.equals("FLYER") || loco.equals("GLIDER")) {
            animateAvian(channel, loco.equals("GLIDER"), isRest, isAlert, isFlee, isSoar,
                phase, moveAmt, age, breath, slowSway, lookYaw, lookPitch, storm, out);
            return;
        }
        if (loco.equals("FLUTTERER")) {
            animateFlutterer(channel, isRest, isFlee, isSoar, phase, moveAmt, age, breath, storm, out);
            return;
        }
        if (loco.equals("SWIMMER")) {
            animateSwimmer(channel, isRay, isDolphin, isLeap, isFlee, phase, moveAmt, age, breath, out);
            return;
        }
        if (loco.equals("AMPHIBIOUS_FLYER")) {
            animateAmphibiousFlyer(channel, isSwan, isCrane, isSwim, isSoar, isRest, isGraze, isAlert, isFlee, isHowl,
                phase, moveAmt, age, breath, slowSway, lookYaw, lookPitch, storm, out);
            return;
        }
        if (loco.equals("CRAB_SCUTTLER")) {
            animateCrab(channel, isRest, isAlert, isFlee, phase, moveAmt, age, breath, out);
            return;
        }
        if (loco.equals("HOPPER")) {
            animateHopper(channel, isRest, isGraze, isAlert, isFlee, isLeap,
                phase, moveAmt, age, breath, earFlick, lookYaw, lookPitch, storm, out);
            return;
        }

        // Default: TERRESTRIAL quadruped / biped
        animateTerrestrial(channel, isRest, isGraze, isAlert, isFlee, isHowl, isLeap,
            isCamel, isLeopard, isOxOrBoar,
            phase, moveAmt, age, breath, slowSway, earFlick, lookYaw, lookPitch, storm, out);
    }

    private void animateTerrestrial(
        FaunaAnimChannel ch,
        boolean isRest, boolean isGraze, boolean isAlert, boolean isFlee, boolean isHowl, boolean isLeap,
        boolean isCamel, boolean isLeopard, boolean isOxOrBoar,
        float phase, float moveAmt, float age, float breath, float slowSway, float earFlick,
        float lookYaw, float lookPitch, float storm,
        float[] out
    ) {
        float gaitAmp = (isOxOrBoar ? 0.36f : (isCamel ? 0.44f : 0.56f)) * Math.min(moveAmt, 1.35f);
        float s0 = (float) Math.sin(phase);
        float sOpp = -s0;
        float s2 = (float) Math.sin(phase * 2.0f);

        switch (ch) {
            case BODY -> {
                if (isRest) {
                    out[1] -= 0.14f - breath * 0.012f;
                    out[3] += 0.04f + breath * 0.015f;
                } else {
                    float bob = Math.abs(s0) * (isOxOrBoar ? 0.025f : 0.042f) * Math.min(moveAmt, 1.2f);
                    out[1] += bob + breath * 0.008f;
                    if (isLeap) {
                        out[3] += -0.22f + s0 * 0.18f;
                    } else if (isHowl) {
                        out[3] -= 0.10f;
                    } else if (isGraze) {
                        out[3] += 0.08f;
                    } else {
                        out[3] += s2 * 0.030f * Math.min(moveAmt, 1.0f) + storm * 0.04f;
                    }
                    if (isCamel) {
                        out[5] += s0 * 0.045f * Math.min(moveAmt, 1.0f);
                    }
                }
            }
            case HUMP_OR_CREST -> {
                out[5] += s0 * (isCamel ? 0.06f : 0.025f) * Math.min(moveAmt, 1.0f);
                out[3] += breath * 0.015f;
            }
            case NECK -> {
                if (isGraze) {
                    out[3] += 0.58f + (float) Math.sin(age * 3.4f) * 0.06f;
                } else if (isHowl) {
                    out[3] -= 0.34f;
                } else if (isRest) {
                    out[3] += 0.24f;
                    out[4] += 0.18f;
                } else {
                    out[3] += (isCamel ? s0 : s2) * 0.065f * Math.min(moveAmt, 1.0f) + storm * 0.08f + lookPitch * 0.35f;
                    out[4] += lookYaw * 0.35f + slowSway * (isAlert ? 0.02f : 0.04f);
                    if (isCamel) {
                        out[5] += s0 * 0.04f * Math.min(moveAmt, 1.0f);
                    }
                }
            }
            case HEAD -> {
                if (isGraze) {
                    out[3] += 0.32f + (float) Math.sin(age * 5.2f) * 0.08f;
                    out[4] += (float) Math.sin(age * 1.6f) * 0.12f;
                } else if (isHowl) {
                    out[3] -= 0.52f + (float) Math.sin(age * 6.5f) * 0.03f;
                    out[4] += (float) Math.sin(age * 1.8f) * 0.05f;
                } else if (isRest) {
                    out[3] += 0.22f + breath * 0.02f;
                    out[4] += 0.22f;
                    out[5] += 0.08f;
                } else if (isAlert) {
                    out[3] += -0.10f + lookPitch * 0.75f;
                    out[4] += lookYaw * 0.85f;
                    out[5] += storm * 0.04f;
                } else {
                    out[3] += s2 * 0.055f * Math.min(moveAmt, 1.0f) + lookPitch * 0.6f + storm * 0.10f;
                    out[4] += lookYaw * 0.65f + slowSway * 0.07f;
                }
            }
            case JAW -> {
                if (isHowl) {
                    out[3] += 0.36f + (float) Math.sin(age * 9.0f) * 0.04f;
                } else if (isFlee || isAlert) {
                    out[3] += 0.08f;
                } else {
                    out[3] += Math.max(0.0f, breath) * 0.03f;
                }
            }
            case EAR_L, EAR_R -> {
                float sign = (ch == FaunaAnimChannel.EAR_L) ? 1.0f : -1.0f;
                if (isFlee || storm > 0.4f) {
                    out[3] += -0.30f - storm * 0.22f;
                    out[5] += sign * 0.16f;
                } else if (isAlert) {
                    out[3] += 0.18f;
                    out[5] += sign * -0.06f;
                } else {
                    out[5] += sign * earFlick * 0.18f;
                    out[3] += earFlick * 0.12f;
                }
            }
            case ANTLER -> {
                // Antlers inherit head transform; tiny sway gives springy life only when moving fast
                out[3] += s2 * 0.01f * Math.min(moveAmt, 1.0f);
            }
            case LEG_FL -> out[3] += isRest ? 1.15f : (isLeap ? -0.82f : (isCamel ? s0 : s0) * gaitAmp);
            case LEG_FR -> out[3] += isRest ? 1.15f : (isLeap ? -0.78f : (isCamel ? sOpp : sOpp) * gaitAmp);
            // Camels pace (same-side pair moves together); other quadrupeds use 4-beat diagonal trot!
            case LEG_BL -> out[3] += isRest ? -1.10f : (isLeap ? 0.90f : (isCamel ? s0 : sOpp) * gaitAmp);
            case LEG_BR -> out[3] += isRest ? -1.10f : (isLeap ? 0.86f : (isCamel ? sOpp : s0) * gaitAmp);
            case TAIL_BASE -> {
                if (isRest) {
                    out[4] += 0.35f + slowSway * 0.08f;
                    out[3] += -0.18f;
                } else {
                    float wagFreq = isAlert ? 4.5f : (isFlee ? 6.0f : 2.1f);
                    out[4] += (float) Math.sin(age * wagFreq) * (isLeopard ? 0.26f : 0.20f)
                        + s0 * 0.14f * Math.min(moveAmt, 1.0f);
                    out[3] += (isAlert ? -0.18f : (isFlee ? 0.15f : 0.0f)) + storm * 0.18f;
                }
            }
            case TAIL_TIP -> {
                float wagLag = (float) Math.sin(age * (isAlert ? 4.5f : 2.1f) - 0.65f);
                out[4] += wagLag * (isLeopard ? 0.34f : 0.22f);
                out[3] += (isLeopard ? (float) Math.sin(age * 1.8f) * 0.16f : 0.0f) + s2 * 0.08f * Math.min(moveAmt, 1.0f);
            }
            default -> {}
        }
    }

    private void animateHopper(
        FaunaAnimChannel ch,
        boolean isRest, boolean isGraze, boolean isAlert, boolean isFlee, boolean isLeap,
        float phase, float moveAmt, float age, float breath, float earFlick,
        float lookYaw, float lookPitch, float storm,
        float[] out
    ) {
        float s = (float) Math.sin(phase);
        float c = (float) Math.cos(phase);
        float hopActive = (isLeap || moveAmt > 0.15f) ? Math.min(Math.max(moveAmt, isLeap ? 1.0f : 0.0f), 1.4f) : 0.0f;

        switch (ch) {
            case BODY -> {
                if (isRest) {
                    out[1] -= 0.06f - breath * 0.01f;
                } else if (hopActive > 0.0f) {
                    out[1] += Math.max(0.0f, s) * 0.22f * hopActive;
                    out[3] += -c * 0.26f * hopActive;
                } else if (isAlert) {
                    out[3] -= 0.18f;
                    out[1] += 0.04f;
                }
            }
            case HEAD -> {
                if (isGraze) {
                    out[3] += 0.42f + (float) Math.sin(age * 6.5f) * 0.08f;
                } else if (isAlert) {
                    out[3] -= 0.12f;
                    out[4] += lookYaw * 0.9f;
                    out[3] += lookPitch * 0.6f;
                } else if (isRest) {
                    out[3] += 0.14f;
                } else {
                    out[3] += (float) Math.sin(age * 4.5f) * 0.04f + lookPitch * 0.5f;
                    out[4] += lookYaw * 0.65f;
                }
            }
            case EAR_L, EAR_R -> {
                float sign = (ch == FaunaAnimChannel.EAR_L) ? 1.0f : -1.0f;
                if (isFlee) {
                    // Ears swept sleekly backward while sprinting
                    out[3] -= 0.88f;
                    out[5] += sign * 0.18f;
                } else if (isRest) {
                    out[3] -= 0.55f;
                    out[5] += sign * 0.25f;
                } else if (isAlert) {
                    out[3] += 0.16f + earFlick * 0.14f;
                    out[5] += sign * (-0.06f + earFlick * 0.10f);
                } else {
                    out[3] -= storm * 0.35f;
                    out[5] += sign * earFlick * 0.22f;
                }
            }
            case LEG_FL, LEG_FR -> {
                if (isRest) {
                    out[3] += 0.85f;
                } else if (hopActive > 0.0f) {
                    // Front legs reach forward before landing and tuck in midair
                    out[3] += (-0.55f + c * 0.48f) * hopActive;
                }
            }
            case LEG_BL, LEG_BR -> {
                if (isRest) {
                    out[3] -= 0.55f;
                } else if (hopActive > 0.0f) {
                    // Synchronized powerful back kick!
                    out[3] += (0.55f + s * 0.68f) * hopActive;
                }
            }
            case TAIL_BASE -> {
                out[3] += (float) Math.sin(age * 6.0f) * 0.08f + s * 0.18f * hopActive;
            }
            default -> {}
        }
    }

    private void animateCrab(
        FaunaAnimChannel ch,
        boolean isRest, boolean isAlert, boolean isFlee,
        float phase, float moveAmt, float age, float breath,
        float[] out
    ) {
        float scuttle = isRest ? 0.0f : Math.min(moveAmt, 1.4f);
        float wA = (float) Math.sin(phase) * 0.38f * scuttle;
        float wB = -wA;

        switch (ch) {
            case BODY -> {
                if (isRest) {
                    out[1] -= 0.04f - breath * 0.005f;
                } else {
                    out[1] += Math.abs((float) Math.sin(phase * 2.0f)) * 0.025f * scuttle;
                    out[5] += (float) Math.sin(phase) * 0.05f * scuttle;
                }
            }
            // Alternating tripod scuttle across 3 legs per side
            case LEG_FL -> out[5] += wA;
            case LEG_MR -> out[5] += wA;
            case LEG_BL -> out[5] += wA;
            case LEG_FR -> out[5] += wB;
            case LEG_ML -> out[5] += wB;
            case LEG_BR -> out[5] += wB;
            case CLAW_L, CLAW_R -> {
                float sign = (ch == FaunaAnimChannel.CLAW_L) ? 1.0f : -1.0f;
                if (isAlert || isFlee) {
                    // Bold defensive claw-wave raised high!
                    out[3] -= 0.58f + (float) Math.sin(age * 5.8f + sign * 0.8f) * 0.18f;
                    out[5] += sign * (0.28f + (float) Math.sin(age * 4.2f) * 0.12f);
                } else if (isRest) {
                    out[3] += 0.16f;
                    out[5] -= sign * 0.14f;
                } else {
                    out[3] += (float) Math.sin(age * 2.2f + sign) * 0.10f;
                    out[5] += sign * (0.06f + (float) Math.sin(phase) * 0.08f * scuttle);
                }
            }
            case HEAD -> {
                // Eye stalks gently bob
                out[3] += breath * 0.04f + (isAlert ? -0.10f : 0.0f);
            }
            default -> {}
        }
    }

    private void animateAvian(
        FaunaAnimChannel ch, boolean isGlider,
        boolean isRest, boolean isAlert, boolean isFlee, boolean isSoar,
        float phase, float moveAmt, float age, float breath, float slowSway,
        float lookYaw, float lookPitch, float storm,
        float[] out
    ) {
        boolean airborne = isSoar || isFlee || moveAmt > 0.25f;
        float flapAmp = !airborne ? 0.0f : (isGlider && isSoar && !isFlee ? 0.14f : (isFlee ? 0.88f : 0.68f));
        float innerWave = (float) Math.sin(phase);
        // Delayed outer wingtip whip lag
        float tipWave = (float) Math.sin(phase - 0.55f);

        switch (ch) {
            case BODY -> {
                if (airborne) {
                    out[1] += -innerWave * flapAmp * 0.085f;
                    out[3] += (isFlee ? 0.12f : 0.04f) + innerWave * flapAmp * 0.05f;
                    if (isGlider && isSoar) {
                        out[5] += (float) Math.sin(age * 0.85f) * 0.16f;
                    }
                } else {
                    out[1] += breath * 0.008f;
                }
            }
            case WING_L, WING_R -> {
                float sign = (ch == FaunaAnimChannel.WING_L) ? 1.0f : -1.0f;
                if (!airborne) {
                    // Folded cleanly against flanks when perched/resting
                    out[5] += sign * -0.92f;
                    out[3] += -0.18f;
                } else if (isGlider && isSoar && !isFlee) {
                    out[5] += sign * (0.10f + innerWave * flapAmp);
                } else {
                    out[5] += sign * (0.08f + innerWave * flapAmp);
                }
            }
            case WING_TIP_L, WING_TIP_R -> {
                float sign = (ch == FaunaAnimChannel.WING_TIP_L) ? 1.0f : -1.0f;
                if (!airborne) {
                    out[5] += sign * -0.25f;
                    out[4] += sign * -0.16f;
                } else {
                    out[5] += sign * (tipWave * flapAmp * 0.72f);
                    out[3] += Math.max(0.0f, -tipWave) * 0.10f;
                }
            }
            case HEAD -> {
                out[4] += lookYaw * 0.85f + (isAlert ? 0.0f : slowSway * 0.08f);
                out[3] += lookPitch * 0.6f + (isRest ? 0.18f : (isAlert ? -0.08f : 0.0f)) + storm * 0.06f;
            }
            case TAIL_BASE, TAIL_TIP -> {
                out[3] += airborne ? (0.06f + tipWave * 0.08f) : breath * 0.03f;
                out[4] += airborne ? (float) Math.sin(age * 1.4f) * 0.05f : 0.0f;
            }
            case LEG_FL, LEG_FR, LEG_BL, LEG_BR -> {
                out[3] += airborne ? 0.78f : 0.0f;
            }
            default -> {}
        }
    }

    private void animateFlutterer(
        FaunaAnimChannel ch,
        boolean isRest, boolean isFlee, boolean isSoar,
        float phase, float moveAmt, float age, float breath, float storm,
        float[] out
    ) {
        boolean flying = !isRest && (isSoar || isFlee || moveAmt > 0.05f);
        float amp = isFlee ? 1.05f : 0.82f;
        float fore = (float) Math.sin(phase);
        float hind = (float) Math.sin(phase - 0.58f);
        float fig8 = (float) Math.sin(phase * 2.0f) * 0.16f;

        switch (ch) {
            case BODY -> {
                if (flying) {
                    out[1] += -fore * 0.075f;
                    out[3] += -0.18f + fig8 * 0.55f;
                    out[5] += (float) Math.sin(age * 2.8f) * 0.08f;
                } else {
                    out[3] += breath * 0.04f;
                }
            }
            case WING_L, WING_R -> {
                float sign = (ch == FaunaAnimChannel.WING_L) ? 1.0f : -1.0f;
                if (!flying) {
                    out[5] += sign * (0.48f + (float) Math.sin(age * 1.4f) * 0.06f);
                } else {
                    out[5] += sign * (fore * amp + 0.06f);
                    out[4] += sign * fig8;
                }
            }
            case WING_TIP_L, WING_TIP_R -> {
                float sign = (ch == FaunaAnimChannel.WING_TIP_L) ? 1.0f : -1.0f;
                if (!flying) {
                    out[5] += sign * 0.12f;
                } else {
                    out[5] += sign * (hind * amp * 0.65f);
                    out[3] += hind * 0.12f;
                }
            }
            case EAR_L, EAR_R -> {
                // Feathery antennae twitch delicately
                float sign = (ch == FaunaAnimChannel.EAR_L) ? 1.0f : -1.0f;
                out[3] += (float) Math.sin(age * 7.5f + sign) * 0.09f + storm * 0.14f;
            }
            case TAIL_BASE -> {
                out[3] += flying ? (hind * 0.14f) : breath * 0.04f;
            }
            default -> {}
        }
    }

    private void animateSwimmer(
        FaunaAnimChannel ch,
        boolean isRay, boolean isDolphin, boolean isLeap, boolean isFlee,
        float phase, float moveAmt, float age, float breath,
        float[] out
    ) {
        float swimAmt = clamp(Math.max(moveAmt, 0.35f), 0.35f, 1.5f);
        float wave = (float) Math.sin(phase);
        float waveLag = (float) Math.sin(phase - 0.85f);

        if (isRay) {
            switch (ch) {
                case BODY -> {
                    out[1] += -wave * 0.055f * swimAmt;
                    out[3] += (float) Math.cos(phase) * 0.05f * swimAmt;
                }
                case WING_L, WING_R, FIN_L, FIN_R -> {
                    float sign = (ch == FaunaAnimChannel.WING_L || ch == FaunaAnimChannel.FIN_L) ? 1.0f : -1.0f;
                    out[5] += sign * (wave * 0.42f * swimAmt);
                }
                case WING_TIP_L, WING_TIP_R -> {
                    float sign = (ch == FaunaAnimChannel.WING_TIP_L) ? 1.0f : -1.0f;
                    out[5] += sign * (waveLag * 0.56f * swimAmt);
                }
                case TAIL_BASE -> out[4] += (float) Math.sin(phase * 0.7f) * 0.14f;
                case TAIL_TIP -> out[4] += (float) Math.sin(phase * 0.7f - 0.75f) * 0.22f;
                default -> {}
            }
            return;
        }

        // Dolphin / cetacean vertical undulation!
        float amp = isFlee ? 0.52f : 0.36f;
        switch (ch) {
            case BODY -> {
                if (isLeap) {
                    out[3] += -0.45f * (float) Math.cos(phase * 0.5f);
                    out[1] += 0.12f * Math.abs(wave);
                } else {
                    out[1] += wave * 0.05f * swimAmt;
                    out[3] += (float) Math.cos(phase) * 0.085f * swimAmt;
                }
            }
            case HEAD -> out[3] += -wave * 0.10f * swimAmt;
            case TAIL_BASE -> out[3] += wave * amp * swimAmt;
            case TAIL_TIP -> out[3] += waveLag * (amp * 1.15f) * swimAmt;
            case FIN_L, FIN_R -> {
                float sign = (ch == FaunaAnimChannel.FIN_L) ? 1.0f : -1.0f;
                out[5] += sign * (0.10f + wave * 0.08f);
                out[3] += wave * 0.08f;
            }
            case FIN_DORSAL -> out[5] += (float) Math.sin(age * 1.2f) * 0.02f;
            default -> {}
        }
    }

    private void animateAmphibiousFlyer(
        FaunaAnimChannel ch,
        boolean isSwan, boolean isCrane,
        boolean isSwim, boolean isSoar, boolean isRest, boolean isGraze,
        boolean isAlert, boolean isFlee, boolean isHowl,
        float phase, float moveAmt, float age, float breath, float slowSway,
        float lookYaw, float lookPitch, float storm,
        float[] out
    ) {
        if (isSoar) {
            animateAvian(ch, false, false, isAlert, isFlee, true, phase, moveAmt, age, breath, slowSway, lookYaw, lookPitch, storm, out);
            if (ch == FaunaAnimChannel.NECK) {
                // Graceful outstretched flying neck for crane & swan
                out[3] += isCrane ? 0.55f : 0.42f;
            }
            return;
        }

        float gaitAmp = 0.44f * Math.min(moveAmt, 1.3f);
        float s = (float) Math.sin(phase);

        switch (ch) {
            case BODY -> {
                if (isSwim) {
                    out[1] += (float) Math.sin(age * 2.1f) * 0.028f;
                    out[5] += (float) Math.sin(age * 1.35f) * 0.045f;
                    out[3] += (float) Math.cos(age * 1.6f) * 0.025f;
                } else if (isRest) {
                    out[1] -= 0.12f;
                } else {
                    out[1] += Math.abs(s) * 0.03f * Math.min(moveAmt, 1.0f);
                }
            }
            case NECK -> {
                if (isGraze) {
                    out[3] += 0.65f + (float) Math.sin(age * 3.0f) * 0.07f;
                } else if (isHowl) {
                    out[3] -= 0.25f;
                } else if (isSwim && isSwan) {
                    out[3] += (float) Math.sin(age * 1.6f) * 0.07f + lookPitch * 0.25f;
                    out[4] += lookYaw * 0.40f + slowSway * 0.06f;
                } else {
                    out[3] += s * 0.06f * Math.min(moveAmt, 1.0f) + lookPitch * 0.3f;
                    out[4] += lookYaw * 0.35f;
                }
            }
            case HEAD -> {
                if (isGraze) {
                    out[3] += 0.34f;
                } else if (isHowl) {
                    out[3] -= 0.45f;
                } else if (isRest) {
                    out[3] += 0.25f;
                    out[4] += 0.55f;
                } else {
                    out[4] += lookYaw * 0.8f + slowSway * 0.05f;
                    out[3] += lookPitch * 0.55f;
                }
            }
            case WING_L, WING_R -> {
                float sign = (ch == FaunaAnimChannel.WING_L) ? 1.0f : -1.0f;
                // Softly arched tucked wings above back on water / land (never dip below ground)
                out[5] += sign * (isSwan ? (0.32f + breath * 0.03f) : (-0.28f + breath * 0.02f));
                out[4] += sign * (isSwan ? 0.42f : 0.30f);
                out[3] += isSwan ? 0.12f : -0.10f;
            }
            case WING_TIP_L, WING_TIP_R -> {
                float sign = (ch == FaunaAnimChannel.WING_TIP_L) ? 1.0f : -1.0f;
                out[5] += sign * (isSwan ? -0.18f : -0.10f);
                out[4] += sign * (isSwan ? 0.35f : 0.20f);
            }
            case LEG_BL, LEG_FL -> {
                out[3] += isSwim ? (0.85f + s * 0.32f * Math.max(moveAmt, 0.25f)) : (isRest ? 0.95f : s * gaitAmp);
            }
            case LEG_BR, LEG_FR -> {
                out[3] += isSwim ? (0.85f - s * 0.32f * Math.max(moveAmt, 0.25f)) : (isRest ? 0.95f : -s * gaitAmp);
            }
            case TAIL_BASE -> out[3] += (isSwim ? 0.05f : 0.0f) + breath * 0.03f;
            default -> {}
        }
    }

    // ---- Column-major 4x4 matrix math helpers (zero allocation) ----

    public static void setIdentity(float[] m, int off) {
        m[off] = 1f;     m[off + 1] = 0f;  m[off + 2] = 0f;  m[off + 3] = 0f;
        m[off + 4] = 0f; m[off + 5] = 1f;  m[off + 6] = 0f;  m[off + 7] = 0f;
        m[off + 8] = 0f; m[off + 9] = 0f;  m[off + 10] = 1f; m[off + 11] = 0f;
        m[off + 12] = 0f; m[off + 13] = 0f; m[off + 14] = 0f; m[off + 15] = 1f;
    }

    /** Writes {@code T(tx, ty, tz) * Ry(ry) * Rx(rx) * Rz(rz) * S(scale)} in column-major order. */
    public static void setTransformYXZ(
        float[] m, int off,
        float tx, float ty, float tz,
        float rx, float ry, float rz,
        float scale
    ) {
        float cx = (float) Math.cos(rx), sx = (float) Math.sin(rx);
        float cy = (float) Math.cos(ry), sy = (float) Math.sin(ry);
        float cz = (float) Math.cos(rz), sz = (float) Math.sin(rz);

        // Column 0
        m[off]      = (cy * cz + sy * sx * sz) * scale;
        m[off + 1]  = (cx * sz) * scale;
        m[off + 2]  = (-sy * cz + cy * sx * sz) * scale;
        m[off + 3]  = 0.0f;

        // Column 1
        m[off + 4]  = (-cy * sz + sy * sx * cz) * scale;
        m[off + 5]  = (cx * cz) * scale;
        m[off + 6]  = (sy * sz + cy * sx * cz) * scale;
        m[off + 7]  = 0.0f;

        // Column 2
        m[off + 8]  = (sy * cx) * scale;
        m[off + 9]  = (-sx) * scale;
        m[off + 10] = (cy * cx) * scale;
        m[off + 11] = 0.0f;

        // Column 3 (translation)
        m[off + 12] = tx;
        m[off + 13] = ty;
        m[off + 14] = tz;
        m[off + 15] = 1.0f;
    }

    /** Computes {@code out = a * b} for column-major 4x4 matrices. {@code out} must not alias {@code a} or {@code b}. */
    public static void multiply(float[] a, int aOff, float[] b, int bOff, float[] out, int outOff) {
        for (int col = 0; col < 4; col++) {
            int bc = bOff + col * 4;
            float b0 = b[bc];
            float b1 = b[bc + 1];
            float b2 = b[bc + 2];
            float b3 = b[bc + 3];
            int oc = outOff + col * 4;
            out[oc]     = a[aOff]     * b0 + a[aOff + 4] * b1 + a[aOff + 8]  * b2 + a[aOff + 12] * b3;
            out[oc + 1] = a[aOff + 1] * b0 + a[aOff + 5] * b1 + a[aOff + 9]  * b2 + a[aOff + 13] * b3;
            out[oc + 2] = a[aOff + 2] * b0 + a[aOff + 6] * b1 + a[aOff + 10] * b2 + a[aOff + 14] * b3;
            out[oc + 3] = a[aOff + 3] * b0 + a[aOff + 7] * b1 + a[aOff + 11] * b2 + a[aOff + 15] * b3;
        }
    }

    private static String normalizeToken(String raw, String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw.trim().toUpperCase(Locale.ROOT);
    }

    private static float rxOrZero(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float clampFinite(float v, float lo, float hi, float fallback) {
        return Float.isFinite(v) ? clamp(v, lo, hi) : fallback;
    }
}

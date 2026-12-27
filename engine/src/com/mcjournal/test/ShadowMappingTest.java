package com.mcjournal.test;

import com.mcjournal.client.AtmosphericTimeSystem;
import com.mcjournal.client.RenderingConfig;
import com.mcjournal.client.ShadowMapRenderer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Headless automated tests for Phase 2.5 M6 Directional Shadow Mapping math,
 * WorldClock day/night shadow fade, matrix stability, and texel snapping.
 */
public class ShadowMappingTest {

    public static void main(String[] args) {
        System.out.println("=== Running M6 Directional Shadow Mapping Math Tests ===");

        testResolutionClamp();
        testDayNightShadowFade();
        testMatrixStabilityAcrossFullDayCycle();
        testTexelSnappingInvariance();
        testDepthCoverageAndFocusPosition();
        testDefaultsAndToggles();

        System.out.println("All ShadowMappingTest assertions passed successfully!");
    }

    private static void testResolutionClamp() {
        assertTrue(ShadowMapRenderer.clampResolution(64) == ShadowMapRenderer.MIN_RESOLUTION,
                "Below-min shadow resolution should clamp to MIN_RESOLUTION");
        assertTrue(ShadowMapRenderer.clampResolution(1024) == 1024, "1024 resolution preserved");
        assertTrue(ShadowMapRenderer.clampResolution(2048) == 2048, "2048 resolution preserved");
        assertTrue(ShadowMapRenderer.clampResolution(4096) == 4096, "4096 resolution preserved");
        assertTrue(ShadowMapRenderer.clampResolution(16384) == ShadowMapRenderer.MAX_RESOLUTION,
                "Above-max shadow resolution should clamp to MAX_RESOLUTION");
    }

    private static void testDayNightShadowFade() {
        // Strict zero during night and below horizon (moon must NEVER cast daytime sun shadows)
        assertNear(ShadowMapRenderer.computeShadowFade(-0.90f), 0.0f, 1e-6f, "Midnight fade must be 0");
        assertNear(ShadowMapRenderer.computeShadowFade(-0.10f), 0.0f, 1e-6f, "Civil twilight below horizon must be 0");
        assertNear(ShadowMapRenderer.computeShadowFade(0.00f), 0.0f, 1e-6f, "Horizon fade must be 0");
        assertNear(ShadowMapRenderer.computeShadowFade(0.02f), 0.0f, 1e-6f, "Threshold edge must be 0");

        // Smooth partial fade during sunrise/sunset
        float midFade = ShadowMapRenderer.computeShadowFade(0.08f);
        assertTrue(midFade > 0.1f && midFade < 0.9f, "Low sun fade must smoothly interpolate: got " + midFade);

        // Full shadows during daytime
        assertNear(ShadowMapRenderer.computeShadowFade(0.14f), 1.0f, 1e-6f, "Above threshold must be 1");
        assertNear(ShadowMapRenderer.computeShadowFade(0.94f), 1.0f, 1e-6f, "High noon must be 1");

        // Verify with authoritative AtmosphericTimeSystem ticks (WorldClock semantics)
        AtmosphericTimeSystem time = new AtmosphericTimeSystem();
        time.setWorldTimeTicks(6000.0); // Noon
        time.update(0.0, true, true);
        assertNear(ShadowMapRenderer.computeShadowFade(time.getSunDir().y), 1.0f, 1e-5f, "Tick 6000 noon full shadow");

        time.setWorldTimeTicks(11700.0); // Canonical sunset
        time.update(0.0, true, true);
        float sunsetFade = ShadowMapRenderer.computeShadowFade(time.getSunDir().y);
        assertTrue(sunsetFade > 0.2f && sunsetFade < 1.0f, "Tick 11700 sunset partial shadow: " + sunsetFade);

        time.setWorldTimeTicks(18000.0); // Midnight
        time.update(0.0, true, true);
        assertNear(ShadowMapRenderer.computeShadowFade(time.getSunDir().y), 0.0f, 1e-6f, "Tick 18000 midnight zero shadow");

        time.setWorldTimeTicks(22200.0); // Canonical night shot
        time.update(0.0, true, true);
        assertNear(ShadowMapRenderer.computeShadowFade(time.getSunDir().y), 0.0f, 1e-6f, "Tick 22200 night zero shadow");
    }

    private static void testMatrixStabilityAcrossFullDayCycle() {
        AtmosphericTimeSystem time = new AtmosphericTimeSystem();
        Matrix4f view = new Matrix4f();
        Matrix4f proj = new Matrix4f();
        Matrix4f ls = new Matrix4f();
        Vector3f tmpDir = new Vector3f(), tmpUp = new Vector3f(), tmpLookXZ = new Vector3f();
        Vector4f tmpFocus = new Vector4f();
        Vector3f camPos = new Vector3f(1250.5f, 72.0f, 1250.5f);
        Vector3f look = new Vector3f(0.5f, -0.1f, -0.86f).normalize();

        for (int tick = 0; tick < 24000; tick += 150) {
            time.setWorldTimeTicks(tick);
            time.update(0.0, true, true);
            ShadowMapRenderer.computeLightSpaceMatrices(
                    time.getSunDir(), camPos, look, 72.0f, 2048,
                    view, proj, ls, tmpDir, tmpUp, tmpLookXZ, tmpFocus
            );
            assertFinite(ls, "lightSpaceMatrix must be finite at tick " + tick);
            // Ensure matrix is non-degenerate (determinant > 0)
            float det = Math.abs(ls.determinant());
            assertTrue(det > 1e-9f, "lightSpaceMatrix degenerate at tick " + tick + ", det=" + det);
        }
    }

    private static void testTexelSnappingInvariance() {
        Matrix4f viewA = new Matrix4f(), projA = new Matrix4f(), lsA = new Matrix4f();
        Matrix4f viewB = new Matrix4f(), projB = new Matrix4f(), lsB = new Matrix4f();
        Vector3f tmpDir = new Vector3f(), tmpUp = new Vector3f(), tmpLookXZ = new Vector3f();
        Vector4f tmpFocus = new Vector4f();

        Vector3f sunDir = new Vector3f(0.3f, 0.85f, 0.4f).normalize();
        Vector3f look = new Vector3f(0.0f, 0.0f, -1.0f);
        float halfExtent = 72.0f;
        int res = 2048;
        float texelWorld = (2.0f * halfExtent) / res;

        // Moving camera by a tiny fraction of a texel (< 10% of texelWorld) should keep a world point
        // on the exact same shadow texel center when focus stays inside the same snapped cell.
        Vector3f camA = new Vector3f(1000.01f, 70.01f, 1000.01f);
        Vector3f camB = new Vector3f(camA.x + texelWorld * 0.08f, camA.y, camA.z + texelWorld * 0.05f);

        ShadowMapRenderer.computeLightSpaceMatrices(sunDir, camA, look, halfExtent, res, viewA, projA, lsA, tmpDir, tmpUp, tmpLookXZ, tmpFocus);
        ShadowMapRenderer.computeLightSpaceMatrices(sunDir, camB, look, halfExtent, res, viewB, projB, lsB, tmpDir, tmpUp, tmpLookXZ, tmpFocus);

        Vector4f testPtA = new Vector4f(1010.0f, 65.0f, 990.0f, 1.0f).mul(lsA);
        Vector4f testPtB = new Vector4f(1010.0f, 65.0f, 990.0f, 1.0f).mul(lsB);
        float uDelta = Math.abs((testPtA.x * 0.5f + 0.5f) - (testPtB.x * 0.5f + 0.5f)) * res;
        float vDelta = Math.abs((testPtA.y * 0.5f + 0.5f) - (testPtB.y * 0.5f + 0.5f)) * res;

        // Either 0 texels (same cell) or exact integer 1.0 texel step (never fractional swimming)
        assertTrue(Math.abs(uDelta - Math.round(uDelta)) < 1e-3f, "Sub-texel X drift detected: " + uDelta);
        assertTrue(Math.abs(vDelta - Math.round(vDelta)) < 1e-3f, "Sub-texel Y drift detected: " + vDelta);
    }

    private static void testDepthCoverageAndFocusPosition() {
        Matrix4f view = new Matrix4f(), proj = new Matrix4f(), ls = new Matrix4f();
        Vector3f tmpDir = new Vector3f(), tmpUp = new Vector3f(), tmpLookXZ = new Vector3f();
        Vector4f tmpFocus = new Vector4f();

        Vector3f sunDir = new Vector3f(0.0f, 0.94f, 0.34f).normalize();
        Vector3f camPos = new Vector3f(1250.0f, 70.0f, 1250.0f);
        Vector3f look = new Vector3f(0.0f, 0.0f, -1.0f);

        ShadowMapRenderer.computeLightSpaceMatrices(sunDir, camPos, look, 72.0f, 2048, view, proj, ls, tmpDir, tmpUp, tmpLookXZ, tmpFocus);

        // Camera itself must sit comfortably inside NDC [-1, 1] cube
        Vector4f camClip = new Vector4f(camPos.x, camPos.y, camPos.z, 1.0f).mul(ls);
        assertTrue(Math.abs(camClip.x) < 0.9f && Math.abs(camClip.y) < 0.9f && Math.abs(camClip.z) < 0.5f,
                "Camera should sit inside shadow frustum: " + camClip);

        // A mountain peak 180 blocks directly toward the sun must still sit inside depth range [-1, 1]
        Vector3f sunPeak = new Vector3f(camPos).fma(180.0f, sunDir);
        Vector4f peakClip = new Vector4f(sunPeak.x, sunPeak.y, sunPeak.z, 1.0f).mul(ls);
        assertTrue(peakClip.z >= -1.0f && peakClip.z <= 1.0f,
                "Sun-side caster 180 blocks away must not clip near plane: z=" + peakClip.z);

        // Higher along +sunDir must produce SMALLER NDC depth than lower along -sunDir
        Vector3f highPt = new Vector3f(camPos).fma(10.0f, sunDir);
        Vector3f lowPt = new Vector3f(camPos).fma(-10.0f, sunDir);
        float highZ = new Vector4f(highPt.x, highPt.y, highPt.z, 1.0f).mul(ls).z;
        float lowZ = new Vector4f(lowPt.x, lowPt.y, lowPt.z, 1.0f).mul(ls).z;
        assertTrue(highZ < lowZ, "Point closer to sun must have smaller shadow depth (" + highZ + " vs " + lowZ + ")");
    }

    private static void testDefaultsAndToggles() {
        assertTrue(RenderingConfig.m6ShadowsEnabled, "M6 shadows should default enabled");
        assertTrue(RenderingConfig.m6ShadowResolution >= 1024 && RenderingConfig.m6ShadowResolution <= 4096,
                "Default shadow resolution should be sensible: " + RenderingConfig.m6ShadowResolution);
        assertTrue(RenderingConfig.m6ShadowDistance >= 32.0f && RenderingConfig.m6ShadowDistance <= 128.0f,
                "Default shadow distance should be balanced: " + RenderingConfig.m6ShadowDistance);
        assertTrue(RenderingConfig.m6ShadowStrength > 0.0f && RenderingConfig.m6ShadowStrength <= 1.0f,
                "Default shadow strength must be in (0, 1]: " + RenderingConfig.m6ShadowStrength);
    }

    private static void assertFinite(Matrix4f m, String msg) {
        float[] a = new float[16];
        m.get(a);
        for (int i = 0; i < 16; i++) {
            if (!Float.isFinite(a[i])) {
                throw new AssertionError(msg + " (index " + i + "=" + a[i] + ")");
            }
        }
    }

    private static void assertNear(float actual, float expected, float eps, String msg) {
        if (Math.abs(actual - expected) > eps) {
            throw new AssertionError(msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }
}

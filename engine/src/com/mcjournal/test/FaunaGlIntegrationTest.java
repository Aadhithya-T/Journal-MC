package com.mcjournal.test;

import com.mcjournal.client.Camera;
import com.mcjournal.client.FrustumCuller;
import com.mcjournal.client.fauna.FaunaRenderer;
import com.mcjournal.world.fauna.FaunaEntity;
import com.mcjournal.world.fauna.FaunaRegistry;
import com.mcjournal.world.fauna.FaunaSpecies;
import com.mcjournal.world.fauna.FaunaState;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Live OpenGL 3.3 Core integration test suite for {@link FaunaRenderer}.
 *
 * <p>Uses a hidden 640x480 GLFW window to verify shader compilation, rendering all 20
 * species across multiple behavioral states, contact shadows ON/OFF, exact caller GL state
 * capture &amp; restoration, partialTick interpolation, frustum culling, and 3x idempotent cleanup.</p>
 */
public class FaunaGlIntegrationTest {

    private static final int WIDTH = 640;
    private static final int HEIGHT = 480;
    private static long window = NULL;

    public static void main(String[] args) {
        System.out.println("=================================================================");
        System.out.println("   RUNNING FAUNA OPENGL 3.3 INTEGRATION TEST SUITE               ");
        System.out.println("=================================================================");

        initGLContext();
        FaunaRenderer renderer = new FaunaRenderer();
        try {
            System.out.printf("GL Context: vendor='%s' renderer='%s' version='%s'%n",
                    glGetString(GL_VENDOR), glGetString(GL_RENDERER), glGetString(GL_VERSION));
            clearGlErrors();

            renderer.init();
            check(renderer.isInitialized(), "FaunaRenderer must report isInitialized() == true after init()");
            assertNoGlError("renderer.init()");

            List<FaunaEntity> all20 = createAll20EntitiesInFrontOfCamera();
            Camera camera = createTestCamera();
            FrustumCuller frustum = new FrustumCuller();
            frustum.update(camera.getProjectionMatrix(), camera.getViewMatrix());

            testRenderAll20WithAndWithoutShadows(renderer, all20, camera, frustum);
            testCallerGlStateRestoration(renderer, all20, camera, frustum);
            testPartialTickAndFrustumCulling(renderer, camera, frustum);
            testMissingModelFallbackSkipsSafely(renderer, camera, frustum);
            testTranslucentAndOpaqueSeparation(renderer, camera, frustum);
            testMaxPopulationAndBatchOverflow(renderer, camera, frustum);
            testTripleIdempotentCleanup(renderer);

            System.out.println(">>> ALL FAUNA OPENGL 3.3 INTEGRATION TESTS PASSED! <<<\n");
        } finally {
            renderer.cleanup();
            destroyGLContext();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("FaunaGlIntegrationTest failed: " + message);
        }
    }

    private static void initGLContext() {
        if (!GLFW.glfwInit()) {
            throw new IllegalStateException("Failed to initialize GLFW");
        }
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);

        window = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "FaunaGlIntegrationTest", NULL, NULL);
        if (window == NULL) {
            throw new IllegalStateException("Failed to create hidden GLFW OpenGL 3.3 window");
        }
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glViewport(0, 0, WIDTH, HEIGHT);
    }

    private static void destroyGLContext() {
        if (window != NULL) {
            GLFW.glfwDestroyWindow(window);
            window = NULL;
        }
        GLFW.glfwTerminate();
    }

    private static void clearGlErrors() {
        while (glGetError() != GL_NO_ERROR) {
            // drain prior errors
        }
    }

    private static void assertNoGlError(String stage) {
        int err = glGetError();
        if (err != GL_NO_ERROR) {
            throw new AssertionError("OpenGL error 0x" + Integer.toHexString(err) + " at " + stage);
        }
    }

    private static Camera createTestCamera() {
        Camera camera = new Camera();
        camera.setPosition(0.0f, 3.0f, 12.0f);
        camera.setYaw(0.0f);   // looks along -Z toward origin
        camera.setPitch(10.0f); // slightly downward toward the showcase row
        camera.setFov(70.0f);
        camera.setFar(200.0f);
        camera.updateProjection((float) WIDTH / (float) HEIGHT);
        camera.updateView();
        return camera;
    }

    private static List<FaunaEntity> createAll20EntitiesInFrontOfCamera() {
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        FaunaState[] states = {
                FaunaState.IDLE, FaunaState.WANDER, FaunaState.GRAZE,
                FaunaState.ALERT, FaunaState.FLEE, FaunaState.SOAR,
                FaunaState.SWIM, FaunaState.LEAP, FaunaState.HOWL
        };
        List<FaunaEntity> entities = new ArrayList<>();
        int idx = 0;
        for (FaunaSpecies sp : reg.getAllSpecies()) {
            int col = idx % 5;
            int row = idx / 5;
            double x = (col - 2) * 2.2;
            double z = -row * 2.4;
            double y = 0.0;
            FaunaEntity e = new FaunaEntity(idx + 1L, sp, x, y, z, 0.35f * idx, 1.0f, idx * 17);
            e.setGroundY(0.0f);
            e.setInWater(false);
            e.setOnGround(true);
            e.setState(states[idx % states.length]);
            e.setAnimPhase(idx * 0.45f);
            e.setAnimSpeed(0.8f);
            e.setFadeAlpha(1.0f);
            e.snapPrevious();
            entities.add(e);
            idx++;
        }
        check(entities.size() == 20, "Expected 20 entities, created " + entities.size());
        return entities;
    }

    private static void renderSample(FaunaRenderer renderer, List<FaunaEntity> entities,
                                     Camera camera, FrustumCuller frustum,
                                     float partialTick, boolean contactShadows) {
        Vector3f sunDir = new Vector3f(0.4f, 0.8f, 0.3f).normalize();
        Vector3f direct = new Vector3f(1.0f, 0.96f, 0.90f);
        Vector3f skyAmb = new Vector3f(0.32f, 0.40f, 0.56f);
        Vector3f groundAmb = new Vector3f(0.18f, 0.16f, 0.12f);
        Vector3f fog = new Vector3f(0.55f, 0.65f, 0.78f);

        renderer.renderEntities(
                entities, camera, frustum, partialTick,
                6000.0, 0.25f,
                sunDir, direct, skyAmb, groundAmb, 0.0f,
                fog, 40.0f, 180.0f, 1.0f,
                true, false, 1.0f, contactShadows
        );
    }

    private static void testRenderAll20WithAndWithoutShadows(FaunaRenderer renderer, List<FaunaEntity> all20,
                                                             Camera camera, FrustumCuller frustum) {
        System.out.print("[FAUNA-GL-01] Render all 20 species across 9 states (shadows ON & OFF)... ");
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        renderSample(renderer, all20, camera, frustum, 0.5f, true);
        assertNoGlError("renderEntities shadows ON");
        check(renderer.getLastRenderedEntities() == 20,
                "Expected 20 rendered entities with shadows ON, got " + renderer.getLastRenderedEntities());
        check(renderer.getLastEmittedVertices() > 0, "Expected > 0 emitted vertices");
        check(renderer.getLastDrawCalls() >= 2,
                "Expected >= 2 draw calls (geometry + contact shadows), got " + renderer.getLastDrawCalls());
        check(renderer.getLastShadowQuads() == 20,
                "Expected 20 shadow quads, got " + renderer.getLastShadowQuads());

        renderSample(renderer, all20, camera, frustum, 0.5f, false);
        assertNoGlError("renderEntities shadows OFF");
        check(renderer.getLastRenderedEntities() == 20,
                "Expected 20 rendered entities with shadows OFF, got " + renderer.getLastRenderedEntities());
        check(renderer.getLastEmittedVertices() > 0, "Expected > 0 emitted vertices with shadows OFF");
        check(renderer.getLastDrawCalls() >= 1,
                "Expected >= 1 draw call with shadows OFF, got " + renderer.getLastDrawCalls());
        check(renderer.getLastShadowQuads() == 0,
                "Expected 0 shadow quads with shadows OFF, got " + renderer.getLastShadowQuads());
        System.out.println("PASS");
    }

    private static void testCallerGlStateRestoration(FaunaRenderer renderer, List<FaunaEntity> all20,
                                                     Camera camera, FrustumCuller frustum) {
        System.out.print("[FAUNA-GL-02] Caller custom GL state capture & verbatim restoration... ");
        glDisable(GL_DEPTH_TEST);
        glDepthFunc(GL_GREATER);
        glDepthMask(false);
        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_ONE, GL_ONE, GL_SRC_ALPHA, GL_ONE);
        glDisable(GL_CULL_FACE);
        glCullFace(GL_FRONT);
        assertNoGlError("setup custom GL state");

        renderSample(renderer, all20, camera, frustum, 0.0f, true);
        assertNoGlError("renderEntities during state restoration check");

        check(!glIsEnabled(GL_DEPTH_TEST), "GL_DEPTH_TEST should be restored to disabled");
        check(glGetInteger(GL_DEPTH_FUNC) == GL_GREATER, "GL_DEPTH_FUNC should be restored to GL_GREATER");
        check(!glGetBoolean(GL_DEPTH_WRITEMASK), "GL_DEPTH_WRITEMASK should be restored to false");
        check(glIsEnabled(GL_BLEND), "GL_BLEND should be restored to enabled");
        check(glGetInteger(GL_BLEND_SRC_RGB) == GL_ONE, "GL_BLEND_SRC_RGB should be restored to GL_ONE");
        check(glGetInteger(GL_BLEND_DST_RGB) == GL_ONE, "GL_BLEND_DST_RGB should be restored to GL_ONE");
        check(glGetInteger(GL_BLEND_SRC_ALPHA) == GL_SRC_ALPHA, "GL_BLEND_SRC_ALPHA should be restored to GL_SRC_ALPHA");
        check(glGetInteger(GL_BLEND_DST_ALPHA) == GL_ONE, "GL_BLEND_DST_ALPHA should be restored to GL_ONE");
        check(!glIsEnabled(GL_CULL_FACE), "GL_CULL_FACE should be restored to disabled");
        check(glGetInteger(GL_CULL_FACE_MODE) == GL_FRONT, "GL_CULL_FACE_MODE should be restored to GL_FRONT");
        System.out.println("PASS");
    }

    private static void testPartialTickAndFrustumCulling(FaunaRenderer renderer,
                                                         Camera camera, FrustumCuller frustum) {
        System.out.print("[FAUNA-GL-03] partialTick interpolation (0.0/0.5/1.0) & frustum culling... ");
        FaunaSpecies stag = FaunaRegistry.createDefaultRegistry().getSpecies("amber_stag");
        FaunaEntity moving = new FaunaEntity(999L, stag, 0.0, 0.0, 0.0, 0.0f, 1.0f, 7);
        moving.setFadeAlpha(0.0f);
        moving.snapPrevious();
        moving.setPosition(1.5, 0.0, -1.0);
        moving.setFadeAlpha(1.0f);

        List<FaunaEntity> one = List.of(moving);
        // At partialTick=0.0, fadeAlpha interpolates to 0.0 -> culled out (alpha <= 0.01)
        renderSample(renderer, one, camera, frustum, 0.0f, false);
        assertNoGlError("partialTick 0.0");
        check(renderer.getLastRenderedEntities() == 0,
                "Expected 0 rendered at partialTick=0.0 with prevFadeAlpha=0.0, got " + renderer.getLastRenderedEntities());

        renderSample(renderer, one, camera, frustum, 0.5f, false);
        assertNoGlError("partialTick 0.5");
        check(renderer.getLastRenderedEntities() == 1,
                "Expected 1 rendered at partialTick=0.5, got " + renderer.getLastRenderedEntities());

        renderSample(renderer, one, camera, frustum, 1.0f, false);
        assertNoGlError("partialTick 1.0");
        check(renderer.getLastRenderedEntities() == 1,
                "Expected 1 rendered at partialTick=1.0, got " + renderer.getLastRenderedEntities());

        // Entity strictly behind the camera (+Z relative to camera at z=12 looking along -Z) must be culled
        FaunaEntity behind = new FaunaEntity(1000L, stag, 0.0, 0.0, 40.0, 0.0f, 1.0f, 9);
        behind.setFadeAlpha(1.0f);
        behind.snapPrevious();
        renderSample(renderer, List.of(behind), camera, frustum, 1.0f, true);
        assertNoGlError("frustum cull behind camera");
        check(renderer.getLastRenderedEntities() == 0,
                "Expected entity behind camera to be frustum-culled, got " + renderer.getLastRenderedEntities());
        System.out.println("PASS");
    }

    private static void testMissingModelFallbackSkipsSafely(FaunaRenderer renderer,
                                                            Camera camera, FrustumCuller frustum) {
        System.out.print("[FAUNA-GL-04] Unknown species without model skips safely (F-02)... ");
        FaunaSpecies custom = new FaunaSpecies(
                "unmodeled_test_critter", "Unmodeled Critter", "plains",
                com.mcjournal.world.fauna.FaunaLocomotion.TERRESTRIAL,
                com.mcjournal.world.fauna.FaunaActivityCycle.DIURNAL,
                1, 1, 1.0f, 0.5f, 0.5f, 1.0f, 1.0f,
                1.0f, 2.0f, 5.0f, 3.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.3f,
                com.mcjournal.world.fauna.FaunaPalette.fromSrgb(0x888888, 0x666666, 0xAAAAAA, 0xCCCCCC, 0x444444, 0x111111, 0x000000),
                "Missing-model fallback test species"
        );
        FaunaEntity entity = new FaunaEntity(2000L, custom, 0.0, 0.0, 0.0, 0.0f, 1.0f, 1);
        entity.setFadeAlpha(1.0f);
        entity.snapPrevious();
        check(com.mcjournal.client.fauna.FaunaModelLibrary.findModel(custom.id()) == null,
                "findModel must return null for unregistered model");
        renderSample(renderer, List.of(entity), camera, frustum, 1.0f, true);
        assertNoGlError("renderEntities missing model fallback");
        check(renderer.getLastRenderedEntities() == 0,
                "Entity without model must be skipped safely, got " + renderer.getLastRenderedEntities());
        System.out.println("PASS");
    }

    private static void testTranslucentAndOpaqueSeparation(FaunaRenderer renderer,
                                                           Camera camera, FrustumCuller frustum) {
        System.out.print("[FAUNA-GL-05] Opaque + fading translucent batch separation & shadow shader uniforms (F-14/F-15)... ");
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        FaunaEntity opaque = new FaunaEntity(3001L, reg.getSpecies("amber_stag"), -1.0, 0.0, 0.0, 0.0f, 1.0f, 1);
        opaque.setFadeAlpha(1.0f);
        opaque.snapPrevious();
        FaunaEntity fading = new FaunaEntity(3002L, reg.getSpecies("rust_fox"), 1.0, 0.0, 0.0, 0.0f, 1.0f, 2);
        fading.setFadeAlpha(0.5f);
        fading.snapPrevious();
        renderSample(renderer, List.of(opaque, fading), camera, frustum, 1.0f, true);
        assertNoGlError("renderEntities opaque + fading");
        check(renderer.getLastRenderedEntities() == 2,
                "Expected 2 rendered entities (opaque + fading), got " + renderer.getLastRenderedEntities());
        check(renderer.getLastDrawCalls() >= 3,
                "Expected >= 3 draw calls (opaque + shadow + translucent), got " + renderer.getLastDrawCalls());
        System.out.println("PASS");
    }

    private static void testMaxPopulationAndBatchOverflow(FaunaRenderer renderer,
                                                         Camera camera, FrustumCuller frustum) {
        System.out.print("[FAUNA-GL-06] 140-entity stress & forced batch-overflow flush (F-17)... ");
        FaunaRegistry reg = FaunaRegistry.createDefaultRegistry();
        List<FaunaSpecies> allSpecies = reg.getAllSpecies();
        List<FaunaEntity> crowd140 = new ArrayList<>(140);
        for (int i = 0; i < 140; i++) {
            FaunaSpecies sp = allSpecies.get(i % allSpecies.size());
            int col = i % 14;
            int row = i / 14;
            double x = (col - 6.5) * 1.4;
            double z = -row * 1.6;
            double y = sp.isAirborne() ? 1.5 : 0.0;
            FaunaEntity e = new FaunaEntity(4000L + i, sp, x, y, z, 0.25f * i, 1.0f, i * 13);
            e.setGroundY(0.0f);
            e.setInWater(sp.isAquatic());
            e.setOnGround(!sp.isAirborne() && !sp.isAquatic());
            e.setFadeAlpha((i % 7 == 0) ? 0.55f : 1.0f);
            e.snapPrevious();
            crowd140.add(e);
        }
        renderSample(renderer, crowd140, camera, frustum, 1.0f, true);
        assertNoGlError("renderEntities 140 crowd shadows ON");
        check(renderer.getLastRenderedEntities() == 140,
                "Expected 140 rendered entities in stress test, got " + renderer.getLastRenderedEntities());

        // Forced batch overflow (> MAX_BATCH_VERTICES = 65,536) with 280 opaque entities
        List<FaunaEntity> overflow = new ArrayList<>(280);
        for (int i = 0; i < 280; i++) {
            FaunaSpecies sp = allSpecies.get(i % allSpecies.size());
            FaunaEntity e = new FaunaEntity(5000L + i, sp, ((i % 20) - 9.5) * 0.8, 0.0, -(i / 20) * 0.8, 0.1f * i, 1.0f, i);
            e.setGroundY(0.0f);
            e.setFadeAlpha(1.0f);
            e.snapPrevious();
            overflow.add(e);
        }
        renderSample(renderer, overflow, camera, frustum, 1.0f, false);
        assertNoGlError("renderEntities batch overflow");
        check(renderer.getLastEmittedVertices() > FaunaRenderer.MAX_BATCH_VERTICES,
                "Expected > MAX_BATCH_VERTICES emitted, got " + renderer.getLastEmittedVertices());
        check(renderer.getLastDrawCalls() >= 2,
                "Batch overflow must trigger >= 2 draw calls, got " + renderer.getLastDrawCalls());
        System.out.println("PASS");
    }

    private static void testTripleIdempotentCleanup(FaunaRenderer renderer) {
        System.out.print("[FAUNA-GL-07] 3x idempotent cleanup() with zero GL errors... ");
        for (int i = 1; i <= 3; i++) {
            renderer.cleanup();
            assertNoGlError("cleanup #" + i);
            check(!renderer.isInitialized(), "isInitialized() must be false after cleanup #" + i);
        }
        System.out.println("PASS");
    }
}

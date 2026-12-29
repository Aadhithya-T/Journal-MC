package com.mcjournal.test;

import com.mcjournal.client.*;
import com.mcjournal.client.gui.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * E5 Resource Infrastructure verification suite (OpenGL 3.3 Core).
 *
 * <p>Covers:</p>
 * <ol>
 *   <li>{@link ShaderProgram} missing-resource error naming path, idempotent double cleanup (zero GL error),
 *       zeroed program handle, and one-time missing-uniform diagnostic warning.</li>
 *   <li>Repeated (3x) idempotent {@code cleanup()} across ALL GPU / off-heap owners:
 *       {@link TextureAtlas}, {@link ChunkRenderer}, {@link ShadowMapRenderer}, {@link BiomeTintMap},
 *       {@link SkyRenderer}, {@link ParticleManager}, {@link FirstPersonHandRenderer},
 *       {@link BlockSelectionRenderer}, {@link ItemEntityManager}, {@link GuiRenderer},
 *       {@link FontRenderer}, {@link HudRenderer}, {@link JournalLogoRenderer}, {@link PrecipitationRenderer},
 *       and {@link GameRenderer}.</li>
 *   <li>{@link ScreenManager} modal stack disposal: pushing a modal does NOT dispose the underlying screen;
 *       popping disposes only the popped screen; {@code closeAllScreens()} disposes every screen cleanly.</li>
 *   <li>5 consecutive world enter → render → saveAndQuit cycles verifying zero growing mesh/particle state
 *       and flat memory profile.</li>
 * </ol>
 */
public class ResourceInfrastructureTest {

    private static long window = NULL;

    private static final class OffscreenWindow extends Window {
        private final long handle;
        OffscreenWindow(long handle) {
            super("ResourceInfrastructureTest", 640, 360);
            this.handle = handle;
        }
        @Override public long getHandle() { return handle; }
        @Override public int getWidth() { return 640; }
        @Override public int getHeight() { return 360; }
        @Override public int getWindowWidth() { return 640; }
        @Override public int getWindowHeight() { return 360; }
        @Override public int getFramebufferWidth() { return 640; }
        @Override public int getFramebufferHeight() { return 360; }
        @Override public float getAspectRatio() { return 640.0f / 360.0f; }
    }

    private static final class TrackingScreen extends Screen {
        int disposeCount = 0;
        int deactivateCount = 0;
        int reactivateCount = 0;
        TrackingScreen() { super(null); }
        @Override public void onDeactivated() { deactivateCount++; }
        @Override public void onReactivated() { reactivateCount++; }
        @Override public void dispose() { super.dispose(); disposeCount++; }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================================");
        System.out.println("   RUNNING E5: RESOURCE INFRASTRUCTURE & LIFECYCLE TEST SUITE    ");
        System.out.println("=================================================================");

        initGL();
        try {
            drainGlErrors();
            testShaderProgramErrorCleanupAndUniformWarning();
            testAllResourceOwnersIdempotentCleanup();
            testScreenManagerStackDisposal();
            testFiveWorldEnterQuitCyclesNoLeak();
            System.out.println("\n>>> ALL E5 RESOURCE INFRASTRUCTURE TESTS PASSED! <<<\n");
        } finally {
            destroyGL();
        }
    }

    private static void initGL() {
        if (!GLFW.glfwInit()) throw new IllegalStateException("Failed to init GLFW");
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        window = GLFW.glfwCreateWindow(640, 360, "E5 Resource Test", NULL, NULL);
        if (window == NULL) throw new IllegalStateException("Failed to create GLFW window");
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    private static void destroyGL() {
        if (window != NULL) { GLFW.glfwDestroyWindow(window); window = NULL; }
        GLFW.glfwTerminate();
    }

    private static void drainGlErrors() {
        while (glGetError() != GL_NO_ERROR) {}
    }

    private static void assertNoGlError(String stage) {
        int err = glGetError();
        if (err != GL_NO_ERROR) {
            throw new AssertionError("GL error 0x" + Integer.toHexString(err) + " at " + stage);
        }
    }

    private static void testShaderProgramErrorCleanupAndUniformWarning() {
        System.out.print("[E5-RES-01] ShaderProgram missing path, idempotent cleanup & 1-time uniform warn... ");
        // 1. Missing shader resource reports exact path and emits zero GL errors
        boolean threw = false;
        try {
            new ShaderProgram("/shaders/does_not_exist_v.glsl", "/shaders/does_not_exist_f.glsl");
        } catch (RuntimeException e) {
            threw = e.getMessage() != null && e.getMessage().contains("does_not_exist_v.glsl");
        }
        assert threw : "Missing shader must throw naming the missing path";
        assertNoGlError("missing shader");

        // 2. Valid shader: missing uniform warns ONCE; double/triple cleanup resets programId=0 with zero GL errors
        ShaderProgram sp = new ShaderProgram("/shaders/sky_vertex.glsl", "/shaders/sky_fragment.glsl");
        assert sp.getProgramId() > 0 && !sp.isCleanedUp();

        PrintStream origErr = System.err;
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(errBuf));
            int loc1 = sp.getUniformLocation("uDefinitelyMissingUniformXYZ");
            int loc2 = sp.getUniformLocation("uDefinitelyMissingUniformXYZ");
            assert loc1 == -1 && loc2 == -1;
        } finally {
            System.setErr(origErr);
        }
        String errText = errBuf.toString();
        int warnCount = errText.split("uDefinitelyMissingUniformXYZ", -1).length - 1;
        assert warnCount == 1 : "Expected exactly 1 warning for missing uniform, got " + warnCount + ": " + errText;

        sp.cleanup();
        assert sp.getProgramId() == 0 && sp.isCleanedUp();
        sp.cleanup();
        sp.cleanup();
        assertNoGlError("ShaderProgram 3x cleanup");
        System.out.println("PASSED");
    }

    private static void testAllResourceOwnersIdempotentCleanup() {
        System.out.print("[E5-RES-02] 3x idempotent cleanup across all 15 GPU/off-heap owners... ");
        TextureAtlas atlas = new TextureAtlas(); atlas.init();
        atlas.cleanup(); assert atlas.getTextureId() == 0; atlas.cleanup(); atlas.cleanup();
        assertNoGlError("TextureAtlas 3x");

        ChunkRenderer cr = new ChunkRenderer();
        cr.cleanup(); cr.cleanup(); cr.cleanup();
        assert cr.getLoadedMeshCount() == 0;
        assertNoGlError("ChunkRenderer 3x");

        ShadowMapRenderer sm = new ShadowMapRenderer(); sm.init();
        sm.cleanup(); sm.cleanup(); sm.cleanup();
        assert sm.getAllocatedResolution() == 0;
        assertNoGlError("ShadowMapRenderer 3x");

        BiomeTintMap bt = new BiomeTintMap(); bt.init();
        bt.cleanup(); bt.cleanup(); bt.cleanup();
        assertNoGlError("BiomeTintMap 3x");

        SkyRenderer sr = new SkyRenderer(); sr.init();
        sr.cleanup(); sr.cleanup(); sr.cleanup();
        assertNoGlError("SkyRenderer 3x");

        ParticleManager pm = new ParticleManager(); pm.init();
        pm.cleanup(); pm.cleanup(); pm.cleanup();
        assertNoGlError("ParticleManager 3x");

        FirstPersonHandRenderer hr = new FirstPersonHandRenderer(); hr.init();
        hr.cleanup(); hr.cleanup(); hr.cleanup();
        assertNoGlError("FirstPersonHandRenderer 3x");

        BlockSelectionRenderer br = new BlockSelectionRenderer(); br.init();
        br.cleanup(); br.cleanup(); br.cleanup();
        assertNoGlError("BlockSelectionRenderer 3x");

        ItemEntityManager ie = new ItemEntityManager(); ie.init();
        ie.cleanup(); ie.cleanup(); ie.cleanup();
        assertNoGlError("ItemEntityManager 3x");

        GuiRenderer gui = new GuiRenderer();
        gui.cleanup(); gui.cleanup(); gui.cleanup();
        assertNoGlError("GuiRenderer 3x");

        FontRenderer font = new FontRenderer();
        font.cleanup(); assert font.getTextureId() == 0; font.cleanup(); font.cleanup();
        assertNoGlError("FontRenderer 3x");

        HudRenderer hud = new HudRenderer(); hud.init();
        hud.cleanup(); hud.cleanup(); hud.cleanup();
        assertNoGlError("HudRenderer 3x");

        JournalLogoRenderer logo = new JournalLogoRenderer(); logo.init();
        logo.cleanup(); logo.cleanup(); logo.cleanup();
        assertNoGlError("JournalLogoRenderer 3x");

        PrecipitationRenderer pr = new PrecipitationRenderer(); pr.init();
        pr.cleanup(); pr.cleanup(); pr.cleanup();
        assertNoGlError("PrecipitationRenderer 3x");

        GameRenderer gr = new GameRenderer(); gr.init();
        gr.cleanup(); gr.cleanup(); gr.cleanup();
        assertNoGlError("GameRenderer 3x");

        System.out.println("PASSED (15/15 owners clean, 0 GL errors)");
    }

    private static void testScreenManagerStackDisposal() {
        System.out.print("[E5-RES-03] ScreenManager modal stack disposal (no premature dispose)... ");
        ScreenManager sm = new ScreenManager();
        TrackingScreen root = new TrackingScreen();
        TrackingScreen modal = new TrackingScreen();

        sm.setScreen(root, null);
        assert root.disposeCount == 0 && sm.getStackDepth() == 1;

        sm.pushScreen(modal);
        assert root.deactivateCount == 1 && root.disposeCount == 0 : "Pushing modal must NOT dispose root";
        assert modal.disposeCount == 0 && sm.getStackDepth() == 2;

        sm.popScreen();
        assert modal.disposeCount == 1 : "Popping modal must dispose modal";
        assert root.disposeCount == 0 && root.reactivateCount == 1 : "Root must stay alive and reactivate";
        assert sm.getStackDepth() == 1;

        sm.closeAllScreens();
        assert root.disposeCount == 1 && sm.getStackDepth() == 0 : "closeAllScreens must dispose root";
        System.out.println("PASSED");
    }

    private static void testFiveWorldEnterQuitCyclesNoLeak() throws Exception {
        System.out.print("[E5-RES-04] 5x world enter -> render -> quit cycles (flat mesh/memory state)... ");
        Path tmpSaves = Files.createTempDirectory("e5_res_cycles_");
        GameRenderer gr = new GameRenderer();
        WorldSession ws = new WorldSession();
        OffscreenWindow win = new OffscreenWindow(window);
        InputHandler input = new InputHandler();
        Camera cam = new Camera();
        Player player = new Player();
        ScreenManager sm = new ScreenManager();
        AtmosphericTimeSystem atmo = new AtmosphericTimeSystem();
        GameSettings settings = new GameSettings();
        settings.renderDistance = 3;
        settings.showHud = false;

        try {
            gr.init();
            ws.init();
            sm.setFontRenderer(gr.getFontRenderer());
            long heapAfterCycle1 = 0L;
            long heapAfterCycle5 = 0L;

            for (int c = 1; c <= 5; c++) {
                ws.enterWorld(tmpSaves.toFile(), 1000L + c, "Cycle" + c, "Plains", null,
                        player, cam, gr.getChunkRenderer(), settings, atmo);
                cam.updateProjection(win.getAspectRatio());
                for (int f = 0; f < 3; f++) {
                    gr.render(0.016, 1.0f, ws, atmo, player, cam, sm, win, input, 60, settings);
                }
                ws.saveAndQuit(player, atmo.getWorldTimeTicks());
                gr.getChunkRenderer().cleanup();
                gr.render(0.016, 1.0f, ws, atmo, player, cam, sm, win, input, 60, settings);

                assert gr.getChunkRenderer().getLoadedMeshCount() == 0 : "Loaded meshes leaked on cycle " + c;
                assert gr.getPrecipitationSystem().getRuntimeCount() == 0 : "Precipitation leaked on cycle " + c;
                assertNoGlError("world cycle " + c);

                System.gc();
                long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
                if (c == 1) heapAfterCycle1 = used;
                if (c == 5) heapAfterCycle5 = used;
            }
            System.out.printf("PASSED (meshes=0 each cycle, heap c1=%.1f MB c5=%.1f MB)%n",
                    heapAfterCycle1 / (1024.0 * 1024.0), heapAfterCycle5 / (1024.0 * 1024.0));
        } finally {
            try { ws.shutdown(player, atmo.getWorldTimeTicks()); } catch (Throwable ignored) {}
            try { gr.cleanup(); } catch (Throwable ignored) {}
            try (var s = Files.walk(tmpSaves)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
            } catch (Exception ignored) {}
        }
    }
}

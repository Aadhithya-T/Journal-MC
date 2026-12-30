package com.mcjournal.client;

import static org.lwjgl.glfw.GLFW.*;

/**
 * DebugController handles developer debugging hotkeys (F1-F12, 0 to reset) to inspect rendering passes.
 */
public class DebugController {
    private boolean wasF1Down = false;
    private boolean wasF2Down = false;
    private boolean wasF3Down = false;
    private final boolean[] wasDebugKeyDown = new boolean[9];

    private static final int[] DEBUG_KEYS = {
        GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7, GLFW_KEY_F8,
        GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F11, GLFW_KEY_F12
    };
    private static final int[] DEBUG_MODES = {
        RenderingConfig.DEBUG_MODE_DIRECT_LIGHT,
        RenderingConfig.DEBUG_MODE_AMBIENT_LIGHT,
        RenderingConfig.DEBUG_MODE_AO,
        RenderingConfig.DEBUG_MODE_TOTAL_LIGHT,
        RenderingConfig.DEBUG_MODE_PRE_TONEMAP,
        RenderingConfig.DEBUG_MODE_FOG,
        RenderingConfig.DEBUG_MODE_WATER_ALBEDO,
        RenderingConfig.DEBUG_MODE_WATER_DEPTH,
        RenderingConfig.DEBUG_MODE_WATER_TRANSMISSION
    };

    public void update(InputHandler input) {
        update(input, null);
    }

    public void update(InputHandler input, MCJournalApp app) {
        if (input == null) return;

        // Track edge state without firing debug hotkeys while a GUI screen / TextField is active
        if (app != null && app.getCurrentScreen() != null) {
            syncKeyEdges(input);
            return;
        }

        // F1: Toggle HUD Visibility
        boolean f1Down = input.isKeyDown(GLFW_KEY_F1);
        if (f1Down && !wasF1Down) {
            if (app != null && app.getSettings() != null) {
                app.getSettings().toggleShowHud();
            }
        }
        wasF1Down = f1Down;

        // F2: Capture High-Resolution Screenshot
        boolean f2Down = input.isKeyDown(GLFW_KEY_F2);
        if (f2Down && !wasF2Down) {
            if (app != null) {
                app.takeScreenshot();
            }
        }
        wasF2Down = f2Down;

        // F3: Toggle Engine Debug Overlay
        boolean f3Down = input.isKeyDown(GLFW_KEY_F3);
        if (f3Down && !wasF3Down) {
            EngineMetrics.getInstance().toggleDebugOverlay();
        }
        wasF3Down = f3Down;

        // 0: Reset shader debug mode back to normal rendering
        if (input.isKeyDown(GLFW_KEY_0)) {
            RenderingConfig.currentDebugMode = RenderingConfig.DEBUG_MODE_NORMAL;
        }

        // F4-F12: Edge-triggered toggles (press active mode key again to return to normal)
        for (int i = 0; i < DEBUG_KEYS.length; i++) {
            boolean down = input.isKeyDown(DEBUG_KEYS[i]);
            if (down && !wasDebugKeyDown[i]) {
                int target = DEBUG_MODES[i];
                RenderingConfig.currentDebugMode =
                    (RenderingConfig.currentDebugMode == target) ? RenderingConfig.DEBUG_MODE_NORMAL : target;
            }
            wasDebugKeyDown[i] = down;
        }
    }

    private void syncKeyEdges(InputHandler input) {
        wasF1Down = input.isKeyDown(GLFW_KEY_F1);
        wasF2Down = input.isKeyDown(GLFW_KEY_F2);
        wasF3Down = input.isKeyDown(GLFW_KEY_F3);
        for (int i = 0; i < DEBUG_KEYS.length; i++) {
            wasDebugKeyDown[i] = input.isKeyDown(DEBUG_KEYS[i]);
        }
    }
}

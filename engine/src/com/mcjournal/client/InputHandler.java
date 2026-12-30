package com.mcjournal.client;

import static org.lwjgl.glfw.GLFW.*;

public class InputHandler {
    private final boolean[] keys = new boolean[GLFW_KEY_LAST + 1];
    private final boolean[] mouseButtons = new boolean[GLFW_MOUSE_BUTTON_LAST + 1];
    private double currentMouseX = 0;
    private double currentMouseY = 0;
    private double lastMouseX = 0;
    private double lastMouseY = 0;
    private double mouseDeltaX = 0;
    private double mouseDeltaY = 0;
    private double scrollDelta = 0;
    private boolean firstMouse = true;
    private boolean escapePressedInGame = false;
    private boolean journalPressedInGame = false;
    private MCJournalApp app;

    public void init(long windowHandle, MCJournalApp app) {
        this.app = app;

        glfwSetKeyCallback(windowHandle, (window, key, scancode, action, mods) -> {
            if (key >= 0 && key < keys.length) {
                keys[key] = (action != GLFW_RELEASE);
            }
            if (app != null && app.getCurrentScreen() != null) {
                if (action == GLFW_PRESS || action == GLFW_REPEAT) {
                    app.getCurrentScreen().keyPressed(key, scancode, action, mods);
                } else if (action == GLFW_RELEASE) {
                    app.getCurrentScreen().keyReleased(key, scancode, action, mods);
                }
            } else if (action == GLFW_PRESS) {
                if (key == GLFW_KEY_ESCAPE) {
                    escapePressedInGame = true;
                } else if (key == GLFW_KEY_J) {
                    journalPressedInGame = true;
                }
            }
        });

        glfwSetCharCallback(windowHandle, (window, codepoint) -> {
            if (app != null && app.getCurrentScreen() != null) {
                if (Character.isValidCodePoint(codepoint) && !Character.isISOControl(codepoint)) {
                    app.getCurrentScreen().charTyped(codepoint);
                }
            }
        });

        glfwSetCursorPosCallback(windowHandle, (window, xpos, ypos) -> {
            currentMouseX = xpos;
            currentMouseY = ypos;
            if (firstMouse) {
                lastMouseX = xpos;
                lastMouseY = ypos;
                firstMouse = false;
            }
            double dx = xpos - lastMouseX;
            double dy = ypos - lastMouseY;
            lastMouseX = xpos;
            lastMouseY = ypos;

            boolean screenOpen = (app != null && app.getCurrentScreen() != null);
            if (!screenOpen) {
                mouseDeltaX += dx;
                mouseDeltaY += dy;
            } else if (app.getScreenManager() != null && (dx != 0.0 || dy != 0.0)) {
                for (int button = 0; button < mouseButtons.length; button++) {
                    if (mouseButtons[button]) {
                        app.getScreenManager().handleMouseDrag(xpos, ypos, button, dx, dy);
                    }
                }
            }
        });

        glfwSetMouseButtonCallback(windowHandle, (window, button, action, mods) -> {
            if (button >= 0 && button < mouseButtons.length) {
                mouseButtons[button] = (action != GLFW_RELEASE);
            }
            if (app != null && app.getCurrentScreen() != null) {
                if (action == GLFW_PRESS) {
                    if (app.getScreenManager() != null) {
                        app.getScreenManager().handleMouseClick(currentMouseX, currentMouseY, button, mods);
                    } else {
                        app.getCurrentScreen().mouseClicked(currentMouseX, currentMouseY, button, mods);
                    }
                } else if (action == GLFW_RELEASE) {
                    if (app.getScreenManager() != null) {
                        app.getScreenManager().handleMouseRelease(currentMouseX, currentMouseY, button);
                    } else {
                        app.getCurrentScreen().mouseReleased(currentMouseX, currentMouseY, button);
                    }
                }
            }
        });

        glfwSetScrollCallback(windowHandle, (window, xoffset, yoffset) -> {
            if (app != null && app.getCurrentScreen() != null) {
                if (app.getScreenManager() != null) {
                    app.getScreenManager().handleMouseScroll(currentMouseX, currentMouseY, yoffset);
                }
            } else {
                scrollDelta += yoffset;
            }
        });
    }

    public boolean isKeyDown(int keyCode) {
        if (keyCode >= 0 && keyCode < keys.length) {
            return keys[keyCode];
        }
        return false;
    }

    /**
     * Returns true once for each Escape press initiated while no GUI screen was open.
     * Prevents unpausing via Escape from immediately re-opening the pause menu on the next frame.
     */
    public boolean consumeEscapePress() {
        boolean pressed = escapePressedInGame;
        escapePressedInGame = false;
        return pressed;
    }

    public boolean consumeJournalPress() {
        boolean pressed = journalPressedInGame;
        journalPressedInGame = false;
        return pressed;
    }

    /**
     * Clears accumulated camera look and scroll deltas when returning from a GUI screen
     * so menu cursor movement never snaps the camera or hotbar on resume.
     */
    public void clearInGameDeltas() {
        mouseDeltaX = 0;
        mouseDeltaY = 0;
        scrollDelta = 0;
        escapePressedInGame = false;
        journalPressedInGame = false;
        firstMouse = true;
    }

    public boolean isMouseButtonDown(int button) {
        if (button >= 0 && button < mouseButtons.length) {
            return mouseButtons[button];
        }
        return false;
    }

    public double getMouseX() {
        return currentMouseX;
    }

    public double getMouseY() {
        return currentMouseY;
    }

    public double consumeMouseDeltaX() {
        double dx = mouseDeltaX;
        mouseDeltaX = 0;
        return dx;
    }

    public double consumeMouseDeltaY() {
        double dy = mouseDeltaY;
        mouseDeltaY = 0;
        return dy;
    }

    public double consumeScrollDelta() {
        double delta = scrollDelta;
        scrollDelta = 0;
        return delta;
    }
}

package com.mcjournal.client;

import com.mcjournal.client.gui.FontRenderer;
import com.mcjournal.client.gui.GuiRenderer;
import com.mcjournal.client.gui.GuiScaleManager;
import com.mcjournal.client.gui.Screen;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * ScreenManager coordinates GUI screen transitions, screen stack navigation (push/pop),
 * mouse cursor locking, input forwarding, virtual resolution scaling, and GUI rendering.
 */
public class ScreenManager {
    private final Deque<Screen> screenStack = new ArrayDeque<>();
    private Screen currentScreen = null;
    private FontRenderer lastFontRenderer = null;
    private final GuiScaleManager scaleManager = new GuiScaleManager();
    private Window window;
    private boolean handlingMouseClick = false;
    private long ignoreClicksUntilNanos = 0L;
    private static final long SCREEN_TRANSITION_CLICK_GUARD_NANOS = 250_000_000L;

    public void setFontRenderer(FontRenderer fontRenderer) {
        this.lastFontRenderer = fontRenderer;
        for (Screen s : screenStack) {
            s.setFont(fontRenderer);
        }
    }

    public FontRenderer getLastFontRenderer() {
        return lastFontRenderer;
    }

    public GuiScaleManager getScaleManager() {
        return scaleManager;
    }

    public Screen getCurrentScreen() {
        return currentScreen;
    }

    public boolean hasScreen() {
        return currentScreen != null;
    }

    public int getStackDepth() {
        return screenStack.size();
    }

    public boolean isInputConsumed() {
        return currentScreen != null && currentScreen.getFocusedWidget() != null;
    }

    /**
     * Sets or replaces the current root screen, closing all previous screens on the stack.
     */
    public void setScreen(Screen screen, Window window) {
        this.window = window;

        // Cleanly close previous screen stack
        while (!screenStack.isEmpty()) {
            Screen s = screenStack.pop();
            s.onClosed();
            s.dispose();
        }

        this.currentScreen = screen;
        if (handlingMouseClick) {
            ignoreClicksUntilNanos = System.nanoTime() + SCREEN_TRANSITION_CLICK_GUARD_NANOS;
        }
        if (screen != null) {
            screenStack.push(screen);
            if (window != null) {
                window.lockCursor(false);
                screen.setWindowHandle(window.getHandle());
                scaleManager.update(window.getFramebufferWidth(), window.getFramebufferHeight(),
                                     window.getWindowWidth(), window.getWindowHeight());
            } else {
                screen.setWindowHandle(0L);
            }
            int initW = screen.usesLogicalCoordinates() ? scaleManager.getGuiWidth() : (window != null ? window.getFramebufferWidth() : scaleManager.getFramebufferWidth());
            int initH = screen.usesLogicalCoordinates() ? scaleManager.getGuiHeight() : (window != null ? window.getFramebufferHeight() : scaleManager.getFramebufferHeight());
            screen.init(initW, initH, lastFontRenderer);
            screen.onOpened();
        } else {
            if (window != null) window.lockCursor(true);
        }
    }

    @Deprecated
    public void setScreen(Screen screen, Window window, Object unused) {
        setScreen(screen, window);
    }

    /**
     * Pushes a child screen onto the navigation stack, preserving the parent screen's state.
     */
    public void pushScreen(Screen child) {
        if (child == null) return;

        if (currentScreen != null) {
            currentScreen.onDeactivated();
        }

        screenStack.push(child);
        this.currentScreen = child;
        if (handlingMouseClick) {
            ignoreClicksUntilNanos = System.nanoTime() + SCREEN_TRANSITION_CLICK_GUARD_NANOS;
        }

        if (window != null) {
            window.lockCursor(false);
            child.setWindowHandle(window.getHandle());
            scaleManager.update(window.getFramebufferWidth(), window.getFramebufferHeight(),
                                 window.getWindowWidth(), window.getWindowHeight());
        } else {
            child.setWindowHandle(0L);
        }

        int initW = child.usesLogicalCoordinates() ? scaleManager.getGuiWidth() : (window != null ? window.getFramebufferWidth() : scaleManager.getFramebufferWidth());
        int initH = child.usesLogicalCoordinates() ? scaleManager.getGuiHeight() : (window != null ? window.getFramebufferHeight() : scaleManager.getFramebufferHeight());
        child.init(initW, initH, lastFontRenderer);
        child.onOpened();
    }

    /**
     * Pops the current screen from the stack, restoring the previous parent screen.
     */
    public Screen popScreen() {
        if (screenStack.isEmpty()) {
            currentScreen = null;
            if (window != null) window.lockCursor(true);
            return null;
        }

        Screen closing = screenStack.pop();
        closing.onClosed();
        closing.dispose();
        if (handlingMouseClick) {
            ignoreClicksUntilNanos = System.nanoTime() + SCREEN_TRANSITION_CLICK_GUARD_NANOS;
        }

        if (!screenStack.isEmpty()) {
            currentScreen = screenStack.peek();
            currentScreen.onReactivated();
            if (window != null) {
                window.lockCursor(false);
            }
        } else {
            currentScreen = null;
            if (window != null) {
                window.lockCursor(true);
            }
        }
        return currentScreen;
    }

    public void closeAllScreens() {
        while (!screenStack.isEmpty()) {
            Screen s = screenStack.pop();
            s.onClosed();
            s.dispose();
        }
        currentScreen = null;
        if (window != null) {
            window.lockCursor(true);
        }
    }

    // --- Input Forwarding ---

    public void update(InputHandler input) {
        if (currentScreen != null && input != null) {
            if (currentScreen.usesLogicalCoordinates()) {
                double mx = scaleManager.windowToGuiX(input.getMouseX());
                double my = scaleManager.windowToGuiY(input.getMouseY());
                currentScreen.update(mx, my);
            } else {
                currentScreen.update(input.getMouseX(), input.getMouseY());
            }
        }
    }

    public boolean handleMouseClick(double mouseX, double mouseY, int button) {
        return handleMouseClick(mouseX, mouseY, button, 0);
    }

    public boolean handleMouseClick(double mouseX, double mouseY, int button, int mods) {
        if (currentScreen == null) return false;
        if (System.nanoTime() - ignoreClicksUntilNanos < 0) {
            return false;
        }
        handlingMouseClick = true;
        try {
            if (currentScreen.usesLogicalCoordinates()) {
                if (!scaleManager.isMouseInViewport(mouseX, mouseY)) {
                    return false;
                }
                double guiX = scaleManager.windowToGuiX(mouseX);
                double guiY = scaleManager.windowToGuiY(mouseY);
                currentScreen.update(guiX, guiY);
                return currentScreen.mouseClicked(guiX, guiY, button, mods);
            } else {
                currentScreen.update(mouseX, mouseY);
                return currentScreen.mouseClicked(mouseX, mouseY, button, mods);
            }
        } finally {
            handlingMouseClick = false;
        }
    }

    public boolean handleMouseRelease(double mouseX, double mouseY, int button) {
        if (currentScreen == null) return false;
        if (currentScreen.usesLogicalCoordinates()) {
            double guiX = scaleManager.windowToGuiX(mouseX);
            double guiY = scaleManager.windowToGuiY(mouseY);
            return currentScreen.mouseReleased(guiX, guiY, button);
        } else {
            return currentScreen.mouseReleased(mouseX, mouseY, button);
        }
    }

    public boolean handleMouseDrag(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (currentScreen == null) return false;
        if (currentScreen.usesLogicalCoordinates()) {
            double guiX = scaleManager.windowToGuiX(mouseX);
            double guiY = scaleManager.windowToGuiY(mouseY);
            double guiDragX = guiX - scaleManager.windowToGuiX(mouseX - dragX);
            double guiDragY = guiY - scaleManager.windowToGuiY(mouseY - dragY);
            currentScreen.update(guiX, guiY);
            return currentScreen.mouseDragged(guiX, guiY, button, guiDragX, guiDragY);
        } else {
            currentScreen.update(mouseX, mouseY);
            return currentScreen.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }
    }

    public boolean handleMouseScroll(double mouseX, double mouseY, double scrollDelta) {
        if (currentScreen == null) return false;
        if (currentScreen.usesLogicalCoordinates()) {
            double guiX = scaleManager.windowToGuiX(mouseX);
            double guiY = scaleManager.windowToGuiY(mouseY);
            return currentScreen.mouseScrolled(guiX, guiY, scrollDelta);
        } else {
            return currentScreen.mouseScrolled(mouseX, mouseY, scrollDelta);
        }
    }

    public void onResize(int fbWidth, int fbHeight, int winWidth, int winHeight) {
        scaleManager.update(fbWidth, fbHeight, winWidth, winHeight);
        for (Screen screen : screenStack) {
            int newW = screen.usesLogicalCoordinates() ? scaleManager.getGuiWidth() : fbWidth;
            int newH = screen.usesLogicalCoordinates() ? scaleManager.getGuiHeight() : fbHeight;
            screen.onResize(newW, newH);
        }
    }

    public void onResize(int width, int height) {
        int winW = (window != null) ? window.getWindowWidth() : width;
        int winH = (window != null) ? window.getWindowHeight() : height;
        onResize(width, height, winW, winH);
    }

    public void render(GuiRenderer guiRenderer, FontRenderer fontRenderer, InputHandler input, float deltaTime,
                       int fbWidth, int fbHeight, int winWidth, int winHeight) {
        this.lastFontRenderer = fontRenderer;
        if (currentScreen != null && guiRenderer != null && fontRenderer != null && input != null) {
            scaleManager.update(fbWidth, fbHeight, winWidth, winHeight);
            if (currentScreen.usesLogicalCoordinates()) {
                guiRenderer.begin(scaleManager.getGuiWidth(), scaleManager.getGuiHeight(),
                        scaleManager.getViewportX(), scaleManager.getViewportY(),
                        scaleManager.getViewportWidth(), scaleManager.getViewportHeight(),
                        scaleManager.getFramebufferHeight());
                try {
                    double mx = scaleManager.windowToGuiX(input.getMouseX());
                    double my = scaleManager.windowToGuiY(input.getMouseY());
                    currentScreen.render(guiRenderer, fontRenderer, mx, my, deltaTime);
                } finally {
                    guiRenderer.end();
                }
            } else {
                guiRenderer.begin(fbWidth, fbHeight);
                try {
                    currentScreen.render(guiRenderer, fontRenderer, input.getMouseX(), input.getMouseY(), deltaTime);
                } finally {
                    guiRenderer.end();
                }
            }
        }
    }

    public void render(GuiRenderer guiRenderer, FontRenderer fontRenderer, InputHandler input, float deltaTime, int width, int height) {
        int winW = (window != null) ? window.getWindowWidth() : width;
        int winH = (window != null) ? window.getWindowHeight() : height;
        render(guiRenderer, fontRenderer, input, deltaTime, width, height, winW, winH);
    }
}

package com.mcjournal.client.gui;

import org.lwjgl.glfw.GLFW;

/**
 * Standard interactive button widget with 9-slice rendering, keyboard activation,
 * focus highlighting, and duplicate activation prevention.
 */
public class Button extends Widget {
    protected final int id;
    protected String text;
    protected final Runnable onClick;

    private boolean isPressed = false;

    public Button(int id, String text, float x, float y, float width, float height, Runnable onClick) {
        super(x, y, width, height);
        this.id = id;
        this.text = text;
        this.onClick = onClick;
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        render(gui, font);
    }

    /**
     * Backward-compatible 2-argument render method.
     */
    public void render(GuiRenderer gui, FontRenderer font) {
        if (!isVisible) return;

        // Draw Authentic Vanilla Minecraft 9-Slice Stone Button
        gui.drawMinecraftButton(x, y, width, height, isHovered, isEnabled);

        // Focus Highlight Border (1px crisp outline)
        if (isFocused && isEnabled) {
            gui.drawRect(x - 1, y - 1, width + 2, 1, 1.0f, 1.0f, 1.0f, 0.85f);
            gui.drawRect(x - 1, y + height, width + 2, 1, 1.0f, 1.0f, 1.0f, 0.85f);
            gui.drawRect(x - 1, y, 1, height, 1.0f, 1.0f, 1.0f, 0.85f);
            gui.drawRect(x + width, y, 1, height, 1.0f, 1.0f, 1.0f, 0.85f);
        }

        float maxAllowedW = Math.max(0.0f, width - 14.0f);
        float desiredScale = height >= 38 ? 2.0f : 1.0f;
        float scale = desiredScale;
        String renderText = text;
        float textW = font.getStringWidth(renderText, scale);
        if (textW > maxAllowedW) {
            if (desiredScale > 1.0f) {
                scale = 1.0f;
                textW = font.getStringWidth(renderText, scale);
            }
            if (textW > maxAllowedW) {
                renderText = font.ellipsize(renderText, maxAllowedW, scale);
                textW = font.getStringWidth(renderText, scale);
            }
        }

        float textX = Math.round(x + (width - textW) / 2.0f);
        float fontH = font.getFontHeight(scale);
        float textY = Math.round(y + (height - fontH) / 2.0f);

        int textColor;
        if (!isEnabled) {
            textColor = 0xa0a0a0;
        } else if (isHovered) {
            textColor = 0xffffa0; // Minecraft yellow hover
        } else {
            textColor = 0xe0e0e0; // Minecraft crisp light gray
        }

        font.drawString(gui, renderText, textX, textY, scale, textColor, true);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && isEnabled && isHovered) {
            isPressed = true;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) {
            boolean wasPressed = isPressed;
            isPressed = false;
            if (wasPressed && isEnabled && isMouseOver(mouseX, mouseY)) {
                if (onClick != null) {
                    onClick.run();
                }
                return true;
            }
            return wasPressed;
        }
        return false;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) {
            isPressed = false;
        }
    }

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        if (!visible) {
            isPressed = false;
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int action, int mods) {
        if (isFocused && isEnabled && (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT)) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_SPACE) {
                if (onClick != null) {
                    onClick.run();
                }
                return true;
            }
        }
        return false;
    }

    public void activate() { if (onClick != null && isEnabled) onClick.run(); }

    public int getId() {
        return id;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }
}

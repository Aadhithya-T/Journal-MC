package com.mcjournal.client.gui;

import org.lwjgl.glfw.GLFW;

/**
 * Reusable row item widget for selection and scrollable list displays
 * (e.g., world selection and options lists).
 */
public class ListRow extends Widget {
    @FunctionalInterface
    public interface IconRenderer {
        void render(GuiRenderer gui, FontRenderer font, float x, float y, float size, boolean isHovered, boolean isSelected);
    }

    private final int index;
    private String primaryText;
    private String secondaryText;
    private String tertiaryText = "";
    private int secondaryColor = 0x888888;
    private int tertiaryColor = 0xAAAAAA;
    private IconRenderer iconRenderer = null;
    private float iconSize = 0.0f;
    private boolean isSelected = false;
    private final Runnable onClick;

    public ListRow(int index, String primaryText, String secondaryText,
                   float x, float y, float width, float height, Runnable onClick) {
        super(x, y, width, height);
        this.index = index;
        this.primaryText = (primaryText != null) ? primaryText : "";
        this.secondaryText = (secondaryText != null) ? secondaryText : "";
        this.onClick = onClick;
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        if (!isVisible) return;

        // Selection / Hover Background
        if (isSelected) {
            if (iconRenderer != null || !tertiaryText.isEmpty()) {
                gui.drawRect(x - 1, y - 1, width + 2, height + 2, 1.0f, 1.0f, 1.0f, 0.90f);
                gui.drawRect(x, y, width, height, 0.14f, 0.14f, 0.18f, 0.95f);
            } else {
                gui.drawRect(x, y, width, height, 0.15f, 0.15f, 0.20f, 0.90f);
                gui.drawRect(x, y, width, 1, 1.0f, 1.0f, 1.0f, 0.70f);
                gui.drawRect(x, y + height - 1, width, 1, 1.0f, 1.0f, 1.0f, 0.70f);
            }
        } else if (isHovered) {
            if (iconRenderer != null || !tertiaryText.isEmpty()) {
                gui.drawRect(x, y, width, height, 0.20f, 0.20f, 0.24f, 0.85f);
            } else {
                gui.drawRect(x, y, width, height, 0.10f, 0.10f, 0.10f, 0.60f);
            }
        } else if (iconRenderer != null || !tertiaryText.isEmpty()) {
            gui.drawRect(x, y, width, height, 0.10f, 0.10f, 0.12f, 0.75f);
        }

        // Focus indicator
        if (isFocused && isEnabled) {
            gui.drawRect(x + 1, y + 1, 2, height - 2, 1.0f, 1.0f, 1.0f, 0.90f);
        }

        // Optional leading thumbnail icon
        float textX = x + 8.0f;
        if (iconRenderer != null && iconSize > 0.0f) {
            float iconX = x + 8.0f;
            float iconY = y + (height - iconSize) / 2.0f;
            iconRenderer.render(gui, font, iconX, iconY, iconSize, isHovered, isSelected);
            textX = iconX + iconSize + 10.0f;
        }

        // Text Rendering (ellipsized cleanly to card width)
        float maxTextW = Math.max(0.0f, width - (textX - x) - 6.0f);
        if (!tertiaryText.isEmpty()) {
            font.drawString(gui, font.ellipsize(primaryText, maxTextW, TextStyle.BODY), textX, y + 8.0f, TextStyle.BODY);
            if (!secondaryText.isEmpty()) {
                font.drawString(gui, font.ellipsize(secondaryText, maxTextW, TextStyle.CAPTION), textX, y + 22.0f, TextStyle.CAPTION.withColor(secondaryColor));
            }
            font.drawString(gui, font.ellipsize(tertiaryText, maxTextW, TextStyle.CAPTION), textX, y + 34.0f, TextStyle.CAPTION.withColor(tertiaryColor));
        } else {
            float primaryScale = TextStyle.BODY.getScale();
            float fontH = font.getFontHeight(primaryScale);
            float primaryY = (secondaryText.isEmpty()) ? y + (height - fontH) / 2.0f : y + 3.0f;

            int textColor = isSelected ? 0xFFFFA0 : (isHovered ? 0xFFFFFF : 0xDDDDDD);
            font.drawString(gui, font.ellipsize(primaryText, maxTextW, primaryScale), textX, primaryY, primaryScale, textColor, true);

            if (!secondaryText.isEmpty()) {
                float secScale = TextStyle.CAPTION.getScale();
                font.drawString(gui, font.ellipsize(secondaryText, maxTextW, secScale), textX, y + height - font.getFontHeight(secScale) - 3.0f,
                        secScale, secondaryColor, true);
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && isEnabled && isHovered) {
            if (onClick != null) {
                onClick.run();
            }
            return true;
        }
        return false;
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

    public int getIndex() {
        return index;
    }

    public String getPrimaryText() {
        return primaryText;
    }

    public void setPrimaryText(String primaryText) {
        this.primaryText = (primaryText != null) ? primaryText : "";
    }

    public String getSecondaryText() {
        return secondaryText;
    }

    public void setSecondaryText(String secondaryText) {
        this.secondaryText = (secondaryText != null) ? secondaryText : "";
    }

    public String getTertiaryText() {
        return tertiaryText;
    }

    public void setTertiaryText(String tertiaryText) {
        this.tertiaryText = (tertiaryText != null) ? tertiaryText : "";
    }

    public void setSecondaryColor(int secondaryColor) {
        this.secondaryColor = secondaryColor;
    }

    public void setTertiaryColor(int tertiaryColor) {
        this.tertiaryColor = tertiaryColor;
    }

    public void setIcon(float iconSize, IconRenderer iconRenderer) {
        this.iconSize = Math.max(0.0f, iconSize);
        this.iconRenderer = iconRenderer;
    }

    public boolean isSelected() {
        return isSelected;
    }

    public void setSelected(boolean selected) {
        this.isSelected = selected;
    }
}

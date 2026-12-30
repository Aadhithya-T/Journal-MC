package com.mcjournal.client.gui;

import java.util.ArrayList;
import java.util.List;

/**
 * Reusable non-interactive beveled card / panel container widget.
 * Supports solid beveled chrome (default Journal-MC card styling) or an optional
 * NineSlice backing, and can own a vertical stack of Label widgets so cards render
 * cleanly through the global Screen widget pipeline.
 */
public class Panel extends Widget {
    public static final int DEFAULT_BG = 0x18181c;
    public static final int DEFAULT_BORDER_LIGHT = 0x484852;
    public static final int DEFAULT_BORDER_DARK = 0x202024;

    private int bgHex;
    private int borderLightHex;
    private int borderDarkHex;
    private NineSlice nineSlice = null;
    private float sliceR = 1.0f;
    private float sliceG = 1.0f;
    private float sliceB = 1.0f;
    private float sliceA = 1.0f;

    private final List<Label> labels = new ArrayList<>();

    public Panel(float x, float y, float width, float height) {
        this(x, y, width, height, DEFAULT_BG, DEFAULT_BORDER_LIGHT, DEFAULT_BORDER_DARK);
    }

    public Panel(float x, float y, float width, float height,
                 int bgHex, int borderLightHex, int borderDarkHex) {
        super(x, y, width, height);
        this.bgHex = bgHex;
        this.borderLightHex = borderLightHex;
        this.borderDarkHex = borderDarkHex;
        this.isFocusable = false;
    }

    public void setColors(int bgHex, int borderLightHex, int borderDarkHex) {
        this.bgHex = bgHex;
        this.borderLightHex = borderLightHex;
        this.borderDarkHex = borderDarkHex;
    }

    public void setNineSlice(NineSlice nineSlice, float r, float g, float b, float a) {
        this.nineSlice = nineSlice;
        this.sliceR = r;
        this.sliceG = g;
        this.sliceB = b;
        this.sliceA = a;
    }

    public void clearLabels() {
        labels.clear();
    }

    public void addLabel(Label label) {
        if (label != null) {
            labels.add(label);
        }
    }

    public List<Label> getLabels() {
        return labels;
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        if (!isVisible) return;

        if (nineSlice != null) {
            nineSlice.render(gui, x, y, width, height, sliceR, sliceG, sliceB, sliceA);
        } else {
            gui.drawBevelBox(x, y, width, height, bgHex, borderLightHex, borderDarkHex);
        }

        for (Label label : labels) {
            if (label.isVisible()) {
                label.render(gui, font, mouseX, mouseY, deltaTime);
            }
        }
    }
}

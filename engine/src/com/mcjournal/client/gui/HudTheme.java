package com.mcjournal.client.gui;

/**
 * Shared HUD design constants establishing a consistent, distinctive
 * Journal-MC visual identity: dark stone/charcoal foundations, refined
 * golden-amber accents, crisp pixel-art icon metrics, and clear typographic hierarchy.
 */
public final class HudTheme {
    private HudTheme() {}

    // Charcoal / Dark Stone Foundation Surfaces
    public static final int PANEL_BG = 0x121216;
    public static final float PANEL_ALPHA = 0.82f;
    public static final int PANEL_BORDER_LIGHT = 0x383844;
    public static final int PANEL_BORDER_DARK = 0x0a0a0e;
    public static final int PANEL_SLATE_FILL = 0x18181e;

    // Journal-MC Signature Gold & Amber Accents
    public static final int GOLD_ACCENT = 0xd4af37;
    public static final int GOLD_HIGHLIGHT = 0xffc83b;
    public static final int GOLD_MUTED = 0x8a7024;
    public static final float GOLD_R = 1.0f;
    public static final float GOLD_G = 0.78f;
    public static final float GOLD_B = 0.23f;

    // Hotbar Dimensions & Layout
    public static final int SLOT_SIZE = 22;
    public static final int SLOT_COUNT = 9;
    public static final int HOTBAR_PADDING = 2;
    public static final int HOTBAR_WIDTH = SLOT_COUNT * SLOT_SIZE + (HOTBAR_PADDING * 2); // 202px
    public static final int HOTBAR_HEIGHT = SLOT_SIZE + (HOTBAR_PADDING * 2);             // 26px

    // Slot Styling
    public static final int SLOT_BG = 0x161620;
    public static final float SLOT_BG_ALPHA = 0.70f;
    public static final int SLOT_BORDER_OUTER = 0x3c3c4a;
    public static final int SLOT_BORDER_INNER = 0x0c0c12;
    public static final int SLOT_SHADOW_RIM = 0x0a0a0f;
    public static final float SLOT_SHADOW_RIM_ALPHA = 0.90f;
    public static final int SLOT_HIGHLIGHT_RIM = 0x484858;
    public static final float SLOT_HIGHLIGHT_RIM_ALPHA = 0.75f;
    public static final int SLOT_FALLBACK_FILL = 0x9999b3;

    // Hotbar Selection Frame
    public static final int SELECTED_OUTER_SHADOW = 0x08080d;
    public static final float SELECTED_OUTER_SHADOW_ALPHA = 0.80f;
    public static final int GOLD_GLEAM = 0xffeb8c;
    public static final float GOLD_GLOW_ALPHA = 0.35f;

    // World Info Overlay & Notification Surfaces
    public static final int OVERLAY_BG = 0x000000;
    public static final float OVERLAY_BG_ALPHA = 0.40f;
    public static final int OVERLAY_LINE_HEIGHT = 10;
    public static final int FPS_GOOD = 0xa0e8a0;
    public static final int FPS_WARN = 0xf0c060;
    public static final int FPS_BAD = 0xf07070;
    public static final float NOTIFICATION_ALPHA = 0.85f;
    public static final float NOTIFICATION_ACCENT_ALPHA = 0.90f;

    // Typography & Information
    public static final int TEXT_PRIMARY = 0xffffff;
    public static final int TEXT_SECONDARY = 0xd4d4dc;
    public static final int TEXT_MUTED = 0x9494a0;
    public static final int TEXT_GOLD = 0xffc83b;
}


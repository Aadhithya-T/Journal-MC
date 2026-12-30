package com.mcjournal.client.gui;

import com.mcjournal.client.GameSettings;
import com.mcjournal.client.MCJournalApp;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * OptionsScreen using logical coordinates, global Widget toolkit
 * (CycleButton, Button, Panel, Label), centralized input dispatch,
 * and structured Video & Controls settings.
 */
public class OptionsScreen extends Screen {
    private static final List<Float> FOV_PRESETS = List.of(60.0f, 70.0f, 80.0f, 90.0f, 100.0f, 110.0f);
    private static final List<Integer> FPS_PRESETS = List.of(0, 30, 60, 90, 120, 144, 240, -1);
    private static final List<Integer> RENDER_DIST_PRESETS = List.of(4, 6, 8, 10, 12, 16, 20, 24);
    private static final List<Boolean> BOOL_PRESETS = List.of(Boolean.TRUE, Boolean.FALSE);
    private static final List<Integer> FOG_PRESETS = List.of(0, 1, 2);
    private static final List<Integer> GUI_SCALE_PRESETS = List.of(0, 1, 2, 3, 4);
    private static final List<String> FONT_PRESETS = List.of("monocraft", "proportional");

    private final Screen parentScreen;
    private Label titleLabel;
    private Panel controlsCard;
    private Label controlsLine1;
    private Label controlsLine2;

    private CycleButton<Float> fovBtn;
    private CycleButton<Integer> fpsBtn;
    private CycleButton<Integer> renderDistBtn;
    private CycleButton<Boolean> vsyncBtn;
    private CycleButton<Integer> fogBtn;
    private CycleButton<Integer> guiScaleBtn;
    private CycleButton<Boolean> showHudBtn;
    private CycleButton<Boolean> showFpsBtn;
    private CycleButton<Boolean> showCoordsBtn;
    private CycleButton<Boolean> showCrosshairBtn;
    private CycleButton<String> fontBtn;
    private Button doneBtn;

    public OptionsScreen(MCJournalApp app, Screen parentScreen) {
        super(app);
        this.parentScreen = parentScreen;
    }

    @Override
    public boolean usesLogicalCoordinates() {
        return true;
    }

    public Screen getParentScreen() {
        return parentScreen;
    }

    private static int findNearestFovIndex(float fov) {
        int bestIdx = 1;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < FOV_PRESETS.size(); i++) {
            float diff = Math.abs(FOV_PRESETS.get(i) - fov);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static int findFpsIndex(GameSettings settings) {
        if (settings.vsync || settings.maxFps == 0) return 0;
        int idx = FPS_PRESETS.indexOf(settings.maxFps);
        return idx >= 0 ? idx : 0;
    }

    private static int findIndex(List<Integer> list, int value, int fallback) {
        int idx = list.indexOf(value);
        return idx >= 0 ? idx : fallback;
    }

    @Override
    public void init(int width, int height) {
        super.init(width, height);

        GameSettings settings = (app != null) ? app.getSettings() : new GameSettings();

        // Add Panel first so its rect batches with vignette/header/footer strips, then titleLabel
        controlsCard = new Panel(0, 0, 308, 28);
        controlsLine1 = new Label("§7Move:§r WASD | §7Jump:§r Space | §7Sneak:§r Shift",
                0, 0, 292, 10, TextStyle.BODY.withColor(0xcccccc).withShadow(false), Label.Alignment.LEFT);
        controlsLine1.setEllipsize(true);
        controlsLine2 = new Label("§7Pause:§r Esc | §7Place:§r RMB | §7Journal:§r J",
                0, 0, 292, 10, TextStyle.CAPTION.withColor(0xaaaaaa), Label.Alignment.LEFT);
        controlsLine2.setEllipsize(true);
        controlsCard.addLabel(controlsLine1);
        controlsCard.addLabel(controlsLine2);
        addWidget(controlsCard);

        titleLabel = new Label("Video Settings & Options", 0, 6, width, 20,
                TextStyle.TITLE, Label.Alignment.CENTER);
        addWidget(titleLabel);

        // --- ROW 1: FOV & Max FPS ---
        fovBtn = new CycleButton<>(1, "FOV: ", 0, 0, 150, 18,
                FOV_PRESETS, findNearestFovIndex(settings.fov),
                val -> val.intValue() + "°",
                val -> {
                    settings.fov = val;
                    settings.save();
                    if (app != null && app.getCamera() != null) app.getCamera().setFov(settings.fov);
                    if (app != null && app.getCamera() != null && app.getWindow() != null) {
                        app.getCamera().updateProjection(app.getWindow().getAspectRatio());
                    }
                });
        addWidget(fovBtn);

        fpsBtn = new CycleButton<>(2, "Max FPS: ", 0, 0, 150, 18,
                FPS_PRESETS, findFpsIndex(settings),
                val -> val == 0 ? "VSync" : (val < 0 ? "Unlimited" : val + " FPS"),
                val -> {
                    settings.maxFps = val;
                    settings.vsync = (val == 0);
                    if (vsyncBtn != null) vsyncBtn.setCurrentIndex(settings.vsync ? 0 : 1);
                    settings.save();
                    if (app != null) app.applySettings();
                });
        addWidget(fpsBtn);

        // --- ROW 2: Render Distance & VSync ---
        renderDistBtn = new CycleButton<>(3, "Render Dist: ", 0, 0, 150, 18,
                RENDER_DIST_PRESETS, findIndex(RENDER_DIST_PRESETS, settings.renderDistance, 4),
                val -> val + " Chunks",
                val -> {
                    settings.renderDistance = val;
                    settings.save();
                    if (app != null) app.applySettings();
                });
        addWidget(renderDistBtn);

        vsyncBtn = new CycleButton<>(4, "VSync: ", 0, 0, 150, 18,
                BOOL_PRESETS, settings.vsync ? 0 : 1,
                val -> val ? "ON" : "OFF",
                val -> {
                    settings.vsync = val;
                    if (!val && settings.maxFps == 0) {
                        settings.maxFps = -1;
                        if (fpsBtn != null) fpsBtn.setCurrentIndex(FPS_PRESETS.indexOf(-1));
                    }
                    settings.save();
                    if (app != null) app.applySettings();
                });
        addWidget(vsyncBtn);

        // --- ROW 3: Fog Mode & GUI Scale ---
        fogBtn = new CycleButton<>(5, "Fog: ", 0, 0, 150, 18,
                FOG_PRESETS, findIndex(FOG_PRESETS, settings.fogMode, 0),
                val -> switch (val) {
                    case 0 -> "Fancy";
                    case 1 -> "Fast";
                    default -> "OFF";
                },
                val -> {
                    settings.fogMode = val;
                    settings.save();
                });
        addWidget(fogBtn);

        guiScaleBtn = new CycleButton<>(6, "GUI Scale: ", 0, 0, 150, 18,
                GUI_SCALE_PRESETS, findIndex(GUI_SCALE_PRESETS, settings.guiScale, 0),
                val -> val == 0 ? "Auto" : (val + "x"),
                val -> {
                    settings.guiScale = val;
                    settings.save();
                    if (app != null) app.applySettings();
                });
        addWidget(guiScaleBtn);

        // --- ROW 4: Show HUD & Show FPS ---
        showHudBtn = new CycleButton<>(7, "Show HUD: ", 0, 0, 150, 18,
                BOOL_PRESETS, settings.showHud ? 0 : 1,
                val -> val ? "ON" : "OFF",
                val -> {
                    settings.showHud = val;
                    settings.save();
                });
        addWidget(showHudBtn);

        showFpsBtn = new CycleButton<>(8, "Show FPS: ", 0, 0, 150, 18,
                BOOL_PRESETS, settings.showFps ? 0 : 1,
                val -> val ? "ON" : "OFF",
                val -> {
                    settings.showFps = val;
                    settings.save();
                });
        addWidget(showFpsBtn);

        // --- ROW 5: Coordinates & Crosshair ---
        showCoordsBtn = new CycleButton<>(9, "Coords: ", 0, 0, 150, 18,
                BOOL_PRESETS, settings.showCoordinates ? 0 : 1,
                val -> val ? "ON" : "OFF",
                val -> {
                    settings.showCoordinates = val;
                    settings.save();
                });
        addWidget(showCoordsBtn);

        showCrosshairBtn = new CycleButton<>(10, "Crosshair: ", 0, 0, 150, 18,
                BOOL_PRESETS, settings.showCrosshair ? 0 : 1,
                val -> val ? "ON" : "OFF",
                val -> {
                    settings.showCrosshair = val;
                    settings.save();
                });
        addWidget(showCrosshairBtn);

        // --- ROW 6: Font Profile Switcher ---
        int fontIdx = "proportional".equals(settings.fontProfile) ? 1 : 0;
        fontBtn = new CycleButton<>(11, "Font: ", 0, 0, 308, 18,
                FONT_PRESETS, fontIdx,
                val -> "proportional".equals(val) ? "Proportional" : "Monocraft",
                val -> {
                    settings.fontProfile = val;
                    settings.save();
                    if (app != null) app.applySettings();
                });
        addWidget(fontBtn);

        // --- Done Button (Bottom Center) ---
        doneBtn = new Button(20, "Done", 0, 0, 200, 20, this::saveAndExit);
        addWidget(doneBtn);
        focusManager.setFocus(doneBtn);

        layout();
    }

    @Override
    public void layout() {
        int btnW = 150;
        int btnH = 18;
        int rowStep = 20;
        int gap = 8;
        int totalRowW = btnW * 2 + gap; // 308px
        int startX = GuiLayout.centerX(width, totalRowW);
        int startY = 33;

        if (titleLabel != null) {
            titleLabel.setPosition(0, 6);
            titleLabel.setSize(width, 20);
        }

        if (fovBtn != null) { fovBtn.setPosition(startX, startY); fovBtn.setSize(btnW, btnH); }
        if (fpsBtn != null) { fpsBtn.setPosition(startX + btnW + gap, startY); fpsBtn.setSize(btnW, btnH); }
        if (renderDistBtn != null) { renderDistBtn.setPosition(startX, startY + rowStep); renderDistBtn.setSize(btnW, btnH); }
        if (vsyncBtn != null) { vsyncBtn.setPosition(startX + btnW + gap, startY + rowStep); vsyncBtn.setSize(btnW, btnH); }
        if (fogBtn != null) { fogBtn.setPosition(startX, startY + rowStep * 2); fogBtn.setSize(btnW, btnH); }
        if (guiScaleBtn != null) { guiScaleBtn.setPosition(startX + btnW + gap, startY + rowStep * 2); guiScaleBtn.setSize(btnW, btnH); }
        if (showHudBtn != null) { showHudBtn.setPosition(startX, startY + rowStep * 3); showHudBtn.setSize(btnW, btnH); }
        if (showFpsBtn != null) { showFpsBtn.setPosition(startX + btnW + gap, startY + rowStep * 3); showFpsBtn.setSize(btnW, btnH); }
        if (showCoordsBtn != null) { showCoordsBtn.setPosition(startX, startY + rowStep * 4); showCoordsBtn.setSize(btnW, btnH); }
        if (showCrosshairBtn != null) { showCrosshairBtn.setPosition(startX + btnW + gap, startY + rowStep * 4); showCrosshairBtn.setSize(btnW, btnH); }
        if (fontBtn != null) { fontBtn.setPosition(startX, startY + rowStep * 5); fontBtn.setSize(totalRowW, btnH); }

        int cardY = startY + rowStep * 6 + 4;
        if (controlsCard != null) {
            controlsCard.setPosition(startX, cardY);
            controlsCard.setSize(totalRowW, 28);
        }
        if (controlsLine1 != null) {
            controlsLine1.setPosition(startX + 8, cardY + 3);
            controlsLine1.setSize(totalRowW - 16, 10);
        }
        if (controlsLine2 != null) {
            controlsLine2.setPosition(startX + 8, cardY + 15);
            controlsLine2.setSize(totalRowW - 16, 10);
        }

        int doneW = 200;
        int doneX = GuiLayout.centerX(width, doneW);
        if (doneBtn != null) {
            doneBtn.setPosition(doneX, height - 30);
            doneBtn.setSize(doneW, 20);
        }
    }

    @Override
    public void onResize(int width, int height) {
        this.width = width;
        this.height = height;
        if (!isInitialized) {
            init(width, height, font);
        } else {
            layout();
        }
    }

    public void saveAndExit() {
        if (app != null) {
            app.getSettings().save();
            app.applySettings();
            if (app.getScreenManager() != null && app.getScreenManager().getStackDepth() > 1) {
                app.popScreen();
            } else if (parentScreen != null) {
                app.setScreen(parentScreen);
            } else {
                app.popScreen();
            }
        }
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        if (font != null) { this.font = font; }
        syncLegacyButtons();

        // 1. Dark vignette background & header/footer strips
        gui.drawRect(0, 0, width, height, 0.0f, 0.0f, 0.0f, 0.65f);
        gui.drawMenuHeaderFooterStrips(width, height, 30, 42);

        // 2. Two-pass batched render: all button/panel solid chrome first, then all text labels (keeps draw calls minimal!)
        if (controlsCard != null && controlsCard.isVisible()) {
            gui.drawBevelBox(controlsCard.getX(), controlsCard.getY(), controlsCard.getWidth(), controlsCard.getHeight(),
                    Panel.DEFAULT_BG, Panel.DEFAULT_BORDER_LIGHT, Panel.DEFAULT_BORDER_DARK);
        }
        for (Widget w : widgets) {
            if (!w.isVisible()) continue;
            if (w instanceof Button || w instanceof CycleButton<?>) {
                gui.drawMinecraftButton(w.getX(), w.getY(), w.getWidth(), w.getHeight(), w.isHovered(), w.isEnabled());
                if (w.isFocused() && w.isEnabled()) {
                    gui.drawRect(w.getX() - 1, w.getY() - 1, w.getWidth() + 2, 1, 1.0f, 1.0f, 1.0f, 0.85f);
                    gui.drawRect(w.getX() - 1, w.getY() + w.getHeight(), w.getWidth() + 2, 1, 1.0f, 1.0f, 1.0f, 0.85f);
                    gui.drawRect(w.getX() - 1, w.getY(), 1, w.getHeight(), 1.0f, 1.0f, 1.0f, 0.85f);
                    gui.drawRect(w.getX() + w.getWidth(), w.getY(), 1, w.getHeight(), 1.0f, 1.0f, 1.0f, 0.85f);
                }
            }
        }
        if (titleLabel != null && titleLabel.isVisible()) {
            titleLabel.render(gui, font, mouseX, mouseY, deltaTime);
        }
        if (controlsCard != null && controlsCard.isVisible()) {
            for (Label l : controlsCard.getLabels()) {
                if (l.isVisible()) l.render(gui, font, mouseX, mouseY, deltaTime);
            }
        }
        for (Widget w : widgets) {
            if (!w.isVisible()) continue;
            String label = null;
            if (w instanceof Button b) {
                label = b.getText();
            } else if (w instanceof CycleButton<?> cb) {
                label = cb.getDisplayString();
            }
            if (label != null) {
                float maxAllowedW = Math.max(0.0f, w.getWidth() - 14.0f);
                String drawLabel = font.ellipsize(label, maxAllowedW, 1.0f);
                float textW = font.getStringWidth(drawLabel, 1.0f);
                float tx = Math.round(w.getX() + (w.getWidth() - textW) / 2.0f);
                float ty = Math.round(w.getY() + (w.getHeight() - font.getFontHeight(1.0f)) / 2.0f);
                int col = !w.isEnabled() ? 0xa0a0a0 : (w.isHovered() ? 0xffffa0 : 0xe0e0e0);
                font.drawString(gui, drawLabel, tx, ty, 1.0f, col, true);
            }
        }
        for (Widget w : widgets) {
            if (w.isVisible() && w.isHovered()) {
                w.renderTooltip(gui, font, mouseX, mouseY, width, height);
            }
        }
    }

    @Override
    public void keyPressed(int keyCode, int scanCode, int action, int mods) {
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                saveAndExit();
                return;
            }
        }
        super.keyPressed(keyCode, scanCode, action, mods);
    }
}

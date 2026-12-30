package com.mcjournal.client.gui;

import com.mcjournal.client.MCJournalApp;
import org.lwjgl.glfw.GLFW;

/**
 * Rebuilt EscapeMenuScreen using logical coordinates, Widget toolkit,
 * centralized input dispatch, and screen navigation to Journal & Stats.
 */
public class EscapeMenuScreen extends Screen {
    private Label titleLabel;
    private Button resumeBtn;
    private Button journalBtn;
    private Button optionsBtn;
    private Button quitBtn;
    private Button quitTitleBtn;

    public EscapeMenuScreen(MCJournalApp app) {
        super(app);
    }

    @Override
    public boolean usesLogicalCoordinates() {
        return true;
    }

    @Override
    public void init(int width, int height) {
        super.init(width, height);

        titleLabel = new Label("Game Menu", 0, 0, width, 20, TextStyle.TITLE, Label.Alignment.CENTER);
        addWidget(titleLabel);

        // 1. Back to Game (Resume)
        resumeBtn = new Button(1, "Back to Game", 0, 0, 200, 20, () -> {
            if (app != null) app.resumeGame();
        });
        addWidget(resumeBtn);
        focusManager.setFocus(resumeBtn);

        // 2. Journal & Stats
        journalBtn = new Button(2, "Journal & Stats", 0, 0, 200, 20, () -> {
            if (app != null) app.pushScreen(new JournalStatsScreen(app, this));
        });
        addWidget(journalBtn);

        // 3. Options...
        optionsBtn = new Button(3, "Options...", 0, 0, 200, 20, () -> {
            if (app != null) app.pushScreen(new OptionsScreen(app, this));
        });
        addWidget(optionsBtn);

        // 4. Save and Quit to Worlds
        quitBtn = new Button(4, "Save and Quit to Worlds", 0, 0, 200, 20, () -> {
            if (app != null) app.saveAndQuitToWorlds();
        });
        addWidget(quitBtn);

        // 5. Save and Quit to Title
        quitTitleBtn = new Button(5, "Save and Quit to Title", 0, 0, 200, 20, () -> {
            if (app != null) app.saveAndQuitToTitle();
        });
        addWidget(quitTitleBtn);

        layout();
    }

    @Override
    public void layout() {
        int btnW = Math.min(200, width - 24);
        int btnH = 20;
        int centerX = GuiLayout.centerX(width, btnW);
        int startY = Math.max(46, height / 2 - 56);

        if (titleLabel != null) {
            titleLabel.setPosition(0, Math.max(14, startY - 28));
            titleLabel.setSize(width, 20);
        }

        if (resumeBtn != null) {
            resumeBtn.setPosition(centerX, startY);
            resumeBtn.setSize(btnW, btnH);
        }
        if (journalBtn != null) {
            journalBtn.setPosition(centerX, startY + 24);
            journalBtn.setSize(btnW, btnH);
        }
        if (optionsBtn != null) {
            optionsBtn.setPosition(centerX, startY + 48);
            optionsBtn.setSize(btnW, btnH);
        }
        if (quitBtn != null) {
            quitBtn.setPosition(centerX, startY + 72);
            quitBtn.setSize(btnW, btnH);
        }
        if (quitTitleBtn != null) {
            quitTitleBtn.setPosition(centerX, startY + 96);
            quitTitleBtn.setSize(btnW, btnH);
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

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        // Semi-transparent darkened vignette overlay over the frozen 3D world
        gui.drawRect(0, 0, width, height, 0.0f, 0.0f, 0.0f, 0.65f);

        // Render global widgets (titleLabel, buttons, tooltips)
        super.render(gui, font, mouseX, mouseY, deltaTime);
    }

    @Override
    public void keyPressed(int keyCode, int scanCode, int action, int mods) {
        if (action == GLFW.GLFW_PRESS && keyCode == GLFW.GLFW_KEY_ESCAPE) {
            if (app != null) app.resumeGame();
            return;
        }
        super.keyPressed(keyCode, scanCode, action, mods);
    }
}

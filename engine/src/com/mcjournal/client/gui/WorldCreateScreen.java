package com.mcjournal.client.gui;

import com.mcjournal.client.MCJournalApp;
import com.mcjournal.world.WorldConfiguration;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Random;

/**
 * World creation screen using logical coordinates, shared content column geometry,
 * global interactive CycleButtons (Boundary Type & World Size), seed randomization, and validation.
 */
public class WorldCreateScreen extends Screen {
    private static final List<Integer> WORLD_SIZE_PRESETS = List.of(1000, 2500, 5000);
    private static final List<WorldConfiguration.BoundaryType> BOUNDARY_PRESETS = List.of(
            WorldConfiguration.BoundaryType.NATURAL,
            WorldConfiguration.BoundaryType.BARRIER,
            WorldConfiguration.BoundaryType.VOID
    );

    private Label titleLabel;
    private Label nameLabel;
    private Label seedLabel;
    private Label seedHintLabel;
    private Label modeBadgeLabel;
    private Label validationErrorLabel;
    private CycleButton<WorldConfiguration.BoundaryType> boundaryBtn;
    private CycleButton<Integer> worldSizeBtn;
    private int selectedWorldSize = WorldConfiguration.DEFAULT_WIDTH;
    private WorldConfiguration.BoundaryType selectedBoundary = WorldConfiguration.BoundaryType.NATURAL;
    private TextField nameField;
    private TextField seedField;
    private Button randomSeedBtn;
    private Button createBtn;
    private Button cancelBtn;
    private String validationError = null;
    private final Random random = new Random();

    // Cached layout geometry
    private int formX;
    private int formW;
    private int startY;
    private int cardH;
    private int card1Y;
    private int card2Y;
    private int nameLabelY;
    private int seedLabelY;
    private int seedHintY;

    public WorldCreateScreen(MCJournalApp app) {
        super(app);
    }

    @Override
    public boolean usesLogicalCoordinates() {
        return true;
    }

    public TextField getNameField() {
        return nameField;
    }

    public TextField getSeedField() {
        return seedField;
    }

    public String getValidationError() {
        return validationError;
    }

    @Override
    public void init(int width, int height) {
        String savedName = (nameField != null) ? nameField.getText() : null;
        int savedNameCaret = (nameField != null) ? nameField.getCaretPosition() : 0;
        String savedSeed = (seedField != null) ? seedField.getText() : null;
        int savedSeedCaret = (seedField != null) ? seedField.getCaretPosition() : 0;
        boolean seedWasFocused = (seedField != null && focusManager.getFocusedWidget() == seedField);

        super.init(width, height);
        if (savedName == null) {
            validationError = null;
        }

        // 0. Static Labels & Interactive World Option CycleButtons
        titleLabel = new Label("Create New World", 0, GuiLayout.TITLE_Y, width, 20, TextStyle.TITLE, Label.Alignment.CENTER);
        addWidget(titleLabel);

        nameLabel = new Label("World Name", 0, 0, 100, 10, TextStyle.BODY.withColor(0xaaaaaa), Label.Alignment.LEFT);
        addWidget(nameLabel);

        seedLabel = new Label("World Seed", 0, 0, 100, 10, TextStyle.BODY.withColor(0xaaaaaa), Label.Alignment.LEFT);
        addWidget(seedLabel);

        seedHintLabel = new Label("", 0, 0, 316, 10, TextStyle.CAPTION.withColor(0xffcc66), Label.Alignment.LEFT);
        seedHintLabel.setEllipsize(true);
        seedHintLabel.setVisible(false);
        addWidget(seedHintLabel);

        modeBadgeLabel = new Label("Mode: Exploration (Building & Adventure)", 0, 0, 316, 10, TextStyle.CAPTION.withColor(0xbbbbbb), Label.Alignment.CENTER);
        modeBadgeLabel.setEllipsize(true);
        addWidget(modeBadgeLabel);

        int boundaryIdx = Math.max(0, BOUNDARY_PRESETS.indexOf(selectedBoundary));
        boundaryBtn = new CycleButton<>(6, "Border: ", 0, 0, 154, 20,
                BOUNDARY_PRESETS, boundaryIdx,
                b -> switch (b) {
                    case NATURAL -> "Natural";
                    case BARRIER -> "Barrier";
                    case VOID -> "Void";
                },
                b -> selectedBoundary = b);
        boundaryBtn.setTooltip("Edge style around finite world bounds");
        addWidget(boundaryBtn);

        int sizeIdx = Math.max(0, WORLD_SIZE_PRESETS.indexOf(selectedWorldSize));
        worldSizeBtn = new CycleButton<>(7, "Size: ", 0, 0, 154, 20,
                WORLD_SIZE_PRESETS, sizeIdx,
                sz -> sz + "×" + sz,
                sz -> selectedWorldSize = sz);
        worldSizeBtn.setTooltip("Horizontal finite world size in blocks");
        addWidget(worldSizeBtn);

        validationErrorLabel = new Label("", 0, 0, width, 12, TextStyle.BODY.withColor(0xff4444), Label.Alignment.CENTER);
        validationErrorLabel.setVisible(validationError != null);
        if (validationError != null) {
            validationErrorLabel.setText(validationError);
        }
        addWidget(validationErrorLabel);

        // 1. World Name TextField
        nameField = new TextField(1, 0, 0, 100, 20);
        nameField.setPlaceholder("Enter world name...");
        nameField.setMaxLength(28);
        nameField.setText(savedName != null ? savedName : "New Adventure");
        if (savedName != null) {
            nameField.setCaretPosition(savedNameCaret);
        }
        nameField.setOnTextChanged(text -> {
            if (validationError != null && !text.trim().isEmpty()) {
                validationError = null;
            }
        });
        nameField.setOnEnterPressed(this::createWorld);
        addWidget(nameField);

        // 2. Seed Field & Randomize Button
        seedField = new TextField(2, 0, 0, 100, 20);
        seedField.setPlaceholder("Leave blank for random seed...");
        seedField.setMaxLength(20);
        seedField.setText(savedSeed != null ? savedSeed : String.valueOf(Math.abs(random.nextLong() % 100000000L)));
        if (savedSeed != null) {
            seedField.setCaretPosition(savedSeedCaret);
        }
        seedField.setOnTextChanged(text -> updateSeedHint());
        seedField.setOnEnterPressed(this::createWorld);
        addWidget(seedField);
        updateSeedHint();

        randomSeedBtn = new Button(3, "Random", 0, 0, 60, 20, () -> {
            long newSeed = Math.abs(random.nextLong() % 100000000L);
            seedField.setText(String.valueOf(newSeed));
        });
        randomSeedBtn.setTooltip("Generate a new random seed");
        addWidget(randomSeedBtn);

        // 3. Action Buttons at Bottom
        createBtn = new Button(4, "Create New World", 0, 0, 100, GuiLayout.ROW_HEIGHT, this::createWorld);
        addWidget(createBtn);

        cancelBtn = new Button(5, "Cancel", 0, 0, 100, GuiLayout.ROW_HEIGHT, () -> {
            if (app != null) app.setScreen(new WorldSelectScreen(app));
        });
        addWidget(cancelBtn);

        if (seedWasFocused) {
            focusManager.setFocus(seedField);
        } else {
            focusManager.setFocus(nameField);
        }

        layout();
    }

    @Override
    public void layout() {
        // Shared content column
        GuiLayout.Column column = GuiLayout.contentColumn(width, 316, 16);
        this.formX = column.x;
        this.formW = column.width;
        this.startY = Math.max(36, height / 2 - 90);

        // 1. World Name TextField
        this.nameLabelY = startY;
        int nameFieldY = nameLabelY + 11;
        if (nameField != null) {
            nameField.setPosition(formX, nameFieldY);
            nameField.setSize(formW, 20);
        }

        // 2. Seed Field & Randomize Button
        int gutter = GuiLayout.GUTTER;
        int seedBtnW = 60;
        int seedFieldW = formW - seedBtnW - gutter;
        this.seedLabelY = nameFieldY + 24;
        int seedFieldY = seedLabelY + 11;

        if (seedField != null) {
            seedField.setPosition(formX, seedFieldY);
            seedField.setSize(seedFieldW, 20);
        }

        if (randomSeedBtn != null) {
            randomSeedBtn.setPosition(formX + seedFieldW + gutter, seedFieldY);
            randomSeedBtn.setSize(seedBtnW, 20);
        }

        // 3. Interactive World Options Row + Non-interactive Mode Caption
        int bodyH = 10;
        this.seedHintY = seedFieldY + 22;
        this.cardH = 20;
        this.card1Y = seedFieldY + 34;
        this.card2Y = card1Y + cardH + 6;

        GuiLayout.ButtonSlot[] optSlots = GuiLayout.distributeRow(formX, formW, 2, gutter);
        if (boundaryBtn != null) {
            boundaryBtn.setPosition(optSlots[0].x(), card1Y);
            boundaryBtn.setSize(optSlots[0].width(), cardH);
        }
        if (worldSizeBtn != null) {
            worldSizeBtn.setPosition(optSlots[1].x(), card1Y);
            worldSizeBtn.setSize(optSlots[1].width(), cardH);
        }
        if (modeBadgeLabel != null) {
            modeBadgeLabel.setPosition(formX, card2Y);
            modeBadgeLabel.setSize(formW, 10);
        }

        // 4. Action Buttons at Bottom
        int btnH = GuiLayout.ROW_HEIGHT;
        int btnW = GuiLayout.buttonWidth(formW, 2, gutter);
        int btnY = height - 28;

        if (createBtn != null) {
            createBtn.setPosition(formX, btnY);
            createBtn.setSize(btnW, btnH);
        }

        int btn2X = formX + btnW + gutter;
        int btn2W = formW - btnW - gutter;
        if (cancelBtn != null) {
            cancelBtn.setPosition(btn2X, btnY);
            cancelBtn.setSize(btn2W, btnH);
        }

        if (titleLabel != null) {
            titleLabel.setPosition(0, GuiLayout.TITLE_Y);
            titleLabel.setSize(width, 20);
        }
        if (nameLabel != null) {
            nameLabel.setPosition(formX, nameLabelY);
            nameLabel.setSize(100, 10);
        }
        if (seedLabel != null) {
            seedLabel.setPosition(formX, seedLabelY);
            seedLabel.setSize(100, 10);
        }
        if (seedHintLabel != null) {
            seedHintLabel.setPosition(formX, seedHintY);
            seedHintLabel.setSize(formW, 10);
        }

        if (validationErrorLabel != null) {
            validationErrorLabel.setPosition(0, card2Y + 16);
            validationErrorLabel.setSize(width, bodyH);
        }
    }

    /**
     * Deterministic 64-bit FNV-1a hash for non-numeric text seeds (avoids 32-bit String.hashCode collisions).
     */
    public static long hashSeed64(String text) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    private void updateSeedHint() {
        if (seedHintLabel == null) return;
        String seedText = (seedField != null) ? seedField.getText().trim() : "";
        if (seedText.isEmpty()) {
            seedHintLabel.setVisible(false);
            return;
        }
        try {
            Long.parseLong(seedText);
            seedHintLabel.setVisible(false);
        } catch (NumberFormatException e) {
            seedHintLabel.setText("Text seed -> 64-bit hash: " + hashSeed64(seedText));
            seedHintLabel.setVisible(true);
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

    public void createWorld() {
        String enteredName = (nameField != null) ? nameField.getText().trim() : "";
        if (enteredName.isEmpty()) {
            validationError = "World name cannot be empty!";
            return;
        }

        long finalSeed;
        String seedText = (seedField != null) ? seedField.getText().trim() : "";
        if (seedText.isEmpty()) {
            finalSeed = System.currentTimeMillis() % 100000000L;
        } else {
            try {
                finalSeed = Long.parseLong(seedText);
            } catch (NumberFormatException e) {
                finalSeed = hashSeed64(seedText);
            }
        }

        if (app != null) {
            app.enterWorld(finalSeed, enteredName, "Multi-Biome", null, selectedWorldSize, selectedBoundary);
        }
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        // 1. Background overlay & menu strips
        gui.drawRect(0, 0, width, height, 0.0f, 0.0f, 0.0f, 0.45f);
        gui.drawMenuHeaderFooterStrips(width, height, 32, 42);

        // 2. Sync validation error label visibility
        if (validationErrorLabel != null) {
            validationErrorLabel.setVisible(validationError != null);
            if (validationError != null) {
                validationErrorLabel.setText(validationError);
            }
        }

        // 3. Render global widgets (labels, CycleButtons, TextFields, Buttons, tooltips)
        super.render(gui, font, mouseX, mouseY, deltaTime);
    }

    @Override
    public void keyPressed(int keyCode, int scanCode, int action, int mods) {
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                if (app != null) app.setScreen(new WorldSelectScreen(app));
                return;
            }
        }
        super.keyPressed(keyCode, scanCode, action, mods);
    }
    public int getFormX() { return formX; }
    public int getFormW() { return formW; }
    public int getNameLabelY() { return nameLabelY; }
    public int getSeedLabelY() { return seedLabelY; }
    public int getCard1Y() { return card1Y; }
    public int getCard2Y() { return card2Y; }
    public int getCardH() { return cardH; }
}
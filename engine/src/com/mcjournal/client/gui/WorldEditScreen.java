package com.mcjournal.client.gui;

import com.mcjournal.client.MCJournalApp;
import com.mcjournal.client.WorldSaveManager;
import org.lwjgl.glfw.GLFW;

/**
 * WorldEditScreen using centralized logical coordinates, unified column layout,
 * standardized TextStyle typography, and safe confirmation dialogs.
 */
public class WorldEditScreen extends Screen {
    private final WorldSaveManager.SavedWorld world;
    private Label titleLabel;
    private Label nameLabel;
    private Label validationErrorLabel;
    private Panel infoCard;
    private Label modeLine;
    private Label seedLine;
    private Label boundsLine;
    private TextField nameField;
    private Button saveBtn;
    private Button deleteBtn;
    private Button cancelBtn;
    private String validationError = null;

    private int formX;
    private int formW;
    private int nameLabelY;
    private int cardY;
    private int cardH;

    public WorldEditScreen(MCJournalApp app, WorldSaveManager.SavedWorld world) {
        super(app);
        this.world = world;
    }

    @Override
    public boolean usesLogicalCoordinates() {
        return true;
    }

    public WorldSaveManager.SavedWorld getWorld() {
        return world;
    }

    public TextField getNameField() {
        return nameField;
    }

    public String getWorldName() {
        return (nameField != null) ? nameField.getText() : (world != null ? world.name : "New Adventure");
    }

    public String getValidationError() {
        return validationError;
    }

    public int getFormX() { return formX; }
    public int getFormW() { return formW; }
    public int getNameLabelY() { return nameLabelY; }
    public int getCardY() { return cardY; }
    public int getCardH() { return cardH; }

    @Override
    public void init(int width, int height) {
        String savedName = (nameField != null) ? nameField.getText() : null;
        int savedCaret = (nameField != null) ? nameField.getCaretPosition() : 0;
        boolean wasFocused = (nameField != null && focusManager.getFocusedWidget() == nameField);

        super.init(width, height);

        // 0. Header, Label & World Info Card Panel
        titleLabel = new Label("Edit World", 0, GuiLayout.TITLE_Y, width, 20, TextStyle.TITLE, Label.Alignment.CENTER);
        addWidget(titleLabel);

        nameLabel = new Label("World Name", 0, 0, 100, 10, TextStyle.BODY.withColor(0xaaaaaa), Label.Alignment.LEFT);
        addWidget(nameLabel);

        infoCard = new Panel(0, 0, 100, 48);
        if (world != null) {
            String biome = world.biome != null ? world.biome : "Multi-Biome";
            String createdDate = (world.createdAt != null && !world.createdAt.isEmpty()) ? world.createdAt : "Saved";
            String boundsText = (world.isLegacy() || world.worldWidth <= 0 || world.worldDepth <= 0)
                    ? "Bounds: Legacy (Unbounded)"
                    : ("Bounds: " + world.worldWidth + " × " + world.worldDepth + " × " + (world.worldHeight > 0 ? world.worldHeight : 256) + " (Finite)");

            modeLine = new Label("Biome: " + biome + " (Exploration)", 0, 0, 100, 10, TextStyle.BODY, Label.Alignment.LEFT);
            modeLine.setEllipsize(true);
            seedLine = new Label("Seed: " + world.seed + " · Created: " + createdDate, 0, 0, 100, 10, TextStyle.CAPTION, Label.Alignment.LEFT);
            seedLine.setEllipsize(true);
            boundsLine = new Label(boundsText, 0, 0, 100, 10, TextStyle.CAPTION.withColor(0x777777), Label.Alignment.LEFT);
            boundsLine.setEllipsize(true);
            infoCard.addLabel(modeLine);
            infoCard.addLabel(seedLine);
            infoCard.addLabel(boundsLine);
        } else {
            infoCard.setVisible(false);
        }
        addWidget(infoCard);

        validationErrorLabel = new Label("", 0, 0, width, 12, TextStyle.BODY.withColor(0xff4444), Label.Alignment.CENTER);
        validationErrorLabel.setVisible(validationError != null);
        if (validationError != null) {
            validationErrorLabel.setText(validationError);
        }
        addWidget(validationErrorLabel);

        // 1. World Name TextField
        nameField = new TextField(1, 0, 0, 100, GuiLayout.ROW_HEIGHT);
        nameField.setPlaceholder("Enter world name...");
        nameField.setMaxLength(28);
        String initialName = (savedName != null) ? savedName : ((world != null && world.name != null) ? world.name : "New Adventure");
        nameField.setText(initialName);
        if (savedName != null) {
            nameField.setCaretPosition(savedCaret);
        }
        nameField.setOnTextChanged(text -> {
            if (validationError != null && !text.trim().isEmpty()) {
                validationError = null;
                if (validationErrorLabel != null) {
                    validationErrorLabel.setVisible(false);
                }
            }
        });
        nameField.setOnEnterPressed(this::saveAndExit);
        addWidget(nameField);
        if (wasFocused || savedName == null) {
            focusManager.setFocus(nameField);
        }

        // 2. Action Buttons at Bottom (Save | Delete | Cancel)
        saveBtn = new Button(2, "Save", 0, 0, 100, GuiLayout.ROW_HEIGHT, this::saveAndExit);
        addWidget(saveBtn);

        deleteBtn = new Button(3, "Delete", 0, 0, 100, GuiLayout.ROW_HEIGHT, this::promptDeleteWorld);
        addWidget(deleteBtn);

        cancelBtn = new Button(4, "Cancel", 0, 0, 100, GuiLayout.ROW_HEIGHT, this::cancelAndExit);
        addWidget(cancelBtn);

        layout();
    }

    @Override
    public void layout() {
        FontRenderer fr = getFont();

        GuiLayout.Column column = GuiLayout.contentColumn(width, 316, 16);
        this.formX = column.x;
        this.formW = column.width;

        this.nameLabelY = Math.max(30, height / 2 - 76);
        int nameFieldY = nameLabelY + 12;

        if (nameField != null) {
            nameField.setPosition(formX, nameFieldY);
            nameField.setSize(formW, GuiLayout.ROW_HEIGHT);
        }

        // Info Card Geometry
        int padY = 6;
        int bodyH = Math.round(fr.getLineHeight(TextStyle.BODY));
        int capH = Math.round(fr.getLineHeight(TextStyle.CAPTION));
        this.cardH = padY * 2 + bodyH + 4 + capH + 4 + capH;
        this.cardY = nameFieldY + GuiLayout.ROW_HEIGHT + 14;

        // Action Buttons at Bottom (Save | Delete | Cancel)
        int btnH = GuiLayout.ROW_HEIGHT;
        int btnY = height - GuiLayout.BOTTOM_MARGIN;
        GuiLayout.ButtonSlot[] slots = GuiLayout.distributeRow(formX, formW, 3, GuiLayout.GUTTER);

        if (saveBtn != null) {
            saveBtn.setPosition(slots[0].x(), btnY);
            saveBtn.setSize(slots[0].width(), btnH);
        }

        if (deleteBtn != null) {
            deleteBtn.setPosition(slots[1].x(), btnY);
            deleteBtn.setSize(slots[1].width(), btnH);
        }

        if (cancelBtn != null) {
            cancelBtn.setPosition(slots[2].x(), btnY);
            cancelBtn.setSize(slots[2].width(), btnH);
        }

        if (titleLabel != null) {
            titleLabel.setPosition(0, GuiLayout.TITLE_Y);
            titleLabel.setSize(width, 20);
        }
        if (nameLabel != null) {
            nameLabel.setPosition(formX, nameLabelY);
            nameLabel.setSize(100, 10);
        }
        if (infoCard != null) {
            infoCard.setPosition(formX, cardY);
            infoCard.setSize(formW, cardH);
            int cardTextW = Math.max(20, formW - 16);
            if (modeLine != null) {
                modeLine.setPosition(formX + 8, cardY + padY);
                modeLine.setSize(cardTextW, bodyH);
            }
            if (seedLine != null) {
                seedLine.setPosition(formX + 8, cardY + padY + bodyH + 4);
                seedLine.setSize(cardTextW, capH);
            }
            if (boundsLine != null) {
                boundsLine.setPosition(formX + 8, cardY + padY + bodyH + 4 + capH + 4);
                boundsLine.setSize(cardTextW, capH);
            }
        }
        if (validationErrorLabel != null) {
            validationErrorLabel.setPosition(0, cardY + cardH + 8);
            validationErrorLabel.setSize(width, bodyH);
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
        String enteredName = (nameField != null) ? nameField.getText().trim() : "";
        if (enteredName.isEmpty()) {
            validationError = "World name cannot be empty!";
            if (validationErrorLabel != null) {
                validationErrorLabel.setText(validationError);
                validationErrorLabel.setVisible(true);
            }
            return;
        }
        String finalName = enteredName;
        if (world != null && world.worldId != null && !world.worldId.isBlank()) {
            try {
                WorldSaveManager.renameWorld(world.worldId, finalName);
                world.name = finalName;
            } catch (Exception e) {
                System.err.println("[WorldEditScreen] Failed to rename world '" + world.worldId + "': " + e.getMessage());
                if (app != null) {
                    app.pushScreen(new ConfirmScreen(app, "Save Failed",
                            "Could not rename world.\n" + e.getMessage(),
                            "OK", "Close", true, app::popScreen, app::popScreen));
                }
                return;
            }
        }
        if (app != null) {
            app.setScreen(new WorldSelectScreen(app));
        }
    }

    public void promptDeleteWorld() {
        String targetName = (world != null && world.name != null) ? world.name : "this world";
        String targetId = (world != null) ? world.worldId : null;
        String msg = "Are you sure you want to delete\n'" + targetName + "'?\nThis action cannot be undone!";

        ConfirmScreen confirm = new ConfirmScreen(app, "Delete World?", msg, "Delete", "Cancel", true,
                () -> {
                    try {
                        if (targetId != null && !targetId.isBlank()) {
                            WorldSaveManager.deleteWorld(targetId);
                        }
                        if (app != null) {
                            app.setScreen(new WorldSelectScreen(app));
                        }
                    } catch (Exception e) {
                        System.err.println("[WorldEditScreen] Failed to delete world '" + targetId + "': " + e.getMessage());
                        if (app != null) {
                            app.popScreen();
                            app.pushScreen(new ConfirmScreen(app, "Delete Failed",
                                    "Could not delete '" + targetName + "'.\n" + e.getMessage(),
                                    "OK", "Close", true, app::popScreen, app::popScreen));
                        }
                    }
                },
                () -> {
                    if (app != null) {
                        app.popScreen();
                    }
                });

        if (app != null) {
            app.pushScreen(confirm);
        }
    }

    public void cancelAndExit() {
        if (app != null) {
            app.setScreen(new WorldSelectScreen(app));
        }
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        // 1. Background overlay & menu strips
        gui.drawRect(0, 0, width, height, 0.0f, 0.0f, 0.0f, 0.45f);
        gui.drawMenuHeaderFooterStrips(width, height, 32, 42);

        // 2. Render global widgets (titleLabel, nameLabel, infoCard Panel, nameField, Buttons, tooltips)
        super.render(gui, font, mouseX, mouseY, deltaTime);
    }

    @Override
    public void keyPressed(int keyCode, int scanCode, int action, int mods) {
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                cancelAndExit();
                return;
            }
        }
        super.keyPressed(keyCode, scanCode, action, mods);
    }
}

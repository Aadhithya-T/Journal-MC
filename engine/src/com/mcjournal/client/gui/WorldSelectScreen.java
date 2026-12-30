package com.mcjournal.client.gui;

import com.mcjournal.client.MCJournalApp;
import com.mcjournal.client.WorldSaveManager;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * World selection screen supporting multiple UUID-isolated worlds using logical coordinates,
 * global widgets (ListRow, Label, TextField, Button), shared content column geometry,
 * centralized input dispatch, and safe confirmation dialogs.
 */
public class WorldSelectScreen extends Screen {
    private List<WorldSaveManager.SavedWorld> allWorlds = new ArrayList<>();
    private WorldSaveManager.SavedWorld currentWorld;
    private String selectedWorldId = null;
    private boolean isWorldSelected = false;
    private Label titleLabel;
    private Label emptyTitleLabel;
    private Label emptyHintLabel;
    private final List<ListRow> worldRows = new ArrayList<>();
    private TextField searchField;
    private Button playBtn;
    private Button createBtn;
    private Button editBtn;
    private Button deleteBtn;
    private Button cancelBtn;
    private long lastCardClickTime = 0;
    private boolean worldsLoadedFromCtor = false;

    // Cached layout geometry computed in init() and shared across render() and mouseClicked()
    private int colX;
    private int colW;
    private int cardX;
    private int cardY;
    private int cardW;
    private int cardH;
    private int listBottomY;
    private float scrollOffset = 0.0f;
    private float maxScrollOffset = 0.0f;
    private boolean isDraggingScrollbar = false;
    private static final int CARD_GAP = 4;
    private static final int SCROLLBAR_WIDTH = 4;
    private static final int SCROLLBAR_GUTTER = 2;
    private static final float SCROLL_STEP = 28.0f;

    public WorldSelectScreen(MCJournalApp app) {
        super(app);
        reloadWorlds();
        this.worldsLoadedFromCtor = true;
    }

    private void reloadWorlds() {
        try {
            if (WorldSaveManager.hasLegacyGlobalSave(WorldSaveManager.DEFAULT_SAVES_DIR)) {
                WorldSaveManager.migrateLegacyGlobalSave(WorldSaveManager.DEFAULT_SAVES_DIR);
            }
        } catch (Exception e) {
            System.err.println("[WorldSelectScreen] Warning: Legacy save migration failed: " + e.getMessage());
        }
        this.allWorlds = new ArrayList<>(WorldSaveManager.listWorlds());
        if (selectedWorldId != null) {
            this.currentWorld = null;
            for (WorldSaveManager.SavedWorld w : allWorlds) {
                if (selectedWorldId.equals(w.worldId)) {
                    this.currentWorld = w;
                    break;
                }
            }
        }
        if (this.currentWorld == null && !allWorlds.isEmpty()) {
            this.currentWorld = allWorlds.get(0);
            this.selectedWorldId = this.currentWorld.worldId;
        } else if (allWorlds.isEmpty()) {
            this.currentWorld = null;
            this.selectedWorldId = null;
        }
        this.isWorldSelected = (this.currentWorld != null);
    }

    private List<WorldSaveManager.SavedWorld> getFilteredWorlds() {
        if (searchField == null) return allWorlds;
        String query = searchField.getText().trim().toLowerCase();
        if (query.isEmpty()) return allWorlds;
        List<WorldSaveManager.SavedWorld> filtered = new ArrayList<>();
        for (WorldSaveManager.SavedWorld w : allWorlds) {
            if (w.name != null && w.name.toLowerCase().contains(query)) {
                filtered.add(w);
            }
        }
        return filtered;
    }

    @Override
    public boolean usesLogicalCoordinates() {
        return true;
    }

    public WorldSaveManager.SavedWorld getCurrentWorld() {
        return currentWorld;
    }

    public List<WorldSaveManager.SavedWorld> getWorlds() {
        return List.copyOf(allWorlds);
    }

    public boolean isWorldSelected() {
        return isWorldSelected;
    }

    public TextField getSearchField() {
        return searchField;
    }

    @Override
    public void init(int width, int height) {
        String savedQuery = (searchField != null) ? searchField.getText() : null;
        int savedCaret = (searchField != null) ? searchField.getCaretPosition() : 0;
        boolean wasFocused = (searchField != null && focusManager.getFocusedWidget() == searchField);

        super.init(width, height);
        worldRows.clear();
        if (worldsLoadedFromCtor) {
            worldsLoadedFromCtor = false;
        } else {
            reloadWorlds();
        }

        // 0. Header & Empty State Labels
        titleLabel = new Label("Select World", 0, 8, width, 20, TextStyle.TITLE, Label.Alignment.CENTER);
        addWidget(titleLabel);

        emptyTitleLabel = new Label("", 0, 0, width, 20, TextStyle.TITLE.withColor(0xcccccc), Label.Alignment.CENTER);
        emptyTitleLabel.setVisible(false);
        addWidget(emptyTitleLabel);

        emptyHintLabel = new Label("", 0, 0, width, 10, TextStyle.CAPTION, Label.Alignment.CENTER);
        emptyHintLabel.setVisible(false);
        addWidget(emptyHintLabel);

        // 1. Search Field
        searchField = new TextField(1, 0, 0, 100, 18);
        searchField.setPlaceholder("Search worlds...");
        if (savedQuery != null) {
            searchField.setText(savedQuery);
            searchField.setCaretPosition(savedCaret);
        }
        searchField.setOnTextChanged(text -> {
            scrollOffset = 0.0f;
            rebuildWorldRows();
            updateActionButtonStates();
        });
        addWidget(searchField);
        if (wasFocused) {
            focusManager.setFocus(searchField);
        }

        // 2. Action Buttons
        playBtn = new Button(2, "Play World", 0, 0, 100, GuiLayout.ROW_HEIGHT, this::launchSelectedWorld);
        addWidget(playBtn);

        createBtn = new Button(3, "Create New World", 0, 0, 100, GuiLayout.ROW_HEIGHT, () -> {
            if (app != null) app.setScreen(new WorldCreateScreen(app));
        });
        addWidget(createBtn);

        editBtn = new Button(4, "Edit", 0, 0, 100, GuiLayout.ROW_HEIGHT, () -> {
            if (isCurrentWorldVisible() && app != null) {
                app.setScreen(new WorldEditScreen(app, currentWorld));
            }
        });
        addWidget(editBtn);

        deleteBtn = new Button(5, "Delete", 0, 0, 100, GuiLayout.ROW_HEIGHT, this::promptDeleteWorld);
        addWidget(deleteBtn);

        cancelBtn = new Button(6, "Cancel", 0, 0, 100, GuiLayout.ROW_HEIGHT, () -> {
            if (app != null) app.setScreen(new TitleScreen(app));
        });
        addWidget(cancelBtn);

        layout();
    }

    @Override
    public void layout() {
        // Single shared content column for search, world card, and both button rows
        GuiLayout.Column column = GuiLayout.contentColumn(width, 316, 16);
        this.colX = column.x;
        this.colW = column.width;

        // 1. Header Zone: Reserved height ensuring title and search box never collide
        int searchY = 30;
        int searchH = 18;
        if (searchField != null) {
            searchField.setPosition(colX, searchY);
            searchField.setSize(colW, searchH);
        }

        // 2. World Card Geometry (stored once for render and mouse interaction)
        this.cardX = colX;
        this.cardY = 52;
        this.cardW = colW;
        this.cardH = 52;

        // 3. Action Buttons at Bottom (Two uniform rows sharing one column and identical gutters)
        int btnH = GuiLayout.ROW_HEIGHT;
        int gutter = GuiLayout.GUTTER;
        int row2Y = height - GuiLayout.BOTTOM_MARGIN;
        int row1Y = row2Y - btnH - gutter;
        this.listBottomY = row1Y - 6;

        // --- ROW 1 (Play World | Create New World) ---
        GuiLayout.ButtonSlot[] r1 = GuiLayout.distributeRow(colX, colW, 2, gutter);
        if (playBtn != null) {
            playBtn.setPosition(r1[0].x(), row1Y);
            playBtn.setSize(r1[0].width(), btnH);
        }

        if (createBtn != null) {
            createBtn.setPosition(r1[1].x(), row1Y);
            createBtn.setSize(r1[1].width(), btnH);
        }

        // --- ROW 2 (Edit | Delete | Cancel) ---
        GuiLayout.ButtonSlot[] r2 = GuiLayout.distributeRow(colX, colW, 3, gutter);
        if (editBtn != null) {
            editBtn.setPosition(r2[0].x(), row2Y);
            editBtn.setSize(r2[0].width(), btnH);
        }

        if (deleteBtn != null) {
            deleteBtn.setPosition(r2[1].x(), row2Y);
            deleteBtn.setSize(r2[1].width(), btnH);
        }

        if (cancelBtn != null) {
            cancelBtn.setPosition(r2[2].x(), row2Y);
            cancelBtn.setSize(r2[2].width(), btnH);
        }

        if (titleLabel != null) {
            titleLabel.setPosition(0, 8);
            titleLabel.setSize(width, 20);
        }
        if (emptyTitleLabel != null) {
            emptyTitleLabel.setPosition(0, height / 2 - 20);
            emptyTitleLabel.setSize(width, 20);
        }
        if (emptyHintLabel != null) {
            emptyHintLabel.setPosition(0, height / 2);
            emptyHintLabel.setSize(width, 10);
        }

        rebuildWorldRows();
        updateActionButtonStates();
    }

    private void updateActionButtonStates() {
        boolean visibleSelection = isCurrentWorldVisible();
        if (playBtn != null) {
            playBtn.setEnabled(visibleSelection);
        }
        if (editBtn != null) {
            editBtn.setEnabled(visibleSelection);
        }
        if (deleteBtn != null) {
            deleteBtn.setEnabled(visibleSelection);
        }
    }

    private boolean isCurrentWorldVisible() {
        if (currentWorld == null || !isWorldSelected) return false;
        if (searchField == null) return true;
        String query = searchField.getText().trim().toLowerCase();
        if (query.isEmpty()) return true;
        return currentWorld.name != null && currentWorld.name.toLowerCase().contains(query);
    }

    private void updateScrollMetrics(int itemCount) {
        int totalHeight = (itemCount <= 0) ? 0 : (itemCount * cardH + (itemCount - 1) * CARD_GAP);
        int visibleHeight = Math.max(0, listBottomY - cardY);
        maxScrollOffset = Math.max(0.0f, totalHeight - visibleHeight);
        scrollOffset = Math.clamp(scrollOffset, 0.0f, maxScrollOffset);
    }

    private void updateRowPositions() {
        int rowW = (maxScrollOffset > 0.0f) ? Math.max(40, cardW - SCROLLBAR_WIDTH - SCROLLBAR_GUTTER) : cardW;
        for (int i = 0; i < worldRows.size(); i++) {
            ListRow row = worldRows.get(i);
            int y = Math.round(cardY + i * (cardH + CARD_GAP) - scrollOffset);
            row.setPosition(cardX, y);
            row.setSize(rowW, cardH);
            row.setVisible(y + cardH > cardY && y < listBottomY);
        }
    }

    private void rebuildWorldRows() {
        for (ListRow row : worldRows) {
            removeWidget(row);
        }
        worldRows.clear();

        List<WorldSaveManager.SavedWorld> filtered = getFilteredWorlds();
        updateScrollMetrics(filtered.size());

        if (filtered.isEmpty()) {
            if (emptyTitleLabel != null) {
                emptyTitleLabel.setText(allWorlds.isEmpty() ? "No Worlds Found" : "No Matching Worlds");
                emptyTitleLabel.setVisible(true);
            }
            if (emptyHintLabel != null) {
                emptyHintLabel.setText(allWorlds.isEmpty()
                        ? "Click 'Create New World' to begin your adventure."
                        : "Check your search query or clear the filter.");
                emptyHintLabel.setVisible(true);
            }
            return;
        }

        if (emptyTitleLabel != null) emptyTitleLabel.setVisible(false);
        if (emptyHintLabel != null) emptyHintLabel.setVisible(false);

        int rowW = (maxScrollOffset > 0.0f) ? Math.max(40, cardW - SCROLLBAR_WIDTH - SCROLLBAR_GUTTER) : cardW;
        int idx = 0;
        for (WorldSaveManager.SavedWorld world : filtered) {
            int y = Math.round(cardY + idx * (cardH + CARD_GAP) - scrollOffset);
            String worldName = world.name != null ? world.name : "World";
            String createdDate = (world.createdAt != null && !world.createdAt.isEmpty())
                    ? world.createdAt
                    : "Saved";
            String timeStr = createdDate + " · Seed: " + world.seed;
            String modeStr = (world.isLegacy() || world.worldWidth <= 0 || world.worldDepth <= 0)
                    ? "Legacy · Unbounded"
                    : (world.worldWidth + " × " + world.worldDepth + " · Finite World");

            final WorldSaveManager.SavedWorld rowWorld = world;
            ListRow row = new ListRow(idx, worldName, timeStr, cardX, y, rowW, cardH, () -> onWorldRowClicked(rowWorld));
            row.setTertiaryText(modeStr);
            row.setSecondaryColor(0x888888);
            row.setTertiaryColor(0xaaaaaa);
            row.setIcon(36.0f, WorldSelectScreen::renderWorldThumbnail);
            row.setSelected(currentWorld != null && world.worldId != null && world.worldId.equals(currentWorld.worldId) && isWorldSelected);
            row.setVisible(y + cardH > cardY && y < listBottomY);

            worldRows.add(row);
            addWidget(row);
            idx++;
        }
    }

    private void onWorldRowClicked(WorldSaveManager.SavedWorld world) {
        boolean wasSame = (currentWorld != null && world.worldId != null && world.worldId.equals(currentWorld.worldId));
        currentWorld = world;
        selectedWorldId = world.worldId;
        isWorldSelected = true;
        for (ListRow row : worldRows) {
            row.setSelected(false);
        }
        List<WorldSaveManager.SavedWorld> filtered = getFilteredWorlds();
        for (int i = 0; i < worldRows.size() && i < filtered.size(); i++) {
            if (filtered.get(i).worldId != null && filtered.get(i).worldId.equals(selectedWorldId)) {
                worldRows.get(i).setSelected(true);
            }
        }
        updateActionButtonStates();
        long now = System.currentTimeMillis();
        if (wasSame && (now - lastCardClickTime) < 300) {
            launchSelectedWorld();
            return;
        }
        lastCardClickTime = now;
    }

    private static void renderWorldThumbnail(GuiRenderer gui, FontRenderer font,
                                             float iconX, float iconY, float iconSize,
                                             boolean isHovered, boolean isSelected) {
        gui.drawRect(iconX, iconY, iconSize, 16, 0.45f, 0.65f, 0.92f, 1.0f);        // Sky
        gui.drawRect(iconX, iconY + 16, iconSize, 6, 0.35f, 0.68f, 0.22f, 1.0f);    // Grass
        gui.drawRect(iconX, iconY + 22, iconSize, 14, 0.52f, 0.36f, 0.22f, 1.0f);   // Dirt

        // Mini tree
        gui.drawRect(iconX + 16, iconY + 10, 4, 12, 0.40f, 0.26f, 0.12f, 1.0f);    // Trunk
        gui.drawRect(iconX + 12, iconY + 4, 12, 8, 0.28f, 0.58f, 0.18f, 1.0f);     // Leaves

        if (isHovered) {
            gui.drawRect(iconX, iconY, iconSize, iconSize, 0.0f, 0.0f, 0.0f, 0.40f);
            font.drawString(gui, "▶", iconX + 12, iconY + 8, TextStyle.TITLE);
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

    private boolean isPlayable() {
        return isCurrentWorldVisible();
    }

    public float getScrollOffset() {
        return scrollOffset;
    }

    public float getMaxScrollOffset() {
        return maxScrollOffset;
    }

    public int getListBottomY() {
        return listBottomY;
    }

    public void launchSelectedWorld() {
        if (isPlayable() && app != null) {
            app.enterWorld(currentWorld.seed, currentWorld.name, currentWorld.biome, currentWorld);
        }
    }

    public void promptDeleteWorld() {
        if (!isCurrentWorldVisible()) return;

        final String targetId = currentWorld.worldId;
        String worldName = currentWorld.name != null ? currentWorld.name : "this world";
        String prompt = "Are you sure you want to delete\n'" + worldName + "'?\nThis action cannot be undone!";

        ConfirmScreen confirm = new ConfirmScreen(app, "Delete World?", prompt, "Delete", "Cancel", true,
                () -> {
                    try {
                        WorldSaveManager.deleteWorld(targetId);
                        currentWorld = null;
                        selectedWorldId = null;
                        if (app != null) {
                            app.setScreen(new WorldSelectScreen(app));
                        }
                    } catch (Exception e) {
                        System.err.println("[WorldSelectScreen] Failed to delete world '" + targetId + "': " + e.getMessage());
                        if (app != null) {
                            app.popScreen();
                            app.pushScreen(new ConfirmScreen(app, "Delete Failed",
                                    "Could not delete '" + worldName + "'.\n" + e.getMessage(),
                                    "OK", "Close", true, app::popScreen, app::popScreen));
                        }
                    }
                },
                () -> {
                    if (app != null) app.popScreen();
                });

        if (app != null) {
            app.pushScreen(confirm);
        }
    }

    @Override
    public void onReactivated() {
        super.onReactivated();
        init(width, height);
    }

    @Override
    public void update(double mouseX, double mouseY) {
        syncLegacyButtons();
        boolean inListBounds = mouseX >= cardX && mouseX <= cardX + cardW && mouseY >= cardY && mouseY <= listBottomY;
        for (Widget widget : widgets) {
            if (widget instanceof ListRow && !inListBounds) {
                widget.update(-1, -1);
            } else {
                widget.update(mouseX, mouseY);
            }
        }
    }

    private void renderScrollbar(GuiRenderer gui) {
        if (maxScrollOffset <= 0.0f) return;
        int trackX = cardX + cardW - SCROLLBAR_WIDTH;
        int trackY = cardY;
        int trackH = Math.max(1, listBottomY - cardY);
        gui.drawRect(trackX, trackY, SCROLLBAR_WIDTH, trackH, 0.06f, 0.06f, 0.08f, 0.80f);

        float totalH = trackH + maxScrollOffset;
        float thumbH = Math.max(16.0f, trackH * (trackH / totalH));
        float scrollableTrack = Math.max(1.0f, trackH - thumbH);
        float thumbY = trackY + (scrollOffset / maxScrollOffset) * scrollableTrack;
        gui.drawRect(trackX, thumbY, SCROLLBAR_WIDTH, thumbH, 0.55f, 0.55f, 0.62f, 0.90f);
    }

    private void updateScrollFromMouseY(double mouseY) {
        if (maxScrollOffset <= 0.0f) return;
        int trackH = Math.max(1, listBottomY - cardY);
        float totalH = trackH + maxScrollOffset;
        float thumbH = Math.max(16.0f, trackH * (trackH / totalH));
        float scrollableTrack = Math.max(1.0f, trackH - thumbH);
        float rel = (float) Math.clamp(mouseY - cardY - thumbH / 2.0f, 0.0, scrollableTrack);
        scrollOffset = (rel / scrollableTrack) * maxScrollOffset;
        updateRowPositions();
    }

    @Override
    public void render(GuiRenderer gui, FontRenderer font, double mouseX, double mouseY, float deltaTime) {
        if (font != null) { this.font = font; }
        syncLegacyButtons();

        // 1. Semi-transparent backdrop and header/footer strips
        gui.drawRect(0, 0, width, height, 0.0f, 0.0f, 0.0f, 0.40f);
        gui.drawMenuHeaderFooterStrips(width, height, 48, 56);

        // 2. Render non-row widgets (title, search, empty state, buttons)
        for (Widget widget : widgets) {
            if (widget.isVisible() && !(widget instanceof ListRow)) {
                widget.render(gui, font, mouseX, mouseY, deltaTime);
            }
        }

        // 3. Render scrollable ListRow world cards clipped to list viewport
        if (!worldRows.isEmpty() && listBottomY > cardY) {
            gui.beginScissor(cardX - 2, cardY - 1, cardW + 4, listBottomY - cardY + 2);
            try {
                for (ListRow row : worldRows) {
                    if (row.isVisible()) {
                        row.render(gui, font, mouseX, mouseY, deltaTime);
                    }
                }
            } finally {
                gui.endScissor();
            }
            renderScrollbar(gui);
        }

        // 4. Render tooltips on top of all widgets
        for (Widget widget : widgets) {
            if (widget.isVisible() && widget.isHovered()) {
                widget.renderTooltip(gui, font, mouseX, mouseY, width, height);
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        syncLegacyButtons();

        if (button == 0 && maxScrollOffset > 0.0f) {
            int trackX = cardX + cardW - SCROLLBAR_WIDTH;
            if (mouseX >= trackX && mouseX <= trackX + SCROLLBAR_WIDTH && mouseY >= cardY && mouseY <= listBottomY) {
                isDraggingScrollbar = true;
                updateScrollFromMouseY(mouseY);
                return true;
            }
        }

        boolean inListBounds = mouseX >= cardX && mouseX <= cardX + cardW && mouseY >= cardY && mouseY <= listBottomY;
        if (!inListBounds) {
            // Skip clipped ListRows when clicking outside the list viewport
            List<Widget> nonRowWidgets = new ArrayList<>();
            for (Widget w : widgets) {
                if (!(w instanceof ListRow)) nonRowWidgets.add(w);
            }
            focusManager.handleClick(nonRowWidgets, mouseX, mouseY);
            for (int i = nonRowWidgets.size() - 1; i >= 0; i--) {
                Widget widget = nonRowWidgets.get(i);
                if (widget.isVisible() && widget.isEnabled() && widget.isMouseOver(mouseX, mouseY)) {
                    if (widget.mouseClicked(mouseX, mouseY, button)) {
                        return true;
                    }
                }
            }
            return false;
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && isDraggingScrollbar) {
            isDraggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == 0 && isDraggingScrollbar) {
            updateScrollFromMouseY(mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollDelta) {
        if (maxScrollOffset > 0.0f && mouseX >= cardX && mouseX <= cardX + cardW && mouseY >= cardY && mouseY <= listBottomY) {
            scrollOffset = Math.clamp(scrollOffset - (float) (scrollDelta * SCROLL_STEP), 0.0f, maxScrollOffset);
            updateRowPositions();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollDelta);
    }

    @Override
    public void keyPressed(int keyCode, int scanCode, int action, int mods) {
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                Widget focused = focusManager.getFocusedWidget();
                if (focused instanceof Button || focused instanceof ListRow) {
                    super.keyPressed(keyCode, scanCode, action, mods);
                    return;
                }
                if (isPlayable()) {
                    launchSelectedWorld();
                    return;
                }
            } else if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                if (app != null) app.setScreen(new TitleScreen(app));
                return;
            }
        }
        super.keyPressed(keyCode, scanCode, action, mods);
    }
    public int getColX() { return colX; }
    public int getColW() { return colW; }
    public int getCardX() { return cardX; }
    public int getCardY() { return cardY; }
    public int getCardW() { return cardW; }
    public int getCardH() { return cardH; }
}
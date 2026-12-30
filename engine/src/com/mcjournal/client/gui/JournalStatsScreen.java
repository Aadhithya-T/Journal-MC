package com.mcjournal.client.gui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mcjournal.client.AtmosphericTimeSystem;
import com.mcjournal.client.MCJournalApp;
import com.mcjournal.client.Player;
import com.mcjournal.client.WorldSaveManager;
import com.mcjournal.client.WorldSession;
import com.mcjournal.storage.WorldStorageDirectory;
import com.mcjournal.world.WorldConfiguration;
import com.mcjournal.world.fauna.FaunaSighting;
import com.mcjournal.world.fauna.FaunaSpecies;
import com.mcjournal.world.fauna.FaunaSystem;
import com.mcjournal.world.landmark.LandmarkRegistry;
import com.mcjournal.world.landmark.WorldLandmark;
import org.lwjgl.glfw.GLFW;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Adventurer's Journal & World Statistics Screen.
 * Composed entirely from global widgets (Panel, Label, Button, TextField, ListRow) with 4 tabs:
 * - Overview: live world bounds, solar day/time, player coordinates & elevation
 * - Entries: persistent per-world field notes stored in journal/entries/entries.json
 * - Landmarks: discovered and registered POIs from LandmarkRegistry
 * - Fauna: recorded wildlife sightings from FaunaSystem
 */
public class JournalStatsScreen extends Screen {
    public enum Tab {
        OVERVIEW,
        ENTRIES,
        LANDMARKS,
        FAUNA
    }

    public record JournalEntry(long day, String createdAt, String text) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type ENTRY_LIST_TYPE = new TypeToken<List<JournalEntry>>() {}.getType();
    private static final String ENTRIES_FILENAME = "entries.json";
    private static final int LIST_ROW_H = 34;
    private static final int LIST_GAP = 4;
    private static final float SCROLL_STEP = 24.0f;

    private final Screen parentScreen;
    private Tab activeTab = Tab.OVERVIEW;

    private Label titleLabel;
    private Button overviewTabBtn;
    private Button entriesTabBtn;
    private Button landmarksTabBtn;
    private Button faunaTabBtn;

    // Overview tab panels
    private Panel chronicleCard;
    private Label worldLine;
    private Label biomeLine;
    private Label boundsLine;
    private Panel timelineCard;
    private Label ageLine;
    private Label clockLine;
    private Label ticksLine;
    private Panel explorerCard;
    private Label statusLine;
    private Label posLine;
    private Label elevationLine;

    // Entries tab widgets
    private TextField entryField;
    private Button addEntryBtn;
    private final List<JournalEntry> journalEntries = new ArrayList<>();
    private String loadedEntriesWorldId = null;

    // Shared scrollable list state for Entries / Landmarks / Fauna tabs
    private final List<ListRow> tabRows = new ArrayList<>();
    private Label emptyListLabel;
    private float scrollOffset = 0.0f;
    private float maxScrollOffset = 0.0f;
    private int listX = 0;
    private int listY = 0;
    private int listW = 320;
    private int listBottomY = 196;

    private Button backBtn;

    public JournalStatsScreen(MCJournalApp app, Screen parentScreen) {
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

    public Tab getActiveTab() {
        return activeTab;
    }

    public void setActiveTab(Tab tab) {
        if (tab == null || tab == activeTab) return;
        this.activeTab = tab;
        this.scrollOffset = 0.0f;
        updateTabVisibility();
        rebuildTabRows();
    }

    @Override
    public void init(int width, int height) {
        String draftEntry = (entryField != null) ? entryField.getText() : "";
        super.init(width, height);
        tabRows.clear();

        // 1. Overview Panel Cards (added first for optimal draw-call batching)
        chronicleCard = new Panel(0, 0, 320, 42);
        worldLine = makeCardLabel(TextStyle.BODY.withShadow(false));
        biomeLine = makeCardLabel(TextStyle.CAPTION.withColor(0xcccccc));
        boundsLine = makeCardLabel(TextStyle.CAPTION.withColor(0xaaaaaa));
        chronicleCard.addLabel(worldLine);
        chronicleCard.addLabel(biomeLine);
        chronicleCard.addLabel(boundsLine);
        addWidget(chronicleCard);

        timelineCard = new Panel(0, 0, 320, 42);
        ageLine = makeCardLabel(TextStyle.BODY.withShadow(false));
        clockLine = makeCardLabel(TextStyle.CAPTION.withColor(0xcccccc));
        ticksLine = makeCardLabel(TextStyle.CAPTION.withColor(0xaaaaaa));
        timelineCard.addLabel(ageLine);
        timelineCard.addLabel(clockLine);
        timelineCard.addLabel(ticksLine);
        addWidget(timelineCard);

        explorerCard = new Panel(0, 0, 320, 42);
        statusLine = makeCardLabel(TextStyle.BODY.withShadow(false));
        posLine = makeCardLabel(TextStyle.CAPTION.withColor(0xcccccc));
        elevationLine = makeCardLabel(TextStyle.CAPTION.withColor(0xaaaaaa));
        explorerCard.addLabel(statusLine);
        explorerCard.addLabel(posLine);
        explorerCard.addLabel(elevationLine);
        addWidget(explorerCard);

        // 2. Header & Empty List State Labels
        titleLabel = new Label("Journal & Statistics", 0, 8, width, 20, TextStyle.TITLE, Label.Alignment.CENTER);
        addWidget(titleLabel);

        emptyListLabel = new Label("", 0, 0, 300, 14, TextStyle.CAPTION.withColor(0xbbbbbb), Label.Alignment.CENTER);
        emptyListLabel.setEllipsize(true);
        emptyListLabel.setVisible(false);
        addWidget(emptyListLabel);

        // 3. Tab Navigation Buttons
        overviewTabBtn = new Button(10, "Overview", 0, 0, 76, 18, () -> setActiveTab(Tab.OVERVIEW));
        entriesTabBtn = new Button(11, "Entries", 0, 0, 76, 18, () -> setActiveTab(Tab.ENTRIES));
        landmarksTabBtn = new Button(12, "Landmarks", 0, 0, 76, 18, () -> setActiveTab(Tab.LANDMARKS));
        faunaTabBtn = new Button(13, "Fauna", 0, 0, 76, 18, () -> setActiveTab(Tab.FAUNA));
        addWidget(overviewTabBtn);
        addWidget(entriesTabBtn);
        addWidget(landmarksTabBtn);
        addWidget(faunaTabBtn);

        // 4. Entries Composer Controls
        entryField = new TextField(20, 0, 0, 220, 18);
        entryField.setMaxLength(120);
        entryField.setPlaceholder("Write a field note...");
        if (!draftEntry.isEmpty()) {
            entryField.setText(draftEntry);
        }
        entryField.setOnEnterPressed(this::addEntryFromField);
        addWidget(entryField);

        addEntryBtn = new Button(21, "Add Note", 0, 0, 76, 18, this::addEntryFromField);
        addWidget(addEntryBtn);

        // 5. Back Button
        backBtn = new Button(1, "Back", 0, 0, 200, 20, this::returnToParent);
        addWidget(backBtn);
        focusManager.setFocus(backBtn);

        loadJournalEntriesIfNeeded();
        layout();
        updateTabVisibility();
        rebuildTabRows();
    }

    private static Label makeCardLabel(TextStyle style) {
        Label lbl = new Label("", 0, 0, 304, 10, style, Label.Alignment.LEFT);
        lbl.setEllipsize(true);
        return lbl;
    }

    @Override
    public void layout() {
        if (titleLabel != null) {
            titleLabel.setPosition(0, 8);
            titleLabel.setSize(width, 20);
        }

        GuiLayout.Column col = GuiLayout.contentColumn(width, 320, 12);
        this.listX = col.x;
        this.listW = col.width;
        this.listBottomY = height - 42;

        // Tab Row (y = 36..54)
        int tabY = 36;
        int tabH = 18;
        GuiLayout.ButtonSlot[] tabs = GuiLayout.distributeRow(col.x, col.width, 4, GuiLayout.GUTTER);
        if (overviewTabBtn != null) {
            overviewTabBtn.setPosition(tabs[0].x(), tabY);
            overviewTabBtn.setSize(tabs[0].width(), tabH);
        }
        if (entriesTabBtn != null) {
            entriesTabBtn.setPosition(tabs[1].x(), tabY);
            entriesTabBtn.setSize(tabs[1].width(), tabH);
        }
        if (landmarksTabBtn != null) {
            landmarksTabBtn.setPosition(tabs[2].x(), tabY);
            landmarksTabBtn.setSize(tabs[2].width(), tabH);
        }
        if (faunaTabBtn != null) {
            faunaTabBtn.setPosition(tabs[3].x(), tabY);
            faunaTabBtn.setSize(tabs[3].width(), tabH);
        }

        // Overview cards (y = 58..192, fitting comfortably inside 240p)
        int cardTextW = Math.max(20, col.width - 16);
        int cH = 42;
        int cGap = 4;
        int c1Y = 58;
        int c2Y = c1Y + cH + cGap;
        int c3Y = c2Y + cH + cGap;

        if (chronicleCard != null) {
            chronicleCard.setPosition(col.x, c1Y);
            chronicleCard.setSize(col.width, cH);
            worldLine.setPosition(col.x + 8, c1Y + 5);
            worldLine.setSize(cardTextW, 10);
            biomeLine.setPosition(col.x + 8, c1Y + 17);
            biomeLine.setSize(cardTextW, 10);
            boundsLine.setPosition(col.x + 8, c1Y + 29);
            boundsLine.setSize(cardTextW, 10);
        }
        if (timelineCard != null) {
            timelineCard.setPosition(col.x, c2Y);
            timelineCard.setSize(col.width, cH);
            ageLine.setPosition(col.x + 8, c2Y + 5);
            ageLine.setSize(cardTextW, 10);
            clockLine.setPosition(col.x + 8, c2Y + 17);
            clockLine.setSize(cardTextW, 10);
            ticksLine.setPosition(col.x + 8, c2Y + 29);
            ticksLine.setSize(cardTextW, 10);
        }
        if (explorerCard != null) {
            explorerCard.setPosition(col.x, c3Y);
            explorerCard.setSize(col.width, cH);
            statusLine.setPosition(col.x + 8, c3Y + 5);
            statusLine.setSize(cardTextW, 10);
            posLine.setPosition(col.x + 8, c3Y + 17);
            posLine.setSize(cardTextW, 10);
            elevationLine.setPosition(col.x + 8, c3Y + 29);
            elevationLine.setSize(cardTextW, 10);
        }

        // Entries composer (y = 58..76)
        int addW = 70;
        int fieldW = Math.max(80, col.width - addW - GuiLayout.GUTTER);
        if (entryField != null) {
            entryField.setPosition(col.x, 58);
            entryField.setSize(fieldW, 18);
        }
        if (addEntryBtn != null) {
            addEntryBtn.setPosition(col.x + fieldW + GuiLayout.GUTTER, 58);
            addEntryBtn.setSize(addW, 18);
        }

        this.listY = (activeTab == Tab.ENTRIES) ? 80 : 58;
        if (emptyListLabel != null) {
            emptyListLabel.setPosition(col.x, listY + Math.max(8, (listBottomY - listY - 14) / 2));
            emptyListLabel.setSize(col.width, 14);
        }

        updateListPositions();

        int btnW = Math.min(200, width - 24);
        int btnH = 20;
        if (backBtn != null) {
            backBtn.setPosition(GuiLayout.centerX(width, btnW), height - 28);
            backBtn.setSize(btnW, btnH);
        }
    }

    private void updateTabVisibility() {
        boolean isOverview = (activeTab == Tab.OVERVIEW);
        boolean isEntries = (activeTab == Tab.ENTRIES);
        if (chronicleCard != null) chronicleCard.setVisible(isOverview);
        if (timelineCard != null) timelineCard.setVisible(isOverview);
        if (explorerCard != null) explorerCard.setVisible(isOverview);
        if (entryField != null) entryField.setVisible(isEntries);
        if (addEntryBtn != null) addEntryBtn.setVisible(isEntries);
        if (overviewTabBtn != null) overviewTabBtn.setEnabled(activeTab != Tab.OVERVIEW);
        if (entriesTabBtn != null) entriesTabBtn.setEnabled(activeTab != Tab.ENTRIES);
        if (landmarksTabBtn != null) landmarksTabBtn.setEnabled(activeTab != Tab.LANDMARKS);
        if (faunaTabBtn != null) faunaTabBtn.setEnabled(activeTab != Tab.FAUNA);
        this.listY = isEntries ? 80 : 58;
        if (emptyListLabel != null) {
            emptyListLabel.setVisible(false);
            emptyListLabel.setPosition(listX, listY + Math.max(8, (listBottomY - listY - 14) / 2));
        }
    }

    private File resolveEntriesFile() {
        if (app == null || app.getWorldSession() == null) return null;
        WorldStorageDirectory dir = app.getWorldSession().getStorageDirectory();
        if (dir == null) return null;
        return new File(dir.getJournalEntriesDir(), ENTRIES_FILENAME);
    }

    private void loadJournalEntriesIfNeeded() {
        if (app == null || app.getWorldSession() == null) return;
        String worldId = app.getWorldSession().getWorldId();
        if (worldId == null || worldId.equals(loadedEntriesWorldId)) return;
        loadedEntriesWorldId = worldId;
        journalEntries.clear();

        File file = resolveEntriesFile();
        if (file == null || !file.exists()) return;
        String json = WorldStorageDirectory.readStringSafe(file);
        if (json == null || json.isBlank()) return;
        try {
            List<JournalEntry> loaded = GSON.fromJson(json, ENTRY_LIST_TYPE);
            if (loaded != null) {
                for (JournalEntry e : loaded) {
                    if (e != null && e.text() != null && !e.text().isBlank()) {
                        journalEntries.add(e);
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[JournalStatsScreen] Failed to read journal entries: " + e.getMessage());
        }
    }

    private void saveJournalEntries() {
        File file = resolveEntriesFile();
        if (file == null) return;
        try {
            WorldStorageDirectory.writeStringAtomic(file, GSON.toJson(journalEntries));
        } catch (IOException e) {
            System.err.println("[JournalStatsScreen] Failed to save journal entries: " + e.getMessage());
        }
    }

    public void addEntry(String noteText) {
        String trimmed = (noteText != null) ? noteText.trim() : "";
        if (trimmed.isEmpty()) return;
        long day = 1;
        if (app != null && app.getAtmosphericSystem() != null) {
            day = (long) Math.floor(Math.max(0.0, app.getAtmosphericSystem().getWorldTimeTicks()) / 24000.0) + 1;
        }
        String timestamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        journalEntries.add(0, new JournalEntry(day, timestamp, trimmed));
        saveJournalEntries();
        if (activeTab == Tab.ENTRIES) {
            scrollOffset = 0.0f;
            rebuildTabRows();
        }
    }

    private void addEntryFromField() {
        if (entryField == null) return;
        String text = entryField.getText();
        if (text.trim().isEmpty()) return;
        addEntry(text);
        entryField.setText("");
    }

    private void rebuildTabRows() {
        for (ListRow row : tabRows) {
            removeWidget(row);
        }
        tabRows.clear();

        if (activeTab == Tab.OVERVIEW) {
            maxScrollOffset = 0.0f;
            if (emptyListLabel != null) emptyListLabel.setVisible(false);
            return;
        }

        if (activeTab == Tab.ENTRIES) {
            loadJournalEntriesIfNeeded();
            if (journalEntries.isEmpty()) {
                showEmptyLabel("No journal entries yet. Record your first note above!");
                return;
            }
            hideEmptyLabel();
            for (int i = 0; i < journalEntries.size(); i++) {
                JournalEntry e = journalEntries.get(i);
                String header = "Day " + e.day() + " · " + (e.createdAt() != null ? e.createdAt() : "Saved");
                ListRow row = new ListRow(i, e.text(), header, listX, listY, listW, LIST_ROW_H, null);
                tabRows.add(row);
                addWidget(row);
            }
        } else if (activeTab == Tab.LANDMARKS) {
            LandmarkRegistry reg = (app != null && app.getWorldSession() != null)
                    ? app.getWorldSession().getLandmarkRegistry()
                    : null;
            List<WorldLandmark> all = (reg != null) ? new ArrayList<>(reg.getAll()) : List.of();
            if (all.isEmpty()) {
                showEmptyLabel("No landmarks recorded in this world yet.");
                return;
            }
            all.sort(Comparator.comparing((WorldLandmark lm) -> !lm.isDiscovered()).thenComparing(WorldLandmark::getName));
            hideEmptyLabel();
            Player player = (app != null) ? app.getPlayer() : null;
            for (int i = 0; i < all.size(); i++) {
                WorldLandmark lm = all.get(i);
                String dist = (player != null)
                        ? String.format(" · %.0fm", lm.distanceTo(player.getX(), player.getY(), player.getZ()))
                        : "";
                String sub = lm.getLandmarkType().name() + " · " + lm.getDiscoveryState().name()
                        + String.format(" (%.0f, %.0f, %.0f)", lm.getX(), lm.getY(), lm.getZ()) + dist;
                ListRow row = new ListRow(i, lm.getName(), sub, listX, listY, listW, LIST_ROW_H, null);
                tabRows.add(row);
                addWidget(row);
            }
        } else if (activeTab == Tab.FAUNA) {
            FaunaSystem fs = (app != null && app.getWorldSession() != null)
                    ? app.getWorldSession().getFaunaSystem()
                    : null;
            Map<String, FaunaSighting> sightings = (fs != null) ? fs.getSightings() : Map.of();
            if (sightings.isEmpty()) {
                showEmptyLabel("No fauna sightings recorded yet. Explore biomes!");
                return;
            }
            hideEmptyLabel();
            int idx = 0;
            for (FaunaSighting s : sightings.values()) {
                FaunaSpecies sp = fs.getRegistry().getSpecies(s.speciesId());
                String displayName = (sp != null) ? sp.displayName() : s.speciesId();
                String sub = "First Day " + Math.max(1, s.firstSeenDay()) + " · Seen " + s.sightingCount()
                        + "x · " + s.biomeId() + String.format(" (%.0f, %.0f)", s.lastSeenX(), s.lastSeenZ());
                ListRow row = new ListRow(idx++, displayName, sub, listX, listY, listW, LIST_ROW_H, null);
                tabRows.add(row);
                addWidget(row);
            }
        }

        updateListPositions();
    }

    private void showEmptyLabel(String text) {
        maxScrollOffset = 0.0f;
        if (emptyListLabel != null) {
            emptyListLabel.setText(text);
            emptyListLabel.setVisible(true);
        }
    }

    private void hideEmptyLabel() {
        if (emptyListLabel != null) {
            emptyListLabel.setVisible(false);
        }
    }

    private void updateListPositions() {
        int count = tabRows.size();
        int totalH = (count <= 0) ? 0 : count * LIST_ROW_H + (count - 1) * LIST_GAP;
        int viewH = Math.max(0, listBottomY - listY);
        maxScrollOffset = Math.max(0.0f, totalH - viewH);
        scrollOffset = Math.clamp(scrollOffset, 0.0f, maxScrollOffset);
        for (int i = 0; i < count; i++) {
            ListRow row = tabRows.get(i);
            int ry = Math.round(listY + i * (LIST_ROW_H + LIST_GAP) - scrollOffset);
            row.setPosition(listX, ry);
            row.setSize(listW, LIST_ROW_H);
            row.setVisible(ry + LIST_ROW_H > listY && ry < listBottomY);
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

    public void returnToParent() {
        if (app != null) {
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
        gui.drawMenuHeaderFooterStrips(width, height, 32, 36);

        // 2. Refresh Overview cards with live data
        if (activeTab == Tab.OVERVIEW) {
            populateOverviewCards();
        }

        // 3. Render non-row widgets
        for (Widget widget : widgets) {
            if (widget.isVisible() && !(widget instanceof ListRow)) {
                widget.render(gui, font, mouseX, mouseY, deltaTime);
            }
        }

        // 4. Render clipped ListRows for Entries / Landmarks / Fauna tabs
        if (!tabRows.isEmpty() && listBottomY > listY) {
            gui.beginScissor(listX - 2, listY - 1, listW + 4, listBottomY - listY + 2);
            try {
                for (ListRow row : tabRows) {
                    if (row.isVisible()) {
                        row.render(gui, font, mouseX, mouseY, deltaTime);
                    }
                }
            } finally {
                gui.endScissor();
            }
        }

        // 5. Render tooltips
        for (Widget widget : widgets) {
            if (widget.isVisible() && widget.isHovered()) {
                widget.renderTooltip(gui, font, mouseX, mouseY, width, height);
            }
        }
    }

    public int getListY() {
        return listY;
    }

    public int getListBottomY() {
        return listBottomY;
    }

    private void populateOverviewCards() {
        boolean inWorld = false;
        boolean hasSavedFallback = false;
        String worldName = "No World Loaded";
        String biome = "—";
        long seed = 0;
        long days = 0;
        double worldTimeTicks = 0.0;
        boolean isDay = true;
        float playerX = 0.0f;
        float playerY = 0.0f;
        float playerZ = 0.0f;
        String boundsText = "—";

        if (app != null) {
            WorldSession ws = app.getWorldSession();
            AtmosphericTimeSystem atmo = app.getAtmosphericSystem();
            Player player = app.getPlayer();

            if (ws != null && ws.isInWorld()) {
                inWorld = true;
                worldName = ws.getCurrentWorldName();
                biome = ws.getCurrentBiome();
                seed = ws.getCurrentSeed();
                boundsText = "2500 x 2500 x 256 (Finite)";
                if (ws.getChunkManager() != null && ws.getChunkManager().getWorldBounds() != null) {
                    WorldConfiguration cfg = ws.getChunkManager().getWorldBounds().getConfig();
                    boundsText = cfg.width() + " x " + cfg.depth() + " x " + cfg.height() + " (Finite)";
                }
                if (atmo != null) {
                    worldTimeTicks = atmo.getWorldTimeTicks();
                    days = (long) Math.floor(Math.max(0.0, worldTimeTicks) / 24000.0) + 1;
                    isDay = atmo.isDay();
                } else {
                    days = 1;
                }
                if (player != null) {
                    playerX = player.getX();
                    playerY = player.getY();
                    playerZ = player.getZ();
                }
            } else {
                List<WorldSaveManager.SavedWorld> worlds = WorldSaveManager.listWorlds();
                WorldSaveManager.SavedWorld saved = worlds.isEmpty() ? null : worlds.get(0);
                if (saved != null) {
                    hasSavedFallback = true;
                    worldName = saved.name;
                    biome = saved.biome;
                    seed = saved.seed;
                    worldTimeTicks = saved.worldTime;
                    days = (long) Math.floor(Math.max(0.0, worldTimeTicks) / 24000.0) + 1;
                    long timeOfDay = (long) (worldTimeTicks % 24000.0);
                    isDay = (timeOfDay >= 0 && timeOfDay < 12000);
                    playerX = saved.playerX;
                    playerY = saved.playerY;
                    playerZ = saved.playerZ;
                    boundsText = (saved.isLegacy() || saved.worldWidth <= 0 || saved.worldDepth <= 0)
                            ? "Legacy (Unbounded)"
                            : (saved.worldWidth + " x " + saved.worldDepth + " x " + (saved.worldHeight > 0 ? saved.worldHeight : 256) + " (Finite)");
                }
            }
        }

        if (worldLine != null) {
            if (inWorld || hasSavedFallback) {
                worldLine.setText("§6World:§r " + worldName + "  (Seed: " + seed + ")");
            } else {
                worldLine.setText("§6World:§r " + worldName);
            }
            biomeLine.setText("§7Biome:§r " + biome + "  |  §7Mode:§r Exploration");
            boundsLine.setText("§7Boundaries:§r " + boundsText);
        }
        if (ageLine != null) {
            if (inWorld || hasSavedFallback) {
                ageLine.setText("§eWorld Day:§r Day " + days);
                long timeOfDay = (long) (worldTimeTicks % 24000.0);
                String cycleStatus = isDay ? "Daylight (" + timeOfDay + " ticks)" : "Nightfall (" + timeOfDay + " ticks)";
                clockLine.setText("§7Solar Clock:§r " + cycleStatus);
                ticksLine.setText("§7Total Simulation Ticks:§r " + String.format("%.0f", worldTimeTicks));
            } else {
                ageLine.setText("§eWorld Day:§r —");
                clockLine.setText("§7Solar Clock:§r No active world");
                ticksLine.setText("§7Total Simulation Ticks:§r 0");
            }
        }
        if (statusLine != null) {
            if (inWorld) {
                statusLine.setText("§aExplorer Status:§r Active");
            } else if (hasSavedFallback) {
                statusLine.setText("§eExplorer Status:§r Saved Preview (Not In World)");
            } else {
                statusLine.setText("§7Explorer Status:§r No World Loaded");
            }
            if (inWorld || hasSavedFallback) {
                posLine.setText("§7Position:§r " + String.format("X: %.1f, Y: %.1f, Z: %.1f", playerX, playerY, playerZ));
                int seaLevelDelta = (int) (playerY - 64.0f);
                String seaStr = (seaLevelDelta >= 0 ? "+" : "") + seaLevelDelta + "m relative to sea level";
                elevationLine.setText("§7Elevation:§r " + seaStr);
            } else {
                posLine.setText("§7Position:§r —");
                elevationLine.setText("§7Elevation:§r —");
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollDelta) {
        if (maxScrollOffset > 0.0f && mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listBottomY) {
            scrollOffset = Math.clamp(scrollOffset - (float) (scrollDelta * SCROLL_STEP), 0.0f, maxScrollOffset);
            updateListPositions();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollDelta);
    }

    @Override
    public void keyPressed(int keyCode, int scanCode, int action, int mods) {
        Widget focused = focusManager.getFocusedWidget();
        if (action == GLFW.GLFW_PRESS) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                returnToParent();
                return;
            }
            if (keyCode == GLFW.GLFW_KEY_J && !(focused instanceof TextField)) {
                returnToParent();
                return;
            }
            if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                    && !(focused instanceof TextField) && !(focused instanceof Button)) {
                returnToParent();
                return;
            }
        }
        super.keyPressed(keyCode, scanCode, action, mods);
    }
}

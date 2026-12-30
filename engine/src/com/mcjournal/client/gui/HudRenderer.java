package com.mcjournal.client.gui;

import com.mcjournal.block.BlockStateRegistry;
import com.mcjournal.block.BlockType;
import com.mcjournal.block.Blocks;
import com.mcjournal.client.Player;
import com.mcjournal.client.TextureAtlas;

/**
 * Dedicated HUD rendering system for Journal-MC.
 * Renders in virtual logical coordinates (respecting GuiScaleManager)
 * and batches all draw calls through GuiRenderer.
 *
 * Implements:
 * - 9-slot exploration hotbar with dark stone foundation, recessed slots, and luminous gold selected frame
 * - Structured World Information Panel with frosted slate card styling and string caching
 * - Centered crosshair with target dot and connected contextual target block tooltip
 * - Active held-item rendering and count badges
 */
public class HudRenderer {
    private final HudContext context = new HudContext();

    // Cached string fields to avoid per-frame string allocations
    private int cachedFps = -1;
    private String cachedFpsStr = "";

    private int cachedCoordX = Integer.MIN_VALUE;
    private int cachedCoordY = Integer.MIN_VALUE;
    private int cachedCoordZ = Integer.MIN_VALUE;
    private String cachedCoordStr = "";

    private String cachedBiome = "";
    private String cachedBiomeStr = "";

    private long cachedDay = -1;
    private boolean cachedIsDay = true;
    private String cachedSolarTimeStr = "";

    // Ephemeral in-game notifications (e.g. Screenshot capture toast)
    private String notificationText = null;
    private float notificationTimer = 0.0f;

    // Held-item name popup when switching hotbar slots or item changes
    private int lastSelectedSlot = -1;
    private byte lastSelectedBlockId = -1;
    private String heldItemPopupText = null;
    private float heldItemPopupTimer = 0.0f;

    // Cached F3 debug overlay strings
    private int dbgFps = -1;
    private int dbgTps = -1;
    private int dbgLoaded = -1;
    private int dbgVisible = -1;
    private int dbgGen = -1;
    private int dbgMesh = -1;
    private int dbgDirty = -1;
    private int dbgDraws = -1;
    private long dbgVerts = -1;
    private int dbgUploads = -1;
    private int dbgFluids = -1;
    private int dbgMode = -1;
    private String dbgLinePerf = "";
    private String dbgLineChunks = "";
    private String dbgLineGpu = "";
    private String dbgLineTiming = "";
    private String dbgLineMode = "";

    public void setNotification(String text) {
        this.notificationText = text;
        this.notificationTimer = 3.0f;
    }

    public void update(float deltaTime) {
        if (notificationTimer > 0.0f) {
            notificationTimer -= deltaTime;
            if (notificationTimer <= 0.0f) {
                notificationText = null;
            }
        }
        if (heldItemPopupTimer > 0.0f) {
            heldItemPopupTimer -= deltaTime;
            if (heldItemPopupTimer <= 0.0f) {
                heldItemPopupText = null;
            }
        }
    }

    public HudRenderer() {}

    public HudContext getContext() {
        return context;
    }

    public void init() {
        // Idempotent initialization
        resetStringCaches();
    }

    public void resetStringCaches() {
        cachedFps = -1;
        cachedCoordX = Integer.MIN_VALUE;
        cachedBiome = "";
        cachedDay = -1;
        lastSelectedSlot = -1;
        lastSelectedBlockId = -1;
        heldItemPopupText = null;
        heldItemPopupTimer = 0.0f;
        dbgFps = -1;
        dbgMode = -1;
    }

    /**
     * Main HUD rendering entry point.
     * Expects GuiRenderer to be active (within begin/end).
     */
    public void render(GuiRenderer gui, FontRenderer font, HudContext ctx) {
        if (ctx == null || ctx.settings == null || !ctx.settings.showHud) {
            return;
        }

        int width = ctx.screenWidth;
        int height = ctx.screenHeight;

        // 1. Crosshair & Contextual Target Feedback (Center)
        if (ctx.settings.showCrosshair) {
            renderCrosshair(gui, width, height, ctx.hasTarget());
            if (ctx.hasTarget()) {
                renderTargetTooltip(gui, font, ctx, width, height);
            }
        }

        // 2. Hotbar & Held-Item Popup (Bottom Center)
        if (ctx.hasPlayer()) {
            updateHeldItemPopup(ctx.player);
            renderHotbar(gui, font, ctx, width, height);
            if (heldItemPopupText != null && heldItemPopupTimer > 0.0f) {
                renderHeldItemPopup(gui, font, width, height);
            }
        }

        // 3. World Information Panel (Top Left)
        if (ctx.hasPlayer() || ctx.settings.showFps || ctx.settings.showCoordinates) {
            renderWorldInfo(gui, font, ctx, width, height);
        }

        // 4. F3 Engine Debug Telemetry Overlay (Top Right)
        if (com.mcjournal.client.EngineMetrics.getInstance().isDebugOverlayVisible()) {
            renderDebugOverlay(gui, font, width);
        }

        // 5. Ephemeral In-Game Notifications (e.g. Screenshot capture toast)
        if (notificationText != null && notificationTimer > 0.0f) {
            renderNotification(gui, font, width, height);
        }
    }

    private static String resolveBlockDisplayName(BlockType blockType) {
        if (blockType == null || blockType == Blocks.AIR) return null;
        String name = blockType.getName();
        if (name != null && !name.isBlank()) {
            return name;
        }
        String id = blockType.getId();
        if (id == null || id.isBlank()) return null;
        int colon = id.indexOf(':');
        String raw = (colon >= 0) ? id.substring(colon + 1) : id;
        return raw.replace('_', ' ');
    }

    private void renderTargetTooltip(GuiRenderer gui, FontRenderer font, HudContext ctx, int width, int height) {
        if (ctx.targetedBlock == null || ctx.targetedBlock.state == null) return;
        String label = resolveBlockDisplayName(ctx.targetedBlock.state.getBlock());
        if (label == null || label.isEmpty()) return;

        float scale = 1.0f;
        float textW = font.getStringWidth(label, scale);
        float padX = 5.0f;
        float padY = 2.0f;
        float boxW = textW + padX * 2.0f;
        float boxH = font.getFontHeight(scale) + padY * 2.0f;
        float bx = Math.round((width - boxW) / 2.0f);
        float by = Math.round(height / 2.0f - boxH - 9.0f);

        gui.drawHexRect(bx, by, boxW, boxH, HudTheme.PANEL_BG, HudTheme.PANEL_ALPHA);
        gui.drawHexRect(bx, by, boxW, 1, HudTheme.GOLD_HIGHLIGHT, 0.90f);
        font.drawString(gui, label, bx + padX, by + padY, scale, HudTheme.TEXT_PRIMARY, true);
    }

    private void updateHeldItemPopup(Player player) {
        int slot = Math.clamp(player.selectedSlot, 0, 8);
        byte blockId = player.getSelectedBlock();
        if (lastSelectedSlot == -1) {
            lastSelectedSlot = slot;
            lastSelectedBlockId = blockId;
            return;
        }
        if (slot != lastSelectedSlot || blockId != lastSelectedBlockId) {
            lastSelectedSlot = slot;
            lastSelectedBlockId = blockId;
            if (blockId != 0) {
                String name = resolveBlockDisplayName(BlockStateRegistry.getBlockType(blockId));
                if (name != null) {
                    heldItemPopupText = name;
                    heldItemPopupTimer = 2.0f;
                }
            } else {
                heldItemPopupText = null;
                heldItemPopupTimer = 0.0f;
            }
        }
    }

    private void renderHeldItemPopup(GuiRenderer gui, FontRenderer font, int width, int height) {
        float scale = 1.0f;
        float alpha = Math.clamp(heldItemPopupTimer * 2.0f, 0.0f, 1.0f);
        float textW = font.getStringWidth(heldItemPopupText, scale);
        float tx = Math.round((width - textW) / 2.0f);
        float ty = height - HudTheme.HOTBAR_HEIGHT - font.getFontHeight(scale) - 8.0f;
        font.drawString(gui, heldItemPopupText, tx, ty, scale, HudTheme.TEXT_GOLD, true, alpha);
    }

    private void renderDebugOverlay(GuiRenderer gui, FontRenderer font, int width) {
        com.mcjournal.client.EngineMetrics m = com.mcjournal.client.EngineMetrics.getInstance();
        int fps = m.getFps();
        int tps = m.getTps();
        int loaded = m.getChunksLoaded();
        int visible = m.getChunksVisible();
        int gen = m.getChunksGenerating();
        int mesh = m.getChunksMeshing();
        int dirty = m.getDirtyChunks();
        int draws = m.getLastDrawCalls();
        long verts = m.getLastVerticesRendered();
        int uploads = m.getLastGpuUploads();
        int fluids = m.getLastFluidUpdates();
        int mode = com.mcjournal.client.RenderingConfig.currentDebugMode;

        if (fps != dbgFps || tps != dbgTps) {
            dbgFps = fps;
            dbgTps = tps;
            dbgLinePerf = "F3 Debug · " + fps + " FPS / " + tps + " TPS";
        }
        if (loaded != dbgLoaded || visible != dbgVisible || gen != dbgGen || mesh != dbgMesh || dirty != dbgDirty) {
            dbgLoaded = loaded;
            dbgVisible = visible;
            dbgGen = gen;
            dbgMesh = mesh;
            dbgDirty = dirty;
            dbgLineChunks = "Chunks: " + visible + "/" + loaded + " (G:" + gen + " M:" + mesh + " D:" + dirty + ")";
        }
        if (draws != dbgDraws || verts != dbgVerts || uploads != dbgUploads || fluids != dbgFluids) {
            dbgDraws = draws;
            dbgVerts = verts;
            dbgUploads = uploads;
            dbgFluids = fluids;
            dbgLineGpu = "DC: " + draws + " · V: " + com.mcjournal.client.EngineMetrics.formatVertices(verts)
                    + " · Up:" + uploads + " Fl:" + fluids;
        }
        dbgLineTiming = String.format("Gen %.1fms · Mesh %.1fms · Up %.1fms",
                m.getChunkGenTimeMs(), m.getMeshGenTimeMs(), m.getGpuUploadTimeMs());
        if (mode != dbgMode) {
            dbgMode = mode;
            dbgLineMode = (mode == 0) ? "Shader Mode: Normal" : ("Shader Mode: #" + mode);
        }

        String[] lines = {dbgLinePerf, dbgLineChunks, dbgLineGpu, dbgLineTiming, dbgLineMode};
        float maxW = 0.0f;
        for (String line : lines) {
            maxW = Math.max(maxW, font.getStringWidth(line, 1.0f));
        }

        int lineH = HudTheme.OVERLAY_LINE_HEIGHT;
        float padX = 5.0f;
        float padY = 4.0f;
        float panelW = maxW + padX * 2.0f;
        float panelH = lines.length * lineH + padY * 2.0f;
        float panelX = Math.max(2.0f, width - panelW - 4.0f);
        float panelY = 4.0f;

        gui.drawHexRect(panelX, panelY, panelW, panelH, HudTheme.PANEL_BG, HudTheme.PANEL_ALPHA);
        gui.drawHexRect(panelX, panelY, panelW, 1, HudTheme.GOLD_HIGHLIGHT, 0.90f);

        float curY = panelY + padY;
        for (int i = 0; i < lines.length; i++) {
            int col = (i == 0) ? HudTheme.TEXT_GOLD : HudTheme.TEXT_SECONDARY;
            font.drawString(gui, lines[i], panelX + padX, curY, 1.0f, col, true);
            curY += lineH;
        }
    }

    // -------------------------------------------------------------------------
    // A. Crosshair & Visual Target Connection
    // -------------------------------------------------------------------------
    private void renderCrosshair(GuiRenderer gui, int width, int height, boolean hasTarget) {
        int cx = width / 2;
        int cy = height / 2;

        // Inverted blend crosshair arms (Classic vanilla behavior: inverts cleanly against any backdrop)
        gui.setInvertedBlend(true);
        gui.drawRect(cx - 5, cy, 3, 1, 1.0f, 1.0f, 1.0f, 1.0f); // Left arm
        gui.drawRect(cx + 3, cy, 3, 1, 1.0f, 1.0f, 1.0f, 1.0f); // Right arm
        gui.drawRect(cx, cy - 5, 1, 3, 1.0f, 1.0f, 1.0f, 1.0f); // Top arm
        gui.drawRect(cx, cy + 3, 1, 3, 1.0f, 1.0f, 1.0f, 1.0f); // Bottom arm
        if (!hasTarget) {
            gui.drawRect(cx, cy, 1, 1, 1.0f, 1.0f, 1.0f, 1.0f); // Center pip
        }
        gui.setInvertedBlend(false);

        // Center Target Pip when targeting an interactable block (Vibrant gold highlight)
        if (hasTarget) {
            gui.drawRect(cx, cy, 1, 1, HudTheme.GOLD_R, HudTheme.GOLD_G, HudTheme.GOLD_B, 1.0f);
        }
    }

    // -------------------------------------------------------------------------
    // B. Hotbar (9 Slots with Light Grey Stone Foundation & Gold Selection)
    // -------------------------------------------------------------------------
    private void renderHotbar(GuiRenderer gui, FontRenderer font, HudContext ctx, int width, int height) {
        Player player = ctx.player;
        int slotCount = HudTheme.SLOT_COUNT;
        int slotSize = HudTheme.SLOT_SIZE;
        int totalHotbarW = HudTheme.HOTBAR_WIDTH; // 202px
        int totalHotbarH = HudTheme.HOTBAR_HEIGHT; // 26px
        int hx = GuiLayout.centerX(width, totalHotbarW);
        int hy = height - totalHotbarH - 3;

        // 1. Dark Stone / Charcoal Foundation Panel with 3D outer bevels (HudTheme)
        gui.drawHexRect(hx, hy, totalHotbarW, totalHotbarH, HudTheme.PANEL_BG, HudTheme.PANEL_ALPHA);
        gui.drawHexRect(hx, hy, totalHotbarW, 1, HudTheme.PANEL_BORDER_LIGHT, 0.95f);
        gui.drawHexRect(hx, hy, 1, totalHotbarH, HudTheme.PANEL_BORDER_LIGHT, 0.95f);
        gui.drawHexRect(hx, hy + totalHotbarH - 1, totalHotbarW, 1, HudTheme.PANEL_BORDER_DARK, 0.95f);
        gui.drawHexRect(hx + totalHotbarW - 1, hy, 1, totalHotbarH, HudTheme.PANEL_BORDER_DARK, 0.95f);

        int selected = Math.clamp(player.selectedSlot, 0, 8);

        for (int i = 0; i < slotCount; i++) {
            int sx = hx + HudTheme.HOTBAR_PADDING + i * slotSize;
            int sy = hy + HudTheme.HOTBAR_PADDING;

            // Recessed Slot Cavity with 3D inset bevels (HudTheme)
            gui.drawHexRect(sx, sy, slotSize, slotSize, HudTheme.SLOT_BORDER_OUTER, 0.90f);
            gui.drawHexRect(sx + 1, sy + 1, slotSize - 2, slotSize - 2, HudTheme.SLOT_BG, HudTheme.SLOT_BG_ALPHA);
            gui.drawHexRect(sx + 1, sy + 1, slotSize - 2, 1, HudTheme.SLOT_BORDER_INNER, HudTheme.SLOT_SHADOW_RIM_ALPHA);
            gui.drawHexRect(sx + 1, sy + 1, 1, slotSize - 2, HudTheme.SLOT_BORDER_INNER, HudTheme.SLOT_SHADOW_RIM_ALPHA);
            gui.drawHexRect(sx + 1, sy + slotSize - 2, slotSize - 2, 1, HudTheme.SLOT_HIGHLIGHT_RIM, HudTheme.SLOT_HIGHLIGHT_RIM_ALPHA);
            gui.drawHexRect(sx + slotSize - 2, sy + 1, 1, slotSize - 2, HudTheme.SLOT_HIGHLIGHT_RIM, HudTheme.SLOT_HIGHLIGHT_RIM_ALPHA);

            // Slot Item / Block Content
            byte itemId = player.hotbarBlocks[i];
            int count = player.hotbarCounts[i];

            if (itemId != 0 && count > 0) {
                renderHotbarItem(gui, ctx, itemId, sx + 3, sy + 3, 16);

                // Stack Count text (if > 1)
                if (count > 1) {
                    String countStr = String.valueOf(count);
                    float scale = 1.0f;
                    float countW = font.getStringWidth(countStr, scale);
                    float tx = sx + slotSize - countW - 1;
                    float ty = sy + slotSize - font.getFontHeight(scale) - 1;
                    font.drawString(gui, countStr, tx, ty, scale, HudTheme.TEXT_PRIMARY, true);
                }
            }

            // Selected Slot Golden Accent Frame
            if (i == selected) {
                renderSelectedSlotFrame(gui, sx, sy, slotSize, slotSize);
            }
        }
    }

    private void renderSelectedSlotFrame(GuiRenderer gui, int x, int y, int w, int h) {
        int fx = x - 2;
        int fy = y - 2;
        int fw = w + 4;
        int fh = h + 4;

        // Outer dark shadow
        gui.drawHexRect(fx - 1, fy - 1, fw + 2, fh + 2, HudTheme.SELECTED_OUTER_SHADOW, HudTheme.SELECTED_OUTER_SHADOW_ALPHA);

        // Luminous gold border (2px thick on edges)
        gui.drawHexRect(fx, fy, fw, 2, HudTheme.GOLD_HIGHLIGHT, 1.0f);
        gui.drawHexRect(fx, fy + fh - 2, fw, 2, HudTheme.GOLD_HIGHLIGHT, 1.0f);
        gui.drawHexRect(fx, fy, 2, fh, HudTheme.GOLD_HIGHLIGHT, 1.0f);
        gui.drawHexRect(fx + fw - 2, fy, 2, fh, HudTheme.GOLD_HIGHLIGHT, 1.0f);

        // Top gold accent gleam
        gui.drawHexRect(fx + 4, fy, fw - 8, 1, HudTheme.GOLD_GLEAM, 1.0f);
        // Subtle amber glow
        gui.drawHexRect(fx + 2, fy + 2, fw - 4, 1, HudTheme.GOLD_HIGHLIGHT, HudTheme.GOLD_GLOW_ALPHA);
    }

    private void renderHotbarItem(GuiRenderer gui, HudContext ctx, byte itemId, int x, int y, int size) {
        if (ctx.atlasTextureId == 0) {
            gui.drawHexRect(x, y, size, size, HudTheme.SLOT_FALLBACK_FILL, 1.0f);
            return;
        }

        // Render block face tile from atlas
        BlockType blockType = BlockStateRegistry.getBlockType(itemId);
        if (blockType != null && blockType != Blocks.AIR) {
            int tile = blockType.getDisplayFaceTile();
            float[] uv = TextureAtlas.getTileUV(tile);
            gui.drawTexturedQuad(ctx.atlasTextureId, x, y, size, size, uv[0], uv[3], uv[1], uv[2], 1.0f, 1.0f, 1.0f, 1.0f);
        }
    }

    // -------------------------------------------------------------------------
    // C. World Information Overlay (Authentic Vanilla F3 Style Lines)
    // -------------------------------------------------------------------------
    private void renderWorldInfo(GuiRenderer gui, FontRenderer font, HudContext ctx, int width, int height) {
        int x = 2;
        int curY = 2;
        int lineH = Math.max(1, Math.round(font.getLineHeight(1.0f)));

        // 1. Coordinates & Elevation (strictly gated by showCoordinates)
        if (ctx.settings.showCoordinates && ctx.hasPlayer()) {
            Player p = ctx.player;
            int px = (int) Math.floor(p.getX());
            int py = (int) Math.floor(p.getY());
            int pz = (int) Math.floor(p.getZ());

            if (px != cachedCoordX || py != cachedCoordY || pz != cachedCoordZ) {
                cachedCoordX = px;
                cachedCoordY = py;
                cachedCoordZ = pz;
                int seaDelta = py - 64;
                String seaSign = seaDelta >= 0 ? "+" : "";
                cachedCoordStr = "XYZ: " + px + ", " + py + ", " + pz + " (" + seaSign + seaDelta + "m)";
            }
            renderOverlayLine(gui, font, cachedCoordStr, x, curY, lineH, HudTheme.TEXT_PRIMARY);
            curY += lineH;
        }

        // 2. Ambient Exploration Info: Biome & Solar Day (gated by showHud / player presence, independent of showCoordinates)
        if (ctx.hasPlayer()) {
            if (!ctx.currentBiome.equals(cachedBiome)) {
                cachedBiome = ctx.currentBiome;
                cachedBiomeStr = "Biome: " + cachedBiome;
            }
            renderOverlayLine(gui, font, cachedBiomeStr, x, curY, lineH, HudTheme.TEXT_PRIMARY);
            curY += lineH;

            if (ctx.timeSystem != null) {
                double ticks = ctx.timeSystem.getWorldTimeTicks();
                long day = (long) Math.floor(Math.max(0.0, ticks) / 24000.0) + 1;
                boolean isDay = ctx.timeSystem.isDay();

                if (day != cachedDay || isDay != cachedIsDay) {
                    cachedDay = day;
                    cachedIsDay = isDay;
                    cachedSolarTimeStr = "Time: Day " + day + " \u00B7 " + (isDay ? "Daylight" : "Nightfall");
                }
                renderOverlayLine(gui, font, cachedSolarTimeStr, x, curY, lineH, HudTheme.TEXT_SECONDARY);
                curY += lineH;
            }
        }

        // 3. FPS Counter (strictly gated by showFps; chunk counts live in F3 debug overlay)
        if (ctx.settings.showFps) {
            if (ctx.currentFps != cachedFps) {
                cachedFps = ctx.currentFps;
                cachedFpsStr = cachedFps + " FPS";
            }
            int fpsColor = cachedFps >= 50 ? HudTheme.FPS_GOOD : (cachedFps >= 30 ? HudTheme.FPS_WARN : HudTheme.FPS_BAD);
            renderOverlayLine(gui, font, cachedFpsStr, x, curY, lineH, fpsColor);
        }
    }

    private void renderOverlayLine(GuiRenderer gui, FontRenderer font, String text, int x, int y, int lineH, int color) {
        float textW = font.getStringWidth(text, 1);
        gui.drawHexRect(x - 1, y - 1, textW + 2, lineH, HudTheme.OVERLAY_BG, HudTheme.OVERLAY_BG_ALPHA);
        font.drawString(gui, text, x, y, 1, color, true);
    }

    // -------------------------------------------------------------------------
    // D. In-Game Notifications
    // -------------------------------------------------------------------------
    private void renderNotification(GuiRenderer gui, FontRenderer font, int width, int height) {
        float scale = 1.0f;
        float padX = 8;
        float padY = 4;
        float maxTextW = Math.max(40.0f, width - padX * 2 - 16.0f);
        String displayText = font.ellipsize(notificationText, maxTextW, scale);
        float textW = font.getStringWidth(displayText, scale);
        float panelW = textW + padX * 2;
        float panelH = font.getFontHeight(scale) + padY * 2;
        float panelX = Math.round((width - panelW) / 2.0f);
        float extraOffset = (heldItemPopupText != null && heldItemPopupTimer > 0.0f) ? (font.getFontHeight(scale) + 6.0f) : 0.0f;
        float panelY = height - HudTheme.HOTBAR_HEIGHT - panelH - 8 - extraOffset;

        float alpha = Math.clamp(notificationTimer * 2.0f, 0.0f, 1.0f);
        gui.drawHexRect(panelX, panelY, panelW, panelH, HudTheme.PANEL_BG, HudTheme.NOTIFICATION_ALPHA * alpha);
        gui.drawHexRect(panelX, panelY, panelW, 1, HudTheme.GOLD_HIGHLIGHT, HudTheme.NOTIFICATION_ACCENT_ALPHA * alpha);
        font.drawString(gui, displayText, panelX + padX, panelY + padY, scale, HudTheme.TEXT_PRIMARY, true, alpha);
    }

    public void cleanup() {
        resetStringCaches();
    }
}
